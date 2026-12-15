package dev.kasumi.camera.media

import android.content.ContentUris
import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

private const val TAG = "AlbumStore"
private const val FILE_NAME = "albums.json"
private val SPACES = Regex("""\s+""")

const val CAMERA_ALBUM = "camera"
const val ALBUM_NAME_LENGTH = 24

/** The MediaStore id, which stays the same for as long as the file exists. */
val MediaItem.id: Long get() = ContentUris.parseId(uri)

/**
 * Groups Kasumi's own photos and videos. Albums exist only in this app: no file in DCIM/Kasumi is moved
 * or copied, so the phone's main gallery stays as it is. [members] holds the albums of each item, by
 * MediaStore id. An item that isn't listed is only in the camera album, where every new photo starts.
 */
data class Albums(
    /** In the order they were made. The camera album is always first. */
    val names: List<String> = listOf(CAMERA_ALBUM),
    val members: Map<Long, Set<String>> = emptyMap(),
) {

    fun albumsOf(id: Long): Set<String> = members[id] ?: setOf(CAMERA_ALBUM)

    /** The items in [album], in the order of [all]. */
    fun items(album: String, all: List<MediaItem>) = all.filter { album in albumsOf(it.id) }

    fun withAlbum(name: String) = if (name in names) this else copy(names = names + name)

    /** Takes [ids] out of [from], or out of every album if it is null, and puts them in [to]. */
    fun moved(ids: Collection<Long>, from: String?, to: String) = withMembers(ids) { id ->
        if (from == null) setOf(to) else albumsOf(id) - from + to
    }

    /** Puts [ids] in [to] as well. */
    fun copied(ids: Collection<Long>, to: String) = withMembers(ids) { albumsOf(it) + to }

    /** Gives [old] the name [new]. Its items stay in it. The camera album keeps its name. */
    fun renamed(old: String, new: String): Albums {
        if (old == CAMERA_ALBUM || old !in names) return this
        return copy(
            names = names.map { if (it == old) new else it },
            members = members.mapValues { (_, albums) -> if (old in albums) albums - old + new else albums },
        )
    }

    /**
     * Removes the album [name]. Its items stay in their other albums, and an item that was only in this
     * one goes back to the camera album. No file changes. The camera album can't be deleted.
     */
    fun deleted(name: String): Albums {
        if (name == CAMERA_ALBUM) return this
        return copy(
            names = names - name,
            members = members.mapValues { (_, albums) -> albums - name }.filterValues { it.isNotEmpty() },
        )
    }

    /** The name to use for [typed], or null if it is empty, too long or taken. */
    fun nameFor(typed: String): String? {
        val name = typed.trim().lowercase(Locale.ROOT).replace(SPACES, "_")
        return name.takeIf { it.isNotEmpty() && it.length <= ALBUM_NAME_LENGTH && it !in names }
    }

    private fun withMembers(ids: Collection<Long>, albums: (Long) -> Set<String>) =
        copy(members = members + ids.associateWith(albums))
}

/** Keeps [Albums] in the app's private storage. */
class AlbumStore(context: Context) {

    private val file = File(context.filesDir, FILE_NAME)
    private val lock = Mutex()

    suspend fun load(): Albums = withContext(Dispatchers.IO) { lock.withLock { read() } }

    /** Applies [change] and saves the result. Throws [IOException] if it can't be saved. */
    suspend fun update(change: (Albums) -> Albums): Albums = withContext(Dispatchers.IO) {
        lock.withLock { change(read()).also(::write) }
    }

    private fun read(): Albums {
        if (!file.exists()) return Albums()
        return try {
            parse(JSONObject(file.readText()))
        } catch (e: JSONException) {
            setAside(e)
        } catch (e: NumberFormatException) {
            setAside(e)
        }
    }

    /** Keeps an unreadable file under another name, so the albums in it can still be recovered. */
    private fun setAside(error: Exception): Albums {
        Log.e(TAG, "Can't read $file", error)
        file.renameTo(File(file.parentFile, "$FILE_NAME.broken"))
        return Albums()
    }

    /** Writes a new file and then swaps it in, so a crash can't leave half a file. */
    private fun write(albums: Albums) {
        val next = File(file.parentFile, "$FILE_NAME.new")
        next.writeText(format(albums).toString())
        if (!next.renameTo(file)) throw IOException("Can't save $file")
    }
}

private fun parse(json: JSONObject): Albums {
    val names = json.getJSONArray("albums").let { list -> List(list.length()) { list.getString(it) } }
    val members = json.getJSONObject("members").let { all ->
        all.keys().asSequence().associate { id ->
            val albums = all.getJSONArray(id)
            id.toLong() to List(albums.length()) { albums.getString(it) }.toSet()
        }
    }
    return Albums((listOf(CAMERA_ALBUM) + names).distinct(), members)
}

private fun format(albums: Albums): JSONObject {
    val members = JSONObject()
    albums.members.forEach { (id, names) -> members.put(id.toString(), JSONArray(names.toList())) }
    return JSONObject().put("albums", JSONArray(albums.names)).put("members", members)
}
