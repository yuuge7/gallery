package dev.yuuge7.gallery.ui.viewer

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.yuuge7.gallery.data.MediaDetails
import dev.yuuge7.gallery.data.MediaDetailsReader
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.data.formatDuration
import dev.yuuge7.gallery.data.formatSize
import dev.yuuge7.gallery.ui.common.LocalMediaActions
import dev.yuuge7.gallery.ui.LocalAppContainer
import dev.yuuge7.gallery.ui.LocalAppState
import dev.yuuge7.gallery.ui.Route
import dev.yuuge7.gallery.ui.people.PeopleRow
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

/**
 * "Mon, Dec 7, 2026 • 7:21 PM", or "… • 19:21" when the phone uses 24-hour time. Field order and
 * names follow [locale] (the app's language), e.g. "Mo., 7. Dez. 2026" in German.
 */
private fun takenLabel(context: Context, epochMs: Long, locale: Locale): String {
    val at = Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault())
    val day = DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "EEEMMMdyyyy"), locale).format(at)
    val time = DateFormat.getTimeFormat(context).format(Date(epochMs))
    return "$day • $time"
}

@Composable
fun DetailsSheet(item: MediaItem, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val actions = LocalMediaActions.current
    var details by remember(item.id) { mutableStateOf(MediaDetails()) }
    LaunchedEffect(item.id) { details = MediaDetailsReader.read(context, item) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(bottom = 24.dp)
        ) {
            // Unknown for some files opened from other apps; better no date than a wrong one.
            if (item.dateTaken > 0) {
                Text(
                    takenLabel(context, item.dateTaken, locale),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
            }
            if (item.externalUri == null && !item.isVideo) PeopleInPhoto(item.id, onDismiss)
            Text(
                "Details",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 24.dp, top = 16.dp, bottom = 4.dp),
            )

            val mp = item.displayWidth.toLong() * item.displayHeight / 1_000_000.0
            val spec = buildList {
                if (!item.isVideo && mp >= 0.1) add("%.1fMP".format(mp))
                if (item.displayWidth > 0) add("${item.displayWidth} × ${item.displayHeight}")
                if (item.isVideo && item.durationMs > 0) add(formatDuration(item.durationMs))
                if (item.size > 0) add(formatSize(item.size))
            }.joinToString(" • ")
            DetailRow(if (item.isVideo) Icons.Outlined.Videocam else Icons.Outlined.Image, item.displayName, spec)
            if (item.externalUri == null) {
                DetailRow(Icons.Outlined.Folder, item.bucketName, "/" + item.relativePath.trimEnd('/'))
            }
            details.camera?.let { DetailRow(Icons.Outlined.CameraAlt, it, details.exposure) }
            val lat = details.latitude
            val lon = details.longitude
            if (lat != null && lon != null) {
                var noMapApp by remember { mutableStateOf(false) }
                DetailRow(
                    Icons.Outlined.LocationOn,
                    "%.5f, %.5f".format(Locale.ROOT, lat, lon),
                    if (noMapApp) "No map app on this device" else "Open in maps",
                    onClick = { if (!actions.openMap(lat, lon)) noMapApp = true },
                )
            }
        }
    }
}

/** "People" row: who face grouping found in this photo; tap one to see all their photos. */
@Composable
private fun PeopleInPhoto(mediaId: Long, onDismiss: () -> Unit) {
    val container = LocalAppContainer.current
    val appState = LocalAppState.current
    val flow = remember(mediaId) { container.people.inPhoto(mediaId) }
    val people by flow.collectAsStateWithLifecycle(initialValue = emptyList())
    if (people.isEmpty()) return
    Text(
        "People",
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 24.dp, top = 16.dp, bottom = 12.dp),
    )
    PeopleRow(
        people = people,
        onOpen = { person ->
            onDismiss()
            appState.closeViewer()
            val route = Route.Person(person.id)
            // Opened from this person's page: just go back to it.
            if (appState.stack.lastOrNull() != route) appState.push(route)
        },
        contentPadding = PaddingValues(horizontal = 24.dp),
        unnamedLabel = "Add name",
    )
}

@Composable
private fun DetailRow(icon: ImageVector, title: String, subtitle: String?, onClick: (() -> Unit)? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 24.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(24.dp))
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
