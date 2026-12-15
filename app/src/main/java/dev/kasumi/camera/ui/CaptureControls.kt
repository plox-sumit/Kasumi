package dev.kasumi.camera.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kasumi.camera.camera.CaptureMode

private val ShutterSize = 80.dp
private val ControlShape = RoundedCornerShape(10.dp)

/** The only controls that stay on screen when the eye is closed. */
@Composable
fun CaptureControls(
    mode: CaptureMode,
    isRecording: Boolean,
    onMode: (CaptureMode) -> Unit,
    onShutter: () -> Unit,
    onFlip: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
        AnimatedVisibility(
            visible = !isRecording,
            modifier = Modifier.align(Alignment.CenterStart),
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            ModeSwitch(mode, onMode)
        }
        ShutterButton(mode, isRecording, onShutter, Modifier.align(Alignment.Center))
        AnimatedVisibility(
            visible = !isRecording,
            modifier = Modifier.align(Alignment.CenterEnd),
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            FlipButton(onFlip)
        }
    }
}

/** Photo and video as a short list. The chosen one is bright. */
@Composable
private fun ModeSwitch(mode: CaptureMode, onMode: (CaptureMode) -> Unit) {
    Column(Modifier.glass(ControlShape).padding(vertical = 2.dp)) {
        ModeRow(CaptureMode.Photo, "[ o ]", mode, onMode)
        ModeRow(CaptureMode.Video, "[ > ]", mode, onMode)
    }
}

@Composable
private fun ModeRow(mode: CaptureMode, glyph: String, selected: CaptureMode, onMode: (CaptureMode) -> Unit) {
    val isSelected = mode == selected
    val color by animateColorAsState(if (isSelected) Palette.Paper else Palette.PaperDim, label = "mode")
    Row(
        modifier = Modifier
            .press(mode.name) { onMode(mode) }
            .height(40.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Glyph(glyph, color = if (isSelected) Palette.Ascii else Palette.AsciiDim, size = 14.sp)
        Label(mode.name, color = color, size = 15.sp, weight = if (isSelected) FontWeight.Bold else FontWeight.Medium)
    }
}

@Composable
private fun FlipButton(onFlip: () -> Unit) {
    Column(
        modifier = Modifier
            .press("Flip camera", onClick = onFlip)
            .glass(ControlShape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Glyph("(/\\)", size = 16.sp)
        Label("flip cam", color = Palette.PaperDim, size = 11.sp)
    }
}

/** A disc in an amber ring. It turns red for video, and shrinks to a rounded square while recording. */
@Composable
private fun ShutterButton(
    mode: CaptureMode,
    isRecording: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val innerSize by animateDpAsState(if (isRecording) 32.dp else 64.dp, smoothSpring(), label = "size")
    val corner by animateFloatAsState(if (isRecording) 28f else 50f, smoothSpring(), label = "corner")
    val color by animateColorAsState(
        if (mode == CaptureMode.Video) Palette.Record else Palette.Paper,
        label = "color",
    )
    // Trigger a still on touch-down. Keep click semantics for keyboards and accessibility.
    val shutter by rememberUpdatedState(onClick)
    val touch = if (mode == CaptureMode.Photo) Modifier.pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown().consume()
            shutter()
        }
    } else Modifier
    Box(
        modifier = modifier
            .press(if (isRecording) "Stop recording" else "Shutter", onClick = onClick)
            .then(touch)
            .size(ShutterSize)
            .border(3.dp, Palette.Glow, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(innerSize)
                .background(color, RoundedCornerShape(corner.toInt())),
        )
    }
}
