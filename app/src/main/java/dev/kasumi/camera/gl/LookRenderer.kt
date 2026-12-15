package dev.kasumi.camera.gl

import android.opengl.GLES11Ext
import android.opengl.GLES30
import dev.kasumi.camera.look.AsciiLook
import dev.kasumi.camera.look.CubeLut
import dev.kasumi.camera.look.Effects
import dev.kasumi.camera.look.Look
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Short side of the whole frame at the first blur level. The same look then has the same blur at every
 * resolution and ratio, and changing the ratio needs no new textures.
 */
private const val BASE_SHORT_SIDE = 480f
private const val BLUR_LEVELS = 5
private const val SOFT_LEVEL = 2
private const val GLOW_SPREAD = 0.62f
private const val STREAK_PASSES = 3
private const val STREAK_GROWTH = 4
private const val LUTS_ON_GPU = 32

/** How far the drawn look moves towards the chosen look in each screen frame. */
private const val EASING = 0.55f
private const val CLOSE_ENOUGH = 0.002f
private const val LUT_FADE_STEP = 1f / 3

private val THRESHOLD_INDEX = Effects.ids.indexOf(Effects.GLOW_THRESHOLD)
private val STREAK_INDEX = Effects.ids.indexOf(Effects.STREAK)

/** A display-referred image on the GPU. */
class Frame(val texture: Int, val width: Int, val height: Int) {

    /** The width, in frame pixels, of the area that [matrix] shows. */
    fun shownWidth(matrix: FloatArray) = hypot(matrix[0] * width, matrix[1] * height)

    /** The height, in frame pixels, of the area that [matrix] shows. */
    fun shownHeight(matrix: FloatArray) = hypot(matrix[4] * width, matrix[5] * height)
}

/** The look as it is drawn now. It eases towards the chosen look, so a change never jumps. */
class LookState {

    var isSelfie = false
        private set
    val amounts = Look().values.copyOf()
    var lut: CubeLut? = null
        private set
    var oldLut: CubeLut? = null
        private set
    var lutMix = 1f
        private set

    /** ASCII switches at once. Its threshold is a slider, so it doesn't need easing. */
    var ascii: AsciiLook? = null
        private set

    fun jumpTo(look: Look) {
        isSelfie = look.isSelfie
        look.values.copyInto(amounts)
        ascii = look.ascii
        lut = look.lut
        oldLut = null
        lutMix = 1f
    }

    /** Call once for each screen frame. */
    fun easeTo(look: Look) {
        isSelfie = look.isSelfie
        ascii = look.ascii
        for (i in amounts.indices) {
            val change = look.values[i] - amounts[i]
            amounts[i] = if (abs(change) < CLOSE_ENOUGH) look.values[i] else amounts[i] + change * EASING
        }
        if (look.lut !== lut) {
            oldLut = lut
            lut = look.lut
            lutMix = 0f
        }
        lutMix = min(lutMix + LUT_FADE_STEP, 1f)
        if (lutMix == 1f) oldLut = null
    }
}

/**
 * Draws a look. Preview, video and photos all use this class, so they all match.
 *
 * Call [prepare] once for each new picture, then [grade] for each output. Neither allocates anything
 * once the sizes are known.
 */
class LookRenderer {

    private val importProgram = GlProgram(IMPORT_FRAGMENT)
    private val linearizeProgram = GlProgram(LINEARIZE_FRAGMENT)
    private val copyProgram = GlProgram(COPY_FRAGMENT)
    private val displayProgram = GlProgram(DISPLAY_FRAGMENT)
    private val brightProgram = GlProgram(BRIGHT_FRAGMENT)
    private val streakProgram = GlProgram(STREAK_FRAGMENT)
    private val downProgram = GlProgram(DOWN_FRAGMENT)
    private val upProgram = GlProgram(UP_FRAGMENT)
    private val gradeProgram = GlProgram(GRADE_FRAGMENT)
    private val effectLocations =
        IntArray(Effects.all.size) { gradeProgram.location(Effects.all[it].uniform) }

    private val luts = LutTextures()
    private val ascii = AsciiRenderer()
    private var blur: BlurTargets? = null

    /** Copies the camera texture into [target]. */
    fun import(externalTexture: Int, target: RenderTarget) {
        importProgram.use()
        importProgram.setTexture("uSource", 0, externalTexture, GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        target.bind()
        importProgram.draw()
    }

    /**
     * Builds the blurred copies of [frame]. Streaks follow the x axis of [levelMatrix], which maps the
     * picture as it will be viewed to frame coordinates.
     */
    fun prepare(frame: Frame, levelMatrix: FloatArray, state: LookState) {
        val targets = blurTargets(frame)

        var source = frame.texture
        for (i in targets.reduced.indices) {
            draw(if (i == 0) linearizeProgram else copyProgram, source, targets.reduced[i])
            source = targets.reduced[i].texture
        }

        // The glow blends every level, so it has a bright core and a long tail.
        brightProgram.use()
        brightProgram.set("uThreshold", state.amounts[THRESHOLD_INDEX])
        draw(brightProgram, source, targets.glow[0])
        if (state.amounts[STREAK_INDEX] > 0f) drawStreaks(targets, levelMatrix)
        downsample(targets.glow)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendColor(0f, 0f, 0f, GLOW_SPREAD)
        GLES30.glBlendFunc(GLES30.GL_CONSTANT_ALPHA, GLES30.GL_ONE_MINUS_CONSTANT_ALPHA)
        upsample(targets.glow)
        GLES30.glDisable(GLES30.GL_BLEND)

        // The large blur reuses the smaller levels, so the small blur must be read first.
        filter(downProgram, targets.reduced.last(), targets.scene[0])
        downsample(targets.scene)
        filter(upProgram, targets.scene[SOFT_LEVEL - 1], targets.soft)
        upsample(targets.scene)
    }

    /**
     * Draws the graded [frame] into the current viewport, which is [width] x [height]. [blurred] goes
     * from 0 (sharp) to 1. Without [detailed] there is no grain.
     */
    fun grade(
        frame: Frame,
        matrix: FloatArray,
        width: Int,
        height: Int,
        state: LookState,
        seed: Int,
        detailed: Boolean = true,
        blurred: Float = 0f,
        hasPeaking: Boolean = false,
    ) {
        val targets = checkNotNull(blur) { "Call prepare first" }
        val lutTexture = luts.textureFor(state.lut)
        val oldLutTexture = luts.textureFor(state.oldLut)
        gradeProgram.use()
        gradeProgram.setTexture("uFrame", 0, frame.texture)
        gradeProgram.setTexture("uSoft", 1, targets.soft.texture)
        gradeProgram.setTexture("uWide", 2, targets.scene[0].texture)
        gradeProgram.setTexture("uGlow", 3, targets.glow[0].texture)
        gradeProgram.setTexture("uLut", 4, lutTexture, GLES30.GL_TEXTURE_3D)
        gradeProgram.setTexture("uOldLut", 5, oldLutTexture, GLES30.GL_TEXTURE_3D)
        gradeProgram.setTexture("uStreak", 6, targets.streak.texture)
        setLut(state.lut, "uLutSize", "uLutMin", "uLutMax")
        setLut(state.oldLut, "uOldLutSize", "uOldLutMin", "uOldLutMax")
        gradeProgram.set("uLutMix", state.lutMix)
        gradeProgram.setMatrix("uMatrix", matrix)
        gradeProgram.set("uOutSize", width.toFloat(), height.toFloat())
        gradeProgram.set("uDetail", if (detailed) 1f else 0f)
        gradeProgram.set("uSelfie", if (state.isSelfie) 1f else 0f)
        gradeProgram.set("uBlurred", blurred)
        gradeProgram.set("uPeaking", if (hasPeaking) 1f else 0f)
        gradeProgram.set("uSeed", seed)
        gradeProgram.setAll(effectLocations, state.amounts)
        gradeProgram.draw()
    }

    /**
     * For ASCII: grades a small copy of [frame] for an output of [width] x [height], a few samples per
     * character. It binds its own target, so call it before binding the output.
     */
    fun prepareAscii(frame: Frame, matrix: FloatArray, width: Int, height: Int, state: LookState, turn: Int = 0) {
        val cells = ascii.cellsFor(width, height, turn)
        cells.bind()
        grade(frame, matrix, cells.width, cells.height, state, seed = 0, detailed = false)
    }

    /**
     * Draws the characters over the current viewport, which is [width] x [height]. Without a background,
     * clear it to black first. [turn] is how far the phone is turned clockwise when the output isn't
     * upright, as on the preview. [isFlipped] is true when GL's row 0 is the top of the picture.
     */
    fun drawAscii(state: LookState, width: Int, height: Int, turn: Int = 0, isFlipped: Boolean = false) {
        ascii.draw(state.ascii ?: return, width, height, turn, isFlipped)
    }

    /** Draws a small, ungraded copy of the last prepared frame into [target]. [isSoft] blurs it a little. */
    fun drawUngraded(matrix: FloatArray, target: RenderTarget, isSoft: Boolean = false) {
        val targets = checkNotNull(blur) { "Call prepare first" }
        val source = if (isSoft) targets.soft else targets.reduced.last()
        displayProgram.use()
        displayProgram.setMatrix("uMatrix", matrix)
        draw(displayProgram, source.texture, target)
    }

    /** Copies [source] into [target] in linear light, so that it can be blended. */
    fun copyLinear(source: Int, target: RenderTarget) = draw(linearizeProgram, source, target)

    /** Turns linear light back into display values. */
    fun copyToDisplay(source: RenderTarget, identity: FloatArray, target: RenderTarget) {
        displayProgram.use()
        displayProgram.setMatrix("uMatrix", identity)
        draw(displayProgram, source.texture, target)
    }

    fun release() {
        blur?.release()
        luts.release()
        ascii.release()
        listOf(
            importProgram, linearizeProgram, copyProgram, displayProgram, brightProgram, streakProgram,
            downProgram, upProgram, gradeProgram,
        ).forEach { it.release() }
    }

    private fun setLut(lut: CubeLut?, size: String, min: String, max: String) {
        if (lut == null) {
            gradeProgram.set(size, 0f)
        } else {
            gradeProgram.set(size, lut.size.toFloat())
            gradeProgram.setVector(min, lut.domainMin)
            gradeProgram.setVector(max, lut.domainMax)
        }
    }

    /** An odd number of passes leaves the result in the streak texture. */
    private fun drawStreaks(targets: BlurTargets, matrix: FloatArray) {
        val source = targets.glow[0]
        val x = matrix[0] * source.width
        val y = matrix[1] * source.height
        val length = hypot(x, y)
        var from = source
        var to = targets.streak
        var reach = 1f
        repeat(STREAK_PASSES) {
            streakProgram.use()
            streakProgram.set("uStep", x / length * reach / source.width, y / length * reach / source.height)
            draw(streakProgram, from.texture, to)
            from = to
            to = if (to === targets.streak) targets.streakTemp else targets.streak
            reach *= STREAK_GROWTH
        }
    }

    private fun draw(program: GlProgram, source: Int, target: RenderTarget) {
        program.use()
        program.setTexture("uSource", 0, source)
        target.bind()
        program.draw()
    }

    private fun filter(program: GlProgram, source: RenderTarget, target: RenderTarget) {
        program.use()
        program.set("uTexel", 1f / source.width, 1f / source.height)
        draw(program, source.texture, target)
    }

    private fun downsample(levels: Array<RenderTarget>) {
        for (i in 1 until levels.size) filter(downProgram, levels[i - 1], levels[i])
    }

    private fun upsample(levels: Array<RenderTarget>) {
        for (i in levels.size - 1 downTo 1) filter(upProgram, levels[i], levels[i - 1])
    }

    private fun blurTargets(frame: Frame): BlurTargets {
        val scale = min(1f, BASE_SHORT_SIDE / min(frame.width, frame.height))
        val width = (frame.width * scale).roundToInt()
        val height = (frame.height * scale).roundToInt()

        blur?.let { if (it.fits(frame, width, height)) return it }
        blur?.release()
        return BlurTargets(frame.width, frame.height, width, height).also { blur = it }
    }
}

/** A rectangle in GL pixels, where y goes up from the bottom of the surface. */
class ViewRect(var left: Int = 0, var bottom: Int = 0, var width: Int = 0, var height: Int = 0)

/** Keeps the LUTs used most recently on the GPU, so going back to one needs no upload. */
private class LutTextures {

    private val textures = LinkedHashMap<CubeLut, Int>(LUTS_ON_GPU, 0.75f, true)

    fun textureFor(lut: CubeLut?): Int {
        if (lut == null) return 0
        return textures[lut] ?: upload(lut)
    }

    fun release() {
        textures.values.forEach { deleteTexture(it) }
        textures.clear()
    }

    private fun upload(lut: CubeLut): Int {
        if (textures.size >= LUTS_ON_GPU) {
            val oldest = textures.entries.first()
            deleteTexture(oldest.value)
            textures.remove(oldest.key)
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        val texture = createTexture(GLES30.GL_TEXTURE_3D)
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_3D,
            GLES30.GL_TEXTURE_WRAP_R,
            GLES30.GL_CLAMP_TO_EDGE,
        )
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D,
            0,
            GLES30.GL_RGB16F,
            lut.size,
            lut.size,
            lut.size,
            0,
            GLES30.GL_RGB,
            GLES30.GL_FLOAT,
            FloatBuffer.wrap(lut.data),
        )
        textures[lut] = texture
        return texture
    }
}

/** Textures for the blur chain. The first scene and glow levels end up holding the finished blurs. */
private class BlurTargets(
    private val frameWidth: Int,
    private val frameHeight: Int,
    private val baseWidth: Int,
    private val baseHeight: Int,
) {

    /** Halves the frame until it is close to the base size, then fits it exactly. */
    val reduced: Array<RenderTarget> = buildList {
        var width = frameWidth / 2
        var height = frameHeight / 2
        while (width > baseWidth && height > baseHeight) {
            add(lightTarget(width, height))
            width /= 2
            height /= 2
        }
        add(lightTarget(baseWidth, baseHeight))
    }.toTypedArray()
    val scene = levels()
    val glow = levels()
    val soft = lightTarget(baseWidth / 2, baseHeight / 2)
    val streak = lightTarget(baseWidth / 2, baseHeight / 2)
    val streakTemp = lightTarget(baseWidth / 2, baseHeight / 2)

    fun fits(frame: Frame, width: Int, height: Int) = frame.width == frameWidth &&
        frame.height == frameHeight && width == baseWidth && height == baseHeight

    fun release() = (reduced + scene + glow + soft + streak + streakTemp).forEach { it.release() }

    private fun levels() = Array(BLUR_LEVELS) { level ->
        lightTarget(baseWidth shr (level + 1), baseHeight shr (level + 1))
    }

    private fun lightTarget(width: Int, height: Int) =
        RenderTarget(width.coerceAtLeast(1), height.coerceAtLeast(1), GLES30.GL_RGBA16F)
}
