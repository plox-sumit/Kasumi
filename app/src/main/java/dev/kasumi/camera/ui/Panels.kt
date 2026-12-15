package dev.kasumi.camera.ui

import android.graphics.Bitmap
import android.util.Size as ScreenSize
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kasumi.camera.CameraState
import dev.kasumi.camera.camera.CaptureMode
import dev.kasumi.camera.camera.CaptureRatio
import dev.kasumi.camera.camera.Lens
import dev.kasumi.camera.camera.ProCapabilities
import dev.kasumi.camera.camera.ProControl
import dev.kasumi.camera.camera.ProSettings
import dev.kasumi.camera.camera.Readout
import dev.kasumi.camera.look.AsciiLook
import dev.kasumi.camera.look.Effect
import dev.kasumi.camera.look.EffectGroup
import dev.kasumi.camera.look.EffectSetting
import dev.kasumi.camera.look.Effects
import dev.kasumi.camera.look.LookMode
import dev.kasumi.camera.look.LutEntry
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Each effect dial stop is 1%, so the stops are closer together than on the other dials. */
private const val AMOUNT_STOPS = 100
private val AmountSpacing = 5.dp
private const val ZOOM_MATCH = 0.02f
private val CROP_FACTORS = listOf(2f, 3f)
private val ThumbnailSize = 72.dp
private val MarkInset = 6.dp
private val ModeWidth = 124.dp
private val GuideWidth = 128.dp
private val SliderHeight = 42.dp

/** Half a row shows at the bottom, as a hint that the list scrolls. */
private val SlidersHeight = SliderHeight * 4.5f
private val GlyphSize = 26.dp
private val ChipShape = RoundedCornerShape(Dimens.ChipRadius)

/** Automatic white balance has no Kelvin readout, and a limit that is off has no value. */
private val NO_READOUT =
    setOf(ProControl.WhiteBalance, ProControl.IsoMax, ProControl.Slowest, ProControl.PhotoBlur)

@Composable
fun ModesPanel(
    modes: List<LookMode>,
    selected: LookMode?,
    luts: List<LutEntry>,
    thumbnail: @Composable (LutEntry) -> Bitmap?,
    enabled: Boolean,
    isAscii: Boolean,
    ascii: AsciiLook,
    onSelect: (LookMode?) -> Unit,
    onAscii: () -> Unit,
    onAsciiChange: (AsciiLook) -> Unit,
) {
    val lutsByName = remember(luts) { luts.filter { it.isBundled }.associateBy { it.name } }
    Column {
        ModesRow(modes, selected, lutsByName, thumbnail, enabled, isAscii, onSelect, onAscii)
        if (isAscii) AsciiControls(ascii, onAsciiChange)
    }
}

/** The threshold, black or coloured characters, and whether photos and videos keep the picture behind them. */
@Composable
private fun AsciiControls(ascii: AsciiLook, onChange: (AsciiLook) -> Unit) {
    Column(Modifier.padding(top = 6.dp)) {
        SliderRow(
            label = "Threshold",
            value = ascii.threshold,
            range = 0f..1f,
            text = "${(ascii.threshold * 100).roundToInt()}",
            onChange = { onChange(ascii.copy(threshold = (it * 100).roundToInt() / 100f)) },
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            OptionTab("black", "ASCII black", !ascii.isColoured) { onChange(ascii.copy(isColoured = false)) }
            OptionTab("coloured", "ASCII coloured", ascii.isColoured) { onChange(ascii.copy(isColoured = true)) }
            Spacer(Modifier.weight(1f))
            OptionTab("ascii only", "Capture ASCII only", !ascii.hasBackground) {
                onChange(ascii.copy(hasBackground = false))
            }
            OptionTab("+ live", "Capture ASCII and live background", ascii.hasBackground) {
                onChange(ascii.copy(hasBackground = true))
            }
        }
    }
}

@Composable
private fun OptionTab(label: String, description: String, isSelected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .press(description, onClick = onClick)
            .heightIn(min = Dimens.TouchTarget)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Label(label, color = if (isSelected) Palette.Glow else Palette.PaperDim, size = 12.sp)
    }
}

@Composable
private fun ModesRow(
    modes: List<LookMode>,
    selected: LookMode?,
    lutsByName: Map<String, LutEntry>,
    thumbnail: @Composable (LutEntry) -> Bitmap?,
    enabled: Boolean,
    isAscii: Boolean,
    onSelect: (LookMode?) -> Unit,
    onAscii: () -> Unit,
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.35f),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "none") {
            PictureTile("None", "Mode None", selected == null && !isAscii, enabled = enabled, index = 0, glyph = "[ ]") {
                onSelect(null)
            }
        }
        itemsIndexed(modes, key = { _, mode -> mode.name }) { index, mode ->
            val lut = lutsByName[mode.lutName]
            PictureTile(
                name = mode.name,
                description = "Mode ${mode.name}",
                isSelected = mode == selected,
                width = ModeWidth,
                enabled = enabled,
                index = index + 1,
                thumbnail = lut?.let { thumbnail(it) },
                onClick = { onSelect(mode) },
            )
        }
        item(key = "ascii") {
            PictureTile(
                name = "ASCII",
                description = "Mode ASCII",
                isSelected = isAscii,
                enabled = enabled,
                index = modes.size + 1,
                glyph = "#@:",
                onClick = onAscii,
            )
        }
    }
}

@Composable
fun RatioPanel(
    selected: CaptureRatio,
    screen: ScreenSize,
    enabled: Boolean,
    onSelect: (CaptureRatio) -> Unit,
) {
    PanelRow {
        CaptureRatio.entries.forEach { ratio ->
            val aspect = ratio.portrait(screen).toFloat()
            Chip(
                isSelected = ratio == selected,
                description = "Ratio ${ratio.label}",
                enabled = enabled,
                modifier = Modifier.weight(1f),
                onClick = { onSelect(ratio) },
            ) {
                Canvas(Modifier.size(GlyphSize)) {
                    val shape = Size(size.height * aspect, size.height)
                    drawRoundRect(
                        color = Palette.Paper,
                        topLeft = Offset(center.x - shape.width / 2, 0f),
                        size = shape,
                        cornerRadius = CornerRadius(3.dp.toPx()),
                        style = Stroke(1.5.dp.toPx()),
                    )
                }
                Label(ratio.label)
            }
        }
    }
}

/** Tapping the chosen guide again flips it, if it has another direction. */
@Composable
fun GridPanel(selected: Grid, flip: GridFlip, onSelect: (Grid) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(Grid.entries.chunked(2), key = { it.first().name }) { pair ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                pair.forEach { grid ->
                    val isSelected = grid == selected
                    Chip(
                        isSelected = isSelected,
                        description = "Grid ${grid.label}",
                        modifier = Modifier.width(GuideWidth),
                        onClick = { onSelect(grid) },
                    ) {
                        // A 3:4 frame. In a square, some of the guides look the same.
                        val frame = Modifier.size(width = 27.dp, height = 36.dp)
                        if (grid == Grid.Off) {
                            Box(frame, contentAlignment = Alignment.Center) { Glyph("[ ]", size = 13.sp) }
                        } else {
                            Spacer(
                                frame
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(Palette.Paper.copy(alpha = 0.12f))
                                    .gridLines(grid, if (isSelected) flip else GridFlip.None, Palette.Paper, 1.dp),
                            )
                        }
                        Label(grid.label, size = 10.sp)
                    }
                }
            }
        }
    }
}

/**
 * Live adjustments that work on top of the LUT and the effects. A mode sets them too. Tap a value to reset
 * it. The camera's own exposure compensation is the EV dial in Pro.
 */
@Composable
fun AdjustPanel(
    adjustments: Map<String, Float>,
    onChange: (Effect, Float) -> Unit,
    onReset: () -> Unit,
) {
    val isChanged = adjustments.any { it.value != 0f }

    Column {
        // The dock already names the panel, so the row only holds Reset.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.weight(1f))
            Box(
                modifier = Modifier
                    .alpha(if (isChanged) 1f else 0.35f)
                    .press("Reset all adjustments", enabled = isChanged, onClick = onReset)
                    .size(width = 72.dp, height = Dimens.TouchTarget),
                contentAlignment = Alignment.Center,
            ) {
                Label("Reset", color = Palette.Glow, size = 13.sp)
            }
        }
        Column(Modifier.height(SlidersHeight).verticalScroll(rememberScrollState())) {
            Effects.adjustable.forEach { effect ->
                val amount = adjustments[effect.id] ?: 0f
                SliderRow(
                    label = effect.label,
                    value = amount,
                    range = if (effect.bipolar) -1f..1f else 0f..1f,
                    text = "${(amount * 100).roundToInt()}",
                    onChange = {
                        val rounded = (it * 100).roundToInt() / 100f
                        if (rounded != amount) onChange(effect, rounded)
                    },
                )
            }
        }
    }
}

@Composable
private fun SliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    text: String,
    onChange: (Float) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(88.dp).padding(start = 8.dp)) { Label(label, color = Palette.PaperDim) }
        Slider("Adjust $label", value, range, onChange, SliderHeight, Modifier.weight(1f))
        Box(
            modifier = Modifier
                .press("Reset $label adjustment") { onChange(0f) }
                .size(width = 52.dp, height = SliderHeight),
            contentAlignment = Alignment.Center,
        ) {
            Label(text, color = if (value == 0f) Palette.PaperDim else Palette.Glow, size = 13.sp)
        }
    }
}

/** Categories and a search box narrow the list. Thumbnails are only read for tiles on screen. */
@Composable
fun LutPanel(
    luts: List<LutEntry>,
    selectedId: String?,
    thumbnail: @Composable (LutEntry) -> Bitmap?,
    onSelect: (LutEntry?) -> Unit,
    onImport: () -> Unit,
) {
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    val search = rememberTextFieldState()
    val query = search.text.toString()
    val categories = remember(luts) { luts.map { it.category }.distinct() }
    val shown = remember(luts, category, query) {
        luts.filter { (category == null || it.category == category) && it.name.contains(query.trim(), ignoreCase = true) }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SearchField(search, placeholder = "Search ${luts.size} LUTs")
        LazyRow {
            item(key = "all") { CategoryTab("All", isSelected = category == null) { category = null } }
            items(categories, key = { it }) { entry ->
                CategoryTab(entry, isSelected = entry == category) { category = entry }
            }
        }
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "import") {
                PictureTile("Import", "LUT Import", isSelected = false, glyph = "[+]", onClick = onImport)
            }
            item(key = "none") {
                PictureTile("None", "LUT None", selectedId == null, index = 0, glyph = "[ ]") { onSelect(null) }
            }
            itemsIndexed(shown, key = { _, lut -> lut.id }) { index, lut ->
                PictureTile(lut.name, "LUT ${lut.name}", lut.id == selectedId, index = index + 1, thumbnail = thumbnail(lut)) {
                    onSelect(lut)
                }
            }
        }
    }
}

@Composable
private fun SearchField(state: TextFieldState, placeholder: String) {
    val focus = LocalFocusManager.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(40.dp)
            .clip(ChipShape)
            .background(Palette.Paper.copy(alpha = 0.04f))
            .border(1.dp, Palette.Line, ChipShape)
            .padding(start = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicTextField(
            state = state,
            modifier = Modifier.weight(1f).semantics { contentDescription = "Search LUTs" },
            lineLimits = TextFieldLineLimits.SingleLine,
            textStyle = TextStyle(color = Palette.Paper, fontSize = 13.sp, fontFamily = GeistMono),
            cursorBrush = SolidColor(Palette.Glow),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            onKeyboardAction = { focus.clearFocus() },
            decorator = { field ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (state.text.isEmpty()) Label(placeholder, color = Palette.PaperDim, size = 13.sp)
                    field()
                }
            },
        )
        if (state.text.isNotEmpty()) {
            Box(
                modifier = Modifier.press("Clear search") { state.clearText() }.size(40.dp),
                contentAlignment = Alignment.Center,
            ) {
                Glyph("[x]", size = 13.sp)
            }
        }
    }
}

@Composable
private fun CategoryTab(label: String, isSelected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .press("LUT category $label", onClick = onClick)
            .heightIn(min = Dimens.TouchTarget)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Label(label, color = if (isSelected) Palette.Glow else Palette.PaperDim)
    }
}

/** A picture in a thin frame with cut marks at its corners, named like "01 sera_cobalt". */
@Composable
private fun PictureTile(
    name: String,
    description: String,
    isSelected: Boolean,
    width: Dp = ThumbnailSize,
    enabled: Boolean = true,
    index: Int? = null,
    thumbnail: Bitmap? = null,
    glyph: String? = null,
    onClick: () -> Unit,
) {
    val mark by animateColorAsState(if (isSelected) Palette.Glow else Palette.Line, label = "mark")
    Column(
        modifier = Modifier.press(description, enabled, onClick),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(width, ThumbnailSize)
                .cornerMarks(mark)
                .padding(MarkInset),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(ChipShape)
                    .background(Palette.Paper.copy(alpha = 0.06f)),
                contentAlignment = Alignment.Center,
            ) {
                if (thumbnail != null) {
                    val image = remember(thumbnail) { thumbnail.asImageBitmap() }
                    Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
                if (glyph != null) Glyph(glyph, color = Palette.AsciiDim, size = 14.sp)
            }
        }
        val number = index?.let { String.format(Locale.ROOT, "%02d ", it) }.orEmpty()
        Label(
            text = number + name.replace(' ', '_'),
            modifier = Modifier.width(width).padding(start = MarkInset / 2),
            color = if (isSelected) Palette.Glow else Palette.PaperDim,
            size = 10.sp,
            align = TextAlign.Start,
        )
    }
}

/** Hairline edges with a small cross at each corner, like the cut marks on a contact sheet. */
private fun Modifier.cornerMarks(color: Color) = drawBehind {
    val gap = MarkInset.toPx() / 2
    val stroke = 1.dp.toPx()
    val frame = Rect(gap, gap, size.width - gap, size.height - gap)
    drawRect(color, frame.topLeft, frame.size, style = Stroke(stroke))
    listOf(frame.topLeft, frame.topRight, frame.bottomLeft, frame.bottomRight).forEach { corner ->
        drawLine(color, corner - Offset(gap, 0f), corner + Offset(gap, 0f), stroke)
        drawLine(color, corner - Offset(0f, gap), corner + Offset(0f, gap), stroke)
    }
}

@Composable
fun EffectsPanel(
    settings: Map<String, EffectSetting>,
    onToggle: (Effect) -> Unit,
    onAmount: (Effect, Float) -> Unit,
) {
    var group by rememberSaveable { mutableStateOf(EffectGroup.Dream) }
    var focusedId by rememberSaveable { mutableStateOf<String?>(null) }
    val effects = Effects.panel.filter { it.group == group }
    val focused = effects.firstOrNull { it.id == focusedId }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth()) {
            EffectGroup.entries.forEach { entry ->
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .press("${entry.label} effects") { group = entry }
                        .heightIn(min = Dimens.TouchTarget),
                    contentAlignment = Alignment.Center,
                ) {
                    Label(entry.label, color = if (entry == group) Palette.Glow else Palette.PaperDim)
                }
            }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(effects, key = { it.id }) { effect ->
                val isOn = settings[effect.id]?.enabled == true
                Chip(
                    isSelected = effect.id == focusedId,
                    description = "Effect ${effect.label} ${if (isOn) "on" else "off"}",
                    modifier = Modifier.widthIn(min = 84.dp),
                    onClick = {
                        // The first tap on an effect that is already on only brings up its dial.
                        if (!isOn || effect.id == focusedId) onToggle(effect)
                        focusedId = effect.id
                    },
                ) {
                    StatusDot(isOn)
                    Label(effect.label, color = if (isOn) Palette.Paper else Palette.PaperDim)
                }
            }
        }
        if (focused != null) {
            val setting = settings[focused.id] ?: EffectSetting(focused.initial, enabled = false)
            val lowest = if (focused.bipolar) -AMOUNT_STOPS else 0
            DialRow(value = "${(setting.amount * 100).roundToInt()}", isActive = setting.enabled) {
                Dial(
                    description = "${focused.label} amount",
                    count = AMOUNT_STOPS - lowest + 1,
                    index = (setting.amount * AMOUNT_STOPS).roundToInt() - lowest,
                    onChange = { onAmount(focused, (it + lowest) / AMOUNT_STOPS.toFloat()) },
                    stopSpacing = AmountSpacing,
                )
            }
        }
    }
}

@Composable
fun LensPanel(state: CameraState, readout: Readout, onSelect: (Lens, Float) -> Unit) {
    val cropLens = state.cropLens
    val crops = CROP_FACTORS.filter { cropLens != null && it <= cropLens.zoomRange.endInclusive }
    val activeCrop = crops.firstOrNull {
        state.lens == cropLens && cropLens != null && abs(state.zoom / cropLens.magnification - it) < ZOOM_MATCH
    }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(state.lenses, key = { it.key }) { lens ->
            LensChip(
                title = if (lens.focusesClose) "${lens.type.label} · macro" else lens.type.label,
                value = String.format(Locale.ROOT, "%.2f mm", lens.focalLength),
                detail = lens.detail(),
                isSelected = lens == state.lens && activeCrop == null,
                isLive = lens.physicalId != null && lens.physicalId == readout.activePhysicalId,
                enabled = !state.isRecording,
                onClick = { onSelect(lens, 1f) },
            )
        }
        if (cropLens != null) {
            items(crops, key = { "crop$it" }) { crop ->
                LensChip(
                    title = cropLens.type.label,
                    value = "${crop.roundToInt()}×",
                    detail = "crop",
                    isSelected = crop == activeCrop,
                    isLive = false,
                    enabled = !state.isRecording,
                    onClick = { onSelect(cropLens, crop) },
                )
            }
        }
    }
}

@Composable
private fun LensChip(
    title: String,
    value: String,
    detail: String,
    isSelected: Boolean,
    isLive: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Chip(
        isSelected = isSelected,
        description = "Lens $title $value $detail",
        enabled = enabled,
        modifier = Modifier.widthIn(min = 96.dp),
        onClick = onClick,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            if (isLive) StatusDot(isOn = true)
            Label(title, color = Palette.PaperDim, size = 10.sp)
        }
        Label(value, size = 15.sp)
        Label(detail, color = Palette.PaperDim, size = 10.sp)
    }
}

/** For example "24 mm eq · 0/2", where 0 is the logical camera and 2 is the physical camera. */
private fun Lens.detail(): String {
    val id = if (isLogical) "$key logical" else key
    return if (equivalentFocal > 0f) "${equivalentFocal.roundToInt()} mm eq · $id" else id
}

@Composable
fun ProPanel(
    mode: CaptureMode,
    settings: ProSettings,
    capabilities: ProCapabilities,
    readout: Readout,
    onSelect: (ProControl, Int) -> Unit,
    onAuto: (ProControl) -> Unit,
) {
    var chosen by rememberSaveable { mutableStateOf(ProControl.Iso) }
    val labels = remember(capabilities) { capabilities.controls.associateWith { capabilities.labels(it) } }
    val controls = capabilities.controls - if (mode == CaptureMode.Photo) ProControl.StepPrint else ProControl.PhotoBlur
    val dials = controls.filter { !it.isChoice }
    val control = chosen.takeIf { it in dials } ?: dials.firstOrNull()
    fun isAvailable(entry: ProControl) = !entry.needsAutoExposure || !settings.isExposureManual

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(controls, key = { it.name }) { entry ->
                val isAuto = settings.isAuto(entry)
                val index = capabilities.index(entry, settings, readout)
                val options = labels.getValue(entry)
                val value = if (isAuto && entry in NO_READOUT) entry.autoLabel else options[index]
                Chip(
                    isSelected = entry == control,
                    description = "Pro ${entry.label} $value",
                    enabled = isAvailable(entry),
                    modifier = Modifier.widthIn(min = 68.dp),
                    onClick = { if (entry.isChoice) onSelect(entry, (index + 1) % options.size) else chosen = entry },
                ) {
                    Label(entry.label, color = Palette.PaperDim, size = 10.sp)
                    Label(value, color = if (isAuto) Palette.Paper else Palette.Glow)
                }
            }
        }
        if (control != null) {
            DialRow(
                value = control.autoLabel,
                isActive = settings.isAuto(control),
                description = "Reset ${control.label}",
                onClick = { onAuto(control) },
            ) {
                Dial(
                    description = "${control.label} dial",
                    count = labels.getValue(control).size,
                    index = capabilities.index(control, settings, readout),
                    onChange = { if (isAvailable(control)) onSelect(control, it) },
                    modifier = Modifier.alpha(if (isAvailable(control)) 1f else 0.3f),
                )
            }
        }
    }
}

@Composable
private fun PanelRow(content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        content = content,
    )
}

/** A value on the left, and its dial on the right. */
@Composable
private fun DialRow(
    value: String,
    isActive: Boolean,
    description: String? = null,
    onClick: () -> Unit = {},
    dial: @Composable () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        val box = Modifier.size(width = 56.dp, height = Dimens.TouchTarget)
        Box(
            modifier = if (description == null) box else Modifier.press(description, onClick = onClick).then(box),
            contentAlignment = Alignment.Center,
        ) {
            Label(value, color = if (isActive) Palette.Glow else Palette.PaperDim, size = 13.sp)
        }
        Box(Modifier.weight(1f)) { dial() }
    }
}

@Composable
private fun Chip(
    isSelected: Boolean,
    description: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val fill by animateColorAsState(
        if (isSelected) Palette.Glow.copy(alpha = 0.12f) else Palette.Paper.copy(alpha = 0.04f),
        label = "chip",
    )
    val edge by animateColorAsState(if (isSelected) Palette.Glow else Palette.Line, label = "edge")
    Column(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.35f)
            .press(description, enabled, onClick)
            .clip(ChipShape)
            .background(fill)
            .border(if (isSelected) 1.5.dp else 1.dp, edge, ChipShape)
            .heightIn(min = 60.dp)
            .padding(horizontal = 8.dp, vertical = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
        content = content,
    )
}

@Composable
private fun StatusDot(isOn: Boolean) {
    val color by animateColorAsState(
        if (isOn) Palette.Glow else Palette.Paper.copy(alpha = 0.22f),
        label = "dot",
    )
    Box(Modifier.size(6.dp).background(color, CircleShape))
}
