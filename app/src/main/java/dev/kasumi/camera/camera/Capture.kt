package dev.kasumi.camera.camera

import android.util.Rational
import android.util.Size

enum class CaptureMode { Photo, Video }

enum class CaptureRatio(val label: String, private val portrait: Rational?) {
    Standard("4:3", Rational(3, 4)),
    Classic("3:2", Rational(2, 3)),
    Portrait("4:5", Rational(4, 5)),
    Square("1:1", Rational(1, 1)),
    Wide("16:9", Rational(9, 16)),
    Cinema("2.39", Rational(100, 239)),
    Full("Full", null),
    ;

    /** Width over height with the phone upright. Full screen uses the shape of [screen]. */
    fun portrait(screen: Size): Rational = portrait ?: Rational(screen.width, screen.height)
}

/** Capture settings of a mode. Null means the mode doesn't change that setting. */
class CaptureRecipe(
    val ratio: CaptureRatio?,
    /** Used only if the phone has this type of lens. */
    val lens: LensType?,
    val kelvin: Int?,
    val isoMax: Int?,
    /** As a fraction of a second, so 60 means 1/60 s. */
    val slowestShutter: Int?,
    /** As a fraction of a second, so 10 means 1/10 s. */
    val photoBlur: Int?,
    val ev: Float,
    val metering: Metering,
    val hasStepPrint: Boolean,
    val hasFlash: Boolean,
    val hasPeaking: Boolean,
)
