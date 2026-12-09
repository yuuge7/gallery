package dev.yuuge7.gallery.ui

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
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
    var story by mutableStateOf<Memory?>(null)

    val snackbar = SnackbarHostState()
    val thumbBounds = ThumbBounds()

    // Kept here so scroll position and selection survive navigating away and back.
    val photosGrid = LazyGridState()
    var photosSelection by mutableStateOf(emptySet<Long>())
    var searchQuery by mutableStateOf("")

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
    }
}

val LocalAppContainer = staticCompositionLocalOf<AppContainer> { error("No AppContainer") }
val LocalAppState = staticCompositionLocalOf<AppState> { error("No AppState") }
