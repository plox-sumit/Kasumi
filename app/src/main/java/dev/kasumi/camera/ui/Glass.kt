package dev.kasumi.camera.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** A see-through control surface: a dark veil and a hairline edge. What is behind it shows through. */
fun Modifier.glass(shape: Shape): Modifier = this
    .clip(shape)
    .background(Palette.Veil)
    .border(1.dp, Palette.Line, shape)

/** A click that shrinks the element a little while it is pressed. */
@Composable
fun Modifier.press(description: String, enabled: Boolean = true, onClick: () -> Unit): Modifier {
    val interactions = remember { MutableInteractionSource() }
    val isPressed by interactions.collectIsPressedAsState()
    val scale by animateFloatAsState(if (isPressed) 0.96f else 1f, smoothSpring(), label = "press")
    return this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .semantics { contentDescription = description }
        .clickable(
            interactionSource = interactions,
            indication = null,
            enabled = enabled,
            role = Role.Button,
            onClick = onClick,
        )
}

/** A glyph in a small see-through box. */
@Composable
fun GlassButton(
    glyph: String,
    description: String,
    modifier: Modifier = Modifier,
    tint: Color = Palette.Ascii,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .press(description, onClick = onClick)
            .size(Dimens.TouchTarget)
            .glass(RoundedCornerShape(10.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(glyph, color = tint, size = 15.sp)
    }
}

/** A glyph with no box, such as [ < ] in a header. */
@Composable
fun GlyphButton(
    glyph: String,
    description: String,
    modifier: Modifier = Modifier,
    color: Color = Palette.Ascii,
    size: TextUnit = 20.sp,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .press(description, enabled, onClick)
            .heightIn(min = Dimens.TouchTarget)
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(glyph, color = color, size = size)
    }
}
