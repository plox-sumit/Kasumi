package dev.kasumi.camera.gl

import android.graphics.Bitmap
import android.opengl.GLES30
import androidx.core.graphics.createBitmap
import java.nio.ByteBuffer

/** A linked shader program that draws one triangle covering the whole target. */
class GlProgram(fragmentSource: String) {

    private val id = link(fragmentSource)
    private val locations = HashMap<String, Int>()

    fun use() = GLES30.glUseProgram(id)

    fun set(name: String, value: Float) = GLES30.glUniform1f(location(name), value)

    fun set(name: String, x: Float, y: Float) = GLES30.glUniform2f(location(name), x, y)

    fun set(name: String, value: Int) = GLES30.glUniform1i(location(name), value)

    /** Sets one value per location, without any name lookups. */
    fun setAll(locations: IntArray, values: FloatArray) {
        for (i in locations.indices) GLES30.glUniform1f(locations[i], values[i])
    }

    fun setVector(name: String, value: FloatArray) = GLES30.glUniform3fv(location(name), 1, value, 0)

    fun setMatrix(name: String, value: FloatArray) =
        GLES30.glUniformMatrix4fv(location(name), 1, false, value, 0)

    fun setTexture(name: String, unit: Int, texture: Int, target: Int = GLES30.GL_TEXTURE_2D) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(target, texture)
        GLES30.glUniform1i(location(name), unit)
    }

    fun draw() = GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

    fun release() = GLES30.glDeleteProgram(id)

    fun location(name: String) = locations.getOrPut(name) { GLES30.glGetUniformLocation(id, name) }

    private companion object {

        fun link(fragmentSource: String): Int {
            val vertex = compile(GLES30.GL_VERTEX_SHADER, FULLSCREEN_VERTEX)
            val fragment = compile(GLES30.GL_FRAGMENT_SHADER, fragmentSource)
            val program = GLES30.glCreateProgram()
            GLES30.glAttachShader(program, vertex)
            GLES30.glAttachShader(program, fragment)
            GLES30.glLinkProgram(program)
            GLES30.glDeleteShader(vertex)
            GLES30.glDeleteShader(fragment)
            val status = IntArray(1)
            GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, status, 0)
            check(status[0] == GLES30.GL_TRUE) { "Link failed: ${GLES30.glGetProgramInfoLog(program)}" }
            return program
        }

        fun compile(type: Int, source: String): Int {
            val shader = GLES30.glCreateShader(type)
            GLES30.glShaderSource(shader, source)
            GLES30.glCompileShader(shader)
            val status = IntArray(1)
            GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
            check(status[0] == GLES30.GL_TRUE) { "Compile failed: ${GLES30.glGetShaderInfoLog(shader)}" }
            return shader
        }
    }
}

/** A texture that can be drawn into. */
class RenderTarget(val width: Int, val height: Int, internalFormat: Int = GLES30.GL_RGBA8) {

    val texture = createTexture(GLES30.GL_TEXTURE_2D)
    private val framebuffer = IntArray(1)

    init {
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, internalFormat, width, height)
        GLES30.glGenFramebuffers(1, framebuffer, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer[0])
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER,
            GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D,
            texture,
            0,
        )
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        check(status == GLES30.GL_FRAMEBUFFER_COMPLETE) {
            "Framebuffer ${width}x$height incomplete: 0x${Integer.toHexString(status)}"
        }
    }

    fun bind() {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer[0])
        GLES30.glViewport(0, 0, width, height)
    }

    fun release() {
        GLES30.glDeleteFramebuffers(1, framebuffer, 0)
        deleteTexture(texture)
    }
}

/** Reads the bound framebuffer through a pixel buffer, so a later [collect] does not stall the GPU. */
class PixelReader(private val width: Int, private val height: Int) {

    private val buffer = IntArray(1)
    private val byteCount = width * height * 4
    private var pending = false

    init {
        GLES30.glGenBuffers(1, buffer, 0)
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, buffer[0])
        GLES30.glBufferData(GLES30.GL_PIXEL_PACK_BUFFER, byteCount, null, GLES30.GL_STREAM_READ)
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
    }

    fun request() {
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, buffer[0])
        GLES30.glReadPixels(0, 0, width, height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, 0)
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
        pending = true
    }

    /** Returns the requested pixels, or null if nothing was requested. Reuses [into] if it is given. */
    fun collect(into: Bitmap? = null): Bitmap? {
        var bitmap: Bitmap? = null
        read { bitmap = (into ?: createBitmap(width, height)).apply { copyPixelsFromBuffer(it) } }
        return bitmap
    }

    /** Passes the requested pixels to [use], if there was a request. */
    inline fun read(use: (ByteBuffer) -> Unit) {
        val pixels = map() ?: return
        use(pixels)
        unmap()
    }

    @PublishedApi
    internal fun map(): ByteBuffer? {
        if (!pending) return null
        pending = false
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, buffer[0])
        return GLES30.glMapBufferRange(
            GLES30.GL_PIXEL_PACK_BUFFER,
            0,
            byteCount,
            GLES30.GL_MAP_READ_BIT,
        ) as? ByteBuffer
    }

    @PublishedApi
    internal fun unmap() {
        GLES30.glUnmapBuffer(GLES30.GL_PIXEL_PACK_BUFFER)
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
    }

    fun release() = GLES30.glDeleteBuffers(1, buffer, 0)
}

/** Creates a texture with linear filtering and clamped edges, and leaves it bound to [target]. */
fun createTexture(target: Int): Int {
    val texture = IntArray(1)
    GLES30.glGenTextures(1, texture, 0)
    GLES30.glBindTexture(target, texture[0])
    GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
    GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
    GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
    GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    return texture[0]
}

fun deleteTexture(texture: Int) = GLES30.glDeleteTextures(1, intArrayOf(texture), 0)
