package dev.kasumi.camera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.maxLength
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kasumi.camera.media.ALBUM_NAME_LENGTH
import dev.kasumi.camera.media.Albums
import dev.kasumi.camera.media.MediaItem
import dev.kasumi.camera.media.MediaLibrary
import java.util.Locale

private val CardShape = RoundedCornerShape(20.dp)
private val CoverShape = RoundedCornerShape(12.dp)
private val RowShape = RoundedCornerShape(16.dp)
private val PillShape = RoundedCornerShape(50)
private val SheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)

/** Move takes photos out of the album they are in. Copy leaves them there as well. */
enum class Transfer(val label: String, val glyph: String) {
    Move("move", "[>]"),
    Copy("copy", "[+]"),
}

/** What a new album starts with when photos are selected. */
enum class StartWith(val label: String) {
    Empty("empty album"),
    Move("move selected"),
    Copy("copy selected"),
}

/** For example "04 items". */
internal fun itemCount(count: Int) =
    String.format(Locale.ROOT, "%02d %s", count, if (count == 1) "item" else "items")

/** A back glyph on the left, the title in the middle and an optional action on the right. */
@Composable
internal fun GalleryHeader(
    title: String,
    back: String,
    backDescription: String,
    onBack: () -> Unit,
    action: @Composable () -> Unit = {},
) {
    Box(Modifier.fillMaxWidth().height(64.dp)) {
        GlyphButton(back, backDescription, Modifier.align(Alignment.CenterStart), onClick = onBack)
        Label(
            text = title,
            modifier = Modifier.align(Alignment.Center).padding(horizontal = 104.dp),
            size = 19.sp,
            weight = FontWeight.Bold,
        )
        Box(Modifier.align(Alignment.CenterEnd)) { action() }
    }
}

/** A wide rounded button: filled, or only outlined when [fill] is null. */
@Composable
internal fun GalleryButton(
    text: String,
    description: String,
    modifier: Modifier = Modifier,
    fill: Color? = null,
    edge: Color = GalleryPalette.Edge,
    textColor: Color = Palette.PaperDim,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.4f)
            .press(description, enabled, onClick)
            .clip(PillShape)
            .background(fill ?: Color.Transparent)
            .border(1.5.dp, fill ?: edge, PillShape)
            .padding(vertical = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Label(text, color = textColor, size = 16.sp, weight = if (fill != null) FontWeight.Bold else FontWeight.Medium)
    }
}

/**
 * An album's cover, name and size. The default album has an accent edge and an accent dot. With
 * [onLongClick], a long press does more, as it does on a photo.
 */
@Composable
internal fun AlbumCard(
    library: MediaLibrary,
    name: String,
    count: Int,
    cover: MediaItem?,
    isDefault: Boolean,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .then(
                when {
                    onClick == null -> Modifier
                    onLongClick == null -> Modifier.press("Album $name", onClick = onClick)
                    else -> Modifier
                        .semantics { contentDescription = "Album $name" }
                        .combinedClickable(
                            onLongClickLabel = "Rename or delete",
                            onLongClick = onLongClick,
                            onClick = onClick,
                        )
                },
            )
            .clip(CardShape)
            .background(GalleryPalette.Card)
            .border(1.5.dp, if (isDefault) GalleryPalette.SelectedEdge else GalleryPalette.Edge, CardShape)
            .padding(10.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1.6f)
                .clip(CoverShape)
                .border(1.dp, GalleryPalette.Edge, CoverShape),
            contentAlignment = Alignment.Center,
        ) {
            if (cover != null) {
                Picture(rememberThumbnail(library, cover), ContentScale.Crop)
            } else {
                Label("[ empty ]", color = Palette.PaperDim, size = 12.sp)
            }
            if (isDefault) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .size(10.dp)
                        .background(GalleryPalette.Action, CircleShape),
                )
            }
        }
        Label(
            text = name,
            modifier = Modifier.padding(start = 6.dp, top = 14.dp),
            size = 18.sp,
            weight = FontWeight.Bold,
            align = TextAlign.Start,
        )
        Label(
            text = itemCount(count) + if (isDefault) "   default" else "",
            modifier = Modifier.padding(start = 6.dp, top = 4.dp, bottom = 6.dp),
            color = Palette.PaperDim,
            size = 11.sp,
            align = TextAlign.Start,
        )
    }
}

/** Picks move or copy, and the album to send the selected items to. */
@Composable
fun TransferSheet(
    count: Int,
    initial: Transfer,
    albums: Albums,
    all: List<MediaItem>,
    source: String?,
    onDismiss: () -> Unit,
    onNewAlbum: (Transfer) -> Unit,
    onConfirm: (Transfer, String) -> Unit,
) {
    var mode by remember { mutableStateOf(initial) }
    var target by remember { mutableStateOf<String?>(null) }

    GallerySheet(onDismiss) {
        Label(
            text = "move / copy $count ${if (count == 1) "item" else "items"} to",
            modifier = Modifier.padding(start = 4.dp),
            size = 17.sp,
            weight = FontWeight.Bold,
            align = TextAlign.Start,
        )
        Row(
            Modifier
                .fillMaxWidth()
                .clip(PillShape)
                .border(1.dp, GalleryPalette.Edge, PillShape)
                .padding(4.dp),
        ) {
            Transfer.entries.forEach { entry ->
                val isSelected = entry == mode
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .press("${entry.label} photos") { mode = entry }
                        .clip(PillShape)
                        .background(if (isSelected) GalleryPalette.SelectedFill else Color.Transparent)
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Label(
                        text = "${entry.glyph} ${entry.label}",
                        color = if (isSelected) GalleryPalette.SelectedText else Palette.PaperDim,
                        size = 15.sp,
                        weight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    )
                }
            }
        }
        Column(
            modifier = Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            albums.names.filter { it != source }.forEach { name ->
                AlbumRow(name, albums.items(name, all).size, isSelected = name == target) { target = name }
            }
        }
        GalleryButton(
            text = "[ + ]  new album",
            description = "New album",
            modifier = Modifier.fillMaxWidth(),
            edge = GalleryPalette.Action,
            textColor = GalleryPalette.Action,
            onClick = { onNewAlbum(mode) },
        )
        val chosen = target
        GalleryButton(
            text = if (chosen == null) "> pick an album" else "> ${mode.label} to $chosen",
            description = "Confirm",
            modifier = Modifier.fillMaxWidth(),
            fill = GalleryPalette.Primary,
            textColor = Palette.Ink,
            enabled = chosen != null,
            onClick = { if (chosen != null) onConfirm(mode, chosen) },
        )
    }
}

@Composable
private fun AlbumRow(name: String, count: Int, isSelected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .press("Album $name", onClick = onClick)
            .clip(RowShape)
            .background(if (isSelected) GalleryPalette.SelectedFill else Color.Transparent)
            .border(1.dp, if (isSelected) GalleryPalette.SelectedEdge else GalleryPalette.Edge, RowShape)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Glyph(if (isSelected) "(o)" else "( )", size = 16.sp)
        Label(name, Modifier.weight(1f), size = 16.sp, weight = FontWeight.Bold, align = TextAlign.Start)
        Label(itemCount(count), color = Palette.PaperDim, size = 11.sp)
    }
}

/**
 * Names a new album. With [selection], it can also start with those items, moved or copied from
 * [source], which is null for all items.
 */
@Composable
fun NewAlbumScreen(
    albums: Albums,
    library: MediaLibrary,
    selection: List<MediaItem>,
    source: String?,
    initial: StartWith,
    onCancel: () -> Unit,
    onCreate: (String, StartWith) -> Unit,
) {
    val state = rememberTextFieldState()
    var start by remember { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    val typed = state.text.toString()
    val name = albums.nameFor(typed)
    val isTaken = typed.isNotBlank() && name == null
    val startCount = if (start == StartWith.Empty) 0 else selection.size
    val insets = WindowInsets.safeDrawing.asPaddingValues()
    LaunchedEffect(Unit) { focus.requestFocus() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Palette.Ink)
            .blockTaps()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(
                start = 20.dp,
                end = 20.dp,
                top = insets.calculateTopPadding(),
                bottom = insets.calculateBottomPadding() + 20.dp,
            ),
    ) {
        GalleryHeader("new album", "[ x ]", "Close", onCancel)
        Spacer(Modifier.height(36.dp))
        Caption("name")
        AlbumNameField(state, "album name", Modifier.focusRequester(focus))
        Spacer(Modifier.height(28.dp))
        Caption("preview")
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            AlbumCard(
                library = library,
                name = name ?: typed.trim().ifEmpty { "untitled" },
                count = startCount,
                cover = selection.firstOrNull()?.takeIf { startCount > 0 },
                isDefault = false,
                modifier = Modifier.weight(1f),
            )
            if (selection.isNotEmpty()) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Tag(
                        key = "ADD",
                        value = "from ${source ?: "all"}",
                        color = GalleryPalette.Action,
                        keyColor = Palette.PaperDim,
                        valueColor = Palette.Paper,
                        keySize = 9.sp,
                        keyWeight = FontWeight.Medium,
                        size = 12.sp,
                    )
                    Caption("photos to start with", Modifier.padding(top = 8.dp))
                    StartWith.entries.forEach { option ->
                        val isSelected = option == start
                        val color = if (isSelected) GalleryPalette.SelectedText else Palette.Paper
                        val weight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                        Row(
                            modifier = Modifier.press(option.label) { start = option }.heightIn(min = 40.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Label(if (isSelected) "(o)" else "( )", color = color, size = 13.sp, weight = weight)
                            Label(option.label, color = color, size = 13.sp, weight = weight)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(28.dp))
        Caption("// only kasumi photos live here.")
        Caption("// main gallery stays untouched.")
        if (isTaken) Caption("// that name is taken.", color = GalleryPalette.Red)
        Spacer(Modifier.height(28.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            GalleryButton("cancel", "Cancel", Modifier.weight(1f), onClick = onCancel)
            GalleryButton(
                text = "> create",
                description = "Create album",
                modifier = Modifier.weight(1f),
                fill = GalleryPalette.Primary,
                textColor = Palette.Ink,
                enabled = name != null,
                onClick = { if (name != null) onCreate(name, start) },
            )
        }
    }
}

/** Renames or deletes the album [name]. Deleting takes two taps, and no photo or video is deleted. */
@Composable
fun AlbumSheet(
    name: String,
    count: Int,
    albums: Albums,
    onDismiss: () -> Unit,
    onRename: (String) -> Unit,
    onDelete: () -> Unit,
) {
    val state = rememberTextFieldState()
    var isConfirming by remember { mutableStateOf(false) }
    val typed = state.text.toString()
    val newName = albums.nameFor(typed)
    val isTaken = typed.isNotBlank() && newName == null

    GallerySheet(onDismiss) {
        Label(
            text = "album / $name   ${itemCount(count)}",
            modifier = Modifier.padding(start = 4.dp),
            size = 17.sp,
            weight = FontWeight.Bold,
            align = TextAlign.Start,
        )
        AlbumNameField(state, "new name")
        if (isTaken) Caption("// that name is taken.", color = GalleryPalette.Red)
        GalleryButton(
            text = if (newName == null) "> rename" else "> rename to $newName",
            description = "Rename album",
            modifier = Modifier.fillMaxWidth(),
            fill = GalleryPalette.Primary,
            textColor = Palette.Ink,
            enabled = newName != null,
            onClick = { if (newName != null) onRename(newName) },
        )
        GalleryButton(
            text = if (isConfirming) "[x] confirm delete" else "[x] delete album",
            description = if (isConfirming) "Confirm delete album" else "Delete album",
            modifier = Modifier.fillMaxWidth(),
            edge = GalleryPalette.Red,
            textColor = GalleryPalette.Red,
            onClick = { if (isConfirming) onDelete() else isConfirming = true },
        )
        Caption("// photos stay. only the album goes.")
    }
}

/** A sheet that rises over a dark scrim, with a handle at the top. A tap on the scrim closes it. */
@Composable
private fun GallerySheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val bottom = WindowInsets.safeDrawing.asPaddingValues().calculateBottomPadding()
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.6f))
                .pointerInput(Unit) { detectTapGestures { onDismiss() } },
        )
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .imePadding()
                .blockTaps()
                .clip(SheetShape)
                .background(GalleryPalette.Card)
                .border(1.dp, GalleryPalette.Edge, SheetShape)
                .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = bottom + 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                Modifier
                    .align(Alignment.CenterHorizontally)
                    .size(40.dp, 4.dp)
                    .background(GalleryPalette.Edge, CircleShape),
            )
            content()
        }
    }
}

/** The name box of the new album screen and the album sheet. */
@Composable
private fun AlbumNameField(state: TextFieldState, placeholder: String, modifier: Modifier = Modifier) {
    val focusManager = LocalFocusManager.current
    val typed = state.text.toString()
    BasicTextField(
        state = state,
        modifier = modifier
            .fillMaxWidth()
            .semantics { contentDescription = "Album name" },
        inputTransformation = InputTransformation.maxLength(ALBUM_NAME_LENGTH),
        lineLimits = TextFieldLineLimits.SingleLine,
        textStyle = TextStyle(
            color = Palette.Paper,
            fontSize = 22.sp,
            fontFamily = GeistMono,
            fontWeight = FontWeight.Bold,
        ),
        cursorBrush = SolidColor(GalleryPalette.SelectedEdge),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        onKeyboardAction = { focusManager.clearFocus() },
        decorator = { field ->
            Row(
                modifier = Modifier
                    .clip(RowShape)
                    .background(GalleryPalette.Card)
                    .border(1.5.dp, GalleryPalette.SelectedEdge, RowShape)
                    .padding(horizontal = 18.dp, vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f)) {
                    if (typed.isEmpty()) Label(placeholder, color = Palette.PaperDim, size = 18.sp)
                    field()
                }
                Label("${typed.length}/$ALBUM_NAME_LENGTH", color = Palette.PaperDim, size = 11.sp)
            }
        },
    )
}

@Composable
private fun Caption(text: String, modifier: Modifier = Modifier, color: Color = Palette.PaperDim) {
    Label(text, modifier.padding(start = 4.dp, bottom = 8.dp), color = color, size = 12.sp, align = TextAlign.Start)
}
