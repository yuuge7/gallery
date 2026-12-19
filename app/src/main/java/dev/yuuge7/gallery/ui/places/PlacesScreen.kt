package dev.yuuge7.gallery.ui.places

import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Button
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dev.yuuge7.gallery.data.MediaSource
import dev.yuuge7.gallery.data.library.MediaInfoWorker
import dev.yuuge7.gallery.data.library.PlaceGroup
import dev.yuuge7.gallery.ui.LocalAppContainer
import dev.yuuge7.gallery.ui.LocalAppState
import dev.yuuge7.gallery.ui.Route
import dev.yuuge7.gallery.ui.common.Thumbnail
import dev.yuuge7.gallery.ui.grid.columnsFor
import dev.yuuge7.gallery.ui.openAppSettings

/** Towns photos were taken in, named from the bundled place list: no map, no network. */
@Composable
fun PlacesScreen() {
    val appState = LocalAppState.current
    val container = LocalAppContainer.current
    val context = LocalContext.current
    val places by container.library.places.collectAsStateWithLifecycle()
    val progress = rememberInfoProgress()
    fun locationReadable() =
        context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED
    var canReadLocation by remember { mutableStateOf(locationReadable()) }
    // Allowed in system settings and back: the screen must stop saying it isn't.
    LifecycleResumeEffect(Unit) {
        canReadLocation = locationReadable()
        onPauseOrDispose { }
    }
    // Photos scanned without it get their places now, not at the next start.
    LaunchedEffect(canReadLocation) { if (canReadLocation) MediaInfoWorker.enqueue(context) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { appState.pop() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                title = { Text("Places") },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
    ) { padding ->
        val widthDp = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp().value }
        if (places.isEmpty()) {
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(Icons.Outlined.Place, null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(56.dp))
                Spacer(Modifier.height(12.dp))
                Text(
                    when {
                        !canReadLocation -> "Gallery isn't allowed to read photo locations. Allow \"Photos and videos\" with location access for Gallery in app settings."
                        progress != null -> "Finding where your photos were taken…"
                        else -> "No photos with a location yet. Photos taken with location on in your camera app show up here, grouped by town."
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                if (!canReadLocation) {
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { openAppSettings(context) }) { Text("Open app settings") }
                } else if (progress != null) {
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                }
            }
            return@Scaffold
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(columnsFor(2, widthDp)),
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp,
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 16.dp,
            ),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(places, key = { it.name }) { place ->
                PlaceCard(place) { appState.push(Route.Album(MediaSource.Place(place.name))) }
            }
        }
    }
}

@Composable
private fun PlaceCard(place: PlaceGroup, onOpen: () -> Unit) {
    Column(
        Modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(role = Role.Button, onClick = onOpen)
    ) {
        Thumbnail(
            place.cover,
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(16.dp)),
        )
        Text(
            place.name.substringBefore(", "),
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp, start = 2.dp),
        )
        Text(
            place.name.substringAfter(", ", "").let { country ->
                val n = if (place.items.size == 1) "1 item" else "${place.items.size} items"
                if (country.isEmpty()) n else "$country · $n"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 2.dp, bottom = 4.dp),
        )
    }
}

/**
 * Progress (0..1) of the [MediaInfoWorker] pass, 0 while one waits to start (battery low), or null
 * when none is due: only then is an empty Places or Duplicates page the final answer.
 */
@Composable
fun rememberInfoProgress(): Float? {
    val context = LocalContext.current
    val infos by remember { WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(MediaInfoWorker.WORK_NAME) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val running = infos.firstOrNull { it.state == WorkInfo.State.RUNNING }
        ?: return if (infos.any { !it.state.isFinished }) 0f else null
    val done = running.progress.getInt(MediaInfoWorker.KEY_DONE, 0)
    val total = running.progress.getInt(MediaInfoWorker.KEY_TOTAL, 0)
    return if (total > 0) done.toFloat() / total else 0f
}
