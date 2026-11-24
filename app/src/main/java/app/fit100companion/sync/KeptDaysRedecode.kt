package app.fit100companion.sync

import android.content.Context
import androidx.core.content.edit
import app.fit100companion.protocol.parse.DailyRecordParser

/**
 * Decodes the kept daily records again ([SyncStore.redecodeKept]) once for each
 * [DailyRecordParser.DAILY_DECODE_VERSION], so days and nights saved by an earlier decode follow a
 * corrected one without a sync, and the kept records are not read again at every start.
 * Remembered in the app's private preferences; a failed run is not remembered, so the next start
 * tries again.
 */
class KeptDaysRedecode(context: Context, private val store: SyncStore) {
    private val prefs = context.getSharedPreferences("kept_records", Context.MODE_PRIVATE)

    /** Returns the number of dates whose day or night was saved, or null when the saved ones already follow this decode. */
    suspend fun runIfDue(): Int? {
        if (prefs.getInt(KEY, 0) >= DailyRecordParser.DAILY_DECODE_VERSION) return null
        return store.redecodeKept().also { prefs.edit { putInt(KEY, DailyRecordParser.DAILY_DECODE_VERSION) } }
    }

    private companion object {
        /** Named when only steps were decoded again; it holds the daily decode version now. */
        const val KEY = "steps_decode_version"
    }
}
