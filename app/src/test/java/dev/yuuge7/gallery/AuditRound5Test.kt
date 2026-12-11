package dev.yuuge7.gallery

import dev.yuuge7.gallery.data.FileNames
import dev.yuuge7.gallery.data.FileOpWorker
import dev.yuuge7.gallery.data.GoneIds
import dev.yuuge7.gallery.data.MediaFolders
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuditRound5Test {
    @Test
    fun sameFolderIgnoresCaseAndSlashes() {
        assertTrue(MediaFolders.sameFolder("Download/", "Download/"))
        assertTrue(MediaFolders.sameFolder("download", "Download/"))
        assertTrue(MediaFolders.sameFolder("Pictures/Trips/", "/pictures/trips"))
        assertFalse(MediaFolders.sameFolder("Pictures/Trips/", "Pictures/"))
        assertFalse(MediaFolders.sameFolder("Pictures/Trips/", "Pictures/Trips 2/"))
    }

    @Test
    fun editingAnEditedCopyDoesNotStackSuffixes() {
        assertEquals("IMG_1_edited", FileNames.editedBaseName("IMG_1"))
        assertEquals("IMG_1_edited", FileNames.editedBaseName("IMG_1_edited"))
        assertEquals("IMG_1_edited", FileNames.editedBaseName("IMG_1_edited (2)"))
        // Only a suffix counts: "_edited" in the middle of a name is part of the name.
        assertEquals("my_edited_trip_edited", FileNames.editedBaseName("my_edited_trip"))
        // A name that is nothing but the suffix keeps it rather than becoming empty.
        assertEquals("_edited_edited", FileNames.editedBaseName("_edited"))
    }

    @Test
    fun goneIdsKeepsTheIndexWheneverInDoubt() = runBlocking {
        val readable = { true }
        val notReadable = { false }
        // Nothing missing: the trash isn't even read.
        assertEquals(emptyList<Long>(), GoneIds.find(listOf(1L, 2L), setOf(1L, 2L), { error("not needed") }, readable))
        // Missing and not in the trash: gone. In the trash: kept, so a restore finds its faces again.
        assertEquals(listOf(3L), GoneIds.find(listOf(1L, 2L, 3L), setOf(1L), { setOf(2L) }, readable))
        // The trash couldn't be read: nothing is gone.
        assertEquals(emptyList<Long>(), GoneIds.find(listOf(1L, 2L), setOf(1L), { null }, readable))
        // An empty library while storage isn't mounted or access was lost: nothing is gone.
        assertEquals(emptyList<Long>(), GoneIds.find(listOf(1L, 2L), emptySet(), { emptySet() }, notReadable))
        // An empty library with full access: everything really was deleted.
        assertEquals(listOf(1L, 2L), GoneIds.find(listOf(1L, 2L), emptySet(), { emptySet() }, readable))
    }

    @Test
    fun fileOpDoneLogRoundTrips() {
        val text = FileOpWorker.DoneLog.line(10, true, null) +
            FileOpWorker.DoneLog.line(11, false, null) +
            FileOpWorker.DoneLog.line(12, true, 99) +
            "garbage\n"
        assertEquals(
            listOf(
                FileOpWorker.Done(10, true, null),
                FileOpWorker.Done(11, false, null),
                FileOpWorker.Done(12, true, 99),
            ),
            FileOpWorker.DoneLog.decode(text),
        )
    }
}
