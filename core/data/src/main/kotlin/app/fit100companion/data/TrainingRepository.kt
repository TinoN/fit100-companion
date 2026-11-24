package app.fit100companion.data

import androidx.room.withTransaction
import app.fit100companion.model.DailyActivity
import app.fit100companion.model.DailyHealth
import app.fit100companion.model.IdoSportCatalog
import app.fit100companion.model.ModelJson
import app.fit100companion.model.RawRecordKind
import app.fit100companion.model.RawWatchRecord
import app.fit100companion.model.SessionOverview
import app.fit100companion.model.SportKind
import app.fit100companion.model.StoredRawRecord
import app.fit100companion.model.TrainingSession
import app.fit100companion.model.covers
import app.fit100companion.model.mergedOnto
import app.fit100companion.model.vo2MaxOrNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * What saving a copy of a day, a night or a workout did on the phone, which is the complete
 * archive: the watch keeps a rolling window, and the phone keeps everything it ever received,
 * replacing a copy only by one that holds at least as much.
 */
enum class Saved {
    /** The phone held nothing under its identity: it is saved. */
    NEW,

    /** The phone held a copy this one covers (holds at least as much): it is replaced. */
    REPLACED,

    /** The phone's copy is the same, or holds something this one lacks: it stays. */
    KEPT,
    ;

    /** True when the phone holds more than before. */
    val changed: Boolean get() = this != KEPT
}

/** What laying a copy of a health day onto the phone's did: to its readings (heart rate, SpO2, stress), and to its night. */
data class HealthSave(val readings: Saved?, val night: Saved?)

/** Local storage for sessions, the raw watch bytes behind them, and daily data. */
class TrainingRepository(private val db: CompanionDatabase) {

    /**
     * Stores a parsed session together with the raw records it came from, under its identity (its
     * start, [TrainingSession.id]). Re-syncing the same session replaces the parsed data but keeps
     * the user's title, and the GPS track and pool-swim details when the new copy comes without
     * them (the watch hands workouts, tracks and swims out separately). A session decoded from a
     * pool-swim record alone never replaces a workout the watch recorded with the same start: it
     * only adds its swim details to it. Returns whether the session was new to the phone.
     */
    suspend fun saveSession(session: TrainingSession, raw: List<RawWatchRecord> = emptyList()): Boolean = db.withTransaction {
        val row = db.sessions().get(session.id)
        val stored = row?.let { ModelJson.decodeSession(it.json) }
        val merged = if (stored != null && session.isSwimRecordOnly && !stored.isSwimRecordOnly) {
            stored.copy(swim = session.swim ?: stored.swim)
        } else {
            session.copy(
                title = session.title ?: row?.title,
                gpsTrack = session.gpsTrack ?: stored?.gpsTrack,
                swim = session.swim ?: stored?.swim,
            )
        }
        db.sessions().upsert(merged.toEntity())
        raw.forEach { record ->
            db.rawRecords().insert(record.toEntity(sessionId = merged.id))
            db.rawRecords().linkToSession(record.sha256, merged.id)
        }
        row == null
    }

    /**
     * Stores a session imported from a file, unless one with the same id is already on the phone.
     * The id is the import's deduplication key, the same for every file format (see
     * [TrainingSession.importedIdFor]), so importing the same run again, from the same file or
     * another export of it, changes nothing, and the session already there keeps the user's edits.
     * Returns whether the session was new.
     */
    suspend fun addImported(session: TrainingSession): Boolean {
        require(session.origin.isImported) { "session ${session.id} was not imported" }
        return db.sessions().insertIfAbsent(session.toEntity()) != -1L
    }

    /** Keeps raw records that could not be parsed yet, so a later app version can retry. */
    suspend fun saveUnparsed(raw: List<RawWatchRecord>) {
        db.withTransaction { raw.forEach { db.rawRecords().insert(it.toEntity(sessionId = null)) } }
    }

    suspend fun session(id: String): TrainingSession? = db.sessions().get(id)?.let { ModelJson.decodeSession(it.json) }

    fun observeSessions(): Flow<List<SessionOverview>> = db.sessions().observeAll().map { rows -> rows.map { it.toOverview() } }

    suspend fun sessionsBetween(fromEpochSecond: Long, toEpochSecond: Long): List<SessionOverview> =
        db.sessions().between(fromEpochSecond, toEpochSecond).map { it.toOverview() }

    suspend fun rename(id: String, title: String?) {
        db.withTransaction {
            val row = db.sessions().get(id) ?: return@withTransaction
            val session = ModelJson.decodeSession(row.json).copy(title = title)
            db.sessions().upsert(session.toEntity())
        }
    }

    /**
     * Deletes a session together with the raw records it was decoded from, so reading the kept
     * records again never brings it back.
     */
    suspend fun delete(id: String) {
        db.withTransaction {
            db.sessions().delete(id)
            db.rawRecords().deleteForSession(id)
        }
    }

    /**
     * Gives every session still saved with an unknown sport the sport [catalog] now knows its watch
     * code as, so workouts synced before a code was mapped show their sport without a sync. Only
     * unknown sports change; everything else about the session stays. Returns the number changed.
     */
    suspend fun resolveUnknownSports(catalog: IdoSportCatalog): Int = db.withTransaction {
        db.sessions().ofSportKind(SportKind.UNKNOWN.name).count { row ->
            val session = ModelJson.decodeSession(row.json)
            val sport = catalog.resolve(session.sport.idoCode)
            if (sport.kind == SportKind.UNKNOWN) return@count false
            db.sessions().upsert(session.copy(sport = sport).toEntity())
            true
        }
    }

    /** The ids of every session on the phone. */
    suspend fun sessionIds(): Set<String> = db.sessions().ids().toSet()

    suspend fun rawRecordsFor(sessionId: String): List<RawWatchRecord> = db.rawRecords().forSession(sessionId).map { it.toModel() }

    suspend fun unparsedRawRecords(): List<RawWatchRecord> = db.rawRecords().unlinked().map { it.toModel() }

    /** Every raw record on the phone, oldest first, with the session each one became, if any. */
    suspend fun allRawRecords(): List<StoredRawRecord> = db.rawRecords().all().map { StoredRawRecord(it.toModel(), it.sessionId) }

    /** Raw records of [kinds], oldest first, with the session each one became, if any. */
    suspend fun storedRawRecords(vararg kinds: RawRecordKind): List<StoredRawRecord> =
        db.rawRecords().ofKinds(kinds.map { it.name }).map { StoredRawRecord(it.toModel(), it.sessionId) }

    /**
     * Gives each kept record of kind [from] the kind [kindOf] names for its bytes, leaving the ones
     * it names none for. Returns the records that changed kind, with their new kind.
     */
    suspend fun reclassify(from: RawRecordKind, kindOf: (ByteArray) -> RawRecordKind?): List<RawWatchRecord> = db.withTransaction {
        db.rawRecords().ofKinds(listOf(from.name)).mapNotNull { row ->
            val kind = kindOf(row.bytes)?.takeIf { it != from } ?: return@mapNotNull null
            if (db.rawRecords().changeKind(row.sha256, from.name, kind.name) == 0) return@mapNotNull null
            RawWatchRecord(kind, row.receivedAtEpochMillis, row.bytes)
        }
    }

    /**
     * Saves [day] under its date, unless the phone already holds a copy of that day that [day]
     * does not cover (see [covers]): a partial snapshot taken during the day is replaced by the
     * watch's final copy of it, and an older or shorter copy never replaces a better one.
     */
    suspend fun saveDaily(day: DailyActivity): Saved = db.withTransaction {
        val stored = db.dailyActivity().get(day.date)?.let { ModelJson.decodeDaily(it.json) }
        when {
            stored == null -> Saved.NEW.also { writeDaily(day) }
            stored == day || !day.covers(stored) -> Saved.KEPT
            else -> Saved.REPLACED.also { writeDaily(day) }
        }
    }

    /**
     * Saves [day] under its date whatever the phone holds: only for a day decoded again from the
     * raw records the phone keeps of it, when the decoding itself changed.
     */
    suspend fun replaceDaily(day: DailyActivity) = writeDaily(day)

    private suspend fun writeDaily(day: DailyActivity) {
        db.dailyActivity().upsert(
            DailyActivityEntity(day.date, day.steps, day.calories, day.distanceMeters, day.activeSeconds, ModelJson.encodeDaily(day)),
        )
    }

    /** Days from [fromDate] to [toDate] inclusive (ISO yyyy-MM-dd). */
    fun observeDaily(fromDate: String, toDate: String): Flow<List<DailyActivity>> =
        db.dailyActivity().observeRange(fromDate, toDate).map { rows -> rows.map { ModelJson.decodeDaily(it.json) } }

    suspend fun saveHealth(day: DailyHealth) {
        db.dailyHealth().upsert(DailyHealthEntity(day.date, ModelJson.encodeHealth(day)))
    }

    /**
     * Lays the readings in [day] onto what is stored for that date. The watch syncs sleep, heart
     * rate, stress and SpO2 separately, so each block is merged on its own, and replaces the
     * stored block only when it covers it (see [mergedOnto]). Returns what changed: the day's
     * readings and its night, each null when [day] carries none of it.
     */
    suspend fun mergeHealth(day: DailyHealth): HealthSave = db.withTransaction {
        val stored = db.dailyHealth().get(day.date)?.let { ModelJson.decodeHealth(it.json) }
        val merged = day.mergedOnto(stored)
        if (merged != stored) saveHealth(merged)
        fun <T> saved(copy: T?, before: T?, after: T?): Saved? = when {
            copy == null -> null
            before == null -> Saved.NEW
            before == after -> Saved.KEPT
            else -> Saved.REPLACED
        }
        val readings = listOfNotNull(
            saved(day.heartRate, stored?.heartRate, merged.heartRate),
            saved(day.spo2, stored?.spo2, merged.spo2),
            saved(day.stress, stored?.stress, merged.stress),
        ).minByOrNull { it.ordinal }
        HealthSave(readings, saved(day.sleep, stored?.sleep, merged.sleep))
    }

    /** Health readings from [fromDate] to [toDate] inclusive (ISO yyyy-MM-dd). */
    fun observeHealth(fromDate: String, toDate: String): Flow<List<DailyHealth>> =
        db.dailyHealth().observeRange(fromDate, toDate).map { rows -> rows.map { ModelJson.decodeHealth(it.json) } }

    /** Daily activity from [fromDate] to [toDate] inclusive (ISO yyyy-MM-dd), oldest first, read once. */
    suspend fun dailyBetween(fromDate: String, toDate: String): List<DailyActivity> =
        db.dailyActivity().range(fromDate, toDate).map { ModelJson.decodeDaily(it.json) }

    /** Health readings from [fromDate] to [toDate] inclusive (ISO yyyy-MM-dd), oldest first, read once. */
    suspend fun healthBetween(fromDate: String, toDate: String): List<DailyHealth> =
        db.dailyHealth().range(fromDate, toDate).map { ModelJson.decodeHealth(it.json) }

    /**
     * Adds a session from a backup unless one with its id is on the phone, which then keeps the
     * user's edits, and the raw records behind it either way, linked to it unless they already
     * belong to a session. Returns whether the session was new.
     */
    suspend fun restoreSession(session: TrainingSession, raw: List<RawWatchRecord>): Boolean = db.withTransaction {
        val added = db.sessions().insertIfAbsent(session.toEntity()) != -1L
        raw.forEach { record ->
            db.rawRecords().insert(record.toEntity(sessionId = session.id))
            db.rawRecords().linkIfUnlinked(record.sha256, session.id)
        }
        added
    }

    /** Adds raw records from a backup that belong to no session; returns how many were new. */
    suspend fun restoreUnlinked(raw: List<RawWatchRecord>): Int = db.withTransaction {
        raw.count { db.rawRecords().insert(it.toEntity(sessionId = null)) != -1L }
    }

    /** Adds a day of activity from a backup unless the phone holds that day; returns whether it was new. */
    suspend fun restoreDaily(day: DailyActivity): Boolean = db.dailyActivity().insertIfAbsent(
        DailyActivityEntity(day.date, day.steps, day.calories, day.distanceMeters, day.activeSeconds, ModelJson.encodeDaily(day)),
    ) != -1L

    /**
     * Adds a day of health readings from a backup: a day the phone lacks is added whole; for a day
     * it holds, only the blocks it lacks are filled in, and what it has stays. Returns whether
     * anything was added.
     */
    suspend fun restoreHealth(day: DailyHealth): Boolean = db.withTransaction {
        val stored = db.dailyHealth().get(day.date)?.let { ModelJson.decodeHealth(it.json) }
        val merged = if (stored == null) {
            day
        } else {
            stored.copy(
                sleep = stored.sleep ?: day.sleep,
                heartRate = stored.heartRate ?: day.heartRate,
                stress = stored.stress ?: day.stress,
                spo2 = stored.spo2 ?: day.spo2,
            )
        }
        if (merged == stored) return@withTransaction false
        saveHealth(merged)
        true
    }

    companion object {
        /**
         * Bumped when the stored session JSON changes shape (2: sessions carry their decode gaps;
         * 3: sessions carry their origin, tracks may carry point times and altitudes; 4: series may
         * carry the laps an imported file recorded, origins name TCX and FIT imports; 5: sessions
         * may carry a pool swim).
         */
        const val MODEL_VERSION = 5
    }
}

private fun TrainingSession.toEntity() = SessionEntity(
    id = id,
    startEpochSecond = startEpochSecond,
    utcOffsetSeconds = utcOffsetSeconds,
    sportKind = sport.kind.name,
    sportCode = sport.idoCode,
    durationSeconds = summary.durationSeconds,
    distanceMeters = summary.distanceMeters,
    calories = summary.calories,
    avgHeartRate = summary.heartRate.avg,
    hasGps = hasGpsTrack,
    title = title,
    modelVersion = TrainingRepository.MODEL_VERSION,
    json = ModelJson.encodeSession(this),
    vo2Max = summary.vo2MaxOrNull,
)

private fun SessionEntity.toOverview() = SessionOverview(
    id = id,
    startEpochSecond = startEpochSecond,
    utcOffsetSeconds = utcOffsetSeconds,
    sportKind = runCatching { SportKind.valueOf(sportKind) }.getOrDefault(SportKind.UNKNOWN),
    durationSeconds = durationSeconds,
    distanceMeters = distanceMeters,
    calories = calories,
    avgHeartRate = avgHeartRate,
    hasGps = hasGps,
    title = title,
    vo2Max = vo2Max,
)

private fun RawWatchRecord.toEntity(sessionId: String?) =
    RawRecordEntity(kind = kind.name, receivedAtEpochMillis = receivedAtEpochMillis, sha256 = sha256, bytes = bytes, sessionId = sessionId)

private fun RawRecordEntity.toModel() = RawWatchRecord(
    kind = runCatching { RawRecordKind.valueOf(kind) }.getOrDefault(RawRecordKind.OTHER),
    receivedAtEpochMillis = receivedAtEpochMillis,
    bytes = bytes,
)
