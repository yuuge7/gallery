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
import dev.yuuge7.gallery.ui.common.MAX_SAVED_SELECTION
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map

enum class Tab { Photos, Collections, People, Search }

sealed interface Route {
    data class Album(val source: MediaSource) : Route
    data object Trash : Route
    data class Person(val personId: Long) : Route
    data object Settings : Route
    data object Duplicates : Route
    data object Places : Route
}

/** [Locked]: a camera's shot shown above the lock screen; it offers nothing but looking at it. */
enum class ViewerMode { Normal, Trash, External, Locked }

/**
 * [items] as [library] has them now, in the same order: a viewer opened on a fixed list (a duplicate
 * group, a memory) then sees deletes, favorites and renames like any other. Null until it is read.
 */
fun liveItems(library: Flow<List<MediaItem>?>, items: List<MediaItem>): Flow<List<MediaItem>?> =
    library.map { all -> all?.let { liveItems(it, items) } }

fun liveItems(library: List<MediaItem>, items: List<MediaItem>): List<MediaItem> {
    val byId = library.associateBy { it.id }
    return items.mapNotNull { byId[it.id] }
}

/**
 * Search [results] as they change, plus every item of [opened] still in [library], in library order.
 * A photo renamed in a viewer opened on search results so it no longer matches stays open, instead
 * of the viewer silently moving to its neighbour.
 */
fun keepOpened(
    results: Flow<List<MediaItem>?>,
    library: Flow<List<MediaItem>?>,
    opened: List<MediaItem>,
): Flow<List<MediaItem>?> {
    val openedIds = opened.mapTo(HashSet()) { it.id }
    return combine(results, library) { found, all -> keepOpened(found, all, openedIds) }
}

fun keepOpened(found: List<MediaItem>?, library: List<MediaItem>?, opened: Set<Long>): List<MediaItem>? {
    if (library == null) return found
    val keep = HashSet(opened)
    found?.mapTo(keep) { it.id }
    return library.filter { it.id in keep }
}

/** An edited copy saved from the open viewer: its id and the item it was made from. */
data class SavedCopy(val id: Long, val originalId: Long)

/**
 * [items] plus the [copies] saved while they were open, each right before its original. A viewer
 * opened on Favorites, an album, a person or search results lists only what belongs there, which a
 * new copy doesn't: without this it would stay on the original as if nothing had been saved.
 * Copies [library] doesn't have (not read yet, or deleted) are left out.
 */
fun withCopies(items: List<MediaItem>, library: List<MediaItem>?, copies: List<SavedCopy>): List<MediaItem> {
    if (copies.isEmpty() || library == null) return items
    val out = items.toMutableList()
    // Oldest first, so a copy of a copy finds the one it was made from.
    for (copy in copies) {
        if (out.any { it.id == copy.id }) continue
        val item = library.firstOrNull { it.id == copy.id } ?: continue
        val at = out.indexOfFirst { it.id == copy.originalId }
        // The original is gone (deleted after the copy was saved): the copy stays, at the end.
        out.add(if (at >= 0) at else out.size, item)
    }
    return out
}

@Immutable
class ViewerSession(
    val items: Flow<List<MediaItem>?>,
    val initial: List<MediaItem>,
    val startId: Long,
    val mode: ViewerMode,
)

/** What is kept of an open viewer across process death: the item it showed, and whether in the trash. */
data class RestoredViewer(val id: Long, val trash: Boolean) {
    fun encode(): String = "${if (trash) "trash" else "photo"}:$id"

    companion object {
        /** Null for a viewer of a file another app opened: that one isn't part of the library. */
        fun of(session: ViewerSession, currentId: Long?): RestoredViewer? {
            if (session.mode == ViewerMode.External || session.mode == ViewerMode.Locked) return null
            val id = currentId ?: session.startId
            return if (id > 0) RestoredViewer(id, session.mode == ViewerMode.Trash) else null
        }

        fun decode(value: String?): RestoredViewer? {
            val kind = value?.substringBefore(':', "") ?: return null
            val id = value.substringAfter(':').toLongOrNull()?.takeIf { it > 0 } ?: return null
            return when (kind) {
                "photo" -> RestoredViewer(id, trash = false)
                "trash" -> RestoredViewer(id, trash = true)
                else -> null
            }
        }
    }
}

/**
 * An editor that was open when Android ended the process: the item it edited and its unsaved
 * edits ([draft], the editor's own format), reopened once the library is read again.
 */
data class RestoredEditor(val id: Long, val video: Boolean, val draft: String?) {
    fun encode(): String = "${if (video) "video" else "photo"}:$id:${draft.orEmpty()}"

    companion object {
        fun decode(value: String?): RestoredEditor? {
            val parts = value?.split(':', limit = 3) ?: return null
            if (parts.size != 3) return null
            val id = parts[1].toLongOrNull()?.takeIf { it > 0 } ?: return null
            val video = when (parts[0]) {
                "photo" -> false
                "video" -> true
                else -> return null
            }
            return RestoredEditor(id, video, parts[2].ifEmpty { null })
        }
    }
}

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

    /** Edited copies saved from the open viewer, oldest first: it shows them too (see [withCopies]). */
    var viewerCopies by mutableStateOf(emptyList<SavedCopy>())
        private set

    /** An editor saved [copyId], made from [originalId]: the open viewer moves to it. */
    fun copySaved(copyId: Long, originalId: Long) {
        // No viewer to follow: a stale target would make a later one jump.
        if (viewer == null) return
        viewerCopies = viewerCopies + SavedCopy(copyId, originalId)
        viewerJumpTo = copyId
    }

    var editing by mutableStateOf<MediaItem?>(null)
    var editingVideo by mutableStateOf<MediaItem?>(null)

    /** The open editor's unsaved edits, kept up to date by it; saved with the rest on process death. */
    var editorDraft: String? = null

    /** An editor open when Android ended the process, reopened by GalleryRoot. */
    var editorToRestore by mutableStateOf<RestoredEditor?>(null)

    fun closeEditor() {
        editing = null
        editingVideo = null
        editorDraft = null
        editorToRestore = null
    }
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
        closeAppWithViewer = false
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

    /**
     * A viewer that was open when Android ended the process: reopened on [id] once the library is
     * read again (see GalleryRoot). It then pages through the whole library (or the trash), since the
     * list it was opened on can't be saved.
     */
    var viewerToRestore by mutableStateOf<RestoredViewer?>(null)

    /** The viewer was opened by the camera's thumbnail button: closing it goes back to the camera. */
    var closeAppWithViewer = false

    fun closeViewer() {
        closeAppWithViewer = false
        viewerToRestore = null
        viewer = null
        viewerCurrentId = null
        viewerJumpTo = null
        viewerCopies = emptyList()
    }

    companion object {
        /**
         * Keeps the tab, the screens opened on top of it, the search text, the Photos selection and
         * the photo an open viewer shows when Android ends the process in the background, so coming back doesn't start
         * over on Photos. An open editor is kept with its unsaved edits. The memory reel is not:
         * it plays a live list.
         */
        val Saver: Saver<AppState, Any> = listSaver(
            save = { state ->
                val viewer = state.viewer?.let { session -> RestoredViewer.of(session, state.viewerCurrentId) }
                    ?: state.viewerToRestore
                // A file another app opened (id -1) isn't in the library: nothing to reopen.
                val editor = state.editing?.takeIf { it.id > 0 }?.let { RestoredEditor(it.id, false, state.editorDraft) }
                    ?: state.editingVideo?.takeIf { it.id > 0 }?.let { RestoredEditor(it.id, true, state.editorDraft) }
                    ?: state.editorToRestore
                val selection = state.photosSelection.takeIf { it.size <= MAX_SAVED_SELECTION }.orEmpty().joinToString(",")
                listOf(state.tab.name, state.searchQuery, viewer?.encode().orEmpty(), editor?.encode().orEmpty(), selection) +
                    state.stack.map(RouteCodec::encode)
            },
            restore = { saved ->
                AppState().apply {
                    tab = runCatching { Tab.valueOf(saved[0] as String) }.getOrDefault(Tab.Photos)
                    searchQuery = saved[1] as String
                    viewerToRestore = RestoredViewer.decode(saved.getOrNull(2) as? String)
                    editorToRestore = RestoredEditor.decode(saved.getOrNull(3) as? String)
                    photosSelection = (saved.getOrNull(4) as? String).orEmpty().split(',').mapNotNullTo(HashSet()) { it.toLongOrNull() }
                    saved.drop(5).mapNotNullTo(stack) { RouteCodec.decode(it as String) }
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
