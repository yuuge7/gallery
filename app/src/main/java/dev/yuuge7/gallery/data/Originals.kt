package dev.yuuge7.gallery.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore

/**
 * MediaStore hides where a photo or video was taken (its GPS) from apps without
 * ACCESS_MEDIA_LOCATION: the bytes they read have the location zeroed. A copy made from those bytes
 * has lost its place for good, and a move done as a copy (into Download/) would then delete the
 * only file that still had it.
 */
object Originals {
    fun locationReadable(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** The link to read [item]'s full bytes, location included, when Gallery may; else its plain link. */
    fun uri(context: Context, item: MediaItem): Uri =
        if (item.externalUri == null && locationReadable(context)) MediaStore.setRequireOriginal(item.uri) else item.uri

    /**
     * Whether moving [items] into [relativePath] would strip their locations: such a move is a copy
     * plus a delete, and without location access the copy can't carry the location over.
     */
    fun moveWouldLoseLocation(context: Context, items: List<MediaItem>, relativePath: String): Boolean =
        items.isNotEmpty() && MediaFolders.needsCopyToMove(relativePath) && !locationReadable(context) &&
            items.any { !MediaFolders.sameFolder(it.relativePath, relativePath) }
}
