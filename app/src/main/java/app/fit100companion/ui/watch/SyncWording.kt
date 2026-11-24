package app.fit100companion.ui.watch

import android.content.res.Resources
import app.fit100companion.R
import app.fit100companion.protocol.link.ConnectStep
import app.fit100companion.protocol.sync.SyncDataType
import app.fit100companion.sync.SyncOutcome
import app.fit100companion.sync.WatchPhase

/**
 * How a sync is put into words: its current step and how it ended. The watch card and the sync
 * notification share them, so the user reads the same sentence in the app and outside it.
 */
object SyncWording {
    /** The step a running sync is on, such as "Syncing workouts (5 of 7)…"; null when idle. */
    fun step(res: Resources, phase: WatchPhase): String? = when (phase) {
        is WatchPhase.Connecting -> res.getString(
            if (phase.step == ConnectStep.PAIRING) R.string.watch_step_pairing else R.string.watch_step_connecting,
        )
        WatchPhase.Preparing -> res.getString(R.string.watch_step_preparing)
        is WatchPhase.Syncing -> res.getString(
            if (phase.attempt > 1) R.string.watch_step_retrying else R.string.watch_step_syncing,
            typeName(res, phase.type),
            phase.index + 1,
            phase.total,
        )
        is WatchPhase.History -> res.getString(R.string.watch_step_history, typeName(res, phase.type), phase.records)
        WatchPhase.Reconnecting -> res.getString(R.string.watch_step_reconnecting)
        is WatchPhase.UpdatingAssist -> if (phase.total == 0) {
            res.getString(R.string.watch_step_assist_preparing)
        } else {
            res.getString(R.string.watch_step_assist_sending, phase.acknowledged, phase.total)
        }
        WatchPhase.Stopping -> res.getString(R.string.watch_step_stopping)
        WatchPhase.Idle -> null
    }

    /**
     * How a sync ended: what it brought by count ("2 workouts, 3 days, 1 night"), or that the
     * watch had nothing new; a complete sync that left records on the watch (a cap, its time)
     * says so instead of "up to date". When the watch no longer held days since the last sync
     * ([SyncOutcome.missedDays]), a calm sentence follows that another app most likely took them.
     */
    fun outcome(res: Resources, outcome: SyncOutcome): String {
        val missed = outcome.missedDays.size
        val ended = ended(res, outcome)
        if (missed == 0) return ended
        val sentence = if (ended.endsWith(".")) ended else "$ended."
        return sentence + " " + res.getQuantityString(R.plurals.watch_outcome_missed_days, missed, missed)
    }

    private fun ended(res: Resources, outcome: SyncOutcome): String = when (outcome.kind) {
        SyncOutcome.Kind.COMPLETE -> when {
            !outcome.moreWaiting && outcome.nothingNew -> res.getString(R.string.watch_outcome_nothing_new)
            !outcome.moreWaiting -> res.getString(R.string.watch_outcome_complete, brought(res, outcome))
            outcome.nothingNew -> res.getString(R.string.watch_outcome_more_waiting)
            else -> res.getString(R.string.watch_outcome_got, brought(res, outcome)) + " " + res.getString(R.string.watch_outcome_more_waiting)
        }
        SyncOutcome.Kind.PARTIAL -> res.getString(R.string.watch_outcome_partial)
        SyncOutcome.Kind.STOPPED -> res.getString(R.string.watch_outcome_stopped)
        SyncOutcome.Kind.INTERRUPTED -> res.getString(R.string.watch_outcome_interrupted)
        SyncOutcome.Kind.NOT_CONNECTED -> res.getString(R.string.watch_outcome_not_connected)
    }

    /** What a sync brought, only the parts it brought: "2 workouts, 3 days, 1 night". */
    private fun brought(res: Resources, outcome: SyncOutcome): String = listOfNotNull(
        outcome.sessions.takeIf { it > 0 }?.let { res.getQuantityString(R.plurals.watch_workouts, it, it) },
        outcome.days.takeIf { it > 0 }?.let { res.getQuantityString(R.plurals.watch_days, it, it) },
        outcome.nights.takeIf { it > 0 }?.let { res.getQuantityString(R.plurals.watch_nights, it, it) },
    ).joinToString(", ")

    /** Whether [outcome] reports a problem the user should look at. */
    fun isProblem(outcome: SyncOutcome): Boolean = when (outcome.kind) {
        SyncOutcome.Kind.COMPLETE, SyncOutcome.Kind.STOPPED -> false
        SyncOutcome.Kind.PARTIAL, SyncOutcome.Kind.INTERRUPTED, SyncOutcome.Kind.NOT_CONNECTED -> true
    }

    fun typeName(res: Resources, type: SyncDataType): String = res.getString(
        when (type) {
            SyncDataType.STEPS -> R.string.sync_type_steps
            SyncDataType.SLEEP -> R.string.sync_type_sleep
            SyncDataType.HEART_RATE -> R.string.sync_type_heart_rate
            SyncDataType.SPO2 -> R.string.sync_type_spo2
            SyncDataType.TRAINING -> R.string.sync_type_training
            SyncDataType.GPS -> R.string.sync_type_gps
            SyncDataType.STRESS -> R.string.sync_type_stress
            SyncDataType.SWIM -> R.string.sync_type_swim
        },
    )
}
