package com.haecksenwerk.nico.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.haecksenwerk.nico.ui.theme.AccentYellow
import kotlin.math.abs

// MF focus sensitivity = drive steps per wheel notch, ordered Low → Medium → High.
// Matches the values persisted in NicoSettings.mfStepWidth.
internal val MF_SENS_LEVELS = listOf(60, 300, 1200)

// ── MF sensitivity selector ───────────────────────────────────────────────────
// Circular control next to the MF wheel (diameter = wheel height).  Ascending bars
// show the current level (Low/Med/High); tapping cycles to the next.
@Composable
internal fun MfSensButton(
    enabled: Boolean,
    stepWidth: Int,
    onSelect: (Int) -> Unit,
) {
    // Nearest match so a legacy persisted step width still maps to a sensible level.
    val index = MF_SENS_LEVELS.indices.minByOrNull { abs(MF_SENS_LEVELS[it] - stepWidth) } ?: 1
    val level = index + 1                       // 1 (Low) … 3 (High)
    val inactive = MaterialTheme.colorScheme.onSurfaceVariant

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(52.dp)
            .clip(CircleShape)
            .background(
                if (enabled) MaterialTheme.colorScheme.surfaceContainerHigh
                else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.4f)
            )
            .then(
                if (enabled)
                    Modifier.clickable { onSelect(MF_SENS_LEVELS[(index + 1) % MF_SENS_LEVELS.size]) }
                else Modifier
            ),
    ) {
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            listOf(8.dp, 13.dp, 18.dp).forEachIndexed { i, barHeight ->
                Box(
                    modifier = Modifier
                        .width(5.dp)
                        .height(barHeight)
                        .clip(RoundedCornerShape(1.5.dp))
                        .background(
                            if (i < level && enabled) AccentYellow
                            else inactive.copy(alpha = if (enabled) 0.3f else 0.15f)
                        ),
                )
            }
        }
    }
}
