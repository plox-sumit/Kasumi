package dev.kasumi.camera.camera

/** How far a pinch must pass a lens boundary before the lens changes. It stops flicker at the edge. */
private const val BOUNDARY_MARGIN = 0.04f

/** The lens to use for a zoom level, where 1 is the main lens. */
class ZoomPlan(val lens: Lens, val zoom: Float)

/** Zoom ratio to send to this lens so it shows [zoom]. */
fun Lens.ratioFor(zoom: Float) = (zoom / magnification).coerceIn(zoomRange)

/**
 * Picks the lens for [zoom]. A logical camera is preferred because the hardware switches its lenses
 * without a break. Otherwise this picks the longest lens that is not longer than [zoom].
 */
fun planZoom(lenses: List<Lens>, active: Lens, zoom: Float): ZoomPlan {
    val choices = lenses.filter { it.facing == active.facing && it.type != LensType.Macro }
        .ifEmpty { listOf(active) }
    val target = zoom.coerceIn(choices.minOf { it.reach.start }, choices.maxOf { it.reach.endInclusive })

    val lens = when {
        active.isLogical && target in active.reach -> active
        active.covers(target, choices) -> active
        else -> choices.firstOrNull { it.isLogical && target in it.reach }
            ?: choices.filter { it.magnification <= target && target in it.reach }.maxByOrNull { it.magnification }
            ?: choices.filter { target in it.reach }.minByOrNull { it.magnification }
            ?: active
    }
    return ZoomPlan(lens, target.coerceIn(lens.reach))
}

/** True while [zoom] is between this lens and the next longer one, with a margin on both sides. */
private fun Lens.covers(zoom: Float, choices: List<Lens>): Boolean {
    if (this !in choices) return false
    val next = choices.filter { it.magnification > magnification * (1 + BOUNDARY_MARGIN) }
        .minOfOrNull { it.magnification }
        ?: Float.MAX_VALUE
    return zoom >= reach.start * (1 - BOUNDARY_MARGIN) &&
        zoom < next * (1 + BOUNDARY_MARGIN) &&
        zoom <= reach.endInclusive
}
