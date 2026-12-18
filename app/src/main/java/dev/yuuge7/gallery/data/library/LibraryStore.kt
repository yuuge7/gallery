package dev.yuuge7.gallery.data.library

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * What [MediaInfoWorker] read from one photo or video at one version of the file: a fingerprint for
 * finding duplicates, where it was taken, and the text in it. Re-read when the file changes.
 */
@Entity(tableName = "media_info")
data class MediaInfoEntity(
    @PrimaryKey val mediaId: Long,
    val dateModified: Long,
    /** 64-bit difference hash of a small gray copy; 0 when the file couldn't be read. */
    val dhash: Long,
    /** How sharp the photo looks (variance of the Laplacian); -1 when unknown. */
    val sharpness: Float,
    /**
     * The photo shrunk to [ImageHash.TINY]×[ImageHash.TINY] gray pixels. Tells apart pictures whose
     * coarse [dhash] collides (screenshots of the same screen layout, an edited copy) from true copies.
     */
    @Suppress("ArrayInDataClass") val tiny: ByteArray?,
    val latitude: Double?,
    val longitude: Double?,
    /** Nearest town, "City, Country", from the bundled place list. */
    val place: String?,
    /** Words found in the photo; null when none or not looked for. */
    val text: String?,
    /** Whether text recognition ran on this version (it only runs while search indexing is on). */
    val textScanned: Boolean,
    /**
     * Average color of the photo, 0xRRGGBB; null when not read yet (rows from before version 5).
     * [tiny] is gray, so two pictures with the same layout in different colors look alike to it;
     * this tells them apart (see [ImageHash.colorsClash]).
     */
    val color: Int? = null,
)

/** An album the user made. Its photos stay where they are on the device; this only lists them. */
@Entity(tableName = "user_albums")
data class UserAlbumEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdAt: Long,
)

@Entity(tableName = "user_album_items", primaryKeys = ["albumId", "mediaId"], indices = [Index("mediaId")])
data class UserAlbumItemEntity(val albumId: Long, val mediaId: Long, val addedAt: Long)

/** A pair of photos the user said are not duplicates (smaller id first). */
@Entity(tableName = "not_duplicates", primaryKeys = ["a", "b"])
data class NotDuplicateEntity(val a: Long, val b: Long)

@Dao
abstract class LibraryDao {
    // ---- Media info ----

    @Query("SELECT * FROM media_info")
    abstract suspend fun allInfo(): List<MediaInfoEntity>

    @Query("SELECT mediaId, dateModified, textScanned, (color IS NOT NULL OR dhash = 0) AS colorRead FROM media_info")
    abstract suspend fun infoVersions(): List<InfoVersion>

    @Query("SELECT COUNT(*) FROM media_info")
    abstract fun observeInfoCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putInfo(rows: List<MediaInfoEntity>)

    @Query("DELETE FROM media_info WHERE mediaId IN (:ids)")
    protected abstract suspend fun deleteInfo(ids: List<Long>)

    @Query("DELETE FROM user_album_items WHERE mediaId IN (:ids)")
    protected abstract suspend fun deleteAlbumItemsOf(ids: List<Long>)

    @Query("DELETE FROM not_duplicates WHERE a IN (:ids) OR b IN (:ids)")
    protected abstract suspend fun deleteNotDuplicatesOf(ids: List<Long>)

    @Query("UPDATE media_info SET text = NULL, textScanned = 0")
    abstract suspend fun clearText()

    /**
     * Fills in the color of a row read before colors were kept, touching nothing else (text the user
     * deleted meanwhile must stay deleted), and only while the row is still for that file version.
     */
    @Query("UPDATE media_info SET color = :color WHERE mediaId = :mediaId AND dateModified = :dateModified")
    abstract suspend fun setColor(mediaId: Long, dateModified: Long, color: Int)

    /** Only its position, and only on the row of the same file version. */
    @Query("UPDATE media_info SET latitude = :latitude, longitude = :longitude, place = :place WHERE mediaId = :mediaId AND dateModified = :dateModified")
    abstract suspend fun setPosition(mediaId: Long, dateModified: Long, latitude: Double, longitude: Double, place: String?)

    /** Photos really deleted from the device (see GoneIds): nothing about them is kept. */
    @Transaction
    open suspend fun forget(ids: List<Long>) {
        ids.chunked(400).forEach {
            deleteInfo(it)
            deleteAlbumItemsOf(it)
            deleteNotDuplicatesOf(it)
        }
    }

    // ---- User albums ----

    @Query("SELECT * FROM user_albums ORDER BY createdAt DESC")
    abstract fun observeAlbums(): Flow<List<UserAlbumEntity>>

    @Query("SELECT * FROM user_album_items ORDER BY addedAt DESC")
    abstract fun observeAlbumItems(): Flow<List<UserAlbumItemEntity>>

    @Query("SELECT mediaId FROM user_album_items WHERE albumId = :albumId")
    abstract fun observeAlbumMedia(albumId: Long): Flow<List<Long>>

    @Query("SELECT * FROM user_albums")
    abstract suspend fun albums(): List<UserAlbumEntity>

    @Insert
    abstract suspend fun insertAlbum(album: UserAlbumEntity): Long

    @Query("UPDATE user_albums SET name = :name WHERE id = :id")
    abstract suspend fun renameAlbum(id: Long, name: String)

    @Query("DELETE FROM user_albums WHERE id = :id")
    protected abstract suspend fun deleteAlbumRow(id: Long)

    @Query("DELETE FROM user_album_items WHERE albumId = :id")
    protected abstract suspend fun deleteAlbumItems(id: Long)

    @Transaction
    open suspend fun deleteAlbum(id: Long) {
        deleteAlbumItems(id)
        deleteAlbumRow(id)
    }

    /** Row ids; -1 for an item the album already had. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun addItems(rows: List<UserAlbumItemEntity>): List<Long>

    /** The album and its items in one go: a failure leaves no empty album holding the name. */
    @Transaction
    open suspend fun createAlbum(album: UserAlbumEntity, mediaIds: List<Long>): Long {
        val id = insertAlbum(album)
        mediaIds.chunked(500).forEach { chunk -> addItems(chunk.map { UserAlbumItemEntity(id, it, album.createdAt) }) }
        return id
    }

    @Query("DELETE FROM user_album_items WHERE albumId = :albumId AND mediaId IN (:ids)")
    abstract suspend fun removeItems(albumId: Long, ids: List<Long>)

    @Query("UPDATE OR IGNORE user_album_items SET mediaId = :to WHERE mediaId = :from")
    protected abstract suspend fun replaceAlbumMedia(from: Long, to: Long)

    @Query("SELECT * FROM not_duplicates WHERE a = :id OR b = :id")
    protected abstract suspend fun notDuplicatesOf(id: Long): List<NotDuplicateEntity>

    /**
     * A photo moved as a copy (new id) stays in its albums and keeps its "not duplicates" answers.
     * Rows still on the old id afterwards (already there under the new one) go when it is forgotten.
     */
    @Transaction
    open suspend fun replaceMedia(from: Long, to: Long) {
        replaceAlbumMedia(from, to)
        val pairs = notDuplicatesOf(from)
        if (pairs.isEmpty()) return
        val moved = pairs.mapNotNull { p ->
            val other = if (p.a == from) p.b else p.a
            if (other == to) null else NotDuplicateEntity(minOf(other, to), maxOf(other, to))
        }
        removeNotDuplicates(pairs)
        addNotDuplicates(moved)
    }

    // ---- Not duplicates ----

    @Query("SELECT * FROM not_duplicates")
    abstract fun observeNotDuplicates(): Flow<List<NotDuplicateEntity>>

    /** Row ids of the pairs added; -1 for a pair that was already there. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun addNotDuplicates(rows: List<NotDuplicateEntity>): List<Long>

    @Delete
    abstract suspend fun removeNotDuplicates(rows: List<NotDuplicateEntity>)

    @Query("DELETE FROM not_duplicates")
    abstract suspend fun clearNotDuplicates()
}

/** [colorRead]: the row has its [MediaInfoEntity.color], or the file couldn't be read at all. */
data class InfoVersion(val mediaId: Long, val dateModified: Long, val textScanned: Boolean, val colorRead: Boolean)
