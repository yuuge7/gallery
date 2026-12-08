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
import dev.yuuge7.gallery.data.faces.FaceDao
import dev.yuuge7.gallery.data.faces.FaceEntity
import dev.yuuge7.gallery.data.faces.FaceIndexedEntity
import dev.yuuge7.gallery.data.faces.PersonEntity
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
    abstract fun observeLabels(): Flow<List<LabelEntity>>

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
    ],
    // Derived data only (re-indexable), so schema changes rebuild it instead of migrating.
    version = 2,
    exportSchema = false,
)
abstract class SearchDatabase : RoomDatabase() {
    abstract fun labelDao(): LabelDao
    abstract fun faceDao(): FaceDao
}
