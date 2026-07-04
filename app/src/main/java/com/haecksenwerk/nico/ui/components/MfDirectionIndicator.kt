package com.haecksenwerk.nico.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import com.haecksenwerk.nico.ui.theme.AccentYellow
import kotlin.math.abs

// ── MF focus-travel direction indicator ──────────────────────────────────────
// Circular control mirroring the sensitivity button on the other side of the wheel
// (diameter = wheel height). While the wheel is turned it animates a flow of
// chevrons: dial right (+1 = FAR) flows upward, dial left (-1 = NEAR) flows
// downward. Idle shows a dim centre dot.
@Composable
internal fun MfDirectionIndicator(
    enabled: Boolean,
    direction: Int,
    stepWidth: Int,
) {
    val active = enabled && direction != 0
    val inactive = MaterialTheme.colorScheme.onSurfaceVariant

    // Higher sensitivity drives focus faster per tick → chevrons flow faster. Milliseconds
    // for one chevron to advance by one spacing.
    val index = MF_SENS_LEVELS.indices.minByOrNull { abs(MF_SENS_LEVELS[it] - stepWidth) } ?: 1
    val periodMs = when (index) {
        0 -> 1500f      // Low
        1 -> 500f       // Medium
        else -> 160f    // High
    }

    // Drive the flow off the frame clock so the period unambiguously controls the speed
    // (and it freezes the instant the wheel goes idle).
    var phase by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(active, periodMs) {
        if (!active) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            phase = (phase + (now - last) / 1_000_000f / periodMs) % 1f
            last = now
        }
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(52.dp)
            .clip(CircleShape)
            .background(
                if (enabled) MaterialTheme.colorScheme.surfaceContainerHigh
                else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.4f)
            ),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            if (!active) {
                // Idle: a small dim dot signalling "no focus movement".
                drawCircle(
                    color = inactive.copy(alpha = if (enabled) 0.3f else 0.15f),
                    radius = 2.5.dp.toPx(),
                    center = Offset(cx, size.height / 2f),
                )
                return@Canvas
            }

            // dial right (FAR) → chevrons point up and flow up; dial left (NEAR) → down.
            val tipSign = if (direction > 0) -1f else 1f  // vertical offset of the chevron tip
            val hw = 6.5.dp.toPx()                        // chevron half-width
            val hh = 4.5.dp.toPx()                        // chevron half-height
            val stroke = 2.dp.toPx()
            val spacing = size.height / 4f                // a few chevrons so the flow is trackable
            val travel = phase * spacing * tipSign        // flows in the pointing direction

            // Conveyor of chevrons flowing vertically through the circle. Stay bright
            // across the middle and only fade in a small margin at the edges, so the eye
            // can track individual chevrons and read the flow speed.
            for (i in -1..5) {
                val y = i * spacing + travel
                val t = y / size.height
                if (t < 0f || t > 1f) continue
                val edge = 0.16f
                val alpha = when {
                    t < edge -> t / edge
                    t > 1f - edge -> (1f - t) / edge
                    else -> 1f
                }
                val tipY = y + tipSign * hh
                val baseY = y - tipSign * hh
                drawLine(AccentYellow.copy(alpha = alpha), Offset(cx - hw, baseY), Offset(cx, tipY), stroke, StrokeCap.Round)
                drawLine(AccentYellow.copy(alpha = alpha), Offset(cx, tipY), Offset(cx + hw, baseY), stroke, StrokeCap.Round)
            }
        }
    }
}
