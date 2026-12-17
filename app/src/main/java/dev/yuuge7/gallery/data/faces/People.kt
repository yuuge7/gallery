package dev.yuuge7.gallery.data.faces

import dev.yuuge7.gallery.data.retrying
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.data.search.SearchDatabase
import dev.yuuge7.gallery.data.throttledQuery
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * People found by face grouping, and the edits the user can make to them. While [enabled] (the
 * "Group similar faces" setting) is off, nobody is shown or searchable, even if still stored.
 */
class People(
    db: SearchDatabase,
    private val media: StateFlow<List<MediaItem>?>,
    private val enabled: Flow<Boolean>,
    scope: CoroutineScope,
    /** Called after people were hidden, merged, reset or deleted (the People widget shows them). */
    private val onChanged: () -> Unit = {},
    /** Called after [from] was merged into [into]: widgets that showed [from] follow the merge. */
    private val onMerged: (from: Long, into: Long) -> Unit = { _, _ -> },
) {
    private val dao = db.faceDao()

    // Throttled: while faces are indexed, every photo writes to these tables.
    private val stored = db.throttledQuery("people", "faces", "face_indexed", periodMs = 1_000) {
        dao.peopleRows() to dao.personMedia()
    }

    /**
     * Everyone, with photo counts taken from the photos Gallery can see now: not the trash, and with
     * limited access only the photos the user picked. Null until first read, so a page about one
     * person can tell "not loaded yet" from "gone".
     */
    val loaded: StateFlow<List<PersonRow>?> = combine(stored, media, enabled) { (rows, links), items, on ->
        if (on) PeopleCounts.live(rows, links, items?.mapTo(HashSet()) { it.id }) else emptyList()
    }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.Eagerly, null)

    val all: StateFlow<List<PersonRow>> = loaded
        .map { it.orEmpty() }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** What the People rows show; see [PeopleCounts.isShown]. */
    val visible: StateFlow<List<PersonRow>> = all
        .map { list -> list.filter(PeopleCounts::isShown) }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    val hiddenCount: StateFlow<Int> = all.map { list -> list.count { it.hidden } }
        .stateIn(scope, SharingStarted.Eagerly, 0)

    /** Names of people in each photo, so search finds "Anna". */
    val namesByMedia: StateFlow<Map<Long, List<String>>> = db.throttledQuery("people", "faces", periodMs = 2_000) { dao.namedMedia() }
        .combine(enabled) { rows, on -> if (on) rows else emptyList() }
        .map { rows -> rows.groupBy({ it.mediaId }, { it.name }) }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    fun mediaOf(personId: Long): Flow<List<MediaItem>?> =
        combine(dao.observePersonMedia(personId).retrying(), media) { ids, items ->
            val set = ids.toHashSet()
            items?.filter { it.id in set }
        }.flowOn(Dispatchers.Default)

    /**
     * Others who may be the same person as [personId], most alike first, for "Same person as…".
     * Includes people too small for the People lists: they are often the missing photos.
     */
    suspend fun likelySame(personId: Long, limit: Int = 30): List<PersonRow> = withContext(Dispatchers.Default) {
        val centroids = dao.people().filter { it.centroid.size == FaceEmbedder.BYTES }
            .associate { it.id to Embeddings.fromBytes(it.centroid) }
        val mine = centroids[personId] ?: return@withContext emptyList()
        all.value.asSequence()
            .filter { it.id != personId && !it.hidden && it.photoCount >= 2 }
            .mapNotNull { p -> centroids[p.id]?.let { p to Embeddings.cosine(mine, it) } }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
            .toList()
    }

    /** People found in one photo, left to right: only those the People lists show. */
    fun inPhoto(mediaId: Long): Flow<List<PersonRow>> =
        dao.observePeopleIn(mediaId, 1).retrying()
            .combine(visible) { rows, shown ->
                val ids = shown.mapTo(HashSet()) { it.id }
                rows.filter { it.id in ids }.distinctBy { it.id }
            }

    private val lock get() = FaceIndexWorker.lock

    suspend fun rename(personId: Long, name: String) = lock.withLock {
        dao.rename(personId, name.trim().ifEmpty { null })
    }

    suspend fun setHidden(personId: Long, hidden: Boolean) {
        dao.setHidden(personId, hidden)
        onChanged()
    }

    suspend fun unhideAll() {
        dao.unhideAll()
        onChanged()
    }

    /** Moves everyone in [from] into [into]; a name on either side survives. */
    suspend fun merge(from: Long, into: Long) = lock.withLock {
        if (from != into) {
            val names = dao.people().associate { it.id to it.name }
            dao.merge(from, into)
            if (names[into] == null && names[from] != null) dao.rename(into, names[from])
            recompute(into)
            onMerged(from, into)
            onChanged()
        }
    }

    /**
     * "Not this person": these photos stop counting for [personId]. Their faces are grouped
     * again right away, so they can land with the person they really show (never this one).
     * Returns what changed, for [undo].
     */
    suspend fun exclude(personId: Long, mediaIds: List<Long>): PeopleChange = lock.withLock {
        withContext(Dispatchers.Default) {
            val before = dao.snapshot()
            dao.reject(personId, mediaIds)
            recompute(personId)
            FaceIndexWorker.clusterLocked(dao)
            PeopleChange(before, dao.snapshot())
        }
    }

    suspend fun undo(change: PeopleChange) = lock.withLock {
        withContext(Dispatchers.Default) {
            dao.undo(change)
            change.touched.forEach { recompute(it) }
        }
    }

    /**
     * Deletes everything face grouping stored on the device: faces (their embeddings), people,
     * names and "not this person" answers. Turning the setting on again starts from scratch.
     */
    suspend fun deleteAll() {
        lock.withLock { FaceIndexWorker.writeLock.withLock { dao.deleteAll() } }
        onChanged()
    }

    /** Forgets all groups and names, then regroups the faces already found. */
    suspend fun reset() {
        lock.withLock {
            dao.resetPeople()
            withContext(Dispatchers.Default) { FaceIndexWorker.clusterLocked(dao) }
        }
        onChanged()
    }

    private suspend fun recompute(personId: Long) {
        val faces = dao.facesOf(personId).filter { it.embedding.size == FaceEmbedder.BYTES }
        if (faces.isEmpty()) return
        val sum = FloatArray(FaceEmbedder.DIM)
        faces.forEach { f -> Embeddings.fromBytes(f.embedding).forEachIndexed { i, v -> sum[i] += v } }
        dao.updateCentroid(personId, Embeddings.toBytes(Embeddings.normalize(sum)), faces.size)
        dao.fixCovers()
    }

    companion object {
        const val MIN_PHOTOS = 5
    }
}

object PeopleCounts {
    /**
     * Whether the People lists show [person]: not hidden, and seen in at least [People.MIN_PHOTOS]
     * photos. Someone the user named stays as long as one photo is left: their name must not vanish
     * because a few photos were deleted or moved to the trash.
     */
    fun isShown(person: PersonRow): Boolean =
        !person.hidden && (person.photoCount >= People.MIN_PHOTOS || (person.name != null && person.photoCount > 0))

    /**
     * [rows] with each person's photo count taken from [links] (who is in which photo), counting only
     * photos in [live]; ordered named first, then most photos. Null [live] (library not read yet)
     * keeps the stored counts.
     */
    fun live(rows: List<PersonRow>, links: List<PersonMedia>, live: Set<Long>?): List<PersonRow> {
        if (live == null) return rows
        val counts = HashMap<Long, Int>()
        for (link in links.distinct()) {
            if (link.mediaId in live) counts.merge(link.personId, 1, Int::plus)
        }
        return rows.map { it.copy(photoCount = counts[it.id] ?: 0) }
            .sortedWith(compareBy<PersonRow> { it.name == null }.thenByDescending { it.photoCount })
    }
}
