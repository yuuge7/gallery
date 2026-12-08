package dev.yuuge7.gallery.data.faces

import dev.yuuge7.gallery.data.MediaItem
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

/** People found by face grouping, and the edits the user can make to them. */
class People(private val dao: FaceDao, private val media: StateFlow<List<MediaItem>?>, scope: CoroutineScope) {

    val all: StateFlow<List<PersonRow>> = dao.observePeople()
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** What the People rows show: not hidden, seen in at least [MIN_PHOTOS] photos. */
    val visible: StateFlow<List<PersonRow>> = all
        .map { list -> list.filter { !it.hidden && it.photoCount >= MIN_PHOTOS } }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    val hiddenCount: StateFlow<Int> = all.map { list -> list.count { it.hidden } }
        .stateIn(scope, SharingStarted.Eagerly, 0)

    /** Names of people in each photo, so search finds "Anna". */
    val namesByMedia: StateFlow<Map<Long, List<String>>> = dao.observeNamedMedia()
        .map { rows -> rows.groupBy({ it.mediaId }, { it.name }) }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    fun mediaOf(personId: Long): Flow<List<MediaItem>?> =
        combine(dao.observePersonMedia(personId), media) { ids, items ->
            val set = ids.toHashSet()
            items?.filter { it.id in set }
        }.flowOn(Dispatchers.Default)

    fun person(personId: Long): Flow<PersonRow?> = all.map { list -> list.firstOrNull { it.id == personId } }

    private val lock get() = FaceIndexWorker.lock

    suspend fun rename(personId: Long, name: String) = lock.withLock {
        dao.rename(personId, name.trim().ifEmpty { null })
    }

    suspend fun setHidden(personId: Long, hidden: Boolean) = dao.setHidden(personId, hidden)

    suspend fun unhideAll() = dao.unhideAll()

    /** Moves everyone in [from] into [into]; a name on either side survives. */
    suspend fun merge(from: Long, into: Long) = lock.withLock {
        if (from != into) {
            val names = dao.people().associate { it.id to it.name }
            dao.merge(from, into)
            if (names[into] == null && names[from] != null) dao.rename(into, names[from])
            recompute(into)
        }
    }

    /** "Not this person": these photos stop counting for [personId]. */
    suspend fun exclude(personId: Long, mediaIds: List<Long>) = lock.withLock {
        mediaIds.chunked(500).forEach { dao.exclude(personId, it) }
        recompute(personId)
        dao.deleteEmptyPeople()
    }

    /** Forgets all groups and names, then regroups the faces already found. */
    suspend fun reset() = lock.withLock {
        dao.resetPeople()
        FaceIndexWorker.clusterLocked(dao)
    }

    private suspend fun recompute(personId: Long) {
        val faces = dao.facesOf(personId)
        if (faces.isEmpty()) return
        val sum = FloatArray(FaceEmbedder.DIM)
        faces.forEach { f -> Embeddings.fromBytes(f.embedding).forEachIndexed { i, v -> sum[i] += v } }
        dao.updateCentroid(personId, Embeddings.toBytes(Embeddings.normalize(sum)), faces.size)
        dao.fixCovers()
    }

    companion object {
        const val MIN_PHOTOS = 2
    }
}
