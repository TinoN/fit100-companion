package app.fit100companion.data

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.AutoMigrationSpec
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import app.fit100companion.model.ModelJson
import app.fit100companion.model.vo2MaxOrNull

/** The app's single local database. Nothing in it ever leaves the phone. */
@Database(
    entities = [
        SessionEntity::class,
        RawRecordEntity::class,
        DailyActivityEntity::class,
        DailyHealthEntity::class,
        HeartRateRecordingEntity::class,
        HeartRateSampleEntity::class,
        MeditationSessionEntity::class,
        MeditationHeartRateEntity::class,
    ],
    version = 6,
    exportSchema = true,
    autoMigrations = [
        AutoMigration(from = 1, to = 2),
        AutoMigration(from = 2, to = 3, spec = SessionVo2MaxBackfill::class),
        // Version 5 adds the live heart-rate recordings and their readings.
        AutoMigration(from = 4, to = 5),
        // Version 6 adds the meditation sits and the heart rate recorded during them.
        AutoMigration(from = 5, to = 6),
    ],
)
abstract class CompanionDatabase : RoomDatabase() {
    abstract fun sessions(): SessionDao
    abstract fun rawRecords(): RawRecordDao
    abstract fun dailyActivity(): DailyActivityDao
    abstract fun dailyHealth(): DailyHealthDao
    abstract fun heartRate(): HeartRateDao
    abstract fun meditation(): MeditationDao

    companion object {
        const val FILE_NAME = "fit100-companion.db"

        /**
         * Opens the archive for durability first: a transaction that returned is on the storage.
         * The journal is a rollback journal ([RoomDatabase.JournalMode.TRUNCATE]), so the database
         * has one connection, and that connection syncs every commit to storage
         * ([DURABLE_SYNC]): a power cut right after a sync saved a record cannot lose it, which
         * write-ahead logging with its lower default sync level can. The archive's writes are a
         * few kilobytes per sync, so the cost does not show.
         */
        fun open(context: Context): CompanionDatabase =
            Room.databaseBuilder(context.applicationContext, CompanionDatabase::class.java, FILE_NAME)
                .addMigrations(MIGRATION_3_4)
                .setJournalMode(JournalMode.TRUNCATE)
                .addCallback(DurableCommits)
                .build()

        /** `PRAGMA synchronous` level 2: every commit waits until it is on the storage. */
        const val DURABLE_SYNC = 2

        /** Sets [DURABLE_SYNC] on the connection whenever the database opens. */
        private object DurableCommits : Callback() {
            override fun onOpen(db: SupportSQLiteDatabase) {
                db.query("PRAGMA synchronous = FULL").use { it.moveToFirst() }
            }
        }

        /**
         * Version 4 gives sessions imported from a file the key every import format shares.
         * Sessions imported from GPX had ids "gpx-<start>"; it is now "import-<start>" (see
         * [app.fit100companion.model.TrainingSession.importedIdFor]), so a run imported before is
         * still found when the same run comes again as GPX, TCX or FIT. The id is renamed in its
         * column and in the stored JSON, where it is always the first field; a run already stored
         * under its new id keeps it, and the older copy is left as it is rather than lost.
         *
         * Two preview builds each called their database version 3: one added the VO2max column
         * (the version 3 here), the other renamed the ids without adding the column. Coming from
         * either, this step ends at the same version 4: it adds and fills the VO2max column where
         * it is missing, and renames whatever ids are still "gpx-" (none, after the other preview).
         */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                if (!db.hasColumn(table = "sessions", column = "vo2_max")) {
                    db.execSQL("ALTER TABLE `sessions` ADD COLUMN `vo2_max` INTEGER")
                    backfillSessionVo2Max(db)
                }
                db.execSQL(
                    """
                    UPDATE sessions
                    SET id = 'import-' || substr(id, 5), json = '{"id":"import-' || substr(json, 12)
                    WHERE id LIKE 'gpx-%' AND substr(json, 1, 11) = '{"id":"gpx-'
                    AND NOT EXISTS (SELECT 1 FROM sessions AS taken WHERE taken.id = 'import-' || substr(sessions.id, 5))
                    """.trimIndent(),
                )
            }
        }
    }
}

/**
 * Version 3 gives sessions a VO2max column. Sessions stored before keep their estimate in their
 * JSON only, so it is copied over once; a row whose JSON cannot be read keeps no value.
 */
class SessionVo2MaxBackfill : AutoMigrationSpec {
    override fun onPostMigrate(db: SupportSQLiteDatabase) = backfillSessionVo2Max(db)
}

private fun backfillSessionVo2Max(db: SupportSQLiteDatabase) {
    val estimates = buildList {
        db.query("SELECT id, json FROM sessions").use { rows ->
            while (rows.moveToNext()) {
                val vo2Max = runCatching { ModelJson.decodeSession(rows.getString(1)).summary.vo2MaxOrNull }.getOrNull()
                if (vo2Max != null) add(rows.getString(0) to vo2Max)
            }
        }
    }
    estimates.forEach { (id, vo2Max) -> db.execSQL("UPDATE sessions SET vo2_max = ? WHERE id = ?", arrayOf<Any>(vo2Max, id)) }
}

private fun SupportSQLiteDatabase.hasColumn(table: String, column: String): Boolean =
    query("PRAGMA table_info(`$table`)").use { rows ->
        val nameIndex = rows.getColumnIndexOrThrow("name")
        generateSequence { if (rows.moveToNext()) rows.getString(nameIndex) else null }.any { it == column }
    }
