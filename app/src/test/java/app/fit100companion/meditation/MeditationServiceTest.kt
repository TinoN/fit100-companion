package app.fit100companion.meditation

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.fit100companion.testSits
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The app as the meditation service sees it: one timer, which the test sets up. */
class MeditationTestApp : Application(), MeditationServiceHost {
    lateinit var sits: MeditationSits
    override val meditationSits: MeditationSits get() = sits
}

/** The foreground service that keeps a sit going, on time, with the screen off. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MeditationTestApp::class)
class MeditationServiceTest {
    private val app = ApplicationProvider.getApplicationContext<MeditationTestApp>()
    private val notifications = app.getSystemService(NotificationManager::class.java)
    private val store = InMemoryMeditationStore()
    private val gongs = FakeGongPlayer(now = { android.os.SystemClock.elapsedRealtime() })

    @Before
    fun setUp() {
        app.sits = testSits(store, gongs = gongs)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun startService(): ServiceController<MeditationService> =
        Robolectric.buildService(MeditationService::class.java, Intent(app, MeditationService::class.java).setAction(MeditationService.ACTION_FOLLOW))
            .create()
            .startCommand(0, 1)
            .also { idle() }

    private fun idle(duration: Duration = Duration.ZERO) = shadowOf(Looper.getMainLooper()).idleFor(duration)

    private fun posted(): Notification? = shadowOf(notifications).getNotification(MeditationService.NOTIFICATION_ID)

    private val Notification.title get() = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
    private val Notification.text get() = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()

    private fun wakeLockHeld(): Boolean = ShadowPowerManager.getLatestWakeLock()?.isHeld == true

    @Test
    fun `a sit puts the service in the foreground with a quiet countdown and an End action, and keeps the phone awake`() {
        app.sits.start(MeditationPlan(settleSeconds = 8, mainMinutes = 1), SitOptions())
        idle()
        val service = startService().get()
        val notification = assertNotNull(shadowOf(service).lastForegroundNotification)
        assertEquals(MeditationService.NOTIFICATION_ID, shadowOf(service).lastForegroundNotificationId)
        assertEquals("Settling in", notification.title)
        assertEquals("The start gong sounds in a moment.", notification.text)
        assertEquals(listOf("End sit"), notification.actions.map { it.title.toString() })
        assertTrue(notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertTrue(notification.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER), "the countdown to the next gong runs on its own")
        assertEquals(MeditationService.CHANNEL, notification.channelId)
        assertEquals(NotificationManager.IMPORTANCE_LOW, notifications.getNotificationChannel(MeditationService.CHANNEL).importance, "quiet")
        assertTrue(wakeLockHeld(), "the processor stays awake so every gong sounds on time")
        assertFalse(shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun `the notification follows the sit from the settle moment to the main sit, and the gongs sound on time`() {
        app.sits.start(MeditationPlan(settleSeconds = 8, mainMinutes = 1, mettaMinutes = 1), SitOptions())
        val started = android.os.SystemClock.elapsedRealtime()
        startService()
        idle(Duration.ofSeconds(8))
        assertEquals("Vipassana", posted()?.title)
        assertTrue(posted()?.text.orEmpty().startsWith("Metta begins with the next gong, at "), posted()?.text)
        idle(Duration.ofSeconds(60))
        assertEquals("Metta", posted()?.title)
        assertTrue(posted()?.text.orEmpty().startsWith("The end gong sounds at "), posted()?.text)
        assertEquals(listOf(Gong.START to started + 8_000, Gong.MID to started + 68_000), gongs.struck)
    }

    @Test
    fun `End in the notification ends the sit, which is kept, and the service ends with it`() {
        app.sits.start(MeditationPlan(settleSeconds = 0, mainMinutes = 10), SitOptions())
        val controller = startService()
        idle(Duration.ofSeconds(90))
        val end = shadowOf(shadowOf(controller.get()).lastForegroundNotification.actions.single().actionIntent).savedIntent
        assertEquals(MeditationService.ACTION_END, end.action)
        controller.withIntent(end).startCommand(0, 2)
        idle()

        val kept = runBlocking { store.sessions().first() }.single()
        assertEquals(90L, kept.mainSeconds)
        assertFalse(kept.completed)
        val service = shadowOf(controller.get())
        assertTrue(service.isForegroundStopped)
        assertTrue(service.isStoppedBySelf)
        assertFalse(wakeLockHeld())
    }

    @Test
    fun `after the end gong the service stays until it has rung out`() {
        app.sits.start(MeditationPlan(settleSeconds = 0, mainMinutes = 1), SitOptions())
        val controller = startService()
        idle(Duration.ofSeconds(60))
        assertEquals("The sit has ended.", posted()?.text)
        assertFalse(shadowOf(controller.get()).isStoppedBySelf)
        idle(Duration.ofMillis(gongs.ringOutMillis))
        assertTrue(shadowOf(controller.get()).isStoppedBySelf)
        assertFalse(wakeLockHeld())
    }

    @Test
    fun `started without a sit, the service ends at once`() {
        val controller = startService()
        assertTrue(shadowOf(controller.get()).isStoppedBySelf)
    }
}
