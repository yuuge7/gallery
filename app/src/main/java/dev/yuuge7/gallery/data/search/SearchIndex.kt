package dev.yuuge7.gallery.data.search

import dev.yuuge7.gallery.data.retrying
import dev.yuuge7.gallery.data.MediaItem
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

/** A label with how many images carry it and one to show for it. */
data class Thing(val label: String, val count: Int, val cover: MediaItem)

/**
 * On-device labels for search. While [enabled] (the "Search by what's in photos" setting) is off,
 * labels already found are neither shown nor searched, even if they are still stored.
 */
class SearchIndex(db: SearchDatabase, media: StateFlow<List<MediaItem>?>, enabled: Flow<Boolean>, scope: CoroutineScope) {
    private val dao = db.labelDao()

    // Re-read at most every few seconds while indexing writes a row per photo.
    val labelsById: StateFlow<Map<Long, List<String>>> = db.throttledQuery("labels", periodMs = 3_000) { dao.allLabels() }
        .combine(enabled) { rows, on -> if (on) rows else emptyList() }
        .map { rows -> rows.groupBy({ it.mediaId }, { it.label }) }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    val indexedCount: StateFlow<Int> = dao.observeIndexedCount().retrying()
        .stateIn(scope, SharingStarted.Eagerly, 0)

    /** Most common labels, each shown with its most recent image. */
    val things: StateFlow<List<Thing>> = combine(labelsById, media) { labels, items ->
        val byId = items.orEmpty().associateBy { it.id }
        val counts = HashMap<String, MutableList<MediaItem>>()
        for ((id, list) in labels) {
            val item = byId[id] ?: continue
            for (label in list) counts.getOrPut(label) { ArrayList() } += item
        }
        counts.entries
            .filter { it.value.size >= 2 }
            .sortedByDescending { it.value.size }
            .take(40)
            .map { (label, list) -> Thing(label, list.size, list.maxBy { it.dateTaken }) }
    }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    /**
     * Removes every stored label (the setting was turned off and the user chose to delete them).
     * Call after the setting is saved as off: a worker still running then writes nothing more.
     */
    suspend fun deleteAll() = LabelIndexWorker.writeLock.withLock { dao.deleteAll() }
}
