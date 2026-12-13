package dev.yuuge7.gallery

import android.content.Intent
import dev.yuuge7.gallery.data.NameDates
import dev.yuuge7.gallery.data.library.NotDuplicateEntity
import dev.yuuge7.gallery.data.library.notDuplicatePairs
import dev.yuuge7.gallery.ui.RestoredViewer
import dev.yuuge7.gallery.ui.ViewerMode
import dev.yuuge7.gallery.ui.ViewerSession
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class AuditRound7Test {
    @Test
    fun aUserPrefixDoesNotSkipTheMediaStoreGrantCheck() {
        // Android routes "0@media" to MediaStore all the same.
        assertFalse(senderMayRead("0@media", 0))
        assertFalse(senderMayRead("10@media", 0))
        assertTrue(senderMayRead("0@media", Intent.FLAG_GRANT_READ_URI_PERMISSION))
        // Other providers, with or without a prefix, need the grant as well.
        assertFalse(senderMayRead("0@com.example.files", 0))
        assertFalse(senderMayRead("media.example", 0))
    }

    private fun ms(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int = 0) =
        LocalDateTime.of(y, mo, d, h, mi, s).toInstant(UTC).toEpochMilli()

    @Test
    fun aVideoDatedWithItsFileTimeTakesTheDateInItsName() {
        val copiedSec = ms(2024, 8, 20, 10, 0) / 1000
        val now = ms(2026, 12, 13, 9, 0)
        // MediaStore gave the video its file time as DATE_TAKEN: the name knows better.
        assertEquals(
            ms(2019, 5, 12, 14, 30, 15),
            NameDates.captureTime(copiedSec * 1000, copiedSec, copiedSec, isVideo = true, exifMs = null, "VID_20190512_143015.mp4", UTC, now),
        )
        // Within a second of the file time counts too (MediaStore keeps whole seconds).
        assertEquals(
            ms(2019, 5, 12, 14, 30, 15),
            NameDates.captureTime(copiedSec * 1000 + 400, copiedSec, copiedSec, isVideo = true, exifMs = null, "VID_20190512_143015.mp4", UTC, now),
        )
        // No date in the name: the file time is all there is.
        assertEquals(
            copiedSec * 1000,
            NameDates.captureTime(copiedSec * 1000, copiedSec, copiedSec, isVideo = true, exifMs = null, "clip.mp4", UTC, now),
        )
    }

    @Test
    fun aRealCaptureTimeAlwaysWins() {
        val now = ms(2026, 12, 13, 9, 0)
        val recorded = ms(2019, 5, 12, 14, 30)
        val modifiedSec = ms(2019, 5, 12, 14, 31) / 1000 // a recording ends after it starts
        assertEquals(
            recorded,
            NameDates.captureTime(recorded, modifiedSec, modifiedSec, isVideo = true, exifMs = null, "VID_20200101_000000.mp4", UTC, now),
        )
        // A photo's DATE_TAKEN comes from its EXIF: kept even when it equals the file time.
        assertEquals(
            modifiedSec * 1000,
            NameDates.captureTime(modifiedSec * 1000, modifiedSec, modifiedSec, isVideo = false, exifMs = null, "IMG_20200101_000000.jpg", UTC, now),
        )
    }

    @Test
    fun undatedItemsFallBackFromExifToNameToFileTime() {
        val now = ms(2026, 12, 13, 9, 0)
        val modifiedSec = ms(2024, 8, 20, 10, 0) / 1000
        val exif = ms(2018, 3, 1, 8, 0)
        assertEquals(exif, NameDates.captureTime(0, modifiedSec, 0, isVideo = false, exifMs = exif, "IMG_20190512_143015.jpg", UTC, now))
        assertEquals(ms(2019, 5, 12, 14, 30, 15), NameDates.captureTime(0, modifiedSec, 0, isVideo = false, exifMs = 0, "IMG_20190512_143015.jpg", UTC, now))
        assertEquals(modifiedSec * 1000, NameDates.captureTime(0, modifiedSec, 0, isVideo = false, exifMs = null, "photo.jpg", UTC, now))
        assertEquals(123_000L, NameDates.captureTime(0, 0, 123, isVideo = true, exifMs = null, "clip.mp4", UTC, now))
    }

    @Test
    fun notDuplicatePairsAreEveryPairSmallerIdFirst() {
        assertEquals(
            listOf(NotDuplicateEntity(1, 3), NotDuplicateEntity(1, 7), NotDuplicateEntity(3, 7)),
            notDuplicatePairs(listOf(7, 3, 1, 3)),
        )
        assertTrue(notDuplicatePairs(listOf(5)).isEmpty())
    }

    @Test
    fun anOpenViewerSurvivesItsSavedForm() {
        val photo = item(42, LocalDateTime.of(2026, 1, 1, 0, 0))
        fun session(mode: ViewerMode) = ViewerSession(flowOf(listOf(photo)), listOf(photo), photo.id, mode)

        val normal = RestoredViewer.of(session(ViewerMode.Normal), currentId = 43)!!
        assertEquals(RestoredViewer(43, trash = false), normal)
        assertEquals(normal, RestoredViewer.decode(normal.encode()))
        val trash = RestoredViewer.of(session(ViewerMode.Trash), currentId = null)!!
        assertEquals(RestoredViewer(42, trash = true), trash)
        assertEquals(trash, RestoredViewer.decode(trash.encode()))

        // A file another app opened isn't in the library: nothing to reopen.
        assertNull(RestoredViewer.of(session(ViewerMode.External), currentId = 42))
        assertNull(RestoredViewer.decode(""))
        assertNull(RestoredViewer.decode(null))
        assertNull(RestoredViewer.decode("photo:x"))
        assertNull(RestoredViewer.decode("story:5"))
    }
}
