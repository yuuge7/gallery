package dev.yuuge7.gallery.ui.common

import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.data.thumb
import dev.yuuge7.gallery.data.THUMB_PX

/** Square-cropped MediaStore thumbnail. */
@Composable
fun Thumbnail(item: MediaItem, modifier: Modifier = Modifier, px: Int = THUMB_PX) {
    AsyncImage(
        model = item.thumb(px),
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh),
    )
}
