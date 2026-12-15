package dev.kasumi.camera.gl

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.opengl.GLES30
import android.opengl.GLUtils
import androidx.core.graphics.createBitmap
import dev.kasumi.camera.look.AsciiLook
import kotlin.math.roundToInt

/** Characters across the upright picture. The preview, photos and videos use the same grid, so they match. */
private const val COLUMNS = 72

/** A character cell is this much narrower than it is tall. */
private const val CELL_ASPECT = 0.6f

/** Each cell is graded as this many samples across and down, and the shader averages them. */
private const val SAMPLES = 4

/** From sparse to dense. A cell darker than the threshold gets no character. */
private const val GLYPHS = ".:-=+*#%@"
private const val GLYPH_WIDTH = 48
private const val GLYPH_HEIGHT = 80

/** Grids for this many picture shapes stay on the GPU, such as the preview's and the video's. */
private const val GRIDS_KEPT = 3

/**
 * Draws a graded picture as characters. [cellsFor] gives a small target to grade into, with [SAMPLES] x
 * [SAMPLES] pixels per cell. [draw] then draws one character per cell from a glyph atlas that is built
 * once. Nothing is allocated per frame.
 *
 * The characters stand upright in the picture. On the preview, [turn] is how far the phone is turned
 * clockwise, so a sideways phone shows the same grid that its landscape photo gets.
 */
class AsciiRenderer {

    private val program = GlProgram(ASCII_FRAGMENT)
    private val atlas = buildAtlas()
    private val grids = LinkedHashMap<Int, RenderTarget>(GRIDS_KEPT, 0.75f, true)
    private val color = FloatArray(3)
    private val toUpright = FloatArray(16)
    private val fromUpright = FloatArray(16)

    /** The target for an output of [width] x [height]. It is reused while the shape stays the same. */
    fun cellsFor(width: Int, height: Int, turn: Int): RenderTarget {
        val rows = uprightRows(width, height, turn)
        val isSideways = turn % 180 != 0
        val key = rows * 2 + if (isSideways) 1 else 0
        grids[key]?.let { return it }
        if (grids.size >= GRIDS_KEPT) {
            val oldest = grids.entries.first()
            oldest.value.release()
            grids.remove(oldest.key)
        }
        val across = if (isSideways) rows else COLUMNS
        val down = if (isSideways) COLUMNS else rows
        return RenderTarget(across * SAMPLES, down * SAMPLES).also { grids[key] = it }
    }

    /**
     * Draws the characters into the current viewport, blended over what is there. Call [cellsFor] and
     * grade into it first. [isFlipped] is true when GL's row 0 is the top of the picture.
     */
    fun draw(look: AsciiLook, width: Int, height: Int, turn: Int, isFlipped: Boolean) {
        val rows = uprightRows(width, height, turn)
        val isSideways = turn % 180 != 0
        val cells = grids[rows * 2 + if (isSideways) 1 else 0] ?: return
        color[0] = (look.color shr 16 and 0xFF) / 255f
        color[1] = (look.color shr 8 and 0xFF) / 255f
        color[2] = (look.color and 0xFF) / 255f
        setTurn(turn, isFlipped)
        program.use()
        program.setTexture("uCells", 0, cells.texture)
        program.setTexture("uAtlas", 1, atlas)
        program.set("uGrid", COLUMNS.toFloat(), rows.toFloat())
        program.set("uCellsGrid", (cells.width / SAMPLES).toFloat(), (cells.height / SAMPLES).toFloat())
        program.setMatrix("uToUpright", toUpright)
        program.setMatrix("uFromUpright", fromUpright)
        program.set("uThreshold", look.threshold)
        program.set("uColoured", if (look.isColoured) 1f else 0f)
        program.setVector("uColor", color)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        program.draw()
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    fun release() {
        grids.values.forEach { it.release() }
        grids.clear()
        deleteTexture(atlas)
        program.release()
    }

    /** Rows of the upright grid. A sideways phone's upright picture is the output turned a quarter. */
    private fun uprightRows(width: Int, height: Int, turn: Int): Int {
        val isSideways = turn % 180 != 0
        val uprightWidth = if (isSideways) height else width
        val uprightHeight = if (isSideways) width else height
        return (COLUMNS * uprightHeight / uprightWidth.toFloat() * CELL_ASPECT).roundToInt().coerceAtLeast(1)
    }

    /**
     * Maps output positions, 0 to 1 with y up, to positions in the upright picture, and back. Turned 90
     * degrees clockwise, the phone's left edge is the picture's top.
     */
    private fun setTurn(turn: Int, isFlipped: Boolean) {
        // x' = a x + b y + tx, y' = c x + d y + ty. Each is -1, 0 or 1, so no arrays are needed.
        val a: Float
        val b: Float
        val c: Float
        val d: Float
        when {
            isFlipped -> { a = 1f; b = 0f; c = 0f; d = -1f }
            turn == 90 -> { a = 0f; b = 1f; c = -1f; d = 0f }
            turn == 180 -> { a = -1f; b = 0f; c = 0f; d = -1f }
            turn == 270 -> { a = 0f; b = -1f; c = 1f; d = 0f }
            else -> { a = 1f; b = 0f; c = 0f; d = 1f }
        }
        // Each map keeps the unit square, so the offset puts the centre back in the centre.
        val tx = 0.5f - (a + b) * 0.5f
        val ty = 0.5f - (c + d) * 0.5f
        affine(toUpright, a, b, c, d, tx, ty)
        // Quarter turns and flips are their own transposes' inverses.
        affine(fromUpright, a, c, b, d, -(a * tx + c * ty), -(b * tx + d * ty))
    }

    private fun affine(into: FloatArray, a: Float, b: Float, c: Float, d: Float, tx: Float, ty: Float) {
        into.fill(0f)
        into[0] = a
        into[1] = c
        into[4] = b
        into[5] = d
        into[10] = 1f
        into[12] = tx
        into[13] = ty
        into[15] = 1f
    }

    /** White characters on clear, side by side, with mipmaps so they stay smooth at any size. */
    private fun buildAtlas(): Int {
        val bitmap = createBitmap(GLYPH_WIDTH * GLYPHS.length, GLYPH_HEIGHT)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textSize = GLYPH_HEIGHT * 0.8f
            textAlign = Paint.Align.CENTER
        }
        val baseline = GLYPH_HEIGHT / 2f - (paint.ascent() + paint.descent()) / 2f
        val canvas = Canvas(bitmap)
        GLYPHS.forEachIndexed { i, glyph -> canvas.drawText(glyph.toString(), GLYPH_WIDTH * (i + 0.5f), baseline, paint) }
        val texture = createTexture(GLES30.GL_TEXTURE_2D)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        bitmap.recycle()
        return texture
    }
}

/** The shader for [AsciiRenderer]. Its glyph count must match [GLYPHS]. */
private val ASCII_FRAGMENT = """#version 300 es
precision highp float;
in vec2 vUv;
out vec4 outColor;
uniform sampler2D uCells;
uniform sampler2D uAtlas;
uniform vec2 uGrid;
uniform vec2 uCellsGrid;
uniform mat4 uToUpright;
uniform mat4 uFromUpright;
uniform float uThreshold;
uniform float uColoured;
uniform vec3 uColor;
const float GLYPHS = ${GLYPHS.length}.0;
void main() {
    vec2 upright = (uToUpright * vec4(vUv, 0.0, 1.0)).xy;
    vec2 cellPos = upright * uGrid;
    vec2 cell = min(floor(cellPos), uGrid - 1.0);
    vec2 local = cellPos - cell;
    // The cells texture is in output order. Each tap sits between four samples, so four taps average
    // all sixteen in the cell.
    vec2 center = (uFromUpright * vec4((cell + 0.5) / uGrid, 0.0, 1.0)).xy;
    vec2 texel = 1.0 / (uCellsGrid * ${SAMPLES}.0);
    vec3 c = (texture(uCells, center + texel * vec2(-1.0, -1.0)).rgb +
        texture(uCells, center + texel * vec2(1.0, -1.0)).rgb +
        texture(uCells, center + texel * vec2(-1.0, 1.0)).rgb +
        texture(uCells, center + texel * vec2(1.0, 1.0)).rgb) * 0.25;
    float luma = dot(c, vec3(0.2126, 0.7152, 0.0722));
    float level = clamp((luma - uThreshold) / max(1.0 - uThreshold, 0.001), 0.0, 1.0);
    float index = min(floor(level * GLYPHS), GLYPHS - 1.0);
    // The atlas's top row is the top of each character, and y goes up in the cell.
    vec2 atlasUv = vec2((index + clamp(local.x, 0.02, 0.98)) / GLYPHS, clamp(1.0 - local.y, 0.02, 0.98));
    // The gradient of the cell position, not of atlasUv, which jumps between characters.
    vec2 dx = vec2(dFdx(cellPos.x) / GLYPHS, dFdx(cellPos.y));
    vec2 dy = vec2(dFdy(cellPos.x) / GLYPHS, dFdy(cellPos.y));
    float ink = textureGrad(uAtlas, atlasUv, dx, dy).a;
    vec3 vivid = c / max(max(c.r, max(c.g, c.b)), 0.05);
    vec3 color = uColoured > 0.5 ? mix(c, vivid, 0.6) : uColor;
    outColor = vec4(color, ink * step(uThreshold, luma));
}
"""
