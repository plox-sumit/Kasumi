package dev.kasumi.camera.camera

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.util.Log
import android.util.Size
import android.view.Surface
import java.io.FileDescriptor

private const val TAG = "VideoRecorder"

/** High enough for the encoder to keep film grain. */
private const val VIDEO_BIT_RATE = 40_000_000
private const val AUDIO_BIT_RATE = 192_000
private const val AUDIO_SAMPLE_RATE = 48_000
private const val AUDIO_CHANNELS = 2

/**
 * Records what is drawn on [surface], with sound if the user allows the microphone. Starting it doesn't
 * touch the camera, so the preview keeps running. Every call is slow, so keep them off the main thread.
 */
class VideoRecorder(context: Context, file: FileDescriptor, size: Size, frameRate: Int) {

    private val recorder = MediaRecorder(context)
    val surface: Surface

    init {
        val hasSound = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        try {
            recorder.run {
                if (hasSound) setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                setVideoSize(size.width, size.height)
                setVideoFrameRate(frameRate)
                setVideoEncodingBitRate(VIDEO_BIT_RATE)
                if (hasSound) {
                    setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    setAudioSamplingRate(AUDIO_SAMPLE_RATE)
                    setAudioChannels(AUDIO_CHANNELS)
                    setAudioEncodingBitRate(AUDIO_BIT_RATE)
                }
                setOutputFile(file)
                prepare()
            }
            surface = recorder.surface
        } catch (e: Exception) {
            recorder.release()
            throw e
        }
    }

    fun start() = recorder.start()

    /** Finishes the file. Returns false if it contains no video, for example if it stopped at once. */
    fun stop(): Boolean =
        try {
            recorder.stop()
            true
        } catch (e: RuntimeException) {
            Log.w(TAG, "Nothing was recorded", e)
            false
        }

    fun release() {
        recorder.release()
        surface.release()
    }
}
