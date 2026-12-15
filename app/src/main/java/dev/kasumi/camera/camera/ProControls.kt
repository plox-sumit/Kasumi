package dev.kasumi.camera.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.util.Range
import androidx.camera.camera2.interop.CameraCaptureSessionInterop
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt

private const val NANOS_PER_SECOND = 1_000_000_000L
private const val FOCUS_STEPS = 60
private const val FRAME_RATE = 30
private const val FILM_FRAME_RATE = 24
private const val LIGHT_PERIOD_50_HZ_NS = NANOS_PER_SECOND / 100
private const val LIGHT_PERIOD_60_HZ_NS = NANOS_PER_SECOND / 120

private val ISO_STOPS = listOf(
    25, 32, 40, 50, 64, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000,
    1250, 1600, 2000, 2500, 3200, 4000, 5000, 6400, 8000, 10000, 12800, 25600, 51200,
)
private val SHUTTER_FRACTIONS = listOf(
    16000, 12800, 10000, 8000, 6400, 5000, 4000, 3200, 2500, 2000, 1600, 1250, 1000, 800, 640, 500,
    400, 320, 250, 200, 160, 125, 100, 80, 60, 50, 48, 40, 30, 25, 24, 20, 15, 13, 10, 8, 6, 5, 4, 3, 2,
)
private val SHUTTER_SECONDS = listOf(1, 2, 4, 8, 15, 30)
private val KELVIN_STOPS = (2300..10000 step 100).toList()
private val SLOWEST_FRACTIONS = listOf(1000, 500, 250, 125, 100, 60, 50, 30)
private val BLUR_FRACTIONS = listOf(30, 25, 20, 15, 13, 10, 8, 6, 5, 4)
private val SWITCH_LABELS = listOf("Off", "On")

private val WHITE_BALANCE_PRESETS = mapOf(
    CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT to "Bulb",
    CameraMetadata.CONTROL_AWB_MODE_WARM_FLUORESCENT to "Warm",
    CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT to "Fluo",
    CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT to "Sun",
    CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT to "Cloud",
    CameraMetadata.CONTROL_AWB_MODE_SHADE to "Shade",
    CameraMetadata.CONTROL_AWB_MODE_TWILIGHT to "Dusk",
)

/** Controls with only a few options have [isChoice] set. They change with a tap instead of a dial. */
enum class ProControl(
    val label: String,
    val autoLabel: String = "Auto",
    val isChoice: Boolean = false,
    /** True if it does nothing while ISO and shutter are manual. */
    val needsAutoExposure: Boolean = false,
) {
    Iso("ISO"),
    Shutter("S"),
    Focus("F"),
    WhiteBalance("WB"),
    Exposure("EV", autoLabel = "0"),
    IsoMax("ISO max", autoLabel = "Off", needsAutoExposure = true),
    Slowest("S limit", autoLabel = "Off", needsAutoExposure = true),
    PhotoBlur("Blur", autoLabel = "Off", needsAutoExposure = true),
    Meter("Meter", isChoice = true, needsAutoExposure = true),
    StepPrint("Step", isChoice = true),
    Flash("Flash", isChoice = true),
    Peaking("Peak", isChoice = true),
}

sealed interface WhiteBalance {
    data class Kelvin(val value: Int) : WhiteBalance
    data class Preset(val mode: Int) : WhiteBalance
}

/** Manual settings. Null means automatic. ISO and shutter are always set together. */
data class ProSettings(
    val iso: Int? = null,
    val shutterNs: Long? = null,
    val focusDiopters: Float? = null,
    val whiteBalance: WhiteBalance? = null,
    val exposureIndex: Int = 0,
    /** Limits for automatic exposure. */
    val isoMax: Int? = null,
    val slowestNs: Long? = null,
    val metering: Metering = Metering.Scene,
    /** Photos use a shutter speed up to this slow, so that movement blurs. */
    val photoBlurNs: Long? = null,
    /** Films at 24 fps, and holds each blended picture for 3 frames. */
    val hasStepPrint: Boolean = false,
    val hasFlash: Boolean = false,
    val hasPeaking: Boolean = false,
) {

    val isExposureManual get() = iso != null && shutterNs != null

    val frameRate get() = if (hasStepPrint) FILM_FRAME_RATE else FRAME_RATE

    /** True if the limits need [ExposurePlan] instead of Android's automatic exposure. */
    val needsPlan: Boolean
        get() {
            val limitsShutter = slowestNs != null && slowestNs < NANOS_PER_SECOND / frameRate
            return !isExposureManual &&
                (isoMax != null || limitsShutter || metering != Metering.Scene || hasStepPrint)
        }

    fun isAuto(control: ProControl) = when (control) {
        ProControl.Iso, ProControl.Shutter -> !isExposureManual
        ProControl.Focus -> focusDiopters == null
        ProControl.WhiteBalance -> whiteBalance == null
        ProControl.Exposure -> exposureIndex == 0
        ProControl.IsoMax -> isoMax == null
        ProControl.Slowest -> slowestNs == null
        ProControl.PhotoBlur -> photoBlurNs == null
        ProControl.Meter -> metering == Metering.Scene
        ProControl.StepPrint -> !hasStepPrint
        ProControl.Flash -> !hasFlash
        ProControl.Peaking -> !hasPeaking
    }

    fun withAuto(control: ProControl) = when (control) {
        ProControl.Iso, ProControl.Shutter -> copy(iso = null, shutterNs = null)
        ProControl.Focus -> copy(focusDiopters = null)
        ProControl.WhiteBalance -> copy(whiteBalance = null)
        ProControl.Exposure -> copy(exposureIndex = 0)
        ProControl.IsoMax -> copy(isoMax = null)
        ProControl.Slowest -> copy(slowestNs = null)
        ProControl.PhotoBlur -> copy(photoBlurNs = null)
        ProControl.Meter -> copy(metering = Metering.Scene)
        ProControl.StepPrint -> copy(hasStepPrint = false)
        ProControl.Flash -> copy(hasFlash = false)
        ProControl.Peaking -> copy(hasPeaking = false)
    }
}

/** The values the sensor used for the latest frame. */
data class Readout(
    val iso: Int? = null,
    val shutterNs: Long? = null,
    val focusDiopters: Float? = null,
    val activePhysicalId: String? = null,
    /** How often electric lights pulse: twice for each cycle of the mains supply. */
    val lightPeriodNs: Long = LIGHT_PERIOD_50_HZ_NS,
) {

    val exposure: Exposure?
        get() = if (iso != null && shutterNs != null) Exposure(iso, shutterNs) else null

    companion object {

        fun from(result: CaptureResult) = Readout(
            iso = result[CaptureResult.SENSOR_SENSITIVITY],
            shutterNs = result[CaptureResult.SENSOR_EXPOSURE_TIME],
            focusDiopters = result[CaptureResult.LENS_FOCUS_DISTANCE],
            activePhysicalId = result[CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID],
            lightPeriodNs = when (result[CaptureResult.STATISTICS_SCENE_FLICKER]) {
                CameraMetadata.STATISTICS_SCENE_FLICKER_60HZ -> LIGHT_PERIOD_60_HZ_NS
                else -> LIGHT_PERIOD_50_HZ_NS
            },
        )
    }
}

/** The manual values one lens supports. A list is empty if the lens does not support that control. */
class ProCapabilities(characteristics: CameraCharacteristics) {

    private val capabilities =
        characteristics[CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES]?.toSet().orEmpty()
    private val requestKeys = characteristics.availableCaptureRequestKeys.toSet()
    private val hasManualSensor =
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in capabilities &&
            CameraMetadata.CONTROL_AE_MODE_OFF in
            characteristics[CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES]!!.toList()

    private val isoStops: List<Int> =
        characteristics[CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE]
            ?.takeIf { hasManualSensor }
            ?.let { range -> (ISO_STOPS.filter { it in range } + range.lower + range.upper).distinct().sorted() }
            .orEmpty()

    private val shutterStops: List<Long> =
        characteristics[CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE]
            ?.takeIf { hasManualSensor }
            ?.let { range ->
                val stops = SHUTTER_FRACTIONS.map { NANOS_PER_SECOND / it } +
                    SHUTTER_SECONDS.map { it * NANOS_PER_SECOND }
                stops.filter { it in range }
            }
            .orEmpty()

    private val focusStops: List<Float> =
        (characteristics[CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE] ?: 0f)
            .takeIf {
                it > 0f && CaptureRequest.LENS_FOCUS_DISTANCE in requestKeys &&
                    CameraMetadata.CONTROL_AF_MODE_OFF in
                    characteristics[CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES]!!.toList()
            }
            ?.let { nearest -> List(FOCUS_STEPS + 1) { nearest * it / FOCUS_STEPS } }
            .orEmpty()

    /** Uncalibrated lenses report focus on an arbitrary scale, so real distances would be wrong. */
    private val hasFocusDistances =
        characteristics[CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION].let {
            it == CameraMetadata.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_APPROXIMATE ||
                it == CameraMetadata.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_CALIBRATED
        }

    private val whiteBalanceModes =
        characteristics[CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES]?.toList().orEmpty()

    private val kelvinSolver: KelvinSolver? =
        if (CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING in capabilities &&
            CameraMetadata.CONTROL_AWB_MODE_OFF in whiteBalanceModes
        ) {
            KelvinSolver.from(characteristics)
        } else {
            null
        }

    private val whiteBalanceStops: List<WhiteBalance> =
        if (kelvinSolver != null) {
            KELVIN_STOPS.map { WhiteBalance.Kelvin(it) }
        } else {
            WHITE_BALANCE_PRESETS.keys.filter { it in whiteBalanceModes }.map { WhiteBalance.Preset(it) }
        }

    /** Null if the lens has no manual exposure. */
    val exposurePlan: ExposurePlan? = run {
        val iso = characteristics[CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE]
        val shutter = characteristics[CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE]
        if (hasManualSensor && iso != null && shutter != null) ExposurePlan(iso, shutter) else null
    }

    private val slowestStops = limitStops(SLOWEST_FRACTIONS)
    private val blurStops = limitStops(BLUR_FRACTIONS)

    private val meterings = if (exposurePlan == null) emptyList() else Metering.entries

    private val hasFlash = characteristics[CameraCharacteristics.FLASH_INFO_AVAILABLE] == true

    /** Frame rates the lens can hold without speeding up or slowing down. */
    private val fixedFrameRates: Set<Int> =
        characteristics[CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES]
            ?.filter { it.lower == it.upper }
            ?.map { it.upper }
            ?.toSet()
            .orEmpty()

    /** The size of one exposure compensation step in EV. */
    val exposureStep =
        characteristics[CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP]?.toFloat() ?: 0f

    /** Exposure compensation values, counted in steps. */
    val exposureStops: List<Int> =
        characteristics[CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE]
            ?.takeIf { it.lower < it.upper && exposureStep > 0f }
            ?.let { (it.lower..it.upper).toList() }
            .orEmpty()

    val controls = ProControl.entries.filter { labels(it).isNotEmpty() }

    /** The text for each stop of [control], in dial order. */
    fun labels(control: ProControl): List<String> = when (control) {
        ProControl.Iso -> isoStops.map { "$it" }
        ProControl.Shutter -> shutterStops.map { shutterLabel(it) }
        ProControl.Focus -> focusStops.map { focusLabel(it) }
        ProControl.WhiteBalance -> whiteBalanceStops.map { whiteBalanceLabel(it) }
        ProControl.Exposure -> exposureStops.map { exposureLabel(it) }
        ProControl.IsoMax -> if (exposurePlan == null) emptyList() else isoStops.map { "$it" }
        ProControl.Slowest -> slowestStops.map { shutterLabel(it) }
        ProControl.PhotoBlur -> blurStops.map { shutterLabel(it) }
        ProControl.Meter -> meterings.map { it.name }
        ProControl.StepPrint ->
            if (exposurePlan != null && FILM_FRAME_RATE in fixedFrameRates) SWITCH_LABELS else emptyList()
        ProControl.Flash -> if (hasFlash) SWITCH_LABELS else emptyList()
        ProControl.Peaking -> SWITCH_LABELS
    }

    /** The stop closest to what the camera is using now. */
    fun index(control: ProControl, settings: ProSettings, readout: Readout): Int = when (control) {
        ProControl.Iso -> isoStops.nearest(settings.iso ?: readout.iso) { ln(it.toFloat()) }
        ProControl.Shutter -> shutterStops.nearest(settings.shutterNs ?: readout.shutterNs) { ln(it.toFloat()) }
        ProControl.Focus -> focusStops.nearest(settings.focusDiopters ?: readout.focusDiopters) { it }
        ProControl.WhiteBalance -> {
            val fallback = WhiteBalance.Kelvin(5500)
            whiteBalanceStops.indexOf(settings.whiteBalance ?: fallback).coerceAtLeast(0)
        }
        ProControl.Exposure -> exposureStops.indexOf(settings.exposureIndex).coerceAtLeast(0)
        ProControl.IsoMax -> isoStops.nearest(settings.isoMax ?: isoStops.lastOrNull()) { ln(it.toFloat()) }
        ProControl.Slowest -> slowestStops.nearest(settings.slowestNs ?: slowestStops.lastOrNull()) { ln(it.toFloat()) }
        ProControl.PhotoBlur -> blurStops.nearest(settings.photoBlurNs) { ln(it.toFloat()) }
        ProControl.Meter -> settings.metering.ordinal
        ProControl.StepPrint -> if (settings.hasStepPrint) 1 else 0
        ProControl.Flash -> if (settings.hasFlash) 1 else 0
        ProControl.Peaking -> if (settings.hasPeaking) 1 else 0
    }

    /**
     * Sets [control] to stop [index]. The camera can't meter ISO and shutter separately, so when one
     * becomes manual, the other keeps its latest metered value.
     */
    fun select(control: ProControl, index: Int, settings: ProSettings, readout: Readout) = when (control) {
        ProControl.Iso -> settings.copy(
            iso = isoStops[index],
            shutterNs = shutterStops[index(ProControl.Shutter, settings, readout)],
        )
        ProControl.Shutter -> settings.copy(
            iso = isoStops[index(ProControl.Iso, settings, readout)],
            shutterNs = shutterStops[index],
        )
        ProControl.Focus -> settings.copy(focusDiopters = focusStops[index])
        ProControl.WhiteBalance -> settings.copy(whiteBalance = whiteBalanceStops[index])
        ProControl.Exposure -> settings.copy(exposureIndex = exposureStops[index])
        ProControl.IsoMax -> settings.copy(isoMax = isoStops[index])
        ProControl.Slowest -> settings.copy(slowestNs = slowestStops[index])
        ProControl.PhotoBlur -> settings.copy(photoBlurNs = blurStops[index])
        ProControl.Meter -> settings.copy(metering = meterings[index])
        ProControl.StepPrint -> settings.copy(hasStepPrint = index == 1)
        ProControl.Flash -> settings.copy(hasFlash = index == 1)
        ProControl.Peaking -> settings.copy(hasPeaking = index == 1)
    }

    /** A mode's capture settings, using the closest values this lens supports. */
    fun settingsFor(recipe: CaptureRecipe) = fit(
        ProSettings(
            whiteBalance = recipe.kelvin?.let { WhiteBalance.Kelvin(it) },
            exposureIndex = if (exposureStep > 0f) (recipe.ev / exposureStep).roundToInt() else 0,
            isoMax = recipe.isoMax,
            slowestNs = recipe.slowestShutter?.let { NANOS_PER_SECOND / it },
            metering = recipe.metering,
            photoBlurNs = recipe.photoBlur?.let { NANOS_PER_SECOND / it },
            hasStepPrint = recipe.hasStepPrint,
            hasFlash = recipe.hasFlash,
            hasPeaking = recipe.hasPeaking,
        ),
    )

    /** Moves [settings] made on another lens to the closest values this lens supports. */
    fun fit(settings: ProSettings): ProSettings {
        val unknown = Readout()
        return ProControl.entries.fold(settings) { fitted, control ->
            when {
                fitted.isAuto(control) -> fitted
                control !in controls -> fitted.withAuto(control)
                control == ProControl.WhiteBalance && fitted.whiteBalance !in whiteBalanceStops ->
                    fitted.withAuto(control)
                else -> select(control, index(control, fitted, unknown), fitted, unknown)
            }
        }
    }

    /** Writes [settings]. [planned] is the exposure to use while [ProSettings.needsPlan] is true. */
    fun write(settings: ProSettings, planned: Exposure?, request: CameraCaptureSessionInterop) {
        // An earlier frame cannot contain a flash or a shutter speed applied just for this shot.
        if (settings.hasFlash || settings.photoBlurNs != null || settings.isExposureManual) {
            request.setCaptureRequestOption(CaptureRequest.CONTROL_ENABLE_ZSL, false)
        }
        val frameRate = settings.frameRate
        if (frameRate in fixedFrameRates) {
            request.setCaptureRequestOption(
                CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                Range(frameRate, frameRate),
            )
        }
        val manual = Readout(settings.iso, settings.shutterNs).exposure ?: planned
        if (manual != null) {
            request.setCaptureRequestOption(
                CaptureRequest.CONTROL_AE_MODE,
                CameraMetadata.CONTROL_AE_MODE_OFF,
            )
            request.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, manual.iso)
            request.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, manual.shutterNs)
            request.setCaptureRequestOption(
                CaptureRequest.SENSOR_FRAME_DURATION,
                maxOf(manual.shutterNs, NANOS_PER_SECOND / frameRate),
            )
        }
        settings.focusDiopters?.let {
            request.setCaptureRequestOption(
                CaptureRequest.CONTROL_AF_MODE,
                CameraMetadata.CONTROL_AF_MODE_OFF,
            )
            request.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, it)
        }
        when (val whiteBalance = settings.whiteBalance) {
            null -> Unit
            is WhiteBalance.Preset ->
                request.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, whiteBalance.mode)
            is WhiteBalance.Kelvin -> kelvinSolver?.solve(whiteBalance.value)?.let {
                request.setCaptureRequestOption(
                    CaptureRequest.CONTROL_AWB_MODE,
                    CameraMetadata.CONTROL_AWB_MODE_OFF,
                )
                request.setCaptureRequestOption(
                    CaptureRequest.COLOR_CORRECTION_MODE,
                    CameraMetadata.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX,
                )
                request.setCaptureRequestOption(CaptureRequest.COLOR_CORRECTION_GAINS, it.gains)
                request.setCaptureRequestOption(CaptureRequest.COLOR_CORRECTION_TRANSFORM, it.transform)
            }
        }
    }

    private fun limitStops(fractions: List<Int>): List<Long> =
        if (exposurePlan == null) emptyList() else fractions.map { NANOS_PER_SECOND / it }

    private fun shutterLabel(nanos: Long) =
        if (nanos >= NANOS_PER_SECOND) {
            "${nanos / NANOS_PER_SECOND}s"
        } else {
            "1/${(NANOS_PER_SECOND.toDouble() / nanos).roundToInt()}"
        }

    private fun focusLabel(diopters: Float) = when {
        diopters == 0f -> "∞"
        !hasFocusDistances -> "${(diopters / focusStops.last() * 100).roundToInt()}"
        diopters < 1f -> "${(10 / diopters).roundToInt() / 10f}m"
        else -> "${(100 / diopters).roundToInt()}cm"
    }

    private fun whiteBalanceLabel(whiteBalance: WhiteBalance) = when (whiteBalance) {
        is WhiteBalance.Kelvin -> "${whiteBalance.value}K"
        is WhiteBalance.Preset -> WHITE_BALANCE_PRESETS.getValue(whiteBalance.mode)
    }

    private fun exposureLabel(index: Int): String {
        val tenths = (index * exposureStep * 10).roundToInt()
        return if (tenths > 0) "+${tenths / 10f}" else "${tenths / 10f}"
    }

    private fun <T> List<T>.nearest(value: T?, scale: (T) -> Float): Int {
        if (value == null || isEmpty()) return 0
        return indices.minBy { abs(scale(this[it]) - scale(value)) }
    }
}
