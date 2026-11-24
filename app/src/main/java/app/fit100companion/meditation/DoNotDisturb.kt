package app.fit100companion.meditation

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.content.edit

/** Whether the app may switch Do Not Disturb on, and where the user allows it. */
interface QuietAccess {
    /** Whether the user gave the app Do Not Disturb access. */
    fun granted(): Boolean

    /** The phone's settings page where the user gives the app Do Not Disturb access. */
    fun settingsIntent(): Intent
}

/**
 * Do Not Disturb for a sit, once the user gave the app access to it in the phone's settings.
 *
 * During the sit only priority interruptions get through, as the user set them up for Do Not
 * Disturb; alarms always do, and so does the gong, which plays as one. Afterwards the phone goes
 * back to how it was: only if the user had no Do Not Disturb of their own on, and only if it is
 * still the app's, so a change the user made during the sit stays. Without access the sit runs as
 * usual; the app's own notifications are silent anyway.
 *
 * Should the app be stopped during a sit, the next start brings interruptions back ([restoreLeftover]).
 */
class DoNotDisturb(private val context: Context) : QuietMode, QuietAccess {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    override fun granted(): Boolean = manager?.isNotificationPolicyAccessGranted == true

    override fun settingsIntent(): Intent =
        Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    override fun hush(): Hush? {
        val nm = manager ?: return null
        if (!granted()) return null
        // The user's own Do Not Disturb is on already: the sit is quiet, and it stays theirs.
        if (nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL) return Hush {}
        return try {
            nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
            prefs.edit { putBoolean(KEY_HUSHED, true) }
            Hush { restore(nm) }
        } catch (e: SecurityException) {
            null
        }
    }

    /** Brings interruptions back after the app was stopped while it had them silenced. */
    fun restoreLeftover() {
        val nm = manager ?: return
        if (prefs.getBoolean(KEY_HUSHED, false)) restore(nm)
    }

    private fun restore(nm: NotificationManager) {
        try {
            if (granted() && nm.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_PRIORITY) {
                nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
            }
        } catch (e: SecurityException) {
            // Access was taken back during the sit; the user's setting stays as it is.
        }
        prefs.edit { remove(KEY_HUSHED) }
    }

    private companion object {
        const val FILE = "meditation_quiet"
        const val KEY_HUSHED = "hushed"
    }
}
