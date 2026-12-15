package dev.kasumi.camera.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaPlayer
import android.os.Build
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.AndroidEmbeddedExternalSurface
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import dev.kasumi.camera.media.AlbumStore
import dev.kasumi.camera.media.Albums
import dev.kasumi.camera.media.CAMERA_ALBUM
import dev.kasumi.camera.media.MediaItem
import dev.kasumi.camera.media.MediaLibrary
import dev.kasumi.camera.media.id
import java.io.IOException
import kotlinx.coroutines.launch

private const val TAG = "Gallery"
private const val COLUMNS = 3
private const val THUMBNAIL_PIXELS = 384
private const val PHOTO_PIXELS = 2560

/** The grids end this far above the bottom inset, so nothing scrolls under the bar. */
private val BarSpace = 104.dp
private val TileShape = RoundedCornerShape(8.dp)
private val BarShape = RoundedCornerShape(28.dp)

private enum class GalleryTab(val label: String, val glyph: String, val description: String) {
    Albums("albums", "[#]", "Albums"),
    All("all", "[=]", "All photos"),
}

/**
 * Kasumi's own photos and videos, by album or all together. Albums group them inside the app only, so
 * the files and the phone's main gallery stay as they are.
 */
@Composable
fun GalleryScreen(library: MediaLibrary, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { AlbumStore(context.applicationContext) }
    var items by remember { mutableStateOf<List<MediaItem>?>(null) }
    var albums by remember { mutableStateOf(Albums()) }
    var tab by rememberSaveable { mutableStateOf(GalleryTab.Albums) }
    var openAlbum by rememberSaveable { mutableStateOf<String?>(null) }
    var selection by remember { mutableStateOf<Set<MediaItem>?>(null) }
    var transfer by remember { mutableStateOf<Transfer?>(null) }
    var naming by remember { mutableStateOf<StartWith?>(null) }
    var editing by remember { mutableStateOf<String?>(null) }
    var openItem by remember { mutableStateOf<MediaItem?>(null) }
    var message by remember { mutableStateOf<String?>(null) }

    fun refresh() {
        scope.launch {
            items = library.list()
            albums = store.load()
        }
    }

    fun changeAlbums(change: (Albums) -> Albums) {
        scope.launch {
            try {
                albums = store.update(change)
            } catch (e: IOException) {
                Log.e(TAG, "Can't save the albums", e)
                message = "can't save the albums"
            }
        }
    }

    // Without these permissions, the gallery still shows files saved since the app was installed.
    val permissions = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { refresh() }
    // The gallery may open before the previous shot finishes encoding.
    val lastPhoto by library.lastPhoto.collectAsStateWithLifecycle()
    LaunchedEffect(lastPhoto) {
        items = library.list()
        albums = store.load()
    }
    LaunchedEffect(Unit) {
        if (!context.canReadMedia()) permissions.launch(mediaPermissions())
    }
    BackHandler {
        when {
            openItem != null -> openItem = null
            naming != null -> naming = null
            editing != null -> editing = null
            transfer != null -> transfer = null
            selection != null -> selection = null
            openAlbum != null -> openAlbum = null
            else -> onClose()
        }
    }

    val all = items.orEmpty()
    val source = if (tab == GalleryTab.Albums) openAlbum else null
    val shown = if (source == null) all else albums.items(source, all)
    val insets = WindowInsets.safeDrawing.asPaddingValues()
    val top = insets.calculateTopPadding()
    val bottom = insets.calculateBottomPadding()

    Box(Modifier.fillMaxSize().background(Palette.Ink)) {
        if (tab == GalleryTab.Albums && openAlbum == null) {
            AlbumsPage(
                library = library,
                albums = albums,
                all = all,
                top = top,
                bottom = bottom,
                onClose = onClose,
                onNewAlbum = { naming = StartWith.Empty },
                onOpen = { openAlbum = it },
                onEdit = { editing = it },
            )
        } else {
            MediaPage(
                library = library,
                title = source ?: "all",
                items = shown,
                selection = selection,
                top = top,
                bottom = bottom,
                onBack = { if (source != null) openAlbum = null else onClose() },
                onSelection = { selection = it },
                onOpen = { openItem = it },
            )
        }

        val barModifier = Modifier
            .align(Alignment.BottomCenter)
            .padding(start = 16.dp, end = 16.dp, bottom = bottom + 16.dp)
        val selected = selection
        if (selected == null) {
            GalleryNav(
                tab = tab,
                onTab = {
                    tab = it
                    openAlbum = null
                },
                modifier = barModifier,
            )
        } else {
            SelectionBar(selected, onTransfer = { transfer = it }, modifier = barModifier)
        }

        val mode = transfer
        if (mode != null && selected != null) {
            TransferSheet(
                count = selected.size,
                initial = mode,
                albums = albums,
                all = all,
                source = source,
                onDismiss = { transfer = null },
                onNewAlbum = { naming = if (it == Transfer.Move) StartWith.Move else StartWith.Copy },
                onConfirm = { chosen, target ->
                    val ids = selected.map { it.id }
                    changeAlbums {
                        if (chosen == Transfer.Move) it.moved(ids, source, target) else it.copied(ids, target)
                    }
                    transfer = null
                    selection = null
                },
            )
        }

        val start = naming
        if (start != null) {
            NewAlbumScreen(
                albums = albums,
                library = library,
                selection = shown.filter { it in selected.orEmpty() },
                source = source,
                initial = start,
                onCancel = { naming = null },
                onCreate = { name, startWith ->
                    val ids = selected.orEmpty().map { it.id }
                    changeAlbums { current ->
                        val made = current.withAlbum(name)
                        when (startWith) {
                            StartWith.Empty -> made
                            StartWith.Move -> made.moved(ids, source, name)
                            StartWith.Copy -> made.copied(ids, name)
                        }
                    }
                    naming = null
                    transfer = null
                    selection = null
                },
            )
        }

        val edited = editing
        if (edited != null) {
            AlbumSheet(
                name = edited,
                count = albums.items(edited, all).size,
                albums = albums,
                onDismiss = { editing = null },
                onRename = { newName ->
                    changeAlbums { it.renamed(edited, newName) }
                    editing = null
                },
                onDelete = {
                    changeAlbums { it.deleted(edited) }
                    editing = null
                },
            )
        }

        AnimatedContent(
            targetState = openItem,
            transitionSpec = {
                (fadeIn() + scaleIn(smoothSpring(), initialScale = 0.94f))
                    .togetherWith(fadeOut() + scaleOut(targetScale = 0.97f))
            },
            contentKey = { it != null },
            label = "viewer",
        ) { item ->
            if (item != null) {
                MediaViewer(
                    library = library,
                    items = shown,
                    first = item,
                    onDeleted = {
                        scope.launch {
                            val remaining = library.list()
                            items = remaining
                            if (remaining.isEmpty()) openItem = null
                        }
                    },
                    onClose = { openItem = null },
                )
            }
        }

        Box(Modifier.align(Alignment.BottomCenter).padding(bottom = bottom + BarSpace)) {
            Message(message) { message = null }
        }
    }
}

private fun mediaPermissions(): Array<String> = when {
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
    )
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VIDEO,
    )
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

/** On Android 14 and later, access to only some photos also counts, so the user isn't asked each time. */
private fun Context.canReadMedia() =
    mediaPermissions().any { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

@Composable
private fun AlbumsPage(
    library: MediaLibrary,
    albums: Albums,
    all: List<MediaItem>,
    top: Dp,
    bottom: Dp,
    onClose: () -> Unit,
    onNewAlbum: () -> Unit,
    onOpen: (String) -> Unit,
    onEdit: (String) -> Unit,
) {
    Column(Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, top = top, bottom = bottom + BarSpace)) {
        GalleryHeader("gallery", "[ < ]", "Close gallery", onClose) {
            GlyphButton("[+]", "New album", color = GalleryPalette.Action, onClick = onNewAlbum)
        }
        Subtitle("// kasumi only. ${itemCount(all.size)}")
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(top = 4.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(albums.names, key = { it }) { name ->
                val inAlbum = albums.items(name, all)
                AlbumCard(
                    library = library,
                    name = name,
                    count = inAlbum.size,
                    cover = inAlbum.firstOrNull(),
                    isDefault = name == CAMERA_ALBUM,
                    onClick = { onOpen(name) },
                    onLongClick = if (name == CAMERA_ALBUM) null else ({ onEdit(name) }),
                )
            }
            if (albums.names.size > 1) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Label(
                        text = "-- long press an album to rename or delete --",
                        modifier = Modifier.fillMaxWidth().padding(top = 20.dp),
                        color = Palette.PaperDim,
                        size = 12.sp,
                    )
                }
            }
        }
    }
}

/** A grid of [items]. A long press starts selecting, and then each tap adds or removes an item. */
@Composable
private fun MediaPage(
    library: MediaLibrary,
    title: String,
    items: List<MediaItem>,
    selection: Set<MediaItem>?,
    top: Dp,
    bottom: Dp,
    onBack: () -> Unit,
    onSelection: (Set<MediaItem>?) -> Unit,
    onOpen: (MediaItem) -> Unit,
) {
    Column(Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, top = top, bottom = bottom + BarSpace)) {
        GalleryHeader(title, "[ < ]", "Back", onBack) {
            if (selection == null) {
                GlyphButton("[:]", "Select photos", color = GalleryPalette.Action) { onSelection(emptySet()) }
            } else {
                GlyphButton("[x] done", "Done", color = GalleryPalette.Action, size = 17.sp) { onSelection(null) }
            }
        }
        if (selection == null) {
            // The title above already names the album, or "all".
            Subtitle("${itemCount(items.size)}   newest first")
        } else {
            Subtitle("${selection.size} selected", GalleryPalette.SelectedText)
        }
        if (items.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Label("[ empty ]", color = Palette.PaperDim, size = 14.sp)
            }
            return@Column
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(COLUMNS),
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(top = 4.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            itemsIndexed(items, key = { _, item -> item.uri.toString() }) { index, item ->
                val isSelected = selection?.contains(item)
                val kind = if (item.isVideo) "video" else "photo"
                val edge by animateColorAsState(
                    if (isSelected == true) GalleryPalette.SelectedEdge else Color.Transparent,
                    label = "edge",
                )
                Box(
                    Modifier
                        .animateItem()
                        .semantics { contentDescription = "Open $kind ${index + 1}" }
                        .combinedClickable(
                            onLongClickLabel = "Select",
                            onLongClick = { onSelection(selection.orEmpty() + item) },
                            onClick = {
                                when {
                                    selection == null -> onOpen(item)
                                    item in selection -> onSelection(selection - item)
                                    else -> onSelection(selection + item)
                                }
                            },
                        )
                        .aspectRatio(1f)
                        .clip(TileShape)
                        .background(Palette.Paper.copy(alpha = 0.06f))
                        .border(2.dp, edge, TileShape),
                ) {
                    Picture(rememberThumbnail(library, item), ContentScale.Crop)
                    if (item.isVideo) {
                        Glyph(
                            glyph = "[>]",
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(6.dp)
                                .background(Palette.Veil, RoundedCornerShape(4.dp))
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            size = 12.sp,
                        )
                    }
                    if (isSelected != null) SelectMark(isSelected, Modifier.align(Alignment.TopEnd).padding(8.dp))
                }
            }
            if (selection == null) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    // One hint. A caption under it said the same thing.
                    Tag(
                        key = "HOLD",
                        value = "select photos",
                        color = GalleryPalette.Action,
                        modifier = Modifier.padding(top = 20.dp),
                        keyColor = Palette.PaperDim,
                        valueColor = Palette.Paper,
                        keySize = 10.sp,
                        keyWeight = FontWeight.Medium,
                        size = 15.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun Subtitle(text: String, color: Color = Palette.PaperDim) {
    Label(
        text = text,
        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, top = 4.dp, bottom = 16.dp),
        color = color,
        size = 12.sp,
        align = TextAlign.Start,
    )
}

/** An empty ring, or an accent disc once the item is selected. */
@Composable
private fun SelectMark(isSelected: Boolean, modifier: Modifier) {
    Box(
        modifier = modifier
            .size(22.dp)
            .background(if (isSelected) GalleryPalette.SelectedEdge else Palette.Veil, CircleShape)
            .border(1.5.dp, if (isSelected) GalleryPalette.SelectedEdge else Palette.Paper, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (isSelected) Label("x", color = Palette.Ink, size = 11.sp, weight = FontWeight.Bold)
    }
}

@Composable
private fun GalleryNav(tab: GalleryTab, onTab: (GalleryTab) -> Unit, modifier: Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(BarShape)
            .background(GalleryPalette.Card)
            .border(1.dp, GalleryPalette.Edge, BarShape)
            .padding(6.dp),
    ) {
        GalleryTab.entries.forEach { entry ->
            val isSelected = entry == tab
            val color = if (isSelected) GalleryPalette.SelectedText else Palette.PaperDim
            Column(
                modifier = Modifier
                    .weight(1f)
                    .press(entry.description) { onTab(entry) }
                    .clip(BarShape)
                    .background(if (isSelected) GalleryPalette.SelectedFill else Color.Transparent)
                    .padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Glyph(entry.glyph, color = if (isSelected) color else Palette.AsciiDim, size = 17.sp)
                Label(entry.label, color = color, size = 11.sp)
            }
        }
    }
}

/** Give the receiving app temporary access to the originals, including videos. */
internal fun shareIntent(items: Collection<MediaItem>): Intent {
    val uris = items.mapTo(ArrayList()) { it.uri }
    val single = uris.size == 1
    return Intent(if (single) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
        type = when {
            items.none { it.isVideo } -> "image/jpeg"
            items.all { it.isVideo } -> "video/mp4"
            else -> "*/*"
        }
        if (single) putExtra(Intent.EXTRA_STREAM, uris.single())
        else putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

private fun Context.share(items: Collection<MediaItem>) {
    startActivity(Intent.createChooser(shareIntent(items), null))
}

@Composable
private fun SelectionBar(selected: Set<MediaItem>, onTransfer: (Transfer) -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    val enabled = selected.isNotEmpty()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(BarShape)
            .background(GalleryPalette.Card)
            .border(1.dp, GalleryPalette.Edge, BarShape)
            .padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        @Composable
        fun Action(label: String, glyph: String, isMain: Boolean = false, onClick: () -> Unit) {
            val color = if (isMain) GalleryPalette.SelectedText else Palette.PaperDim
            Column(
                modifier = Modifier
                    .weight(1f)
                    .alpha(if (enabled) 1f else 0.35f)
                    .press("$label selected", enabled, onClick)
                    .clip(RoundedCornerShape(20.dp))
                    .background(if (isMain) GalleryPalette.SelectedFill else Color.Transparent)
                    .padding(vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Glyph(glyph, color = if (isMain) color else Palette.AsciiDim, size = 19.sp)
                Label(label, color = color, size = 12.sp)
            }
        }
        Transfer.entries.forEach { entry ->
            Action(entry.label, entry.glyph, entry == Transfer.Move) { onTransfer(entry) }
        }
        Action("share", "[^]") { context.share(selected) }
    }
}

@Composable
private fun MediaViewer(
    library: MediaLibrary,
    items: List<MediaItem>,
    first: MediaItem,
    onDeleted: () -> Unit,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState(items.indexOf(first).coerceAtLeast(0)) { items.size }
    var isConfirming by remember { mutableStateOf(false) }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        if (it.resultCode == Activity.RESULT_OK) onDeleted()
    }
    LaunchedEffect(pager.currentPage) { isConfirming = false }

    Box(Modifier.fillMaxSize().background(Palette.Ink)) {
        HorizontalPager(
            state = pager,
            modifier = Modifier.fillMaxSize(),
            pageSpacing = 16.dp,
            key = { items[it].uri.toString() },
        ) { page ->
            val item = items[page]
            if (item.isVideo) {
                VideoPage(library, item, isActive = page == pager.settledPage)
            } else {
                PhotoPage(library, item)
            }
        }

        val insets = WindowInsets.safeDrawing.asPaddingValues()
        GlassButton(
            glyph = "[<]",
            description = "Back to grid",
            modifier = Modifier.padding(start = 16.dp, top = insets.calculateTopPadding() + 8.dp),
            onClick = onClose,
        )
        val context = LocalContext.current
        ViewerControls(
            onShare = { items.getOrNull(pager.currentPage)?.let { context.share(listOf(it)) } },
            isConfirming = isConfirming,
            onConfirming = { isConfirming = it },
            onDelete = {
                isConfirming = false
                val item = items.getOrNull(pager.currentPage) ?: return@ViewerControls
                scope.launch {
                    val request = library.delete(item)
                    if (request == null) onDeleted() else consent.launch(IntentSenderRequest.Builder(request).build())
                }
            },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = insets.calculateBottomPadding() + 24.dp),
        )
    }
}

/** Deleting can't be undone, so it takes two taps. */
@Composable
private fun ViewerControls(
    onShare: () -> Unit,
    isConfirming: Boolean,
    onConfirming: (Boolean) -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier,
) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (isConfirming) {
            ViewerAction("[<] keep", "Keep", Palette.Paper) { onConfirming(false) }
        } else {
            ViewerAction("[^] share", "Share", GalleryPalette.Action, onShare)
        }
        ViewerAction(
            text = if (isConfirming) "[x] confirm" else "[x] delete",
            description = if (isConfirming) "Confirm delete" else "Delete",
            color = if (isConfirming) GalleryPalette.Red else Palette.Paper,
            onClick = { if (isConfirming) onDelete() else onConfirming(true) },
        )
    }
}

@Composable
private fun ViewerAction(text: String, description: String, color: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .press(description, onClick = onClick)
            .glass(RoundedCornerShape(10.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Label(text, color = color, size = 14.sp, weight = FontWeight.Bold)
    }
}

@Composable
private fun PhotoPage(library: MediaLibrary, item: MediaItem) {
    val thumbnail = rememberThumbnail(library, item)
    val photo by produceState<Bitmap?>(null, item.uri) { value = library.photo(item, PHOTO_PIXELS) }
    Picture(photo ?: thumbnail, ContentScale.Fit)
}

/** Loops while its page is showing. Tap to pause or play. */
@Composable
private fun VideoPage(library: MediaLibrary, item: MediaItem, isActive: Boolean) {
    val context = LocalContext.current
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val player = remember(item.uri) { MediaPlayer() }
    var aspect by remember(item.uri) { mutableFloatStateOf(0f) }
    var isPaused by remember(item.uri) { mutableStateOf(false) }
    val isReady = aspect > 0f
    val shouldPlay = isActive && !isPaused && lifecycle.isAtLeast(Lifecycle.State.RESUMED)

    DisposableEffect(player) {
        player.isLooping = true
        player.setOnPreparedListener { aspect = it.videoWidth.toFloat() / it.videoHeight }
        try {
            player.setDataSource(context, item.uri)
            player.prepareAsync()
        } catch (e: IOException) {
            Log.w(TAG, "Can't play ${item.uri}", e)
        }
        onDispose { player.release() }
    }
    LaunchedEffect(player, isReady, shouldPlay) {
        if (!isReady) return@LaunchedEffect
        if (shouldPlay) player.start() else if (player.isPlaying) player.pause()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .press("Play or pause") { isPaused = !isPaused },
        contentAlignment = Alignment.Center,
    ) {
        if (isReady) {
            AndroidEmbeddedExternalSurface(Modifier.aspectRatio(aspect)) {
                onSurface { surface, _, _ ->
                    player.setSurface(surface)
                    surface.onDestroyed { player.setSurface(null) }
                }
            }
        } else {
            Picture(rememberThumbnail(library, item), ContentScale.Fit)
        }
        if (isPaused) Glyph("[>]", size = 40.sp)
    }
}

@Composable
internal fun rememberThumbnail(library: MediaLibrary, item: MediaItem): Bitmap? {
    val thumbnail by produceState<Bitmap?>(null, item.uri) {
        value = library.thumbnail(item, THUMBNAIL_PIXELS)
    }
    return thumbnail
}

@Composable
internal fun Picture(bitmap: Bitmap?, scale: ContentScale) {
    if (bitmap == null) return
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    Image(image, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = scale)
}
