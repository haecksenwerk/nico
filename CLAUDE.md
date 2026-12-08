# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

NICO is a single-module Android app (Kotlin + Compose Material 3) that controls Nikon Z-series
cameras over a USB-OTG cable using PTP (Picture Transfer Protocol). The whole PTP stack is
hand-written against `android.hardware.usb` — there is no external camera library.

Developed and tested against a Nikon Z fc on a Pixel 9. Camera behaviour differs between bodies,
so anything vendor-specific is documented inline at the constant or call site.

## Reference implementation: libgphoto2

The PTP stack here is a re-implementation of the Nikon parts of **libgphoto2**, which is checked out
locally at `/Users/haeckse/Develop/libgphoto2`. It is the authority on wire-level behaviour — when a
constant, an opcode's parameter layout, or a vendor quirk is unclear, read it there before guessing
or experimenting on the camera.

Where to look:

- `camlibs/ptp2/ptp.h` — every opcode, device-property code, response code and data-type constant,
  with short comments on parameter counts and data direction (e.g. `PTP_OC_NIKON_ChangeAfArea
  0x9205 /* 2 params */`). Nikon symbols are prefixed `PTP_OC_NIKON_` / `PTP_DPC_NIKON_`.
- `camlibs/ptp2/ptp.c` — the operations themselves: container packing, how each command's params
  and data phase are actually built.
- `camlibs/ptp2/ptp-pack.c` — the (un)packing helpers for strings, arrays, `DevicePropDesc` and
  object info; useful when a decoder disagrees with the camera.
- `camlibs/ptp2/library.c` — the driver-level logic: capture sequences, live-view enable/disable,
  event polling, and `nikon_wait_busy()` (~line 826), which is where the 0xA200/0xA201 handling
  documented below comes from.
- `camlibs/ptp2/device-flags.h` + `camlibs/ptp2/library.c`'s model table — per-body quirk flags,
  handy for telling Z fc behaviour apart from other Z bodies.
- `camlibs/ptp2/README.ptp2`, `TESTPLAN.ptp2` — prose background.

Conventions when using it:

- libgphoto2 is a *reference*, not a dependency: never copy GPL'd code into this repo. Read it,
  understand the protocol, write Kotlin.
- When a workaround exists only because libgphoto2 does the same thing, say so in a comment next to
  the constant or call site, ideally naming the function (`nikon_wait_busy()`, `ptp_nikon_getevent()`).

## Commands

```bash
./gradlew :app:compileDebugKotlin      # fastest check that code compiles
./gradlew assembleDebug                # build debug APK
./gradlew :app:installDebug            # install on the connected device
./gradlew assembleRelease              # minified + shrunk; signed with debug key unless KEYSTORE_PATH is set
./gradlew lint                         # Android lint
./gradlew test                         # JVM unit tests
./gradlew test --tests "*ExampleUnitTest.addition_isCorrect"   # a single test
./gradlew connectedAndroidTest         # instrumented tests (device required)
```

Toolchain: Gradle 9.5 (daemon JVM 21), AGP 9.3, Kotlin 2.2, compile/target SDK 37, minSdk 24,
Java 17 source/target. Configuration cache is on — avoid adding build logic that reads mutable
state at configuration time.

Release signing reads `KEYSTORE_PATH` / `KEYSTORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD` from the
environment (set by `.github/workflows/release.yml` from repo secrets). `BuildConfig.GIT_HASH` is
populated from `git rev-parse --short HEAD` at configuration time.

Releases are cut by pushing a `v*` tag. `workflow_dispatch` on the same workflow builds an
unsigned-with-debug-key APK from any branch.

**Testing anything real requires physical hardware**: a Nikon body in **PTP** USB mode connected via
OTG to a device with USB host support. There is no emulator or fake-camera path, and the unit tests
in the repo are the AGP-generated placeholders. Verify camera-facing changes on device with
`adb logcat` (log tags are `nico` and `nico:Browser`).

## Architecture

Four layers, strictly one direction of dependency:

```
PtpTransport  (ptp/)     raw USB bulk/interrupt endpoints, stall recovery
   ↑
PtpSession    (ptp/)     PTP containers, transaction ids, operations, wire decoding
   ↑
CameraRepository (camera/) connection state machine, StateFlows, serialised USB access
   ↑
CameraViewModel / BrowserViewModel / SettingsViewModel → Compose UI (ui/)
```

`MainActivity` owns the single `CameraRepository` instance and hands it to both `CameraViewModel`
and `BrowserViewModel` — there is exactly one USB session shared by the live-view screen and the
image browser.

### The USB mutex is the central invariant

PTP is strictly request/response over one pair of bulk endpoints. `CameraRepository.ptpMutex`
serialises *every* transaction; interleaving two commands corrupts the endpoint for everything that
follows. **Any new camera operation must run inside `ptpMutex.withLock { }`**, and the lock must
wrap a complete command→(data)→response exchange, never a partial one.

Corollaries that are easy to get wrong:

- Never hard-cancel a coroutine mid-transaction. `stopLiveView()` sets `liveViewShouldRun = false`
  and *joins* the loop so it finishes its current frame before `EndLiveView` is sent.
- The live-view loop paces itself to ≥100 ms per frame so property reads/writes can acquire the
  mutex between frames instead of starving.
- After an aborted transfer, `PtpTransport.drainIn()` flushes whatever the camera is still sending,
  otherwise the next command reads the previous transaction's leftovers. Every data-in operation
  reads the full declared length, not just one 64 KB bulk read.

### Connection state machine

`ConnectionState`: `IDLE → CONNECTING → USB_CONNECTED → READY` (plus `CAPTURING`, `ERROR`).

The Z fc opens PTP sessions even while the body is switched off (its USB chipset stays live for
charging), so "connected" is not "ready". `activationLoop()` retries `OpenSession` + Nikon
`DeviceReady` (0x90C8) every 2 s and only promotes to `READY` when the camera actually answers.
`recoverSession()` drops back to `USB_CONNECTED` and restarts that loop **without** closing the USB
transport, which is how transport-level errors are recovered mid-session.

### Property flow

`refreshProperties()` reads everything once at connect. After that, `pollLoop()` calls Nikon
`GetEvent` (0x90C7) every 500 ms and, on `DevicePropChanged`, re-reads only the affected property via
`refreshSingleProperty()`. Enumerated allowed values for the *settable* properties come from
`GetDevicePropDesc` once, in `fetchAllEnumValues()`, and drive the UI pickers.

To add a camera property, touch these in order:
1. `PtpConstants` — the property code, with a comment on its data type and value encoding.
2. `CameraProperties` — a raw field (store the wire value, not a display string).
3. `CameraRepository.refreshProperties()` **and** `refreshSingleProperty()` — both, or the value
   goes stale after the first read.
4. `fetchAllEnumValues()` + `setDeviceProp()` — only if it is writable.
5. `CameraViewModel` — a `format*` function and the mapping into `CameraUiState`.

Mode, EV compensation, aperture, ISO (0x500F) and shutter (0xD100) are all fetched via
`GetDevicePropDesc`. A property is editable only if the body reports it as settable (GetSet=1) with
an enumeration; otherwise it renders as a display-only tile. Aperture is gated to M/A and shutter to
M/S. Dial-bound properties (shutter, mode) are only settable in PC-control mode — see below.

### Domain knowledge worth knowing before editing

- All decoding is little-endian; PTP strings are `uint8 count` + UTF-16LE including a null terminator.
- Nikon Z bodies ignore the `0xFFFFFFFF` parent wildcard in `GetObjectHandles` and return the whole
  object list regardless of the parent given, so `listImages()` walks the tree manually and
  de-duplicates handles (duplicate keys would crash `LazyVerticalGrid`).
- `ChangeAfArea` (0x9205) takes sensor-pixel coordinates (Z5 II: 6048×4032, Z fc: 5568×3712). The range is read
  from each live-view frame header (big-endian UINT16 at offsets 12/14), not guessed per body.
- `MfDrive` (0x9204) is silently ignored when the *camera* is in MF (focus mode 3 or 4); only the
  lens ring moves focus then. The UI disables the focus wheel via `cameraFocusModeMf`.
- Live-view frames arrive as a big-endian header followed by a JPEG; `parseLiveViewFrame` scans for
  SOI/EOI and reads the header layout documented there.
- StartLiveView's response is not proof live view started: right after a shot the Z fc answers
  DeviceBusy and drops the request. `startLiveViewVerified()` retries until `LiveViewStatus`
  (0xD1A2) reads 1.
- Z fc and Z5 II report shutter speed (0xD100) and exposure mode (0x500E) as settable only in
  PC-control mode, and then accept them regardless of dial position. The repository therefore sends
  Nikon `ChangeCameraMode(1)` (0x90C2) right after the session opens, before reading descriptors,
  and reverts it only on disconnect. `setDeviceProp()` reads the value back after each write.
- Response codes 0xA200 (bulb busy) and 0xA201 (silent shutter, ready) are Nikon-specific; the
  latter must be treated as OK. Behaviour here follows libgphoto2's `nikon_wait_busy()`.
- There is no focus-distance or focus-map data available over PTP. `FocusPeaking` therefore computes
  its overlay on-device with a Sobel gradient on a downscaled frame.

### UI layer

- Type-safe Navigation Compose: routes are `@Serializable` objects in `ui/navigation/Screen.kt`.
  `app/src/main/keepRules/rules.keep` holds the corresponding ProGuard keeps.
- Browser thumbnails go through a custom Coil 3 `Fetcher` (`PtpThumbFetcher`) keyed by PTP object
  handle; raw JPEG bytes are cached byte-bounded in `CameraRepository.thumbCache` so a Coil eviction
  does not cost another USB round-trip.
- The browser lists the card once per connection. After that it follows `ObjectAdded` /
  `ObjectRemoved` (0x4002/0x4003) from the GetEvent poll via `CameraRepository.objectEvents`,
  so a capture never triggers a full re-listing. The card is read-only by design: no deletion.
- Videos (by file extension, see `PtpObjectInfo.isVideo`) are shown with a badge only: no
  preview, not selectable for saving.
- Camera error responses raise `PtpResponseException`; only other `PtpException`s (transport
  failures) may trigger `recoverSession()`.
- Downloads land in `MediaStore` `Pictures/nico` (API 29+) or the legacy public Pictures dir below.
- Theming: `NicoTheme` composes mode (light/dark/system) × colour source (bundled scheme / Material
  You dynamic / custom seed) × optional true-black, all persisted in `SettingsDataStore`.
- UI text is hard-coded English in the composables (`localeFilters = ["en"]`, `strings.xml` holds
  only `app_name`). Follow that convention rather than introducing partial string extraction.

## Conventions

- Comments explain *why the camera behaves this way*, not what the Kotlin does. Vendor quirks and
  libgphoto2 cross-references belong next to the constant or workaround they justify.
- Section dividers (`// ── Name ───…`) separate concerns inside the larger files; keep them.
- Repository exposes `StateFlow`s only; ViewModels `combine` them into a single immutable UI state.
- PTP failures surface as `PtpException` and are converted to user-facing text at the ViewModel /
  repository boundary; never let one escape into the UI layer raw.
