package dev.kasumi.camera.look

import android.content.Context
import dev.kasumi.camera.camera.CaptureRatio
import dev.kasumi.camera.camera.CaptureRecipe
import dev.kasumi.camera.camera.LensType
import dev.kasumi.camera.camera.Metering
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private const val MODES_FILE = "modes.json"

/**
 * A one-tap preset: a LUT, effects and capture settings. Effect amounts go from -1 to 1.
 *
 * To add a mode, add one entry to assets/modes.json. Its effect amounts are percentages.
 */
class LookMode(
    val name: String,
    val lutName: String,
    val effects: Map<String, Float>,
    val capture: CaptureRecipe,
) {

    companion object {

        suspend fun loadAll(context: Context): List<LookMode> = withContext(Dispatchers.IO) {
            val modes = JSONArray(context.assets.open(MODES_FILE).bufferedReader().use { it.readText() })
            List(modes.length()) { parse(modes.getJSONObject(it)) }
        }

        private fun parse(json: JSONObject): LookMode {
            val name = json.getString("name")
            val effects = json.getJSONObject("effects")
            val amounts = effects.keys().asSequence().associateWith { effects.getInt(it) / 100f }
            val unknown = amounts.keys - Effects.ids.toSet()
            require(unknown.isEmpty()) { "$name uses unknown effects: $unknown" }
            return LookMode(name, json.getString("lut"), amounts, parseCapture(json.getJSONObject("capture")))
        }

        private fun parseCapture(json: JSONObject) = CaptureRecipe(
            ratio = json.text("ratio")?.let { label -> CaptureRatio.entries.first { it.label == label } },
            lens = json.text("lens")?.let { LensType.valueOf(it) },
            kelvin = json.number("kelvin"),
            isoMax = json.number("isoMax"),
            slowestShutter = json.number("slowestShutter"),
            photoBlur = json.number("photoBlur"),
            ev = json.optDouble("ev", 0.0).toFloat(),
            metering = json.text("metering")?.let { Metering.valueOf(it) } ?: Metering.Scene,
            hasStepPrint = json.optBoolean("stepPrint"),
            hasFlash = json.optBoolean("flash"),
            hasPeaking = json.optBoolean("peaking"),
        )

        private fun JSONObject.text(key: String) = if (has(key)) getString(key) else null

        private fun JSONObject.number(key: String) = if (has(key)) getInt(key) else null
    }
}
