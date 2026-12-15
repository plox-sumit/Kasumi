package dev.kasumi.camera

import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.kasumi.camera.media.Albums
import dev.kasumi.camera.media.CAMERA_ALBUM
import dev.kasumi.camera.media.MediaItem
import dev.kasumi.camera.ui.shareIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** Tests how albums move and copy items. Albums never touch the files, so this needs no storage. */
@RunWith(AndroidJUnit4::class)
class AlbumTest {

    private val items = (1L..3L).map { MediaItem(Uri.parse("content://media/external/images/media/$it"), false, it) }
    private val albums = Albums().withAlbum("travel").withAlbum("food")

    @Test
    fun sharingUsesTheOriginalUrisAndGrantsReadAccess() {
        val video = MediaItem(Uri.parse("content://media/external/video/media/4"), true, 4L)
        val single = shareIntent(listOf(video))
        assertEquals(Intent.ACTION_SEND, single.action)
        assertEquals("video/mp4", single.type)
        assertEquals(video.uri, IntentCompat.getParcelableExtra(single, Intent.EXTRA_STREAM, Uri::class.java))
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, single.flags)
        assertEquals("image/jpeg", shareIntent(items).type)

        val mixed = shareIntent(items + video)
        assertEquals(Intent.ACTION_SEND_MULTIPLE, mixed.action)
        assertEquals("*/*", mixed.type)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, mixed.flags)
        assertEquals(
            items.map { it.uri } + video.uri,
            IntentCompat.getParcelableArrayListExtra(mixed, Intent.EXTRA_STREAM, Uri::class.java),
        )
    }

    @Test
    fun newItemsAreInTheCameraAlbum() {
        assertEquals(items, albums.items(CAMERA_ALBUM, items))
        assertEquals(emptyList<MediaItem>(), albums.items("travel", items))
    }

    @Test
    fun moveLeavesTheSourceAndCopyKeepsIt() {
        val moved = albums.moved(listOf(1L), from = CAMERA_ALBUM, to = "travel")
        assertEquals(setOf("travel"), moved.albumsOf(1L))

        val copied = moved.copied(listOf(1L, 2L), to = "food")
        assertEquals(setOf("travel", "food"), copied.albumsOf(1L))
        assertEquals(setOf(CAMERA_ALBUM, "food"), copied.albumsOf(2L))

        val again = copied.moved(listOf(1L), from = "travel", to = CAMERA_ALBUM)
        assertEquals(setOf("food", CAMERA_ALBUM), again.albumsOf(1L))
        assertEquals(setOf(CAMERA_ALBUM), again.albumsOf(3L))
    }

    @Test
    fun moveFromAllKeepsOnlyTheTarget() {
        val moved = albums.copied(listOf(1L), "travel").moved(listOf(1L), from = null, to = "food")
        assertEquals(setOf("food"), moved.albumsOf(1L))
    }

    @Test
    fun namesAreCleanedAndMustBeNew() {
        assertEquals("trip_goa", albums.nameFor("  Trip   Goa "))
        assertNull(albums.nameFor("Travel"))
        assertNull(albums.nameFor(CAMERA_ALBUM))
        assertNull(albums.nameFor("   "))
        assertNull(albums.nameFor("a".repeat(25)))
        assertEquals(listOf(CAMERA_ALBUM, "travel", "food"), albums.withAlbum("travel").names)
    }

    @Test
    fun renameKeepsTheItemsAndThePlace() {
        val filled = albums.moved(listOf(1L), from = CAMERA_ALBUM, to = "travel").copied(listOf(2L), "travel")
        val renamed = filled.renamed("travel", "goa")
        assertEquals(listOf(CAMERA_ALBUM, "goa", "food"), renamed.names)
        assertEquals(setOf("goa"), renamed.albumsOf(1L))
        assertEquals(setOf(CAMERA_ALBUM, "goa"), renamed.albumsOf(2L))
        assertEquals(filled, filled.renamed(CAMERA_ALBUM, "photos"))
    }

    @Test
    fun deleteSendsLoneItemsBackToTheCameraAlbum() {
        val filled = albums.moved(listOf(1L), from = CAMERA_ALBUM, to = "travel")
            .copied(listOf(1L, 2L), "food")
            .moved(listOf(3L), from = CAMERA_ALBUM, to = "travel")
        val deleted = filled.deleted("travel")
        assertEquals(listOf(CAMERA_ALBUM, "food"), deleted.names)
        assertEquals(setOf("food"), deleted.albumsOf(1L))
        assertEquals(setOf(CAMERA_ALBUM, "food"), deleted.albumsOf(2L))
        assertEquals(setOf(CAMERA_ALBUM), deleted.albumsOf(3L))
        assertEquals(listOf(items[1], items[2]), deleted.items(CAMERA_ALBUM, items))
        assertEquals(filled, filled.deleted(CAMERA_ALBUM))
    }
}
