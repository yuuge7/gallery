package dev.yuuge7.gallery.ui.common

import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.data.thumb
import dev.yuuge7.gallery.data.THUMB_PX

/** Square-cropped MediaStore thumbnail. */
@Composable
fun Thumbnail(
    item: MediaItem,
    modifier: Modifier = Modifier,
    px: Int = THUMB_PX,
    fallbacks: List<MediaItem> = emptyList(),
) {
    // Broken files have no thumbnail; try the next candidate instead of showing a blank tile.
    var index by remember(item, fallbacks) { mutableIntStateOf(0) }
    val shown = if (index == 0) item else fallbacks[index - 1]
    AsyncImage(
        model = shown.thumb(px),
        onError = { if (index < fallbacks.size) index++ },
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh),
    )
}
