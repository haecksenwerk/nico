package com.haecksenwerk.nico.camera

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import com.haecksenwerk.nico.ptp.PtpConstants
import com.haecksenwerk.nico.ptp.PtpException
import com.haecksenwerk.nico.ptp.PtpObjectInfo
import com.haecksenwerk.nico.ptp.PtpResponseException
import com.haecksenwerk.nico.ptp.PtpSession
import com.haecksenwerk.nico.ptp.PtpTransport
import java.io.OutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class ConnectionState { IDLE, DETECTING, CONNECTING, USB_CONNECTED, READY, CAPTURING, ERROR }

/** Outcome of a manual-focus drive: the lens moved, hit the near/far end, or didn't move. */
enum class MfDriveResult { MOVED, LIMIT_REACHED, NO_MOVE }

/** A file appeared on or disappeared from the camera's card (new shot, deleted on the body). */
sealed interface ObjectEvent {
    val handle: Long
    data class Added(override val handle: Long) : ObjectEvent
    data class Removed(override val handle: Long) : ObjectEvent
}

/** PTP data type and enumerated allowed values for a device property. */
data class PropDescResult(val dataType: Int, val values: List<Long>)

data class CameraProperties(
    val batteryLevel: Int = 0,
    val exposureProgramMode: Int = 0,  // 1=M 2=P 3=A 4=S 0x8010=AUTO 0x8050–52=U1–U3 (0x500E)
    val fNumber: Int = 0,              // f × 100 (280 = f/2.8)
    val nikonExposureTime: Long = 0,   // Nikon encoding (num<<16)|den from 0xD100
    val isoValue: Long = 0,            // raw ISO number (read from 0x500F)
    val exposureBias: Int = 0,         // EV × 1000 (INT16 from 0x5010)
    val whiteBalance: Int = 0,
    val meteringMode: Int = 0,         // 2=CW 3=Matrix 4=Spot 0x8010=HL-W
    val focusModeNikon: Int = 0,       // 0xD061 value: 0=AF-S, 1=AF-C, 4=MF (writable)
)

/**
 * PTP state machine.  All suspend functions are safe to call from the Main
 * dispatcher; heavy USB I/O is dispatched internally via [ptpMutex].
 */
class CameraRepository(private val usbManager: UsbManager) {

    private companion object {
        const val START_LIVEVIEW_ATTEMPTS = 4
        val SETTABLE_PROPS = intArrayOf(
            PtpConstants.PROP_EXPOSURE_PROGRAM_MODE,
            PtpConstants.PROP_EXPOSURE_BIAS,
            PtpConstants.PROP_F_NUMBER,
            PtpConstants.PROP_EXPOSURE_INDEX,
            PtpConstants.PROP_NIKON_EXPOSURE_TIME,
            PtpConstants.PROP_WHITE_BALANCE,
            PtpConstants.PROP_EXPOSURE_METERING_MODE,
            PtpConstants.PROP_NIKON_FOCUS_MODE,
        )
    }

    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Serialises all USB transactions — PTP is strictly request/response and
    // cannot handle interleaved commands from different coroutines.
    private val ptpMutex = Mutex()

    private val _state = MutableStateFlow(ConnectionState.IDLE)
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    private val _cameraName = MutableStateFlow("")
    val cameraName: StateFlow<String> = _cameraName.asStateFlow()

    private val _properties = MutableStateFlow(CameraProperties())
    val properties: StateFlow<CameraProperties> = _properties.asStateFlow()

    private val _propEnums = MutableStateFlow<Map<Int, PropDescResult>>(emptyMap())
    val propEnums: StateFlow<Map<Int, PropDescResult>> = _propEnums.asStateFlow()

    private val _objectEvents = MutableSharedFlow<ObjectEvent>(extraBufferCapacity = 32)
    val objectEvents: SharedFlow<ObjectEvent> = _objectEvents.asSharedFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _liveViewActive = MutableStateFlow(false)
    val liveViewActive: StateFlow<Boolean> = _liveViewActive.asStateFlow()

    private val _liveViewFrame = MutableStateFlow<ByteArray?>(null)
    val liveViewFrame: StateFlow<ByteArray?> = _liveViewFrame.asStateFlow()

    // ChangeAfArea coordinate system (width, height), taken from the live-view frame header.
    // (0, 0) until the first frame arrives; AF-area taps need live view anyway.
    private val _afCoordSize = MutableStateFlow(0 to 0)
    val afCoordSize: StateFlow<Pair<Int, Int>> = _afCoordSize.asStateFlow()

    private var transport: PtpTransport? = null
    private var session: PtpSession? = null
    private var activationJob: Job? = null
    private var pollJob: Job? = null
    private var liveViewJob: Job? = null
    @Volatile private var liveViewShouldRun = false
    // True while startLiveView() is retrying; a toggle in that window would send EndLiveView and
    // then be overtaken by the still-running start.
    @Volatile private var liveViewStarting = false

    // Controls whether live view is started automatically when the camera becomes ready.
    // Updated by MainActivity from the settings flow.
    @Volatile var liveViewOnConnect: Boolean = false
    // ChangeCameraMode(1) succeeded on the current session; cleared when the session goes away.
    @Volatile private var pcControlMode: Boolean = false

    // Raw JPEG bytes for each thumbnail keyed by object handle.
    // Avoids repeated USB round-trips for the same thumbnail (e.g. when Coil
    // evicts a decoded Bitmap from its memory cache and needs to re-decode).
    // Byte-bounded so the cache size tracks actual memory rather than entry count.
    private val thumbCache = object : android.util.LruCache<Long, ByteArray>(8 * 1024 * 1024) {
        override fun sizeOf(key: Long, value: ByteArray) = value.size
    }

    // ── Connection lifecycle ──────────────────────────────────────────────────

    suspend fun connect(device: UsbDevice) {
        val busy = _state.value
        if (busy == ConnectionState.CONNECTING ||
            busy == ConnectionState.USB_CONNECTED ||
            busy == ConnectionState.READY) return

        _state.value = ConnectionState.CONNECTING
        _error.value = null

        if (!device.hasPtpInterface()) {
            _state.value = ConnectionState.ERROR
            _error.value = "No PTP/MTP interface found — set camera USB mode to PTP/MTP and reconnect"
            return
        }

        delay(800.milliseconds)   // USB settle time

        val t = PtpTransport(usbManager, device)
        if (!withContext(Dispatchers.IO) { t.open() }) {
            _state.value = ConnectionState.ERROR
            _error.value = "Failed to claim USB interface — reconnect the cable"
            return
        }
        transport = t
        _state.value = ConnectionState.USB_CONNECTED

        // Background loop: try to open a PTP session every 2 s until the camera is switched on.
        activationJob?.cancel()
        activationJob = repoScope.launch { activationLoop() }
    }

    private suspend fun activationLoop() {
        val t = transport ?: return
        while (_state.value == ConnectionState.USB_CONNECTED) {
            try {
                val s = PtpSession(t)
                ptpMutex.withLock { s.requireOk(s.openSession(), "OpenSession") }

                // NikonDeviceReady (0x90C8) returns RC_OK only when the camera body is
                // powered on. The Z fc opens PTP sessions even while switched off (its
                // USB chipset stays live for charging), so this is the reliable probe.
                val cameraOn = ptpMutex.withLock { s.deviceReady() }
                if (!cameraOn) {
                    ptpMutex.withLock { try { s.closeSession() } catch (_: Exception) {} }
                    if (_state.value == ConnectionState.USB_CONNECTED) delay(2.seconds)
                    continue
                }

                session = s
                pcControlMode = false
                delay(400.milliseconds)

                val (make, model) = ptpMutex.withLock { s.getDeviceMakeModel() }
                // Use first word of manufacturer to avoid "NIKON CORPORATION Z fc";
                // skip it entirely if the model already starts with it.
                val makeWord = make.substringBefore(" ").trim()
                _cameraName.value = if (model.startsWith(makeWord, ignoreCase = true) || makeWord.isEmpty())
                    model else "$makeWord $model"
                _state.value = ConnectionState.READY
                // Before the descriptors are read: in camera-control mode the Z fc reports shutter
                // speed (0xD100) and exposure mode (0x500E) as read-only and follows its dials.
                // In PC-control mode both become settable regardless of dial position
                // (measured, Z fc fw 1.81 and Z5 II fw 1.20).
                enterPcControlMode(s)
                refreshProperties()
                fetchAllEnumValues()
                startPolling()
                if (liveViewOnConnect) startLiveView()
                return
            } catch (_: Exception) {
                session = null
                if (_state.value == ConnectionState.USB_CONNECTED) delay(2.seconds)
            }
        }
    }

    suspend fun disconnect() {
        activationJob?.cancel()
        activationJob = null
        liveViewShouldRun = false
        liveViewJob?.cancel()
        liveViewJob = null
        _liveViewActive.value = false
        _liveViewFrame.value = null
        stopPolling()
        session?.let { leavePcControlMode(it) }
        ptpMutex.withLock {
            try { session?.closeSession() } catch (_: Exception) {}
        }
        cleanupTransport()
        _state.value = ConnectionState.IDLE
        _cameraName.value = ""
        _properties.value = CameraProperties()
        _propEnums.value = emptyMap()
        _afCoordSize.value = 0 to 0
        _error.value = null
        thumbCache.evictAll()
    }

    fun close() {
        repoScope.cancel()
    }

    // ── Camera operations ─────────────────────────────────────────────────────

    /** Moves the AF point to pixel (x, y) in the LiveView frame. Returns false if not in LiveView. */
    suspend fun setAfArea(x: Int, y: Int): Boolean {
        val s = session ?: return false
        return try {
            val resp = ptpMutex.withLock { s.changeAfArea(x, y) }
            resp.code == PtpConstants.RC_OK
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Sends AfDrive and polls DeviceReady up to 5 s. Returns true if focus found.
     *
     * When cancelled (e.g. because the user tapped a new AF area), sends
     * AfDriveCancel (0x9206) so the camera stops hunting before the next
     * ChangeAfArea + AfDrive arrives.
     */
    suspend fun triggerAutofocus(): Boolean {
        val s = session ?: return false
        try {
            val resp = ptpMutex.withLock { s.afDrive() }
            s.requireOk(resp, "AfDrive")
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            return false
        }
        try {
            repeat(50) {
                delay(100.milliseconds)
                val code = try {
                    ptpMutex.withLock { s.deviceReadyCode() }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    return false
                }
                when (code) {
                    PtpConstants.RC_OK,
                    PtpConstants.RC_NIKON_SILENT_RELEASE_BUSY -> return true   // camera is ready (silent-shutter mode)
                    PtpConstants.RC_NIKON_OUT_OF_FOCUS        -> return false
                    PtpConstants.RC_DEVICE_BUSY,
                    PtpConstants.RC_NIKON_BULB_RELEASE_BUSY   -> { /* still searching — keep polling */ }
                    else                                      -> return false
                }
            }
            return false
        } catch (e: CancellationException) {
            // Tell the camera to stop searching before the next AF drive arrives.
            withContext(NonCancellable) {
                try { ptpMutex.withLock { s.afDriveCancel() } } catch (_: Exception) {}
            }
            throw e
        }
    }

    /**
     * Drives manual focus by [steps] increments in [direction] (MF_DIRECTION_NEAR or MF_DIRECTION_FAR).
     * Polls DeviceReady up to 1.5 s to wait for the drive to complete.
     * Silently ignores step-limit and step-too-small responses.
     */
    suspend fun driveManualFocus(direction: Int, steps: Int): MfDriveResult {
        val s = session ?: return MfDriveResult.NO_MOVE
        try {
            val resp = ptpMutex.withLock { s.mfDrive(direction, steps.coerceAtLeast(1)) }
            when (resp.code) {
                PtpConstants.RC_OK -> { /* drive accepted — poll for completion below */ }
                PtpConstants.RC_NIKON_MF_DRIVE_STEP_END -> return MfDriveResult.LIMIT_REACHED
                else -> return MfDriveResult.NO_MOVE
            }
            repeat(30) {
                delay(50.milliseconds)
                val code = try {
                    ptpMutex.withLock { s.deviceReadyCode() }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    return MfDriveResult.NO_MOVE
                }
                when (code) {
                    PtpConstants.RC_OK,
                    PtpConstants.RC_NIKON_SILENT_RELEASE_BUSY -> return MfDriveResult.MOVED
                    PtpConstants.RC_NIKON_MF_DRIVE_STEP_END -> return MfDriveResult.LIMIT_REACHED
                    PtpConstants.RC_NIKON_MF_DRIVE_STEP_INSUF -> return MfDriveResult.NO_MOVE
                    PtpConstants.RC_DEVICE_BUSY -> { /* keep polling */ }
                    else -> return MfDriveResult.MOVED
                }
            }
            return MfDriveResult.MOVED   // timed out waiting; assume the lens moved
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            return MfDriveResult.NO_MOVE
        }
    }

    suspend fun capture() {
        val s = session ?: return
        _state.value = ConnectionState.CAPTURING
        try {
            val resp = ptpMutex.withLock { s.initiateCapture() }
            s.requireOk(resp, "InitiateCapture")
            ptpMutex.withLock { s.drainInterruptEvent() }
        } catch (e: Exception) {
            _error.value = e.message
        } finally {
            if (_state.value == ConnectionState.CAPTURING) {
                _state.value = ConnectionState.READY
            }
        }
    }

    // ── Live view ─────────────────────────────────────────────────────────────

    suspend fun toggleLiveView() {
        if (liveViewStarting) return
        if (_liveViewActive.value) stopLiveView() else startLiveView()
    }

    private suspend fun startLiveView() {
        val s = session ?: return
        if (liveViewStarting) return
        liveViewStarting = true
        _liveViewActive.value = true  // Update UI immediately so toggle shows ON + spinner
        try {
            startLiveViewVerified(s)?.let { problem ->
                try { ptpMutex.withLock { s.endLiveView() } } catch (_: Exception) {}
                _liveViewActive.value = false
                _error.value = problem
                return
            }
            liveViewShouldRun = true
            liveViewJob?.cancel()
            liveViewJob = repoScope.launch { liveViewLoop() }
        } finally {
            liveViewStarting = false
        }
    }

    /**
     * ChangeCameraMode(1), sent once per session. Errors are tolerated: bodies without the opcode
     * answer OperationNotSupported, and libgphoto2 ignores ChangeCameraModeFailed (0xA003).
     */
    private suspend fun enterPcControlMode(s: PtpSession) {
        if (pcControlMode) return
        val code = try { ptpMutex.withLock { s.changeCameraMode(1) } } catch (_: Exception) { return }
        if (code == PtpConstants.RC_OK) pcControlMode = true
    }

    /** Hands control back to the body (libgphoto2 camera_unprepare_capture()). */
    private suspend fun leavePcControlMode(s: PtpSession) {
        if (!pcControlMode) return
        pcControlMode = false
        try { ptpMutex.withLock { s.changeCameraMode(0) } } catch (_: Exception) {}
    }

    /**
     * Sends StartLiveView until LiveViewStatus (0xD1A2) actually reads 1; returns null on success,
     * otherwise a user-facing reason.
     *
     * StartLiveView's answer alone is not trustworthy: right after a shot the Z fc answers
     * DeviceBusy (0x2019) and then simply drops the request. LiveViewStatus stays 0 and every
     * GetLiveViewImage returns NotLiveView (measured on a Z fc, fw 1.81), although libgphoto2
     * treats that Busy as accepted. Re-sending StartLiveView while live view is already on is
     * harmless on both Z fc and Z5 II.
     */
    private suspend fun startLiveViewVerified(s: PtpSession): String? {
        var lastCode = 0
        repeat(START_LIVEVIEW_ATTEMPTS) {
            lastCode = try {
                ptpMutex.withLock { s.startLiveView() }
            } catch (e: Exception) {
                return "Live view: ${e.message}"
            }
            waitUntilReady(s, 2.seconds)
            val status = try {
                ptpMutex.withLock { s.decodeUint8(s.getDevicePropValue(PtpConstants.PROP_NIKON_LIVE_VIEW_STATUS)) }
            } catch (_: Exception) {
                // Body without LiveViewStatus: fall back to trusting the response code.
                if (lastCode == PtpConstants.RC_OK) 1 else 0
            }
            if (status == 1) return null
            if (lastCode != PtpConstants.RC_OK && lastCode != PtpConstants.RC_DEVICE_BUSY)
                return "Live view: StartLiveView → 0x${lastCode.toString(16)}"
            delay(300.milliseconds)
        }
        return "Live view: camera is busy, try again"
    }

    /** nikon_wait_busy() equivalent: polls DeviceReady while it answers Busy, up to [timeout]. */
    private suspend fun waitUntilReady(s: PtpSession, timeout: kotlin.time.Duration) {
        val deadline = System.currentTimeMillis() + timeout.inWholeMilliseconds
        while (System.currentTimeMillis() < deadline) {
            val code = try { ptpMutex.withLock { s.deviceReadyCode() } } catch (_: Exception) { return }
            if (code != PtpConstants.RC_DEVICE_BUSY && code != PtpConstants.RC_NIKON_BULB_RELEASE_BUSY) return
            delay(20.milliseconds)
        }
    }

    suspend fun stopLiveView() {
        // Signal loop to stop cleanly so it finishes its current USB transaction
        // before we send EndLiveView. Hard-cancelling mid-transfer would leave
        // stale data in the USB IN endpoint, breaking subsequent commands.
        liveViewShouldRun = false
        withTimeoutOrNull(2.seconds) { liveViewJob?.join() }
        liveViewJob?.cancel()
        liveViewJob = null
        val s = session
        if (s != null) {
            // PC-control mode is kept: leaving it would make the shutter read-only again.
            try { ptpMutex.withLock { s.endLiveView() } } catch (_: Exception) {}
        }
        _liveViewActive.value = false
        _liveViewFrame.value = null
    }

    private suspend fun liveViewLoop() {
        val s = session ?: return
        while (liveViewShouldRun) {
            if (_state.value == ConnectionState.CAPTURING) { delay(100.milliseconds); continue }
            val t0 = System.currentTimeMillis()
            val frame = try {
                ptpMutex.withLock { s.getLiveViewImage() }
            } catch (e: Exception) {
                val msg = e.message ?: ""
                when {
                    "NotLiveView" in msg -> { _liveViewActive.value = false; _liveViewFrame.value = null; return }
                    "DeviceBusy" in msg -> { delay(10.milliseconds); continue }
                    else -> { delay(50.milliseconds); continue }
                }
            }
            if (frame != null) {
                _liveViewFrame.value = frame.jpeg
                if (frame.coordWidth > 0 && frame.coordHeight > 0)
                    _afCoordSize.value = frame.coordWidth to frame.coordHeight
            }
            // Yield for at least 100 ms so GetDevicePropDesc / SetDevicePropValue
            // can acquire the mutex between frames without starvation.
            val elapsed = System.currentTimeMillis() - t0
            if (elapsed < 100L) delay((100L - elapsed).milliseconds)
        }
    }

    private suspend fun fetchAllEnumValues() {
        val s = session ?: return
        val result = mutableMapOf<Int, PropDescResult>()
        for (propCode in SETTABLE_PROPS) {
            val (dataType, values) = try {
                ptpMutex.withLock { s.getDevicePropDescEnum(propCode) }
            } catch (_: Exception) { 0 to emptyList() }
            if (values.isNotEmpty()) result[propCode] = PropDescResult(dataType, values)
        }
        _propEnums.value = result
    }

    suspend fun setDeviceProp(propCode: Int, value: Long) {
        val s = session ?: return
        val dataType = _propEnums.value[propCode]?.dataType ?: return
        try {
            ptpMutex.withLock { s.setDevicePropValueRaw(propCode, value, dataType) }
        } catch (e: Exception) {
            android.util.Log.w("nico", "setDeviceProp 0x${propCode.toString(16)} val=$value type=0x${dataType.toString(16)}: ${e.message}")
            _error.value = e.message
            return
        }
        // Show what the camera actually applied rather than what was requested.
        refreshSingleProperty(propCode)
        _error.value = null
    }

    suspend fun refreshProperties() {
        val s = session ?: return
        val last = _properties.value

        val battery    = tryGet(last.batteryLevel)        { ptpMutex.withLock { s.decodeUint8(s.getDevicePropValue(PtpConstants.PROP_BATTERY_LEVEL)) } }
        val mode       = tryGet(last.exposureProgramMode) { ptpMutex.withLock { s.decodeUint16(s.getDevicePropValue(PtpConstants.PROP_EXPOSURE_PROGRAM_MODE)) } }
        val fNum       = tryGet(last.fNumber)             { ptpMutex.withLock { s.decodeUint16(s.getDevicePropValue(PtpConstants.PROP_F_NUMBER)) } }
        val nikonExpTime = tryGet(last.nikonExposureTime) { ptpMutex.withLock { s.decodeUint32(s.getDevicePropValue(PtpConstants.PROP_NIKON_EXPOSURE_TIME)) } }
        val iso        = tryGet(last.isoValue)            { ptpMutex.withLock { s.decodeUintFlex(s.getDevicePropValue(PtpConstants.PROP_EXPOSURE_INDEX)) } }
        val bias       = tryGet(last.exposureBias)        { ptpMutex.withLock { s.decodeIntFlex(s.getDevicePropValue(PtpConstants.PROP_EXPOSURE_BIAS)) } }
        val wb         = tryGet(last.whiteBalance)        { ptpMutex.withLock { s.decodeUint16(s.getDevicePropValue(PtpConstants.PROP_WHITE_BALANCE)) } }
        val metering   = tryGet(last.meteringMode)        { ptpMutex.withLock { s.decodeUint16(s.getDevicePropValue(PtpConstants.PROP_EXPOSURE_METERING_MODE)) } }
        val focusNikon = tryGet(last.focusModeNikon) {
            withTimeoutOrNull(1.seconds) { ptpMutex.withLock { s.decodeUint8(s.getDevicePropValue(PtpConstants.PROP_NIKON_FOCUS_MODE)) } }
                ?: last.focusModeNikon
        }

        _properties.value = CameraProperties(
            batteryLevel = battery,
            exposureProgramMode = mode,
            fNumber = fNum,
            nikonExposureTime = nikonExpTime,
            isoValue = iso,
            exposureBias = bias,
            whiteBalance = wb,
            meteringMode = metering,
            focusModeNikon = focusNikon,
        )
        _error.value = null
    }

    // ── Event polling ─────────────────────────────────────────────────────────

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = repoScope.launch { pollLoop() }
    }

    private fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
    }

    private suspend fun pollLoop() {
        while (_state.value == ConnectionState.READY || _state.value == ConnectionState.CAPTURING) {
            delay(500.milliseconds)
            val s = session ?: return

            // Skip event poll while the shutter is open — the camera is busy and
            // GetEvent would return DeviceBusy or stall.
            if (_state.value == ConnectionState.CAPTURING) continue

            val events = try {
                ptpMutex.withLock { s.getNikonEvents() }
            } catch (_: Exception) {
                continue
            }

            for ((code, param) in events) {
                val handle = param.toLong() and 0xFFFFFFFFL
                when (code) {
                    PtpConstants.EVENT_DEVICE_PROP_CHANGED -> refreshSingleProperty(param)
                    PtpConstants.EVENT_OBJECT_ADDED -> {
                        thumbCache.remove(handle)   // handles can be reused after a deletion
                        _objectEvents.tryEmit(ObjectEvent.Added(handle))
                    }
                    PtpConstants.EVENT_OBJECT_REMOVED -> {
                        thumbCache.remove(handle)
                        _objectEvents.tryEmit(ObjectEvent.Removed(handle))
                    }
                }
            }
        }
    }

    private suspend fun refreshSingleProperty(propCode: Int) {
        val s = session ?: return
        val current = _properties.value
        val updated = when (propCode) {
            PtpConstants.PROP_BATTERY_LEVEL -> current.copy(
                batteryLevel = tryGet(current.batteryLevel) { ptpMutex.withLock { s.decodeUint8(s.getDevicePropValue(propCode)) } }
            )
            PtpConstants.PROP_EXPOSURE_PROGRAM_MODE -> current.copy(
                exposureProgramMode = tryGet(current.exposureProgramMode) { ptpMutex.withLock { s.decodeUint16(s.getDevicePropValue(propCode)) } }
            )
            PtpConstants.PROP_F_NUMBER -> current.copy(
                fNumber = tryGet(current.fNumber) { ptpMutex.withLock { s.decodeUint16(s.getDevicePropValue(propCode)) } }
            )
            PtpConstants.PROP_NIKON_EXPOSURE_TIME -> current.copy(
                nikonExposureTime = tryGet(current.nikonExposureTime) { ptpMutex.withLock { s.decodeUint32(s.getDevicePropValue(propCode)) } }
            )
            PtpConstants.PROP_EXPOSURE_INDEX -> current.copy(
                isoValue = tryGet(current.isoValue) { ptpMutex.withLock { s.decodeUintFlex(s.getDevicePropValue(propCode)) } }
            )
            PtpConstants.PROP_NIKON_ISO_EX -> current.copy(
                isoValue = tryGet(current.isoValue) { ptpMutex.withLock { s.decodeUint32(s.getDevicePropValue(propCode)) } }
            )
            PtpConstants.PROP_EXPOSURE_BIAS -> current.copy(
                exposureBias = tryGet(current.exposureBias) { ptpMutex.withLock { s.decodeIntFlex(s.getDevicePropValue(propCode)) } }
            )
            PtpConstants.PROP_WHITE_BALANCE -> current.copy(
                whiteBalance = tryGet(current.whiteBalance) { ptpMutex.withLock { s.decodeUint16(s.getDevicePropValue(propCode)) } }
            )
            PtpConstants.PROP_EXPOSURE_METERING_MODE -> current.copy(
                meteringMode = tryGet(current.meteringMode) { ptpMutex.withLock { s.decodeUint16(s.getDevicePropValue(propCode)) } }
            )
            PtpConstants.PROP_NIKON_FOCUS_MODE -> current.copy(
                focusModeNikon = tryGet(current.focusModeNikon) { ptpMutex.withLock { s.decodeUint8(s.getDevicePropValue(propCode)) } }
            )
            else -> return
        }
        _properties.value = updated
    }

    // ── Object browser ────────────────────────────────────────────────────────

    // Throws on PTP error so BrowserViewModel can surface the failure in the UI.
    suspend fun listImages(): List<PtpObjectInfo> {
        val s = session ?: return emptyList()
        return try {
            ptpMutex.withLock { s.listImages() }
        } catch (e: Exception) {
            if (e.isTransportFailure()) recoverSession()
            throw e
        }
    }

    /** Null if the object is gone again or the camera cannot describe it. */
    suspend fun getObjectInfo(handle: Long): PtpObjectInfo? {
        val s = session ?: return null
        return try {
            ptpMutex.withLock { s.getObjectInfo(handle) }
        } catch (e: Exception) {
            if (e.isTransportFailure()) recoverSession()
            null
        }
    }

    // Returns null when thumb is unavailable; Coil will show a placeholder.
    suspend fun getThumb(handle: Long): ByteArray? {
        thumbCache[handle]?.let { return it }
        val s = session ?: return null
        return try {
            val bytes = ptpMutex.withLock { s.getThumb(handle) }
            thumbCache.put(handle, bytes)
            bytes
        } catch (e: Exception) {
            if (e.isTransportFailure()) recoverSession()
            null
        }
    }

    suspend fun getPartialObject(handle: Long, offset: Long, maxBytes: Long): ByteArray? {
        val s = session ?: return null
        return try {
            ptpMutex.withLock { s.getPartialObject(handle, offset, maxBytes) }
        } catch (e: Exception) {
            if (e.isTransportFailure()) recoverSession()
            null
        }
    }

    // Resets the session without closing the USB transport so the activationLoop
    // can re-open a PTP session on the existing connection.  Called after a
    // transport-level error (bulkOut/bulkIn failure) that leaves the USB endpoint
    // in an inconsistent state.
    private fun recoverSession() {
        if (_state.value != ConnectionState.READY) return
        _state.value = ConnectionState.USB_CONNECTED  // prevents concurrent recovery
        liveViewShouldRun = false
        _liveViewActive.value = false
        _liveViewFrame.value = null
        repoScope.launch {
            stopPolling()
            session = null
            transport?.let { t ->
                try { withContext(Dispatchers.IO) { t.drainIn() } } catch (_: Exception) {}
            }
            activationJob?.cancel()
            activationJob = repoScope.launch { activationLoop() }
        }
    }

    suspend fun downloadObject(handle: Long, out: OutputStream) {
        val s = session ?: return
        ptpMutex.withLock { s.downloadObject(handle, out) }
    }

    // ── Internal ──────────────────────────────────────────────────────────────

    // Only a broken exchange (no/short/garbled reply) desyncs the endpoint; an error response
    // from the camera leaves the session perfectly usable.
    private fun Exception.isTransportFailure() = this is PtpException && this !is PtpResponseException

    private suspend fun <T> tryGet(default: T, block: suspend () -> T): T =
        try { block() } catch (_: Exception) { default }

    private fun cleanupTransport() {
        try { transport?.close() } catch (_: Exception) {}
        transport = null
        session = null
    }

    private fun UsbDevice.hasPtpInterface(): Boolean =
        (0 until interfaceCount).any { i ->
            getInterface(i).let {
                it.interfaceClass == PtpConstants.USB_CLASS_STILL_IMAGE &&
                        it.interfaceSubclass == PtpConstants.USB_SUBCLASS_STILL_IMAGE &&
                        it.interfaceProtocol == PtpConstants.USB_PROTOCOL_STILL_IMAGE
            }
        }
}
