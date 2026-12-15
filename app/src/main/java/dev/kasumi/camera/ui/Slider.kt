package dev.kasumi.camera.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * A slider that fills from 0. It moves by as much as the finger does, so touching it never makes the
 * value jump. The thumb's position is only read while drawing, so a drag doesn't wait for anything else.
 */
@Composable
fun Slider(
    description: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
    height: Dp,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val currentOnChange by rememberUpdatedState(onChange)
    var position by remember { mutableFloatStateOf(value) }
    var isDragging by remember { mutableStateOf(false) }
    var width by remember { mutableIntStateOf(1) }
    val span = range.endInclusive - range.start

    LaunchedEffect(value, isDragging) { if (!isDragging) position = value }

    val dragState = rememberDraggableState { delta ->
        val before = position
        position = (before + delta / width * span).coerceIn(range)
        if (before * position < 0f || position == 0f && before != 0f) {
            haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
        }
        currentOnChange(position)
    }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .onSizeChanged { width = it.width.coerceAtLeast(1) }
            .semantics {
                contentDescription = description
                progressBarRangeInfo = ProgressBarRangeInfo(value, range)
                setProgress {
                    currentOnChange(it.coerceIn(range))
                    true
                }
            }
            .draggable(
                state = dragState,
                orientation = Orientation.Horizontal,
                startDragImmediately = false,
                onDragStarted = { isDragging = true },
                onDragStopped = { isDragging = false },
            ),
    ) {
        val inset = 9.dp.toPx()
        fun at(amount: Float) = Offset(inset + (size.width - 2 * inset) * (amount - range.start) / span, center.y)
        val zero = at(0f.coerceIn(range))
        val thumb = at(position)
        val line = 2.4.dp.toPx()
        drawLine(Palette.Paper.copy(alpha = 0.2f), at(range.start), at(range.endInclusive), line, StrokeCap.Round)
        drawCircle(Palette.Paper.copy(alpha = 0.5f), 2.dp.toPx(), zero)
        drawLine(Palette.Glow, zero, thumb, line, StrokeCap.Round)
        drawCircle(if (position == 0f) Palette.Paper else Palette.Glow, 7.dp.toPx(), thumb)
    }
}
