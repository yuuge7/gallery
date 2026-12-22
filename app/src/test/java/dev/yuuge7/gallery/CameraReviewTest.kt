package dev.yuuge7.gallery

import android.provider.MediaStore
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

/** The camera's thumbnail button (REVIEW intents). */
class CameraReviewTest {
    private fun id(action: String?, authority: String? = "media", last: String? = "42", scheme: String? = "content") =
        reviewMediaId(action, scheme, authority, last)

    @Test
    fun cameraReviewOfALibraryPhotoOpensTheLibrary() {
        assertEquals(42L, id(MediaStore.ACTION_REVIEW))
        assertEquals(42L, id("com.android.camera.action.REVIEW"))
    }

    @Test
    fun onlyNonSecureReviewOfSameUserMediaStoreLinksOpenTheLibrary() {
        // The lock screen never gets the library: the read-only single viewer shows that shot.
        assertNull(id(MediaStore.ACTION_REVIEW_SECURE))
        assertNull(id("android.intent.action.VIEW"))
        assertNull(id(null))
        // Another user's photos, another provider, a file path.
        assertNull(id(MediaStore.ACTION_REVIEW, authority = "10@media"))
        assertNull(id(MediaStore.ACTION_REVIEW, authority = "com.example.files"))
        assertNull(id(MediaStore.ACTION_REVIEW, scheme = "file"))
        // Not a row id.
        assertNull(id(MediaStore.ACTION_REVIEW, last = "media"))
        assertNull(id(MediaStore.ACTION_REVIEW, last = "0"))
        assertNull(id(MediaStore.ACTION_REVIEW, last = null))
    }

    @Test
    fun lockScreenShowsOnlyRecentShots() {
        val now = 1_800_000_000_000L
        val hour = 60 * 60 * 1000L
        assertTrue(addedInWindow(now - 5_000, now, hour))
        assertTrue(addedInWindow(now - hour, now, hour))
        assertFalse(addedInWindow(now - hour - 1, now, hour))
        assertFalse(addedInWindow(0, now, hour))
        // A clock that ran ahead a little is fine; a date far in the future is not.
        assertTrue(addedInWindow(now + 30_000, now, hour))
        assertFalse(addedInWindow(now + 2 * hour, now, hour))
    }

    @Test
    fun lockScreenViewerIsNeverRestoredIntoTheLibrary() {
        val photo = item(7, LocalDateTime.of(2026, 12, 22, 13, 0))
        val session = ViewerSession(flowOf(listOf(photo)), listOf(photo), photo.id, ViewerMode.Locked)
        assertNull(RestoredViewer.of(session, photo.id))
    }
}
