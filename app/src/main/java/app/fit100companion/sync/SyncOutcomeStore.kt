package app.fit100companion.sync

import android.content.Context
import androidx.core.content.edit
import kotlinx.serialization.json.Json

/**
 * Where the outcome of the last sync is kept on the phone, so it outlives the app's process, and
 * where a running sync is noted, so a sync the system cut off with the app is told apart from one
 * that ended: a sync that was noted as running and never finished is shown as cut off.
 */
interface SyncOutcomeStore {
    /** The last outcome saved, or null when there is none (or it cannot be read). */
    fun load(): SyncOutcome?

    fun save(outcome: SyncOutcome)

    /** Notes that a sync began at [epochMillis]; [finished] clears it. */
    fun started(epochMillis: Long)

    /** When the sync noted by [started] began, or null when it finished (or none ran). */
    fun runningSince(): Long?

    fun finished()

    class InMemory(private var outcome: SyncOutcome? = null, private var running: Long? = null) : SyncOutcomeStore {
        override fun load(): SyncOutcome? = outcome

        override fun save(outcome: SyncOutcome) {
            this.outcome = outcome
        }

        override fun started(epochMillis: Long) {
            running = epochMillis
        }

        override fun runningSince(): Long? = running

        override fun finished() {
            running = null
        }
    }
}

/** [SyncOutcomeStore] in the app's private shared preferences. */
class PreferenceSyncOutcomeStore(context: Context) : SyncOutcomeStore {
    private val prefs = context.getSharedPreferences("sync_outcome", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    override fun load(): SyncOutcome? = prefs.getString(KEY_OUTCOME, null)?.let { text ->
        // An outcome an older or newer version wrote that this one cannot read is no outcome.
        runCatching { json.decodeFromString(SyncOutcome.serializer(), text) }.getOrNull()
    }

    override fun save(outcome: SyncOutcome) = prefs.edit { putString(KEY_OUTCOME, json.encodeToString(SyncOutcome.serializer(), outcome)) }

    override fun started(epochMillis: Long) = prefs.edit(commit = true) { putLong(KEY_RUNNING, epochMillis) }

    override fun runningSince(): Long? = prefs.getLong(KEY_RUNNING, 0L).takeIf { it > 0 }

    override fun finished() = prefs.edit(commit = true) { remove(KEY_RUNNING) }

    private companion object {
        const val KEY_OUTCOME = "last"
        const val KEY_RUNNING = "running_since"
    }
}
