package dev.yuuge7.gallery

import android.content.Context
import android.util.Log
import androidx.room.Room
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.data.MediaRepository
import dev.yuuge7.gallery.data.MediaSource
import dev.yuuge7.gallery.data.SettingsRepository
import dev.yuuge7.gallery.data.faces.People
import dev.yuuge7.gallery.data.library.Library
import dev.yuuge7.gallery.data.library.PlaceNames
import dev.yuuge7.gallery.data.search.SearchDatabase
import dev.yuuge7.gallery.data.search.SearchIndex
import dev.yuuge7.gallery.widget.PhotoWidgets
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn

/** Hand-wired dependencies; one per process. */
class AppContainer(private val context: Context) {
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

    val library = Library(searchDb, media.media, settings.loaded.map { it.labelIndexing }.distinctUntilChanged(), appScope) {
        PhotoWidgets.refreshSoon(context)
    }

    private val placeNames: PlaceNames? by lazy {
        runCatching { context.assets.open("geo/cities.dat").use(PlaceNames::load) }
            .onFailure { Log.e("AppContainer", "Place list unreadable", it) }
            .getOrNull()
    }

    /** The bundled town list (read on first use, ~100 ms): call off the main thread. */
    fun placeNames(): PlaceNames? = placeNames

    /** Items of any grid source, including the ones kept in the app's database. */
    fun observe(source: MediaSource): Flow<List<MediaItem>?> = when (source) {
        is MediaSource.UserAlbum -> library.albumMedia(source.albumId)
        is MediaSource.Place -> library.placeMedia(source.name)
        else -> media.observe(source)
    }

    /** The Photos tab: everything except folders the user chose to keep out of it. */
    val timeline: StateFlow<List<MediaItem>?> = combine(media.media, settings.loaded) { items, s ->
        if (items == null || s.hiddenBuckets.isEmpty()) items
        else items.filter { it.bucketId !in s.hiddenBuckets }
    }
        .flowOn(Dispatchers.Default)
        .stateIn(appScope, SharingStarted.Eagerly, null)
}
