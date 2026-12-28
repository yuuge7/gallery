package dev.yuuge7.gallery.ui.viewer

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.outlined.MotionPhotosPause
import androidx.compose.material.icons.outlined.MotionPhotosOn
import androidx.compose.runtime.produceState
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import dev.yuuge7.gallery.data.MotionPhoto
import dev.yuuge7.gallery.ui.common.BarLabel
import java.io.File
import android.net.Uri
import dev.yuuge7.gallery.ui.albums.AlbumPickerSheet
import androidx.compose.material.icons.outlined.PhotoAlbum
import android.graphics.Color as AndroidColor
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Photo
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Slideshow
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.size.Precision
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.data.thumb
import dev.yuuge7.gallery.data.formatDuration
import dev.yuuge7.gallery.ui.LocalAppContainer
import dev.yuuge7.gallery.ui.LocalAppState
import dev.yuuge7.gallery.ui.Tab
import dev.yuuge7.gallery.ui.ViewerMode
import dev.yuuge7.gallery.ui.ViewerSession
import dev.yuuge7.gallery.ui.withCopies
import dev.yuuge7.gallery.ui.common.ConfirmDialog
import dev.yuuge7.gallery.ui.common.FolderPickerSheet
import dev.yuuge7.gallery.ui.common.BarShade
import dev.yuuge7.gallery.ui.common.LightSystemBarIcons
import dev.yuuge7.gallery.ui.common.TopBarScrim
import dev.yuuge7.gallery.ui.common.LocalMediaActions
import dev.yuuge7.gallery.ui.common.MediaActions
import dev.yuuge7.gallery.ui.common.TextInputDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun ViewerScreen(session: ViewerSession, onClosed: () -> Unit) {
    val appState = LocalAppState.current
    val actions = LocalMediaActions.current
    val container = LocalAppContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    val loaded by session.items.collectAsState(initial = session.initial)
    val library by container.media.media.collectAsState()
    val copies = appState.viewerCopies
    val items = remember(loaded, library, copies) { withCopies(loaded ?: session.initial, library, copies) }
    val currentItems by rememberUpdatedState(items)

    val startIndex = remember { session.initial.indexOfFirst { it.id == session.startId }.coerceAtLeast(0) }
    val pager = rememberPagerState(initialPage = startIndex) { items.size }
    var currentId by remember { mutableLongStateOf(session.startId) }
    val current = items.firstOrNull { it.id == currentId } ?: items.getOrNull(pager.currentPage.coerceAtMost(items.lastIndex))
    // Gesture handlers keep the lambdas of the composition they started in: read the item via this.
    val latestCurrent by rememberUpdatedState(current)

    var chrome by remember { mutableStateOf(true) }
    var slideshow by remember { mutableStateOf(false) }
    var showDetails by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    val settings by container.settings.settings.collectAsState()
    var folderPicker by remember { mutableStateOf<Boolean?>(null) } // move?
    var renaming by remember { mutableStateOf(false) }
    var albumPicker by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    // The item a dialog or sheet was opened for. It acts on that item, never on a neighbour that
    // became current because the item left the list (trash emptied, deleted by another app).
    var actionTargetId by remember { mutableLongStateOf(-1L) }
    val actionTarget = items.firstOrNull { it.id == actionTargetId }
    val dialogOpen = folderPicker != null || renaming || albumPicker || confirmDelete
    LaunchedEffect(dialogOpen, actionTarget == null) {
        if (dialogOpen && actionTarget == null) {
            folderPicker = null
            renaming = false
            albumPicker = false
            confirmDelete = false
        }
    }

    // Entry / exit animation: grows out of the grid cell, shrinks back into it.
    val progress = remember { Animatable(0f) }
    var heroFrom by remember { mutableStateOf(appState.thumbBounds[session.startId]) }
    var closing by remember { mutableStateOf(false) }
    var drag by remember { mutableStateOf(Offset.Zero) }
    // Not `drag == Offset.Zero`: Offset compares float bits, and -0f (from scaling a negative
    // drag by 0) is not 0f. That left the pager locked after a small upward drag.
    val dragging = abs(drag.x) > 0.5f || abs(drag.y) > 0.5f
    val dragAnim = remember { Animatable(0f) }

    val zoomStates = remember { HashMap<Long, ZoomState>() }
    fun zoomOf(id: Long) = zoomStates.getOrPut(id) { ZoomState() }
    val currentZoomed = current?.let { zoomOf(it.id).isZoomed } ?: false

    // A keyboard left open by the screen underneath (e.g. Search) would cover the bottom actions.
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        keyboard?.hide()
        progress.animateTo(1f, tween(300, easing = FastOutSlowInEasing))
    }

    /** [toPhotos]: after "Show in Photos"; [leaving]: an album or another tab goes away under the viewer. */
    fun close(toPhotos: Boolean = false, leaving: Boolean = false) {
        if (closing) return
        closing = true
        slideshow = false
        scope.launch {
            if (toPhotos) {
                // The Photos grid comes up under the viewer and scrolls to the item; shrink into its
                // cell once it is there. Leaving an album also slides that screen away first.
                withTimeoutOrNull(1_000) { snapshotFlow { appState.photosRevealId }.first { it == null } }
                // Grid never got to it (still loading): don't let a late reveal yank the grid later.
                appState.photosRevealId = null
                delay(if (leaving) 280 else 32)
            }
            heroFrom = latestCurrent?.let { appState.thumbBounds[it.id] }
            progress.animateTo(0f, tween(260, easing = FastOutSlowInEasing))
            onClosed()
        }
    }

    // Follow the pager.
    LaunchedEffect(pager) {
        snapshotFlow { pager.currentPage }.collect { page ->
            currentItems.getOrNull(page)?.let {
                currentId = it.id
                appState.viewerCurrentId = it.id
            }
        }
    }
    // Follow list changes: deletions, favorites, a freshly saved edit. Also a jump target set after
    // the list already changed (a move into Download/ reports its new item once the worker is done).
    LaunchedEffect(items, appState.viewerJumpTo) {
        if (items.isEmpty()) {
            if (loaded != null) close()
            return@LaunchedEffect
        }
        val jump = appState.viewerJumpTo
        val jumpIdx = jump?.let { id -> items.indexOfFirst { it.id == id } } ?: -1
        if (jumpIdx >= 0) {
            appState.viewerJumpTo = null
            pager.scrollToPage(jumpIdx)
            currentId = items[jumpIdx].id
            appState.viewerCurrentId = currentId
            return@LaunchedEffect
        }
        val idx = items.indexOfFirst { it.id == currentId }
        if (idx >= 0) {
            if (idx != pager.currentPage) pager.scrollToPage(idx)
        } else {
            val fallback = items[pager.currentPage.coerceIn(0, items.lastIndex)]
            currentId = fallback.id
            appState.viewerCurrentId = fallback.id
        }
    }

    // ---- Video ----
    val player = remember {
        ExoPlayer.Builder(context)
            // Takes audio focus (music pauses, calls interrupt) and pauses when headphones come out.
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
    }
    var playing by remember { mutableStateOf(false) }
    var firstFrame by remember { mutableStateOf(false) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var muted by remember { mutableStateOf(false) }
    var videoError by remember { mutableStateOf(false) }
    // A motion photo's moment playing over the still.
    var motionPlaying by remember { mutableStateOf(false) }
    LaunchedEffect(slideshow) {
        if (!slideshow) return@LaunchedEffect
        chrome = false
        while (slideshow) {
            delay(4000)
            // A video plays to its end first; a paused or broken one doesn't hold the show up.
            while (player.isPlaying) delay(250)
            // The list as it is now: items can be deleted or added while the slideshow runs.
            val next = pager.currentPage + 1
            if (next >= currentItems.size) {
                slideshow = false
                chrome = true
            } else {
                try {
                    pager.animateScrollToPage(next)
                } catch (_: CancellationException) {
                    // A swipe took over: the show goes on from the photo it lands on.
                    ensureActive()
                }
            }
        }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }

            override fun onPlayerError(error: PlaybackException) {
                if (motionPlaying) motionPlaying = false else videoError = true
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                // A motion photo plays once, then the still is back.
                if (playbackState == Player.STATE_ENDED && motionPlaying) motionPlaying = false
            }

            override fun onRenderedFirstFrame() {
                firstFrame = true
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    LaunchedEffect(current?.id) {
        firstFrame = false
        videoError = false
        position = 0
        duration = current?.durationMs ?: 0
        if (current?.isVideo == true) {
            player.setMediaItem(ExoMediaItem.fromUri(current.uri))
            player.prepare()
            player.playWhenReady = true
        } else {
            player.stop()
            player.clearMediaItems()
        }
    }
    // ---- Motion photos: the short video stored in the photo's file ----
    // Tagged with its item: right after a swipe the state still holds the previous photo's clip, which
    // must not play over the new one.
    val motionOf by produceState<Pair<Long, File>?>(null, current?.id, current?.dateModified) {
        value = null
        val item = current ?: return@produceState
        if (!item.isVideo && item.externalUri == null) value = MotionPhoto.video(context, item)?.let { item.id to it }
    }
    val motionFile = motionOf?.takeIf { it.first == current?.id }?.second
    LaunchedEffect(current?.id, motionFile) {
        motionPlaying = motionFile != null && settings.motionAutoplay && !slideshow
    }
    LaunchedEffect(motionPlaying, motionFile) {
        val file = motionFile
        if (current?.isVideo == true) return@LaunchedEffect
        if (!motionPlaying || file == null) {
            player.stop()
            player.clearMediaItems()
            return@LaunchedEffect
        }
        firstFrame = false
        player.setMediaItem(ExoMediaItem.fromUri(Uri.fromFile(file)))
        player.volume = if (muted) 0f else 1f
        player.prepare()
        player.playWhenReady = true
    }
    LaunchedEffect(currentZoomed) { if (currentZoomed) motionPlaying = false }

    LaunchedEffect(playing) {
        while (playing) {
            position = player.currentPosition
            if (player.duration > 0) duration = player.duration
            delay(200)
        }
        position = player.currentPosition
    }
    LifecycleResumeEffect(player) {
        onPauseOrDispose {
            player.pause()
            // A paused motion clip would cover the photo with a frozen frame after returning.
            motionPlaying = false
        }
    }
    val view = LocalView.current
    DisposableEffect(playing, slideshow) {
        view.keepScreenOn = playing || slideshow
        onDispose { view.keepScreenOn = false }
    }

    // ---- System bars: light icons on black, hidden with the chrome ----
    val activity = LocalActivity.current
    val window = activity?.window
    LightSystemBarIcons()
    DisposableEffect(window) {
        onDispose { window?.let { WindowCompat.getInsetsController(it, it.decorView).show(WindowInsetsCompat.Type.systemBars()) } }
    }
    LaunchedEffect(chrome, window) {
        if (window == null) return@LaunchedEffect
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (chrome) controller.show(WindowInsetsCompat.Type.systemBars())
        else controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    BackHandler { close() }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val box = Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
        val dragFraction = (abs(drag.y) / (box.height * 0.5f)).coerceIn(0f, 1f)
        val dragScale = 1f - 0.25f * dragFraction
        val heroActive = heroFrom != null && progress.value < 1f
        val fadeOnly = heroFrom == null

        fun displayedRect(item: MediaItem): Rect {
            val fit = ZoomState.fitSize(box, item.aspectRatio) * dragScale
            val center = Offset(box.width / 2 + drag.x, box.height / 2 + drag.y)
            return Rect(center - Offset(fit.width / 2, fit.height / 2), fit)
        }

        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = progress.value * (1f - dragFraction) }
                .background(Color.Black)
        )

        if (items.isNotEmpty()) {
            HorizontalPager(
                state = pager,
                key = { items.getOrNull(it)?.id ?: it },
                beyondViewportPageCount = 1,
                userScrollEnabled = !currentZoomed && !dragging && !closing,
                pageSpacing = 16.dp,
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(pager) {
                        // A press stops the pager's settle animation, and a plain tap doesn't fling
                        // it again: it would stay between two photos. Finish the settle on release.
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            do {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                            } while (event.changes.any { it.pressed })
                            scope.launch {
                                // Give a fling from this release the chance to start first.
                                repeat(2) { withFrameNanos { } }
                                if (!pager.isScrollInProgress && abs(pager.currentPageOffsetFraction) > 0.001f) {
                                    pager.animateScrollToPage(pager.currentPage)
                                }
                            }
                        }
                    }
                    .graphicsLayer {
                        alpha = when {
                            heroActive -> 0f
                            fadeOnly -> progress.value
                            else -> 1f
                        }
                        val s = dragScale * (if (fadeOnly) 0.92f + 0.08f * progress.value else 1f)
                        scaleX = s
                        scaleY = s
                        translationX = drag.x
                        translationY = drag.y
                    },
            ) { page ->
                val item = items.getOrNull(page) ?: return@HorizontalPager
                val isCurrent = page == pager.currentPage
                val zoom = zoomOf(item.id)
                LaunchedEffect(isCurrent) { if (!isCurrent) zoom.snapReset() }
                val onTap = {
                    if (slideshow) slideshow = false
                    chrome = !chrome
                }
                val onVDrag: (Float) -> Unit = { dy -> drag = Offset(drag.x, drag.y + dy) }
                val onVDragEnd: (Float) -> Unit = { vy ->
                    val threshold = with(density) { 96.dp.toPx() }
                    when {
                        drag.y > threshold || vy > 2500f -> close()
                        else -> {
                            val swipedUp = drag.y < -threshold / 2 || vy < -2500f
                            if (swipedUp && session.mode != ViewerMode.Locked) showDetails = true
                            scope.launch {
                                val start = drag
                                try {
                                    dragAnim.snapTo(1f)
                                    dragAnim.animateTo(0f, tween(200)) { drag = start * value }
                                } finally {
                                    drag = Offset.Zero
                                }
                            }
                        }
                    }
                }
                if (item.isVideo) {
                    VideoPage(
                        item = item,
                        isCurrent = isCurrent,
                        player = player,
                        showPoster = !isCurrent || !firstFrame,
                        error = isCurrent && videoError,
                        zoom = zoom,
                        onTap = onTap,
                        onVDrag = onVDrag,
                        onVDragEnd = onVDragEnd,
                    )
                } else {
                    PhotoPage(
                        item, zoom, onTap, onVDrag, onVDragEnd,
                        motionPlayer = if (isCurrent && motionPlaying && motionFile != null) player else null,
                        motionShown = isCurrent && motionPlaying && motionFile != null && firstFrame,
                    )
                }
            }
        }

        if (heroActive && current != null) {
            val from = heroFrom!!
            val rect = lerpRect(from, displayedRect(current), progress.value)
            with(density) {
                AsyncImage(
                    model = current.thumb(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .offset { IntOffset(rect.left.roundToInt(), rect.top.roundToInt()) }
                        .size(rect.width.toDp(), rect.height.toDp())
                        .clipToBounds(),
                )
            }
        }

        val chromeVisible = chrome && !heroActive && !closing && !dragging && current != null
        AnimatedVisibility(
            visible = chromeVisible,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(150)),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            if (current != null) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .background(TopBarScrim)
                        .statusBarsPadding()
                        .padding(bottom = 24.dp)
                        .heightIn(min = 64.dp)
                ) {
                if (session.mode != ViewerMode.External && session.mode != ViewerMode.Locked && current.dateTaken > 0) {
                    val locale = LocalConfiguration.current.locales[0]
                    val (day, time) = remember(current.dateTaken, locale) { viewerTitle(context, current.dateTaken, locale) }
                    Column(
                        Modifier
                            .align(Alignment.Center)
                            // Clear of the buttons on both sides.
                            .padding(horizontal = 104.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        BarLabel(day, color = Color.White, style = MaterialTheme.typography.titleMedium)
                        BarLabel(time, color = Color.White.copy(alpha = 0.9f), style = MaterialTheme.typography.bodySmall)
                    }
                }
                Row(
                    Modifier
                        .align(Alignment.Center)
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { close() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White)
                    }
                    Spacer(Modifier.weight(1f))
                    if (motionFile != null && !current.isVideo) {
                        IconButton(onClick = { motionPlaying = !motionPlaying }) {
                            Icon(
                                if (motionPlaying) Icons.Outlined.MotionPhotosPause else Icons.Outlined.MotionPhotosOn,
                                if (motionPlaying) "Stop motion" else "Play motion",
                                tint = Color.White,
                            )
                        }
                    }
                    if (session.mode == ViewerMode.Normal) {
                        IconButton(onClick = { actions.setFavorite(listOf(current), !current.isFavorite) }) {
                            Icon(
                                if (current.isFavorite) Icons.Filled.Star else Icons.Outlined.StarBorder,
                                if (current.isFavorite) "Remove from favorites" else "Add to favorites",
                                tint = Color.White,
                            )
                        }
                        Box {
                            IconButton(onClick = { menuOpen = true }) {
                                Icon(Icons.Outlined.MoreVert, "More options", tint = Color.White)
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                if (current.bucketId !in settings.hiddenBuckets) {
                                    MenuItem("Show in Photos", Icons.Outlined.Photo) {
                                        menuOpen = false
                                        val leaving = appState.stack.isNotEmpty() || appState.tab != Tab.Photos
                                        appState.showInPhotos(current.id)
                                        close(toPhotos = true, leaving = leaving)
                                    }
                                }
                                MenuItem("Slideshow", Icons.Outlined.Slideshow) {
                                    menuOpen = false
                                    slideshow = true
                                }
                                if (!current.isVideo) {
                                    MenuItem("Use as", Icons.Outlined.Wallpaper) {
                                        menuOpen = false
                                        actions.useAs(current)
                                    }
                                }
                                MenuItem("Add to album", Icons.Outlined.PhotoAlbum) {
                                    menuOpen = false
                                    actionTargetId = current.id
                                    albumPicker = true
                                }
                                MenuItem("Copy to folder", Icons.Outlined.ContentCopy) {
                                    menuOpen = false
                                    actionTargetId = current.id
                                    folderPicker = false
                                }
                                MenuItem("Move to folder", Icons.AutoMirrored.Outlined.DriveFileMove) {
                                    menuOpen = false
                                    actionTargetId = current.id
                                    folderPicker = true
                                }
                                MenuItem("Rename", Icons.Outlined.DriveFileRenameOutline) {
                                    menuOpen = false
                                    actionTargetId = current.id
                                    renaming = true
                                }
                            }
                        }
                    }
                }
                }
            }
        }

        AnimatedVisibility(
            visible = chromeVisible,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(150)),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            if (current != null) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(BottomBarScrim)
                        .navigationBarsPadding()
                        .padding(top = 32.dp)
                ) {
                    if (current.isVideo) {
                        VideoControls(
                            playing = playing,
                            position = position,
                            duration = duration,
                            muted = muted,
                            onPlayPause = {
                                if (player.isPlaying) {
                                    player.pause()
                                } else {
                                    // An ended player ignores play(): start over, like every video player does.
                                    if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                                    player.play()
                                }
                            },
                            onSeek = { player.seekTo(it); position = it },
                            onMute = {
                                muted = !muted
                                player.volume = if (muted) 0f else 1f
                            },
                        )
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 72.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        when (session.mode) {
                            ViewerMode.Normal -> {
                                BottomAction(Icons.Outlined.Share, "Share") { actions.share(listOf(current)) }
                                BottomAction(Icons.Outlined.Tune, "Edit") {
                                    if (current.isVideo) {
                                        player.pause()
                                        appState.editingVideo = current
                                    } else {
                                        motionPlaying = false
                                        appState.editing = current
                                    }
                                }
                                BottomAction(Icons.Outlined.Info, "Info") { showDetails = true }
                                BottomAction(Icons.Outlined.Delete, "Delete") { actions.trash(listOf(current)) }
                            }
                            ViewerMode.Trash -> {
                                BottomAction(Icons.Outlined.RestoreFromTrash, "Restore") { actions.restore(listOf(current)) }
                                BottomAction(Icons.Outlined.Info, "Info") { showDetails = true }
                                BottomAction(Icons.Outlined.DeleteForever, "Delete") {
                                    actionTargetId = current.id
                                    confirmDelete = true
                                }
                            }
                            ViewerMode.External -> {
                                // A file:// link can't be handed to another app (Android blocks it).
                                if (MediaActions.canShare(current)) {
                                    BottomAction(Icons.Outlined.Share, "Share") { actions.share(listOf(current)) }
                                }
                                BottomAction(Icons.Outlined.Info, "Info") { showDetails = true }
                            }
                            // Above the lock screen: whoever holds the phone may look, nothing more.
                            ViewerMode.Locked -> Unit
                        }
                    }
                }
            }
        }
    }

    if (showDetails && current != null) {
        DetailsSheet(current) { showDetails = false }
    }
    folderPicker?.let { move ->
        val albums by container.media.albums.collectAsState()
        val target = actionTarget
        if (target != null) {
            FolderPickerSheet(
                albums = albums.filter { it.bucketId != target.bucketId },
                items = listOf(target),
                initialMove = move,
                onDismiss = { folderPicker = null },
                onPick = { path, doMove ->
                    folderPicker = null
                    if (doMove) actions.moveTo(listOf(target), path) else actions.copyTo(listOf(target), path)
                },
            )
        }
    }
    if (albumPicker && actionTarget != null) {
        AlbumPickerSheet(listOf(actionTarget), onDismiss = { albumPicker = false })
    }
    if (renaming && actionTarget != null) {
        TextInputDialog(
            title = "Rename",
            initial = actionTarget.baseName,
            confirm = "Rename",
            onDismiss = { renaming = false },
            error = { MediaActions.nameError(it) },
            onConfirm = {
                renaming = false
                actions.rename(actionTarget, it)
            },
        )
    }
    if (confirmDelete && actionTarget != null) {
        ConfirmDialog(
            title = "Delete permanently?",
            text = "This item will be deleted from your device. This can't be undone.",
            confirm = "Delete",
            onDismiss = { confirmDelete = false },
            onConfirm = {
                confirmDelete = false
                actions.deleteForever(listOf(actionTarget))
            },
        )
    }
}

private fun lerpRect(a: Rect, b: Rect, t: Float) = Rect(lerp(a.topLeft, b.topLeft, t), lerp(a.bottomRight, b.bottomRight, t))

@Composable
private fun PhotoPage(
    item: MediaItem,
    zoom: ZoomState,
    onTap: () -> Unit,
    onVDrag: (Float) -> Unit,
    onVDragEnd: (Float) -> Unit,
    /** Set while this photo's motion plays; [motionShown] once its first frame is on screen. */
    motionPlayer: ExoPlayer? = null,
    motionShown: Boolean = false,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    // A file that can't be decoded (damaged, unsupported) would otherwise be just a black page.
    var failed by remember(item.uri, item.dateModified) { mutableStateOf(false) }
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .clipToBounds()
            .viewerGestures(zoom, zoomEnabled = true, scope = scope, onTap = onTap, onVerticalDrag = onVDrag, onVerticalDragEnd = onVDragEnd)
    ) {
        zoom.setLayout(Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat()), item.aspectRatio)
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = zoom.scale
                    scaleY = zoom.scale
                    translationX = zoom.offset.x
                    translationY = zoom.offset.y
                }
        ) {
            // Thumbnail first (already in memory from the grid), then the screen-sized decode on top.
            AsyncImage(
                model = item.thumb(),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
            AsyncImage(
                model = remember(item.uri, item.dateModified) {
                    ImageRequest.Builder(context).data(item.uri).memoryCacheKey("full:${item.uri}:${item.dateModified}").build()
                },
                contentDescription = item.displayName,
                contentScale = ContentScale.Fit,
                onError = { failed = true },
                onSuccess = { failed = false },
                modifier = Modifier.fillMaxSize(),
            )
            // An animated picture would start over, out of step with the one under it.
            if (zoom.scale > 1.4f && item.mimeType != "image/gif") {
                AsyncImage(
                    model = remember(item.uri, item.dateModified) {
                        ImageRequest.Builder(context)
                            .data(item.uri)
                            .size(4096)
                            // Exact: inexact keeps the power-of-two subsample, which for a 108 MP photo
                            // is 6000×4500 (108 MB). Scaled to fit 4096 it is ~50 MB at most.
                            .precision(Precision.EXACT)
                            .memoryCacheKey("hi:${item.uri}:${item.dateModified}")
                            .build()
                    },
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (motionPlayer != null) MotionView(motionPlayer, Modifier.fillMaxSize().graphicsLayer { alpha = if (motionShown) 1f else 0f })
        }
        if (failed) ErrorBadge("Can't show this photo", Modifier.align(Alignment.Center))
    }
}

/** The video of a motion photo, drawn over the still; it never takes touches (the page's gestures do). */
@OptIn(UnstableApi::class)
@Composable
private fun MotionView(player: ExoPlayer, modifier: Modifier) {
    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                useController = false
                isClickable = false
                isFocusable = false
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                setShutterBackgroundColor(AndroidColor.TRANSPARENT)
                this.player = player
            }
        },
        update = { it.player = player },
        onRelease = { it.player = null },
        modifier = modifier,
    )
}

/** Centered message over a photo or video that can't be shown. */
@Composable
private fun ErrorBadge(text: String, modifier: Modifier = Modifier) {
    Column(
        modifier
            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
            .padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Outlined.ErrorOutline, null, tint = Color.White, modifier = Modifier.size(32.dp))
        Spacer(Modifier.height(8.dp))
        Text(text, color = Color.White, style = MaterialTheme.typography.bodyMedium)
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun VideoPage(
    item: MediaItem,
    isCurrent: Boolean,
    player: ExoPlayer,
    showPoster: Boolean,
    error: Boolean,
    zoom: ZoomState,
    onTap: () -> Unit,
    onVDrag: (Float) -> Unit,
    onVDragEnd: (Float) -> Unit,
) {
    val scope = rememberCoroutineScope()
    Box(Modifier.fillMaxSize()) {
        if (isCurrent) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        setShutterBackgroundColor(AndroidColor.TRANSPARENT)
                        this.player = player
                    }
                },
                update = { it.player = player },
                onRelease = { it.player = null },
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (showPoster) {
            AsyncImage(
                model = item.thumb(),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (error) {
            ErrorBadge("Can't play this video", Modifier.align(Alignment.Center))
        } else if (!isCurrent) {
            Box(
                Modifier
                    .align(Alignment.Center)
                    .size(64.dp)
                    .background(Color.Black.copy(alpha = 0.4f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.PlayArrow, null, tint = Color.White, modifier = Modifier.size(40.dp))
            }
        }
        // On top of the PlayerView so the view never steals gestures.
        Box(
            Modifier
                .fillMaxSize()
                .semantics { contentDescription = item.displayName }
                .viewerGestures(zoom, zoomEnabled = false, scope = scope, onTap = onTap, onVerticalDrag = onVDrag, onVerticalDragEnd = onVDragEnd)
        )
    }
}

private val BottomBarScrim = Brush.verticalGradient(0f to Color.Transparent, 0.2f to BarShade, 1f to BarShade)

@Composable
private fun VideoControls(
    playing: Boolean,
    position: Long,
    duration: Long,
    muted: Boolean,
    onPlayPause: () -> Unit,
    onSeek: (Long) -> Unit,
    onMute: () -> Unit,
) {
    var scrubbing by remember { mutableStateOf<Float?>(null) }
    var lastSeek by remember { mutableFloatStateOf(0f) }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onPlayPause) {
            Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (playing) "Pause" else "Play", tint = Color.White)
        }
        Text(formatDuration(position), color = Color.White, style = MaterialTheme.typography.labelMedium)
        Slider(
            value = scrubbing ?: if (duration > 0) position.toFloat() / duration else 0f,
            onValueChange = {
                scrubbing = it
                if (abs(it - lastSeek) > 0.01f) {
                    lastSeek = it
                    onSeek((it * duration).toLong())
                }
            },
            onValueChangeFinished = {
                scrubbing?.let { onSeek((it * duration).toLong()) }
                scrubbing = null
            },
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = Color.White,
                inactiveTrackColor = Color.White.copy(alpha = 0.3f),
            ),
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp)
                .semantics {
                    contentDescription = "Position in video"
                    stateDescription = "${formatDuration(position)} of ${formatDuration(duration)}"
                },
        )
        Text(formatDuration(duration), color = Color.White, style = MaterialTheme.typography.labelMedium)
        IconButton(onClick = onMute) {
            Icon(
                if (muted) Icons.AutoMirrored.Outlined.VolumeOff else Icons.AutoMirrored.Outlined.VolumeUp,
                if (muted) "Unmute" else "Mute",
                tint = Color.White,
            )
        }
    }
}

/**
 * "Dec 7" (or "Dec 7, 2024" in another year) and the time, like the viewer title of most gallery
 * apps. Field order follows [locale] ("7. Dez."), and the time the phone's 12/24-hour setting.
 */
private fun viewerTitle(context: android.content.Context, epochMs: Long, locale: java.util.Locale): Pair<String, String> {
    val zone = java.time.ZoneId.systemDefault()
    val at = java.time.Instant.ofEpochMilli(epochMs).atZone(zone)
    val sameYear = at.year == java.time.LocalDate.now(zone).year
    val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, if (sameYear) "MMMd" else "MMMdyyyy")
    val day = java.time.format.DateTimeFormatter.ofPattern(pattern, locale).format(at)
    val time = android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(epochMs))
    return day to time
}

@Composable
private fun BottomAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(
        Modifier
            .width(76.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = null, tint = Color.White)
        Spacer(Modifier.height(4.dp))
        BarLabel(label, color = Color.White)
    }
}

@Composable
private fun MenuItem(text: String, icon: ImageVector, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(text) },
        leadingIcon = { Icon(icon, null) },
        onClick = onClick,
    )
}
