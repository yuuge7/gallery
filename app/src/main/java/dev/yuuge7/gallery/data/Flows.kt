package dev.yuuge7.gallery.data

import androidx.room.RoomDatabase
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.transform

/** Emits the first value at once, then at most one (the latest) per [periodMs]. */
fun <T> Flow<T>.throttleLatest(periodMs: Long): Flow<T> = conflate().transform {
    emit(it)
    delay(periodMs)
}

/**
 * Runs [query] now and again whenever one of [tables] changes, but at most once per [periodMs].
 * A Room `Flow` query re-reads everything after every single write, which during indexing (one
 * write per photo) means reading a whole table thousands of times.
 */
fun <T> RoomDatabase.throttledQuery(vararg tables: String, periodMs: Long, query: suspend () -> T): Flow<T> =
    invalidationTracker.createFlow(*tables)
        .throttleLatest(periodMs)
        .mapLatest { query() }
