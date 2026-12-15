package dev.kasumi.camera.camera

import android.util.Range
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt

private const val NANOS_PER_SECOND = 1_000_000_000L

/** Short enough to hold by hand. Slower speeds are used only to stay under an ISO cap. */
private const val COMFORTABLE_NS = NANOS_PER_SECOND / 100
private const val HIGHEST_AUTO_ISO = 3200

/** How bright the metered area should be in linear light, where 1 is white. */
private const val MIDDLE_TARGET = 0.17f
private const val HIGHLIGHT_TARGET = 0.72f

/** Smaller steps than this can't be seen, and following them would make the picture flicker. */
private const val DEAD_ZONE_EV = 0.12f
private const val LARGEST_STEP_EV = 2f
private const val DAMPING = 0.7f
private const val DARKEST_READING = 0.002f

/** What the automatic exposure looks at. */
enum class Metering {
    /** The whole picture. */
    Scene,

    /** A small area, which becomes middle grey. */
    Spot,

    /** The brightest part, which stays just below white. */
    Highlight,
}

data class Exposure(val iso: Int, val shutterNs: Long) {

    /** The light it gathers: ISO times nanoseconds. */
    val total get() = iso.toDouble() * shutterNs
}

/**
 * Chooses ISO and shutter speed for limits that Android's automatic exposure can't follow: an ISO cap,
 * a slowest shutter speed, the slow shutter for step printing, and spot or highlight metering.
 */
class ExposurePlan(private val isoRange: Range<Int>, private val shutterRange: Range<Long>) {

    /**
     * Splits [total] into ISO and shutter speed. The limits always win, so the picture is darker if they
     * don't let in enough light. [lightPeriodNs] is how often electric lights pulse.
     */
    fun split(total: Double, settings: ProSettings, lightPeriodNs: Long): Exposure {
        val frameNs = NANOS_PER_SECOND / settings.frameRate
        val slowest = minOf(settings.slowestNs ?: frameNs, frameNs)
        val isoMax = minOf(settings.isoMax ?: HIGHEST_AUTO_ISO, isoRange.upper)
        val preferred = if (settings.hasStepPrint) slowest else minOf(COMFORTABLE_NS, slowest)

        var shutter = minOf(preferred.toDouble(), total / isoRange.lower)
        if (total / shutter > isoMax) shutter = minOf(total / isoMax, slowest.toDouble())
        // A whole number of light pulses keeps bands out of the picture.
        if (shutter >= lightPeriodNs) shutter = (shutter / lightPeriodNs).toLong() * lightPeriodNs.toDouble()

        val shutterNs = shutter.toLong().coerceIn(shutterRange.lower, shutterRange.upper)
        val iso = (total / shutterNs).roundToInt().coerceIn(isoRange.lower, isoMax)
        return Exposure(iso, shutterNs)
    }

    /**
     * The next exposure when the metered area has this linear [brightness], or null if it is already
     * close to its target. [ev] makes the target brighter or darker.
     */
    fun next(
        current: Exposure,
        brightness: Float,
        ev: Float,
        settings: ProSettings,
        lightPeriodNs: Long,
    ): Exposure? {
        val middle = if (settings.metering == Metering.Highlight) HIGHLIGHT_TARGET else MIDDLE_TARGET
        val target = middle * 2f.pow(ev)
        val error = log2(target / brightness.coerceAtLeast(DARKEST_READING))
        if (abs(error) < DEAD_ZONE_EV) return null

        val step = (error * DAMPING).coerceIn(-LARGEST_STEP_EV, LARGEST_STEP_EV)
        val next = split(current.total * 2.0.pow(step.toDouble()), settings, lightPeriodNs)
        return next.takeIf { it != current }
    }

    /** The same brightness with a shutter speed up to [blurNs]. It is shorter if the scene is too bright. */
    fun blurred(total: Double, blurNs: Long): Exposure {
        val shutterNs = minOf(blurNs.toDouble(), total / isoRange.lower).toLong()
            .coerceIn(shutterRange.lower, shutterRange.upper)
        val iso = (total / shutterNs).roundToInt().coerceIn(isoRange.lower, isoRange.upper)
        return Exposure(iso, shutterNs)
    }
}
