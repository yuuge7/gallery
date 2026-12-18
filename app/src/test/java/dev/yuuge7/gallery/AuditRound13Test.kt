package dev.yuuge7.gallery

import dev.yuuge7.gallery.data.ArchiveNames
import dev.yuuge7.gallery.data.faces.PersonRow
import dev.yuuge7.gallery.data.library.DuplicateFinder
import dev.yuuge7.gallery.data.library.MediaInfoEntity
import dev.yuuge7.gallery.ui.albums.MAX_ALBUM_NAME
import dev.yuuge7.gallery.ui.albums.albumNameError
import dev.yuuge7.gallery.ui.common.isBlankName
import dev.yuuge7.gallery.ui.common.nameLength
import dev.yuuge7.gallery.ui.people.mergeText
import dev.yuuge7.gallery.ui.people.personNameError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class AuditRound13Test {
    private fun person(name: String?, count: Int) =
        PersonRow(2, name, hidden = false, photoCount = count, coverMediaId = null, left = null, top = null, right = null, bottom = null)

    @Test
    fun combiningSaysWhichNameIsKept() {
        assertEquals("3 photos will be added to this person. This can't be undone.", mergeText(person(null, 3), "Anna"))
        assertEquals(
            "1 photo will be added to this person. This person will be called \"Bea\". This can't be undone.",
            mergeText(person("Bea", 1), null),
        )
        val both = mergeText(person("Bea", 2), "Anna")
        assertTrue(both, "\"Bea\" will be dropped" in both && "stays \"Anna\"" in both)
    }

    @Test
    fun invisibleNamesAreBlankAndEmojiCountOnce() {
        assertTrue("\u200B".isBlankName())
        assertTrue(" \u200D\u2060 ".isBlankName())
        assertFalse("A\u200B".isBlankName())
        assertEquals(1, "\uD83C\uDF89".nameLength())
        val party = "\uD83C\uDF89"
        assertNull(albumNameError(party.repeat(MAX_ALBUM_NAME)))
        assertNotNull(albumNameError(party.repeat(MAX_ALBUM_NAME + 1)))
        assertNull(personNameError(party.repeat(50)))
    }

    @Test
    fun aRenamedZipEntryStaysWithinTheFileNameLimit() {
        val long = "é".repeat(125) + "a.jpg" // 255 bytes in UTF-8
        val names = ArchiveNames.unique(listOf(long, long, long))
        assertEquals(3, names.map { it.lowercase() }.toSet().size)
        names.forEach { assertTrue(it, it.toByteArray().size <= 255 && it.endsWith(".jpg")) }
        assertTrue(names[1].endsWith(" (2).jpg"))
        // Never cut inside a character.
        assertFalse(names.any { '\uFFFD' in String(it.toByteArray()) })
    }

    @Test
    fun aLongBurstStillFormsOneGroup() {
        // 3,000 frames in one minute (a timelapse): each is compared with its next neighbours only,
        // and they still end up in one group through each other.
        val t = LocalDateTime.of(2024, 5, 1, 9, 0)
        val items = (1L..3_000L).map { item(it, t.plusNanos(it * 10_000_000)) }
        val hash = 0x0F0F_3C3C_5A5A_6969L
        val infos = items.associate { it.id to MediaInfoEntity(it.id, it.dateModified, hash, 10f, null, null, null, null, null, false, null) }
        val groups = DuplicateFinder.find(items, infos)
        assertEquals(1, groups.size)
        assertEquals(3_000, groups.single().items.size)
    }
}
