package dev.yuuge7.gallery

import androidx.compose.ui.geometry.Rect
import dev.yuuge7.gallery.data.FileOpWorker
import dev.yuuge7.gallery.data.MotionPhoto
import dev.yuuge7.gallery.data.library.DuplicateFinder
import dev.yuuge7.gallery.data.library.MediaInfoEntity
import dev.yuuge7.gallery.ui.RestoredEditor
import dev.yuuge7.gallery.ui.albums.albumNameError
import dev.yuuge7.gallery.ui.common.MediaActions
import dev.yuuge7.gallery.ui.editor.Adjust
import dev.yuuge7.gallery.ui.editor.CropHandle
import dev.yuuge7.gallery.ui.editor.CropMath
import dev.yuuge7.gallery.ui.editor.EditParams
import dev.yuuge7.gallery.ui.editor.EditorDraft
import dev.yuuge7.gallery.ui.editor.Filter
import dev.yuuge7.gallery.ui.editor.VideoDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class AuditRound8Test {
    @Test
    fun aLockedRatioNarrowerThanTheMinimumDoesNotCrashTheCrop() {
        // 9:16 on a 8:1 panorama: the locked rect is narrower than MIN_SIZE (0.08).
        val ratio = (9f / 16f) / 8f
        val start = CropMath.fit(ratio)
        for (handle in listOf(CropHandle.TopLeft, CropHandle.TopRight, CropHandle.BottomLeft, CropHandle.BottomRight)) {
            for (dx in listOf(-0.5f, -0.01f, 0f, 0.01f, 0.5f)) {
                val r = CropMath.drag(start, handle, dx, 0f, ratio)
                assertTrue(r.left >= -1e-4f && r.top >= -1e-4f && r.right <= 1.0001f && r.bottom <= 1.0001f)
                assertEquals(ratio, r.width / r.height, 1e-3f)
            }
        }
    }

    @Test
    fun cropScalingKeepsTheRatioAndStaysInside() {
        val r = Rect(0.2f, 0.2f, 0.6f, 0.5f)
        val bigger = CropMath.scale(r, 10f)
        assertEquals(r.width / r.height, bigger.width / bigger.height, 1e-4f)
        assertTrue(bigger.left >= 0f && bigger.top >= 0f && bigger.right <= 1.0001f && bigger.bottom <= 1.0001f)
        val smaller = CropMath.scale(r, 0.01f)
        assertTrue(smaller.width >= 0.0799f && smaller.height >= 0.0799f)
    }

    @Test
    fun aTypedExtensionIsNotAddedTwice() {
        assertEquals("trip", MediaActions.withoutExtension("trip.jpg", "jpg"))
        assertEquals("trip", MediaActions.withoutExtension("trip.JPEG", "jpg"))
        assertEquals("trip", MediaActions.withoutExtension("trip.jpg", "jpeg"))
        assertEquals("trip.png", MediaActions.withoutExtension("trip.png", "jpg"))
        assertEquals("v1.2", MediaActions.withoutExtension("v1.2", "mp4"))
        assertEquals("trip", MediaActions.withoutExtension("trip", "jpg"))
        assertEquals("trip.jpg", MediaActions.withoutExtension("trip.jpg", ""))
    }

    @Test
    fun reservedCharactersAreSaidNotDropped() {
        assertNotNull(MediaActions.nameError("a/b:c"))
        assertNotNull(MediaActions.nameError("what?"))
        assertNull(MediaActions.nameError("Trip 2024"))
        // Nothing usable at all keeps the older, plainer message.
        assertEquals("Use letters or numbers", MediaActions.nameError(" ./ "))
    }

    @Test
    fun albumNamesMustDifferFromTheOtherAlbums() {
        assertNull(albumNameError("Trip", emptyList()))
        assertNotNull(albumNameError(" trip ", listOf("Trip", "Home")))
        assertNull(albumNameError("Trip 2", listOf("Trip")))
    }

    private fun info(id: Long, hash: Long) = MediaInfoEntity(id, 0, hash, 10f, null, null, null, null, null, false, null)

    @Test
    fun notDuplicatesHoldThroughAThirdPhoto() {
        val t = LocalDateTime.of(2026, 5, 1, 12, 0)
        // C is a near copy of both A and B; the user said A and B are different photos.
        val items = listOf(item(1, t), item(2, t.plusDays(10)), item(3, t.plusDays(20)))
        val base = 0x0F0F_0F0F_0F0F_0F0FL
        val infos = mapOf(1L to info(1, base), 2L to info(2, base xor 0b11), 3L to info(3, base xor 0b1))
        val before = DuplicateFinder.find(items, infos)
        assertEquals(1, before.size)
        val after = DuplicateFinder.find(items, infos, notDuplicates = setOf(1L to 2L))
        assertTrue(after.none { g -> g.items.any { it.id == 1L } && g.items.any { it.id == 2L } })
        // C still finds one of them.
        assertEquals(1, after.size)
    }

    @Test
    fun editorDraftsSurviveTheirStoredForm() {
        val params = EditParams(
            quarterTurns = 3,
            flip = true,
            crop = Rect(0.1f, 0.2f, 0.7f, 0.9f),
            adjust = mapOf(Adjust.Brightness to 0.25f, Adjust.Contrast to -0.5f),
            filter = Filter.entries.last(),
            filterStrength = 0.4f,
        )
        assertEquals(params, EditParams.decode(params.encode()))
        val draft = EditorDraft(params, "Adjust", 0.75f)
        assertEquals(draft, EditorDraft.decode(draft.encode()))
        assertEquals(EditorDraft(EditParams(), "Crop", null), EditorDraft.decode(EditorDraft(EditParams(), "Crop", null).encode()))
        assertNull(EditorDraft.decode("garbage"))
        assertNull(EditParams.decode("0;0;0,0,2,2;;None;1"))

        val video = VideoDraft(0.1f, 0.8f, mute = true)
        assertEquals(video, VideoDraft.decode(video.encode()))
        assertNull(VideoDraft.decode("0.9,0.1,0"))

        val editor = RestoredEditor(42, video = false, draft = draft.encode())
        assertEquals(editor, RestoredEditor.decode(editor.encode()))
        assertEquals(RestoredEditor(7, true, null), RestoredEditor.decode(RestoredEditor(7, true, null).encode()))
        assertNull(RestoredEditor.decode("photo:-1:"))
        assertNull(RestoredEditor.decode(""))
    }

    @Test
    fun theVideoOfAMotionPhotoIsFoundAcrossChunks() {
        val size = 3 * (1 shl 20) + 123
        val file = ByteArray(size)
        // A "ftyp" box straddling the first chunk boundary.
        val at = (1 shl 20) - 2
        file[at + 3] = 24
        "ftyp".forEachIndexed { i, c -> file[at + 4 + i] = c.code.toByte() }
        val read = { off: Long, len: Int -> file.copyOfRange(off.toInt(), off.toInt() + len) }
        assertEquals(at.toLong(), MotionPhoto.scanFtyp(size.toLong(), 1024, read))
        assertNull(MotionPhoto.scanFtyp(size.toLong(), at + 8L, read))
    }

    @Test
    fun aFailedCopySaysHowFarItGot() {
        assertEquals("Couldn't copy the items", FileOpWorker.failedMessage(move = false, ok = 0, total = 10))
        assertTrue(FileOpWorker.failedMessage(move = true, ok = 4, total = 10).contains("4 of 10"))
        assertFalse(FileOpWorker.failedMessage(move = false, ok = 4, total = 10).contains("moved"))
    }
}
