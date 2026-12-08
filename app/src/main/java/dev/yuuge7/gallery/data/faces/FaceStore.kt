package dev.yuuge7.gallery.data.faces

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/** One detected face. Box is normalized to the (EXIF-rotated) image. */
@Entity(tableName = "faces", indices = [Index("mediaId"), Index("personId")])
class FaceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val mediaId: Long,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    /** L2-normalized 128-float embedding, little-endian. */
    val embedding: ByteArray,
    val personId: Long? = null,
    /** The user said this face is not the person it was grouped with. */
    val excluded: Boolean = false,
)

@Entity(tableName = "people")
class PersonEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String? = null,
    val hidden: Boolean = false,
    val coverFaceId: Long? = null,
    val centroid: ByteArray,
    val faceCount: Int,
)

@Entity(tableName = "face_indexed")
class FaceIndexedEntity(@PrimaryKey val mediaId: Long, val dateModified: Long)

/** A person with what the UI needs to draw them. */
data class PersonRow(
    val id: Long,
    val name: String?,
    val hidden: Boolean,
    @ColumnInfo(name = "photoCount") val photoCount: Int,
    val coverMediaId: Long?,
    val left: Float?,
    val top: Float?,
    val right: Float?,
    val bottom: Float?,
)

data class NamedMedia(val mediaId: Long, val name: String)

@Dao
abstract class FaceDao {
    @Query(
        """
        SELECT p.id, p.name, p.hidden,
          (SELECT COUNT(DISTINCT f.mediaId) FROM faces f WHERE f.personId = p.id AND f.excluded = 0) AS photoCount,
          c.mediaId AS coverMediaId, c.`left`, c.top, c.`right`, c.bottom
        FROM people p LEFT JOIN faces c ON c.id = p.coverFaceId
        ORDER BY (p.name IS NULL), photoCount DESC
        """
    )
    abstract fun observePeople(): Flow<List<PersonRow>>

    @Query("SELECT DISTINCT mediaId FROM faces WHERE personId = :personId AND excluded = 0")
    abstract fun observePersonMedia(personId: Long): Flow<List<Long>>

    @Query(
        """
        SELECT DISTINCT f.mediaId AS mediaId, p.name AS name FROM faces f JOIN people p ON p.id = f.personId
        WHERE p.name IS NOT NULL AND f.excluded = 0
        """
    )
    abstract fun observeNamedMedia(): Flow<List<NamedMedia>>

    @Query("SELECT COUNT(*) FROM face_indexed")
    abstract fun observeIndexedCount(): Flow<Int>

    @Query("SELECT * FROM face_indexed")
    abstract suspend fun indexed(): List<FaceIndexedEntity>

    @Query("SELECT * FROM faces WHERE personId IS NULL AND excluded = 0 ORDER BY id")
    abstract suspend fun unassignedFaces(): List<FaceEntity>

    @Query("SELECT * FROM faces WHERE personId = :personId AND excluded = 0")
    abstract suspend fun facesOf(personId: Long): List<FaceEntity>

    @Query("SELECT * FROM people")
    abstract suspend fun people(): List<PersonEntity>

    @Insert
    abstract suspend fun insertPerson(person: PersonEntity): Long

    @Insert
    protected abstract suspend fun insertFaces(faces: List<FaceEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insertIndexed(entity: FaceIndexedEntity)

    @Query("DELETE FROM faces WHERE mediaId = :mediaId")
    protected abstract suspend fun deleteFacesOf(mediaId: Long)

    @Query("DELETE FROM faces WHERE mediaId IN (:ids)")
    protected abstract suspend fun deleteFacesFor(ids: List<Long>)

    @Query("DELETE FROM face_indexed WHERE mediaId IN (:ids)")
    protected abstract suspend fun deleteIndexedFor(ids: List<Long>)

    @Query("UPDATE faces SET personId = :personId WHERE id = :faceId")
    abstract suspend fun assign(faceId: Long, personId: Long)

    @Query("UPDATE people SET centroid = :centroid, faceCount = :count WHERE id = :personId")
    abstract suspend fun updateCentroid(personId: Long, centroid: ByteArray, count: Int)

    @Query("UPDATE people SET name = :name WHERE id = :personId")
    abstract suspend fun rename(personId: Long, name: String?)

    @Query("UPDATE people SET hidden = :hidden WHERE id = :personId")
    abstract suspend fun setHidden(personId: Long, hidden: Boolean)

    @Query("UPDATE people SET hidden = 0")
    abstract suspend fun unhideAll()

    @Query("UPDATE faces SET personId = :into WHERE personId = :from")
    protected abstract suspend fun moveFaces(from: Long, into: Long)

    @Query("DELETE FROM people WHERE id = :personId")
    protected abstract suspend fun deletePerson(personId: Long)

    @Query("UPDATE faces SET excluded = 1 WHERE personId = :personId AND mediaId IN (:mediaIds)")
    abstract suspend fun exclude(personId: Long, mediaIds: List<Long>)

    @Query("DELETE FROM people WHERE id NOT IN (SELECT DISTINCT personId FROM faces WHERE personId IS NOT NULL AND excluded = 0)")
    abstract suspend fun deleteEmptyPeople()

    @Query(
        """
        UPDATE people SET coverFaceId = (
          SELECT f.id FROM faces f WHERE f.personId = people.id AND f.excluded = 0
          ORDER BY (f.`right` - f.`left`) * (f.bottom - f.top) DESC LIMIT 1)
        WHERE coverFaceId IS NULL OR coverFaceId NOT IN (SELECT id FROM faces WHERE excluded = 0 AND personId = people.id)
        """
    )
    abstract suspend fun fixCovers()

    @Query("UPDATE faces SET personId = NULL, excluded = 0")
    protected abstract suspend fun unassignAll()

    @Query("DELETE FROM people")
    protected abstract suspend fun deleteAllPeople()

    @Transaction
    open suspend fun replace(mediaId: Long, dateModified: Long, faces: List<FaceEntity>) {
        deleteFacesOf(mediaId)
        if (faces.isNotEmpty()) insertFaces(faces)
        insertIndexed(FaceIndexedEntity(mediaId, dateModified))
    }

    @Transaction
    open suspend fun forget(ids: List<Long>) {
        ids.chunked(500).forEach {
            deleteFacesFor(it)
            deleteIndexedFor(it)
        }
    }

    @Transaction
    open suspend fun merge(from: Long, into: Long) {
        moveFaces(from, into)
        deletePerson(from)
    }

    /** Forget every grouping and name; faces are kept and regrouped from scratch. */
    @Transaction
    open suspend fun resetPeople() {
        unassignAll()
        deleteAllPeople()
    }
}
