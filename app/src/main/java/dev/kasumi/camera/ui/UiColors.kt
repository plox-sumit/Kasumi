package dev.kasumi.camera.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.edit

private const val PREFERENCES = "ui_colours"

/** The colours a user can change in Settings. The background always stays black. */
enum class UiColor(val label: String, val default: Color) {
    /** Buttons, selected items and other accents. */
    Accent("accent", Color(0xFFE9A23B)),
    Text("text", Color(0xFFF1F0EE)),

    /** The ASCII glyphs of the interface, such as [~] or (o), and the characters of the ASCII mode. */
    Ascii("ascii", Color(0xFFF1F0EE)),
}

/**
 * The one place the interface colours come from. Each is Compose state, so every screen that reads one
 * redraws when it changes. They are saved, so they stay after a restart.
 */
object UiColors {

    val presets = listOf(
        "red" to Color(0xFFE5484D),
        "blue" to Color(0xFF4C8DF6),
        "green" to Color(0xFF46C37B),
        "purple" to Color(0xFFB75CF2),
        "white" to Color(0xFFF1F0EE),
        "amber" to UiColor.Accent.default,
    )

    var accent by mutableStateOf(UiColor.Accent.default)
        private set
    var text by mutableStateOf(UiColor.Text.default)
        private set
    var ascii by mutableStateOf(UiColor.Ascii.default)
        private set

    operator fun get(which: UiColor) = when (which) {
        UiColor.Accent -> accent
        UiColor.Text -> text
        UiColor.Ascii -> ascii
    }

    /** Reads the saved colours. Call before the first screen is drawn. */
    fun load(context: Context) {
        val saved = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        UiColor.entries.forEach { which -> apply(which, Color(saved.getInt(which.name, which.default.toArgb()))) }
    }

    /** Changes one colour everywhere at once, and saves it. */
    fun set(context: Context, which: UiColor, color: Color) {
        apply(which, color)
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit { putInt(which.name, color.toArgb()) }
    }

    fun reset(context: Context) = UiColor.entries.forEach { set(context, it, it.default) }

    private fun apply(which: UiColor, color: Color) {
        when (which) {
            UiColor.Accent -> accent = color
            UiColor.Text -> text = color
            UiColor.Ascii -> ascii = color
        }
    }
}
