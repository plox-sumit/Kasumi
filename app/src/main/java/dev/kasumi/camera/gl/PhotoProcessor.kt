package dev.kasumi.camera.gl

import android.graphics.Bitmap
import android.graphics.Rect
import android.opengl.GLES30
import android.opengl.GLUtils
import android.opengl.Matrix
import android.util.Size
import androidx.core.graphics.scale
import dev.kasumi.camera.look.Look
import java.util.concurrent.Executors
import kotlin.random.Random
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Crops, rotates and grades full-resolution photos. It has its own GL thread, so the preview
 * keeps running while a photo is processed.
 */
class PhotoProcessor {

    private val executor = Executors.newSingleThreadExecutor { Thread(it, "photo-gl") }
    private val dispatcher = executor.asCoroutineDispatcher()
    private var gl: PhotoGl? = null

    /** Compiles the shaders early, so the first photo doesn't have to wait for them. */
    fun warmUp() = executor.execute { if (gl == null) gl = PhotoGl() }

    /** Recycles [source]. [rotation] is how far to turn it clockwise, in degrees, to make it upright. */
    suspend fun process(source: Bitmap, crop: Rect, rotation: Int, look: Look): Bitmap =
        withContext(dispatcher) {
            val gl = gl ?: PhotoGl().also { gl = it }
            val matrix = cropMatrix(source, crop, rotation, look.isSelfie)
            val output = if (rotation % 180 == 0) {
                Size(crop.width(), crop.height())
            } else {
                Size(crop.height(), crop.width())
            }
            gl.grade(source, matrix, output.fitWithin(gl.maxSize), look)
        }

    fun release() {
        executor.execute {
            gl?.release()
            gl = null
        }
        executor.shutdown()
    }

    /** Maps the upright, cropped output to [source]. Row 0 is the top row in both. */
    private fun cropMatrix(source: Bitmap, crop: Rect, rotation: Int, mirror: Boolean) = FloatArray(16).also {
        Matrix.setIdentityM(it, 0)
        Matrix.translateM(it, 0, crop.left / source.width.toFloat(), crop.top / source.height.toFloat(), 0f)
        Matrix.scaleM(it, 0, crop.width() / source.width.toFloat(), crop.height() / source.height.toFloat(), 1f)
        Matrix.translateM(it, 0, 0.5f, 0.5f, 0f)
        Matrix.rotateM(it, 0, -rotation.toFloat(), 0f, 0f, 1f)
        // Mirror across the upright output, even when the sensor is mounted sideways.
        if (mirror) Matrix.scaleM(it, 0, -1f, 1f, 1f)
        Matrix.translateM(it, 0, -0.5f, -0.5f, 0f)
    }
}

private class PhotoGl {

    private val egl = EglCore()
    private val renderer = LookRenderer()
    private val state = LookState()

    val maxSize = IntArray(1).also { GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, it, 0) }[0]

    fun grade(source: Bitmap, matrix: FloatArray, output: Size, look: Look): Bitmap {
        val frame = upload(source)
        val target = RenderTarget(output.width, output.height)
        val reader = PixelReader(output.width, output.height)
        try {
            state.jumpTo(look)
            renderer.prepare(frame, matrix, state)
            val ascii = look.ascii
            if (ascii != null) renderer.prepareAscii(frame, matrix, output.width, output.height, state)
            target.bind()
            if (ascii == null || ascii.hasBackground) {
                renderer.grade(frame, matrix, output.width, output.height, state, Random.nextInt(1 shl 16))
            } else {
                GLES30.glClearColor(0f, 0f, 0f, 1f)
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            }
            // The photo is read back top row first, so GL's row 0 is its top.
            if (ascii != null) renderer.drawAscii(state, output.width, output.height, isFlipped = true)
            reader.request()
            return checkNotNull(reader.collect()) { "Could not read the photo back from the GPU" }
        } finally {
            reader.release()
            target.release()
            deleteTexture(frame.texture)
        }
    }

    fun release() {
        renderer.release()
        egl.release()
    }

    private fun upload(source: Bitmap): Frame {
        val size = Size(source.width, source.height).fitWithin(maxSize)
        val fitted = source.scale(size.width, size.height)
        if (fitted !== source) source.recycle()
        val texture = createTexture(GLES30.GL_TEXTURE_2D)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, fitted, 0)
        fitted.recycle()
        return Frame(texture, size.width, size.height)
    }
}

private fun Size.fitWithin(limit: Int): Size {
    val largest = maxOf(width, height)
    if (largest <= limit) return this
    val scale = limit.toFloat() / largest
    return Size((width * scale).toInt(), (height * scale).toInt())
}
