package dev.kasumi.camera.ui

import android.graphics.PointF
import android.util.Size
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.AndroidExternalSurface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.kasumi.camera.CameraState
import dev.kasumi.camera.CameraViewModel
import dev.kasumi.camera.camera.CaptureRatio
import dev.kasumi.camera.gl.SPOT_SIZE
import dev.kasumi.camera.gl.ViewFrame
import kotlin.math.roundToInt

/** The space that the capture controls use at the bottom. A short viewfinder is centred above it. */
private val ControlsHeight = 132.dp
private val TopBarHeight = 64.dp
private val ViewfinderRadius = 12.dp

/** The space beside a framed preview. It leaves room for the corner marks. */
private val FrameMargin = 20.dp
private val FrameMarkArm = 12.dp

/**
 * The GPU draws the preview in its frame. Compose covers everything around it with black, animates the
 * frame, and draws the [grid] and the marks on top. The animated values are read outside composition, so
 * a moving frame doesn't recompose anything.
 *
 * The amber frame around the preview stops at [frameLimit], in pixels from the top of the screen, so it
 * doesn't show through the controls at the bottom. It also leaves out [frameGap], where the buttons at the
 * top are.
 */
@Composable
fun Viewfinder(
    viewModel: CameraViewModel,
    state: CameraState,
    screen: Size,
    grid: Grid,
    flip: GridFlip,
    frameLimit: () -> Float,
    frameGap: () -> Rect,
) {
    AndroidExternalSurface(Modifier.fillMaxSize()) {
        onSurface { surface, width, height ->
            viewModel.attachScreen(surface, width, height)
            surface.onChanged { newWidth, newHeight -> viewModel.attachScreen(this, newWidth, newHeight) }
            surface.onDestroyed { viewModel.detachScreen() }
        }
    }

    val safeTop = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()
    val safeBottom = WindowInsets.safeDrawing.asPaddingValues().calculateBottomPadding()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val isFull = state.ratio == CaptureRatio.Full
        val aspect = state.ratio.portrait(screen).toFloat()
        val targetWidth = if (isFull) maxWidth else minOf(maxWidth - FrameMargin * 2, maxHeight * aspect)
        val targetHeight = if (isFull) maxHeight else targetWidth / aspect
        val targetTop = if (isFull) {
            0.dp
        } else {
            viewfinderTop(targetHeight, maxHeight, safeTop, safeBottom + ControlsHeight)
        }
        val width = animateDpAsState(targetWidth, smoothSpring(), label = "width")
        val height = animateDpAsState(targetHeight, smoothSpring(), label = "height")
        val top = animateDpAsState(targetTop, smoothSpring(), label = "top")
        val radius = animateDpAsState(if (isFull) 0.dp else ViewfinderRadius, smoothSpring(), label = "radius")

        val density = LocalDensity.current
        val screenWidth = maxWidth
        LaunchedEffect(density, screenWidth) {
            snapshotFlow {
                with(density) {
                    ViewFrame(
                        left = ((screenWidth - width.value) / 2).toPx(),
                        top = top.value.toPx(),
                        width = width.value.toPx(),
                        height = height.value.toPx(),
                    )
                }
            }.collect { viewModel.setViewFrame(it) }
        }

        // Everything outside the preview is solid black. The controls draw on top of it.
        Canvas(Modifier.fillMaxSize()) {
            val frameWidth = width.value.roundToPx()
            val frameHeight = height.value.roundToPx()
            val left = ((size.width.roundToInt() - frameWidth) / 2).toFloat()
            val frameTop = top.value.roundToPx().toFloat()
            val corner = CornerRadius(radius.value.coerceAtLeast(0.dp).toPx())
            val outside = Path().apply {
                fillType = PathFillType.EvenOdd
                addRect(size.toRect())
                addRoundRect(RoundRect(left, frameTop, left + frameWidth, frameTop + frameHeight, corner))
            }
            drawPath(outside, Color.Black)
            // Full has no outside, so it has no frame.
            if (!isFull) {
                val gap = frameGap()
                clipRect(gap.left, gap.top, gap.right, gap.bottom, ClipOp.Difference) {
                    clipRect(bottom = frameLimit()) {
                        drawFrame(Rect(left, frameTop, left + frameWidth, frameTop + frameHeight))
                    }
                }
            }
        }

        Box(
            Modifier
                .layout { measurable, constraints ->
                    val frame = measurable.measure(
                        Constraints.fixed(width.value.roundToPx(), height.value.roundToPx()),
                    )
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        frame.place((constraints.maxWidth - frame.width) / 2, top.value.roundToPx())
                    }
                }
                .graphicsLayer {
                    shape = RoundedCornerShape(radius.value.coerceAtLeast(0.dp))
                    clip = true
                }
                .semantics { contentDescription = "Viewfinder" }
                .pointerInput(viewModel) {
                    detectTapGestures { viewModel.meterAt(PointF(it.x / size.width, it.y / size.height)) }
                },
        ) {
            Spacer(Modifier.fillMaxSize().gridLines(grid, flip, Palette.Paper.copy(alpha = 0.5f), 1.dp))
            MeterMark(state.meterPoint)
            ShutterBlink(state.shotCount)
        }
    }
}

/** A thin amber edge around the preview, with a white cross at each corner. */
private fun DrawScope.drawFrame(frame: Rect) {
    val stroke = 1.dp.toPx()
    val arm = FrameMarkArm.toPx()
    drawRect(Palette.Glow, frame.topLeft, frame.size, style = Stroke(stroke))
    listOf(frame.topLeft, frame.topRight, frame.bottomLeft, frame.bottomRight).forEach { corner ->
        drawLine(Palette.Paper, corner - Offset(arm, 0f), corner + Offset(arm, 0f), stroke)
        drawLine(Palette.Paper, corner - Offset(0f, arm), corner + Offset(0f, arm), stroke)
    }
}

/** Centres the frame between the top bar and the controls. A tall frame starts below the cutout instead. */
private fun viewfinderTop(height: Dp, screenHeight: Dp, safeTop: Dp, controls: Dp): Dp {
    val top = safeTop + TopBarHeight
    val free = screenHeight - controls - top - height
    return if (free > 0.dp) top + free / 2 else minOf(safeTop, screenHeight - height).coerceAtLeast(0.dp)
}

/** A circle as wide as the metered area. */
@Composable
private fun MeterMark(point: PointF?) {
    val scale = remember { Animatable(1f) }
    LaunchedEffect(point) {
        if (point != null) {
            scale.snapTo(1.5f)
            scale.animateTo(1f, smoothSpring())
        }
    }
    if (point == null) return
    Canvas(Modifier.fillMaxSize()) {
        val middle = Offset(size.width * point.x, size.height * point.y)
        val radius = size.width * SPOT_SIZE / 2 * scale.value
        drawCircle(Palette.Glow, radius, middle, style = Stroke(1.2.dp.toPx()))
        drawCircle(Palette.Glow, 1.8.dp.toPx(), middle)
    }
}

@Composable
private fun ShutterBlink(shotCount: Int) {
    val opacity = remember { Animatable(0f) }
    LaunchedEffect(shotCount) {
        if (shotCount > 0) {
            opacity.snapTo(0.7f)
            opacity.animateTo(0f, tween(240))
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        if (opacity.value > 0f) drawRect(Color.Black, alpha = opacity.value)
    }
}
