package dev.yuuge7.gallery

import android.content.Context
import android.util.Log
import androidx.room.Room
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.data.MediaRepository
import dev.yuuge7.gallery.data.SettingsRepository
import dev.yuuge7.gallery.data.faces.People
import dev.yuuge7.gallery.data.search.SearchDatabase
import dev.yuuge7.gallery.data.search.SearchIndex
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn

/** Hand-wired dependencies; one per process. */
class AppContainer(context: Context) {
    /** A failure in one background flow is logged; it must not take the process down. */
    val appScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> Log.e("AppScope", "Uncaught", e) }
    )

    val media = MediaRepository(context, appScope)
    val settings = SettingsRepository(context, appScope)

    val searchDb: SearchDatabase = Room.databaseBuilder(context, SearchDatabase::class.java, "search.db")
        .addMigrations(*SearchDatabase.MIGRATIONS)
        // Only the pre-schema version 1 may be rebuilt. A later version without a migration fails
        // loudly in testing (SearchDatabaseTest, MigrationTest) instead of silently wiping names.
        .fallbackToDestructiveMigrationFrom(dropAllTables = true, SearchDatabase.LAST_REBUILT_VERSION)
        // An older app can't read a newer schema at all (a sideloaded downgrade): start over then.
        .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
        .build()

    val searchIndex = SearchIndex(searchDb, media.media, settings.loaded.map { it.labelIndexing }.distinctUntilChanged(), appScope)
    val people = People(searchDb, media.media, settings.loaded.map { it.faceGrouping }.distinctUntilChanged(), appScope)

    /** The Photos tab: everything except folders the user chose to keep out of it. */
    val timeline: StateFlow<List<MediaItem>?> = combine(media.media, settings.loaded) { items, s ->
        if (items == null || s.hiddenBuckets.isEmpty()) items
        else items.filter { it.bucketId !in s.hiddenBuckets }
    }
        .flowOn(Dispatchers.Default)
        .stateIn(appScope, SharingStarted.Eagerly, null)
}
