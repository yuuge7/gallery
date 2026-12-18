package dev.yuuge7.gallery.data.faces

import androidx.room.ColumnInfo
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

/** One detected face. Box is normalized to the (EXIF-rotated) image. */
@Entity(tableName = "faces", indices = [Index("mediaId"), Index("personId")])
class FaceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val mediaId: Long,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    /** L2-normalized float embedding ([FaceEmbedder]), little-endian. */
    val embedding: ByteArray,
    val personId: Long? = null,
    /** Legacy "not this person" flag (schema 2). Since schema 3 that lives in [FaceRejectionEntity]. */
    val excluded: Boolean = false,
    /** Detail in the aligned face crop (see [FaceQuality]); -1 when not measured (older scans). */
    @ColumnInfo(defaultValue = "-1") val sharpness: Float = -1f,
)

/** The user said this face is not this person; it may still belong to someone else. */
@Entity(tableName = "face_rejections", primaryKeys = ["faceId", "personId"])
data class FaceRejectionEntity(val faceId: Long, val personId: Long)

/** Small key/value table for face grouping state, e.g. which grouping version made the groups. */
@Entity(tableName = "face_meta")
class FaceMetaEntity(@PrimaryKey val key: String, val value: Long)

object FaceBoxes {
    fun iou(a: FaceEntity, b: FaceEntity): Float {
        val w = minOf(a.right, b.right) - maxOf(a.left, b.left)
        val h = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
        if (w <= 0f || h <= 0f) return 0f
        val inter = w * h
        val union = (a.right - a.left) * (a.bottom - a.top) + (b.right - b.left) * (b.bottom - b.top) - inter
        return if (union <= 0f) 0f else inter / union
    }

    /** For each new face, the old face at the same spot (IoU ≥ 0.4), each old face used once. */
    fun match(old: List<FaceEntity>, new: List<FaceEntity>): Map<Int, FaceEntity> {
        val pairs = ArrayList<Triple<Int, Int, Float>>()
        for (i in new.indices) for (j in old.indices) {
            val v = iou(new[i], old[j])
            if (v >= 0.4f) pairs += Triple(i, j, v)
        }
        pairs.sortByDescending { it.third }
        val result = HashMap<Int, FaceEntity>()
        val used = HashSet<Int>()
        for ((i, j) in pairs) if (i !in result && j !in used) {
            result[i] = old[j]
            used += j
        }
        return result
    }
}

/** What grouping reads of a face. */
class FaceRow(
    val id: Long,
    val mediaId: Long,
    val personId: Long?,
    val embedding: ByteArray,
    val sharpness: Float,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    /** The whole face is in the photo, not cut by an edge. */
    val framed: Boolean get() = left > 0.01f && top > 0.01f && right < 0.99f && bottom < 0.99f
}

/** One person's faces after grouping; [personId] ≤ 0 means a new person. */
class GroupWrite(val personId: Long, val faceIds: List<Long>, val centroid: ByteArray, val coverFaceId: Long? = null)

data class FaceOwner(val id: Long, val personId: Long?)

/** Who every face belongs to and what the user said about it at one moment. */
class PeopleSnapshot(
    owners: List<FaceOwner>,
    val people: List<PersonEntity>,
    val rejections: Set<FaceRejectionEntity>,
) {
    val owners: Map<Long, Long?> = owners.associate { it.id to it.personId }
}

/** What one edit changed between two snapshots: enough to take back that edit and nothing else. */
class PeopleChange(before: PeopleSnapshot, after: PeopleSnapshot) {
    /** Faces that changed hands, by the person they had before (null: nobody). */
    val facesByOldPerson: Map<Long?, List<Long>> = before.owners.entries
        .filter { (face, person) -> face in after.owners && after.owners[face] != person }
        .groupBy({ it.value }, { it.key })

    /** People who gained or lost faces. */
    val touched: Set<Long> = facesByOldPerson.flatMapTo(HashSet()) { (person, faces) ->
        faces.mapNotNull(after.owners::get) + listOfNotNull(person)
    }
    val removedPeople: List<PersonEntity> = after.people.mapTo(HashSet()) { it.id }
        .let { left -> before.people.filter { it.id !in left } }
    val covers: Map<Long, Long> = before.people.filter { it.id in touched }
        .mapNotNull { p -> p.coverFaceId?.let { p.id to it } }.toMap()
    val addedRejections: List<FaceRejectionEntity> = (after.rejections - before.rejections).toList()
    val removedRejections: List<FaceRejectionEntity> = (before.rejections - after.rejections).toList()
}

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
    /** Scan time (dateModified) of the cover photo, so its avatar is cropped again after an edit. */
    val coverVersion: Long? = null,
)

data class NamedMedia(val mediaId: Long, val name: String)

/** One photo a person is in. */
data class PersonMedia(val personId: Long, val mediaId: Long)

@Dao
abstract class FaceDao {
    @Query(
        """
        SELECT p.id, p.name, p.hidden,
          (SELECT COUNT(DISTINCT f.mediaId) FROM faces f WHERE f.personId = p.id AND f.excluded = 0) AS photoCount,
          c.mediaId AS coverMediaId, c.`left`, c.top, c.`right`, c.bottom, i.dateModified AS coverVersion
        FROM people p LEFT JOIN faces c ON c.id = p.coverFaceId LEFT JOIN face_indexed i ON i.mediaId = c.mediaId
        ORDER BY (p.name IS NULL), photoCount DESC
        """
    )
    abstract suspend fun peopleRows(): List<PersonRow>

    @Query("SELECT DISTINCT mediaId FROM faces WHERE personId = :personId AND excluded = 0")
    abstract fun observePersonMedia(personId: Long): Flow<List<Long>>

    @Query("SELECT DISTINCT personId, mediaId FROM faces WHERE personId IS NOT NULL AND excluded = 0")
    abstract suspend fun personMedia(): List<PersonMedia>

    @Query(
        """
        SELECT DISTINCT f.mediaId AS mediaId, p.name AS name FROM faces f JOIN people p ON p.id = f.personId
        WHERE p.name IS NOT NULL AND p.hidden = 0 AND f.excluded = 0
        """
    )
    abstract suspend fun namedMedia(): List<NamedMedia>

    /** The people in one photo, left to right; each drawn with their face from this photo. */
    @Query(
        """
        SELECT p.id, p.name, p.hidden, 0 AS photoCount,
          f.mediaId AS coverMediaId, f.`left`, f.top, f.`right`, f.bottom, i.dateModified AS coverVersion
        FROM faces f JOIN people p ON p.id = f.personId LEFT JOIN face_indexed i ON i.mediaId = f.mediaId
        WHERE f.mediaId = :mediaId AND f.excluded = 0 AND p.hidden = 0
          AND (SELECT COUNT(DISTINCT g.mediaId) FROM faces g WHERE g.personId = p.id AND g.excluded = 0) >= :minPhotos
        ORDER BY f.`left`
        """
    )
    abstract fun observePeopleIn(mediaId: Long, minPhotos: Int): Flow<List<PersonRow>>

    @Query("SELECT COUNT(*) FROM face_indexed")
    abstract fun observeIndexedCount(): Flow<Int>

    @Query("SELECT * FROM face_indexed")
    abstract suspend fun indexed(): List<FaceIndexedEntity>

    @Query("SELECT * FROM faces WHERE personId = :personId AND excluded = 0")
    abstract suspend fun facesOf(personId: Long): List<FaceEntity>

    @Query("SELECT * FROM people")
    abstract suspend fun people(): List<PersonEntity>

    @Query("SELECT id, mediaId, personId, embedding, sharpness, `left`, top, `right`, bottom FROM faces WHERE excluded = 0 ORDER BY id")
    abstract suspend fun allFaces(): List<FaceRow>

    @Query("SELECT * FROM face_rejections")
    abstract suspend fun rejections(): List<FaceRejectionEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insertRejections(rows: List<FaceRejectionEntity>)

    @Query("SELECT id FROM faces WHERE personId = :personId AND mediaId IN (:mediaIds)")
    protected abstract suspend fun facesIn(personId: Long, mediaIds: List<Long>): List<Long>

    @Query("UPDATE faces SET personId = NULL WHERE id IN (:faceIds)")
    protected abstract suspend fun unassign(faceIds: List<Long>)

    @Query("UPDATE faces SET personId = :personId WHERE id IN (:faceIds)")
    protected abstract suspend fun setPerson(faceIds: List<Long>, personId: Long)

    @Query("UPDATE OR IGNORE face_rejections SET personId = :into WHERE personId = :from")
    protected abstract suspend fun moveRejections(from: Long, into: Long)

    @Query(
        """
        DELETE FROM face_rejections WHERE faceId NOT IN (SELECT id FROM faces)
          OR personId NOT IN (SELECT id FROM people)
        """
    )
    abstract suspend fun deleteStaleRejections()

    @Query("DELETE FROM face_rejections")
    protected abstract suspend fun deleteAllRejections()

    @Query("SELECT value FROM face_meta WHERE `key` = :key")
    abstract suspend fun meta(key: String): Long?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun setMeta(row: FaceMetaEntity)

    @Query("UPDATE faces SET personId = NULL")
    protected abstract suspend fun unassignAllFaces()

    /**
     * Writes a grouping in one transaction, so People never shows a half-done regroup.
     * A write with [GroupWrite.personId] ≤ 0 creates a person. Returns the person id of each write.
     */
    @Transaction
    open suspend fun applyGrouping(
        writes: List<GroupWrite>,
        deleted: Collection<Long>,
        unassignFirst: Boolean,
        movedRejections: List<Pair<Long, Long>> = emptyList(),
    ): List<Long> {
        if (unassignFirst) unassignAllFaces()
        movedRejections.forEach { (from, into) -> moveRejections(from, into) }
        val ids = writes.map { w ->
            val id = if (w.personId > 0) {
                updateCentroid(w.personId, w.centroid, w.faceIds.size)
                w.personId
            } else {
                insertPerson(PersonEntity(centroid = w.centroid, faceCount = w.faceIds.size))
            }
            w.faceIds.chunked(500).forEach { setPerson(it, id) }
            w.coverFaceId?.let { setCover(id, it) }
            id
        }
        deleted.chunked(500).forEach { deletePeople(it) }
        deleteEmptyPeople()
        deleteStaleRejections()
        fixCovers()
        return ids
    }

    @Insert
    abstract suspend fun insertPerson(person: PersonEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insertIndexed(entity: FaceIndexedEntity)

    /** Marks a photo as scanned at [dateModified] without touching its faces. */
    suspend fun markIndexed(mediaId: Long, dateModified: Long) = insertIndexed(FaceIndexedEntity(mediaId, dateModified))

    @Query("DELETE FROM faces WHERE mediaId = :mediaId")
    protected abstract suspend fun deleteFacesOf(mediaId: Long)

    @Query("DELETE FROM faces WHERE mediaId IN (:ids)")
    protected abstract suspend fun deleteFacesFor(ids: List<Long>)

    @Query("DELETE FROM face_indexed WHERE mediaId IN (:ids)")
    protected abstract suspend fun deleteIndexedFor(ids: List<Long>)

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

    /**
     * "Not this person" for the faces of [personId] in these photos: they leave the person and
     * remember not to come back, so grouping can place them with whoever they really are.
     */
    @Transaction
    open suspend fun reject(personId: Long, mediaIds: List<Long>) {
        mediaIds.chunked(500).forEach { chunk ->
            val faces = facesIn(personId, chunk)
            if (faces.isNotEmpty()) {
                insertRejections(faces.map { FaceRejectionEntity(it, personId) })
                unassign(faces)
            }
        }
    }

    @Query("SELECT id, personId FROM faces")
    protected abstract suspend fun owners(): List<FaceOwner>

    @Transaction
    open suspend fun snapshot() = PeopleSnapshot(owners(), people(), rejections().toSet())

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insertPeople(people: List<PersonEntity>)

    @Delete
    protected abstract suspend fun deleteRejections(rows: List<FaceRejectionEntity>)

    /**
     * Takes back [change]: faces return to the person they had, with the name and cover of people who
     * were gone. People the user merged away since then don't come back.
     */
    @Transaction
    open suspend fun undo(change: PeopleChange) {
        insertPeople(change.removedPeople)
        val existing = people().mapTo(HashSet()) { it.id }
        for ((person, faces) in change.facesByOldPerson) {
            if (person != null && person !in existing) continue
            faces.chunked(500).forEach { if (person == null) unassign(it) else setPerson(it, person) }
        }
        deleteRejections(change.addedRejections)
        insertRejections(change.removedRejections)
        change.covers.forEach { (person, face) -> setCover(person, face) }
        deleteEmptyPeople()
        deleteStaleRejections()
        fixCovers()
    }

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

    @Query("UPDATE people SET coverFaceId = :faceId WHERE id = :personId")
    protected abstract suspend fun setCover(personId: Long, faceId: Long)

    @Query("UPDATE faces SET personId = NULL, excluded = 0")
    protected abstract suspend fun unassignAll()

    @Query("DELETE FROM people")
    protected abstract suspend fun deleteAllPeople()

    @Query("SELECT * FROM faces WHERE mediaId = :mediaId")
    protected abstract suspend fun facesOfMedia(mediaId: Long): List<FaceEntity>

    @Query("SELECT * FROM face_rejections WHERE faceId IN (:faceIds)")
    protected abstract suspend fun rejectionsOf(faceIds: List<Long>): List<FaceRejectionEntity>

    @Insert
    protected abstract suspend fun insertFacesReturningIds(faces: List<FaceEntity>): List<Long>

    @Query("SELECT COUNT(*) FROM face_indexed WHERE dateModified = -1")
    abstract suspend fun pendingRescans(): Int

    /** Marks photos with faces for another scan, to embed them with a new model. */
    @Query("UPDATE face_indexed SET dateModified = -1 WHERE mediaId IN (SELECT mediaId FROM faces)")
    abstract suspend fun invalidateWithFaces()

    /** Marks every photo for another face scan (kept faces keep their person, see [replace]). */
    @Query("UPDATE face_indexed SET dateModified = -1")
    abstract suspend fun invalidateIndexed()

    /**
     * Stores a photo's faces. A face found where one was before (same box, roughly) keeps that
     * face's person and "not this person" answers, so re-scanning or editing never loses them.
     */
    @Transaction
    open suspend fun replace(mediaId: Long, dateModified: Long, faces: List<FaceEntity>) {
        val old = facesOfMedia(mediaId)
        val kept = FaceBoxes.match(old, faces)
        val oldRejections = if (old.isEmpty()) emptyList() else rejectionsOf(old.map { it.id })
        deleteFacesOf(mediaId)
        if (faces.isNotEmpty()) {
            val withPeople = faces.mapIndexed { i, f ->
                val prev = kept[i] ?: return@mapIndexed f
                FaceEntity(
                    mediaId = f.mediaId, left = f.left, top = f.top, right = f.right, bottom = f.bottom,
                    embedding = f.embedding, personId = prev.personId, sharpness = f.sharpness,
                )
            }
            val ids = insertFacesReturningIds(withPeople)
            val carried = ids.indices.flatMap { i ->
                val prev = kept[i] ?: return@flatMap emptyList()
                oldRejections.filter { it.faceId == prev.id }.map { FaceRejectionEntity(ids[i], it.personId) }
            }
            if (carried.isNotEmpty()) insertRejections(carried)
        }
        insertIndexed(FaceIndexedEntity(mediaId, dateModified))
    }

    @Transaction
    open suspend fun forget(ids: List<Long>) {
        ids.chunked(500).forEach {
            deleteFacesFor(it)
            deleteIndexedFor(it)
        }
    }

    /**
     * "Not this person" answers that the faces of [personId] themselves contradict: after the user
     * merges B into A, a face of A once rejected from B would be rejected from A, its own person,
     * and the next regroup would pull it out.
     */
    @Query("DELETE FROM face_rejections WHERE personId = :personId AND faceId IN (SELECT id FROM faces WHERE personId = :personId)")
    protected abstract suspend fun deleteSelfRejections(personId: Long)

    /** [name], when given, goes to [into] in the same transaction, so it can't be lost with [from]. */
    @Transaction
    open suspend fun merge(from: Long, into: Long, name: String? = null) {
        moveFaces(from, into)
        moveRejections(from, into)
        // The user says they are one person: answers that kept them apart no longer hold.
        deleteSelfRejections(into)
        deletePerson(from)
        if (name != null) rename(into, name)
    }

    @Query("DELETE FROM people WHERE id IN (:ids)")
    protected abstract suspend fun deletePeople(ids: List<Long>)

    /** Forget every grouping and name; faces are kept and regrouped from scratch. */
    @Transaction
    open suspend fun resetPeople() {
        unassignAll()
        deleteAllPeople()
        deleteAllRejections()
    }

    @Query("DELETE FROM faces")
    protected abstract suspend fun deleteAllFaces()

    @Query("DELETE FROM face_indexed")
    protected abstract suspend fun deleteAllIndexed()

    @Query("DELETE FROM face_meta")
    protected abstract suspend fun deleteAllMeta()

    /** Everything face grouping stored: faces and their embeddings, people, names, answers. */
    @Transaction
    open suspend fun deleteAll() {
        deleteAllFaces()
        deleteAllPeople()
        deleteAllRejections()
        deleteAllIndexed()
        deleteAllMeta()
    }
}
