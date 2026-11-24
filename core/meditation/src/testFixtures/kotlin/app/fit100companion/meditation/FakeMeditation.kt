package app.fit100companion.meditation

import app.fit100companion.model.HeartRateSample
import app.fit100companion.model.MeditationSession
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/** Sits kept in memory, with the same rules as the phone's database. */
class InMemoryMeditationStore : MeditationStore {
    private data class Stored(val session: MeditationSession, val finished: Boolean, val samples: List<HeartRateSample> = emptyList())

    private val stored = MutableStateFlow<Map<String, Stored>>(emptyMap())

    /** Fails every write from now on, as a phone out of storage would. */
    var failing = false

    override fun sessions(): Flow<List<MeditationSession>> =
        stored.map { all -> all.values.filter { it.finished }.map { it.session }.sortedByDescending { it.startEpochMillis } }

    override suspend fun session(id: String): MeditationSession? = stored.value[id]?.takeIf { it.finished }?.session

    override suspend fun heartRate(id: String): List<HeartRateSample> = stored.value[id]?.samples.orEmpty().sortedBy { it.atEpochMillis }

    override suspend fun begin(session: MeditationSession) {
        check(!failing) { "storage full" }
        stored.update { if (session.id in it) it else it + (session.id to Stored(session, finished = false)) }
    }

    override suspend fun progress(id: String, atEpochMillis: Long, mainSeconds: Long, mettaSeconds: Long) = change(id) {
        it.copy(session = it.session.copy(endEpochMillis = atEpochMillis, mainSeconds = mainSeconds, mettaSeconds = mettaSeconds))
    }

    override suspend fun appendHeartRate(id: String, samples: List<HeartRateSample>) = change(id) { s ->
        s.copy(samples = (s.samples + samples).distinctBy { it.atEpochMillis })
    }

    override suspend fun finish(id: String, endEpochMillis: Long, mainSeconds: Long, mettaSeconds: Long, completed: Boolean): MeditationSession? {
        change(id) {
            val session = it.session.copy(
                endEpochMillis = endEpochMillis,
                mainSeconds = mainSeconds,
                mettaSeconds = mettaSeconds,
                completed = completed,
                heartRate = meditationHeartRateOf(it.samples),
            )
            it.copy(session = session, finished = true)
        }
        return session(id)
    }

    override suspend fun rename(id: String, title: String?) = change(id) { it.copy(session = it.session.copy(title = title)) }

    override suspend fun delete(id: String) {
        check(!failing) { "storage full" }
        stored.update { it - id }
    }

    override suspend fun finishInterrupted() {
        stored.value.values.filterNot { it.finished }.forEach { s ->
            finish(s.session.id, s.session.endEpochMillis, s.session.mainSeconds, s.session.mettaSeconds, completed = false)
        }
    }

    /** Sits begun but not finished, as after the app stopped during a sit. */
    fun unfinished(): List<MeditationSession> = stored.value.values.filterNot { it.finished }.map { it.session }

    /** Puts a finished sit straight into the store. */
    fun add(session: MeditationSession, samples: List<HeartRateSample> = emptyList()) {
        stored.update { it + (session.id to Stored(session, finished = true, samples)) }
    }

    private fun change(id: String, edit: (Stored) -> Stored) {
        check(!failing) { "storage full" }
        stored.update { all -> all[id]?.let { all + (id to edit(it)) } ?: all }
    }
}

/** Notes every gong instead of sounding it, with the moment it was struck on [now]. */
class FakeGongPlayer(private val now: () -> Long, override val ringOutMillis: Long = 12_000) : GongPlayer {
    val struck = mutableListOf<Pair<Gong, Long>>()
    var silenced = 0
        private set
    var prepared = 0
        private set
    var released = 0
        private set

    override fun prepare() {
        prepared++
    }

    override fun release() {
        released++
    }

    override fun play(gong: Gong) {
        struck += gong to now()
    }

    override fun silence() {
        silenced++
    }
}

/** Do Not Disturb as a switch, granted or not. */
class FakeQuietMode(var granted: Boolean = true) : QuietMode {
    var quiet = false
        private set
    var hushes = 0
        private set

    override fun hush(): Hush? {
        if (!granted) return null
        hushes++
        quiet = true
        return Hush { quiet = false }
    }
}
