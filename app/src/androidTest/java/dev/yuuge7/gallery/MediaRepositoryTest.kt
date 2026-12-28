package dev.yuuge7.gallery

import android.app.Notification
import android.app.NotificationManager
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import dev.yuuge7.gallery.data.ArchiveWorker
import dev.yuuge7.gallery.data.FileOpWorker
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.data.NameDates
import dev.yuuge7.gallery.data.decodeBitmap
import dev.yuuge7.gallery.ui.editor.EditOps
import dev.yuuge7.gallery.ui.editor.EditParams
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.ZoneId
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

    /**
     * A move into Download/ is a copy plus a delete, which Gallery refuses without location access
     * (the copy would lose the photo's place). Revoking it would end this process, so only the
     * granted case can be tested here.
     */
    @Before
    fun grantLocation() {
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, android.Manifest.permission.ACCESS_MEDIA_LOCATION)
    }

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

    /** A GIF from [taken]: no EXIF, so the library dates it by its modified time, as it does many videos. */
    private fun gif(): MediaItem {
        val name = "$tag.gif"
        val values = ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME, name)
            put(MediaColumns.MIME_TYPE, "image/gif")
            put(MediaColumns.RELATIVE_PATH, "Pictures/$tag/")
        }
        val uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)!!
        val onePixel = android.util.Base64.decode("R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7", 0)
        resolver.openOutputStream(uri)!!.use { it.write(onePixel) }
        return read(ContentUris.parseId(uri))!!.copy(dateTaken = taken)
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
    fun copyOfAFileWithoutACaptureTimeKeepsItsDate() = runBlocking {
        val original = gif()
        assertEquals(1, repo.copyTo(listOf(original), "Pictures/$tag-copy/"))
        val copy = query("${MediaColumns.RELATIVE_PATH} = ?", arrayOf("Pictures/$tag-copy/")).single()
        assertEquals(taken / 1000, copy.dateModified)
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

    /** A PNG or WebP with no EXIF: the library dates it by its name. */
    private fun undated(name: String, mime: String, format: Bitmap.CompressFormat, color: Int = Color.RED): MediaItem {
        val values = ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME, name)
            put(MediaColumns.MIME_TYPE, mime)
            put(MediaColumns.RELATIVE_PATH, "Pictures/$tag/")
            put(MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)!!
        resolver.openOutputStream(uri)!!.use {
            Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(format, 90, it)
        }
        resolver.update(uri, ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }, null, null)
        return read(ContentUris.parseId(uri))!!
    }

    @Test
    fun renameKeepsADateOnlyTheNameCarried() = runBlocking {
        val name = "$tag IMG_20200102_030405"
        val inName = NameDates.parse(name, ZoneId.systemDefault())!!
        for ((extension, mime, format) in listOf(
            Triple("png", "image/png", Bitmap.CompressFormat.PNG),
            Triple("jpg", "image/jpeg", Bitmap.CompressFormat.JPEG),
        )) {
            val source = undated("$name.$extension", mime, format)
            assertEquals(0L, source.dateTaken)
            repo.rename(source.copy(dateTaken = inName), "$tag sunset")
            withTimeout(10_000) { while (read(source.id)!!.dateTaken != inName) delay(50) }
        }
    }

    @Test
    fun editedSeeThroughImageIsSavedAsPng() = runBlocking {
        @Suppress("DEPRECATION")
        val clear = undated("$tag-clear.webp", "image/webp", Bitmap.CompressFormat.WEBP, Color.TRANSPARENT)
        val params = EditParams(quarterTurns = 1)
        val edited = EditOps.render(decodeBitmap(context, clear.uri, 64), params)
        val copy = read(ContentUris.parseId(repo.saveEdited(clear, edited)!!))!!
        assertEquals("image/png", copy.mimeType)
        assertEquals(0, Color.alpha(decodeBitmap(context, copy.uri, 64).getPixel(0, 0)))

        @Suppress("DEPRECATION")
        val solid = undated("$tag-solid.webp", "image/webp", Bitmap.CompressFormat.WEBP)
        val opaque = EditOps.render(decodeBitmap(context, solid.uri, 64), params)
        assertEquals("image/jpeg", read(ContentUris.parseId(repo.saveEdited(solid, opaque)!!))!!.mimeType)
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
        // Editing the copy again: same base name (MediaStore numbers it), no "_edited_edited".
        val again = read(ContentUris.parseId(repo.saveEdited(copy, edited)!!))!!
        assertEquals("$tag" + "_edited (1).jpg", again.displayName)
        // The library lists it without a restart.
        assertNotNull(withTimeout(10_000) { repo.media.first { list -> list.orEmpty().any { it.id == copy.id } } })
    }

    @Test
    fun zipHoldsEveryItemUnderAUniqueName() = runBlocking {
        val a = photo(folder = "Pictures/$tag/", name = "$tag.jpg")
        val b = photo(folder = "Pictures/$tag-2/", name = "$tag.jpg")
        // The worker takes the items from the library list: wait until it has both.
        repo.refresh()
        withTimeout(20_000) { repo.media.first { list -> list != null && list.any { it.id == a.id } && list.any { it.id == b.id } } }

        val ids = File(context.cacheDir, "$tag-ids.txt").apply { writeText("${a.id}\n${b.id}\n${Long.MAX_VALUE}") }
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
            // The third one is gone from the library: chosen, so it counts as left out.
            assertEquals(3, result.outputData.getInt(ArchiveWorker.KEY_COUNT, -1))
            val names = ZipFile(zip).use { z -> z.entries().toList().map { it.name } }
            assertEquals(setOf("$tag.jpg", "$tag (2).jpg"), names.toSet())
            assertTrue("the list of ids is removed", !ids.exists())
        } finally {
            zip.delete()
            ids.delete()
        }
    }

    @Test
    fun moveIntoTheFolderItIsInLeavesItAlone() = runBlocking {
        val source = photo()
        // Into Download/ a move is a copy plus a delete: once there, moving it there again must not
        // copy it once more (that renamed it "name (1)" and gave it a new id).
        val inDownload = read(repo.moveTo(listOf(source), "Download/").newIds[source.id]!!)!!
        val again = repo.moveTo(listOf(inDownload), "Download/")
        assertEquals(1, again.count)
        assertTrue("left in place", again.newIds.isEmpty())
        assertEquals(inDownload.displayName, read(inDownload.id)!!.displayName)
    }

    @Test
    fun zipThatFailsWhileTheAppIsAwaySaysSoInANotification() = runBlocking {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        }
        val ids = File(context.cacheDir, "$tag-ids.txt").apply { writeText("${Long.MAX_VALUE}") }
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
        val manager = context.getSystemService(NotificationManager::class.java)
        fun mine() = manager.activeNotifications.filter { it.notification.extras.getString(Notification.EXTRA_TEXT) == zip.name }
        try {
            assertFalse((context.applicationContext as GalleryApp).onScreen)
            assertTrue(worker.doWork() is ListenableWorker.Result.Failure)
            withTimeout(5_000) { while (mine().isEmpty()) delay(50) }
            assertEquals("Nothing to archive", mine().single().notification.extras.getString(Notification.EXTRA_TITLE))
        } finally {
            mine().forEach { manager.cancel(it.id) }
            ids.delete()
        }
    }

    @Test
    fun fileOpWorkerCopiesWhatIsLeftAndCountsWhatWasDone() = runBlocking {
        val a = photo(name = "$tag-a.jpg")
        val b = photo(name = "$tag-b.jpg")
        repo.refresh()
        withTimeout(20_000) { repo.media.first { list -> list != null && list.any { it.id == a.id } && list.any { it.id == b.id } } }

        // A run the system stopped after copying a: started again, it copies only b.
        val ids = File(context.cacheDir, "$tag-ids.txt").apply { writeText("${a.id}\n${b.id}") }
        val done = FileOpWorker.doneFile(ids).apply { writeText(FileOpWorker.DoneLog.line(a.id, true, null)) }
        val worker = TestListenableWorkerBuilder<FileOpWorker>(context.applicationContext)
            .setInputData(
                workDataOf(
                    FileOpWorker.KEY_TARGET to "Pictures/$tag-copy/",
                    FileOpWorker.KEY_MOVE to false,
                    FileOpWorker.KEY_IDS to ids.path,
                )
            )
            .build()
        val result = worker.doWork()
        try {
            assertTrue("$result ${result.outputData}", result is ListenableWorker.Result.Success)
            assertEquals(2, result.outputData.getInt(FileOpWorker.KEY_OK, -1))
            assertEquals(2, result.outputData.getInt(FileOpWorker.KEY_COUNT, -1))
            val copies = query("${MediaColumns.RELATIVE_PATH} = ?", arrayOf("Pictures/$tag-copy/"))
            assertEquals(listOf("$tag-b.jpg"), copies.map { it.displayName })
            assertFalse("the list of ids is removed", ids.exists())
            assertFalse("the done list is removed", done.exists())
        } finally {
            ids.delete()
            done.delete()
        }
    }

    @Test
    fun fileOpWorkerDoesNotCopyTwiceAfterDyingBetweenCopyAndRecord() = runBlocking {
        val a = photo(name = "$tag-a.jpg")
        val b = photo(name = "$tag-b.jpg")
        val c = photo(name = "$tag-c.jpg")
        repo.refresh()
        withTimeout(20_000) { repo.media.first { list -> list != null && listOf(a, b, c).all { p -> list.any { it.id == p.id } } } }
        val target = "Pictures/$tag-copy/"

        // Killed after a's copy was published but before it was written down as done...
        var aCopy: Uri? = null
        assertEquals(1, repo.copyTo(listOf(a), target, onStarted = { _, uri -> aCopy = uri }))
        // ...and a run killed while b's copy was still being written (a pending row).
        val bPartial = resolver.insert(
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            ContentValues().apply {
                put(MediaColumns.DISPLAY_NAME, "$tag-b.jpg")
                put(MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaColumns.RELATIVE_PATH, target)
                put(MediaColumns.IS_PENDING, 1)
            },
        )!!
        val ids = File(context.cacheDir, "$tag-ids.txt").apply { writeText("${a.id}\n${b.id}\n${c.id}") }
        val done = FileOpWorker.doneFile(ids).apply {
            writeText(FileOpWorker.DoneLog.start(a.id, aCopy.toString()) + FileOpWorker.DoneLog.start(b.id, bPartial.toString()))
        }
        val worker = TestListenableWorkerBuilder<FileOpWorker>(context.applicationContext)
            .setInputData(
                workDataOf(
                    FileOpWorker.KEY_TARGET to target,
                    FileOpWorker.KEY_MOVE to false,
                    FileOpWorker.KEY_IDS to ids.path,
                )
            )
            .build()
        val result = worker.doWork()
        try {
            assertTrue("$result ${result.outputData}", result is ListenableWorker.Result.Success)
            assertEquals(3, result.outputData.getInt(FileOpWorker.KEY_OK, -1))
            val copies = query("${MediaColumns.RELATIVE_PATH} = ?", arrayOf(target))
            // No "a (1).jpg" (copied twice) and no "b (1).jpg" (the partial row left behind).
            assertEquals(setOf("$tag-a.jpg", "$tag-b.jpg", "$tag-c.jpg"), copies.map { it.displayName }.toSet())
            assertEquals(3, copies.size)
        } finally {
            ids.delete()
            done.delete()
            runCatching { resolver.delete(bPartial, null, null) }
        }
    }

    @Test
    fun otherAppsMayOpenContentLinksButNotFilePaths() {
        val source = photo()
        val granted = Intent(Intent.ACTION_VIEW, source.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val viewed = externalItem(context, granted)
        assertNotNull(viewed)
        assertEquals(source.displayName, viewed!!.displayName)
        // A MediaStore link without the sender's read grant: the sender may not be allowed to see it.
        assertNull(externalItem(context, Intent(Intent.ACTION_VIEW, source.uri)))

        // A file Gallery can read but the sender maybe can't: its own database, or any photo.
        val database = context.getDatabasePath("search.db")
        assertNull(externalItem(context, Intent(Intent.ACTION_VIEW, Uri.fromFile(database))))
        val image = File(context.cacheDir, "$tag.jpg").apply {
            outputStream().use {
                Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it)
            }
        }
        try {
            assertNull(externalItem(context, Intent(Intent.ACTION_VIEW, Uri.fromFile(image))))
        } finally {
            image.delete()
        }
    }

    @Test
    fun aPhotoMissingFromTheLibraryListIsOnlyGoneWhenMediaStoreHasNoRowForIt() = runBlocking {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        // Granting never ends the process (only revoking does): full access, so the check runs.
        automation.grantRuntimePermission(context.packageName, android.Manifest.permission.READ_MEDIA_IMAGES)
        automation.grantRuntimePermission(context.packageName, android.Manifest.permission.READ_MEDIA_VIDEO)
        val kept = photo()
        val trashed = photo(name = "$tag-trashed.jpg")
        resolver.update(trashed.uri, ContentValues().apply { put(MediaColumns.IS_TRASHED, 1) }, null, null)
        try {
            val neverExisted = Long.MAX_VALUE - 1
            // Neither is in the (stale, empty) list read before: one is live now, one in the trash.
            assertEquals(listOf(neverExisted), repo.goneIds(listOf(kept.id, trashed.id, neverExisted), emptyList()))
        } finally {
            // Out of the trash again, so cleanUp (which doesn't see trashed rows) removes it.
            val args = android.os.Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE) }
            resolver.update(trashed.uri, ContentValues().apply { put(MediaColumns.IS_TRASHED, 0) }, args)
        }
    }
}
