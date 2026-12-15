package dev.kasumi.camera.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.roundToInt

private val SliderHeight = 44.dp
private val SampleShape = RoundedCornerShape(10.dp)

/** Hue in degrees, saturation and brightness from 0 to 1. */
private data class Hsv(val hue: Float, val saturation: Float, val value: Float) {

    fun toColor() = Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, saturation, value)))

    companion object {
        fun of(color: Color) = FloatArray(3).let {
            android.graphics.Color.colorToHSV(color.toArgb(), it)
            Hsv(it[0], it[1], it[2])
        }
    }
}

/**
 * Settings: the interface colours. Accent, text and ASCII each take a preset or a custom colour, which
 * applies everywhere at once and stays after a restart. The background stays black.
 */
@Composable
fun SettingsScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    var target by rememberSaveable { mutableStateOf(UiColor.Accent) }
    val current = UiColors[target]
    // The sliders keep their own hue, which a grey colour would lose.
    var hsv by remember(target) { mutableStateOf(Hsv.of(current)) }
    val insets = WindowInsets.safeDrawing.asPaddingValues()
    BackHandler(onBack = onClose)

    fun choose(color: Color, fromSliders: Hsv? = null) {
        hsv = fromSliders ?: Hsv.of(color)
        UiColors.set(context, target, color)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Palette.Ink)
            .blockTaps()
            .verticalScroll(rememberScrollState())
            .padding(
                start = 20.dp,
                end = 20.dp,
                top = insets.calculateTopPadding(),
                bottom = insets.calculateBottomPadding() + 20.dp,
            ),
    ) {
        GalleryHeader("settings", "[ < ]", "Close settings", onClose)
        Caption("// ui colours. the background stays black.")
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth()) {
            UiColor.entries.forEach { which ->
                val isSelected = which == target
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .press("Edit ${which.label} colour") { target = which }
                        .heightIn(min = Dimens.TouchTarget),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.size(10.dp).background(UiColors[which], CircleShape))
                        Label(which.label, color = if (isSelected) Palette.Glow else Palette.PaperDim, size = 14.sp)
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Sample()
        Spacer(Modifier.height(24.dp))
        Caption("presets")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            UiColors.presets.forEach { (name, color) ->
                Swatch(name, color, isSelected = color.toArgb() == current.toArgb()) { choose(color) }
            }
        }
        Spacer(Modifier.height(24.dp))
        Caption("custom   ${hex(current)}")
        HsvRow("hue", hsv.hue / 360f, "${hsv.hue.roundToInt()}") { choose(hsv.copy(hue = it * 360f).toColor(), hsv.copy(hue = it * 360f)) }
        HsvRow("saturation", hsv.saturation, "${(hsv.saturation * 100).roundToInt()}") {
            choose(hsv.copy(saturation = it).toColor(), hsv.copy(saturation = it))
        }
        HsvRow("brightness", hsv.value, "${(hsv.value * 100).roundToInt()}") {
            choose(hsv.copy(value = it).toColor(), hsv.copy(value = it))
        }
        Spacer(Modifier.height(28.dp))
        GalleryButton(
            text = "reset colours",
            description = "Reset colours",
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                UiColors.reset(context)
                hsv = Hsv.of(UiColors[target])
            },
        )
    }
}

/** A button, some text and the ASCII glyphs, in the colours as they are now. */
@Composable
private fun Sample() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, Palette.Line, SampleShape)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .background(Palette.Glow, SampleShape),
            contentAlignment = Alignment.Center,
        ) {
            Glyph("(o)", color = Palette.Ink, size = 14.sp)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Label("sample text", size = 14.sp, align = TextAlign.Start)
            Label("selected", color = Palette.Glow, size = 12.sp, align = TextAlign.Start)
        }
        Glyph("[~] [#]", size = 16.sp)
    }
}

@Composable
private fun Swatch(name: String, color: Color, isSelected: Boolean, onClick: () -> Unit) {
    Column(
        modifier = Modifier.press("Colour $name", onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .border(1.5.dp, if (isSelected) Palette.Paper else Color.Transparent, CircleShape)
                .padding(4.dp)
                .background(color, CircleShape),
        )
        Label(name, color = if (isSelected) Palette.Paper else Palette.PaperDim, size = 10.sp)
    }
}

@Composable
private fun HsvRow(label: String, value: Float, text: String, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(96.dp)) { Label(label, color = Palette.PaperDim, size = 12.sp, align = TextAlign.Start) }
        Slider("Colour $label", value, 0f..1f, onChange, SliderHeight, Modifier.weight(1f))
        Box(Modifier.width(44.dp), contentAlignment = Alignment.CenterEnd) { Label(text, size = 12.sp) }
    }
}

@Composable
private fun Caption(text: String) {
    Label(
        text = text,
        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, top = 8.dp, bottom = 8.dp),
        color = Palette.PaperDim,
        size = 12.sp,
        weight = FontWeight.Medium,
        align = TextAlign.Start,
    )
}

private fun hex(color: Color) = String.format(Locale.ROOT, "#%06X", color.toArgb() and 0xFFFFFF)
