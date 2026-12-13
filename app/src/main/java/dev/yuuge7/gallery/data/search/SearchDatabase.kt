package dev.yuuge7.gallery.data.search

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import dev.yuuge7.gallery.data.faces.FaceDao
import dev.yuuge7.gallery.data.faces.FaceEntity
import dev.yuuge7.gallery.data.faces.FaceIndexedEntity
import dev.yuuge7.gallery.data.faces.FaceMetaEntity
import dev.yuuge7.gallery.data.faces.FaceRejectionEntity
import dev.yuuge7.gallery.data.faces.PersonEntity
import dev.yuuge7.gallery.data.library.LibraryDao
import dev.yuuge7.gallery.data.library.MediaInfoEntity
import dev.yuuge7.gallery.data.library.NotDuplicateEntity
import dev.yuuge7.gallery.data.library.UserAlbumEntity
import dev.yuuge7.gallery.data.library.UserAlbumItemEntity
import kotlinx.coroutines.flow.Flow

/** One ML Kit label assigned to one image. */
@Entity(tableName = "labels", primaryKeys = ["mediaId", "label"], indices = [Index("label")])
data class LabelEntity(val mediaId: Long, val label: String, val confidence: Float)

/** Marks an image as labeled at a given modification time, so edits get re-labeled. */
@Entity(tableName = "indexed")
data class IndexedEntity(@PrimaryKey val mediaId: Long, val dateModified: Long)

@Dao
abstract class LabelDao {
    @Query("SELECT * FROM labels")
    abstract suspend fun allLabels(): List<LabelEntity>

    @Query("SELECT * FROM indexed")
    abstract suspend fun indexed(): List<IndexedEntity>

    @Query("SELECT COUNT(*) FROM indexed")
    abstract fun observeIndexedCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insertLabels(labels: List<LabelEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insertIndexed(entity: IndexedEntity)

    @Query("DELETE FROM labels WHERE mediaId = :mediaId")
    protected abstract suspend fun deleteLabels(mediaId: Long)

    @Query("DELETE FROM labels WHERE mediaId IN (:ids)")
    protected abstract suspend fun deleteLabelsFor(ids: List<Long>)

    @Query("DELETE FROM indexed WHERE mediaId IN (:ids)")
    protected abstract suspend fun deleteIndexedFor(ids: List<Long>)

    @Transaction
    open suspend fun replace(mediaId: Long, dateModified: Long, labels: List<LabelEntity>) {
        deleteLabels(mediaId)
        insertLabels(labels)
        insertIndexed(IndexedEntity(mediaId, dateModified))
    }

    @Query("DELETE FROM labels")
    protected abstract suspend fun deleteAllLabels()

    @Query("DELETE FROM indexed")
    protected abstract suspend fun deleteAllIndexed()

    /** Every label and the record of which photos were looked at. */
    @Transaction
    open suspend fun deleteAll() {
        deleteAllLabels()
        deleteAllIndexed()
    }

    @Transaction
    open suspend fun forget(ids: List<Long>) {
        ids.chunked(500).forEach {
            deleteLabelsFor(it)
            deleteIndexedFor(it)
        }
    }
}

@Database(
    entities = [
        LabelEntity::class,
        IndexedEntity::class,
        FaceEntity::class,
        PersonEntity::class,
        FaceIndexedEntity::class,
        FaceRejectionEntity::class,
        FaceMetaEntity::class,
        MediaInfoEntity::class,
        UserAlbumEntity::class,
        UserAlbumItemEntity::class,
        NotDuplicateEntity::class,
    ],
    // Mostly derived data (re-indexable), but people's names, hidden flags and "not this person"
    // answers are the user's: migrate when possible, rebuild only when no migration exists.
    // Schemas are exported to app/schemas; MigrationTest checks every migration against them.
    version = SearchDatabase.VERSION,
    exportSchema = true,
)
abstract class SearchDatabase : RoomDatabase() {
    abstract fun labelDao(): LabelDao
    abstract fun faceDao(): FaceDao
    abstract fun libraryDao(): LibraryDao

    companion object {
        /** Bump with a new migration in [MIGRATIONS] (SearchDatabaseTest checks there is one). */
        const val VERSION = 5

        /**
         * Version 1 predates exported schemas and held only re-indexable data: it may be rebuilt.
         * Every later version holds names and answers the user gave, so it must be migrated.
         */
        const val LAST_REBUILT_VERSION = 1

        /** "Not this person" moves from a per-face flag to its own table, so the face can find its real person. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `face_rejections` (`faceId` INTEGER NOT NULL, `personId` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`faceId`, `personId`))"
                )
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `face_meta` (`key` TEXT NOT NULL, `value` INTEGER NOT NULL, PRIMARY KEY(`key`))"
                )
                connection.execSQL(
                    "INSERT OR IGNORE INTO face_rejections (faceId, personId) " +
                        "SELECT id, personId FROM faces WHERE excluded = 1 AND personId IS NOT NULL"
                )
                connection.execSQL("UPDATE faces SET personId = NULL, excluded = 0 WHERE excluded = 1")
                connection.execSQL("ALTER TABLE faces ADD COLUMN `sharpness` REAL NOT NULL DEFAULT -1")
            }
        }

        /**
         * Duplicates, places and text in photos (media_info, re-readable), plus the user's own
         * albums and "not duplicates" answers, which are theirs and must survive later versions.
         */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `media_info` (`mediaId` INTEGER NOT NULL, `dateModified` INTEGER NOT NULL, " +
                        "`dhash` INTEGER NOT NULL, `sharpness` REAL NOT NULL, `tiny` BLOB, `latitude` REAL, `longitude` REAL, `place` TEXT, " +
                        "`text` TEXT, `textScanned` INTEGER NOT NULL, PRIMARY KEY(`mediaId`))"
                )
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `user_albums` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`name` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)"
                )
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `user_album_items` (`albumId` INTEGER NOT NULL, `mediaId` INTEGER NOT NULL, " +
                        "`addedAt` INTEGER NOT NULL, PRIMARY KEY(`albumId`, `mediaId`))"
                )
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_user_album_items_mediaId` ON `user_album_items` (`mediaId`)"
                )
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `not_duplicates` (`a` INTEGER NOT NULL, `b` INTEGER NOT NULL, PRIMARY KEY(`a`, `b`))"
                )
            }
        }

        /**
         * Each photo's average color, so duplicates tell same-layout pictures in other colors apart.
         * Existing rows keep everything; their color is read again by the next MediaInfoWorker pass.
         */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE media_info ADD COLUMN `color` INTEGER")
            }
        }

        /** Every migration, oldest first. */
        val MIGRATIONS = arrayOf(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
    }
}
