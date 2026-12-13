package dev.yuuge7.gallery

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.yuuge7.gallery.data.search.SearchDatabase
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Upgrades databases built from the exported schemas (app/schemas) and checks that the result
 * matches the current schema and keeps what the user made: names, hidden flags, "not this person".
 * Run on a device or emulator: ./gradlew connectedDebugAndroidTest
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val dbName = "migration-test.db"

    @get:Rule
    val helper = MigrationTestHelper(
        instrumentation = instrumentation,
        file = instrumentation.targetContext.getDatabasePath(dbName),
        driver = AndroidSQLiteDriver(),
        databaseClass = SearchDatabase::class,
    )

    /** Each test builds its own old database; the helper doesn't remove the previous test's file. */
    @Before
    fun deleteOldDatabase() {
        instrumentation.targetContext.deleteDatabase(dbName)
    }

    @Test
    fun migrate2To3KeepsNamesAndMovesRejections() {
        helper.createDatabase(2).use { db ->
            db.execSQL("INSERT INTO labels (mediaId, label, confidence) VALUES (100, 'Dog', 0.9)")
            db.execSQL("INSERT INTO indexed (mediaId, dateModified) VALUES (100, 5)")
            db.execSQL("INSERT INTO face_indexed (mediaId, dateModified) VALUES (100, 5)")
            db.execSQL(
                "INSERT INTO people (id, name, hidden, coverFaceId, centroid, faceCount) VALUES " +
                    "(1, 'Anna', 0, 10, x'00', 2), (2, NULL, 1, NULL, x'00', 1)"
            )
            db.execSQL(
                "INSERT INTO faces (id, mediaId, `left`, top, `right`, bottom, embedding, personId, excluded) VALUES " +
                    // Anna's face; one the user took away from Anna; a flagged face with no person.
                    "(10, 100, 0.1, 0.1, 0.5, 0.5, x'00', 1, 0), " +
                    "(11, 101, 0.1, 0.1, 0.5, 0.5, x'00', 1, 1), " +
                    "(12, 102, 0.1, 0.1, 0.5, 0.5, x'00', NULL, 1)"
            )
        }

        helper.runMigrationsAndValidate(3, listOf(SearchDatabase.MIGRATION_2_3)).use { db ->
            assertEquals(listOf("1|Anna|0", "2|null|1"), rows(db, "SELECT id, name, hidden FROM people ORDER BY id"))
            assertEquals(
                // sharpness = -1: not measured yet (the new column's default).
                listOf("10|1|0|1", "11|null|0|1", "12|null|0|1"),
                rows(db, "SELECT id, personId, excluded, sharpness = -1 FROM faces ORDER BY id"),
            )
            // "Not this person" moved to its own table; a flag without a person has nothing to remember.
            assertEquals(listOf("11|1"), rows(db, "SELECT faceId, personId FROM face_rejections"))
            assertEquals(listOf("100|Dog"), rows(db, "SELECT mediaId, label FROM labels"))
            assertEquals(listOf("100|5"), rows(db, "SELECT mediaId, dateModified FROM face_indexed"))
        }
    }

    @Test
    fun migrate3To4KeepsEverythingAndAddsAlbumTables() {
        helper.createDatabase(3).use { db ->
            db.execSQL("INSERT INTO labels (mediaId, label, confidence) VALUES (100, 'Dog', 0.9)")
            db.execSQL("INSERT INTO people (id, name, hidden, coverFaceId, centroid, faceCount) VALUES (1, 'Anna', 0, NULL, x'00', 1)")
            db.execSQL("INSERT INTO face_rejections (faceId, personId) VALUES (11, 1)")
        }

        helper.runMigrationsAndValidate(4, listOf(SearchDatabase.MIGRATION_3_4)).use { db ->
            assertEquals(listOf("1|Anna"), rows(db, "SELECT id, name FROM people"))
            assertEquals(listOf("11|1"), rows(db, "SELECT faceId, personId FROM face_rejections"))
            assertEquals(listOf("100|Dog"), rows(db, "SELECT mediaId, label FROM labels"))
            // The new tables start empty and work.
            db.execSQL("INSERT INTO user_albums (name, createdAt) VALUES ('Trip', 1)")
            db.execSQL("INSERT INTO user_album_items (albumId, mediaId, addedAt) VALUES (1, 100, 2)")
            db.execSQL("INSERT INTO not_duplicates (a, b) VALUES (1, 2)")
            db.execSQL(
                "INSERT INTO media_info (mediaId, dateModified, dhash, sharpness, textScanned) VALUES (100, 5, 42, 1.5, 0)"
            )
            assertEquals(listOf("1|Trip|100"), rows(db, "SELECT a.id, a.name, i.mediaId FROM user_albums a JOIN user_album_items i ON i.albumId = a.id"))
            assertEquals(listOf("100|42|null"), rows(db, "SELECT mediaId, dhash, place FROM media_info"))
        }
    }

    @Test
    fun migrate4To5KeepsUserDataAndAddsColor() {
        helper.createDatabase(4).use { db ->
            db.execSQL("INSERT INTO people (id, name, hidden, coverFaceId, centroid, faceCount) VALUES (1, 'Anna', 0, NULL, x'00', 1)")
            db.execSQL("INSERT INTO user_albums (id, name, createdAt) VALUES (1, 'Trip', 1)")
            db.execSQL("INSERT INTO user_album_items (albumId, mediaId, addedAt) VALUES (1, 100, 2)")
            db.execSQL("INSERT INTO not_duplicates (a, b) VALUES (100, 101)")
            db.execSQL(
                "INSERT INTO media_info (mediaId, dateModified, dhash, sharpness, place, text, textScanned) " +
                    "VALUES (100, 5, 42, 1.5, 'Paris, France', 'hello', 1)"
            )
        }

        helper.runMigrationsAndValidate(5, listOf(SearchDatabase.MIGRATION_4_5)).use { db ->
            assertEquals(listOf("1|Anna"), rows(db, "SELECT id, name FROM people"))
            assertEquals(listOf("1|Trip|100"), rows(db, "SELECT a.id, a.name, i.mediaId FROM user_albums a JOIN user_album_items i ON i.albumId = a.id"))
            assertEquals(listOf("100|101"), rows(db, "SELECT a, b FROM not_duplicates"))
            // What was read stays; the color is unknown until the worker reads it.
            assertEquals(
                listOf("100|42|Paris, France|hello|1|null"),
                rows(db, "SELECT mediaId, dhash, place, text, textScanned, color FROM media_info"),
            )
        }
    }

    private fun rows(db: SQLiteConnection, sql: String): List<String> = db.prepare(sql).use { st ->
        buildList {
            while (st.step()) {
                add((0 until st.getColumnCount()).joinToString("|") { i -> if (st.isNull(i)) "null" else st.getText(i) })
            }
        }
    }
}
