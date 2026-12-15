package dev.kasumi.camera.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.kasumi.camera.CameraState
import dev.kasumi.camera.CameraViewModel
import dev.kasumi.camera.camera.CaptureMode
import dev.kasumi.camera.look.LutEntry
import java.util.Locale
import kotlin.math.min
import kotlinx.coroutines.delay

private const val ZOOM_LABEL_MS = 1200L
private const val MESSAGE_MS = 2600L

private enum class Tool(val label: String, val glyph: String) {
    Modes("Modes", "[~]"),
    Ratio("Ratio", "[+]"),
    Lut("LUT", "[|]"),
    Effects("Effects", "*"),
    Adjust("Adjust", "(o)"),
    Lens("Lens", "(.)"),
    Pro("Pro", "-=-"),
    Grid("Grid", "[#]"),
}

@Composable
fun CameraScreen(
    viewModel: CameraViewModel,
    screen: Size,
    onOpenGallery: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptics = LocalHapticFeedback.current
    var isEyeOpen by rememberSaveable { mutableStateOf(false) }
    var tool by rememberSaveable { mutableStateOf<Tool?>(null) }
    var grid by rememberSaveable { mutableStateOf(Grid.Off) }
    var flipIndex by rememberSaveable { mutableIntStateOf(0) }
    var zoomEvents by remember { mutableIntStateOf(0) }
    var showsZoom by remember { mutableStateOf(false) }
    // Where the bottom controls start, in pixels from the top. The preview's frame stops there.
    var panelTop by remember { mutableFloatStateOf(Float.MAX_VALUE) }
    var controlsTop by remember { mutableFloatStateOf(Float.MAX_VALUE) }
    // The buttons at the top. A tall preview's frame runs behind them, so it leaves a gap there.
    var topButtons by remember { mutableStateOf(Rect.Zero) }
    val setMode = rememberModeSetter(viewModel::setMode)

    LaunchedEffect(lifecycleOwner, screen) { viewModel.runCamera(lifecycleOwner, screen) }
    // Black ASCII characters take the ASCII colour from Settings, also in photos and videos.
    val asciiColor = Palette.Ascii
    LaunchedEffect(asciiColor) { viewModel.setAsciiColor(asciiColor.toArgb()) }
    LaunchedEffect(zoomEvents) {
        if (zoomEvents > 0) {
            showsZoom = true
            delay(ZOOM_LABEL_MS)
            showsZoom = false
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .cameraGestures(
                onZoom = {
                    viewModel.zoomBy(it)
                    zoomEvents++
                },
                onSwipe = { if (!state.isRecording) onOpenGallery() },
            ),
    ) {
        Viewfinder(
            viewModel = viewModel,
            state = state,
            screen = screen,
            grid = if (isEyeOpen) grid else Grid.Off,
            flip = grid.flips[flipIndex],
            frameLimit = { if (isEyeOpen) min(panelTop, controlsTop) else controlsTop },
            frameGap = { topButtons },
        )

        val insets = WindowInsets.safeDrawing.asPaddingValues()
        Box(Modifier.fillMaxWidth().padding(top = insets.calculateTopPadding() + 8.dp, start = 16.dp, end = 16.dp)) {
            Row(
                modifier = Modifier.onGloballyPositioned { topButtons = it.boundsInRoot() },
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                EyeToggle(
                    isOpen = isEyeOpen,
                    onChange = {
                        if (it != isEyeOpen) haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                        isEyeOpen = it
                    },
                )
                AnimatedVisibility(!state.isRecording, enter = fadeIn(), exit = fadeOut()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        GlassButton("[^]", "Gallery", onClick = onOpenGallery)
                        GlassButton("[%]", "Settings", onClick = onOpenSettings)
                    }
                }
            }
            RecordingTimer(state.recordedSeconds, Modifier.align(Alignment.Center))
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = insets.calculateBottomPadding() + 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Message(state.message, viewModel::clearMessage)
            AnimatedVisibility(isEyeOpen || showsZoom, enter = fadeIn(), exit = fadeOut()) {
                Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                    ZoomLabel(state.zoom)
                }
            }
            AnimatedVisibility(
                visible = isEyeOpen,
                enter = fadeIn() + slideInVertically(smoothSpring()) { it / 4 },
                exit = fadeOut(tween(140)) + slideOutVertically(tween(180)) { it / 8 },
            ) {
                Column(
                    modifier = Modifier
                        .padding(horizontal = 12.dp)
                        .onGloballyPositioned { panelTop = it.positionInRoot().y },
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    AnimatedContent(
                        targetState = tool,
                        transitionSpec = {
                            (fadeIn(tween(200, delayMillis = 60)) + scaleIn(smoothSpring(), initialScale = 0.97f))
                                .togetherWith(fadeOut(tween(120)))
                        },
                        label = "panel",
                    ) { current ->
                        if (current != null) {
                            ToolPanel(
                                tool = current,
                                viewModel = viewModel,
                                state = state,
                                screen = screen,
                                grid = grid,
                                flip = grid.flips[flipIndex],
                                onGrid = {
                                    flipIndex = if (it == grid) (flipIndex + 1) % it.flips.size else 0
                                    grid = it
                                },
                            )
                        } else {
                            Box(Modifier.fillMaxWidth())
                        }
                    }
                    ToolDock(tool, onSelect = { tool = if (tool == it) null else it })
                }
            }
            CaptureControls(
                mode = state.mode,
                isRecording = state.isRecording,
                onMode = setMode,
                onShutter = {
                    if (state.mode == CaptureMode.Video) viewModel.toggleRecording()
                    else if (!viewModel.takePhoto()) return@CaptureControls
                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                },
                onFlip = viewModel::flip,
                modifier = Modifier.onGloballyPositioned { controlsTop = it.positionInRoot().y },
            )
        }
    }
}

/** Asks for the microphone before video mode. If the user refuses, video records without sound. */
@Composable
private fun rememberModeSetter(setMode: (CaptureMode) -> Unit): (CaptureMode) -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        setMode(CaptureMode.Video)
    }
    return { mode ->
        val needsMicrophone = mode == CaptureMode.Video &&
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        if (needsMicrophone) launcher.launch(Manifest.permission.RECORD_AUDIO) else setMode(mode)
    }
}

@Composable
private fun ToolDock(selected: Tool?, onSelect: (Tool) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .blockTaps()
            .glass(RoundedCornerShape(Dimens.PanelRadius))
            .padding(4.dp),
    ) {
        Tool.entries.forEach { tool ->
            val isSelected = tool == selected
            val color by animateColorAsState(if (isSelected) Palette.Glow else Palette.Ascii, label = "tool")
            val frame by animateColorAsState(if (isSelected) Palette.Glow else Color.Transparent, label = "frame")
            Column(
                modifier = Modifier
                    .weight(1f)
                    .press(tool.label) { onSelect(tool) }
                    .border(1.5.dp, frame, RoundedCornerShape(Dimens.ChipRadius))
                    .padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Glyph(tool.glyph, color = color, size = 15.sp)
                Label(tool.label, color = if (isSelected) Palette.Glow else Palette.PaperDim, size = 9.sp)
            }
        }
    }
}

@Composable
private fun ToolPanel(
    tool: Tool,
    viewModel: CameraViewModel,
    state: CameraState,
    screen: Size,
    grid: Grid,
    flip: GridFlip,
    onGrid: (Grid) -> Unit,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .blockTaps()
            .glass(RoundedCornerShape(Dimens.PanelRadius))
            .animateContentSize(smoothSpring())
            .padding(Dimens.PanelPadding),
    ) {
        when (tool) {
            Tool.Modes -> ModesPanel(
                modes = state.modes,
                selected = state.lookMode,
                luts = state.luts,
                thumbnail = { rememberLutThumbnail(viewModel, state, it) },
                enabled = !state.isRecording,
                isAscii = state.isAscii,
                ascii = state.ascii,
                onSelect = viewModel::applyMode,
                onAscii = viewModel::selectAscii,
                onAsciiChange = viewModel::setAscii,
            )
            Tool.Ratio -> RatioPanel(
                selected = state.ratio,
                screen = screen,
                enabled = !state.isRecording,
                onSelect = viewModel::setRatio,
            )
            Tool.Lut -> LutTool(viewModel, state)
            Tool.Effects -> EffectsPanel(state.effects, viewModel::toggleEffect, viewModel::setEffectAmount)
            Tool.Adjust -> AdjustPanel(
                adjustments = state.adjustments,
                onChange = viewModel::setAdjustment,
                onReset = viewModel::resetAdjustments,
            )
            Tool.Lens -> {
                val readout by viewModel.readout.collectAsStateWithLifecycle()
                LensPanel(state, readout, viewModel::selectLens)
            }
            Tool.Pro -> {
                val readout by viewModel.readout.collectAsStateWithLifecycle()
                state.capabilities?.let {
                    ProPanel(state.mode, state.pro, it, readout, viewModel::selectPro, viewModel::resetPro)
                }
            }
            Tool.Grid -> GridPanel(grid, flip, onGrid)
        }
    }
}

@Composable
private fun LutTool(viewModel: CameraViewModel, state: CameraState) {
    // Android has no file type for .cube, so the picker shows every file. Each import is checked.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        viewModel.importLuts(it)
    }
    LutPanel(
        luts = state.luts,
        selectedId = state.lutId,
        thumbnail = { rememberLutThumbnail(viewModel, state, it) },
        onSelect = viewModel::selectLut,
        onImport = { picker.launch(arrayOf("*/*")) },
    )
}

/** Warm only visible tiles. Flings can skip live previews for tiles that have already left. */
@Composable
private fun rememberLutThumbnail(viewModel: CameraViewModel, state: CameraState, entry: LutEntry): Bitmap? =
    produceState<Bitmap?>(null, entry.id, state.lens, state.mode) {
        value = viewModel.bundledThumbnail(entry)
        delay(80)
        viewModel.liveThumbnail(entry)?.let { value = it }
    }.value

@Composable
private fun ZoomLabel(zoom: Float) {
    Label(
        text = String.format(Locale.ROOT, "%.1f×", zoom),
        modifier = Modifier
            .semantics { contentDescription = "Zoom" }
            .glass(CircleShape)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        size = 12.sp,
    )
}

@Composable
private fun RecordingTimer(seconds: Long?, modifier: Modifier) {
    AnimatedVisibility(seconds != null, modifier, enter = fadeIn(), exit = fadeOut()) {
        Row(
            modifier = Modifier
                .glass(CircleShape)
                .padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.size(8.dp).background(Palette.Record, CircleShape))
            val elapsed = seconds ?: 0
            Label(String.format(Locale.ROOT, "%02d:%02d", elapsed / 60, elapsed % 60), size = 13.sp)
        }
    }
}

/** Shows [message] for a moment. The gallery uses it too. */
@Composable
internal fun Message(message: String?, onShown: () -> Unit) {
    var lastMessage by remember { mutableStateOf("") }
    LaunchedEffect(message) {
        if (message != null) {
            lastMessage = message
            delay(MESSAGE_MS)
            onShown()
        }
    }
    AnimatedVisibility(message != null, enter = fadeIn(), exit = fadeOut()) {
        Label(
            text = message ?: lastMessage,
            modifier = Modifier
                .padding(horizontal = 24.dp)
                .glass(CircleShape)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            size = 12.sp,
        )
    }
}
