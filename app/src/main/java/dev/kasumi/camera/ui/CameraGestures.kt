package dev.kasumi.camera.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.abs

private val SwipeDistance = 56.dp

/** Stops taps between the controls on a panel from reaching the viewfinder behind it. */
fun Modifier.blockTaps() = pointerInput(Unit) {}

/**
 * Two fingers zoom, and a three-finger swipe in any direction calls [onSwipe]. It sees touches before
 * the panels do, so both gestures work anywhere on the screen.
 */
@Composable
fun Modifier.cameraGestures(onZoom: (Float) -> Unit, onSwipe: () -> Unit): Modifier {
    val currentOnZoom by rememberUpdatedState(onZoom)
    val currentOnSwipe by rememberUpdatedState(onSwipe)
    return pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var pendingZoom = 1f
            var isZooming = false
            var isSwipe = false
            var hasSwiped = false
            var travel = Offset.Zero

            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val fingers = event.changes.count { it.pressed }
                when {
                    fingers >= 3 -> {
                        isSwipe = true
                        travel += event.calculatePan()
                        if (!hasSwiped && travel.getDistance() > SwipeDistance.toPx()) {
                            hasSwiped = true
                            currentOnSwipe()
                        }
                    }
                    fingers == 2 && !isSwipe -> {
                        // Waiting for real movement gives a third finger time to land.
                        pendingZoom *= event.calculateZoom()
                        val movement = abs(1 - pendingZoom) * event.calculateCentroidSize(useCurrent = false)
                        if (isZooming || movement > viewConfiguration.touchSlop) {
                            isZooming = true
                            currentOnZoom(pendingZoom)
                            pendingZoom = 1f
                        }
                    }
                }
                if (fingers >= 2 || isZooming || isSwipe) event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
        }
    }
}
