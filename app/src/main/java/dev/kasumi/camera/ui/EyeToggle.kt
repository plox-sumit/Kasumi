package dev.kasumi.camera.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlinx.coroutines.launch

private val TrackWidth = 84.dp
private val TrackPadding = 4.dp
private val ThumbSize = 40.dp
private const val FLICK_VELOCITY = 600f

/** A slider switch. Its thumb reads (-) when closed, and turns amber with (o) as it moves right. Tap it or drag it. */
@Composable
fun EyeToggle(isOpen: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    val openness = remember { Animatable(if (isOpen) 1f else 0f) }
    val travel = with(LocalDensity.current) { (TrackWidth - ThumbSize - TrackPadding * 2).toPx() }
    val dragState = rememberDraggableState { delta ->
        scope.launch { openness.snapTo((openness.value + delta / travel).coerceIn(0f, 1f)) }
    }

    LaunchedEffect(isOpen) { openness.animateTo(if (isOpen) 1f else 0f, smoothSpring()) }

    Box(
        modifier = modifier
            .size(TrackWidth, ThumbSize + TrackPadding * 2)
            .glass(RoundedCornerShape(10.dp))
            .semantics { contentDescription = "All controls" }
            .draggable(
                state = dragState,
                orientation = Orientation.Horizontal,
                onDragStopped = { velocity ->
                    val shouldOpen = if (abs(velocity) > FLICK_VELOCITY) velocity > 0 else openness.value > 0.5f
                    onChange(shouldOpen)
                    openness.animateTo(if (shouldOpen) 1f else 0f, smoothSpring(), velocity / travel)
                },
            )
            .toggleable(
                value = isOpen,
                interactionSource = null,
                indication = null,
                role = Role.Switch,
                onValueChange = onChange,
            )
            .padding(TrackPadding),
    ) {
        Box(
            modifier = Modifier
                .graphicsLayer { translationX = openness.value * travel }
                .size(ThumbSize)
                .drawBehind {
                    val fill = lerp(Palette.Paper.copy(alpha = 0.16f), Palette.Glow, openness.value)
                    drawRoundRect(fill, cornerRadius = CornerRadius(7.dp.toPx()))
                },
            contentAlignment = Alignment.Center,
        ) {
            Glyph(
                glyph = if (openness.value > 0.5f) "(o)" else "(-)",
                color = lerp(Palette.Ascii, Palette.Ink, openness.value),
                size = 14.sp,
            )
        }
    }
}
