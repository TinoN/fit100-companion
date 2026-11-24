package app.fit100companion.sync

/**
 * The watch controller the screens use: [syncs] does everything, and each sync it starts also
 * starts [WatchSyncService] through [keepRunning], so the sync carries on when the user leaves
 * the app; so does a GPS assist update. The sync itself is [syncs]' own, untouched: the same connect sequence, the same
 * requests one at a time, the same pauses, timeouts and Stop.
 */
class ForegroundSyncController(
    private val syncs: WatchController,
    private val keepRunning: () -> Unit,
) : WatchController by syncs {
    /** Starts the service only for a sync that actually started, never for one already running. */
    override fun syncNow() {
        val running = syncs.state.value.phase.busy
        syncs.syncNow()
        if (!running && syncs.state.value.phase.busy) keepRunning()
    }

    /** The GPS assist update takes minutes; it runs under the service too, so it is not cut off when the user leaves the app. */
    override fun updateAssistData() {
        val running = syncs.state.value.phase.busy
        syncs.updateAssistData()
        if (!running && syncs.state.value.phase.busy) keepRunning()
    }
}
