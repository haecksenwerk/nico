package com.haecksenwerk.nico.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.haecksenwerk.nico.camera.FocusState
import com.haecksenwerk.nico.ui.theme.PastelGreen
import com.haecksenwerk.nico.ui.theme.PastelRed

// ── AF / focus button ─────────────────────────────────────────────────────────
@Composable
internal fun FocusButton(
    enabled: Boolean,
    focusState: FocusState,
    onClick: () -> Unit,
) {
    val color = if (focusState == FocusState.FOCUSED) PastelGreen else PastelRed
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(60.dp),
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = color,
            contentColor = Color(0xFF111111),
            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
        contentPadding = PaddingValues(0.dp),
        elevation = null,
    ) {
        when (focusState) {
            FocusState.FOCUSING -> CircularProgressIndicator(
                color = Color(0xFF111111),
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
            )
            else -> Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF111111).copy(alpha = if (enabled) 0.2f else 0f)),
            )
        }
    }
}
