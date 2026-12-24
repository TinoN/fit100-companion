package app.fit100companion.export

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.service.chooser.ChooserResult
import androidx.core.content.edit
import app.fit100companion.model.SessionOverview
import app.fit100companion.model.SportKind
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * Several files sent one at a time, for apps that take only one. The app cannot tell whether the
 * other app sent a file, so a run only records which files it has opened or passed over.
 */
@Serializable
data class ShareRun(
    val id: String = UUID.randomUUID().toString(),
    val format: ExportFormat,
    val items: List<Item>,
    /** The file to open next; [items]' size once every file was opened or skipped. */
    val next: Int = 0,
    /** The file opened last, to open it again; null before the first one. */
    val last: Int? = null,
) {
    /** One file of the run, and what names its activity on screen. */
    @Serializable
    data class Item(
        val sessionId: String,
        val fileName: String,
        val title: String?,
        val sport: SportKind,
        val startEpochSecond: Long,
        val utcOffsetSeconds: Int,
    )

    companion object {
        /** A run over [files], written for those of [sessions] that have one, in the same order. */
        fun of(format: ExportFormat, sessions: List<SessionOverview>, files: List<File>): ShareRun {
            require(sessions.size == files.size)
            return ShareRun(
                format = format,
                items = sessions.zip(files) { s, file -> Item(s.id, file.name, s.title, s.sportKind, s.startEpochSecond, s.utcOffsetSeconds) },
            )
        }
    }
}

/**
 * The open run and the app chosen for it, kept on disk so both outlive the app being recreated
 * while the other app is in front. There is at most one run.
 */
class ShareRunStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("share_run", Context.MODE_PRIVATE)

    var run: ShareRun?
        get() = prefs.getString(RUN, null)?.let { runCatching { Json.decodeFromString<ShareRun>(it) }.getOrNull() }
        set(value) = prefs.edit { if (value == null) remove(RUN) else putString(RUN, Json.encodeToString(value)) }

    /** The app the user picked in the share sheet for this run; null until it was reported. */
    var app: ComponentName?
        get() = prefs.getString(APP, null)?.let(ComponentName::unflattenFromString)
        set(value) = prefs.edit { if (value == null) remove(APP) else putString(APP, value.flattenToString()) }

    fun file(item: ShareRun.Item): File = File(ShareExport.runPath(context), item.fileName)

    /** Ends the run. Its files stay until the next export, so the other app can still read them. */
    fun end() {
        run?.let { chosenIntent(it.id, PendingIntent.FLAG_NO_CREATE)?.cancel() }
        run = null
        app = null
    }

    /**
     * Opens the file at [index] in the app chosen for this run. Without one, or when it cannot be
     * opened any more, the share sheet asks, and reports the choice to [ShareTargetReceiver].
     */
    fun open(activity: Context, run: ShareRun, index: Int, chooserTitle: String) {
        val file = file(run.items[index])
        app?.let { chosen ->
            try {
                activity.startActivity(ShareExport.send(activity, file, run.format.mimeType).setComponent(chosen))
                return
            } catch (_: ActivityNotFoundException) {
                app = null
            } catch (_: SecurityException) {
                app = null
            }
        }
        activity.startActivity(
            Intent.createChooser(ShareExport.send(activity, file, run.format.mimeType), chooserTitle, chosenSender(run.id)),
        )
    }

    private fun chosenSender(runId: String): IntentSender = chosenIntent(runId, PendingIntent.FLAG_UPDATE_CURRENT)!!.intentSender

    /**
     * The callback of one run: explicit, so only this app receives it, and mutable because the
     * system has to fill in the chosen component.
     */
    private fun chosenIntent(runId: String, flags: Int): PendingIntent? {
        val intent = Intent(context, ShareTargetReceiver::class.java).setData(Uri.fromParts(SCHEME, runId, null))
        val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(context, 0, intent, flags or mutable)
    }

    private companion object {
        const val RUN = "run"
        const val APP = "app"
        const val SCHEME = "share-run"
    }
}

/** Hears from the share sheet which app the user picked for the open run. */
class ShareTargetReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val store = ShareRunStore(context)
        if (store.run?.id != intent.data?.schemeSpecificPart) return
        store.app = chosenApp(intent) ?: return
    }

    /** Android 15 and newer may report the choice as a ChooserResult, older versions as the component. */
    private fun chosenApp(intent: Intent): ComponentName? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            intent.getParcelableExtra(Intent.EXTRA_CHOOSER_RESULT, ChooserResult::class.java)?.let { return it.selectedComponent }
        }
        @Suppress("DEPRECATION")
        return intent.getParcelableExtra(Intent.EXTRA_CHOSEN_COMPONENT)
    }
}
