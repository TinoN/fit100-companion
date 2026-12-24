package app.fit100companion.data

import android.content.Context
import androidx.core.content.edit
import app.fit100companion.meditation.GongTone
import app.fit100companion.meditation.MeditationPlan
import app.fit100companion.meditation.SitOptions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * How the user last set up the meditation timer, kept for the next sit. On a new phone: an hour
 * of Vipassana, Metta off (10 minutes once turned on), 8 s to settle, heart rate not recorded and
 * Do Not Disturb on, where the phone lets the app, with the bright gong.
 */
data class MeditationPreferences(
    val mainMinutes: Int = MeditationPlan.DEFAULT_MAIN_MINUTES,
    val metta: Boolean = false,
    val mettaMinutes: Int = MeditationPlan.DEFAULT_METTA_MINUTES,
    val settleSeconds: Int = MeditationPlan.DEFAULT_SETTLE_SECONDS,
    val recordHeartRate: Boolean = false,
    val quiet: Boolean = true,
    val tone: GongTone = GongTone.BRIGHT,
) {
    /** The same, with every number within the timer's limits. */
    fun limited(): MeditationPreferences = copy(
        mainMinutes = mainMinutes.coerceIn(MeditationPlan.MAIN_MINUTES),
        mettaMinutes = mettaMinutes.coerceIn(MeditationPlan.METTA_MINUTES),
        settleSeconds = settleSeconds.coerceIn(MeditationPlan.SETTLE_SECONDS),
    )

    val plan: MeditationPlan
        get() {
            val p = limited()
            return MeditationPlan(p.settleSeconds, p.mainMinutes, if (p.metta) p.mettaMinutes else null)
        }

    val options: SitOptions get() = SitOptions(recordHeartRate = recordHeartRate, quiet = quiet)
}

/** The meditation timer's last setup, on the phone only. */
interface MeditationSettings {
    val preferences: StateFlow<MeditationPreferences>

    fun update(preferences: MeditationPreferences)
}

/** [MeditationSettings] in the app's private shared preferences. */
class PreferenceMeditationSettings(context: Context) : MeditationSettings {
    private val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private val defaults = MeditationPreferences()
    private val current = MutableStateFlow(
        MeditationPreferences(
            mainMinutes = prefs.getInt(KEY_MAIN, defaults.mainMinutes),
            metta = prefs.getBoolean(KEY_METTA, defaults.metta),
            mettaMinutes = prefs.getInt(KEY_METTA_MINUTES, defaults.mettaMinutes),
            settleSeconds = prefs.getInt(KEY_SETTLE, defaults.settleSeconds),
            recordHeartRate = prefs.getBoolean(KEY_HEART_RATE, defaults.recordHeartRate),
            quiet = prefs.getBoolean(KEY_QUIET, defaults.quiet),
            tone = GongTone.entries.find { it.name == prefs.getString(KEY_TONE, null) } ?: defaults.tone,
        ).limited(),
    )
    override val preferences: StateFlow<MeditationPreferences> = current.asStateFlow()

    override fun update(preferences: MeditationPreferences) {
        val limited = preferences.limited()
        prefs.edit {
            putInt(KEY_MAIN, limited.mainMinutes)
            putBoolean(KEY_METTA, limited.metta)
            putInt(KEY_METTA_MINUTES, limited.mettaMinutes)
            putInt(KEY_SETTLE, limited.settleSeconds)
            putBoolean(KEY_HEART_RATE, limited.recordHeartRate)
            putBoolean(KEY_QUIET, limited.quiet)
            putString(KEY_TONE, limited.tone.name)
        }
        current.value = limited
    }

    private companion object {
        const val FILE = "meditation"
        const val KEY_MAIN = "main_minutes"
        const val KEY_METTA = "metta"
        const val KEY_METTA_MINUTES = "metta_minutes"
        const val KEY_SETTLE = "settle_seconds"
        const val KEY_HEART_RATE = "record_heart_rate"
        const val KEY_QUIET = "quiet"
        const val KEY_TONE = "gong_tone"
    }
}

/** In-memory meditation settings for tests and previews. */
class InMemoryMeditationSettings(initial: MeditationPreferences = MeditationPreferences()) : MeditationSettings {
    private val current = MutableStateFlow(initial.limited())
    override val preferences: StateFlow<MeditationPreferences> = current.asStateFlow()

    override fun update(preferences: MeditationPreferences) {
        current.value = preferences.limited()
    }
}
