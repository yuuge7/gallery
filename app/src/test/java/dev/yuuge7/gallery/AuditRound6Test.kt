package dev.yuuge7.gallery

import android.content.Intent
import dev.yuuge7.gallery.data.Album
import dev.yuuge7.gallery.data.MediaFolders
import dev.yuuge7.gallery.data.MediaSource
import dev.yuuge7.gallery.ui.people.personNameError
import dev.yuuge7.gallery.widget.WidgetConfig
import dev.yuuge7.gallery.widget.WidgetKind
import dev.yuuge7.gallery.widget.WidgetShape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class AuditRound6Test {
    @Test
    fun widgetConfigsSurviveTheirStoredForm() {
        val configs = listOf(
            WidgetConfig(WidgetKind.Memories),
            WidgetConfig(WidgetKind.Memories, WidgetShape.Flower),
            WidgetConfig(WidgetKind.People, WidgetShape.Circle, people = listOf(1, 2)),
            WidgetConfig(WidgetKind.People, WidgetShape.Arch, people = listOf(3), photos = listOf(10, 11, 12)),
            WidgetConfig(WidgetKind.Album, source = MediaSource.UserAlbum(7, "Trip: 2024 | best")),
            WidgetConfig(WidgetKind.Album, source = MediaSource.Folder(42, "Camera", "DCIM/Camera/")),
            WidgetConfig(WidgetKind.Album, source = MediaSource.Favorites),
        )
        for (config in configs) assertEquals(config, WidgetConfig.decode(config.encode()))
    }

    @Test
    fun olderAndBrokenWidgetConfigsDecodeSafely() {
        // Saved before photos could be picked: no ";" part.
        assertEquals(WidgetConfig(WidgetKind.People, WidgetShape.Rounded, people = listOf(1, 2)), WidgetConfig.decode("People|Rounded|1,2"))
        // A shape from a later version falls back to the default frame.
        assertEquals(WidgetShape.Rounded, WidgetConfig.decode("Memories|Hexagon|")?.shape)
        assertNull(WidgetConfig.decode("Clock|Rounded|"))
        assertNull(WidgetConfig.decode(""))
        // An album widget whose source can't be read has none (the widget then asks to be set up).
        assertNull(WidgetConfig.decode("Album|Rounded|garbage")!!.source)
    }

    @Test
    fun mediaStoreLinksNeedTheSendersGrant() {
        assertFalse(senderMayRead("media", 0))
        assertTrue(senderMayRead("media", Intent.FLAG_GRANT_READ_URI_PERMISSION))
        // Other providers too: one that trusts Gallery itself would otherwise show its files to any sender.
        assertFalse(senderMayRead("com.example.files", 0))
        assertTrue(senderMayRead("com.example.files", Intent.FLAG_GRANT_READ_URI_PERMISSION))
        assertFalse(senderMayRead(null, 0))
    }

    @Test
    fun foldersWithTheSameNameSayWhereTheyAre() {
        val cover = item(1, LocalDateTime.of(2026, 1, 1, 0, 0))
        fun album(id: Long, name: String, path: String) = Album(id, name, path, 1, cover)
        val albums = listOf(
            album(1, "Trip", "Pictures/Trip/"),
            album(2, "trip", "Movies/trip/"),
            album(3, "Camera", "DCIM/Camera/"),
        )
        assertEquals(setOf("Trip", "trip"), MediaFolders.sharedNames(albums))
        assertEquals("Pictures", MediaFolders.parentName("Pictures/Trip/"))
        assertEquals("DCIM/Camera", MediaFolders.parentName("DCIM/Camera/Raw/"))
        assertEquals("Internal storage", MediaFolders.parentName("Pictures/"))
        assertEquals("Internal storage", MediaFolders.parentName(""))
    }

    @Test
    fun personNamesHaveALimit() {
        assertNull(personNameError("Anna"))
        assertNull(personNameError("  " + "A".repeat(50) + "  "))
        assertNotNull(personNameError("A".repeat(51)))
    }
}
