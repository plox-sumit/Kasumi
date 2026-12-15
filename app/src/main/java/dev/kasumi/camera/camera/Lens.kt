package dev.kasumi.camera.camera

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.util.Log
import kotlin.math.hypot

private const val TAG = "Lenses"
private const val FULL_FRAME_DIAGONAL_MM = 43.27f
private const val ULTRAWIDE_BELOW_MM = 20f
private const val TELE_FROM_MM = 45f
private const val MACRO_MAX_MEGAPIXELS = 6f
private const val CLOSE_UP_DIOPTERS = 20f

enum class Facing { Back, Front, External }

enum class LensType(val label: String) {
    Ultrawide("Ultrawide"),
    Wide("Wide"),
    Tele("Tele"),
    Macro("Macro"),
    Front("Front"),
    External("External"),
}

/** A camera the app can open: a whole camera, or one physical camera inside a logical camera. */
class Lens(
    val cameraId: String,
    val physicalId: String?,
    val isLogical: Boolean,
    val facing: Facing,
    val type: LensType,
    /** Real focal length in millimetres. */
    val focalLength: Float,
    /** Full-frame equivalent focal length in millimetres, or 0 if the sensor size is unknown. */
    val equivalentFocal: Float,
    /** Can focus at 5 cm or closer. */
    val focusesClose: Boolean,
    /** Zoom level of the uncropped lens, where the main lens facing the same way is 1. */
    val magnification: Float,
    val zoomRange: ClosedFloatingPointRange<Float>,
    val characteristics: CameraCharacteristics,
) {

    val key = if (physicalId == null) cameraId else "$cameraId/$physicalId"

    /** The zoom levels this lens can show, on the same scale as [magnification]. */
    val reach = magnification * zoomRange.start..magnification * zoomRange.endInclusive

    override fun equals(other: Any?) = other is Lens && other.key == key

    override fun hashCode() = key.hashCode()

    override fun toString() =
        "Lens(id=$key, $facing $type, logical=$isLogical, ${focalLength}mm, " +
            "eq=${equivalentFocal}mm, magnification=$magnification, zoom=$zoomRange, close=$focusesClose)"
}

/**
 * Finds every lens that Camera2 reports and that can be opened. [openable] holds the camera ids
 * CameraX can bind. A physical camera that is also listed by itself is added only once.
 */
fun detectLenses(context: Context, openable: Set<String>): List<Lens> {
    val manager = context.getSystemService(CameraManager::class.java)
    val listed = manager.cameraIdList.filter { it in openable }
    val candidates = buildList {
        listed.forEach { id ->
            val characteristics = manager.getCameraCharacteristics(id)
            add(Candidate(id, null, characteristics))
            characteristics.physicalCameraIds.filter { it !in listed }.forEach { physicalId ->
                add(Candidate(id, physicalId, manager.getCameraCharacteristics(physicalId)))
            }
        }
    }
    val mainLenses = candidates.groupBy { it.facing }.mapValues { (_, lenses) -> lenses.first() }
    val lenses = candidates.map { it.toLens(main = mainLenses.getValue(it.facing)) }
    Log.i(TAG, "cameraIdList=${manager.cameraIdList.toList()}, openable=$openable")
    lenses.forEach { Log.i(TAG, it.toString()) }
    return lenses
}

private class Candidate(
    val cameraId: String,
    val physicalId: String?,
    val characteristics: CameraCharacteristics,
) {

    val facing = when (characteristics[CameraCharacteristics.LENS_FACING]) {
        CameraCharacteristics.LENS_FACING_FRONT -> Facing.Front
        CameraCharacteristics.LENS_FACING_BACK -> Facing.Back
        else -> Facing.External
    }
    private val focalLength =
        characteristics[CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.firstOrNull() ?: 0f
    private val equivalentFocal = focalLength * cropFactor()
    private val nearestFocus =
        characteristics[CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE] ?: 0f

    fun toLens(main: Candidate): Lens {
        val zoom = characteristics[CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE]
        return Lens(
            cameraId = cameraId,
            physicalId = physicalId,
            isLogical = characteristics.physicalCameraIds.isNotEmpty(),
            facing = facing,
            type = type(isMain = this === main),
            focalLength = focalLength,
            equivalentFocal = equivalentFocal,
            focusesClose = nearestFocus >= CLOSE_UP_DIOPTERS,
            magnification = if (main.equivalentFocal > 0f && equivalentFocal > 0f) {
                equivalentFocal / main.equivalentFocal
            } else {
                1f
            },
            zoomRange = (zoom?.lower ?: 1f)..(zoom?.upper ?: 1f),
            characteristics = characteristics,
        )
    }

    private fun type(isMain: Boolean) = when {
        facing == Facing.Front -> LensType.Front
        facing == Facing.External -> LensType.External
        !isMain && isMacro() -> LensType.Macro
        equivalentFocal == 0f -> LensType.Wide
        equivalentFocal < ULTRAWIDE_BELOW_MM -> LensType.Ultrawide
        equivalentFocal < TELE_FROM_MM -> LensType.Wide
        else -> LensType.Tele
    }

    /** Camera2 has no macro flag. Dedicated macro cameras are small sensors with fixed focus. */
    private fun isMacro(): Boolean {
        val pixels = characteristics[CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE] ?: return false
        return nearestFocus == 0f && pixels.width * pixels.height / 1e6f < MACRO_MAX_MEGAPIXELS
    }

    /** Uses only the part of the sensor that makes the picture. */
    private fun cropFactor(): Float {
        val sensor = characteristics[CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE] ?: return 0f
        val pixels = characteristics[CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE] ?: return 0f
        val active = characteristics[CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE] ?: return 0f
        val width = sensor.width * active.width() / pixels.width
        val height = sensor.height * active.height() / pixels.height
        return FULL_FRAME_DIAGONAL_MM / hypot(width, height)
    }
}
