package app.fit100companion.data

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import app.fit100companion.model.ModelJson
import app.fit100companion.model.SampleSessions
import app.fit100companion.model.TrainingSession
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), CompanionDatabase::class.java)

    @Test
    fun `version 1 data survives the migration that adds daily health`() {
        helper.createDatabase(DB, 1).use { db ->
            db.execSQL(
                "INSERT INTO daily_activity (date, steps, calories, distance_meters, active_seconds, json) " +
                    "VALUES ('2015-11-14', 8000, 400, 6000, 3600, '{}')",
            )
        }
        helper.runMigrationsAndValidate(DB, 2, true).use { db ->
            db.query("SELECT steps FROM daily_activity WHERE date = '2015-11-14'").use { cursor ->
                cursor.moveToFirst()
                assertEquals(8000, cursor.getInt(0))
            }
            db.query("SELECT COUNT(*) FROM daily_health").use { cursor ->
                cursor.moveToFirst()
                assertEquals(0, cursor.getInt(0))
            }
        }
    }

    @Test
    fun `version 3 copies each stored session's VO2max out of its JSON`() {
        val run = SampleSessions.outdoorRun()
        val yoga = SampleSessions.yoga().copy(id = "yoga")
        helper.createDatabase(DB, 2).use { db ->
            db.insert("sessions", SQLiteDatabase.CONFLICT_FAIL, row(run))
            db.insert("sessions", SQLiteDatabase.CONFLICT_FAIL, row(yoga))
            db.insert("sessions", SQLiteDatabase.CONFLICT_FAIL, row(run.copy(id = "unreadable"), json = "{not json"))
        }
        helper.runMigrationsAndValidate(DB, 3, true).use { db ->
            assertTrue(run.summary.vo2Max > 0)
            assertEquals(mapOf(run.id to run.summary.vo2Max, yoga.id to null, "unreadable" to null), vo2MaxById(db))
        }
    }

    @Test
    fun `sessions imported from gpx take the import key every format shares`() {
        helper.createDatabase(DB, 2).use { db ->
            insertSession(db, "gpx-1425719700", """{"id":"gpx-1425719700","startEpochSecond":1425719700,"title":"Laufen im Freien"}""")
            insertSession(db, "session-1425844800", """{"id":"session-1425844800","startEpochSecond":1425844800}""")
        }
        helper.runMigrationsAndValidate(DB, 4, true, CompanionDatabase.MIGRATION_3_4).use { db ->
            assertEquals(
                listOf(
                    "import-1425719700" to """{"id":"import-1425719700","startEpochSecond":1425719700,"title":"Laufen im Freien"}""",
                    "session-1425844800" to """{"id":"session-1425844800","startEpochSecond":1425844800}""",
                ),
                idAndJson(db),
                "the imported run is renamed in its column and its JSON; a synced one is left alone",
            )
        }
    }

    @Test
    fun `version 2 reaches version 4 with VO2max filled and gpx imports renamed`() {
        val synced = SampleSessions.outdoorRun()
        val imported = SampleSessions.outdoorRun().copy(id = "gpx-1425719700", title = "Laufen im Freien")
        val yoga = SampleSessions.yoga().copy(id = "yoga")
        helper.createDatabase(DB, 2).use { db ->
            listOf(synced, imported, yoga).forEach { db.insert("sessions", SQLiteDatabase.CONFLICT_FAIL, row(it)) }
        }
        helper.runMigrationsAndValidate(DB, 4, true, CompanionDatabase.MIGRATION_3_4).use { db ->
            assertEquals(
                mapOf(synced.id to synced.summary.vo2Max, "import-1425719700" to imported.summary.vo2Max, yoga.id to null),
                vo2MaxById(db),
            )
            val renamed = ModelJson.decodeSession(idAndJson(db).toMap().getValue("import-1425719700"))
            assertEquals(imported.copy(id = "import-1425719700"), renamed, "nothing but the id changes in the stored session")
        }
    }

    @Test
    fun `the VO2max preview's version 3 keeps its estimates and renames gpx imports`() {
        val imported = SampleSessions.outdoorRun().copy(id = "gpx-1425719700")
        helper.createDatabase(DB, 3).use { db ->
            db.insert("sessions", SQLiteDatabase.CONFLICT_FAIL, row(imported).apply { put("vo2_max", 51) })
        }
        helper.runMigrationsAndValidate(DB, 4, true, CompanionDatabase.MIGRATION_3_4).use { db ->
            assertEquals(mapOf("import-1425719700" to 51), vo2MaxById(db), "the stored estimate is kept, not computed again")
        }
    }

    @Test
    fun `the import preview's version 3, without a VO2max column, gains it filled`() {
        val imported = SampleSessions.outdoorRun().copy(id = "import-1425719700")
        val yoga = SampleSessions.yoga().copy(id = "yoga")
        createImportPreviewVersion3(imported, yoga)
        helper.runMigrationsAndValidate(DB, 4, true, CompanionDatabase.MIGRATION_3_4).use { db ->
            assertEquals(mapOf(imported.id to imported.summary.vo2Max, yoga.id to null), vo2MaxById(db))
        }
    }

    @Test
    fun `the app opens the import preview's version 3 database and shows every session`() {
        val imported = SampleSessions.outdoorRun().copy(id = "import-1425719700")
        val yoga = SampleSessions.yoga().copy(id = "yoga")
        createImportPreviewVersion3(imported, yoga, name = CompanionDatabase.FILE_NAME)
        val database = CompanionDatabase.open(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            val sessions = runBlocking { TrainingRepository(database).observeSessions().first() }.associateBy { it.id }
            assertEquals(setOf(imported.id, yoga.id), sessions.keys)
            assertEquals(imported.summary.vo2Max, sessions.getValue(imported.id).vo2Max)
        } finally {
            database.close()
        }
    }

    @Test
    fun `a gpx import already stored under its new key is left as it is rather than lost`() {
        val older = SampleSessions.outdoorRun().copy(id = "gpx-1425719700")
        val newer = SampleSessions.outdoorRun().copy(id = "import-1425719700")
        helper.createDatabase(DB, 3).use { db ->
            listOf(older, newer).forEach { db.insert("sessions", SQLiteDatabase.CONFLICT_FAIL, row(it)) }
        }
        helper.runMigrationsAndValidate(DB, 4, true, CompanionDatabase.MIGRATION_3_4).use { db ->
            assertEquals(listOf(older.id, newer.id), idAndJson(db).map { it.first })
        }
    }

    @Test
    fun `version 5 adds live heart-rate recordings and keeps every session`() {
        val run = SampleSessions.outdoorRun()
        helper.createDatabase(DB, 4).use { db -> db.insert("sessions", SQLiteDatabase.CONFLICT_FAIL, row(run)) }
        helper.runMigrationsAndValidate(DB, 5, true).use { db ->
            assertEquals(listOf(run.id), idAndJson(db).map { it.first })
            db.execSQL("INSERT INTO heart_rate_recordings (id, started_at_epoch_millis, sample_count) VALUES (1, 1000, 0)")
            db.execSQL("INSERT INTO heart_rate_samples (recording_id, at_epoch_millis, bpm) VALUES (1, 2000, 80)")
            db.query("SELECT bpm FROM heart_rate_samples WHERE recording_id = 1").use { cursor ->
                cursor.moveToFirst()
                assertEquals(80, cursor.getInt(0))
            }
        }
    }

    @Test
    fun `version 6 adds meditation sits and keeps every session and heart-rate recording`() {
        val run = SampleSessions.outdoorRun()
        helper.createDatabase(DB, 5).use { db ->
            db.insert("sessions", SQLiteDatabase.CONFLICT_FAIL, row(run))
            db.execSQL("INSERT INTO heart_rate_recordings (id, started_at_epoch_millis, sample_count) VALUES (1, 1000, 0)")
            db.execSQL("INSERT INTO heart_rate_samples (recording_id, at_epoch_millis, bpm) VALUES (1, 2000, 80)")
        }
        helper.runMigrationsAndValidate(DB, 6, true).use { db ->
            assertEquals(listOf(run.id), idAndJson(db).map { it.first })
            db.query("SELECT bpm FROM heart_rate_samples WHERE recording_id = 1").use { cursor ->
                cursor.moveToFirst()
                assertEquals(80, cursor.getInt(0))
            }
            db.execSQL(
                "INSERT INTO meditation_sessions (id, start_epoch_millis, utc_offset_seconds, end_epoch_millis, settle_seconds, " +
                    "planned_main_seconds, planned_metta_seconds, main_seconds, metta_seconds, completed, finished, title, heart_rate_count) " +
                    "VALUES ('meditation-1000', 1000, 3600, 3301000, 8, 2700, 600, 2700, 600, 1, 1, NULL, 1)",
            )
            db.execSQL("INSERT INTO meditation_heart_rate (meditation_id, at_epoch_millis, bpm) VALUES ('meditation-1000', 2000, 62)")
            db.query("SELECT metta_seconds FROM meditation_sessions WHERE id = 'meditation-1000'").use { cursor ->
                cursor.moveToFirst()
                assertEquals(600, cursor.getInt(0))
            }
        }
    }

    @Test
    fun `a fresh install creates the database at version 6, empty, with the tables every upgrade reaches`() {
        // A new phone has no database file yet: the app creates it straight away at its version.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertFalse(context.getDatabasePath(CompanionDatabase.FILE_NAME).exists())
        val fresh = CompanionDatabase.open(context)
        val freshSchema = try {
            runBlocking {
                // What the app reads as it starts: no sit left open, and nothing kept yet.
                MeditationRepository(fresh).finishInterrupted()
                HeartRateRepository(fresh).finishInterrupted()
                assertTrue(MeditationRepository(fresh).all().isEmpty())
                assertTrue(HeartRateRepository(fresh).recordings().first().isEmpty())
                assertTrue(TrainingRepository(fresh).observeSessions().first().isEmpty())
                assertTrue(TrainingRepository(fresh).allRawRecords().isEmpty())
                assertTrue(TrainingRepository(fresh).observeDaily("2000-01-01", "2100-12-31").first().isEmpty())
                assertTrue(TrainingRepository(fresh).observeHealth("2000-01-01", "2100-12-31").first().isEmpty())
            }
            fresh.openHelper.readableDatabase.let { db ->
                assertEquals(6, db.version)
                schemaOf(db)
            }
        } finally {
            fresh.close()
        }

        // The first version's empty database, upgraded through every step, ends the same.
        helper.createDatabase(DB, 1).close()
        val upgraded = helper.runMigrationsAndValidate(DB, 6, true, CompanionDatabase.MIGRATION_3_4).use { schemaOf(it) }
        assertEquals(upgraded, freshSchema)
    }

    /**
     * Each table's columns, indices and foreign keys as SQLite describes them, without Room's and
     * Android's own tables. A column added later with "DEFAULT NULL" has no default either.
     */
    private fun schemaOf(db: SupportSQLiteDatabase): Map<String, List<String>> {
        val tables = rows(db, "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name NOT IN ('android_metadata', 'room_master_table')") { it.getString(0) }
        return tables.sorted().associateWith { table ->
            val columns = rows(db, "PRAGMA table_info(`$table`)") { c ->
                val default = c.getString(4)?.takeUnless { it.equals("NULL", ignoreCase = true) }
                "column ${c.getString(1)} ${c.getString(2)} notnull=${c.getInt(3)} default=$default pk=${c.getInt(5)}"
            }
            val indices = rows(db, "PRAGMA index_list(`$table`)") { c -> c.getString(1) to c.getInt(2) }.map { (name, unique) ->
                "index $name unique=$unique on " + rows(db, "PRAGMA index_info(`$name`)") { c -> c.getString(2) }.joinToString()
            }
            val keys = rows(db, "PRAGMA foreign_key_list(`$table`)") { c ->
                "foreign key ${c.getString(3)} -> ${c.getString(2)}.${c.getString(4)} on delete ${c.getString(6)}"
            }
            (columns + indices + keys).sorted()
        }
    }

    private fun <T> rows(db: SupportSQLiteDatabase, sql: String, read: (Cursor) -> T): List<T> =
        db.query(sql).use { c -> buildList { while (c.moveToNext()) add(read(c)) } }

    /** The database a build of the import preview left: version 3 with the version 2 tables, imported ids renamed. */
    private fun createImportPreviewVersion3(vararg sessions: TrainingSession, name: String = DB) {
        helper.createDatabase(name, 2).use { db ->
            sessions.forEach { db.insert("sessions", SQLiteDatabase.CONFLICT_FAIL, row(it)) }
            db.version = 3
        }
    }

    private fun vo2MaxById(db: SupportSQLiteDatabase): Map<String, Int?> = buildMap {
        db.query("SELECT id, vo2_max FROM sessions").use { c ->
            while (c.moveToNext()) put(c.getString(0), if (c.isNull(1)) null else c.getInt(1))
        }
    }

    private fun idAndJson(db: SupportSQLiteDatabase): List<Pair<String, String>> =
        db.query("SELECT id, json FROM sessions ORDER BY id").use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) }
        }

    private fun row(session: TrainingSession, json: String = ModelJson.encodeSession(session)) = ContentValues().apply {
        put("id", session.id)
        put("start_epoch_second", session.startEpochSecond)
        put("utc_offset_seconds", session.utcOffsetSeconds)
        put("sport_kind", session.sport.kind.name)
        put("sport_code", session.sport.idoCode)
        put("duration_seconds", session.summary.durationSeconds)
        put("distance_meters", session.summary.distanceMeters)
        put("calories", session.summary.calories)
        put("avg_heart_rate", session.summary.heartRate.avg)
        put("has_gps", session.hasGpsTrack)
        put("title", session.title)
        put("model_version", TrainingRepository.MODEL_VERSION)
        put("json", json)
    }

    private fun insertSession(db: SupportSQLiteDatabase, id: String, json: String) {
        db.execSQL(
            "INSERT INTO sessions (id, start_epoch_second, utc_offset_seconds, sport_kind, sport_code, duration_seconds, " +
                "distance_meters, calories, avg_heart_rate, has_gps, title, model_version, json) " +
                "VALUES (?, 0, 0, 'OUTDOOR_RUNNING', -1, 600, 1800, 0, 0, 1, NULL, 3, ?)",
            arrayOf(id, json),
        )
    }

    private companion object {
        const val DB = "migration-test.db"
    }
}
