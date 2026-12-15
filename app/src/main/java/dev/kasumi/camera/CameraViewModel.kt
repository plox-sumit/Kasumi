package dev.kasumi.camera

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.PointF
import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewModelScope
import dev.kasumi.camera.camera.CameraEngine
import dev.kasumi.camera.camera.CaptureMode
import dev.kasumi.camera.camera.CaptureRatio
import dev.kasumi.camera.camera.Exposure
import dev.kasumi.camera.camera.ExposurePlan
import dev.kasumi.camera.camera.Facing
import dev.kasumi.camera.camera.Lens
import dev.kasumi.camera.camera.LensType
import dev.kasumi.camera.camera.Metering
import dev.kasumi.camera.camera.ProCapabilities
import dev.kasumi.camera.camera.ProControl
import dev.kasumi.camera.camera.ProSettings
import dev.kasumi.camera.camera.VideoRecorder
import dev.kasumi.camera.camera.planZoom
import dev.kasumi.camera.camera.ratioFor
import dev.kasumi.camera.gl.LookProcessor
import dev.kasumi.camera.gl.PhotoProcessor
import dev.kasumi.camera.gl.ViewFrame
import dev.kasumi.camera.look.CubeLut
import dev.kasumi.camera.look.Effect
import dev.kasumi.camera.look.EffectSetting
import dev.kasumi.camera.look.Effects
import dev.kasumi.camera.look.Look
import dev.kasumi.camera.look.LookMode
import dev.kasumi.camera.look.LutEntry
import dev.kasumi.camera.look.LutStore
import dev.kasumi.camera.look.AsciiLook
import dev.kasumi.camera.look.combinedAmounts
import dev.kasumi.camera.media.MediaLibrary
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "CameraViewModel"
private const val FIRST_FRAME_TIMEOUT_MS = 5_000L
private const val TIMER_INTERVAL_MS = 250L
private const val STOP_TIMEOUT_MS = 1_000L

/** Long enough for a new exposure to reach the sensor, and for its brightness to be measured. */
private const val METER_INTERVAL_MS = 350L

data class CameraState(
    val lenses: List<Lens> = emptyList(),
    val lens: Lens? = null,
    /** Zoom level, where the main lens facing the same way is 1. */
    val zoom: Float = 1f,
    val mode: CaptureMode = CaptureMode.Photo,
    val ratio: CaptureRatio = CaptureRatio.Standard,
    /** The ratio to go back to after a mode that has its own ratio. */
    val ownRatio: CaptureRatio = CaptureRatio.Standard,
    val luts: List<LutEntry> = emptyList(),
    val lutId: String? = null,
    val modes: List<LookMode> = emptyList(),
    val lookMode: LookMode? = null,
    val effects: Map<String, EffectSetting> = emptyMap(),
    /** Pro Adjust amounts by effect id. They are added to the effects. */
    val adjustments: Map<String, Float> = emptyMap(),
    /** The ASCII mode is on. Its settings stay while it is off. */
    val isAscii: Boolean = false,
    val ascii: AsciiLook = AsciiLook(),
    val pro: ProSettings = ProSettings(),
    val capabilities: ProCapabilities? = null,
    /** The metered point, from 0 to 1 across and down the viewfinder. Null means the centre. */
    val meterPoint: PointF? = null,
    /** Null when not recording. */
    val recordedSeconds: Long? = null,
    /** Goes up by one each time a photo is taken. */
    val shotCount: Int = 0,
    val message: String? = null,
) {

    val isRecording get() = recordedSeconds != null

    /** Step printing holds frames for video. A photo needs a live view of every frame. */
    val captureSettings get() = if (mode == CaptureMode.Photo && pro.hasStepPrint) pro.copy(hasStepPrint = false) else pro

    /** A single lens with no switching, so a crop stays a crop. */
    val cropLens: Lens?
        get() {
            val sameSide = lenses.filter { it.facing == lens?.facing && !it.isLogical }
            return sameSide.filter { it.type != LensType.Macro }
                .minByOrNull { abs(it.magnification - 1f) }
        }

    /** True if the ultrawide lens takes the picture, by itself or through the logical camera. */
    val isUltrawide: Boolean
        get() = lens?.type == LensType.Ultrawide || lens?.isLogical == true && zoom < 1f

    /** True if the mode moved to the ultrawide lens. Leaving the mode goes back to the main lens. */
    val isOnModeUltrawide get() = lookMode?.capture?.lens == LensType.Ultrawide && isUltrawide

    /** A lens of this type, if the phone has one. Any lens that focuses close enough counts as macro. */
    fun lensOfType(type: LensType?): Lens? =
        lenses.firstOrNull { it.type == type || type == LensType.Macro && it.focusesClose }
}

class CameraViewModel(application: Application) : AndroidViewModel(application) {

    private val processor = LookProcessor()
    private val photoProcessor = PhotoProcessor()
    private val engine = CameraEngine(application, processor)
    private val lutStore = LutStore(application)
    private val recordingScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var lutJob: Job? = null
    private var lut: CubeLut? = null
    private var stopSignal: CompletableDeferred<Unit>? = null
    private var screen = Size(9, 20)

    /** Counts calls to [runCamera], so a run that ends late doesn't unbind the camera a newer run bound. */
    private var cameraRuns = 0

    /** The exposure that [ExposurePlan] chose, or null while Android sets the exposure. */
    private var planned: Exposure? = null
    private var isHoldingExposure = false
    private var isCapturing = false
    private val saveLock = Mutex()

    val library = MediaLibrary(application)

    private val _state = MutableStateFlow(CameraState())
    val state = _state.asStateFlow()

    val readout = engine.readout
    val streaming = processor.streaming

    init {
        viewModelScope.launch {
            val modes = LookMode.loadAll(application)
            val luts = lutStore.list()
            _state.update { it.copy(modes = modes, luts = luts) }
            photoProcessor.warmUp()
            // Have the preset grades ready before the mode picker opens.
            luts.filter { entry -> entry.isBundled && modes.any { it.lutName == entry.name } }
                .forEach { lutStore.load(it) }
        }
    }

    /** Runs the camera, and binds it again for a new lens or capture mode, until this is cancelled. */
    suspend fun runCamera(owner: LifecycleOwner, screen: Size) = coroutineScope {
        val run = ++cameraRuns
        this@CameraViewModel.screen = screen
        if (_state.value.lenses.isEmpty()) loadLenses()
        launch { meterExposure() }
        launch {
            owner.lifecycle.currentStateFlow.collect {
                if (!it.isAtLeast(Lifecycle.State.STARTED)) stopRecording()
            }
        }
        try {
            _state.map { state -> state.lens?.let { it to state.mode } }
                .distinctUntilChanged()
                .filterNotNull()
                .collectLatest { (lens, mode) -> bind(owner, lens, mode) }
        } finally {
            // When the activity is created again, the old run can end after the new one has bound the camera.
            withContext(NonCancellable) { if (run == cameraRuns) engine.unbind() }
        }
    }

    fun attachScreen(surface: Surface, width: Int, height: Int) = processor.attachScreen(surface, width, height)

    fun detachScreen() = processor.detachScreen()

    fun setPreviewPaused(isPaused: Boolean) = processor.setPaused(isPaused)

    fun setViewFrame(frame: ViewFrame) {
        processor.viewFrame = frame
    }

    fun setMode(mode: CaptureMode) {
        updateWhenIdle { it.copy(mode = mode) }
        applyPro()
    }

    /** The GPU crops the picture, so the camera doesn't have to start again. */
    fun setRatio(ratio: CaptureRatio) = updateWhenIdle { it.copy(ratio = ratio) }

    fun selectLens(lens: Lens, crop: Float = 1f) {
        updateWhenIdle { it.copy(zoom = lens.magnification * crop).withLens(lens) }
        engine.setZoomRatio(lens.ratioFor(_state.value.zoom))
        updateLook()
    }

    /**
     * Applies the whole recipe at once, or clears it if [mode] is null. Everything stays editable. Each
     * effect has one place, so the recipe's Pro Adjust effects go to the sliders and the rest to Effects.
     */
    fun applyMode(mode: LookMode?) {
        if (_state.value.isRecording) return
        _state.update { current ->
            val recipe = mode?.capture
            val isModeRatio = current.ratio == current.lookMode?.capture?.ratio
            val ownRatio = if (isModeRatio) current.ownRatio else current.ratio
            // A lens this phone doesn't have counts as no lens, so the mode still leaves another mode's ultrawide.
            val lens = recipe?.lens?.takeIf { current.lensOfType(it) != null }
            val (adjusted, effects) = mode?.effects.orEmpty().entries.partition { (id, _) -> Effects.adjustable.any { it.id == id } }
            val next = current.copy(
                lookMode = mode,
                isAscii = false,
                effects = effects.associate { (id, amount) -> id to EffectSetting(amount, enabled = true) },
                adjustments = adjusted.associate { (id, amount) -> id to amount },
                ratio = recipe?.ratio ?: ownRatio,
                ownRatio = ownRatio,
                meterPoint = null,
            ).withLensType(lens ?: if (current.isOnModeUltrawide) LensType.Wide else null)
            next.copy(pro = recipe?.let { next.capabilities?.settingsFor(it) } ?: ProSettings())
        }
        _state.value.let { current -> current.lens?.let { engine.setZoomRatio(it.ratioFor(current.zoom)) } }
        applyPro()
        selectLut(_state.value.luts.firstOrNull { it.isBundled && it.name == mode?.lutName })
    }

    /** Turns on the ASCII mode, which takes the place of any other mode. */
    fun selectAscii() {
        if (_state.value.isRecording) return
        applyMode(null)
        _state.update { it.copy(isAscii = true) }
        updateLook()
    }

    fun setAscii(ascii: AsciiLook) {
        _state.update { it.copy(ascii = ascii) }
        updateLook()
    }

    /** The colour of black ASCII characters, which follows the ASCII colour in Settings. */
    fun setAsciiColor(argb: Int) {
        if (_state.value.ascii.color != argb) setAscii(_state.value.ascii.copy(color = argb))
    }

    fun flip() {
        val current = _state.value
        val next = if (current.lens?.facing == Facing.Front) Facing.Back else Facing.Front
        current.lenses.firstOrNull { it.facing == next }?.let { selectLens(it) }
    }

    /** The camera can't change lens while it records, so zoom stays on the current lens. */
    fun zoomBy(factor: Float) {
        val current = _state.value
        val active = current.lens ?: return
        val choices = if (current.isRecording) listOf(active) else current.lenses
        val plan = planZoom(choices, active, current.zoom * factor)
        _state.update { it.copy(zoom = plan.zoom).withLens(plan.lens) }
        if (plan.lens == active) engine.setZoomRatio(active.ratioFor(plan.zoom))
        if (_state.value.isUltrawide != current.isUltrawide) updateLook()
    }

    /** Meters on [point], from 0 to 1 across and down the viewfinder. */
    fun meterAt(point: PointF) {
        val current = _state.value
        if (current.capabilities?.exposurePlan == null || current.pro.isExposureManual) return
        val metering = if (current.pro.metering == Metering.Scene) Metering.Spot else current.pro.metering
        _state.update { it.copy(meterPoint = point, pro = it.pro.copy(metering = metering)) }
        applyPro()
    }

    fun selectLut(entry: LutEntry?) {
        _state.update { it.copy(lutId = entry?.id) }
        lutJob?.cancel()
        lutJob = viewModelScope.launch {
            lut = entry?.let { lutStore.loaded(it) ?: lutStore.load(it) }
            updateLook()
        }
    }

    fun importLuts(uris: List<Uri>) {
        viewModelScope.launch {
            var imported: LutEntry? = null
            for (uri in uris) {
                try {
                    imported = lutStore.import(uri)
                } catch (e: IllegalArgumentException) {
                    Log.w(TAG, "Rejected LUT $uri", e)
                    showMessage(e.message ?: "Not a .cube LUT")
                } catch (e: IOException) {
                    Log.w(TAG, "Could not read $uri", e)
                    showMessage("Can't read the file")
                }
            }
            imported?.let { entry ->
                _state.update { it.copy(luts = lutStore.list()) }
                selectLut(entry)
            }
        }
    }

    suspend fun liveThumbnail(entry: LutEntry): Bitmap? {
        val grade = lutStore.loaded(entry) ?: if (entry.isBundled) lutStore.load(entry) else return null
        return processor.thumbnail(grade)
    }

    suspend fun bundledThumbnail(entry: LutEntry): Bitmap? = lutStore.thumbnail(entry)

    fun toggleEffect(effect: Effect) = updateEffect(effect) { it.copy(enabled = !it.enabled) }

    fun setEffectAmount(effect: Effect, amount: Float) =
        updateEffect(effect) { EffectSetting(amount, enabled = true) }

    fun setAdjustment(effect: Effect, amount: Float) {
        _state.update { it.copy(adjustments = it.adjustments + (effect.id to amount)) }
        updateLook()
    }

    fun resetAdjustments() {
        _state.update { it.copy(adjustments = emptyMap()) }
        updateLook()
    }

    fun selectPro(control: ProControl, index: Int) {
        val capabilities = _state.value.capabilities ?: return
        setPro(capabilities.select(control, index, _state.value.pro, readout.value))
    }

    fun resetPro(control: ProControl) = setPro(_state.value.pro.withAuto(control))

    /** Only acknowledge an accepted exposure. Never queue a shutter press for a later scene. */
    fun takePhoto(): Boolean {
        val current = _state.value
        if (current.mode != CaptureMode.Photo || isCapturing || !streaming.value) return false
        isCapturing = true
        val selected = current.luts.firstOrNull { it.id == current.lutId }
        val aspect = current.ratio.portrait(screen).toFloat()
        viewModelScope.launch {
            try {
                _state.update { it.copy(shotCount = it.shotCount + 1) }
                // Release CameraX's buffer before grading or encoding so a second shot can start.
                val (bytes, rotation) = try {
                    capture().use { image ->
                        withContext(Dispatchers.Default) {
                            val buffer = image.planes[0].buffer.duplicate().apply { rewind() }
                            ByteArray(buffer.remaining()).also { buffer.get(it) } to image.imageInfo.rotationDegrees
                        }
                    }
                } finally {
                    isCapturing = false
                }
                saveLock.withLock {
                    // A filter tapped just before the shutter may still be loading.
                    val look = makeLook(current, selected?.let { lutStore.load(it) })
                    savePhoto(bytes, rotation, look, aspect)
                }
            } catch (e: ImageCaptureException) {
                Log.e(TAG, "Capture failed", e)
                showMessage("Photo failed")
            } catch (e: IOException) {
                Log.e(TAG, "Save failed", e)
                showMessage("Can't save the photo")
            }
        }
        return true
    }

    fun toggleRecording() {
        if (_state.value.isRecording) {
            stopRecording()
        } else if (_state.value.mode == CaptureMode.Video) {
            startRecording()
        }
    }

    fun clearMessage() = _state.update { it.copy(message = null) }

    override fun onCleared() {
        stopRecording()
        processor.release()
        photoProcessor.release()
    }

    private suspend fun loadLenses() {
        val lenses = engine.lenses()
        val first = lenses.firstOrNull { it.facing == Facing.Back } ?: lenses.firstOrNull()
        if (first == null) {
            showMessage("No camera found")
            return
        }
        _state.update { it.copy(lenses = lenses, zoom = first.magnification).withLens(first) }
    }

    /**
     * Some phones list physical cameras that apps can't use. If one fails to open, or sends no
     * frames, it is removed so that every lens in the list works.
     */
    private suspend fun bind(owner: LifecycleOwner, lens: Lens, mode: CaptureMode) {
        val works = try {
            engine.bind(owner, lens, mode)
            updateLook()
            engine.setZoomRatio(lens.ratioFor(_state.value.zoom))
            applyPro()
            lens.physicalId == null || sendsFrames(owner)
        } catch (e: IllegalArgumentException) {
            Log.e(TAG, "Can't open $lens", e)
            false
        }
        if (!works) dropLens(lens)
    }

    private suspend fun sendsFrames(owner: LifecycleOwner): Boolean {
        owner.lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
        val started = withTimeoutOrNull(FIRST_FRAME_TIMEOUT_MS) { streaming.first { it } } != null
        return started || !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    }

    private fun dropLens(lens: Lens) {
        Log.w(TAG, "Removing a lens that does not work: $lens")
        val remaining = _state.value.lenses - lens
        val fallback = remaining.firstOrNull { it.facing == lens.facing } ?: remaining.firstOrNull()
        _state.update { state ->
            val updated = state.copy(
                lenses = remaining,
                lens = null,
                zoom = fallback?.magnification ?: 1f,
                message = "Lens ${lens.key} isn't available to apps",
            )
            if (fallback == null) updated else updated.withLens(fallback)
        }
    }

    /** Uses the slow shutter for only this photo, so the preview stays smooth the rest of the time. */
    private suspend fun capture(): ImageProxy {
        val current = _state.value
        val blurNs = current.pro.photoBlurNs?.takeUnless { current.pro.isExposureManual }
        val capabilities = current.capabilities
        val plan = capabilities?.exposurePlan
        val metered = planned ?: readout.value.exposure
        if (blurNs == null || plan == null || metered == null) return engine.takePhoto()

        isHoldingExposure = true
        try {
            engine.hold(plan.blurred(metered.total, blurNs), current.pro, capabilities)
            return engine.takePhoto()
        } finally {
            isHoldingExposure = false
            applyPro()
        }
    }

    private suspend fun savePhoto(
        bytes: ByteArray,
        rotation: Int,
        look: Look,
        aspect: Float,
    ) = withContext(Dispatchers.Default) {
        val exif = ExifInterface(bytes.inputStream())
        val width = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0)
        val height = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0)
        if (!look.isSelfie && width > 0 && height > 0 && exif.rotationDegrees == rotation &&
            look.lut == null && look.ascii == null && look.amounts.isEmpty() &&
            cropTo(aspect, width, height) == Rect(0, 0, width, height)
        ) {
            val uri = library.saveOriginal(bytes)
            Log.i(TAG, "Saved original ${width}x$height to $uri")
            return@withContext
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw IOException("Invalid camera JPEG")
        val crop = cropTo(aspect, bitmap.width, bitmap.height)
        val photo = photoProcessor.process(bitmap, crop, rotation, look)
        try {
            val uri = library.savePhoto(photo, exif)
            Log.i(TAG, "Saved photo ${photo.width}x${photo.height} to $uri")
        } finally {
            photo.recycle()
        }
    }

    private fun startRecording() {
        val stop = CompletableDeferred<Unit>()
        stopSignal = stop
        _state.update { it.copy(recordedSeconds = 0) }
        recordingScope.launch {
            try {
                if (!record(stop)) showMessage("Nothing was recorded")
            } catch (e: IOException) {
                Log.e(TAG, "Recording failed", e)
                showMessage("Can't record video")
            } catch (e: RuntimeException) {
                // MediaRecorder has no error type of its own.
                Log.e(TAG, "The encoder failed", e)
                showMessage("Can't record video")
            } finally {
                _state.update { it.copy(recordedSeconds = null) }
            }
        }
    }

    private fun stopRecording() {
        stopSignal?.complete(Unit)
        stopSignal = null
    }

    /** Records until [stop] completes, and returns true if it saved a video. */
    private suspend fun record(stop: CompletableDeferred<Unit>): Boolean {
        val current = _state.value
        val turn = processor.turn
        val size = videoSize(current.ratio.portrait(screen).toFloat(), turn)
        val uri = library.newVideo()
        var isSaved = false
        try {
            library.openVideo(uri).use { file ->
                val recorder = VideoRecorder(getApplication(), file.fileDescriptor, size, current.pro.frameRate)
                try {
                    recorder.start()
                    processor.startVideo(recorder.surface, size, turn)
                    countSeconds(stop)
                } finally {
                    withTimeoutOrNull(STOP_TIMEOUT_MS) { processor.stopVideo() }
                    isSaved = recorder.stop()
                    recorder.release()
                }
            }
        } finally {
            library.finishVideo(uri, isSaved)
        }
        Log.i(TAG, "Video $size at ${current.pro.frameRate} fps, saved=$isSaved: $uri")
        return isSaved
    }

    private suspend fun countSeconds(stop: CompletableDeferred<Unit>) {
        val start = SystemClock.elapsedRealtime()
        while (withTimeoutOrNull(TIMER_INTERVAL_MS) { stop.await() } == null) {
            val seconds = TimeUnit.MILLISECONDS.toSeconds(SystemClock.elapsedRealtime() - start)
            _state.update { it.copy(recordedSeconds = seconds) }
        }
    }

    /** The part of the stream that the ratio keeps. Encoders need even sizes. */
    private fun videoSize(aspect: Float, turn: Int): Size {
        val stream = processor.streamSize
        val crop = cropTo(aspect, stream.height, stream.width)
        val width = crop.width() / 2 * 2
        val height = crop.height() / 2 * 2
        return if (turn % 180 == 0) Size(width, height) else Size(height, width)
    }

    /** Follows the light while a limit is on that Android's automatic exposure can't follow. */
    private suspend fun meterExposure() {
        while (true) {
            delay(METER_INTERVAL_MS)
            val current = _state.value
            val capabilities = current.capabilities
            val plan = capabilities?.exposurePlan
            val settings = current.captureSettings
            if (plan == null || !settings.needsPlan || isHoldingExposure) continue

            val exposure = planned
            val brightness = processor.takeBrightness()
            if (exposure == null) {
                applyPro()
            } else if (brightness != null) {
                val ev = current.pro.exposureIndex * capabilities.exposureStep
                val next = plan.next(exposure, brightness, ev, settings, readout.value.lightPeriodNs)
                if (next != null) {
                    planned = next
                    engine.apply(settings, capabilities, next)
                }
            }
        }
    }

    /** Sends the Pro settings to the camera and the preview. */
    private fun applyPro() {
        val current = _state.value
        val capabilities = current.capabilities ?: return
        val settings = current.captureSettings
        val plan = capabilities.exposurePlan
        val start = planned ?: readout.value.exposure
        planned = if (plan != null && start != null && settings.needsPlan) {
            plan.split(start.total, settings, readout.value.lightPeriodNs)
        } else {
            null
        }
        processor.hasPeaking = current.pro.hasPeaking
        processor.hasStepPrint = settings.hasStepPrint
        processor.metering = current.pro.metering
        processor.meterPoint = current.meterPoint
        if (!isHoldingExposure) engine.apply(settings, capabilities, planned)
        val isAutomatic = planned == null && !current.pro.isExposureManual
        engine.setLight(current.pro.hasFlash, staysOn = current.mode == CaptureMode.Video || !isAutomatic)
    }

    private fun setPro(settings: ProSettings) {
        _state.update {
            it.copy(pro = settings, meterPoint = it.meterPoint.takeIf { settings.metering != Metering.Scene })
        }
        applyPro()
        updateLook()
    }

    private fun updateEffect(effect: Effect, change: (EffectSetting) -> EffectSetting) {
        _state.update {
            val current = it.effects[effect.id] ?: EffectSetting(effect.initial, enabled = false)
            it.copy(effects = it.effects + (effect.id to change(current)))
        }
        updateLook()
    }

    private fun updateLook() {
        processor.look = makeLook(_state.value, lut)
    }

    private fun makeLook(current: CameraState, lut: CubeLut?): Look {
        val adjustments = current.adjustments.toMutableMap()
        if (current.pro.isExposureManual) {
            // The camera can't compensate a manual exposure, so the GPU does, on top of the Exposure slider.
            // The effect's range is 2 EV.
            val ev = current.pro.exposureIndex * (current.capabilities?.exposureStep ?: 0f)
            adjustments[Effects.EXPOSURE] = (adjustments[Effects.EXPOSURE] ?: 0f) + ev / 2
        }
        // Modes only bend the picture on the ultrawide lens.
        val effects = if (Effects.BARREL in current.lookMode?.effects.orEmpty() && !current.isUltrawide) {
            current.effects - Effects.BARREL
        } else {
            current.effects
        }
        return Look(
            lut, combinedAmounts(effects, adjustments), current.ascii.takeIf { current.isAscii },
            isSelfie = current.lens?.facing == Facing.Front,
        )
    }

    /** Changes that bind the camera again would end a recording, so they wait until it stops. */
    private fun updateWhenIdle(change: (CameraState) -> CameraState) =
        _state.update { if (it.isRecording) it else change(it) }

    private fun showMessage(text: String) = _state.update { it.copy(message = text) }

    private fun CameraState.withLens(next: Lens): CameraState {
        if (next == lens) return this
        val capabilities = ProCapabilities(next.characteristics)
        return copy(lens = next, capabilities = capabilities, pro = capabilities.fit(pro))
    }

    /**
     * Switches to a lens of this type, if the phone has one. Zooming the logical camera to it is
     * smoother, because the camera doesn't have to start again.
     */
    private fun CameraState.withLensType(type: LensType?): CameraState {
        val wanted = lensOfType(type) ?: return this
        val logical = lenses.firstOrNull { it.isLogical && it.facing == wanted.facing && wanted.magnification in it.reach }
        return copy(zoom = wanted.magnification).withLens(logical ?: wanted)
    }
}

/** The largest centred area with this upright [aspect]. The long side stays along the long side. */
private fun cropTo(aspect: Float, width: Int, height: Int): Rect {
    val target = if (width > height) 1 / aspect else aspect
    val cropWidth = minOf(width, (height * target).roundToInt())
    val cropHeight = minOf(height, (width / target).roundToInt())
    val left = (width - cropWidth) / 2
    val top = (height - cropHeight) / 2
    return Rect(left, top, left + cropWidth, top + cropHeight)
}
