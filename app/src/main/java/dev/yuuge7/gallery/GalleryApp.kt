package dev.yuuge7.gallery

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import dev.yuuge7.gallery.data.FaceThumbFetcher
import dev.yuuge7.gallery.data.FaceThumbKeyer
import dev.yuuge7.gallery.data.MediaThumbnailFetcher
import dev.yuuge7.gallery.data.MediaThumbnailKeyer
import dev.yuuge7.gallery.widget.PhotoWidgets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class GalleryApp : Application(), SingletonImageLoader.Factory {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // Taking photo access away ends the process; the next start redraws the widgets without photos.
        container.appScope.launch(Dispatchers.IO) { PhotoWidgets.refreshIfAccessChanged(this@GalleryApp) }
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(MediaThumbnailFetcher.Factory())
                add(MediaThumbnailKeyer())
                add(FaceThumbFetcher.Factory())
                add(FaceThumbKeyer())
            }
            .memoryCache {
                MemoryCache.Builder().maxSizePercent(context, 0.3).build()
            }
            .build()
}
