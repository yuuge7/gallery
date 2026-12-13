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
import java.io.File

/** Hand-wired dependencies; one per process. */
class AppContainer(private val context: Context) {
    /** A failure in one background flow is logged; it must not take the process down. */
    val appScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> Log.e("AppScope", "Uncaught", e) }
    )

    val media = MediaRepository(context, appScope)
    val settings = SettingsRepository(context, appScope)

    val searchDb: SearchDatabase = Room.databaseBuilder(context, SearchDatabase::class.java, keepNewerDatabase(context, "search.db"))
        .addMigrations(*SearchDatabase.MIGRATIONS)
        // Only the pre-schema version 1 may be rebuilt. A later version without a migration fails
        // loudly in testing (SearchDatabaseTest, MigrationTest) instead of silently wiping names.
        .fallbackToDestructiveMigrationFrom(dropAllTables = true, SearchDatabase.LAST_REBUILT_VERSION)
        // An older app can't read a newer schema at all (a sideloaded downgrade): start over then,
        // after keepNewerDatabase saved a copy (albums, people's names) for the newer app.
        .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
        .build()

    // Settings really read from disk: after a read failure the defaults (indexing on) would show
    // labels, people and text the user switched off until a retry succeeds.
    val searchIndex = SearchIndex(searchDb, media.media, settings.fromDisk.map { it.labelIndexing }.distinctUntilChanged(), appScope)
    val people = People(
        searchDb,
        media.media,
        settings.fromDisk.map { it.faceGrouping }.distinctUntilChanged(),
        appScope,
        onChanged = { PhotoWidgets.refreshSoon(context) },
        onMerged = { from, into -> PhotoWidgets.personMerged(context, from, into) },
    )

    val library = Library(searchDb, media.media, settings.fromDisk.map { it.labelIndexing }.distinctUntilChanged(), appScope) {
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

/**
 * Before an older app (a downgrade, possible with debuggable builds) wipes a database whose schema
 * is newer than it knows, copies it to "<name>.v<version>.bak" so user data (albums, people's names,
 * "not duplicates") can be brought back by hand. Returns [name] for the builder.
 */
private fun keepNewerDatabase(context: Context, name: String): String {
    val file = context.getDatabasePath(name)
    if (!file.isFile) return name
    runCatching {
        // SQLite keeps user_version (Room's schema version) at byte 60 of the file header: read
        // just that, at startup, instead of opening the database.
        if (file.length() < 64) return name
        val version = java.io.RandomAccessFile(file, "r").use { it.seek(60); it.readInt() }
        if (version > SearchDatabase.VERSION) {
            for (suffix in listOf("", "-wal", "-shm")) {
                val from = File(file.path + suffix)
                if (from.isFile) from.copyTo(File(file.parentFile, "$name.v$version.bak$suffix"), overwrite = true)
            }
            Log.w("AppContainer", "$name is version $version, newer than ${SearchDatabase.VERSION}: saved a copy")
        }
    }.onFailure { Log.w("AppContainer", "Couldn't check $name", it) }
    return name
}
