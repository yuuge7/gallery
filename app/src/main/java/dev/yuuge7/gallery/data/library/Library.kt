package dev.yuuge7.gallery.data.library

import dev.yuuge7.gallery.data.retrying
import androidx.compose.runtime.Immutable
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
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn

@Immutable
data class PlaceGroup(val name: String, val items: List<MediaItem>) {
    val cover: MediaItem get() = items.first()
}

@Immutable
data class UserAlbum(val id: Long, val name: String, val items: List<MediaItem>) {
    val cover: MediaItem? get() = items.firstOrNull()
}

/**
 * The user's own albums, and what [MediaInfoWorker] found: places, duplicates and text in photos.
 * Text is only searchable while [textEnabled] ("Search by what's in photos") is on.
 */
class Library(
    db: SearchDatabase,
    private val media: StateFlow<List<MediaItem>?>,
    textEnabled: Flow<Boolean>,
    scope: CoroutineScope,
    /** Called after an album is renamed or deleted (home-screen widgets show its name). */
    private val onAlbumsChanged: () -> Unit = {},
) {
    val dao = db.libraryDao()

    val info: StateFlow<Map<Long, MediaInfoEntity>> = db.throttledQuery("media_info", periodMs = 3_000) { dao.allInfo() }
        .map { rows -> rows.associateBy { it.mediaId } }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    val infoCount: StateFlow<Int> = dao.observeInfoCount().retrying().stateIn(scope, SharingStarted.Eagerly, 0)

    /** Towns photos were taken in, most photos first. */
    val places: StateFlow<List<PlaceGroup>> = combine(info, media) { info, items ->
        val byPlace = LinkedHashMap<String, MutableList<MediaItem>>()
        for (item in items.orEmpty()) {
            val place = info[item.id]?.place ?: continue
            byPlace.getOrPut(place) { ArrayList() } += item
        }
        byPlace.map { (name, list) -> PlaceGroup(name, list) }.sortedByDescending { it.items.size }
    }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    fun placeMedia(name: String): Flow<List<MediaItem>?> = combine(info, media) { info, items ->
        items?.filter { info[it.id]?.place == name }
    }.flowOn(Dispatchers.Default)

    /** Place names and words found in each photo, searched like labels. */
    val searchTerms: StateFlow<Map<Long, List<String>>> = combine(info, textEnabled) { info, text ->
        val out = HashMap<Long, List<String>>(info.size)
        for ((id, row) in info) {
            val terms = buildList {
                row.place?.let(::add)
                if (text) row.text?.let(::add)
            }
            if (terms.isNotEmpty()) out[id] = terms
        }
        out as Map<Long, List<String>>
    }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    private val notDuplicates = dao.observeNotDuplicates().retrying().map { rows -> rows.mapTo(HashSet()) { it.a to it.b } }

    /** Groups of photos that look alike; null while being worked out. Only computed while watched. */
    val duplicates: StateFlow<List<DuplicateGroup>?> = combine(media, info, notDuplicates) { items, info, not ->
        Triple(items, info, not)
    }
        .mapLatest { (items, info, not) -> if (items == null) null else DuplicateFinder.find(items, info, not) }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * "These are different photos": the group is not shown again. Returns the pairs this added, for
     * [undoNotDuplicates] (pairs dismissed before stay dismissed).
     */
    suspend fun notDuplicates(group: DuplicateGroup): List<NotDuplicateEntity> {
        val rows = notDuplicatePairs(group.items.map { it.id })
        // A big group (a long burst) makes many pairs: written in chunks, not one huge statement.
        return rows.chunked(500).flatMap { chunk ->
            val added = dao.addNotDuplicates(chunk)
            chunk.filterIndexed { i, _ -> added.getOrNull(i) != -1L }
        }
    }

    suspend fun undoNotDuplicates(rows: List<NotDuplicateEntity>) {
        rows.chunked(500).forEach { dao.removeNotDuplicates(it) }
    }

    /** How many photo pairs were marked "not duplicates". */
    val dismissedPairs: StateFlow<Int> = notDuplicates.map { it.size }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), 0)

    /** Shows every group dismissed with "Not duplicates" again. */
    suspend fun clearNotDuplicates() = dao.clearNotDuplicates()

    // ---- User albums ----

    val albums: StateFlow<List<UserAlbum>> = combine(dao.observeAlbums().retrying(), dao.observeAlbumItems().retrying(), media) { albums, links, items ->
        val byId = items.orEmpty().associateBy { it.id }
        val members = links.groupBy({ it.albumId }, { it.mediaId })
        albums.map { album ->
            val list = members[album.id].orEmpty().mapNotNull { byId[it] }.sortedByDescending { it.dateTaken }
            UserAlbum(album.id, album.name, list)
        }
    }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    fun albumMedia(albumId: Long): Flow<List<MediaItem>?> = combine(dao.observeAlbumMedia(albumId).retrying(), media) { ids, items ->
        val set = ids.toHashSet()
        items?.filter { it.id in set }
    }.flowOn(Dispatchers.Default)

    suspend fun createAlbum(name: String, items: List<MediaItem>): Long =
        dao.createAlbum(UserAlbumEntity(name = name.trim(), createdAt = System.currentTimeMillis()), items.map { it.id })

    /** Returns how many of [items] were new to the album. */
    suspend fun addTo(albumId: Long, items: List<MediaItem>): Int {
        val now = System.currentTimeMillis()
        return items.chunked(500).sumOf { chunk -> dao.addItems(chunk.map { UserAlbumItemEntity(albumId, it.id, now) }).count { it != -1L } }
    }

    suspend fun removeFrom(albumId: Long, items: List<MediaItem>) =
        items.map { it.id }.chunked(500).forEach { dao.removeItems(albumId, it) }

    suspend fun rename(albumId: Long, name: String) {
        dao.renameAlbum(albumId, name.trim())
        onAlbumsChanged()
    }

    /** Removes the album only; its photos stay on the device. */
    suspend fun delete(albumId: Long) {
        dao.deleteAlbum(albumId)
        onAlbumsChanged()
    }

    /** A move done as a copy gave the photo a new id: keep it in its albums. */
    suspend fun replaced(from: Long, to: Long) = dao.replaceMedia(from, to)
}

/** Every pair of [ids], smaller id first, as "not duplicates" rows store them. */
internal fun notDuplicatePairs(ids: List<Long>): List<NotDuplicateEntity> {
    val sorted = ids.distinct().sorted()
    val rows = ArrayList<NotDuplicateEntity>()
    for (i in sorted.indices) for (j in i + 1 until sorted.size) rows += NotDuplicateEntity(sorted[i], sorted[j])
    return rows
}
