package dev.yuuge7.gallery.ui.common

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dev.yuuge7.gallery.data.ArchiveWorker
import dev.yuuge7.gallery.data.FileOpWorker

/**
 * A small card while a zip archive is written or a selection is copied or moved, with its
 * progress and a Cancel button. Notifications show the same, but may be turned off.
 */
@Composable
fun ArchiveProgress(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val manager = remember { WorkManager.getInstance(context) }
    val zips by remember { manager.getWorkInfosByTagFlow(ArchiveWorker.TAG_ARCHIVE) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val fileOps by remember { manager.getWorkInfosByTagFlow(FileOpWorker.TAG_FILE_OP) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val infos = zips + fileOps
    val running = infos.firstOrNull { it.state == WorkInfo.State.RUNNING } ?: return
    val others = infos.count { it.id != running.id && !it.state.isFinished }
    val isZip = running in zips
    val progress = running.progress
    val percent: Int
    val title: String
    if (isZip) {
        percent = progress.getInt(ArchiveWorker.KEY_PERCENT, 0)
        title = progress.getString(ArchiveWorker.KEY_NAME)?.let { "Creating $it" } ?: "Creating zip…"
    } else {
        val done = progress.getInt(FileOpWorker.KEY_DONE, 0)
        val total = progress.getInt(FileOpWorker.KEY_TOTAL, 0)
        percent = if (total > 0) done * 100 / total else 0
        val verb = if (progress.getBoolean(FileOpWorker.KEY_MOVE, false)) "Moving" else "Copying"
        title = progress.getString(FileOpWorker.KEY_FOLDER)?.let { "$verb to $it" } ?: "$verb…"
    }
    Surface(
        modifier = modifier
            .padding(horizontal = 16.dp)
            .widthIn(max = 480.dp)
            .fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        tonalElevation = 3.dp,
        shadowElevation = 3.dp,
    ) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (isZip) Icons.Outlined.FolderZip else Icons.AutoMirrored.Outlined.DriveFileMove, contentDescription = null)
                Column(
                    Modifier
                        .weight(1f)
                        .padding(start = 12.dp)
                ) {
                    Text(
                        title,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        if (others > 0) "$percent% · $others more" else "$percent%",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = { manager.cancelWorkById(running.id) }) { Text("Cancel") }
            }
            Spacer(Modifier.height(4.dp))
            LinearProgressIndicator(
                progress = { percent / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 8.dp),
            )
        }
    }
}
