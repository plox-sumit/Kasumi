package dev.kasumi.camera.look

import java.io.InputStream
import java.util.StringTokenizer

private val GRID_SIZES = 2..65

/**
 * A 3D LUT from a .cube file. [data] holds RGB triples with red changing fastest. Building one is slow,
 * so do it off the main thread and the GL thread.
 */
class CubeLut(
    val size: Int,
    val data: FloatArray,
    val domainMin: FloatArray,
    val domainMax: FloatArray,
) {

    /** Looks up one opaque ARGB colour, blending the eight nearest grid points as the GPU does. */
    fun lookUp(color: Int): Int {
        val last = size - 1
        fun position(value: Int, channel: Int) =
            ((value / 255f - domainMin[channel]) / (domainMax[channel] - domainMin[channel])).coerceIn(0f, 1f) * last
        val r = position(color shr 16 and 0xFF, 0)
        val g = position(color shr 8 and 0xFF, 1)
        val b = position(color and 0xFF, 2)
        val r0 = minOf(r.toInt(), last - 1)
        val g0 = minOf(g.toInt(), last - 1)
        val b0 = minOf(b.toInt(), last - 1)
        var result = 0xFF shl 24
        for (channel in 0..2) {
            fun at(dr: Int, dg: Int, db: Int) = data[(((b0 + db) * size + g0 + dg) * size + r0 + dr) * 3 + channel]
            fun alongRed(dg: Int, db: Int) = at(0, dg, db) + (at(1, dg, db) - at(0, dg, db)) * (r - r0)
            val near = alongRed(0, 0) + (alongRed(1, 0) - alongRed(0, 0)) * (g - g0)
            val far = alongRed(0, 1) + (alongRed(1, 1) - alongRed(0, 1)) * (g - g0)
            val value = near + (far - near) * (b - b0)
            result = result or ((value.coerceIn(0f, 1f) * 255f + 0.5f).toInt() shl (16 - channel * 8))
        }
        return result
    }

    companion object {

        /** Undo the per-channel deltas written by packCameraAssets. */
        fun bundled(input: InputStream): CubeLut {
            val bytes = input.readBytes()
            val count = 33 * 33 * 33 * 3
            require(bytes.size == count * 3)
            val rgb = IntArray(3)
            val data = FloatArray(count) { i ->
                val delta = (bytes[i].toInt() and 255) or
                    ((bytes[count + i].toInt() and 255) shl 8) or
                    (bytes[2 * count + i].toInt() shl 16)
                rgb[i % 3] += delta
                rgb[i % 3] / 1_000_000f
            }
            return CubeLut(33, data, FloatArray(3), FloatArray(3) { 1f })
        }

        /** Throws [IllegalArgumentException] if [input] is not a valid 3D .cube file. */
        fun parse(input: InputStream): CubeLut {
            var size = 0
            var data = FloatArray(0)
            var count = 0
            val domainMin = floatArrayOf(0f, 0f, 0f)
            val domainMax = floatArrayOf(1f, 1f, 1f)

            input.bufferedReader().forEachLine { rawLine ->
                val line = rawLine.trim().removePrefix("\uFEFF")
                val tokens = StringTokenizer(line)
                when {
                    line.isEmpty() || line.startsWith("#") || line.startsWith("TITLE") -> Unit
                    line.startsWith("LUT_1D_SIZE") -> throw IllegalArgumentException("1D LUTs are not supported")
                    line.startsWith("LUT_3D_SIZE") -> {
                        tokens.nextToken()
                        size = tokens.nextInt()
                        require(size in GRID_SIZES) { "Grid size $size is not supported" }
                        data = FloatArray(size * size * size * 3)
                    }
                    line.startsWith("DOMAIN_MIN") -> tokens.readTriple(domainMin)
                    line.startsWith("DOMAIN_MAX") -> tokens.readTriple(domainMax)
                    line.startsWith("LUT_3D_INPUT_RANGE") -> {
                        tokens.nextToken()
                        domainMin.fill(tokens.nextFloat())
                        domainMax.fill(tokens.nextFloat())
                    }
                    else -> {
                        require(size > 0) { "LUT_3D_SIZE is missing" }
                        require(count + 3 <= data.size) { "Too many rows" }
                        repeat(3) { data[count++] = tokens.nextFloat() }
                    }
                }
            }

            require(size > 0) { "LUT_3D_SIZE is missing" }
            require(count == data.size) { "Expected ${data.size / 3} rows but found ${count / 3}" }
            require((0..2).all { domainMax[it] > domainMin[it] }) { "The domain is empty" }
            return CubeLut(size, data, domainMin, domainMax)
        }

        private fun StringTokenizer.readTriple(into: FloatArray) {
            nextToken()
            for (i in into.indices) into[i] = nextFloat()
        }

        private fun StringTokenizer.nextInt(): Int =
            next().toIntOrNull() ?: throw IllegalArgumentException("Expected a whole number")

        private fun StringTokenizer.nextFloat(): Float =
            next().toFloatOrNull()?.takeIf { it.isFinite() } ?: throw IllegalArgumentException("Expected a number")

        private fun StringTokenizer.next(): String {
            require(hasMoreTokens()) { "A row is too short" }
            return nextToken()
        }
    }
}
