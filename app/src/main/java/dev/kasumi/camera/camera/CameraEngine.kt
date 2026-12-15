package dev.kasumi.camera.camera

import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.StreamConfigurationMap
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.OrientationEventListener
import androidx.camera.camera2.interop.OutputConfigurationInterop
import androidx.camera.camera2.interop.applyCamera2Interop
import androidx.camera.camera2.interop.applyCamera2InteropAsync
import androidx.camera.camera2.interop.camera2Interop
import androidx.camera.camera2.interop.cameraId
import androidx.camera.core.Camera
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SessionConfig
import androidx.camera.core.TorchState
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.core.takePicture
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.lifecycle.LifecycleOwner
import dev.kasumi.camera.gl.LookProcessor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

private const val TAG = "CameraEngine"

/** Big enough to crop a 1080 x 1920 video. With a photo output, CameraX picks a smaller size. */
private val PREVIEW_SIZE = Size(1920, 1440)

/** People can't read values that change faster than this, and each change redraws a panel. */
private const val READOUT_INTERVAL_MS = 100L

/**
 * Owns the CameraX session. It always uses the whole 4:3 sensor, and the GPU crops it to the chosen
 * ratio. Only a new lens, or switching between photo and video, starts the camera again. Videos are
 * recorded from the preview, so video mode has no photo output and its preview can be bigger.
 */
class CameraEngine(private val context: Context, private val processor: LookProcessor) {

    private val _readout = MutableStateFlow(Readout())

    /** Updated about ten times a second. */
    val readout = _readout.asStateFlow()

    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var boundSession: SessionConfig? = null

    private val readoutCallback = object : CameraCaptureSession.CaptureCallback() {

        private var lastUpdateMs = 0L

        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult,
        ) {
            val now = SystemClock.uptimeMillis()
            if (now - lastUpdateMs < READOUT_INTERVAL_MS) return
            lastUpdateMs = now
            _readout.value = Readout.from(result)
        }
    }

    private val turnListener = object : OrientationEventListener(context) {
        override fun onOrientationChanged(orientation: Int) {
            if (orientation != ORIENTATION_UNKNOWN) processor.turn = (orientation + 45) / 90 * 90 % 360
        }
    }

    suspend fun lenses(): List<Lens> {
        val openable = provider().availableCameraInfos.map { it.cameraId }.toSet()
        // Each camera's characteristics come from a system call, so the main thread doesn't wait for them.
        return withContext(Dispatchers.IO) { detectLenses(context, openable) }
    }

    /** Replaces the running session. Throws if the device can't open [lens]. */
    suspend fun bind(owner: LifecycleOwner, lens: Lens, mode: CaptureMode) {
        val provider = provider()
        val preview = Preview.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            PREVIEW_SIZE,
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER,
                        ),
                    )
                    .onlySizesOf(lens) { it.getOutputSizes(SurfaceTexture::class.java) }
                    .build(),
            )
            .camera2Interop { useLens(lens) }
            .build()
            .apply { setSurfaceProvider(processor.executor, processor) }
        val capture = if (mode == CaptureMode.Photo) createImageCapture(lens) else null
        val session = SessionConfig.Builder(listOfNotNull(preview, capture))
            .setAutoRotationEnabled(true)
            .camera2Interop {
                setRepeatingCaptureCallback(Dispatchers.Default.asExecutor(), readoutCallback)
            }
            .build()

        processor.expectNewStream(isFrontCamera = lens.facing == Facing.Front)
        camera = provider.bindToLifecycle(owner, provider.selectorFor(lens), session)
        boundSession = session
        imageCapture = capture
        turnListener.enable()
        Log.i(TAG, "Bound ${lens.key}: preview=${preview.resolutionInfo}, photo=${capture?.resolutionInfo}")
    }

    /**
     * Unbinds only this engine's session. When Android starts a new activity, its own engine can bind the
     * camera before this one has stopped.
     */
    suspend fun unbind() {
        turnListener.disable()
        boundSession?.let { provider().unbind(it) }
        boundSession = null
        camera = null
        imageCapture = null
    }

    fun setZoomRatio(ratio: Float) {
        camera?.cameraControl?.setZoomRatio(ratio)
    }

    /** [planned] is the exposure to use while [ProSettings.needsPlan] is true. */
    fun apply(settings: ProSettings, capabilities: ProCapabilities, planned: Exposure?) {
        val camera = camera ?: return
        camera.cameraControl.applyCamera2InteropAsync {
            clearAllCaptureRequestOptions()
            capabilities.write(settings, planned, this)
        }
        val isManual = settings.isExposureManual || planned != null
        val index = if (isManual) 0 else settings.exposureIndex
        if (camera.cameraInfo.exposureState.exposureCompensationIndex != index) {
            camera.cameraControl.setExposureCompensationIndex(index)
        }
    }

    /** Suspends until the camera has used [exposure] for a frame. */
    suspend fun hold(exposure: Exposure, settings: ProSettings, capabilities: ProCapabilities) {
        try {
            camera?.cameraControl?.applyCamera2Interop {
                clearAllCaptureRequestOptions()
                capabilities.write(settings, exposure, this)
            }
        } catch (e: CameraControl.OperationCanceledException) {
            Log.w(TAG, "The camera closed before it used $exposure", e)
        }
    }

    /**
     * Turns the flash on for photos. Videos need a light that stays on. Photos without automatic
     * exposure need it too, because Android then doesn't fire the flash.
     */
    fun setLight(isOn: Boolean, staysOn: Boolean) {
        val flash = if (isOn && !staysOn) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
        imageCapture?.flashMode = flash
        val camera = camera ?: return
        val hasTorch = camera.cameraInfo.torchState.value == TorchState.ON
        if (hasTorch != (isOn && staysOn)) camera.cameraControl.enableTorch(isOn && staysOn)
    }

    suspend fun takePhoto(): ImageProxy {
        val capture = imageCapture
            ?: throw ImageCaptureException(ImageCapture.ERROR_CAMERA_CLOSED, "The camera isn't ready", null)
        return capture.takePicture()
    }

    private suspend fun provider() = ProcessCameraProvider.awaitInstance(context)

    private fun createImageCapture(lens: Lens) = ImageCapture.Builder()
        // CameraX's reprocessing buffer can be smaller than the full JPEG stream.
        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
        .setJpegQuality(100)
        .setResolutionSelector(
            ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                .onlySizesOf(lens) { it.getOutputSizes(ImageFormat.JPEG) }
                .build(),
        )
        .camera2Interop {
            useLens(lens)
            // Let the device pick the full-resolution frame nearest the shutter press.
            setStillCaptureRequestOption(CaptureRequest.CONTROL_ENABLE_ZSL, true)
            if (lens.facing == Facing.Front &&
                lens.characteristics[CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES]
                    ?.contains(CaptureRequest.EDGE_MODE_HIGH_QUALITY) == true
            ) {
                setStillCaptureRequestOption(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_HIGH_QUALITY)
            }
        }
        .build()

    private fun ProcessCameraProvider.selectorFor(lens: Lens): CameraSelector {
        val camera = availableCameraInfos.first { it.cameraId == lens.cameraId }
        if (lens.physicalId == null) return camera.cameraSelector
        return camera.physicalCameraInfos.first { it.cameraId == lens.physicalId }.cameraSelector
    }
}

/**
 * Sends every stream to the same physical lens. With only a physical camera selector, CameraX 1.7 does
 * this for the preview, but takes photos with the logical camera's default lens.
 */
private fun OutputConfigurationInterop.useLens(lens: Lens) {
    lens.physicalId?.let { physicalCameraId = it }
}

/**
 * CameraX offers the logical camera's sizes, and a physical camera may not support them all. Android
 * then silently sends a smaller picture than the app asked for, so unsupported sizes are removed.
 */
private fun ResolutionSelector.Builder.onlySizesOf(
    lens: Lens,
    sizes: (StreamConfigurationMap) -> Array<Size>?,
): ResolutionSelector.Builder {
    if (lens.physicalId == null) return this
    val supported = lens.characteristics[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]
        ?.let(sizes)
        ?.toSet()
        .orEmpty()
    return setResolutionFilter { offered, _ -> offered.filter { it in supported } }
}
