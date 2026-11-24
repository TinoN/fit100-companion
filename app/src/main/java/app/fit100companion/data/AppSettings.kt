package app.fit100companion.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The user's app settings, stored on the phone only. */
interface AppSettings {
    /** Show invented sample data instead of the data synced from the watch. */
    val sampleMode: StateFlow<Boolean>

    /** Load map backgrounds from OpenStreetMap. Off until the user turns it on. */
    val mapTiles: StateFlow<Boolean>

    /** The watch the user paired with the app, if any. */
    val pairedWatch: StateFlow<PairedWatch?>

    /** When the last sync finished successfully, in epoch milliseconds. */
    val lastSyncMillis: StateFlow<Long?>

    /**
     * Sync once a day in the background, and remind the user when no sync worked for two days.
     * Off until the user turns it on: the app otherwise connects only when asked.
     */
    val dailySync: StateFlow<Boolean>

    /**
     * Where GPS assist files are downloaded from, ending in `/`; null until the user sets it up.
     * The app ships without it (see [app.fit100companion.assist.AssistSourceUrl]).
     */
    val assistBaseUrl: StateFlow<String?>

    fun setSampleMode(enabled: Boolean)

    fun setMapTiles(enabled: Boolean)

    fun setPairedWatch(watch: PairedWatch?)

    fun setLastSync(epochMillis: Long?)

    fun setDailySync(enabled: Boolean)

    fun setAssistBaseUrl(url: String)
}

/** A paired watch, remembered by its Bluetooth address. */
data class PairedWatch(val address: String, val name: String)

/** [AppSettings] in the app's private shared preferences. */
class PreferenceSettings(context: Context) : AppSettings {
    private val prefs: SharedPreferences = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    // Until a watch is paired, the app starts in sample mode so it can be explored; pairing turns it off.
    private val sample = MutableStateFlow(prefs.getBoolean(KEY_SAMPLE, true))
    private val tiles = MutableStateFlow(prefs.getBoolean(KEY_TILES, false))
    private val watch = MutableStateFlow(
        prefs.getString(KEY_WATCH_ADDRESS, null)?.let { PairedWatch(it, prefs.getString(KEY_WATCH_NAME, null).orEmpty()) },
    )
    private val lastSync = MutableStateFlow(prefs.getLong(KEY_LAST_SYNC, 0L).takeIf { it > 0 })
    private val daily = MutableStateFlow(prefs.getBoolean(KEY_DAILY_SYNC, false))
    private val assistUrl = MutableStateFlow(prefs.getString(KEY_ASSIST_BASE_URL, null)?.takeIf { it.isNotEmpty() })

    override val dailySync: StateFlow<Boolean> = daily.asStateFlow()
    override val sampleMode: StateFlow<Boolean> = sample.asStateFlow()
    override val mapTiles: StateFlow<Boolean> = tiles.asStateFlow()
    override val pairedWatch: StateFlow<PairedWatch?> = watch.asStateFlow()
    override val lastSyncMillis: StateFlow<Long?> = lastSync.asStateFlow()
    override val assistBaseUrl: StateFlow<String?> = assistUrl.asStateFlow()

    init {
        // The history test of earlier versions is part of every sync now; its switches are gone.
        if (prefs.all.keys.any { it == KEY_HISTORY_TEST || it.startsWith(TRIAL_PREFIX) }) {
            prefs.edit { prefs.all.keys.filter { it == KEY_HISTORY_TEST || it.startsWith(TRIAL_PREFIX) }.forEach(::remove) }
        }
    }

    override fun setSampleMode(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_SAMPLE, enabled) }
        sample.value = enabled
    }

    override fun setMapTiles(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_TILES, enabled) }
        tiles.value = enabled
    }

    override fun setPairedWatch(watch: PairedWatch?) {
        prefs.edit {
            if (watch == null) {
                remove(KEY_WATCH_ADDRESS)
                remove(KEY_WATCH_NAME)
            } else {
                putString(KEY_WATCH_ADDRESS, watch.address)
                putString(KEY_WATCH_NAME, watch.name)
            }
        }
        this.watch.value = watch
    }

    override fun setLastSync(epochMillis: Long?) {
        prefs.edit { if (epochMillis == null) remove(KEY_LAST_SYNC) else putLong(KEY_LAST_SYNC, epochMillis) }
        lastSync.value = epochMillis
    }

    override fun setDailySync(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_DAILY_SYNC, enabled) }
        daily.value = enabled
    }

    override fun setAssistBaseUrl(url: String) {
        prefs.edit { putString(KEY_ASSIST_BASE_URL, url) }
        assistUrl.value = url
    }

    private companion object {
        const val FILE = "settings"
        const val KEY_SAMPLE = "sample_mode"
        const val KEY_TILES = "map_tiles"
        const val KEY_WATCH_ADDRESS = "watch_address"
        const val KEY_WATCH_NAME = "watch_name"
        const val KEY_LAST_SYNC = "last_sync_millis"
        const val KEY_DAILY_SYNC = "daily_sync"
        const val KEY_ASSIST_BASE_URL = "assist_base_url"

        /** Keys of the retired history test, removed once. */
        const val KEY_HISTORY_TEST = "history_test"
        const val TRIAL_PREFIX = "trial_"
    }
}

/** In-memory settings for tests and previews. */
class InMemorySettings(
    sampleMode: Boolean = true,
    mapTiles: Boolean = false,
    pairedWatch: PairedWatch? = null,
    lastSyncMillis: Long? = null,
    dailySync: Boolean = false,
    assistBaseUrl: String? = null,
) : AppSettings {
    private val assistUrl = MutableStateFlow(assistBaseUrl)
    override val assistBaseUrl: StateFlow<String?> = assistUrl.asStateFlow()

    override fun setAssistBaseUrl(url: String) {
        assistUrl.value = url
    }

    private val daily = MutableStateFlow(dailySync)
    override val dailySync: StateFlow<Boolean> = daily.asStateFlow()

    override fun setDailySync(enabled: Boolean) {
        daily.value = enabled
    }

    private val sample = MutableStateFlow(sampleMode)
    private val tiles = MutableStateFlow(mapTiles)
    private val watch = MutableStateFlow(pairedWatch)
    private val lastSync = MutableStateFlow(lastSyncMillis)
    override val sampleMode: StateFlow<Boolean> = sample.asStateFlow()
    override val mapTiles: StateFlow<Boolean> = tiles.asStateFlow()
    override val pairedWatch: StateFlow<PairedWatch?> = watch.asStateFlow()
    override val lastSyncMillis: StateFlow<Long?> = lastSync.asStateFlow()

    override fun setPairedWatch(watch: PairedWatch?) {
        this.watch.value = watch
    }

    override fun setLastSync(epochMillis: Long?) {
        lastSync.value = epochMillis
    }

    override fun setSampleMode(enabled: Boolean) {
        sample.value = enabled
    }

    override fun setMapTiles(enabled: Boolean) {
        tiles.value = enabled
    }
}
