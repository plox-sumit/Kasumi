package dev.kasumi.camera.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.RggbChannelVector
import android.util.Rational

private const val RATIONAL_SCALE = 10_000

/** Converts XYZ under D50 light to linear sRGB. */
private val D50_TO_SRGB = floatArrayOf(
    3.1338561f, -1.6168667f, -0.4906146f,
    -0.9787684f, 1.9161415f, 0.0334540f,
    0.0719453f, -0.2289914f, 1.4052427f,
)

/**
 * Turns a colour temperature into sensor gains. It uses the calibration matrices that the camera
 * publishes, in the same way a raw developer does.
 */
class KelvinSolver private constructor(
    private val warm: Illuminant,
    private val cool: Illuminant,
) {

    class Solution(val gains: RggbChannelVector, val transform: ColorSpaceTransform)

    fun solve(kelvin: Int): Solution {
        val coolWeight = coolWeight(kelvin)
        val neutral = blend(warm.xyzToSensor, cool.xyzToSensor, coolWeight).times(whitePoint(kelvin))
        val red = neutral[1] / neutral[0]
        val blue = neutral[1] / neutral[2]
        val lowest = minOf(red, 1f, blue)
        val green = 1f / lowest

        val toSrgb = D50_TO_SRGB.times(blend(warm.sensorToD50, cool.sensorToD50, coolWeight))
        return Solution(
            gains = RggbChannelVector(red / lowest, green, green, blue / lowest),
            transform = ColorSpaceTransform(toSrgb.withNeutralRows()),
        )
    }

    /** Blends in mireds, which follow how colour temperature looks to the eye. */
    private fun coolWeight(kelvin: Int): Float {
        val span = 1f / warm.kelvin - 1f / cool.kelvin
        return if (span == 0f) 0f else ((1f / warm.kelvin - 1f / kelvin) / span).coerceIn(0f, 1f)
    }

    private class Illuminant(val kelvin: Int, val xyzToSensor: FloatArray, val sensorToD50: FloatArray)

    companion object {

        /** Returns null if the camera does not publish its calibration. */
        fun from(characteristics: CameraCharacteristics): KelvinSolver? {
            val first = illuminant(
                characteristics[CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1],
                characteristics[CameraCharacteristics.SENSOR_COLOR_TRANSFORM1],
                characteristics[CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM1],
                characteristics[CameraCharacteristics.SENSOR_FORWARD_MATRIX1],
            ) ?: return null
            val second = illuminant(
                characteristics[CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2]?.toInt(),
                characteristics[CameraCharacteristics.SENSOR_COLOR_TRANSFORM2],
                characteristics[CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM2],
                characteristics[CameraCharacteristics.SENSOR_FORWARD_MATRIX2],
            ) ?: first
            return if (first.kelvin <= second.kelvin) KelvinSolver(first, second) else KelvinSolver(second, first)
        }

        private fun illuminant(
            source: Int?,
            color: ColorSpaceTransform?,
            calibration: ColorSpaceTransform?,
            forward: ColorSpaceTransform?,
        ): Illuminant? {
            if (source == null || color == null || forward == null) return null
            val xyzToReference = color.toFloats()
            return Illuminant(
                kelvin = illuminantKelvin(source) ?: return null,
                xyzToSensor = calibration?.toFloats()?.times(xyzToReference) ?: xyzToReference,
                sensorToD50 = forward.toFloats(),
            )
        }

        private fun illuminantKelvin(source: Int): Int? = when (source) {
            CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1_TUNGSTEN,
            CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1_STANDARD_A,
            -> 2856
            CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1_ISO_STUDIO_TUNGSTEN -> 3200
            CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1_FLUORESCENT,
            CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1_COOL_WHITE_FLUORESCENT,
            -> 4200
            CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1_D50 -> 5000
            CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1_DAYLIGHT,
            CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1_FINE_WEATHER,
            CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1_D55,
            -> 5500
            CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1_CLOUDY_WEATHER,
            CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1_D65,
            -> 6500
            CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1_SHADE,
            CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1_D75,
            -> 7500
            else -> null
        }
    }
}

/** XYZ of a black body at [kelvin], with Y = 1 (Kang et al., valid from 1667 K to 25000 K). */
private fun whitePoint(kelvin: Int): FloatArray {
    val t = kelvin.toDouble()
    val x = if (t < 4000) {
        -0.2661239e9 / (t * t * t) - 0.2343589e6 / (t * t) + 0.8776956e3 / t + 0.179910
    } else {
        -3.0258469e9 / (t * t * t) + 2.1070379e6 / (t * t) + 0.2226347e3 / t + 0.240390
    }
    val y = when {
        t < 2222 -> -1.1063814 * x * x * x - 1.34811020 * x * x + 2.18555832 * x - 0.20219683
        t < 4000 -> -0.9549476 * x * x * x - 1.37418593 * x * x + 2.09137015 * x - 0.16748867
        else -> 3.0817580 * x * x * x - 5.87338670 * x * x + 3.75112997 * x - 0.37001483
    }
    return floatArrayOf((x / y).toFloat(), 1f, ((1 - x - y) / y).toFloat())
}

private fun ColorSpaceTransform.toFloats() =
    FloatArray(9) { getElement(it % 3, it / 3).toFloat() }

private fun blend(a: FloatArray, b: FloatArray, weight: Float) =
    FloatArray(a.size) { a[it] + (b[it] - a[it]) * weight }

/** Multiplies a row-major 3x3 matrix by a 3xN matrix. */
private fun FloatArray.times(other: FloatArray): FloatArray {
    val columns = other.size / 3
    return FloatArray(other.size) { index ->
        val row = index / columns
        val column = index % columns
        (0..2).sumOf { (this[row * 3 + it] * other[it * columns + column]).toDouble() }.toFloat()
    }
}

/** Scales each row to add up to 1, so a balanced grey stays grey. */
private fun FloatArray.withNeutralRows() = Array(9) { index ->
    val row = index / 3 * 3
    val sum = this[row] + this[row + 1] + this[row + 2]
    Rational((this[index] / sum * RATIONAL_SCALE).toInt(), RATIONAL_SCALE)
}
