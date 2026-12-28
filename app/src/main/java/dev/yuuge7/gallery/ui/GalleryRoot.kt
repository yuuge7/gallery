package dev.yuuge7.gallery.ui

import android.os.SystemClock
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import dev.yuuge7.gallery.ui.common.BarLabel
import kotlinx.coroutines.flow.first
import dev.yuuge7.gallery.OpenRequest
import dev.yuuge7.gallery.widget.PhotoWidgets
import dev.yuuge7.gallery.ui.editor.VideoEditorScreen
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.Photo
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.data.faces.FaceIndexWorker
import dev.yuuge7.gallery.data.search.LabelIndexWorker
import dev.yuuge7.gallery.data.library.MediaInfoWorker
import dev.yuuge7.gallery.ui.album.AlbumScreen
import dev.yuuge7.gallery.ui.album.TrashScreen
import dev.yuuge7.gallery.ui.duplicates.DuplicatesScreen
import dev.yuuge7.gallery.ui.places.PlacesScreen
import dev.yuuge7.gallery.ui.collections.CollectionsScreen
import dev.yuuge7.gallery.ui.common.ArchiveProgress
import dev.yuuge7.gallery.ui.common.LocalMediaActions
import dev.yuuge7.gallery.ui.common.rememberMediaActions
import dev.yuuge7.gallery.ui.editor.EditorScreen
import dev.yuuge7.gallery.ui.memories.StoryScreen
import dev.yuuge7.gallery.ui.people.PeopleScreen
import dev.yuuge7.gallery.ui.people.PersonScreen
import dev.yuuge7.gallery.ui.photos.PhotosScreen
import dev.yuuge7.gallery.ui.search.SearchScreen
import dev.yuuge7.gallery.ui.settings.SettingsScreen
import dev.yuuge7.gallery.ui.viewer.ViewerScreen
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@Composable
fun GalleryRoot(
    externalItem: MediaItem?,
    onExternalClose: () -> Unit,
    openRequest: OpenRequest? = null,
    locked: Boolean = false,
) {
    val container = LocalAppContainer.current
    val appState = rememberSaveable(saver = AppState.Saver) { AppState() }
    val actions = rememberMediaActions(container.media, appState.snackbar) { id ->
        // Only an open viewer follows; a stale target would make a later viewer jump.
        if (appState.viewer != null) appState.viewerJumpTo = id
    }

    CompositionLocalProvider(LocalAppState provides appState, LocalMediaActions provides actions) {
        Box(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
        ) {
            if (externalItem != null) {
                val session = remember {
                    ViewerSession(
                        flowOf(listOf(externalItem)), listOf(externalItem), externalItem.id,
                        if (locked) ViewerMode.Locked else ViewerMode.External,
                    )
                }
                ViewerScreen(session, onClosed = onExternalClose)
            } else {
                Library(appState, openRequest)
            }
            if (externalItem == null && appState.viewer == null && appState.story == null && appState.editing == null && appState.editingVideo == null) {
                ArchiveProgress(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 88.dp)
                )
            }
            SnackbarHost(
                appState.snackbar,
                // Over an editor's tools a bottom snackbar would hide Rotate/Flip or the trim bar; show it up top there.
                // Insets ignore visibility: the viewer hides the system bars when its controls hide, and
                // a snackbar that jumped with them would move away from under the finger tapping Undo.
                if (appState.editing != null || appState.editingVideo != null) {
                    Modifier
                        .align(Alignment.TopCenter)
                        .windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility)
                        .padding(top = 64.dp)
                } else {
                    Modifier
                        .align(Alignment.BottomCenter)
                        .windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility)
                        .padding(bottom = 88.dp)
                },
            )
        }
    }
}

@Composable
private fun Library(appState: AppState, openRequest: OpenRequest?) {
    val container = LocalAppContainer.current
    val context = LocalContext.current
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    var access by remember { mutableStateOf(mediaAccess(context)) }
    // Saveable: after process death on the permission screen the right button shows at once.
    var asked by rememberSaveable { mutableStateOf(false) }
    // Android stops showing the prompt after repeated denials; then only app settings can grant access.
    var blocked by rememberSaveable { mutableStateOf(false) }

    var askedAt by remember { mutableLongStateOf(0L) }
    var explainedBefore by remember { mutableStateOf(false) }
    fun explained() = activity != null &&
        ActivityCompat.shouldShowRequestPermissionRationale(activity, mediaPermissions().first())

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        asked = true
        access = mediaAccess(context)
        PhotoWidgets.refreshIfAccessChanged(context)
        blocked = access == MediaAccess.None &&
            promptBlocked(explainedBefore, explained(), SystemClock.elapsedRealtime() - askedAt)
        container.media.refresh()
    }
    fun requestAccess() {
        explainedBefore = explained()
        askedAt = SystemClock.elapsedRealtime()
        launcher.launch(mediaPermissions())
    }
    LifecycleResumeEffect(Unit) {
        val now = mediaAccess(context)
        if (now != access) {
            access = now
            container.media.refresh()
            PhotoWidgets.refreshIfAccessChanged(context)
        }
        onPauseOrDispose { }
    }
    // Index at start and again whenever the library changes (new photo, edit, delete). The workers
    // are incremental and unique (KEEP), so a burst of changes costs at most one extra quick pass.
    // Only with full access: with limited access the rest of the library would look deleted.
    LaunchedEffect(access, settings.labelIndexing, settings.faceGrouping) {
        if (access != MediaAccess.Full) return@LaunchedEffect
        container.media.media.filterNotNull().debounce(2_000).collect {
            // Duplicates, places and text in photos.
            MediaInfoWorker.enqueue(context)
            if (settings.labelIndexing) LabelIndexWorker.enqueue(context)
            if (settings.faceGrouping) FaceIndexWorker.enqueue(context)
        }
    }
    LaunchedEffect(Unit) {
        // Not again after the user said no (restored after process death): the screen offers it.
        if (access == MediaAccess.None && !asked) requestAccess()
    }

    // Opened from a widget: show that photo once the library is read. Each tap is its own request
    // (the app may already be running); the last one handled is saved, so a rotation or a return
    // after process death doesn't open it again. An editor stays open on top, its work kept.
    var handled by rememberSaveable { mutableLongStateOf(0L) }
    LaunchedEffect(openRequest, access) {
        val request = openRequest ?: return@LaunchedEffect
        if (request.token == handled || access == MediaAccess.None) return@LaunchedEffect
        var all = container.media.media.filterNotNull().first()
        handled = request.token
        if (all.none { it.id == request.mediaId }) {
            // A shot the camera saved a moment ago may not be read yet (or still be pending): read again.
            container.media.refresh()
            withTimeoutOrNull(5_000) {
                container.media.media.filterNotNull().first { list -> list.any { it.id == request.mediaId } }
            }?.let { all = it }
        }
        val item = all.firstOrNull { it.id == request.mediaId } ?: run {
            // Deleted or moved since the widget drew it: say so rather than open nothing. With
            // access to selected photos only, it may just not be one of them.
            appState.snackbar.showSnackbar(
                if (access == MediaAccess.Partial) "That photo isn't one of the photos Gallery may see"
                else "That photo is no longer on this device"
            )
            return@LaunchedEffect
        }
        val timeline = container.timeline.filterNotNull().first()
        if (timeline.any { it.id == item.id }) appState.openViewer(container.timeline, timeline, item)
        else appState.openViewer(container.media.media, all, item)
        appState.closeAppWithViewer = request.review
    }

    // A viewer that was open when Android ended the process: open it again on the same photo, if
    // that is still there. An opened widget photo (above) wins.
    LaunchedEffect(access) {
        val restore = appState.viewerToRestore ?: return@LaunchedEffect
        if (access == MediaAccess.None) return@LaunchedEffect
        if (restore.trash) {
            val trash = container.media.trash.filterNotNull().first()
            val item = trash.firstOrNull { it.id == restore.id }
            if (appState.viewerToRestore == restore && appState.viewer == null && item != null) {
                appState.openViewer(container.media.trash, trash, item, ViewerMode.Trash)
            }
        } else {
            val all = container.media.media.filterNotNull().first()
            val timeline = container.timeline.filterNotNull().first()
            val item = all.firstOrNull { it.id == restore.id }
            if (appState.viewerToRestore == restore && appState.viewer == null && item != null) {
                if (timeline.any { it.id == item.id }) appState.openViewer(container.timeline, timeline, item)
                else appState.openViewer(container.media.media, all, item)
            }
        }
        appState.viewerToRestore = null
    }

    // An editor that was open when Android ended the process: open it again with its unsaved edits.
    LaunchedEffect(access) {
        val restore = appState.editorToRestore ?: return@LaunchedEffect
        if (access == MediaAccess.None) return@LaunchedEffect
        val item = container.media.media.filterNotNull().first().firstOrNull { it.id == restore.id }
        if (appState.editorToRestore == restore && appState.editing == null && appState.editingVideo == null && item != null) {
            appState.editorDraft = restore.draft
            if (restore.video) appState.editingVideo = item else appState.editing = item
        }
        appState.editorToRestore = null
    }

    if (access == MediaAccess.None) {
        PermissionScreen(askedBefore = asked, blocked = blocked, onRequest = ::requestAccess)
        return
    }

    // Declared before the screens so a screen's own back handling (clearing a selection) wins.
    BackHandler(enabled = appState.stack.isNotEmpty()) { appState.pop() }
    BackHandler(enabled = appState.stack.isEmpty() && appState.tab != Tab.Photos) { appState.tab = Tab.Photos }
    BackHandler(enabled = appState.stack.isEmpty() && appState.tab == Tab.Photos && appState.photosSelection.isNotEmpty()) {
        appState.photosSelection = emptySet()
    }

    // A screen opened on top replaces the one under it: scroll positions and the like are kept here
    // until it is back, and dropped once a screen is closed.
    val screens = rememberSaveableStateHolder()
    val openScreens = appState.stack.map(RouteCodec::encode)
    val keptScreens = remember { HashSet<String>() }
    LaunchedEffect(openScreens) {
        (keptScreens - openScreens.toSet()).forEach(screens::removeState)
        keptScreens.clear()
        keptScreens += openScreens
    }

    Box(Modifier.fillMaxSize()) {
        val editorOpen = appState.editing != null || appState.editingVideo != null
        AnimatedContent(
            targetState = appState.stack.lastOrNull(),
            modifier = Modifier.hiddenFromAccessibility(editorOpen || appState.viewer != null || appState.story != null),
            transitionSpec = {
                val forward = (targetState != null && initialState == null) ||
                    (targetState != null && appState.stack.size > 1 && appState.stack.last() == targetState)
                if (forward) {
                    (slideInHorizontally(tween(250)) { it / 5 } + fadeIn(tween(250))) togetherWith fadeOut(tween(150))
                } else {
                    fadeIn(tween(200)) togetherWith (slideOutHorizontally(tween(250)) { it / 5 } + fadeOut(tween(200)))
                }
            },
            label = "route",
        ) { route ->
            screens.SaveableStateProvider(route?.let(RouteCodec::encode) ?: "tabs") {
                when (route) {
                    null -> Tabs(appState, partial = access == MediaAccess.Partial, ::requestAccess)
                    is Route.Album -> AlbumScreen(route.source)
                    Route.Trash -> TrashScreen()
                    Route.Settings -> SettingsScreen()
                    is Route.Person -> PersonScreen(route.personId)
                    Route.Duplicates -> DuplicatesScreen()
                    Route.Places -> PlacesScreen()
                }
            }
        }

        // The reel sits under the viewer: a photo opened from it comes back to the reel on close.
        appState.story?.let { memory ->
            key(memory.key) {
                val library by container.media.media.collectAsStateWithLifecycle()
                val storyItems = remember(library, memory) { library?.let { liveItems(it, memory.items) } ?: memory.items }
                Box(Modifier.fillMaxSize().hiddenFromAccessibility(editorOpen || appState.viewer != null)) {
                    StoryScreen(
                        memory,
                        items = storyItems,
                        held = appState.viewer != null,
                        onOpen = { item ->
                            val list = container.timeline.value?.takeIf { all -> all.any { it.id == item.id } }
                            if (list != null) appState.openViewer(container.timeline, list, item)
                            else appState.openViewer(liveItems(container.media.media, memory.items), memory.items, item)
                        },
                        onClose = { appState.story = null },
                    )
                }
            }
        }
        appState.viewer?.let { session ->
            key(session) {
                Box(Modifier.fillMaxSize().hiddenFromAccessibility(editorOpen)) {
                    ViewerScreen(session, onClosed = {
                        val backToCamera = appState.closeAppWithViewer
                        appState.closeViewer()
                        if (backToCamera) activity?.finish()
                    })
                }
            }
        }
        appState.editingVideo?.let { item ->
            key(item.id) {
                VideoEditorScreen(item, draft = appState.editorDraft, onDraft = { appState.editorDraft = it }) { savedId ->
                    appState.closeEditor()
                    if (savedId != null) appState.copySaved(savedId, item.id)
                }
            }
        }
        appState.editing?.let { item ->
            key(item.id) {
                EditorScreen(item, draft = appState.editorDraft, onDraft = { appState.editorDraft = it }) { savedId ->
                    appState.closeEditor()
                    if (savedId != null) appState.copySaved(savedId, item.id)
                }
            }
        }
    }
}

/** What an open viewer, story or editor covers must not be reachable with TalkBack or switch access. */
private fun Modifier.hiddenFromAccessibility(hidden: Boolean): Modifier =
    if (hidden) clearAndSetSemantics { } else this

@Composable
private fun Tabs(appState: AppState, partial: Boolean, onManageAccess: () -> Unit) {
    val scope = rememberCoroutineScope()
    val navBar: @Composable () -> Unit = {
        NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
            TabItem(appState, Tab.Photos, "Photos", Icons.Filled.Photo, Icons.Outlined.Photo) {
                if (appState.tab == Tab.Photos) scope.launch { appState.photosGrid.animateScrollToItem(0) }
            }
            TabItem(appState, Tab.Collections, "Collections", Icons.Filled.PhotoLibrary, Icons.Outlined.PhotoLibrary)
            TabItem(appState, Tab.People, "People", Icons.Filled.People, Icons.Outlined.People)
            TabItem(appState, Tab.Search, "Search", Icons.Filled.Search, Icons.Outlined.Search)
        }
    }
    rememberSaveableStateHolder().SaveableStateProvider(appState.tab.name) {
        when (appState.tab) {
            Tab.Photos -> PhotosScreen(partial, onManageAccess, navBar)
            Tab.Collections -> CollectionsScreen(navBar)
            Tab.People -> PeopleScreen(partial, navBar)
            Tab.Search -> SearchScreen(navBar)
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.TabItem(
    appState: AppState,
    tab: Tab,
    label: String,
    selectedIcon: ImageVector,
    icon: ImageVector,
    onReselect: () -> Unit = {},
) {
    val selected = appState.tab == tab
    NavigationBarItem(
        selected = selected,
        onClick = { if (selected) onReselect() else appState.tab = tab },
        icon = { Icon(if (selected) selectedIcon else icon, contentDescription = null) },
        label = { BarLabel(label, style = LocalTextStyle.current) },
    )
}
