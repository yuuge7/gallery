package dev.yuuge7.gallery

import dev.yuuge7.gallery.widget.PhotoWidgets
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.yuuge7.gallery.data.MediaItem
import dev.yuuge7.gallery.data.ThemeMode
import dev.yuuge7.gallery.ui.GalleryRoot
import dev.yuuge7.gallery.ui.LocalAppContainer
import dev.yuuge7.gallery.ui.theme.GalleryTheme

/** The library: launcher entry point. Photos other apps ask to show open in [ExternalViewerActivity]. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // A tap on a photo widget opens that photo (only on a fresh start, not after a rotation).
        val open = if (savedInstanceState == null) intent?.getLongExtra(PhotoWidgets.EXTRA_OPEN_MEDIA, -1L)?.takeIf { it > 0 } else null
        setGalleryContent(external = null, openMediaId = open)
    }
}

/** Shared by both activities: theme, system bars and the app's root UI. */
internal fun ComponentActivity.setGalleryContent(external: MediaItem?, openMediaId: Long? = null) {
    val container = (application as GalleryApp).container
    setContent {
        // Draw nothing until the saved settings are read, so the theme and hidden folders
        // never flash their defaults. DataStore answers within a few milliseconds.
        val ready by container.settings.ready.collectAsStateWithLifecycle()
        if (!ready) return@setContent
        val settings by container.settings.settings.collectAsStateWithLifecycle()
        val dark = when (settings.theme) {
            ThemeMode.System -> isSystemInDarkTheme()
            ThemeMode.Light -> false
            ThemeMode.Dark -> true
        }
        // Status bar icons follow the app theme, not only the system one.
        DisposableEffect(dark) {
            val transparent = Color.Transparent.toArgb()
            enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.auto(transparent, transparent) { dark },
                navigationBarStyle = SystemBarStyle.auto(transparent, transparent) { dark },
            )
            onDispose { }
        }
        GalleryTheme(settings.theme, settings.dynamicColor) {
            CompositionLocalProvider(LocalAppContainer provides container) {
                GalleryRoot(external, onExternalClose = { finish() }, openMediaId = openMediaId)
            }
        }
    }
}
