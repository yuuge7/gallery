package dev.yuuge7.gallery.data

import android.util.Log
import androidx.room.RoomDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.retryWhen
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
        .retrying()

/**
 * Starts this flow again (after a growing pause, at most a minute) when it fails, e.g. a database
 * read throwing. Shared app-wide state built with `stateIn` would otherwise stop at its last value
 * until the process restarts.
 */
fun <T> Flow<T>.retrying(): Flow<T> = retryWhen { cause, attempt ->
    if (cause is CancellationException) return@retryWhen false
    Log.w("Flows", "Flow failed, retrying", cause)
    delay(minOf(60_000L, 1_000L shl attempt.coerceAtMost(6).toInt()))
    true
}
