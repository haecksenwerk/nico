package com.haecksenwerk.nico.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.haecksenwerk.nico.camera.EditableProperty
import com.haecksenwerk.nico.ui.theme.AccentYellow
import kotlin.math.abs
import kotlin.math.roundToInt

// ── Info-panel tile row helpers ───────────────────────────────────────────────

@Composable
internal fun TileRow(content: @Composable () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth()) {
        content()
    }
}

@Composable
internal fun TileGap() {
    Spacer(Modifier.width(8.dp))
}

// ── Generic editable info-panel tile ──────────────────────────────────────────

@Composable
internal fun EditableTile(
    label: String,
    value: String,
    editProp: EditableProperty,
    onPropertySelected: (propCode: Int, index: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current

    var inEditMode by remember { mutableStateOf(false) }
    var pendingIndex by remember { mutableIntStateOf(0) }

    val displayValue = if (inEditMode && editProp.displayValues.isNotEmpty())
        editProp.displayValues.getOrElse(pendingIndex) { value }
    else value

    // Picker: 5 visible slots at 44 dp each; gesture step is 20 dp per index for
    // comfortable reach without needing a full-screen swipe.
    val slotDp = 44.dp
    val dragStepDp = 20.dp
    val pickerOffsetPx = with(density) { (slotDp * 5 + 8.dp).roundToPx() }

    Box(modifier = modifier.aspectRatio(3f / 2f)) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(8.dp))
                .background(if (inEditMode) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surfaceContainerHigh)
                .padding(horizontal = 6.dp, vertical = 4.dp)
                .pointerInput(editProp.displayValues, editProp.currentIndex) {
                    if (editProp.displayValues.isEmpty()) return@pointerInput
                    val stepPx = dragStepDp.toPx()
                    val startIndex = editProp.currentIndex

                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)

                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        inEditMode = true
                        pendingIndex = startIndex

                        var prevPos = down.position
                        val startX = down.position.x
                        var cumulativeY = 0f
                        var cancelled = false

                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val ch = event.changes.find { it.id == down.id } ?: break
                                if (!ch.pressed) break

                                cumulativeY += ch.position.y - prevPos.y
                                prevPos = ch.position
                                ch.consume()

                                if (abs(ch.position.x - startX) > size.width.toFloat()) {
                                    cancelled = true
                                    break
                                }

                                // Drag down → higher index (larger f-number / slower shutter …)
                                val indexDelta = (cumulativeY / stepPx).roundToInt()
                                pendingIndex = (startIndex + indexDelta)
                                    .coerceIn(0, editProp.displayValues.lastIndex)
                            }
                        } finally {
                            if (!cancelled && pendingIndex != startIndex) {
                                onPropertySelected(editProp.propCode, pendingIndex)
                            }
                            inEditMode = false
                            pendingIndex = startIndex
                        }
                    }
                },
        ) {
            Text(
                text = label,
                color = if (inEditMode) AccentYellow else MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 9.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.2.sp,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = displayValue,
                color = if (inEditMode) AccentYellow else MaterialTheme.colorScheme.onSurface,
                fontSize = 16.sp,
                fontWeight = FontWeight.Light,
                textAlign = TextAlign.Center,
            )
        }

        if (inEditMode && editProp.displayValues.isNotEmpty()) {
            Popup(
                alignment = Alignment.TopCenter,
                offset = IntOffset(0, -pickerOffsetPx),
                properties = PopupProperties(clippingEnabled = false),
            ) {
                PickerWheel(labels = editProp.displayValues, selectedIndex = pendingIndex)
            }
        }
    }
}

@Composable
private fun PickerWheel(labels: List<String>, selectedIndex: Int) {
    val slotH = 44.dp

    val pickerBg = MaterialTheme.colorScheme.surfaceContainerHighest
    val pickerSelection = MaterialTheme.colorScheme.surfaceVariant
    Box(
        modifier = Modifier
            .width(130.dp)
            .height(slotH * 5)
            .clip(RoundedCornerShape(12.dp))
            .background(pickerBg),
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .height(slotH)
                .background(pickerSelection),
        )

        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            for (relIdx in -2..2) {
                val absIdx = selectedIndex + relIdx
                val dist = abs(relIdx)
                val itemAlpha = when (dist) { 0 -> 1f; 1 -> 0.55f; else -> 0.2f }
                val textSize = when (dist) { 0 -> 17.sp; 1 -> 13.sp; else -> 11.sp }
                val textColor = if (dist == 0) AccentYellow else MaterialTheme.colorScheme.onSurface

                Box(
                    modifier = Modifier.height(slotH).fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = labels.getOrElse(absIdx) { "" },
                        color = textColor,
                        fontSize = textSize,
                        fontWeight = if (dist == 0) FontWeight.Medium else FontWeight.Light,
                        modifier = Modifier.alpha(itemAlpha),
                    )
                }
            }
        }
    }
}
