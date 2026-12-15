package dev.kasumi.camera.look

/** Everything the renderer needs: the LUT, the amount of each active effect by id, and ASCII if it is on. */
data class Look(
    val lut: CubeLut? = null,
    val amounts: Map<String, Float> = emptyMap(),
    val ascii: AsciiLook? = null,
    val isSelfie: Boolean = false,
) {

    /** The amounts in the order of [Effects.all]. The renderer reads these for every frame. */
    val values = FloatArray(Effects.all.size) {
        val effect = Effects.all[it]
        amounts[effect.id] ?: effect.neutral
    }
}

/**
 * Draws the picture as characters. A cell darker than [threshold] (0..1) stays empty, and brighter cells
 * get denser characters. Black draws every character in [color], an ARGB value. Coloured takes each
 * cell's own colour. With [hasBackground], the characters are drawn over the picture instead of black.
 */
data class AsciiLook(
    val threshold: Float = 0.25f,
    val isColoured: Boolean = false,
    val hasBackground: Boolean = false,
    val color: Int = 0xFFFFFFFF.toInt(),
)

/** An effect's amount survives while the effect is off, so it comes back at the same strength. */
data class EffectSetting(val amount: Float, val enabled: Boolean)

/** The effects that are on, plus the Pro Adjust values. If both change the same effect, they add up. */
fun combinedAmounts(effects: Map<String, EffectSetting>, adjustments: Map<String, Float>): Map<String, Float> {
    val amounts = effects.filterValues { it.enabled }.mapValues { it.value.amount }.toMutableMap()
    adjustments.forEach { (id, amount) -> amounts[id] = ((amounts[id] ?: 0f) + amount).coerceIn(-1f, 1f) }
    return amounts
}
