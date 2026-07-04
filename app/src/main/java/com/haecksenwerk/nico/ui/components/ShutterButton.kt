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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.haecksenwerk.nico.ui.theme.AccentYellow

// ── Shutter button ────────────────────────────────────────────────────────────
@Composable
internal fun ShutterButton(
    enabled: Boolean,
    capturing: Boolean,
    countdown: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.size(80.dp),
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = AccentYellow,
            contentColor = Color(0xFF111111),
            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
        contentPadding = PaddingValues(0.dp),
        elevation = null,
    ) {
        when {
            countdown > 0 -> {
                Text(
                    text = "$countdown",
                    color = Color(0xFF111111),
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            capturing -> {
                CircularProgressIndicator(
                    color = Color(0xFF111111),
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp,
                )
            }
            else -> {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(
                            if (enabled) Color(0xFF111111).copy(alpha = 0.2f)
                            else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f)
                        ),
                )
            }
        }
    }
}
