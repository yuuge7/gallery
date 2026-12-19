package dev.yuuge7.gallery

import android.app.Activity
import android.app.Application
import android.os.Bundle
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.gif.AnimatedImageDecoder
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

    /**
     * Whether the library is on screen. The process importance can't tell: a worker running in the
     * foreground raises it just the same.
     */
    val onScreen: Boolean get() = startedScreens > 0

    @Volatile
    private var startedScreens = 0

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                if (activity is MainActivity) startedScreens++
            }

            override fun onActivityStopped(activity: Activity) {
                if (activity is MainActivity) startedScreens--
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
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
                add(AnimatedImageDecoder.Factory())
            }
            .memoryCache {
                MemoryCache.Builder().maxSizePercent(context, 0.3).build()
            }
            .build()
}
