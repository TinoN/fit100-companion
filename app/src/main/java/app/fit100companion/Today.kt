package app.fit100companion

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import java.time.Clock
import java.time.LocalDate

/** Today on the phone, as the screens that show "today" follow it. */
object Today {
    /**
     * Today by [clock], and again whenever it may have changed: each minute while someone
     * listens, at midnight, and when the user or the network sets the time or the time zone. It
     * listens to the system's own announcements of these, so nothing polls, and stops listening
     * when no screen needs it any more.
     */
    fun of(context: Context, clock: Clock): Flow<LocalDate> = callbackFlow {
        trySend(LocalDate.now(clock))
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                trySend(LocalDate.now(clock))
            }
        }
        val changes = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        // System broadcasts reach a receiver that is not exported, too.
        ContextCompat.registerReceiver(context, receiver, changes, ContextCompat.RECEIVER_NOT_EXPORTED)
        awaitClose { context.unregisterReceiver(receiver) }
    }.distinctUntilChanged()
}
