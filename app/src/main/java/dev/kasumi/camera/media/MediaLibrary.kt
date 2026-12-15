package dev.kasumi.camera.media

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

private const val JPEG_QUALITY = 100
private val FOLDER = "${Environment.DIRECTORY_DCIM}/Kasumi"
private val NAME_FORMAT = DateTimeFormatter.ofPattern("'KSM_'yyyyMMdd_HHmmss_SSS", Locale.ROOT)

/** Shooting data that stays true after the picture is graded, cropped and rotated. */
private val KEPT_EXIF_TAGS = listOf(
    ExifInterface.TAG_MAKE,
    ExifInterface.TAG_MODEL,
    ExifInterface.TAG_DATETIME,
    ExifInterface.TAG_DATETIME_ORIGINAL,
    ExifInterface.TAG_DATETIME_DIGITIZED,
    ExifInterface.TAG_OFFSET_TIME,
    ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
    ExifInterface.TAG_SUBSEC_TIME,
    ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
    ExifInterface.TAG_EXPOSURE_TIME,
    ExifInterface.TAG_F_NUMBER,
    ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
    ExifInterface.TAG_SHUTTER_SPEED_VALUE,
    ExifInterface.TAG_APERTURE_VALUE,
    ExifInterface.TAG_EXPOSURE_BIAS_VALUE,
    ExifInterface.TAG_FOCAL_LENGTH,
    ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
    ExifInterface.TAG_FLASH,
    ExifInterface.TAG_WHITE_BALANCE,
)

/** [addedAt] is in seconds since 1970. */
data class MediaItem(val uri: Uri, val isVideo: Boolean, val addedAt: Long)

/** Saves, lists and deletes this app's photos and videos. */
class MediaLibrary(private val context: Context) {

    private val resolver = context.contentResolver
    private val _lastPhoto = MutableStateFlow<Uri?>(null)
    val lastPhoto = _lastPhoto.asStateFlow()

    /** No crop or effects. Keep the original JPEG and its metadata byte for byte. */
    suspend fun saveOriginal(bytes: ByteArray): Uri = withContext(Dispatchers.IO) {
        publish { it.write(bytes) }
    }

    /** Saves [photo] as a JPEG with the shooting data from [source]. */
    suspend fun savePhoto(photo: Bitmap, source: ExifInterface): Uri = withContext(Dispatchers.IO) {
        val file = File.createTempFile("photo", ".jpg", context.cacheDir)
        try {
            file.outputStream().buffered().use {
                if (!photo.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it)) throw IOException("JPEG encoding failed")
            }
            copyExif(source, file)
            publish { output -> file.inputStream().use { it.copyTo(output) } }
        } finally {
            file.delete()
        }
    }

    /** Creates a hidden video file. Call [finishVideo] when it has been written. */
    suspend fun newVideo(): Uri = withContext(Dispatchers.IO) {
        val values = newFile("video/mp4").apply { put(MediaStore.MediaColumns.IS_PENDING, 1) }
        resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("MediaStore did not create a file")
    }

    fun openVideo(uri: Uri): ParcelFileDescriptor =
        resolver.openFileDescriptor(uri, "rw") ?: throw IOException("Can't write to $uri")

    /** Shows the video to other apps, or deletes it if it wasn't [saved]. */
    suspend fun finishVideo(uri: Uri, saved: Boolean): Unit = withContext(Dispatchers.IO) {
        if (saved) reveal(uri) else resolver.delete(uri, null, null)
    }

    /**
     * Newest first. This reads photos and videos separately because MediaStore.Files only returns files
     * from the current install, even with permission to read media.
     */
    suspend fun list(): List<MediaItem> = withContext(Dispatchers.IO) {
        val photos = query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, isVideo = false)
        val videos = query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, isVideo = true)
        val newestFirst = compareByDescending<MediaItem> { it.addedAt }
            .thenByDescending { ContentUris.parseId(it.uri) }
        (photos + videos).sortedWith(newestFirst)
    }

    /**
     * Deletes [item]. Android asks the user about files from an earlier install of the app. In that
     * case nothing is deleted yet, and this returns the request to show.
     */
    suspend fun delete(item: MediaItem): IntentSender? = withContext(Dispatchers.IO) {
        try {
            resolver.delete(item.uri, null, null)
            null
        } catch (_: SecurityException) {
            MediaStore.createDeleteRequest(resolver, listOf(item.uri)).intentSender
        }
    }

    suspend fun thumbnail(item: MediaItem, size: Int): Bitmap? = read {
        resolver.loadThumbnail(item.uri, Size(size, size), null)
    }

    /** Decodes a photo so that its longest side is at most [maxSide] pixels. */
    suspend fun photo(item: MediaItem, maxSide: Int): Bitmap? = read {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, item.uri)) { decoder, info, _ ->
            val scale = maxSide.toFloat() / maxOf(info.size.width, info.size.height)
            if (scale < 1f) {
                decoder.setTargetSize(
                    (info.size.width * scale).toInt().coerceAtLeast(1),
                    (info.size.height * scale).toInt().coerceAtLeast(1),
                )
            }
        }
    }

    private fun query(collection: Uri, isVideo: Boolean): List<MediaItem> {
        val columns = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATE_ADDED)
        val isOurs = "${MediaStore.MediaColumns.RELATIVE_PATH} = ?"
        return resolver.query(collection, columns, isOurs, arrayOf("$FOLDER/"), null)?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val uri = ContentUris.withAppendedId(collection, cursor.getLong(0))
                    add(MediaItem(uri, isVideo, addedAt = cursor.getLong(1)))
                }
            }
        }.orEmpty()
    }

    /** Returns null if the file was deleted or can't be read. */
    private suspend fun read(decode: () -> Bitmap): Bitmap? = withContext(Dispatchers.IO) {
        try {
            decode()
        } catch (_: IOException) {
            null
        }
    }

    private fun copyExif(source: ExifInterface, file: File) {
        val target = ExifInterface(file)
        KEPT_EXIF_TAGS.forEach { tag -> source.getAttribute(tag)?.let { target.setAttribute(tag, it) } }
        target.setAttribute(ExifInterface.TAG_ORIENTATION, "${ExifInterface.ORIENTATION_NORMAL}")
        target.saveAttributes()
    }

    /** Keeps the file hidden from other apps until it is fully written. */
    private fun publish(write: (OutputStream) -> Unit): Uri {
        val values = newFile("image/jpeg").apply { put(MediaStore.MediaColumns.IS_PENDING, 1) }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("MediaStore did not create a file")
        try {
            val output = resolver.openOutputStream(uri) ?: throw IOException("Can't write to $uri")
            output.use(write)
            reveal(uri)
            _lastPhoto.value = uri
            return uri
        } catch (e: IOException) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    private fun reveal(uri: Uri) {
        val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        resolver.update(uri, values, null, null)
    }

    private fun newFile(mimeType: String) = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, LocalDateTime.now().format(NAME_FORMAT))
        put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
        put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER)
    }
}
