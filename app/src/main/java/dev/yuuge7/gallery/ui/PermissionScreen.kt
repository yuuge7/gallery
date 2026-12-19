package dev.yuuge7.gallery.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri

enum class MediaAccess { None, Partial, Full }

/**
 * This app's page in system settings. With limited access, asking again only opens the photo
 * picker; switching to "Allow all" is possible only there (Permissions, Photos and videos).
 */
fun openAppSettings(context: Context) {
    context.startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
    )
}

private fun Context.granted(permission: String) =
    checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

fun mediaAccess(context: Context): MediaAccess = when {
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        context.granted(Manifest.permission.READ_MEDIA_IMAGES) &&
        context.granted(Manifest.permission.READ_MEDIA_VIDEO) -> MediaAccess.Full
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
        context.granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> MediaAccess.Partial
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU &&
        context.granted(Manifest.permission.READ_EXTERNAL_STORAGE) -> MediaAccess.Full
    else -> MediaAccess.None
}

fun mediaPermissions(): Array<String> = when {
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
        Manifest.permission.ACCESS_MEDIA_LOCATION,
    )
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.ACCESS_MEDIA_LOCATION,
    )
    else -> arrayOf(
        Manifest.permission.READ_EXTERNAL_STORAGE,
        Manifest.permission.ACCESS_MEDIA_LOCATION,
    )
}

/**
 * Whether Android no longer shows the access prompt, so only app settings can help. It then answers a
 * request at once (on a slow phone that still takes over half a second), or stops offering the
 * explanation it offered before. No explanation on its own proves nothing: that is also the state
 * after the first prompt is dismissed without an answer.
 */
internal fun promptBlocked(explainedBefore: Boolean, explainedNow: Boolean, answeredInMs: Long): Boolean =
    !explainedNow && (explainedBefore || answeredInMs < 1_000)

@Composable
fun PermissionScreen(askedBefore: Boolean, blocked: Boolean, onRequest: () -> Unit) {
    val context = LocalContext.current
    val openSettings = { openAppSettings(context) }
    // Shown before any Scaffold: without a Surface the text would get the default content color,
    // black, which is unreadable on the dark theme's background.
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                Icons.Outlined.PhotoLibrary,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(96.dp),
            )
            Spacer(Modifier.height(24.dp))
            Text("Your photos, on your device", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            Spacer(Modifier.height(12.dp))
            Text(
                if (blocked) {
                    "Access to photos and videos is turned off. Open app settings, tap Permissions, " +
                        "then allow Photos and videos."
                } else {
                    "Allow Gallery to access your photos and videos to browse, search and edit them. " +
                        "Nothing is uploaded — Gallery has no internet access."
                },
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(32.dp))
            if (blocked) {
                // The system no longer shows the prompt, so a request button would silently do nothing.
                Button(onClick = openSettings) { Text("Open app settings") }
            } else {
                Button(onClick = onRequest) { Text("Allow access") }
                if (askedBefore) {
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = openSettings) { Text("Open app settings") }
                }
            }
        }
    }
}
