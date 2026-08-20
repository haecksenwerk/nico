package com.haecksenwerk.nico.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.TextButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.haecksenwerk.nico.camera.CameraDebugInfo
import com.haecksenwerk.nico.camera.CameraUiState
import com.haecksenwerk.nico.camera.ConnectionState
import com.haecksenwerk.nico.camera.FocusPeaking
import com.haecksenwerk.nico.domain.CameraControlMode
import com.haecksenwerk.nico.domain.PeakingColor
import com.haecksenwerk.nico.ui.components.EditableTile
import com.haecksenwerk.nico.ui.components.FocusButton
import com.haecksenwerk.nico.ui.components.MF_SENS_LEVELS
import com.haecksenwerk.nico.ui.components.MfDirectionIndicator
import com.haecksenwerk.nico.ui.components.MfSensButton
import com.haecksenwerk.nico.ui.components.MfWheel
import com.haecksenwerk.nico.ui.components.ShutterButton
import com.haecksenwerk.nico.ui.components.TileGap
import com.haecksenwerk.nico.ui.components.TileRow
import com.haecksenwerk.nico.ui.theme.AccentYellow
import com.haecksenwerk.nico.ui.theme.ColorGreen
import com.haecksenwerk.nico.ui.theme.ColorRed

// Accent palette lives in ui/theme/Color.kt; surface and text colours are resolved from
// MaterialTheme.colorScheme at each call site so they adapt to dark/light and the theme.

private val RELEASE_DELAYS = listOf(0, 2, 5, 10)

// Shown as a transient bottom banner when a focus control is tapped while disabled by MF mode.
private const val MF_FOCUS_HINT = "Set the camera to an AF mode to use autofocus and focus control"

// The peaking toggle button tints itself with the same colour the overlay uses, so the
// ARGB values stay sourced from FocusPeaking (single source of truth with the processor).
private fun PeakingColor.toOverlayColor(): Color = Color(
    when (this) {
        PeakingColor.RED -> FocusPeaking.COLOR_RED
        PeakingColor.YELLOW -> FocusPeaking.COLOR_YELLOW
        PeakingColor.BLUE -> FocusPeaking.COLOR_BLUE
        PeakingColor.WHITE -> FocusPeaking.COLOR_WHITE
    }
)

// ── Root composable ───────────────────────────────────────────────────────────

@Composable
fun CameraScreen(
    uiState: CameraUiState,
    liveViewBitmap: ImageBitmap?,
    onCaptureClicked: () -> Unit,
    onFocusClicked: () -> Unit,
    onDelaySelected: (Int) -> Unit,
    onPropertySelected: (propCode: Int, index: Int) -> Unit,
    onLiveViewToggle: () -> Unit,
    onAfAreaSelected: (Float, Float) -> Unit,
    modifier: Modifier = Modifier,
    peakingOverlay: ImageBitmap? = null,
    onFocusPeakingToggle: () -> Unit = {},
    cameraControlMode: CameraControlMode = CameraControlMode.TIMER,
    onMfDrive: (direction: Int) -> Unit = {},
    peakingColor: PeakingColor = PeakingColor.RED,
    mfSensitivity: Int = MF_SENS_LEVELS[1],
    onMfSensSelected: (Int) -> Unit = {},
) {
    val isReady = uiState.connectionState == ConnectionState.READY ||
            uiState.connectionState == ConnectionState.CAPTURING
    val peakColor = peakingColor.toOverlayColor()

    // In Manual Focus the camera disengages the AF motor and ignores all remote focus
    // commands (AF, focus-area selection, the drive wheel), so those controls are disabled.
    val afControlsEnabled = uiState.connectionState == ConnectionState.READY &&
            !uiState.cameraFocusModeMf
    // The hint applies only when a control is disabled *because* the camera is in MF.
    val mfHintApplicable = uiState.connectionState == ConnectionState.READY &&
            uiState.cameraFocusModeMf

    // Tapping a disabled focus control flashes the hint in a snackbar; each tap replaces
    // any currently showing one so the message restarts rather than queueing.
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var showDebug by remember { mutableStateOf(false) }
    val flashMfHint = {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(MF_FOCUS_HINT, duration = SnackbarDuration.Short)
        }
        Unit
    }

    Box(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(horizontal = 16.dp, vertical = 16.dp),
        ) {
            StatusBar(
                state = uiState.connectionState,
                battery = uiState.batteryLevel,
                onDebugClick = { showDebug = true },
            )

            Spacer(Modifier.height(36.dp))

            if (isReady) {
                SettingsPanel(
                    uiState = uiState,
                    liveViewBitmap = liveViewBitmap,
                    peakingOverlay = peakingOverlay,
                    peakingColor = peakColor,
                    afAreaEnabled = !uiState.cameraFocusModeMf,
                    onPropertySelected = onPropertySelected,
                    onLiveViewToggle = onLiveViewToggle,
                    onFocusPeakingToggle = onFocusPeakingToggle,
                    onAfAreaSelected = onAfAreaSelected,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.weight(1f))
            } else {
                Box(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    IdlePanel(uiState = uiState)
                }
            }

            Spacer(Modifier.height(16.dp))

            if (cameraControlMode == CameraControlMode.TIMER) {
                ReleaseDelaySelector(
                    selected = uiState.releaseDelaySec,
                    onSelected = onDelaySelected,
                    enabled = uiState.connectionState == ConnectionState.READY,
                )
            } else {
                // -1 = driving NEAR, +1 = driving FAR, 0 = wheel idle. Driven live by MfWheel.
                var focusDriveDirection by remember { mutableIntStateOf(0) }
                // Drag gestures only fire while the finger moves, so bump a tick on every
                // move and clear the direction once movement pauses — otherwise the arrows
                // keep flowing while the finger merely rests on the dial.
                var moveTick by remember { mutableIntStateOf(0) }
                LaunchedEffect(moveTick) {
                    if (focusDriveDirection != 0) {
                        delay(120.milliseconds)
                        focusDriveDirection = 0
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    // Mirrors the sensitivity button on the right so the wheel stays centred,
                    // and animates the focus-travel direction while the wheel is operated.
                    MfDirectionIndicator(
                        enabled = afControlsEnabled,
                        direction = focusDriveDirection,
                        stepWidth = mfSensitivity,
                    )
                    MfWheel(
                        enabled = afControlsEnabled,
                        onDrive = onMfDrive,
                        onDirectionChange = { dir ->
                            focusDriveDirection = dir
                            if (dir != 0) moveTick++   // resets the idle timer above
                        },
                        nearLimit = uiState.mfNearLimit,
                        farLimit = uiState.mfFarLimit,
                        onDisabledTouch = { if (mfHintApplicable) flashMfHint() },
                        modifier = Modifier.weight(1f),
                    )
                    MfSensButton(
                        enabled = afControlsEnabled,
                        stepWidth = mfSensitivity,
                        onSelect = onMfSensSelected,
                    )
                }
            }

            Spacer(Modifier.height(36.dp))

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (isReady && uiState.errorMessage != null) {
                    Text(
                        text = uiState.errorMessage,
                        color = ColorRed.copy(alpha = 0.85f),
                        fontSize = 10.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    )
                }
                Box(modifier = Modifier.fillMaxWidth()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.27f)
                            .align(Alignment.CenterStart),
                        contentAlignment = Alignment.Center,
                    ) {
                        FocusButton(
                            enabled = afControlsEnabled,
                            focusState = uiState.focusState,
                            onClick = onFocusClicked,
                        )
                        // Disabled by MF: catch the tap (the Button ignores it) to flash the hint.
                        if (mfHintApplicable) {
                            Box(
                                modifier = Modifier
                                    .size(60.dp)
                                    .pointerInput(Unit) {
                                        detectTapGestures(onPress = { flashMfHint() })
                                    },
                            )
                        }
                    }
                    ShutterButton(
                        enabled = uiState.connectionState == ConnectionState.READY,
                        capturing = uiState.connectionState == ConnectionState.CAPTURING,
                        countdown = uiState.captureCountdown,
                        onClick = onCaptureClicked,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
                Spacer(Modifier.height(24.dp))
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter),
        )

        if (showDebug) {
            DebugOverlay(
                info = uiState.debugInfo,
                connectionState = uiState.connectionState,
                onClose = { showDebug = false },
            )
        }
    }
}

// ── Status bar ────────────────────────────────────────────────────────────────

@Composable
private fun StatusBar(
    state: ConnectionState,
    battery: Int,
    onDebugClick: () -> Unit,
) {
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    val (label, dot) = when (state) {
        ConnectionState.IDLE -> "No camera" to secondary
        ConnectionState.DETECTING -> "Detecting…" to secondary
        ConnectionState.CONNECTING -> "Connecting…" to AccentYellow
        ConnectionState.USB_CONNECTED -> "Connected" to AccentYellow
        ConnectionState.READY -> "Active" to ColorGreen
        ConnectionState.CAPTURING -> "Capturing…" to AccentYellow
        ConnectionState.ERROR -> "Error" to ColorRed
    }

    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.CenterStart,
    ) {
        // Left: connection state dot + label
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(top = 2.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dot)
                    .padding(top = 2.dp),
            )
            Text(label, color = dot, fontSize = 13.sp,
                fontWeight = FontWeight.Medium)
        }

        // Centre: app name, always visible
        Text(
            text = "N I C O",
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 4.sp,
            modifier = Modifier.align(Alignment.Center).padding(top = 2.dp),
        )

        // Right: battery icon + debug toggle
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            if (state == ConnectionState.READY || state == ConnectionState.CAPTURING) {
                BatteryIcon(level = battery)
            }
            Icon(
                imageVector = Icons.Default.Info,
                contentDescription = "Debug info",
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onDebugClick),
            )
        }
    }
}

// ── Debug overlay ───────────────────────────────────────────────────────────────

@Composable
private fun DebugOverlay(
    info: CameraDebugInfo,
    connectionState: ConnectionState,
    onClose: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val report = remember(info, connectionState) { buildDebugReport(info, connectionState) }

    // Full-screen scrim; tap outside the card to dismiss.
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xCC000000))
            .clickable(onClick = onClose),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
                // Swallow taps on the card so they don't dismiss via the scrim.
                .clickable(enabled = false) {}
                .padding(16.dp),
        ) {
            Text(
                text = "DEBUG",
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 2.sp,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = report,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                lineHeight = 16.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
            )
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = { clipboard.setText(AnnotatedString(report)) }) {
                    Text("Copy")
                }
                Spacer(Modifier.size(8.dp))
                TextButton(onClick = onClose) {
                    Text("Close")
                }
            }
        }
    }
}

private fun buildDebugReport(info: CameraDebugInfo, connectionState: ConnectionState): String {
    val sb = StringBuilder()
    sb.appendLine("NICO debug report")
    sb.appendLine("State: $connectionState")
    sb.appendLine("Camera: ${info.friendlyName.ifEmpty { "(unrecognised)" }}")
    sb.appendLine("Model (raw PTP): ${info.modelRaw.ifEmpty { "—" }}")
    sb.appendLine("Recognised model: ${if (info.recognized) "yes" else "no"}")
    sb.appendLine("Capture path: ${if (info.supportsNikonCapture) "Nikon 0x9207" else "generic 0x100E"}")
    sb.appendLine("Control mode (0x90C2): ${if (info.supportsControlMode) "supported" else "no"}")
    sb.appendLine("Live view (0x9201): ${if (info.supportsLiveView) "supported" else "no"}")
    sb.appendLine("Operations: ${info.operationsHex.ifEmpty { "—" }}")
    sb.appendLine()
    sb.appendLine("Log:")
    if (info.log.isEmpty()) {
        sb.appendLine("  (empty)")
    } else {
        info.log.forEach { sb.appendLine("  $it") }
    }
    return sb.toString().trimEnd()
}

@Composable
private fun BatteryIcon(level: Int, modifier: Modifier = Modifier) {
    val filledSegments = when {
        level >= 67 -> 3
        level >= 34 -> 2
        level >= 10 -> 1
        else -> 0
    }
    val tint = when {
        level < 15 -> ColorRed
        level < 30 -> AccentYellow
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Canvas(modifier = modifier.size(28.dp, 12.dp)) {
        val stroke = 1.5f.dp.toPx()
        val nubW = 3.dp.toPx()
        val nubH = size.height * 0.45f
        val bodyW = size.width - nubW
        val bodyH = size.height

        rotate(180f) {
            // Outlined body
            drawRoundRect(
                color = tint,
                size = Size(bodyW, bodyH),
                cornerRadius = CornerRadius(2.dp.toPx()),
                style = Stroke(stroke),
            )
            // Solid nub (now on the left after 180° rotation)
            drawRoundRect(
                color = tint,
                topLeft = Offset(bodyW, (bodyH - nubH) / 2f),
                size = Size(nubW, nubH),
                cornerRadius = CornerRadius(1.dp.toPx()),
            )

            // Inner area — padding matches the horizontal gap between segments for uniform spacing
            val gap    = 1.5f.dp.toPx()
            val innerR = bodyW - gap
            val innerB = bodyH - gap
            val innerW = innerR - gap
            val innerH = innerB - gap
            val slant  = innerH * 0.55f

            // W  = the equal reference width (outer wide-end = middle = inner wide-end)
            // Outer segments use baseW at their narrow end; corner fill brings them up to W.
            //   W      = (innerW − 2·gap + slant) / 3
            //   baseW  = W − slant
            // Verify: baseW + gap + W + gap + W = baseW + 2W + 2·gap
            //       = (W−slant) + 2W + 2·gap = 3W − slant + 2·gap = innerW  ✓
            val w     = (innerW - 2f * gap + slant) / 3f
            val baseW = w - slant

            // Segment start positions (non-uniform because outer segs are narrower)
            val p1 = gap + baseW + gap
            val p2 = p1 + w + gap

            clipRect(gap, gap, innerR, innerB) {
                listOf(gap to baseW, p1 to w, p2 to baseW).forEachIndexed { i, (bx, bw) ->
                    val path = Path().apply {
                        moveTo(bx,                                  innerB)
                        lineTo(if (i == 2) innerR else bx + bw,    innerB)
                        lineTo(bx + bw + slant,                    gap)
                        lineTo(if (i == 0) bx else bx + slant,     gap)
                        close()
                    }
                    if (i < filledSegments) {
                        drawPath(path, color = tint)
                    } else {
                        drawPath(path, color = tint.copy(alpha = 0.3f), style = Stroke(stroke * 1.2f))
                    }
                }
            }
        }
    }
}

// ── Settings panel ────────────────────────────────────────────────────────────

@Composable
private fun SettingsPanel(
    uiState: CameraUiState,
    liveViewBitmap: ImageBitmap?,
    peakingOverlay: ImageBitmap?,
    peakingColor: Color,
    afAreaEnabled: Boolean,
    onPropertySelected: (Int, Int) -> Unit,
    onLiveViewToggle: () -> Unit,
    onFocusPeakingToggle: () -> Unit,
    onAfAreaSelected: (Float, Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        LiveViewArea(
            isActive = uiState.liveViewActive,
            bitmap = liveViewBitmap,
            peakingOverlay = peakingOverlay,
            peakingEnabled = uiState.focusPeakingEnabled,
            peakingColor = peakingColor,
            afAreaEnabled = afAreaEnabled,
            cameraName = uiState.cameraName,
            onToggle = onLiveViewToggle,
            onPeakingToggle = onFocusPeakingToggle,
            onAfAreaSelected = onAfAreaSelected,
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(20.dp))

        TileRow {
            EditableTile("MODE",    uiState.exposureModeDisplay, uiState.modeEdit,    onPropertySelected, Modifier.weight(1f))
            TileGap()
            EditableTile("ISO",     uiState.isoDisplay,          uiState.isoEdit,     onPropertySelected, Modifier.weight(1f))
            TileGap()
            EditableTile("FOCUS",   uiState.focusModeDisplay,    uiState.focusEdit,   onPropertySelected, Modifier.weight(1f))
            TileGap()
            EditableTile("WB",      uiState.wbDisplay,           uiState.wbEdit,      onPropertySelected, Modifier.weight(1f))
        }

        Spacer(Modifier.height(8.dp))

        TileRow {
            EditableTile("APERTURE", uiState.fNumberDisplay,      uiState.apertureEdit, onPropertySelected, Modifier.weight(1f))
            TileGap()
            EditableTile("SHUTTER",  uiState.shutterDisplay,      uiState.shutterEdit,  onPropertySelected, Modifier.weight(1f))
            TileGap()
            EditableTile("EV COMP",  uiState.exposureBiasDisplay, uiState.evCompEdit,   onPropertySelected, Modifier.weight(1f))
            TileGap()
            EditableTile("METERING", uiState.meteringDisplay,     uiState.meteringEdit, onPropertySelected, Modifier.weight(1f))
        }
    }
}

// ── Release delay selector ────────────────────────────────────────────────────

@Composable
private fun ReleaseDelaySelector(
    selected: Int,
    onSelected: (Int) -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    SingleChoiceSegmentedButtonRow(modifier = modifier.fillMaxWidth()) {
        RELEASE_DELAYS.forEachIndexed { index, delay ->
            SegmentedButton(
                shape = SegmentedButtonDefaults.itemShape(index = index, count = RELEASE_DELAYS.size),
                onClick = { onSelected(delay) },
                selected = selected == delay,
                enabled = enabled,
                colors = SegmentedButtonDefaults.colors(
                    activeContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
                    activeContentColor = MaterialTheme.colorScheme.primary,
                    activeBorderColor = MaterialTheme.colorScheme.primary,
                    inactiveContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    inactiveContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    inactiveBorderColor = MaterialTheme.colorScheme.outlineVariant,
                    disabledActiveContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    disabledActiveContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                    disabledActiveBorderColor = MaterialTheme.colorScheme.outlineVariant,
                    disabledInactiveContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    disabledInactiveContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                    disabledInactiveBorderColor = MaterialTheme.colorScheme.outlineVariant,
                ),
                icon = {},
            ) {
                Text(
                    text = if (delay == 0) "OFF" else "${delay}s",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

// ── Live view ─────────────────────────────────────────────────────────────────

@Composable
private fun LiveViewArea(
    isActive: Boolean,
    bitmap: ImageBitmap?,
    peakingOverlay: ImageBitmap?,
    peakingEnabled: Boolean,
    peakingColor: Color,
    afAreaEnabled: Boolean,
    cameraName: String,
    onToggle: () -> Unit,
    onPeakingToggle: () -> Unit,
    onAfAreaSelected: (Float, Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    var tapNorm by remember { mutableStateOf<Offset?>(null) }
    LaunchedEffect(tapNorm) {
        if (tapNorm != null) {
            delay(2_000.milliseconds)
            tapNorm = null
        }
    }
    Column(modifier = modifier) {
        // Header: LIVE VIEW label left · camera name centred · visibility button right
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 6.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                text = "LIVE VIEW",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 9.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.2.sp,
            )
            if (cameraName.isNotEmpty()) {
                Text(
                    text = cameraName,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 1.sp,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.align(Alignment.CenterEnd),
            ) {
                // Focus-peaking toggle — only meaningful while live view is running.
                // Shares a fixed height with the live-view toggle so the two pills match.
                if (isActive) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .height(30.dp)
                            .clip(RoundedCornerShape(10.dp))
                            // Solid chip in the peaking colour when active, with a neutral
                            // outline + contrast-picked label so light colours (e.g. white)
                            // stay visible in light theme.
                            .border(
                                width = 1.dp,
                                color = MaterialTheme.colorScheme.outline,
                                shape = RoundedCornerShape(10.dp),
                            )
                            .background(if (peakingEnabled) peakingColor.copy(alpha = 0.5f) else Color.Transparent)
                            .clickable(onClick = onPeakingToggle)
                            .padding(horizontal = 8.dp),
                    ) {
                        Text(
                            text = "PEAK",
                            color = when {
                                !peakingEnabled -> MaterialTheme.colorScheme.onSurfaceVariant
                                peakingColor.luminance() > 0.5f -> Color(0xFF111111)
                                else -> Color.White
                            },
                            fontSize = 9.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 1.sp,
                        )
                    }
                }

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .height(30.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .border(
                            width = 1.dp,
                            color = if (isActive) AccentYellow.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outline,
                            shape = RoundedCornerShape(10.dp),
                        )
                        .background(if (isActive) AccentYellow.copy(alpha = 0.15f) else Color.Transparent)
                        .clickable(onClick = onToggle)
                        .padding(horizontal = 10.dp),
                ) {
                    Icon(
                        imageVector = if (isActive) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                        contentDescription = if (isActive) "Stop live view" else "Start live view",
                        tint = if (isActive) AccentYellow else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
        }

        // Image area — 3:2 landscape aspect ratio (height = width / 1.5)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(3f / 2f)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF0C0C0C)),
            contentAlignment = Alignment.Center,
        ) {
            when {
                isActive && bitmap != null -> {
                    Image(
                        bitmap = bitmap,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            // Tap-to-focus is off in Manual Focus mode (camera ignores it).
                            .then(
                                if (afAreaEnabled) Modifier.pointerInput(onAfAreaSelected) {
                                    detectTapGestures { offset ->
                                        val normX = offset.x / size.width
                                        val normY = offset.y / size.height
                                        tapNorm = Offset(normX, normY)
                                        onAfAreaSelected(normX, normY)
                                    }
                                } else Modifier
                            ),
                    )
                    // Focus-peaking overlay — same aspect ratio + ContentScale.Fit as the
                    // base frame, so its edge marks land exactly over the sharp regions.
                    // FilterQuality.None keeps the upscaled edge marks crisp.
                    if (peakingEnabled && peakingOverlay != null) {
                        Image(
                            bitmap = peakingOverlay,
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            filterQuality = FilterQuality.None,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                isActive -> CircularProgressIndicator(
                    color = AccentYellow,
                    modifier = Modifier.size(28.dp),
                    strokeWidth = 2.dp,
                )
                else -> Icon(
                    imageVector = Icons.Default.PhotoCamera,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                    modifier = Modifier.size(52.dp),
                )
            }
            tapNorm?.let { norm ->
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val cx = norm.x * size.width
                    val cy = norm.y * size.height
                    val half = size.minDimension * 0.08f
                    val arm = half * 0.45f
                    val sw = 2.dp.toPx()
                    listOf(-1f, 1f).forEach { sx ->
                        listOf(-1f, 1f).forEach { sy ->
                            val bx = cx + sx * half
                            val by = cy + sy * half
                            drawLine(AccentYellow, Offset(bx - sx * arm, by), Offset(bx, by), strokeWidth = sw)
                            drawLine(AccentYellow, Offset(bx, by - sy * arm), Offset(bx, by), strokeWidth = sw)
                        }
                    }
                }
            }
        }
    }
}

// ── Idle / error panel ────────────────────────────────────────────────────────

@Composable
private fun IdlePanel(uiState: CameraUiState, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Text(
            text = "N I C O",
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 5.sp,
        )
        Text(
            text = "NIKON CONTROL",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 22.sp,
            fontWeight = FontWeight.ExtraLight,
            letterSpacing = 6.sp,
        )

        when (uiState.connectionState) {
            ConnectionState.CONNECTING -> {
                CircularProgressIndicator(
                    color = AccentYellow,
                    modifier = Modifier.size(36.dp),
                    strokeWidth = 2.dp,
                )
                Text(
                    "Opening PTP session…",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                )
            }
            ConnectionState.USB_CONNECTED -> {
                CircularProgressIndicator(
                    color = AccentYellow,
                    modifier = Modifier.size(36.dp),
                    strokeWidth = 2.dp,
                )
                Text(
                    "Switch camera on…",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                )
            }
            ConnectionState.ERROR -> {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.errorContainer)
                        .padding(16.dp),
                ) {
                    Text(
                        text = uiState.errorMessage ?: "Unknown error",
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = "Disconnect the camera, ensure USB mode is PTP/MTP, then reconnect.",
                        color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.75f),
                        fontSize = 11.sp,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            else -> {
                Text(
                    text = "Connect the camera via USB-C OTG\nSet USB mode to PTP/MTP on camera",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}


