package com.haecksenwerk.nico.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import com.haecksenwerk.nico.ptp.PtpConstants
import com.haecksenwerk.nico.ui.theme.AccentYellow

// ── MF focus wheel ────────────────────────────────────────────────────────────
@Composable
internal fun MfWheel(
    enabled: Boolean,
    onDrive: (direction: Int) -> Unit,
    onDirectionChange: (Int) -> Unit = {},
    nearLimit: Boolean = false,
    farLimit: Boolean = false,
    onDisabledTouch: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    var cumulativeDrag by remember { mutableFloatStateOf(0f) }
    var visualOffset by remember { mutableFloatStateOf(0f) }
    val tickColor = MaterialTheme.colorScheme.onSurfaceVariant
    val tickSpacingDp = 20.dp
    // Read live inside the long-running gesture handler without restarting it.
    val nearLimitState = rememberUpdatedState(nearLimit)
    val farLimitState = rememberUpdatedState(farLimit)

    Box(
        modifier = modifier
            .height(52.dp)
            .clip(RoundedCornerShape(26.dp))
            .background(
                if (enabled) MaterialTheme.colorScheme.surfaceContainerHigh
                else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.4f)
            )
            .pointerInput(enabled) {
                if (!enabled) {
                    // Disabled (camera in MF): report the touch so the caller can flash the hint.
                    detectTapGestures(onPress = { onDisabledTouch() })
                    return@pointerInput
                }
                val thresholdPx = tickSpacingDp.toPx()
                detectHorizontalDragGestures(
                    onDragEnd = { cumulativeDrag = 0f; onDirectionChange(0) },
                    onDragCancel = { cumulativeDrag = 0f; onDirectionChange(0) },
                ) { change, dragAmount ->
                    change.consume()
                    // At the near/far focus limit the wheel refuses to scroll further
                    // that way, so the ticks visibly stop turning. (drag+ = FAR, drag- = NEAR)
                    if ((dragAmount > 0f && farLimitState.value) || (dragAmount < 0f && nearLimitState.value)) {
                        cumulativeDrag = 0f
                        onDirectionChange(0)
                        return@detectHorizontalDragGestures
                    }
                    // Live focus-travel direction for the indicator: +1 FAR, -1 NEAR.
                    if (dragAmount != 0f) onDirectionChange(if (dragAmount > 0f) 1 else -1)
                    visualOffset += dragAmount
                    cumulativeDrag += dragAmount
                    while (cumulativeDrag >= thresholdPx) {
                        cumulativeDrag -= thresholdPx
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onDrive(PtpConstants.MF_DIRECTION_FAR)
                    }
                    while (cumulativeDrag <= -thresholdPx) {
                        cumulativeDrag += thresholdPx
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onDrive(PtpConstants.MF_DIRECTION_NEAR)
                    }
                }
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val tickSpacingPx = tickSpacingDp.toPx()
            val majorSpacingPx = tickSpacingPx * 4f

            val minorOffset = ((visualOffset % tickSpacingPx) + tickSpacingPx) % tickSpacingPx
            val majorOffset = ((visualOffset % majorSpacingPx) + majorSpacingPx) % majorSpacingPx

            var x = minorOffset - tickSpacingPx
            while (x <= size.width + tickSpacingPx) {
                drawLine(
                    color = tickColor.copy(alpha = if (enabled) 0.28f else 0.12f),
                    start = Offset(x, size.height * 0.32f),
                    end   = Offset(x, size.height * 0.68f),
                    strokeWidth = 1f,
                )
                x += tickSpacingPx
            }

            x = majorOffset - majorSpacingPx
            while (x <= size.width + majorSpacingPx) {
                drawLine(
                    color = tickColor.copy(alpha = if (enabled) 0.6f else 0.25f),
                    start = Offset(x, size.height * 0.15f),
                    end   = Offset(x, size.height * 0.85f),
                    strokeWidth = 1.5f,
                )
                x += majorSpacingPx
            }

            // Fixed centre notch
            drawLine(
                color = AccentYellow.copy(alpha = if (enabled) 1f else 0.4f),
                start = Offset(size.width / 2f, 0f),
                end   = Offset(size.width / 2f, size.height),
                strokeWidth = 2f,
            )
        }
    }
}
