package dev.kasumi.camera

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.Size
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.kasumi.camera.gl.SCREEN_FRAME_RATE
import dev.kasumi.camera.ui.CameraScreen
import dev.kasumi.camera.ui.Dimens
import dev.kasumi.camera.ui.GalleryScreen
import dev.kasumi.camera.ui.Glyph
import dev.kasumi.camera.ui.Label
import dev.kasumi.camera.ui.Palette
import dev.kasumi.camera.ui.SettingsScreen
import dev.kasumi.camera.ui.UiColors
import dev.kasumi.camera.ui.glass
import dev.kasumi.camera.ui.press
import dev.kasumi.camera.ui.smoothSpring
import kotlinx.coroutines.delay

/** The preview keeps moving until the gallery covers it. */
private const val GALLERY_OPEN_MS = 500L

class MainActivity : ComponentActivity() {

    private val viewModel by viewModels<CameraViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val lightIcons = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = lightIcons, navigationBarStyle = lightIcons)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // At the preview's own rate, every frame stays on screen for the same time.
        window.attributes = window.attributes.apply { preferredRefreshRate = SCREEN_FRAME_RATE }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.statusBars())
        }
        val bounds = windowManager.maximumWindowMetrics.bounds
        UiColors.load(this)
        setContent { App(viewModel, screen = Size(bounds.width(), bounds.height())) }
    }
}

@Composable
private fun App(viewModel: CameraViewModel, screen: Size) {
    var isGalleryOpen by rememberSaveable { mutableStateOf(false) }
    var isSettingsOpen by rememberSaveable { mutableStateOf(false) }
    val isCovered = isGalleryOpen || isSettingsOpen
    LaunchedEffect(isCovered) {
        if (isCovered) delay(GALLERY_OPEN_MS)
        viewModel.setPreviewPaused(isCovered)
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Palette.Ink),
    ) {
        CameraPermission {
            CameraScreen(
                viewModel = viewModel,
                screen = screen,
                onOpenGallery = { isGalleryOpen = true },
                onOpenSettings = { isSettingsOpen = true },
            )
        }
        AnimatedVisibility(
            visible = isGalleryOpen,
            enter = fadeIn() + slideInVertically(smoothSpring()) { it / 6 },
            exit = fadeOut() + slideOutVertically { it / 10 },
        ) {
            GalleryScreen(viewModel.library, onClose = { isGalleryOpen = false })
        }
        AnimatedVisibility(
            visible = isSettingsOpen,
            enter = fadeIn() + slideInVertically(smoothSpring()) { it / 6 },
            exit = fadeOut() + slideOutVertically { it / 10 },
        ) {
            SettingsScreen(onClose = { isSettingsOpen = false })
        }
    }
}

/** Shows [content] once the camera is allowed. Also checks again when the user comes back from Settings. */
@Composable
private fun CameraPermission(content: @Composable () -> Unit) {
    val context = LocalContext.current
    fun isGranted() =
        context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    var isAllowed by remember { mutableStateOf(isGranted()) }
    var wasDenied by rememberSaveable { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        isAllowed = it
        wasDenied = !it
    }
    LifecycleResumeEffect(Unit) {
        isAllowed = isGranted()
        onPauseOrDispose { }
    }
    LaunchedEffect(Unit) { if (!isAllowed) request.launch(Manifest.permission.CAMERA) }

    when {
        isAllowed -> content()
        wasDenied -> CameraBlocked {
            val appSettings = Uri.fromParts("package", context.packageName, null)
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, appSettings))
        }
    }
}

@Composable
private fun CameraBlocked(onOpenSettings: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .press("Open settings", onClick = onOpenSettings)
                .glass(RoundedCornerShape(Dimens.PanelRadius))
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Glyph("[o]", size = 28.sp)
            Label("Allow camera in Settings", size = 13.sp)
        }
    }
}
