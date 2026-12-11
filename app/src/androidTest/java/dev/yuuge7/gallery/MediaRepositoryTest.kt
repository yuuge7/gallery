package dev.yuuge7.gallery

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import dev.yuuge7.gallery.data.ArchiveWorker
import dev.yuuge7.gallery.data.MediaItem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipFile

/**
 * Moves, copies, edits and zips real files through MediaStore on a device or emulator. Every file
 * is made by the test (so the app owns it and no confirmation dialog is needed), lives in folders
 * named "ztest-…" and is deleted afterwards.
 */
@RunWith(AndroidJUnit4::class)
class MediaRepositoryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver: ContentResolver = context.contentResolver
    private val container = (context.applicationContext as GalleryApp).container
    private val repo = container.media
    private val tag = "ztest-${System.nanoTime()}"

    /** 2020-01-02 03:04:05 UTC, as written into each test photo's EXIF. */
    private val taken = 1_577_934_245_000L

    @After
    fun cleanUp() {
        val files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        resolver.delete(files, "${MediaColumns.RELATIVE_PATH} LIKE ?", arrayOf("%$tag%"))
        resolver.delete(files, "${MediaColumns.DISPLAY_NAME} LIKE ? AND ${MediaStore.Files.FileColumns.MEDIA_TYPE} != 0", arrayOf("$tag%"))
        // The folders the test made stay behind as empty directories: remove them too.
        @Suppress("DEPRECATION")
        val pictures = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_PICTURES)
        pictures.listFiles { f -> f.isDirectory && f.name.startsWith(tag) }?.forEach { it.delete() }
    }

    private fun photo(folder: String = "Pictures/$tag/", name: String = "$tag.jpg"): MediaItem {
        val values = ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME, name)
            put(MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaColumns.RELATIVE_PATH, folder)
            put(MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)!!
        resolver.openOutputStream(uri)!!.use {
            Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
                .compress(Bitmap.CompressFormat.JPEG, 90, it)
        }
        resolver.openFileDescriptor(uri, "rw")!!.use {
            ExifInterface(it.fileDescriptor).apply {
                setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2020:01:02 03:04:05")
                setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, "+00:00")
                saveAttributes()
            }
        }
        resolver.update(uri, ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }, null, null)
        return read(ContentUris.parseId(uri))!!
    }

    private fun read(id: Long): MediaItem? = query("${MediaColumns._ID} = ?", arrayOf(id.toString())).singleOrNull()

    private fun query(selection: String, args: Array<String>): List<MediaItem> {
        val columns = arrayOf(
            MediaColumns._ID, MediaColumns.DISPLAY_NAME, MediaColumns.MIME_TYPE, MediaColumns.DATE_TAKEN,
            MediaColumns.DATE_MODIFIED, MediaColumns.SIZE, MediaColumns.RELATIVE_PATH, MediaColumns.BUCKET_ID,
        )
        val uri: Uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        return resolver.query(uri, columns, selection, args, null)!!.use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        MediaItem(
                            id = c.getLong(0), displayName = c.getString(1), mimeType = c.getString(2),
                            dateTaken = c.getLong(3), dateAdded = 0, dateModified = c.getLong(4), size = c.getLong(5),
                            width = 64, height = 48, orientation = 0, durationMs = 0, bucketId = c.getLong(7),
                            bucketName = "", relativePath = c.getString(6), isFavorite = false, isVideo = false,
                        )
                    )
                }
            }
        }
    }

    @Test
    fun copyKeepsTheCaptureTime() = runBlocking {
        val source = photo()
        assertEquals(taken, source.dateTaken)
        assertEquals(1, repo.copyTo(listOf(source), "Pictures/$tag-copy/"))
        val copy = query("${MediaColumns.RELATIVE_PATH} = ?", arrayOf("Pictures/$tag-copy/")).single()
        assertEquals(taken, copy.dateTaken)
        assertNotNull("the original stays", read(source.id))
    }

    @Test
    fun moveBetweenFoldersKeepsTheItem() = runBlocking {
        val source = photo()
        val result = repo.moveTo(listOf(source), "Pictures/$tag-moved/")
        assertEquals(1, result.count)
        assertTrue("moved in place, not copied", result.newIds.isEmpty())
        assertEquals("Pictures/$tag-moved/", read(source.id)!!.relativePath)
    }

    @Test
    fun moveIntoDownloadIsACopyAndADelete() = runBlocking {
        val source = photo()
        val result = repo.moveTo(listOf(source), "Download/")
        assertEquals(1, result.count)
        val newId = result.newIds[source.id]!!
        val moved = read(newId)!!
        assertEquals("Download/", moved.relativePath)
        assertEquals(taken, moved.dateTaken)
        assertNull("the original is gone", read(source.id))
    }

    @Test
    fun renameKeepsTheExtensionAndAvoidsTakenNames() = runBlocking {
        val first = photo(name = "$tag-a.jpg")
        val second = photo(name = "$tag-b.jpg")
        assertEquals("$tag-c.jpg", repo.rename(first, "$tag-c"))
        assertEquals("$tag-c (1).jpg", repo.rename(second, "$tag-c"))
    }

    @Test
    fun editedCopyGoesNextToTheOriginalWithItsCaptureTime() = runBlocking {
        val source = photo()
        val edited = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val uri = repo.saveEdited(source, edited)!!
        val copy = read(ContentUris.parseId(uri))!!
        assertEquals("$tag" + "_edited.jpg", copy.displayName)
        assertEquals(source.relativePath, copy.relativePath)
        assertEquals(taken, copy.dateTaken)
    }

    @Test
    fun zipHoldsEveryItemUnderAUniqueName() = runBlocking {
        val a = photo(folder = "Pictures/$tag/", name = "$tag.jpg")
        val b = photo(folder = "Pictures/$tag-2/", name = "$tag.jpg")
        // The worker takes the items from the library list: wait until it has both.
        repo.refresh()
        withTimeout(20_000) { repo.media.first { list -> list != null && list.any { it.id == a.id } && list.any { it.id == b.id } } }

        val ids = File(context.cacheDir, "$tag-ids.txt").apply { writeText("${a.id}\n${b.id}") }
        val zip = File(context.cacheDir, "$tag.zip")
        val worker = TestListenableWorkerBuilder<ArchiveWorker>(context.applicationContext)
            .setInputData(
                workDataOf(
                    ArchiveWorker.KEY_TARGET to Uri.fromFile(zip).toString(),
                    ArchiveWorker.KEY_IDS to ids.path,
                    ArchiveWorker.KEY_NAME to zip.name,
                )
            )
            .build()
        val result = worker.doWork()
        try {
            assertTrue("$result ${result.outputData}", result is ListenableWorker.Result.Success)
            assertEquals(2, result.outputData.getInt(ArchiveWorker.KEY_WRITTEN, -1))
            val names = ZipFile(zip).use { z -> z.entries().toList().map { it.name } }
            assertEquals(setOf("$tag.jpg", "$tag (2).jpg"), names.toSet())
            assertTrue("the list of ids is removed", !ids.exists())
        } finally {
            zip.delete()
            ids.delete()
        }
    }
}
