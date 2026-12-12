package dev.yuuge7.gallery.ui

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Rect
import dev.yuuge7.gallery.AppContainer
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.data.MediaSource
import dev.yuuge7.gallery.data.Memory
import kotlinx.coroutines.flow.Flow

enum class Tab { Photos, Collections, People, Search }

sealed interface Route {
    data class Album(val source: MediaSource) : Route
    data object Trash : Route
    data class Person(val personId: Long) : Route
    data object Settings : Route
    data object Duplicates : Route
    data object Places : Route
}

enum class ViewerMode { Normal, Trash, External }

@Immutable
class ViewerSession(
    val items: Flow<List<MediaItem>?>,
    val initial: List<MediaItem>,
    val startId: Long,
    val mode: ViewerMode,
)

/** Window-space rects of grid cells on screen, so the viewer can grow out of and back into them. */
class ThumbBounds {
    private val map = HashMap<Long, Rect>()
    operator fun get(id: Long): Rect? = map[id]
    operator fun set(id: Long, rect: Rect) {
        map[id] = rect
    }

    fun remove(id: Long, rect: Rect?) {
        if (rect == null || map[id] == rect) map.remove(id)
    }
}

@Stable
class AppState {
    var tab by mutableStateOf(Tab.Photos)
    val stack = mutableStateListOf<Route>()

    var viewer by mutableStateOf<ViewerSession?>(null)
        private set

    /** Item the open viewer shows; its grid cell is hidden and kept on screen. */
    var viewerCurrentId by mutableStateOf<Long?>(null)

    /** Set after saving an edited copy so the viewer moves to it once it shows up. */
    var viewerJumpTo by mutableStateOf<Long?>(null)

    var editing by mutableStateOf<MediaItem?>(null)
    var editingVideo by mutableStateOf<MediaItem?>(null)
    var story by mutableStateOf<Memory?>(null)

    val snackbar = SnackbarHostState()
    val thumbBounds = ThumbBounds()

    // Kept here so scroll position and selection survive navigating away and back.
    val photosGrid = LazyGridState()
    var photosSelection by mutableStateOf(emptySet<Long>())
    var searchQuery by mutableStateOf("")

    /** Set by "Show in Photos": the Photos grid scrolls to this item's date, then clears it. */
    var photosRevealId by mutableStateOf<Long?>(null)

    /** The item "Show in Photos" landed on, marked briefly in the grid once the viewer is gone. */
    var photosFlashId by mutableStateOf<Long?>(null)

    /** Goes back to the Photos tab, scrolled to [id]'s date. The caller closes the viewer. */
    fun showInPhotos(id: Long) {
        stack.clear()
        tab = Tab.Photos
        photosSelection = emptySet()
        story = null
        photosFlashId = id
        photosRevealId = id
    }

    fun push(route: Route) {
        stack.add(route)
    }

    fun pop() {
        if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
    }

    fun openViewer(
        items: Flow<List<MediaItem>?>,
        initial: List<MediaItem>,
        start: MediaItem,
        mode: ViewerMode = ViewerMode.Normal,
    ) {
        viewerCurrentId = start.id
        viewer = ViewerSession(items, initial, start.id, mode)
    }

    fun closeViewer() {
        viewer = null
        viewerCurrentId = null
        viewerJumpTo = null
    }

    companion object {
        /**
         * Keeps the tab, the screens opened on top of it and the search text when Android ends the
         * process in the background, so coming back doesn't start over on Photos. The viewer, editor
         * and memory reel are not kept: they hold live lists and unsaved edits.
         */
        val Saver: Saver<AppState, Any> = listSaver(
            save = { state -> listOf(state.tab.name, state.searchQuery) + state.stack.map(RouteCodec::encode) },
            restore = { saved ->
                AppState().apply {
                    tab = runCatching { Tab.valueOf(saved[0] as String) }.getOrDefault(Tab.Photos)
                    searchQuery = saved[1] as String
                    saved.drop(2).mapNotNullTo(stack) { RouteCodec.decode(it as String) }
                }
            },
        )
    }
}

/** Routes as plain strings, for saved instance state. Unknown or broken entries decode to null. */
object RouteCodec {
    fun encode(route: Route): String = when (route) {
        Route.Trash -> "trash"
        Route.Settings -> "settings"
        Route.Duplicates -> "duplicates"
        Route.Places -> "places"
        is Route.Person -> "person:${route.personId}"
        is Route.Album -> "album:" + when (val s = route.source) {
            MediaSource.Timeline -> "timeline"
            MediaSource.Favorites -> "favorites"
            MediaSource.Videos -> "videos"
            MediaSource.Screenshots -> "screenshots"
            MediaSource.RecentlyAdded -> "recent"
            MediaSource.Trash -> "trash"
            // The title goes last: it may contain anything, including ':'.
            is MediaSource.Folder -> "folder:${s.bucketId}:${s.relativePath.length}:${s.relativePath}${s.title}"
            is MediaSource.UserAlbum -> "user:${s.albumId}:${s.title}"
            is MediaSource.Place -> "place:${s.name}"
        }
    }

    fun decode(value: String): Route? = runCatching {
        when {
            value == "trash" -> Route.Trash
            value == "settings" -> Route.Settings
            value == "duplicates" -> Route.Duplicates
            value == "places" -> Route.Places
            value.startsWith("person:") -> Route.Person(value.removePrefix("person:").toLong())
            value.startsWith("album:") -> Route.Album(decodeSource(value.removePrefix("album:")) ?: return null)
            else -> null
        }
    }.getOrNull()

    private fun decodeSource(v: String): MediaSource? = when (v) {
        "timeline" -> MediaSource.Timeline
        "favorites" -> MediaSource.Favorites
        "videos" -> MediaSource.Videos
        "screenshots" -> MediaSource.Screenshots
        "recent" -> MediaSource.RecentlyAdded
        "trash" -> MediaSource.Trash
        else -> if (v.startsWith("user:")) {
            val rest = v.removePrefix("user:")
            MediaSource.UserAlbum(rest.substringBefore(':').toLong(), rest.substringAfter(':'))
        } else if (v.startsWith("place:")) {
            MediaSource.Place(v.removePrefix("place:"))
        } else if (v.startsWith("folder:")) {
            val rest = v.removePrefix("folder:")
            val bucket = rest.substringBefore(':').toLong()
            val afterBucket = rest.substringAfter(':')
            val len = afterBucket.substringBefore(':').toInt()
            val pathAndTitle = afterBucket.substringAfter(':')
            MediaSource.Folder(bucket, pathAndTitle.substring(len), pathAndTitle.substring(0, len))
        } else null
    }
}

val LocalAppContainer = staticCompositionLocalOf<AppContainer> { error("No AppContainer") }
val LocalAppState = staticCompositionLocalOf<AppState> { error("No AppState") }
