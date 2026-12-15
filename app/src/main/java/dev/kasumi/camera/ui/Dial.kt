package dev.kasumi.camera.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

private val StopSpacing = 9.dp
private const val MAJOR_EVERY = 5

/** A ruler that slides under a fixed marker. It ticks at each stop, and it follows [index] when not dragged. */
@Composable
fun Dial(
    description: String,
    count: Int,
    index: Int,
    onChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    stopSpacing: Dp = StopSpacing,
) {
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val spacing = with(LocalDensity.current) { stopSpacing.toPx() }
    val currentOnChange by rememberUpdatedState(onChange)
    val position = remember { Animatable(index.toFloat()) }
    var isDragging by remember { mutableStateOf(false) }

    LaunchedEffect(index, isDragging) {
        if (!isDragging) position.animateTo(index.toFloat(), smoothSpring())
    }

    val dragState = rememberDraggableState { delta ->
        scope.launch {
            val before = position.value.roundToInt()
            position.snapTo((position.value - delta / spacing).coerceIn(0f, (count - 1).toFloat()))
            val after = position.value.roundToInt()
            if (after != before) {
                haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
                currentOnChange(after)
            }
        }
    }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(Dimens.TouchTarget)
            .semantics { contentDescription = description }
            .draggable(
                state = dragState,
                orientation = Orientation.Horizontal,
                onDragStarted = { isDragging = true },
                onDragStopped = { isDragging = false },
            ),
    ) {
        val reach = ceil(center.x / spacing).toInt()
        val middle = position.value.roundToInt()
        for (stop in (middle - reach).coerceAtLeast(0)..(middle + reach).coerceAtMost(count - 1)) {
            val x = center.x + (stop - position.value) * spacing
            val fade = (1f - abs(x - center.x) / center.x).coerceIn(0f, 1f)
            val isMajor = stop % MAJOR_EVERY == 0
            val halfHeight = (if (isMajor) 8.dp else 5.dp).toPx()
            drawLine(
                color = Palette.Paper.copy(alpha = fade * if (isMajor) 0.85f else 0.45f),
                start = Offset(x, center.y - halfHeight),
                end = Offset(x, center.y + halfHeight),
                strokeWidth = 1.2.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
        drawLine(
            color = Palette.Glow,
            start = Offset(center.x, center.y - 13.dp.toPx()),
            end = Offset(center.x, center.y + 13.dp.toPx()),
            strokeWidth = 2.4.dp.toPx(),
            cap = StrokeCap.Round,
        )
    }
}
