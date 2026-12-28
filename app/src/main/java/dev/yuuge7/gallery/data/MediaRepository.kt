package dev.yuuge7.gallery.data

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.database.ContentObserver
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.provider.MediaStore.Files.FileColumns
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import dev.yuuge7.gallery.ui.MediaAccess
import dev.yuuge7.gallery.ui.mediaAccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.ZoneId

class MediaRepository(private val context: Context, scope: CoroutineScope) {
    private val resolver: ContentResolver = context.contentResolver
    private val refreshSignal = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /**
     * Library changes. A quiet change is answered after [DEBOUNCE_MS]; during a burst (an import,
     * a copy of thousands of files) the library is re-read at most once per [BURST_MS], not after
     * every file: each re-read walks the whole library.
     */
    private fun changes(): Flow<Unit> =
        merge(observe(MediaStore.AUTHORITY_URI), refreshSignal)
            .onStart { emit(Unit) }
            .debounce(DEBOUNCE_MS)
            .throttleLatest(BURST_MS)

    /**
     * Every non-trashed photo and video, newest first. Null until the first load finishes.
     * Photos MediaStore keeps undated (see [readCaptureTimes]) are shown at once with their file
     * time, then moved to their capture time as soon as it has been read from the file.
     */
    val media: StateFlow<List<MediaItem>?> = changes()
        .transformLatest {
            val undated = ArrayList<MediaItem>()
            val list = load(trashed = false, undated) ?: return@transformLatest
            emit(list)
            if (undated.isNotEmpty()) readCaptureTimes(list, undated)?.let { emit(it) }
        }
        .flowOn(Dispatchers.IO)
        .stateIn(scope, SharingStarted.Eagerly, null)

    /** Capture times read from files MediaStore has no DATE_TAKEN for, by id. */
    private class ExifDate(val dateModified: Long, val epochMs: Long)
    private val exifDates = ConcurrentHashMap<Long, ExifDate>()

    /**
     * MediaStore drops an EXIF capture time that has no zone offset when it is more than a day from
     * the file's modified time (old photos copied from a camera or another phone). Such photos would
     * sort by the day they were copied, while copies Gallery makes of them (which get an offset) sort
     * by when they were taken. Reads the time from the files of [undated] and returns [list] with it,
     * or null when none had one. Remembered per file version, so each file is read once.
     */
    private suspend fun readCaptureTimes(list: List<MediaItem>, undated: List<MediaItem>): List<MediaItem>? {
        val zone = ZoneId.systemDefault()
        var found = false
        for (item in undated) {
            currentCoroutineContext().ensureActive()
            val read = runCatching {
                val stream = resolver.openInputStream(item.uri) ?: error("No stream for ${item.id}")
                stream.use {
                    val exif = ExifInterface(it)
                    CaptureExif.captureTime(
                        exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL),
                        exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL),
                        zone,
                    )
                }
            }
            // A read that failed (file busy, provider hiccup) is tried again next time; only a file
            // that was read and has no date is remembered as such.
            if (read.isFailure) continue
            val time = read.getOrNull() ?: 0L
            exifDates[item.id] = ExifDate(item.dateModified, time)
            if (time > 0) found = true
        }
        if (!found) return null
        return list.map { item ->
            val time = exifDates[item.id]?.takeIf { it.dateModified == item.dateModified }?.epochMs ?: 0L
            if (time > 0 && item.dateTaken != time) item.copy(dateTaken = time) else item
        }.sortedWith(NEWEST_FIRST)
    }

    val trash: StateFlow<List<MediaItem>?> = changes()
        .mapLatest { load(trashed = true)?.sortedBy { it.dateExpires } }
        .filterNotNull()
        .flowOn(Dispatchers.IO)
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    val albums: StateFlow<List<Album>> = media
        .map { it.orEmpty().toAlbums() }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    fun refresh() {
        refreshSignal.tryEmit(Unit)
    }

    /**
     * The library, for a worker. A failed MediaStore query emits nothing, so waiting on [media] alone
     * could hold a worker forever: this asks for another read and gives up (null) after [timeoutMs].
     */
    suspend fun current(timeoutMs: Long = WORKER_WAIT_MS): List<MediaItem>? {
        media.value?.let { return it }
        refresh()
        return withTimeoutOrNull(timeoutMs) { media.filterNotNull().first() }
    }

    fun observe(source: MediaSource): Flow<List<MediaItem>?> = when (source) {
        MediaSource.Timeline -> media
        MediaSource.Trash -> trash
        is MediaSource.Folder -> media.map { list -> list?.filter { it.bucketId == source.bucketId } }
        MediaSource.Favorites -> media.map { list -> list?.filter { it.isFavorite } }
        MediaSource.Videos -> media.map { list -> list?.filter { it.isVideo } }
        MediaSource.Screenshots -> media.map { list -> list?.filter { it.isScreenshot } }
        MediaSource.RecentlyAdded -> media.map { list ->
            list?.sortedWith(compareByDescending<MediaItem> { it.dateAdded }.thenByDescending { it.id })?.take(500)
        }
        // Kept in the app's database: see AppContainer.observe.
        is MediaSource.UserAlbum, is MediaSource.Place -> kotlinx.coroutines.flow.flowOf(null)
    }

    private fun observe(uri: Uri): Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        resolver.registerContentObserver(uri, true, observer)
        awaitClose { resolver.unregisterContentObserver(observer) }
    }.conflate()

    /**
     * Null when the query failed for a reason other than missing permission; callers keep the last list.
     * Photos without a capture time whose file was not looked at yet are added to [undated].
     */
    private fun load(trashed: Boolean, undated: MutableList<MediaItem>? = null): List<MediaItem>? {
        val args = Bundle().apply {
            putString(
                ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${FileColumns.MEDIA_TYPE} IN (${FileColumns.MEDIA_TYPE_IMAGE}, ${FileColumns.MEDIA_TYPE_VIDEO})"
            )
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, if (trashed) MediaStore.MATCH_ONLY else MediaStore.MATCH_EXCLUDE)
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_EXCLUDE)
        }
        val out = ArrayList<MediaItem>()
        try {
            resolver.query(FILES_URI, PROJECTION, args, null)?.use { c ->
                val iId = c.getColumnIndexOrThrow(FileColumns._ID)
                val iName = c.getColumnIndexOrThrow(MediaColumns.DISPLAY_NAME)
                val iMime = c.getColumnIndexOrThrow(MediaColumns.MIME_TYPE)
                val iTaken = c.getColumnIndexOrThrow(MediaColumns.DATE_TAKEN)
                val iAdded = c.getColumnIndexOrThrow(MediaColumns.DATE_ADDED)
                val iModified = c.getColumnIndexOrThrow(MediaColumns.DATE_MODIFIED)
                val iSize = c.getColumnIndexOrThrow(MediaColumns.SIZE)
                val iWidth = c.getColumnIndexOrThrow(MediaColumns.WIDTH)
                val iHeight = c.getColumnIndexOrThrow(MediaColumns.HEIGHT)
                val iOrientation = c.getColumnIndexOrThrow(MediaColumns.ORIENTATION)
                val iDuration = c.getColumnIndexOrThrow(MediaColumns.DURATION)
                val iBucket = c.getColumnIndexOrThrow(MediaColumns.BUCKET_ID)
                val iBucketName = c.getColumnIndexOrThrow(MediaColumns.BUCKET_DISPLAY_NAME)
                val iPath = c.getColumnIndexOrThrow(MediaColumns.RELATIVE_PATH)
                val iFavorite = c.getColumnIndexOrThrow(MediaColumns.IS_FAVORITE)
                val iType = c.getColumnIndexOrThrow(FileColumns.MEDIA_TYPE)
                val iExpires = c.getColumnIndexOrThrow(MediaColumns.DATE_EXPIRES)
                val iOwner = c.getColumnIndexOrThrow(MediaColumns.OWNER_PACKAGE_NAME)
                val self = context.packageName
                val zone = ZoneId.systemDefault()
                val now = System.currentTimeMillis()
                while (c.moveToNext()) {
                    val id = c.getLong(iId)
                    val mime = c.getString(iMime).orEmpty()
                    val isVideo = c.getInt(iType) == FileColumns.MEDIA_TYPE_VIDEO
                    val added = c.getLong(iAdded)
                    val modified = c.getLong(iModified)
                    val stored = c.getLong(iTaken)
                    val name = c.getString(iName).orEmpty()
                    // No DATE_TAKEN: the capture time read from the file, if it was read already, else
                    // the one in its name, else the file's modified time (after a phone change often
                    // the day it was copied over).
                    val fromFile = if (stored > 0) null else exifDates[id]?.takeIf { it.dateModified == modified }
                    val taken = NameDates.captureTime(stored, modified, added, isVideo, fromFile?.epochMs, name, zone, now)
                    val item = MediaItem(
                        id = id,
                        displayName = name,
                        mimeType = mime,
                        dateTaken = taken,
                        dateAdded = added,
                        dateModified = modified,
                        size = c.getLong(iSize),
                        width = c.getInt(iWidth),
                        height = c.getInt(iHeight),
                        orientation = c.getInt(iOrientation),
                        durationMs = c.getLong(iDuration),
                        bucketId = c.getLong(iBucket),
                        bucketName = c.getString(iBucketName) ?: "Internal storage",
                        relativePath = c.getString(iPath).orEmpty(),
                        isFavorite = c.getInt(iFavorite) == 1,
                        isVideo = isVideo,
                        dateExpires = c.getLong(iExpires),
                        ownedByApp = c.getString(iOwner) == self,
                    )
                    out += item
                    if (stored <= 0 && fromFile == null && !isVideo && mime in EXIF_DATED) undated?.add(item)
                }
            }
        } catch (_: SecurityException) {
            // No media permission yet; the permission screen covers this.
        } catch (e: Exception) {
            Log.w(TAG, "MediaStore query failed", e)
            return null
        }
        out.sortWith(NEWEST_FIRST)
        return out
    }

    /**
     * Which of [known] ids (rows an index holds) are really gone from the device, given the [live]
     * library. Items in the trash are not gone: restoring one must find its labels and people again.
     * Neither are pending rows (another app rewriting one must keep its labels, names and albums), nor
     * one restored from the trash after [live] was read: each missing id is looked up again.
     * A failed query reports nothing gone, and so does any check while storage isn't mounted or access
     * isn't full (storage not ready, access lost or cut down to selected photos): the index is kept.
     */
    suspend fun goneIds(known: Collection<Long>, live: Collection<MediaItem>): List<Long> =
        GoneIds.find(
            known = known,
            live = live.mapTo(HashSet()) { it.id },
            present = { missing -> withContext(Dispatchers.IO) { presentIds(missing) } },
            fullyReadable = ::libraryFullyReadable,
        )

    /** Which of [ids] MediaStore still has, trashed or pending included; null when a query failed. */
    private fun presentIds(ids: List<Long>): Set<Long>? {
        val found = HashSet<Long>()
        for (chunk in ids.chunked(500)) {
            val args = Bundle().apply {
                putString(
                    ContentResolver.QUERY_ARG_SQL_SELECTION,
                    "${FileColumns._ID} IN (${chunk.joinToString(",")})"
                )
                putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
            }
            try {
                resolver.query(FILES_URI, arrayOf(FileColumns._ID), args, null)?.use { c ->
                    while (c.moveToNext()) found += c.getLong(0)
                } ?: return null
            } catch (e: Exception) {
                Log.w(TAG, "Presence query failed", e)
                return null
            }
        }
        return found
    }

    private fun libraryFullyReadable(): Boolean =
        Environment.getExternalStorageState() == Environment.MEDIA_MOUNTED && mediaAccess(context) == MediaAccess.Full

    // ---- System confirmation requests. Launch the IntentSender; RESULT_OK means applied. ----

    fun trashRequest(items: List<MediaItem>, trash: Boolean): IntentSender =
        MediaStore.createTrashRequest(resolver, items.map { it.uri }, trash).intentSender

    fun favoriteRequest(items: List<MediaItem>, favorite: Boolean): IntentSender =
        MediaStore.createFavoriteRequest(resolver, items.map { it.uri }, favorite).intentSender

    fun deleteRequest(items: List<MediaItem>): IntentSender =
        MediaStore.createDeleteRequest(resolver, items.map { it.uri }).intentSender

    fun writeRequest(items: List<MediaItem>): IntentSender =
        MediaStore.createWriteRequest(resolver, items.map { it.uri }).intentSender

    // ---- Operations that need write access already granted (see writeRequest). ----

    /** How many items a move placed, and the new id of each one that was moved as a copy. */
    data class MoveResult(val count: Int, val newIds: Map<Long, Long>)

    /**
     * Moves [items] into [relativePath]. Items already in that folder count as moved and are left
     * alone: a "move" into Download/ would otherwise copy and delete them, renaming each one.
     * [onItem] is called after each item, moved or not; cancelling stops before the next one.
     * [onCopyStarted] gets the new row of a move done as a copy before any bytes are written (see
     * [settleInterruptedCopy]).
     */
    suspend fun moveTo(
        items: List<MediaItem>,
        relativePath: String,
        onCopyStarted: (item: MediaItem, copy: Uri) -> Unit = { _, _ -> },
        onItem: suspend (item: MediaItem, moved: Boolean, newId: Long?) -> Unit = { _, _, _ -> },
    ): MoveResult = withContext(Dispatchers.IO) {
        var moved = 0
        val newIds = LinkedHashMap<Long, Long>()
        for (item in items) {
            currentCoroutineContext().ensureActive()
            val ok = if (!MediaFolders.accepts(relativePath, item.isVideo)) {
                false
            } else if (MediaFolders.sameFolder(item.relativePath, relativePath)) {
                true
            } else if (MediaFolders.needsCopyToMove(relativePath)) {
                moveByCopy(item, relativePath, onCopyStarted)?.let { newIds[item.id] = ContentUris.parseId(it) } != null
            } else {
                val values = ContentValues().apply { put(MediaColumns.RELATIVE_PATH, relativePath) }
                runCatching { resolver.update(item.uri, values, null, null) > 0 }
                    .onFailure { Log.w(TAG, "Move failed for ${item.id}", it) }
                    .getOrDefault(false)
            }
            if (ok) moved++
            onItem(item, ok, newIds[item.id])
        }
        MoveResult(moved, newIds)
    }

    /**
     * Download/ rows belong to the Downloads table, so a photo gets there as a new row plus a delete.
     * Returns the new row, or null when the move didn't happen. Without location access the copy
     * would lose the photo's place and the original, the last file that has it, would be deleted:
     * then nothing is moved (see [Originals]).
     */
    private fun moveByCopy(item: MediaItem, relativePath: String, onStarted: (MediaItem, Uri) -> Unit): Uri? {
        if (!Originals.locationReadable(context)) {
            Log.w(TAG, "Not moving ${item.id} as a copy: its location would be lost")
            return null
        }
        val copy = copyOne(item, relativePath, keepFavorite = true, onStarted, requireOriginal = true) ?: return null
        val deleted = runCatching { resolver.delete(item.uri, null, null) > 0 }
            .onFailure { Log.w(TAG, "Removing original after move failed for ${item.id}", it) }
            .getOrDefault(false)
        if (!deleted) runCatching { resolver.delete(copy, null, null) }
        return copy.takeIf { deleted }
    }

    /** How an interrupted copy ended: see [settleInterruptedCopy]. */
    enum class Settled { NotCopied, Copied, Moved, Unknown }

    /**
     * Settles a copy that was started (its row [copy] made) but whose end was never written down,
     * because the app was killed in between. A published copy is complete: it counts as done, and for
     * a [move] the original ([originalId], [original] when the library lists it) is removed now, or the
     * copy is when that fails. A copy still pending is a partial file and is removed ([Settled.NotCopied]).
     * An original that still exists but isn't listed (trashed meanwhile) is left alone: the item counts
     * as copied, not moved. [Settled.Unknown] when MediaStore couldn't be asked: try again later.
     */
    suspend fun settleInterruptedCopy(copy: Uri, originalId: Long, original: MediaItem?, move: Boolean): Settled = withContext(Dispatchers.IO) {
        val args = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE) }
        val pending = runCatching {
            resolver.query(copy, arrayOf(MediaColumns.IS_PENDING), args, null)?.use { c ->
                // No row: the partial copy is already gone.
                if (c.moveToFirst()) c.getInt(0) == 1 else true
            }
        }.onFailure { Log.w(TAG, "Couldn't check interrupted copy $copy", it) }.getOrNull()
            ?: return@withContext Settled.Unknown
        if (pending) {
            runCatching { resolver.delete(copy, null, null) }
            return@withContext Settled.NotCopied
        }
        if (!move) return@withContext Settled.Copied
        if (original == null) {
            val stillThere = originalExists(originalId) ?: return@withContext Settled.Unknown
            return@withContext if (stillThere) Settled.Copied else Settled.Moved
        }
        val deleted = runCatching { resolver.delete(original.uri, null, null) > 0 }
            .onFailure { Log.w(TAG, "Removing original after interrupted move failed for ${original.id}", it) }
            .getOrDefault(false)
        if (!deleted) runCatching { resolver.delete(copy, null, null) }
        if (deleted) Settled.Moved else Settled.NotCopied
    }

    /** Whether MediaStore still has row [id], trashed or pending included; null when it can't be asked. */
    private fun originalExists(id: Long): Boolean? {
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaColumns._ID} = ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(id.toString()))
        }
        return runCatching { resolver.query(FILES_URI, arrayOf(MediaColumns._ID), args, null)?.use { it.count > 0 } }
            .onFailure { Log.w(TAG, "Couldn't look up original $id", it) }
            .getOrNull()
    }

    /**
     * Renames [item], keeping its extension. Returns the name it got, which MediaStore makes
     * "name (1).jpg" when the folder already has that name; null when the rename failed.
     * A date only the old name carried is written into the file, or the photo would jump to another day.
     */
    suspend fun rename(item: MediaItem, newBaseName: String): String? = withContext(Dispatchers.IO) {
        val name = if (item.extension.isEmpty()) newBaseName else "$newBaseName.${item.extension}"
        val values = ContentValues().apply { put(MediaColumns.DISPLAY_NAME, name) }
        val ok = runCatching { resolver.update(item.uri, values, null, null) > 0 }
            .onFailure { Log.w(TAG, "Rename failed for ${item.id}", it) }
            .getOrDefault(false)
        if (!ok) return@withContext null
        if (NameDates.lostByRename(item.displayName, name, item.dateTaken, ZoneId.systemDefault()) && !hasStoredDate(item)) {
            if (!stampCaptureTime(item.uri, item.mimeType, item.dateTaken)) keepFileTime(item.uri, item.dateTaken)
        }
        runCatching {
            resolver.query(item.uri, arrayOf(MediaColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull() ?: name
    }

    /** Whether MediaStore has [item]'s date itself (videos without one get their file's modified time there). */
    private fun hasStoredDate(item: MediaItem): Boolean = runCatching {
        resolver.query(item.uri, arrayOf(MediaColumns.DATE_TAKEN), null, null, null)!!.use {
            it.moveToFirst() && it.getLong(0) == item.dateTaken
        }
    }.getOrDefault(false)

    /**
     * Copies need no grant: the app owns the new rows. [onItem] is called after each item, copied or
     * not; cancelling stops before the next one. [onStarted] gets each new row before any bytes are
     * written (see [settleInterruptedCopy]).
     */
    suspend fun copyTo(
        items: List<MediaItem>,
        relativePath: String,
        onStarted: (item: MediaItem, copy: Uri) -> Unit = { _, _ -> },
        onItem: suspend (item: MediaItem, copied: Boolean) -> Unit = { _, _ -> },
    ): Int = withContext(Dispatchers.IO) {
        var copied = 0
        for (item in items) {
            currentCoroutineContext().ensureActive()
            val ok = MediaFolders.accepts(relativePath, item.isVideo) && copyOne(item, relativePath, onStarted = onStarted) != null
            if (ok) copied++
            onItem(item, ok)
        }
        copied
    }

    private fun copyOne(
        item: MediaItem,
        relativePath: String,
        keepFavorite: Boolean = false,
        onStarted: (MediaItem, Uri) -> Unit = { _, _ -> },
        requireOriginal: Boolean = false,
    ): Uri? {
        // The full bytes, location included, when Gallery may read them. A plain copy falls back to
        // what MediaStore lets it read; a move ([requireOriginal]) fails instead, keeping the original.
        val original = Originals.uri(context, item)
        val values = ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME, item.displayName)
            put(MediaColumns.MIME_TYPE, item.mimeType)
            put(MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaColumns.DATE_TAKEN, item.dateTaken)
            if (keepFavorite && item.isFavorite) put(MediaColumns.IS_FAVORITE, 1)
            put(MediaColumns.IS_PENDING, 1)
        }
        val target = runCatching {
            resolver.insert(MediaFolders.collection(relativePath, item.isVideo), values)
        }.onFailure { Log.w(TAG, "Copy insert failed for ${item.id}", it) }.getOrNull() ?: return null
        val ok = runCatching {
            onStarted(item, target)
            val source = if (requireOriginal) {
                resolver.openInputStream(original)
            } else {
                runCatching { resolver.openInputStream(original) }.getOrNull() ?: resolver.openInputStream(item.uri)
            } ?: error("Can't read ${item.id}")
            source.use { input ->
                resolver.openOutputStream(target)!!.use { output -> input.copyTo(output) }
            }
            publish(target, item.mimeType, item.dateTaken)
        }.onFailure { Log.w(TAG, "Copy failed for ${item.id}", it) }.isSuccess
        if (!ok) runCatching { resolver.delete(target, null, null) }
        return target.takeIf { ok }
    }

    /**
     * Saves an edited bitmap next to the original, keeping its capture time and camera EXIF.
     * A PNG stays a PNG and any other see-through image (WebP, GIF) becomes one, since transparency
     * would turn black in a JPEG; everything else becomes JPEG.
     */
    suspend fun saveEdited(original: MediaItem, bitmap: Bitmap): Uri? = withContext(Dispatchers.IO) {
        // Next to the original when MediaStore allows a photo there (not e.g. the storage root or Music/).
        val folder = original.relativePath.takeIf { MediaFolders.accepts(it, isVideo = false) } ?: "Pictures/"
        val png = original.mimeType == "image/png" || (original.mimeType != "image/jpeg" && bitmap.hasAlpha())
        val mime = if (png) "image/png" else "image/jpeg"
        val values = ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME, "${FileNames.editedBaseName(original.baseName)}.${if (png) "png" else "jpg"}")
            put(MediaColumns.MIME_TYPE, mime)
            put(MediaColumns.RELATIVE_PATH, folder)
            put(MediaColumns.DATE_TAKEN, original.dateTaken)
            put(MediaColumns.IS_PENDING, 1)
        }
        val target = resolver.insert(MediaFolders.collection(folder, isVideo = false), values)
            ?: return@withContext null
        try {
            val written = resolver.openOutputStream(target)!!.use {
                if (png) bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                else bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)
            }
            // A failed encode leaves an empty or broken file: never publish it as a saved copy.
            check(written) { "Encoding the edited photo failed" }
            copyExif(original, target)
            publish(target, mime, original.dateTaken)
            // Don't wait for MediaStore to announce it: the viewer is about to move to the copy.
            refresh()
            target
        } catch (e: Exception) {
            Log.w(TAG, "Saving edited copy failed", e)
            runCatching { resolver.delete(target, null, null) }
            null
        }
    }

    /**
     * Saves an edited video ([file], an MP4 made by the video editor) next to the original, or in
     * Movies/ when that folder can't hold videos. The original is never changed.
     */
    suspend fun saveEditedVideo(original: MediaItem, file: java.io.File): Uri? = withContext(Dispatchers.IO) {
        val folder = original.relativePath.takeIf { MediaFolders.accepts(it, isVideo = true) } ?: "Movies/"
        val values = ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME, "${FileNames.editedBaseName(original.baseName)}.mp4")
            put(MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaColumns.RELATIVE_PATH, folder)
            put(MediaColumns.DATE_TAKEN, original.dateTaken)
            put(MediaColumns.IS_PENDING, 1)
        }
        val target = runCatching { resolver.insert(MediaFolders.collection(folder, isVideo = true), values) }
            .onFailure { Log.w(TAG, "Saving edited video failed", it) }.getOrNull()
            ?: return@withContext null
        try {
            resolver.openOutputStream(target)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
            // The editor wrote the recording date into the file. Its modified time must stay different:
            // a video whose two dates are equal counts as undated (see NameDates.captureTime).
            publish(target, "video/mp4", dateTaken = 0)
            refresh()
            target
        } catch (e: Exception) {
            Log.w(TAG, "Saving edited video failed", e)
            runCatching { resolver.delete(target, null, null) }
            null
        }
    }

    /**
     * Makes a pending row visible. Publishing rescans the file and MediaStore takes DATE_TAKEN from its
     * EXIF (a DATE_TAKEN written by the app is ignored). It trusts an EXIF time without a zone offset only
     * when it is within a day of the file's mtime, which for a fresh copy is now, so old photos would come
     * out undated. [CaptureExif.plan] decides what to write first so the capture time survives.
     */
    private fun publish(target: Uri, mimeType: String, dateTaken: Long) {
        if (!stampCaptureTime(target, mimeType, dateTaken)) keepFileTime(target, dateTaken)
        // Callers treat a throw as failure and remove the row; one left pending would be hidden for good.
        val published = resolver.update(target, ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }, null, null)
        check(published > 0) { "Publishing $target failed" }
    }

    /** Makes the file's EXIF carry [dateTaken] (see [CaptureExif.plan]). False when its format can't. */
    private fun stampCaptureTime(target: Uri, mimeType: String, dateTaken: Long): Boolean =
        mimeType in EXIF_WRITABLE &&
            runCatching {
                resolver.openFileDescriptor(target, "rw")!!.use { pfd ->
                    val exif = ExifInterface(pfd.fileDescriptor)
                    val plan = CaptureExif.plan(
                        exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL),
                        exif.hasAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL),
                        dateTaken,
                        ZoneId.systemDefault(),
                    )
                    if (plan != null) {
                        plan.dateTimeOriginal?.let { exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, it) }
                        exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, plan.offset)
                        exif.saveAttributes()
                    }
                }
            }.onFailure { Log.w(TAG, "Couldn't keep capture time on $target", it) }.isSuccess

    /**
     * Videos, GIFs and the like have no EXIF to stamp. When the file doesn't say itself when it was
     * recorded, the library shows its modified time, so a copy gets the original's date there.
     */
    private fun keepFileTime(target: Uri, dateTaken: Long) {
        if (dateTaken <= 0) return
        runCatching {
            val path = resolver.query(target, arrayOf(MediaColumns.DATA), null, null, null)!!.use {
                check(it.moveToFirst()) { "No row" }
                it.getString(0)
            }
            check(java.io.File(path).setLastModified(dateTaken)) { "Not allowed" }
        }.onFailure { Log.w(TAG, "Couldn't keep the date of $target", it) }
    }

    /**
     * Camera details and the capture time of [from] into [to]. Its location only when Gallery may read
     * it: otherwise MediaStore hands over zeroed GPS fields, which would give the copy a broken place.
     */
    private fun copyExif(from: MediaItem, to: Uri) {
        runCatching {
            val withLocation = Originals.locationReadable(context)
            val source = resolver.openInputStream(Originals.uri(context, from))!!.use { ExifInterface(it) }
            resolver.openFileDescriptor(to, "rw")!!.use { pfd ->
                val target = ExifInterface(pfd.fileDescriptor)
                for (tag in COPIED_EXIF_TAGS) {
                    if (!withLocation && tag in GPS_TAGS) continue
                    source.getAttribute(tag)?.let { target.setAttribute(tag, it) }
                }
                target.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
                target.saveAttributes()
            }
        }.onFailure { Log.w(TAG, "Couldn't copy camera details to $to", it) }
    }

    companion object {
        private const val TAG = "MediaRepository"
        private const val DEBOUNCE_MS = 200L
        private const val BURST_MS = 1_500L
        private const val WORKER_WAIT_MS = 60_000L
        private val FILES_URI: Uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)

        private val PROJECTION = arrayOf(
            FileColumns._ID,
            MediaColumns.DISPLAY_NAME,
            MediaColumns.MIME_TYPE,
            MediaColumns.DATE_TAKEN,
            MediaColumns.DATE_ADDED,
            MediaColumns.DATE_MODIFIED,
            MediaColumns.SIZE,
            MediaColumns.WIDTH,
            MediaColumns.HEIGHT,
            MediaColumns.ORIENTATION,
            MediaColumns.DURATION,
            MediaColumns.BUCKET_ID,
            MediaColumns.BUCKET_DISPLAY_NAME,
            MediaColumns.RELATIVE_PATH,
            MediaColumns.IS_FAVORITE,
            FileColumns.MEDIA_TYPE,
            MediaColumns.DATE_EXPIRES,
            MediaColumns.OWNER_PACKAGE_NAME,
        )

        private val EXIF_WRITABLE = setOf("image/jpeg", "image/png", "image/webp")

        /** Formats whose capture time [readCaptureTimes] looks for (cameras write these). */
        private val EXIF_DATED = setOf("image/jpeg", "image/heic", "image/heif", "image/webp")

        private val NEWEST_FIRST = compareByDescending<MediaItem> { it.dateTaken }.thenByDescending { it.id }

        private val COPIED_EXIF_TAGS = listOf(
            ExifInterface.TAG_DATETIME_ORIGINAL,
            ExifInterface.TAG_DATETIME,
            ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
            ExifInterface.TAG_MAKE,
            ExifInterface.TAG_MODEL,
            ExifInterface.TAG_F_NUMBER,
            ExifInterface.TAG_EXPOSURE_TIME,
            ExifInterface.TAG_FOCAL_LENGTH,
            ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
            ExifInterface.TAG_GPS_LATITUDE,
            ExifInterface.TAG_GPS_LATITUDE_REF,
            ExifInterface.TAG_GPS_LONGITUDE,
            ExifInterface.TAG_GPS_LONGITUDE_REF,
            ExifInterface.TAG_GPS_ALTITUDE,
            ExifInterface.TAG_GPS_ALTITUDE_REF,
        )

        private val GPS_TAGS = COPIED_EXIF_TAGS.filter { it.startsWith("GPS") }.toSet()
    }
}
