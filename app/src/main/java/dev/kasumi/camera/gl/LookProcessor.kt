package dev.kasumi.camera.gl

import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.SurfaceTexture
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.Choreographer
import android.view.Surface
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import dev.kasumi.camera.camera.Metering
import dev.kasumi.camera.look.CubeLut
import dev.kasumi.camera.look.Look
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val TAG = "LookProcessor"
const val SCREEN_FRAME_RATE = 60f
private const val DETACH_TIMEOUT_MS = 500L

/**
 * When a frame should be shown, counted from its frame time. Without it, Android shows a frame two
 * refreshes later. That leaves the GPU only about 3 ms to spare, so small delays drop frames. This asks
 * for the third refresh. Half a refresh of margin keeps it away from the edge. Any later, and the
 * screen runs out of buffers.
 */
private const val SHOW_AFTER_NS = (2.5e9 / SCREEN_FRAME_RATE).toLong()

/** A number of camera frames. */
private const val METER_EVERY = 3

private const val BLUR_FADE_IN = 0.45f
private const val BLUR_FADE_OUT = 0.14f
private const val DISPLAY_GAMMA = 2.2f

/** The metered area around a point, compared with the width of the viewfinder. */
const val SPOT_SIZE = 0.14f
private const val METER_SIZE = 16

/** Highlight metering averages this many of the brightest samples. */
private const val BRIGHTEST_SAMPLES = 6

/**
 * Images that are read back need rows that are a multiple of 64 bytes, which is 16 pixels. On an Adreno
 * 810, reading one that was 36 pixels wide blocked this thread for 8 ms, and for up to 25 ms when the
 * GPU was busy. At 48 pixels, it takes less than 0.1 ms.
 */
private val THUMBNAIL_SIZE = Size(144, 144)

/** Where the viewfinder is on the screen, in pixels from the top-left corner. */
class ViewFrame(val left: Float, val top: Float, val width: Float, val height: Float)

/**
 * Draws the current [look] onto the live camera stream. The camera sends pictures at its own speed. The
 * screen is drawn [SCREEN_FRAME_RATE] times a second, so changes look smooth between camera pictures.
 */
class LookProcessor : Preview.SurfaceProvider {

    @Volatile
    var look = Look()

    @Volatile
    var viewFrame: ViewFrame? = null

    @Volatile
    var hasPeaking = false

    @Volatile
    var hasStepPrint = false

    @Volatile
    var metering = Metering.Scene

    /** The metered point, from 0 to 1 across and down the viewfinder. Null means the centre. */
    @Volatile
    var meterPoint: PointF? = null

    /** How far the phone is turned clockwise from upright: 0, 90, 180 or 270 degrees. */
    @Volatile
    var turn = 0

    /** The size of the camera stream, which is always landscape. */
    @Volatile
    var streamSize = Size(1920, 1440)
        private set

    @Volatile
    private var brightness: Float? = null

    private val _streaming = MutableStateFlow(false)

    /** True once the bound camera has sent its first frame. */
    val streaming = _streaming.asStateFlow()

    private val thread = HandlerThread("look-gl").apply { start() }
    private val handler = Handler(thread.looper)

    /** Runs all GL work, in order. */
    val executor = Executor { handler.post(it) }

    // Everything below is used only on the GL thread.
    private var gl: LiveGl? = null
    private var input: CameraInput? = null
    private var isMirrored = false
    private var screen: ScreenOutput? = null
    private var video: VideoOutput? = null
    private var isPaused = false
    private var isLooping = false
    private var targets: StreamTargets? = null

    /** The last picture that was prepared for drawing. */
    private var picture: Frame? = null
    private val state = LookState()
    private val viewRect = ViewRect()
    private val uprightMatrix = identityMatrix()
    private val levelMatrix = FloatArray(16)
    private val drawMatrix = FloatArray(16)
    private val croppedMatrix = FloatArray(16)
    private val identity = identityMatrix()
    private var frameCount = 0
    private var screenCount = 0
    private var blurred = 1f
    private val thumbnailRequests = ArrayDeque<ThumbnailRequest>()
    private var readingThumbnail: ThumbnailRequest? = null
    private val meterSamples = IntArray(METER_SIZE * METER_SIZE)
    private val drawLoop = Choreographer.FrameCallback { onScreenFrame(it) }

    /** Call before binding a camera. [streaming] becomes true again on its first frame. */
    fun expectNewStream(isFrontCamera: Boolean) {
        _streaming.value = false
        brightness = null
        executor.execute { isMirrored = isFrontCamera }
    }

    /** Linear brightness of the metered area, or null if it wasn't measured since the last call. */
    fun takeBrightness(): Float? = brightness.also { brightness = null }

    /** Draws a small preview of [lut], or returns null if the camera is closed. */
    suspend fun thumbnail(lut: CubeLut): Bitmap? {
        val request = ThumbnailRequest(lut)
        executor.execute { if (input == null) request.result.complete(null) else thumbnailRequests += request }
        return request.result.await()
    }

    fun attachScreen(surface: Surface, width: Int, height: Int) = executor.execute {
        if (!surface.isValid) return@execute
        val gl = requireGl()
        screen?.let { gl.egl.destroySurface(it.window) }
        surface.setFrameRate(SCREEN_FRAME_RATE, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
        screen = ScreenOutput(gl.egl.createWindowSurface(surface), width, height)
        startLoop()
    }

    /** Waits until drawing has stopped, because Android destroys the surface as soon as this returns. */
    fun detachScreen() {
        val done = CountDownLatch(1)
        executor.execute {
            screen?.let { gl?.egl?.destroySurface(it.window) }
            screen = null
            done.countDown()
        }
        done.await(DETACH_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    }

    /** Stops drawing the preview while something covers it. */
    fun setPaused(paused: Boolean) = executor.execute {
        isPaused = paused
        startLoop()
    }

    /** Also draws each picture on [surface], which is [size] in pixels, turned clockwise by [videoTurn]. */
    fun startVideo(surface: Surface, size: Size, videoTurn: Int) = executor.execute {
        val toPortrait = identityMatrix().apply {
            if (isMirrored) {
                Matrix.translateM(this, 0, 1f, 0f, 0f)
                Matrix.scaleM(this, 0, -1f, 1f, 1f)
            }
            // Without the mirror, the front camera turns the other way.
            rotateAboutCenter(if (isMirrored) -videoTurn.toFloat() else videoTurn.toFloat())
        }
        // CameraX and MediaRecorder may use different clocks. Time asleep only counts on one of them.
        val bootOffset = SystemClock.elapsedRealtimeNanos() - System.nanoTime()
        video = VideoOutput(
            window = requireGl().egl.createWindowSurface(surface),
            width = size.width,
            height = size.height,
            isSideways = videoTurn % 180 != 0,
            toPortrait = toPortrait,
            bootOffsetNs = bootOffset,
        )
    }

    /** Suspends until nothing draws on the video surface. */
    suspend fun stopVideo() {
        val done = CompletableDeferred<Unit>()
        executor.execute {
            video?.let { gl?.egl?.destroySurface(it.window) }
            video = null
            done.complete(Unit)
        }
        done.await()
    }

    override fun onSurfaceRequested(request: SurfaceRequest) {
        val gl = requireGl()
        gl.egl.makeCurrent()
        val camera = CameraInput(request.resolution)
        input = camera
        streamSize = request.resolution
        camera.texture.setOnFrameAvailableListener({ onCameraFrame(camera) }, handler)
        request.provideSurface(camera.surface, executor) { releaseInput(camera) }
        Log.i(TAG, "Camera stream ${request.resolution}")
    }

    fun release() = executor.execute {
        val gl = gl ?: return@execute
        screen?.let { gl.egl.destroySurface(it.window) }
        video?.let { gl.egl.destroySurface(it.window) }
        screen = null
        video = null
        cancelThumbnails()
        gl.egl.makeCurrent()
        gl.release()
        this.gl = null
        thread.quitSafely()
    }

    private fun requireGl() = gl ?: LiveGl().also { gl = it }

    private fun onCameraFrame(camera: CameraInput) {
        val gl = gl
        if (gl == null || camera !== input) return
        gl.egl.makeCurrent()
        camera.texture.updateTexImage()
        camera.texture.getTransformMatrix(uprightMatrix)
        _streaming.value = true
        if (isPaused && video == null) return
        val targets = gl.streamTargets(camera.size)
        if (targets !== this.targets) picture = null
        this.targets = targets
        gl.renderer.import(camera.externalTexture, targets.frame)
        frameCount++

        if (choosePicture(gl, targets)) {
            uprightMatrix.copyInto(levelMatrix)
            levelMatrix.rotateAboutCenter(turn.toFloat())
            gl.renderer.prepare(checkNotNull(picture), levelMatrix, state)
        }
        if (picture == null) return

        if (frameCount % METER_EVERY == 0) measure(gl)
        updateThumbnails(gl)
        video?.let { drawVideo(gl, it, camera.texture.timestamp) }
    }

    /** Sets [picture]. Returns false if it still shows the same thing. */
    private fun choosePicture(gl: LiveGl, targets: StreamTargets): Boolean {
        val printer = targets.printer
        if (!hasStepPrint) printer.restart()
        val shown = when {
            !hasStepPrint -> targets.frame
            printer.add(gl.renderer, targets.frame, identity) -> printer.held
            picture != null -> return false
            // The first print takes three frames, so this picture shows until it's ready.
            else -> targets.frame
        }
        if (picture?.texture != shown.texture) picture = Frame(shown.texture, shown.width, shown.height)
        return true
    }

    private fun startLoop() {
        if (isLooping || isPaused || screen == null) return
        isLooping = true
        Choreographer.getInstance().postFrameCallback(drawLoop)
    }

    private fun onScreenFrame(timeNs: Long) {
        val gl = gl
        val screen = screen
        val view = viewFrame
        if (gl == null || screen == null || isPaused) {
            isLooping = false
            return
        }
        Choreographer.getInstance().postFrameCallback(drawLoop)
        if (view == null || view.width < 1f || view.height < 1f) return
        state.easeTo(look)
        val blurTarget = if (_streaming.value) 0f else 1f
        val blurSpeed = if (blurTarget > blurred) BLUR_FADE_IN else BLUR_FADE_OUT
        blurred += (blurTarget - blurred) * blurSpeed
        if (abs(blurTarget - blurred) < 0.01f) blurred = blurTarget

        gl.egl.makeCurrent(screen.window)
        drawScreen(gl, screen, view)
        if (!gl.egl.swap(screen.window, timeNs + SHOW_AFTER_NS)) {
            Log.w(TAG, "The preview surface is gone")
            gl.egl.destroySurface(screen.window)
            this.screen = null
        }
    }

    private fun drawScreen(gl: LiveGl, screen: ScreenOutput, view: ViewFrame) {
        val picture = picture
        if (picture == null) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glClearColor(0.024f, 0.031f, 0.039f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            return
        }
        viewRect.left = view.left.roundToInt()
        viewRect.width = view.width.roundToInt()
        viewRect.height = view.height.roundToInt()
        viewRect.bottom = screen.height - view.top.roundToInt() - viewRect.height
        val fillsScreen = viewRect.width >= screen.width && viewRect.height >= screen.height
        crop(uprightMatrix, picture, view.width / view.height, into = drawMatrix)
        val ascii = state.ascii
        // The characters stand upright in the picture, as they will in the photo, even on a sideways phone.
        val asciiTurn = turn
        if (ascii != null) gl.renderer.prepareAscii(picture, drawMatrix, viewRect.width, viewRect.height, state, asciiTurn)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        // Compose covers everything around the viewfinder with black, and rounds its corners.
        if (!fillsScreen || ascii?.hasBackground == false) {
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        }
        GLES30.glViewport(viewRect.left, viewRect.bottom, viewRect.width, viewRect.height)
        if (ascii == null || ascii.hasBackground) {
            gl.renderer.grade(
                frame = picture,
                matrix = drawMatrix,
                width = viewRect.width,
                height = viewRect.height,
                state = state,
                seed = screenCount++,
                blurred = blurred,
                hasPeaking = hasPeaking,
            )
        }
        if (ascii != null) gl.renderer.drawAscii(state, viewRect.width, viewRect.height, asciiTurn)
    }

    private fun drawVideo(gl: LiveGl, video: VideoOutput, sensorTimeNs: Long) {
        val picture = picture ?: return
        val portraitAspect = if (video.isSideways) {
            video.height / video.width.toFloat()
        } else {
            video.width / video.height.toFloat()
        }
        crop(uprightMatrix, picture, portraitAspect, into = croppedMatrix)
        Matrix.multiplyMM(drawMatrix, 0, croppedMatrix, 0, video.toPortrait, 0)
        gl.egl.makeCurrent(video.window)
        val ascii = state.ascii
        if (ascii != null) gl.renderer.prepareAscii(picture, drawMatrix, video.width, video.height, state)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, video.width, video.height)
        if (ascii == null || ascii.hasBackground) {
            gl.renderer.grade(picture, drawMatrix, video.width, video.height, state, seed = frameCount)
        } else {
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        }
        // The video is already upright.
        if (ascii != null) gl.renderer.drawAscii(state, video.width, video.height)

        val now = System.nanoTime()
        val fromBootClock = sensorTimeNs - video.bootOffsetNs
        val usesBootClock = abs(now - fromBootClock) < abs(now - sensorTimeNs)
        val time = maxOf(if (usesBootClock) fromBootClock else sensorTimeNs, video.lastTimeNs + 1)
        video.lastTimeNs = time
        if (!gl.egl.swap(video.window, time)) Log.w(TAG, "The video encoder missed a frame")
    }

    /** Measures a tiny, slightly blurred copy of the metered area. The result comes a few frames later. */
    private fun measure(gl: LiveGl) {
        val view = viewFrame ?: return
        val picture = picture ?: return
        gl.meterReader.read { pixels ->
            for (i in meterSamples.indices) {
                // Highlights can clip in one channel first, so they use the brightest channel.
                val red = pixels.get(i * 4).toInt() and 0xFF
                val green = pixels.get(i * 4 + 1).toInt() and 0xFF
                val blue = pixels.get(i * 4 + 2).toInt() and 0xFF
                meterSamples[i] = if (metering == Metering.Highlight) {
                    maxOf(red, green, blue)
                } else {
                    (red * 54 + green * 183 + blue * 19) shr 8
                }
            }
            brightness = averageLight(meterSamples)
        }
        crop(uprightMatrix, picture, view.width / view.height, into = drawMatrix)
        val point = meterPoint
        if (point != null || metering == Metering.Spot) {
            val x = point?.x ?: 0.5f
            val y = 1f - (point?.y ?: 0.5f)
            Matrix.translateM(drawMatrix, 0, x, y, 0f)
            Matrix.scaleM(drawMatrix, 0, SPOT_SIZE, SPOT_SIZE * view.width / view.height, 1f)
            Matrix.translateM(drawMatrix, 0, -0.5f, -0.5f, 0f)
        }
        gl.renderer.drawUngraded(drawMatrix, gl.meterTarget, isSoft = true)
        gl.meterReader.request()
    }

    private fun averageLight(samples: IntArray): Float {
        val count = if (metering == Metering.Highlight) {
            samples.sort()
            BRIGHTEST_SAMPLES
        } else {
            samples.size
        }
        var sum = 0f
        for (i in samples.size - count until samples.size) sum += (samples[i] / 255f).pow(DISPLAY_GAMMA)
        return sum / count
    }

    /** Draws one thumbnail per camera frame, and reads it back a frame later so nothing has to wait. */
    private fun updateThumbnails(gl: LiveGl) {
        val picture = picture ?: return
        readingThumbnail?.result?.complete(gl.thumbnailReader.collect())
        readingThumbnail = null
        val request = thumbnailRequests.removeFirstOrNull() ?: return

        crop(uprightMatrix, picture, aspect = 1f, into = drawMatrix)
        drawMatrix.flipVertically()
        gl.renderer.drawUngraded(drawMatrix, gl.thumbnailSource)
        gl.thumbnailState.jumpTo(Look(request.lut))
        gl.thumbnailTarget.bind()
        gl.renderer.grade(
            frame = gl.thumbnailFrame,
            matrix = identity,
            width = THUMBNAIL_SIZE.width,
            height = THUMBNAIL_SIZE.height,
            state = gl.thumbnailState,
            seed = 0,
        )
        gl.thumbnailReader.request()
        readingThumbnail = request
    }

    private fun cancelThumbnails() {
        readingThumbnail?.result?.complete(null)
        readingThumbnail = null
        thumbnailRequests.forEach { it.result.complete(null) }
        thumbnailRequests.clear()
    }

    private fun releaseInput(camera: CameraInput) {
        val gl = gl ?: return
        gl.egl.makeCurrent()
        camera.release()
        if (input === camera) {
            input = null
            cancelThumbnails()
        }
    }
}

private class ThumbnailRequest(val lut: CubeLut) {
    val result = CompletableDeferred<Bitmap?>()
}

private class ScreenOutput(val window: EGLSurface, val width: Int, val height: Int)

private class VideoOutput(
    val window: EGLSurface,
    val width: Int,
    val height: Int,
    val isSideways: Boolean,
    /** Maps the video to the upright preview, which may be mirrored. */
    val toPortrait: FloatArray,
    val bootOffsetNs: Long,
) {
    var lastTimeNs = 0L
}

private class LiveGl {

    val egl = EglCore()
    val renderer = LookRenderer()
    val meterTarget = RenderTarget(METER_SIZE, METER_SIZE)
    val meterReader = PixelReader(METER_SIZE, METER_SIZE)
    val thumbnailSource = RenderTarget(THUMBNAIL_SIZE.width, THUMBNAIL_SIZE.height)
    val thumbnailFrame = Frame(thumbnailSource.texture, THUMBNAIL_SIZE.width, THUMBNAIL_SIZE.height)
    val thumbnailTarget = RenderTarget(THUMBNAIL_SIZE.width, THUMBNAIL_SIZE.height)
    val thumbnailReader = PixelReader(THUMBNAIL_SIZE.width, THUMBNAIL_SIZE.height)
    val thumbnailState = LookState()

    private var streamTargets: StreamTargets? = null

    /** They stay in place when the camera changes, so the last picture can still be drawn. */
    fun streamTargets(size: Size): StreamTargets {
        streamTargets?.let { if (it.size == size) return it }
        streamTargets?.release()
        return StreamTargets(size).also { streamTargets = it }
    }

    fun release() {
        streamTargets?.release()
        listOf(meterTarget, thumbnailSource, thumbnailTarget).forEach { it.release() }
        listOf(meterReader, thumbnailReader).forEach { it.release() }
        renderer.release()
        egl.release()
    }
}

/** Textures as big as the camera stream. Step print has its own from the start, so turning it on is instant. */
private class StreamTargets(val size: Size) {

    val frame = RenderTarget(size.width, size.height)
    val printer = StepPrinter(size.width, size.height)

    fun release() {
        frame.release()
        printer.release()
    }
}

/**
 * Step printing, as in 1990s Hong Kong films. At 24 fps, it shows every third picture for three frames.
 * Each one blends two frames. With a 1/24 s shutter, that is the blur of a 1/12 s exposure, which a
 * camera can't record at 24 fps.
 */
private class StepPrinter(width: Int, height: Int) {

    val held = RenderTarget(width, height)
    private val blend = RenderTarget(width, height, GLES30.GL_RGBA16F)
    private var count = 0

    fun restart() {
        count = 0
    }

    /** Returns true when there is a new picture in [held]. */
    fun add(renderer: LookRenderer, frame: RenderTarget, identity: FloatArray): Boolean {
        val step = count++ % 3
        when (step) {
            1 -> renderer.copyLinear(frame.texture, blend)
            2 -> {
                GLES30.glEnable(GLES30.GL_BLEND)
                GLES30.glBlendColor(0f, 0f, 0f, 0.5f)
                GLES30.glBlendFunc(GLES30.GL_CONSTANT_ALPHA, GLES30.GL_ONE_MINUS_CONSTANT_ALPHA)
                renderer.copyLinear(frame.texture, blend)
                GLES30.glDisable(GLES30.GL_BLEND)
                renderer.copyToDisplay(blend, identity, held)
            }
        }
        return step == 2
    }

    fun release() {
        held.release()
        blend.release()
    }
}

/** The surface the camera writes to. */
private class CameraInput(val size: Size) {

    val externalTexture = createTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
    val texture = SurfaceTexture(externalTexture).apply { setDefaultBufferSize(size.width, size.height) }
    val surface = Surface(texture)

    fun release() {
        texture.setOnFrameAvailableListener(null)
        surface.release()
        texture.release()
        deleteTexture(externalTexture)
    }
}

private fun identityMatrix() = FloatArray(16).also { Matrix.setIdentityM(it, 0) }

/** Narrows [upright] to the largest centred area of [frame] with this width-to-height [aspect]. */
private fun crop(upright: FloatArray, frame: Frame, aspect: Float, into: FloatArray) {
    val fullAspect = frame.shownWidth(upright) / frame.shownHeight(upright)
    upright.copyInto(into)
    Matrix.translateM(into, 0, 0.5f, 0.5f, 0f)
    Matrix.scaleM(into, 0, min(1f, aspect / fullAspect), min(1f, fullAspect / aspect), 1f)
    Matrix.translateM(into, 0, -0.5f, -0.5f, 0f)
}

/** GL reads rows bottom-up and bitmaps store them top-down, so images that are read back need a flip. */
private fun FloatArray.flipVertically() {
    Matrix.translateM(this, 0, 0f, 1f, 0f)
    Matrix.scaleM(this, 0, 1f, -1f, 1f)
}

/** Turns the picture clockwise by [degrees]. */
private fun FloatArray.rotateAboutCenter(degrees: Float) {
    if (degrees == 0f) return
    Matrix.translateM(this, 0, 0.5f, 0.5f, 0f)
    Matrix.rotateM(this, 0, degrees, 0f, 0f, 1f)
    Matrix.translateM(this, 0, -0.5f, -0.5f, 0f)
}
