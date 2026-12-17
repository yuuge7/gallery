package dev.yuuge7.gallery.data

import android.content.Context
import android.util.Log
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.yuuge7.gallery.ui.grid.GridLevel
import kotlinx.coroutines.CoroutineScope
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.stateIn

enum class ThemeMode(val label: String) { System("System default"), Light("Light"), Dark("Dark") }

/** Order of items in an album. */
enum class AlbumSort(val label: String) {
    Newest("Newest first"),
    Oldest("Oldest first"),
    Name("Name"),
    Largest("Largest first"),
}

/** Which kinds of items an album shows. */
enum class KindFilter(val label: String) { All("All"), Photos("Photos"), Videos("Videos") }

data class Settings(
    val theme: ThemeMode = ThemeMode.System,
    val dynamicColor: Boolean = false,
    val gridLevel: GridLevel = GridLevel.Comfortable,
    /** Device folders whose items are kept out of the Photos timeline. */
    val hiddenBuckets: Set<Long> = emptySet(),
    val labelIndexing: Boolean = true,
    val faceGrouping: Boolean = true,
    val showMemories: Boolean = true,
    val albumSort: AlbumSort = AlbumSort.Newest,
    val albumFilter: KindFilter = KindFilter.All,
    /** Play a motion photo's moment when it is opened. */
    val motionAutoplay: Boolean = true,
)

/** A damaged settings file is replaced with defaults instead of failing every read and write. */
private val Context.dataStore by preferencesDataStore(
    name = "settings",
    corruptionHandler = ReplaceFileCorruptionHandler { e ->
        Log.w("Settings", "Settings file damaged; starting from defaults", e)
        emptyPreferences()
    },
)

class SettingsRepository(private val context: Context, scope: CoroutineScope) {
    private object Keys {
        val theme = stringPreferencesKey("theme")
        val dynamicColor = booleanPreferencesKey("dynamic_color")
        val gridLevel = stringPreferencesKey("grid_level")
        val hiddenBuckets = stringSetPreferencesKey("hidden_buckets")
        val labelIndexing = booleanPreferencesKey("label_indexing")
        val faceGrouping = booleanPreferencesKey("face_grouping")
        val showMemories = booleanPreferencesKey("show_memories")
        val albumSort = stringPreferencesKey("album_sort")
        val albumFilter = stringPreferencesKey("album_filter")
        val motionAutoplay = booleanPreferencesKey("motion_autoplay")
        val positionsRead = booleanPreferencesKey("positions_read")
    }

    /** Settings, and whether they were really read (false: defaults shown after a read failure). */
    private class Read(val settings: Settings, val fromDisk: Boolean)

    private val read: StateFlow<Read?> = context.dataStore.data
        .map { Read(it.toSettings(), fromDisk = true) }
        // Any other read failure (I/O) shows defaults at once, because the UI waits for a first value,
        // then keeps retrying: a flow ended by `catch` would ignore every later change until restart.
        .retryWhen { e, attempt ->
            Log.w("Settings", "Couldn't read settings (attempt ${attempt + 1})", e)
            if (attempt == 0L) emit(Read(emptyPreferences().toSettings(), fromDisk = false))
            delay((1_000L shl attempt.coerceAtMost(5).toInt()))
            true
        }
        .stateIn(scope, SharingStarted.Eagerly, null)

    /** Null until the stored settings are read for the first time. */
    private val stored: StateFlow<Settings?> = read
        .map { it?.settings }
        .stateIn(scope, SharingStarted.Eagerly, null)

    /** Current settings; defaults until [ready]. */
    val settings: StateFlow<Settings> = stored
        .map { it ?: Settings() }
        .stateIn(scope, SharingStarted.Eagerly, Settings())

    /** True once the stored settings are known, so the UI never shows their defaults first. */
    val ready: StateFlow<Boolean> = stored
        .map { it != null }
        .stateIn(scope, SharingStarted.Eagerly, false)

    /** Settings as stored, without the placeholder defaults emitted before the first read. */
    val loaded: Flow<Settings> = stored.filterNotNull()

    /**
     * Only settings really read from disk, never the defaults shown after a read failure. Background
     * work that a setting turns off waits for these: indexing switched off must not run on a hiccup.
     */
    val fromDisk: Flow<Settings> = read.filterNotNull().filter { it.fromDisk }.map { it.settings }

    private fun Preferences.toSettings() = Settings(
        theme = this[Keys.theme]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: ThemeMode.System,
        dynamicColor = this[Keys.dynamicColor] ?: false,
        gridLevel = this[Keys.gridLevel]?.let { runCatching { GridLevel.valueOf(it) }.getOrNull() }
            ?: GridLevel.Comfortable,
        hiddenBuckets = this[Keys.hiddenBuckets].orEmpty().mapNotNull { it.toLongOrNull() }.toSet(),
        labelIndexing = this[Keys.labelIndexing] ?: true,
        faceGrouping = this[Keys.faceGrouping] ?: true,
        showMemories = this[Keys.showMemories] ?: true,
        albumSort = this[Keys.albumSort]?.let { runCatching { AlbumSort.valueOf(it) }.getOrNull() } ?: AlbumSort.Newest,
        albumFilter = this[Keys.albumFilter]?.let { runCatching { KindFilter.valueOf(it) }.getOrNull() } ?: KindFilter.All,
        motionAutoplay = this[Keys.motionAutoplay] ?: true,
    )

    /**
     * Saves a change. A failed write (disk full, storage error) is logged and reported as false
     * instead of thrown: these run from UI coroutine scopes, where an exception would end the app.
     */
    private suspend fun save(change: suspend (MutablePreferences) -> Unit): Boolean = try {
        context.dataStore.edit(change)
        true
    } catch (e: IOException) {
        Log.w("Settings", "Couldn't save settings", e)
        false
    }

    suspend fun setTheme(mode: ThemeMode) = save { it[Keys.theme] = mode.name }
    suspend fun setDynamicColor(on: Boolean) = save { it[Keys.dynamicColor] = on }
    suspend fun setGridLevel(level: GridLevel) = save { it[Keys.gridLevel] = level.name }
    suspend fun setLabelIndexing(on: Boolean) = save { it[Keys.labelIndexing] = on }
    suspend fun setFaceGrouping(on: Boolean) = save { it[Keys.faceGrouping] = on }
    suspend fun setShowMemories(on: Boolean) = save { it[Keys.showMemories] = on }
    suspend fun setAlbumSort(sort: AlbumSort) = save { it[Keys.albumSort] = sort.name }
    suspend fun setAlbumFilter(filter: KindFilter) = save { it[Keys.albumFilter] = filter.name }
    suspend fun setMotionAutoplay(on: Boolean) = save { it[Keys.motionAutoplay] = on }

    /** Whether every scanned photo's location was looked for with location access (see MediaInfoWorker). */
    suspend fun positionsRead(): Boolean = try {
        context.dataStore.data.first()[Keys.positionsRead] ?: false
    } catch (e: IOException) {
        Log.w("Settings", "Couldn't read settings", e)
        false
    }

    suspend fun setPositionsRead(read: Boolean) = save { it[Keys.positionsRead] = read }

    suspend fun setBucketHidden(bucketId: Long, hidden: Boolean) = save {
        val current = it[Keys.hiddenBuckets].orEmpty()
        it[Keys.hiddenBuckets] = if (hidden) current + bucketId.toString() else current - bucketId.toString()
    }
}
