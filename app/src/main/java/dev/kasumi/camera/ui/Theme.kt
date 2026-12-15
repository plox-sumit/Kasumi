package dev.kasumi.camera.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kasumi.camera.R
import java.util.Locale

/** Ink, the background, never changes. Text, accent and ASCII come from [UiColors], which Settings sets. */
object Palette {
    val Ink = Color(0xFF07080B)

    /** Text. */
    val Paper: Color get() = UiColors.text
    val PaperDim: Color get() = UiColors.text.copy(alpha = 0.55f)

    /** The one accent colour: buttons, selected items and marks. */
    val Glow: Color get() = UiColors.accent

    /** The interface's ASCII glyphs, such as [~] or (o). */
    val Ascii: Color get() = UiColors.ascii
    val AsciiDim: Color get() = UiColors.ascii.copy(alpha = 0.55f)

    /** Stays red, because it warns. */
    val Record = Color(0xFFFF4A3D)

    /** Hairlines: borders, rules and corner marks. */
    val Line = Color(0xFF2E323A)

    /** The see-through fill behind controls. */
    val Veil = Color.Black.copy(alpha = 0.5f)
}

/** The gallery's surfaces. Everything it marks as chosen or doable uses the one accent colour. */
object GalleryPalette {
    val Card = Color(0xFF0E1015)
    val Edge = Color(0xFF262A33)

    /** The fill of a chosen tab or option, with [SelectedText] on it. */
    val SelectedFill: Color get() = UiColors.accent.copy(alpha = 0.28f)
    val SelectedEdge: Color get() = UiColors.accent
    val SelectedText: Color get() = UiColors.accent

    /** What can be done, such as a new album. */
    val Action: Color get() = UiColors.accent

    /** Filled main buttons, with [Palette.Ink] text. */
    val Primary: Color get() = UiColors.accent

    /** Stays red, because it deletes. */
    val Red = Color(0xFFE5534B)
}

object Dimens {
    val PanelRadius = 16.dp
    val PanelPadding = 10.dp

    /** Panel radius minus panel padding, so the corners share one centre. */
    val ChipRadius = 6.dp
    val TouchTarget = 48.dp
}

internal val GeistMono = FontFamily(
    Font(
        resId = R.font.geist_mono,
        weight = FontWeight.Medium,
        variationSettings = FontVariation.Settings(FontVariation.weight(500)),
    ),
    Font(
        resId = R.font.geist_mono,
        weight = FontWeight.Bold,
        variationSettings = FontVariation.Settings(FontVariation.weight(700)),
    ),
)

/** The spring that every moving part uses. */
fun <T> smoothSpring(): SpringSpec<T> =
    spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow)

/** Text in the app's voice: monospace and lowercase. */
@Composable
fun Label(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Palette.Paper,
    size: TextUnit = 11.sp,
    weight: FontWeight = FontWeight.Medium,
    align: TextAlign = TextAlign.Center,
) {
    BasicText(
        text = text.lowercase(Locale.ROOT),
        modifier = modifier,
        style = TextStyle(
            color = color,
            fontSize = size,
            fontFamily = GeistMono,
            fontWeight = weight,
            textAlign = align,
        ),
        overflow = TextOverflow.Ellipsis,
        maxLines = 1,
    )
}

/** An ASCII icon, such as [+] or (o). The element that holds it describes what it does. */
@Composable
fun Glyph(glyph: String, modifier: Modifier = Modifier, color: Color = Palette.Ascii, size: TextUnit = 18.sp) =
    Label(glyph, modifier, color, size, FontWeight.Bold)

/** A tag that reads KEY = "value", in a thin box. Its fill is see-through. */
@Composable
fun Tag(
    key: String,
    value: String,
    color: Color,
    modifier: Modifier = Modifier,
    keyColor: Color = color,
    valueColor: Color = color,
    keySize: TextUnit = 13.sp,
    keyWeight: FontWeight = FontWeight.Bold,
    size: TextUnit = 13.sp,
) {
    BasicText(
        text = buildAnnotatedString {
            withStyle(SpanStyle(color = keyColor, fontSize = keySize, fontWeight = keyWeight)) { append("$key = ") }
            withStyle(SpanStyle(color = valueColor)) { append("\"$value\"") }
        },
        modifier = modifier
            .background(Palette.Veil)
            .border(1.5.dp, color)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        style = TextStyle(fontSize = size, fontFamily = GeistMono, fontWeight = FontWeight.Bold),
        overflow = TextOverflow.Ellipsis,
        maxLines = 1,
    )
}
