package dev.yuuge7.gallery.ui.editor

import android.content.ContentUris
import android.graphics.Color as AndroidColor
import android.view.SurfaceView
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.Mp4TimestampData
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.InAppMp4Muxer
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.data.formatDuration
import dev.yuuge7.gallery.ui.LocalAppContainer
import dev.yuuge7.gallery.ui.common.ConfirmDialog
import dev.yuuge7.gallery.ui.common.LocalMediaActions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume

private const val TAG = "VideoEditorScreen"
private const val EXPORT_PREFIX = "video-edit-"

/** Shortest clip the editor makes. */
private const val MIN_CLIP_MS = 500L

/**
 * Trim a video and/or remove its sound. Always saves a new file next to the original; the
 * original is never changed.
 */
@OptIn(UnstableApi::class)
@Composable
fun VideoEditorScreen(
    item: MediaItem,
    /** Trim and mute chosen before Android ended the process ([VideoDraft]); null for a fresh start. */
    draft: String? = null,
    /** The current choices, each time they change, for the app to keep if the process is ended. */
    onDraft: (String) -> Unit = {},
    onClose: (savedId: Long?) -> Unit,
) {
    val context = LocalContext.current
    val container = LocalAppContainer.current
    val actions = LocalMediaActions.current
    val scope = rememberCoroutineScope()

    val player = remember {
        ExoPlayer.Builder(context)
            // As in the viewer: music pauses for the preview, and it pauses when headphones come out.
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                setMediaItem(ExoMediaItem.fromUri(item.uri))
                prepare()
            }
    }
    var duration by remember { mutableLongStateOf(item.durationMs.coerceAtLeast(0)) }
    val restored = remember { VideoDraft.decode(draft) }
    var start by remember { mutableFloatStateOf(restored?.start ?: 0f) }
    var end by remember { mutableFloatStateOf(restored?.end ?: 1f) }
    var mute by remember { mutableStateOf(restored?.mute ?: false) }
    LaunchedEffect(start, end, mute) { onDraft(VideoDraft(start, end, mute).encode()) }
    var playing by remember { mutableStateOf(false) }
    var position by remember { mutableLongStateOf(0L) }
    var progress by remember { mutableStateOf<Float?>(null) }
    var failed by remember { mutableStateOf<String?>(null) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var previewError by remember { mutableStateOf(false) }
    var transformer by remember { mutableStateOf<Transformer?>(null) }
    var saveJob by remember { mutableStateOf<Job?>(null) }
    // The export is done and the copy is being written into the library: too late to cancel.
    var copying by remember { mutableStateOf(false) }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY && player.duration > 0) duration = player.duration
                // The range reaches the end of the video: loop there too.
                if (playbackState == Player.STATE_ENDED && duration > 0) player.seekTo((start * duration).toLong())
            }

            override fun onPlayerError(error: PlaybackException) {
                // A black preview alone wouldn't say why; saving would fail the same way.
                previewError = true
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
            transformer?.cancel()
        }
    }
    // An export cut short when Android ended the process leaves its file behind, as big as the video.
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            context.cacheDir.listFiles { f -> f.name.startsWith(EXPORT_PREFIX) }?.forEach { it.delete() }
        }
    }
    val view = LocalView.current
    val busy = playing || progress != null
    DisposableEffect(busy) {
        view.keepScreenOn = busy
        onDispose { view.keepScreenOn = false }
    }
    // Home or screen off: the preview must not keep playing with nothing on screen to stop it.
    LifecycleResumeEffect(player) {
        onPauseOrDispose { player.pause() }
    }
    val startMs = (start * duration).toLong()
    val endMs = (end * duration).toLong()
    // A video shorter than MIN_CLIP_MS can still lose its sound.
    val minClipMs = minOf(MIN_CLIP_MS, duration)
    val changed = start > 0.001f || end < 0.999f || mute

    // Preview loops inside the chosen range.
    LaunchedEffect(playing, startMs, endMs) {
        while (true) {
            position = player.currentPosition
            if (playing && (position >= endMs || position < startMs - 250)) {
                player.seekTo(startMs)
            }
            delay(50)
        }
    }
    LaunchedEffect(mute) { player.volume = if (mute) 0f else 1f }

    fun close() {
        if (progress != null) return
        if (changed) confirmDiscard = true else onClose(null)
    }
    BackHandler { close() }

    fun save() {
        player.pause()
        val out = File(context.cacheDir, "$EXPORT_PREFIX${System.nanoTime()}.mp4")
        progress = 0f
        saveJob = scope.launch {
            val uri = try {
                val error = export(context, item, startMs, endMs, mute, out, onStart = { transformer = it }) { p -> progress = p }
                transformer = null
                if (error != null) {
                    progress = null
                    failed = error
                    return@launch
                }
                // Not cancellable: a cancel now would still leave the published copy behind, unannounced.
                copying = true
                withContext(NonCancellable) { container.media.saveEditedVideo(item, out) }
            } finally {
                copying = false
                out.delete()
            }
            progress = null
            if (uri == null) {
                failed = "Couldn't save the video"
                return@launch
            }
            actions.message("Saved as a copy")
            onClose(ContentUris.parseId(uri))
        }
    }

    MaterialTheme(colorScheme = EditorColors) {
        // A Surface takes the touches it gets: one on an empty spot must not reach the viewer's
        // buttons underneath (Delete sits right there).
        Surface(color = Color.Black, modifier = Modifier.fillMaxSize()) {
            Column(
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
            ) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { close() }) { Icon(Icons.Filled.Close, "Close", tint = Color.White) }
                    Text("Edit video", color = Color.White, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Button(onClick = { save() }, enabled = changed && progress == null && duration > 0 && endMs - startMs >= minClipMs) {
                        Text("Save copy")
                    }
                    Spacer(Modifier.width(8.dp))
                }
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    AndroidView(
                        factory = { ctx ->
                            PlayerView(ctx).apply {
                                useController = false
                                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                                setShutterBackgroundColor(AndroidColor.BLACK)
                                this.player = player
                                // Above the surface of the viewer waiting underneath.
                                (videoSurfaceView as? SurfaceView)?.setZOrderMediaOverlay(true)
                            }
                        },
                        onRelease = { it.player = null },
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (previewError) {
                        Text(
                            "Can't play this video",
                            color = Color.White,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
                                .padding(horizontal = 20.dp, vertical = 16.dp),
                        )
                    }
                }
                Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = {
                            if (player.isPlaying) player.pause() else {
                                if (player.currentPosition !in startMs until endMs) player.seekTo(startMs)
                                player.play()
                            }
                        }) {
                            Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (playing) "Pause" else "Play", tint = Color.White)
                        }
                        Text(
                            "${formatDuration(startMs)} – ${formatDuration(endMs)}  ·  ${formatDuration(endMs - startMs)}",
                            color = Color.White,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    RangeSlider(
                        value = start..end,
                        onValueChange = { r ->
                            val minFraction = if (duration > 0) minClipMs.toFloat() / duration else 0f
                            if (r.endInclusive - r.start >= minFraction) {
                                if (r.start != start) player.seekTo((r.start * duration).toLong())
                                else if (r.endInclusive != end) player.seekTo((r.endInclusive * duration).toLong())
                                start = r.start
                                end = r.endInclusive
                            }
                        },
                        enabled = duration > 0 && progress == null,
                        // The handles sit near the screen edges, where a swipe would otherwise go back.
                        modifier = Modifier.systemGestureExclusion(),
                    )
                    Text("Drag the ends to trim", color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = mute,
                            onClick = { mute = !mute },
                            label = { Text(if (mute) "Sound removed" else "Remove sound") },
                            leadingIcon = {
                                Icon(if (mute) Icons.AutoMirrored.Outlined.VolumeOff else Icons.AutoMirrored.Outlined.VolumeUp, null)
                            },
                        )
                    }
                }
            }
        }

        progress?.let { p ->
            AlertDialog(
                onDismissRequest = {},
                title = { Text("Saving video") },
                text = {
                    Column {
                        LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(8.dp))
                        Text(if (copying) "Adding to your library…" else "${(p * 100).toInt()}%")
                    }
                },
                confirmButton = {},
                dismissButton = {
                    if (!copying) TextButton(onClick = {
                        // Cancelling the save stops the export too (see export's cancellation).
                        saveJob?.cancel()
                        saveJob = null
                        transformer = null
                        progress = null
                    }) { Text("Cancel") }
                },
            )
        }
        failed?.let { text ->
            AlertDialog(
                onDismissRequest = { failed = null },
                title = { Text("Can't save") },
                text = { Text(text) },
                confirmButton = { TextButton(onClick = { failed = null }) { Text("OK") } },
            )
        }
        if (confirmDiscard) {
            ConfirmDialog(
                title = "Discard edits?",
                text = "Your changes to this video won't be saved.",
                confirm = "Discard",
                onDismiss = { confirmDiscard = false },
                onConfirm = {
                    confirmDiscard = false
                    onClose(null)
                },
            )
        }
    }
}

/**
 * Exports [item] trimmed to [startMs]..[endMs], without sound when [mute], into [out], which says it
 * was recorded when [item] was. Returns null on success, else a message. Must run on the main thread
 * (Transformer's own looper).
 */
@OptIn(UnstableApi::class)
private suspend fun export(
    context: android.content.Context,
    item: MediaItem,
    startMs: Long,
    endMs: Long,
    mute: Boolean,
    out: File,
    onStart: (Transformer) -> Unit,
    onProgress: (Float) -> Unit,
): String? {
    val media = ExoMediaItem.Builder()
        .setUri(item.uri)
        .setClippingConfiguration(
            ExoMediaItem.ClippingConfiguration.Builder().setStartPositionMs(startMs).setEndPositionMs(endMs).build()
        )
        .build()
    val edited = EditedMediaItem.Builder(media).setRemoveAudio(mute).build()
    var done = false
    val scope = kotlinx.coroutines.MainScope()
    return try {
        suspendCancellableCoroutine { cont ->
            val transformer = Transformer.Builder(context)
                .setMuxerFactory(
                    InAppMp4Muxer.Factory { metadata ->
                        if (item.dateTaken > 0) {
                            metadata.removeAll { it is Mp4TimestampData }
                            val taken = Mp4TimestampData.unixTimeToMp4TimeSeconds(item.dateTaken)
                            metadata.add(Mp4TimestampData(taken, taken))
                        }
                    }
                )
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        done = true
                        if (cont.isActive) cont.resume(null)
                    }

                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        done = true
                        Log.w(TAG, "Export failed: ${exportException.errorCodeName}", exportException)
                        if (cont.isActive) cont.resume("This video couldn't be converted, so no copy was saved.")
                    }
                })
                .build()
            onStart(transformer)
            cont.invokeOnCancellation { transformer.cancel() }
            transformer.start(edited, out.absolutePath)
            scope.launch {
                val holder = ProgressHolder()
                while (!done) {
                    if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress / 100f)
                    delay(200)
                }
            }
        }
    } finally {
        scope.cancel()
    }
}

/** What the video editor keeps across process death: the trim range (fractions) and mute. */
internal data class VideoDraft(val start: Float, val end: Float, val mute: Boolean) {
    fun encode(): String = "$start,$end,${if (mute) 1 else 0}"

    companion object {
        fun decode(value: String?): VideoDraft? {
            val p = value?.split(',') ?: return null
            if (p.size != 3) return null
            val start = p[0].toFloatOrNull() ?: return null
            val end = p[1].toFloatOrNull() ?: return null
            if (!(start >= 0f && end <= 1f && start < end)) return null
            return VideoDraft(start, end, p[2] == "1")
        }
    }
}
