package dev.kasumi.camera.look

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

private const val TAG = "LutStore"
private const val ASSET_FOLDER = "luts"
private const val THUMBNAIL_FOLDER = "$ASSET_FOLDER/thumbnails"
private const val ARCHIVE_FOLDER = "$ASSET_FOLDER/archive"
private const val EXTENSION = ".cube"
private const val PACKED = ".lut"

/** The scene that the bundled thumbnails show, before any LUT. Imported LUTs draw theirs from it. */
private const val THUMBNAIL_SCENE = "$ASSET_FOLDER/thumbnail scene.png"

const val KASUMI_CATEGORY = "Kasumi"
const val IMPORTED_CATEGORY = "Imported"

/** The LUT ARCHIVE's looks.json only has short category ids. These are the names its download page uses. */
private val ARCHIVE_CATEGORIES = mapOf(
    "cinema" to "Cinema", "film" to "Film", "bw" to "Black & white", "warm" to "Warm & cool",
    "vintage" to "Vintage", "airy" to "Airy", "punch" to "Punch", "leica" to "Leica",
    "hasselblad" to "Hasselblad", "kodak" to "Kodak", "fuji" to "Fujifilm", "ricoh" to "Ricoh",
    "pana" to "Panasonic",
)

/** Bundled files start with an order number, such as "03 Sea Glass.cube". */
private val ORDER_PREFIX = Regex("""^\d+ """)
private val UNSAFE_CHARACTERS = Regex("""[^\p{L}\p{N} ._()+-]""")

/** A LUT the user can pick. [id] is the asset path or the file path. */
data class LutEntry(val id: String, val name: String, val isBundled: Boolean, val category: String)

/** Reads bundled LUTs from assets and imported LUTs from private storage. */
class LutStore(private val context: Context) {

    private val importFolder = File(context.filesDir, ASSET_FOLDER).apply { mkdirs() }
    private val cache = ConcurrentHashMap<String, CubeLut>()
    private val thumbnails = ConcurrentHashMap<String, Bitmap>()

    /** Imported LUTs come first, newest first. Listing them doesn't read any LUT. */
    suspend fun list(): List<LutEntry> = withContext(Dispatchers.IO) {
        val imported = importFolder.listFiles { file -> file.name.endsWith(EXTENSION) }.orEmpty()
            .sortedByDescending { it.lastModified() }
            .map { LutEntry(it.path, it.name.removeSuffix(EXTENSION), isBundled = false, IMPORTED_CATEGORY) }
        val bundled = context.assets.list(ASSET_FOLDER).orEmpty()
            .filter { it.endsWith(PACKED) }
            .sorted()
            .map {
                val name = it.removeSuffix(PACKED).replace(ORDER_PREFIX, "")
                LutEntry("$ASSET_FOLDER/$it", name, isBundled = true, KASUMI_CATEGORY)
            }
        imported + bundled + archive()
    }

    /** An imported LUT from before thumbnails were saved gets its thumbnail now. */
    suspend fun load(entry: LutEntry): CubeLut = withContext(Dispatchers.IO) {
        cache.computeIfAbsent(entry.id) {
            if (entry.isBundled) context.assets.open(entry.id).use { CubeLut.bundled(it) }
            else File(entry.id).inputStream().use { CubeLut.parse(it) }.also {
                if (!thumbnailFile(entry.id).exists()) saveThumbnail(it, entry.id)
            }
        }
    }

    /** The LUT if it has been read already. This never reads one. */
    fun loaded(entry: LutEntry): CubeLut? = cache[entry.id]

    /** The thumbnail that comes with a bundled LUT or was saved on import, read the first time a tile needs it. */
    suspend fun thumbnail(entry: LutEntry): Bitmap? = withContext(Dispatchers.IO) {
        thumbnails[entry.id] ?: try {
            val input = if (entry.isBundled) {
                context.assets.open("$THUMBNAIL_FOLDER/${entry.name}.png")
            } else {
                thumbnailFile(entry.id).inputStream()
            }
            input.use { BitmapFactory.decodeStream(it) }?.also { thumbnails[entry.id] = it }
        } catch (e: FileNotFoundException) {
            null
        }
    }

    /** Checks the file and copies it in. Throws [IllegalArgumentException] if it is not a 3D LUT. */
    suspend fun import(uri: Uri): LutEntry = withContext(Dispatchers.IO) {
        val bytes = requireNotNull(context.contentResolver.openInputStream(uri)) { "Can't open the file" }
            .use { it.readBytes() }
        val lut = CubeLut.parse(bytes.inputStream())
        val file = unusedFile(displayName(uri))
        file.writeBytes(bytes)
        cache[file.path] = lut
        saveThumbnail(lut, file.path)
        LutEntry(file.path, file.name.removeSuffix(EXTENSION), isBundled = false, IMPORTED_CATEGORY)
    }

    /**
     * Draws the bundled thumbnails' scene through [lut], and keeps it beside the imported file. If it can't
     * be saved, the tile stays empty until the LUT is used.
     */
    private fun saveThumbnail(lut: CubeLut, id: String) {
        val scene = context.assets.open(THUMBNAIL_SCENE).use { BitmapFactory.decodeStream(it) }
        val pixels = IntArray(scene.width * scene.height)
        scene.getPixels(pixels, 0, scene.width, 0, 0, scene.width, scene.height)
        for (i in pixels.indices) pixels[i] = lut.lookUp(pixels[i])
        val thumbnail = Bitmap.createBitmap(pixels, scene.width, scene.height, Bitmap.Config.ARGB_8888)
        thumbnails[id] = thumbnail
        try {
            thumbnailFile(id).outputStream().use { thumbnail.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } catch (e: IOException) {
            Log.w(TAG, "Can't save the thumbnail of $id", e)
        }
    }

    private fun thumbnailFile(id: String) = File(id.removeSuffix(EXTENSION) + ".png")

    /** The LUT ARCHIVE set, in the order of its looks.json. */
    private fun archive(): List<LutEntry> {
        val index = context.assets.open("$ARCHIVE_FOLDER/looks.json").bufferedReader().use { it.readText() }
        val looks = JSONObject(index).getJSONArray("looks")
        return List(looks.length()) { looks.getJSONObject(it) }.map { look ->
            val category = look.getString("category")
            LutEntry(
                id = "$ARCHIVE_FOLDER/${look.getString("id")}$PACKED",
                name = look.getString("nameEn"),
                isBundled = true,
                category = ARCHIVE_CATEGORIES[category] ?: category,
            )
        }
    }

    private fun displayName(uri: Uri): String {
        val columns = arrayOf(OpenableColumns.DISPLAY_NAME)
        val name = context.contentResolver.query(uri, columns, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
        return name.orEmpty()
            .replace(Regex("""\.cube$""", RegexOption.IGNORE_CASE), "")
            .replace(UNSAFE_CHARACTERS, "_")
            .trim(' ', '.')
            .ifEmpty { "LUT" }
    }

    private fun unusedFile(name: String): File =
        generateSequence(1) { it + 1 }
            .map { File(importFolder, if (it == 1) "$name$EXTENSION" else "$name $it$EXTENSION") }
            .first { !it.exists() }
}
