package dev.yuuge7.gallery

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.yuuge7.gallery.data.faces.Embeddings
import dev.yuuge7.gallery.data.faces.FaceEmbedder
import dev.yuuge7.gallery.data.faces.FaceEntity
import dev.yuuge7.gallery.data.faces.FaceIndexWorker
import dev.yuuge7.gallery.data.faces.FaceMetaEntity
import dev.yuuge7.gallery.data.faces.People
import dev.yuuge7.gallery.data.faces.PersonEntity
import dev.yuuge7.gallery.data.search.SearchDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** "Not this person" and its undo, on an in-memory database (the app's own people are not touched). */
@RunWith(AndroidJUnit4::class)
class PeopleUndoTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = Room.inMemoryDatabaseBuilder(context, SearchDatabase::class.java).build()
    private val dao = db.faceDao()
    private val scope = CoroutineScope(SupervisorJob())
    private val people = People(db, MutableStateFlow(emptyList()), flowOf(true), scope)

    private var anna = 0L
    private var ben = 0L

    /** Anna is in photos 1-6, Ben in 11-16. */
    @Before
    fun twoPeople() = runBlocking {
        dao.setMeta(FaceMetaEntity("grouping_version", FaceIndexWorker.GROUPING_VERSION))
        anna = person("Anna", axis = 0, photos = 1L..6L)
        ben = person("Ben", axis = 1, photos = 11L..16L)
    }

    @After
    fun close() {
        scope.cancel()
        db.close()
    }

    private suspend fun person(name: String, axis: Int, photos: LongRange): Long {
        val look = Embeddings.toBytes(FloatArray(FaceEmbedder.DIM).also { it[axis] = 1f })
        val id = dao.insertPerson(PersonEntity(name = name, centroid = look, faceCount = photos.count()))
        for (photo in photos) {
            // Later photos have bigger faces, so the cover is the last one.
            val face = FaceEntity(
                mediaId = photo, left = 0.2f, top = 0.2f, right = 0.4f + photo / 100f, bottom = 0.6f, embedding = look, personId = id,
            )
            dao.replace(photo, 1, listOf(face))
        }
        dao.fixCovers()
        return id
    }

    private suspend fun state() = Triple(
        dao.allFaces().associate { it.mediaId to it.personId },
        dao.people().map { listOf(it.id, it.name, it.hidden, it.coverFaceId, it.faceCount) }.toSet(),
        dao.rejections().toSet(),
    )

    @Test
    fun undoGivesPhotosBack() = runBlocking {
        val before = state()
        val change = people.exclude(anna, listOf(5, 6))
        assertEquals(4, dao.facesOf(anna).size)
        assertEquals(2, dao.rejections().size)

        people.undo(change)
        assertEquals(before, state())
    }

    @Test
    fun undoBringsBackSomeoneWithoutPhotosLeft() = runBlocking {
        dao.setHidden(anna, true)
        val before = state()
        val change = people.exclude(anna, (1L..6L).toList())
        assertTrue(dao.people().none { it.id == anna })

        people.undo(change)
        assertEquals(before, state())
    }

    @Test
    fun undoKeepsEverythingElse() = runBlocking {
        people.exclude(anna, listOf(1))
        val change = people.exclude(anna, listOf(6))
        people.rename(ben, "Benjamin")
        people.exclude(ben, listOf(16))

        people.undo(change)
        assertEquals((2L..6L).toSet(), dao.facesOf(anna).map { it.mediaId }.toSet())
        assertEquals("Benjamin", dao.people().single { it.id == ben }.name)
        val faces = dao.allFaces().associate { it.id to it.mediaId }
        assertEquals(setOf(1L to anna, 16L to ben), dao.rejections().map { faces[it.faceId] to it.personId }.toSet())
    }

    @Test
    fun undoDoesNotSplitPeopleCombinedSince() = runBlocking {
        val change = people.exclude(anna, listOf(6))
        people.merge(from = anna, into = ben)

        people.undo(change)
        assertTrue(dao.people().none { it.id == anna })
        assertTrue(dao.allFaces().none { it.personId == anna })
    }
}
