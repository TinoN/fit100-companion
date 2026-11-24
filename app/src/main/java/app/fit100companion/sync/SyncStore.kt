package app.fit100companion.sync

import app.fit100companion.data.TrainingRepository
import app.fit100companion.model.DailyActivity
import app.fit100companion.model.RawRecordKind
import app.fit100companion.model.RawWatchRecord
import app.fit100companion.model.StoredRawRecord
import app.fit100companion.protocol.frame.RecordFormatException
import app.fit100companion.protocol.parse.DailyRecord
import app.fit100companion.protocol.parse.DailyRecordParser
import app.fit100companion.protocol.parse.SessionAssembler
import app.fit100companion.protocol.parse.keptKindOf
import app.fit100companion.protocol.sync.KeptRecordReplay
import app.fit100companion.protocol.sync.SyncDataType
import app.fit100companion.protocol.sync.SyncOutput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.ZoneId

/** What reading the kept records again brought: workouts new to the list (restored or newly decoded), and routes joined to a workout. */
data class KeptRecovery(val sessions: Int, val tracks: Int) {
    companion object {
        val NONE = KeptRecovery(0, 0)
    }
}

/**
 * What saving brought the phone: workouts new to it, and the days and nights (by date) it now
 * holds more of than before. A copy the phone already held as well or better counts for nothing.
 */
data class SyncSaved(
    val workouts: Int = 0,
    val days: Set<String> = emptySet(),
    val nights: Set<String> = emptySet(),
) {
    operator fun plus(other: SyncSaved) = SyncSaved(workouts + other.workouts, days + other.days, nights + other.nights)

    /** True when nothing on the phone changed. */
    val nothing: Boolean get() = workouts == 0 && days.isEmpty() && nights.isEmpty()

    companion object {
        val NONE = SyncSaved()
    }
}

/**
 * What restoring raw records from a file brought: the workouts it read, those new to the phone and
 * those it held already (by id), routes joined to a workout the phone held without one, the days
 * and nights (by date) the phone now holds more of.
 */
data class KeptImport(
    val added: List<String> = emptyList(),
    val existing: List<String> = emptyList(),
    val routesAdded: Int = 0,
    val days: Set<String> = emptySet(),
    val nights: Set<String> = emptySet(),
)

/**
 * Saves what a sync hands out, type by type, into the local database, which is the complete,
 * growing archive of everything the watch ever handed over: sessions with their raw records, days
 * of activity and health and nights of sleep, each under its own identity (its date, the morning a
 * night ended, a workout's start), and the raw bytes of everything, decoded or not, so a later
 * app version can read them without syncing again. A copy of a day, night or workout replaces the
 * one the phone holds only when it holds at least as much (see [TrainingRepository.saveDaily] and
 * [TrainingRepository.mergeHealth]); nothing is ever deleted by a sync. Answers in which the watch
 * sent no session are kept raw too, as evidence of what it sent.
 */
class SyncStore(
    private val repository: TrainingRepository,
    /** The raw journal every record of a sync is appended to, before the database, and before its close. */
    private val journal: RawJournal? = null,
) {
    suspend fun save(output: SyncOutput): SyncSaved = mutex.withLock {
        // The journal first: the watch's own bytes are on the phone twice before the close.
        journal?.let { withContext(Dispatchers.IO) { it.append(output.rawRecords) } }
        val saved = when (output) {
            is SyncOutput.Sessions -> {
                val workouts = output.sessions.count { repository.saveSession(it.session, it.raw) }
                repository.saveUnparsed(output.emptyAnswers)
                // A track arriving on its own re-saves the workout it joins: that is no new workout.
                // A swim is one, unless it only joins a workout the phone holds.
                SyncSaved(workouts = if (output.type == SyncDataType.GPS) 0 else workouts)
            }
            is SyncOutput.Daily -> {
                val saved = saveDays(output.records)
                repository.saveUnparsed(output.raw)
                saved
            }
        }
        repository.saveUnparsed(output.failures.map { it.raw })
        saved
    }

    /** Saves the days and nights in [records] under their dates; returns what the phone now holds more of. */
    private suspend fun saveDays(records: List<DailyRecord>): SyncSaved {
        val days = mutableSetOf<String>()
        val nights = mutableSetOf<String>()
        for (record in records) {
            when (record) {
                is DailyRecord.Activity -> if (repository.saveDaily(record.day).changed) days += record.day.date
                is DailyRecord.Health -> {
                    val saved = repository.mergeHealth(record.day)
                    if (saved.readings?.changed == true) days += record.day.date
                    if (saved.night?.changed == true) nights += record.day.date
                }
                DailyRecord.Empty -> Unit
            }
        }
        return SyncSaved(days = days, nights = nights)
    }

    /**
     * Gives the records the history test kept raw only ([RawRecordKind.OTHER]) their real kind,
     * read from their header, and saves the days and nights among them under the same rules as a
     * sync: the past days and nights the test pulled become days and nights on the phone. Its
     * workouts and tracks are read by [recoverKept], which should run after this. Runs at every
     * start; with nothing kept as [RawRecordKind.OTHER] it only looks.
     */
    suspend fun adoptKeptOther(): SyncSaved = mutex.withLock {
        val adopted = repository.reclassify(RawRecordKind.OTHER, ::keptKindOf)
        val parser = DailyRecordParser()
        saveDays(adopted.filter { it.kind == RawRecordKind.DAILY }.mapNotNull { decode(parser, it) })
    }

    /**
     * Reads the kept workout, track and pool-swim records again, so every workout the phone holds the bytes
     * of is in the activity list, without the watch. Runs when the app starts and after every sync.
     *
     * - A session whose saved copy is gone while its records stayed linked to it is decoded back
     *   from those records, under its own id (see [KeptRecordReplay.restore]).
     * - Records no session was decoded from yet are read again (see [KeptRecordReplay.replay]): a
     *   workout this app version can decode becomes a session, and a track joins the workout it
     *   belongs to, whether that came in the same round or was saved earlier.
     *
     * A session already on the phone keeps what it has, the user's title and its track included;
     * it only gains a track or pool-swim details it lacked. Nothing is written when nothing changes.
     */
    suspend fun recoverKept(zone: ZoneId): KeptRecovery = mutex.withLock { recoverKeptLocked(zone) }

    private suspend fun recoverKeptLocked(zone: ZoneId): KeptRecovery {
        val stored = repository.storedRawRecords(*WORKOUT_KINDS.toTypedArray())
        if (stored.isEmpty()) return KeptRecovery.NONE
        val ids = repository.sessionIds()
        var sessions = 0
        var tracks = 0
        stored.filter { it.sessionId != null && it.sessionId !in ids }.groupBy({ it.sessionId!! }) { it.record }.forEach { (id, records) ->
            val restored = KeptRecordReplay(zone).restore(id, records) ?: return@forEach
            repository.saveSession(restored.session, restored.raw)
            sessions++
            if (restored.session.hasGpsTrack) tracks++
        }

        val kept = stored.filter { it.sessionId == null }.map { it.record }
        if (kept.isEmpty()) return KeptRecovery(sessions, tracks)
        val replay = KeptRecordReplay(zone).replay(kept)
        for (found in replay.sessions) {
            val saved = repository.session(found.session.id)
            val track = found.session.gpsTrack
            val merged = saved?.copy(gpsTrack = saved.gpsTrack ?: track, swim = saved.swim ?: found.session.swim) ?: found.session.also { sessions++ }
            if (track != null && merged.gpsTrack === track) tracks++
            repository.saveSession(merged, found.raw)
        }
        for ((track, raw) in replay.tracks) {
            val candidates = repository.sessionsBetween(track.startEpochSecond - LONGEST_WORKOUT_SECONDS, track.startEpochSecond + SessionAssembler.TOLERANCE_SECONDS + 1)
                .mapNotNull { repository.session(it.id) }
                .filter { it.gpsTrack == null }
            val joined = SessionAssembler.attach(candidates, listOf(track)).sessions.firstOrNull { it.gpsTrack != null } ?: continue
            repository.saveSession(joined, listOf(raw))
            tracks++
        }
        return KeptRecovery(sessions, tracks)
    }

    /**
     * Restores raw records read back from a raw-records export ([app.fit100companion.protocol.sync.RawRecordReport.read])
     * into the archive, without the watch, under the same rules as a sync. Every record is kept raw
     * (once: a record the phone holds already is passed over).
     *
     * - Days and nights are decoded as a sync decodes them and saved under their dates, each
     *   replacing the phone's copy only when it holds at least as much (see [saveDays]).
     * - A workout the export names a session for is decoded back into that very session, its
     *   track joined, whatever zone the phone is in now (see [KeptRecordReplay.restore]). A
     *   workout already on the phone keeps everything it has, the user's title included, and only
     *   gains a track it lacked.
     * - Then the kept workout and track records are read again as at every start ([recoverKept]),
     *   which turns the export's `kept-raw` workouts and tracks into what they are, read in [zone].
     *
     * Importing the same file again changes nothing.
     */
    suspend fun importKept(records: List<StoredRawRecord>, zone: ZoneId): KeptImport = mutex.withLock {
        val before = repository.observeSessions().first().associate { it.id to it.hasGps }
        repository.saveUnparsed(records.map { it.record })
        val parser = DailyRecordParser()
        val daily = saveDays(records.filter { it.record.kind == RawRecordKind.DAILY }.mapNotNull { decode(parser, it.record) })

        val named = records.filter { it.sessionId != null && it.record.kind in WORKOUT_KINDS }.groupBy({ it.sessionId!! }) { it.record }
        val existing = mutableListOf<String>()
        named.forEach { (id, raw) ->
            val restored = KeptRecordReplay(zone).restore(id, raw) ?: return@forEach
            val saved = repository.session(id)
            val merged = saved?.copy(gpsTrack = saved.gpsTrack ?: restored.session.gpsTrack, swim = saved.swim ?: restored.session.swim) ?: restored.session
            if (id in before) existing += id
            repository.saveSession(merged, restored.raw)
        }
        recoverKeptLocked(zone)

        val after = repository.observeSessions().first()
        KeptImport(
            added = after.filter { it.id !in before }.map { it.id },
            existing = existing,
            routesAdded = after.count { it.hasGps && before[it.id] == false },
            days = daily.days,
            nights = daily.nights,
        )
    }

    /**
     * Decodes every kept daily record again, once the decoding changed
     * ([DailyRecordParser.DAILY_DECODE_VERSION], see [KeptDaysRedecode]). Each date's steps become
     * the day the most complete of its kept records gives under this decoding, whatever an earlier
     * decoding saved; the nights and readings are laid onto what is stored, each replacing what it
     * covers. A record that does not decode stays kept as it is. Returns the number of dates whose
     * day or night was saved.
     */
    suspend fun redecodeKept(): Int = mutex.withLock {
        val parser = DailyRecordParser()
        val records = repository.storedRawRecords(RawRecordKind.DAILY).mapNotNull { decode(parser, it.record) }
        val best = HashMap<String, DailyActivity>()
        for (record in records.filterIsInstance<DailyRecord.Activity>()) {
            val day = record.day
            val held = best[day.date]
            // The watch's count of a day only grows: the copy with the most items wins, the later of equals.
            if (held == null || day.items.size >= held.items.size) best[day.date] = day
        }
        best.values.forEach { repository.replaceDaily(it) }
        val health = saveDays(records.filterIsInstance<DailyRecord.Health>())
        (best.keys + health.days + health.nights).size
    }

    private fun decode(parser: DailyRecordParser, raw: RawWatchRecord): DailyRecord? = try {
        parser.parse(raw.bytes)
    } catch (e: RecordFormatException) {
        null
    }

    /**
     * Saving a sync's output and reading the kept records again (at app start, after a sync) run
     * one at a time, so a read of older kept records never undoes a newer save.
     */
    private val mutex = Mutex()

    private companion object {
        /** The kinds of record a workout is decoded from: the workout itself, its track, and a pool swim. */
        val WORKOUT_KINDS = setOf(RawRecordKind.ACTIVITY, RawRecordKind.GPS, RawRecordKind.SWIM)

        /** How long before a track's start its workout may have begun: longer than any workout the watch records. */
        const val LONGEST_WORKOUT_SECONDS = 24 * 3600L
    }
}
