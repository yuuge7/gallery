package dev.yuuge7.gallery

import dev.yuuge7.gallery.data.MediaFolders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class MediaFoldersTest {
    @Test
    fun topDirIgnoresSlashes() {
        assertEquals("Pictures", MediaFolders.topDir("Pictures/Trips/"))
        assertEquals("Download", MediaFolders.topDir("Download/"))
        assertEquals("", MediaFolders.topDir("/"))
        assertEquals("", MediaFolders.topDir(""))
    }

    @Test
    fun photosGoOnlyWhereMediaStoreAllowsThem() {
        assertTrue(MediaFolders.accepts("DCIM/Camera/", isVideo = false))
        assertTrue(MediaFolders.accepts("Pictures/Trips/", isVideo = false))
        assertTrue(MediaFolders.accepts("Download/", isVideo = false))
        assertFalse(MediaFolders.accepts("Movies/", isVideo = false))
        assertFalse(MediaFolders.accepts("Music/Albums/", isVideo = false))
        assertFalse(MediaFolders.accepts("/", isVideo = false))
    }

    @Test
    fun videosMayAlsoGoToMovies() {
        assertTrue(MediaFolders.accepts("Movies/", isVideo = true))
        assertTrue(MediaFolders.accepts("DCIM/Camera/", isVideo = true))
        assertFalse(MediaFolders.accepts("Documents/", isVideo = true))
    }

    @Test
    fun mixedSelectionNeedsAFolderThatTakesEveryItem() {
        val now = LocalDateTime.of(2026, 1, 1, 12, 0)
        val mixed = listOf(item(1, now), item(2, now, video = true))
        assertTrue(MediaFolders.acceptsAll("Pictures/", mixed))
        assertFalse(MediaFolders.acceptsAll("Movies/", mixed))
    }
}
