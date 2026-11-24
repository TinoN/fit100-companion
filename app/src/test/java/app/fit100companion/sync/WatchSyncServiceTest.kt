package app.fit100companion.sync

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.fit100companion.FakeWatchController
import app.fit100companion.ble.BluetoothPermissions
import app.fit100companion.data.InMemorySettings
import app.fit100companion.data.PairedWatch
import app.fit100companion.protocol.ProtocolSamples
import app.fit100companion.protocol.RecordFixtures
import app.fit100companion.protocol.link.ConnectStep
import app.fit100companion.protocol.sync.FakeGattWatch
import app.fit100companion.protocol.sync.SyncDataType
import app.fit100companion.protocol.sync.WatchInfo
import app.fit100companion.ui.watch.SyncNotifications
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The app as the sync service sees it, with a watch controller and a visibility the test sets. */
class SyncTestApp : Application(), SyncServiceHost {
    var controller: WatchController = FakeWatchController()
    var visible = false
    override val syncController: WatchController get() = controller
    override val inForeground: Boolean get() = visible
}

/** The foreground service that keeps a sync going while the user is away from the app. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = SyncTestApp::class)
class WatchSyncServiceTest {
    private val app = ApplicationProvider.getApplicationContext<SyncTestApp>()
    private val notifications = app.getSystemService(NotificationManager::class.java)
    private val paired = PairedWatch("C0:FF:EE:00:00:01", "FIT100 M 0001")
    private val info = WatchInfo("1.2.3", 83, ByteArray(18))
    private val fake = FakeWatchController()

    @Before
    fun setUp() {
        app.controller = fake
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, *BluetoothPermissions.runtime.toTypedArray())
    }

    private fun syncing(type: SyncDataType, index: Int, total: Int = 7) = WatchUiState(paired, WatchPhase.Syncing(type, index, total), info)

    private fun startService(): ServiceController<WatchSyncService> =
        Robolectric.buildService(WatchSyncService::class.java, Intent(app, WatchSyncService::class.java).setAction(WatchSyncService.ACTION_FOLLOW))
            .create()
            .startCommand(0, 1)
            .also { idleMain() }

    private fun idleMain() = shadowOf(Looper.getMainLooper()).idle()

    private fun posted(id: Int): Notification? = shadowOf(notifications).getNotification(id)

    private val Notification.title get() = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
    private val Notification.text get() = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()

    private fun wakeLockHeld(): Boolean = ShadowPowerManager.getLatestWakeLock()?.isHeld == true

    @Test
    fun `a running sync puts the service in the foreground with its step and a Stop action, and keeps the phone awake`() {
        fake.state.value = syncing(SyncDataType.TRAINING, 4)
        val service = startService().get()
        val notification = assertNotNull(shadowOf(service).lastForegroundNotification)
        assertEquals(SyncNotifications.RUNNING_ID, shadowOf(service).lastForegroundNotificationId)
        assertEquals("Syncing with your watch…", notification.title)
        assertEquals("Syncing workouts (5 of 7)…", notification.text, "the same words as the step in the app")
        assertEquals(listOf("Stop"), notification.actions.map { it.title.toString() })
        assertTrue(notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals(SyncNotifications.CHANNEL, notification.channelId)
        assertEquals(NotificationManager.IMPORTANCE_LOW, notifications.getNotificationChannel(SyncNotifications.CHANNEL).importance, "quiet")
        assertTrue(wakeLockHeld(), "the processor stays awake so the sync's pauses keep their length")
        assertFalse(shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun `the notification follows the sync step by step`() {
        fake.state.value = WatchUiState(paired, WatchPhase.Connecting(ConnectStep.CONNECTING))
        startService()
        fake.state.value = syncing(SyncDataType.GPS, 5)
        idleMain()
        assertEquals("Syncing routes (6 of 7)…", posted(SyncNotifications.RUNNING_ID)?.text)
        fake.state.value = WatchUiState(paired, WatchPhase.Reconnecting, info)
        idleMain()
        assertEquals("The watch stopped answering. Reconnecting…", posted(SyncNotifications.RUNNING_ID)?.text)
        fake.state.value = WatchUiState(paired, WatchPhase.Stopping, info)
        idleMain()
        val stopping = assertNotNull(posted(SyncNotifications.RUNNING_ID))
        assertEquals("Stopping gently…", stopping.text)
        assertTrue(stopping.actions.isNullOrEmpty(), "no second Stop while the sync is already stopping")
    }

    @Test
    fun `Stop in the notification is the app's own Stop, and the service ends with the sync`() {
        fake.state.value = syncing(SyncDataType.SLEEP, 2)
        val controller = startService()
        val stop = shadowOf(shadowOf(controller.get()).lastForegroundNotification.actions.single().actionIntent).savedIntent
        assertEquals(WatchSyncService.ACTION_STOP, stop.action)
        controller.withIntent(stop).startCommand(0, 2)
        idleMain()
        assertEquals(listOf("stop"), fake.actions, "the one Stop the app has: at most one closing request, then the connection closes")
        assertFalse(shadowOf(controller.get()).isStoppedBySelf, "the service waits for the sync to end")

        app.visible = true
        fake.state.value = WatchUiState(paired, WatchPhase.Idle, info, SyncOutcome(SyncOutcome.Kind.STOPPED, 0))
        idleMain()
        val service = shadowOf(controller.get())
        assertTrue(service.isForegroundStopped)
        assertTrue(service.isStoppedBySelf)
        assertNull(posted(SyncNotifications.RUNNING_ID), "the notification clears when the sync is done")
        assertNull(posted(SyncNotifications.RESULT_ID), "the user is in the app, where the watch card says how it ended")
        assertFalse(wakeLockHeld())
        assertEquals(listOf("stop"), fake.actions, "nothing more is asked of the watch")
    }

    @Test
    fun `a sync that ends while the user is away leaves a note of how it went`() {
        fake.state.value = syncing(SyncDataType.TRAINING, 4)
        val controller = startService()
        app.visible = false
        fake.state.value = WatchUiState(paired, WatchPhase.Idle, info, SyncOutcome(SyncOutcome.Kind.COMPLETE, 0, sessions = 2, days = 1))
        idleMain()
        assertTrue(shadowOf(controller.get()).isStoppedBySelf)
        assertNull(posted(SyncNotifications.RUNNING_ID))
        val result = assertNotNull(posted(SyncNotifications.RESULT_ID))
        assertEquals("Watch sync", result.title)
        assertEquals("Up to date: 2 workouts, 1 day", result.text)
        assertTrue(result.flags and Notification.FLAG_AUTO_CANCEL != 0)
        assertTrue(result.flags and Notification.FLAG_ONGOING_EVENT == 0, "the user can swipe it away")
    }

    @Test
    fun `the next sync takes the last one's note away`() {
        fake.state.value = syncing(SyncDataType.TRAINING, 4)
        startService()
        fake.state.value = WatchUiState(paired, WatchPhase.Idle, info, SyncOutcome(SyncOutcome.Kind.NOT_CONNECTED, 0))
        idleMain()
        assertEquals("Watch not reachable. Is it connected to another device, or out of range? Please try again.", posted(SyncNotifications.RESULT_ID)?.text)
        fake.state.value = syncing(SyncDataType.STEPS, 0)
        startService()
        assertNull(posted(SyncNotifications.RESULT_ID))
    }

    @Test
    fun `a sync already over when the service starts ends the service at once`() {
        app.visible = true
        fake.state.value = WatchUiState(paired, WatchPhase.Idle, info, SyncOutcome(SyncOutcome.Kind.NOT_CONNECTED, 0))
        val service = shadowOf(startService().get())
        assertTrue(service.isStoppedBySelf)
        assertTrue(service.isForegroundStopped)
        assertFalse(wakeLockHeld())
        assertTrue(fake.actions.isEmpty())
    }

    @Test
    fun `a Stop with no sync followed only ends the service`() {
        val controller = Robolectric.buildService(WatchSyncService::class.java, Intent(app, WatchSyncService::class.java).setAction(WatchSyncService.ACTION_STOP))
            .create()
            .startCommand(0, 1)
        assertTrue(shadowOf(controller.get()).isStoppedBySelf)
        assertNull(shadowOf(controller.get()).lastForegroundNotification)
    }

    @Test
    fun `the service is declared for connected devices, private to the app, with the permissions it needs`() {
        val service = app.packageManager.getServiceInfo(ComponentName(app, WatchSyncService::class.java), 0)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE, service.foregroundServiceType)
        assertFalse(service.exported)
        val requested = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions!!.toSet()
        assertTrue(
            requested.containsAll(
                listOf(
                    Manifest.permission.FOREGROUND_SERVICE,
                    Manifest.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE,
                    Manifest.permission.WAKE_LOCK,
                    Manifest.permission.POST_NOTIFICATIONS,
                ),
            ),
            requested.toString(),
        )
        assertFalse(Manifest.permission.FOREGROUND_SERVICE_DATA_SYNC in requested, "one service type, the one for a Bluetooth watch")
    }

    @Test
    fun `without the Bluetooth permission Android would refuse the service, so it is not started`() {
        shadowOf(app).denyPermissions(*BluetoothPermissions.runtime.toTypedArray())
        assertFalse(WatchSyncService.start(app))
        assertNull(shadowOf(app).nextStartedService)
        shadowOf(app).grantPermissions(*BluetoothPermissions.runtime.toTypedArray())
        assertTrue(WatchSyncService.start(app))
        assertEquals(ComponentName(app, WatchSyncService::class.java), shadowOf(app).nextStartedService.component)
    }
}

/** A real sync of the real sync manager against a scripted watch, once in the app and once under the service. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = SyncTestApp::class)
class ForegroundSyncTest {
    private val app = ApplicationProvider.getApplicationContext<SyncTestApp>()
    private val clock = Clock.fixed(Instant.parse("2015-11-15T09:00:00Z"), ZoneId.of("Europe/Berlin"))
    private val watch = PairedWatch("C0:FF:EE:00:00:01", "FIT100 M 0001")
    private val steps = RecordFixtures.dailyRecord(
        0x08,
        RecordFixtures.stepsHead(2015, 11, 15, 15),
        RecordFixtures.stepsItem(40, 1, 30, 2) + RecordFixtures.stepsItem(66, 2, 48, 3),
    )

    private class Rig(scope: TestScope, clock: Clock, records: Map<Int, List<ByteArray>>) {
        val transports = mutableListOf<FakeGattWatch>()
        val manager = WatchSyncManager(
            settings = InMemorySettings(sampleMode = true),
            transportFor = { FakeGattWatch(scope.backgroundScope).also { fake -> fake.watch.records.putAll(records); transports += fake } },
            save = { SyncSaved.NONE },
            scope = scope,
            clock = clock,
            timeSource = scope.testScheduler.timeSource,
        )

        /** Every byte the phone wrote to the watch, write by write. */
        fun wire(): List<List<Byte>> = transports.flatMap { it.written }.map { it.toList() }
    }

    @Before
    fun setUp() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, *BluetoothPermissions.runtime.toTypedArray())
    }

    @Test
    fun `sync now runs under the service and writes to the watch exactly what it writes without it`() = runTest {
        // Once with today only, once with a workout and a past day stored on the watch.
        for (backlog in listOf(false, true)) {
            fun WatchController.begin() = syncNow()
            val records = if (backlog) mapOf(0x08 to listOf(steps), 0x04 to listOf(RecordFixtures.activityRecord(ProtocolSamples.run()))) else mapOf(0x08 to listOf(steps))

            val inApp = Rig(this, clock, records)
            inApp.manager.pair(watch)
            inApp.manager.begin()
            advanceUntilIdle()
            assertEquals(SyncOutcome.Kind.COMPLETE, inApp.manager.state.value.lastOutcome?.kind)

            val underService = Rig(this, clock, records)
            underService.manager.pair(watch)
            val controller = ForegroundSyncController(underService.manager) { WatchSyncService.start(app) }
            app.controller = controller
            app.visible = false
            controller.begin()
            val started = assertNotNull(shadowOf(app).nextStartedService, "the sync started the service")
            assertNull(shadowOf(app).nextStartedService, "once")
            val service = Robolectric.buildService(WatchSyncService::class.java, started).create().startCommand(0, 1).get()
            shadowOf(Looper.getMainLooper()).idle()
            assertNotNull(shadowOf(service).lastForegroundNotification)
            assertFalse(shadowOf(service).isStoppedBySelf, "in the foreground while the sync runs")

            advanceUntilIdle()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(SyncOutcome.Kind.COMPLETE, underService.manager.state.value.lastOutcome?.kind)
            assertEquals(inApp.wire(), underService.wire(), "the same requests, byte for byte, in the same order")
            assertTrue(underService.transports.all { it.closeCount == 1 }, "always disconnected afterwards")
            assertTrue(shadowOf(service).isStoppedBySelf, "the service ends with the sync")
            assertTrue(shadowOf(service).isForegroundStopped)
            assertFalse(ShadowPowerManager.getLatestWakeLock().isHeld)
        }
    }

    @Test
    fun `the service starts only with a sync that actually started`() {
        val starts = mutableListOf<Unit>()
        val fake = object : WatchController by FakeWatchController() {
            override val state = kotlinx.coroutines.flow.MutableStateFlow(WatchUiState())

            override fun syncNow() {
                if (state.value.paired != null) state.value = state.value.copy(phase = WatchPhase.Preparing)
            }
        }
        val controller = ForegroundSyncController(fake) { starts += Unit }
        controller.syncNow()
        assertEquals(0, starts.size, "no paired watch, no sync, no service")
        fake.state.value = WatchUiState(paired = watch)
        controller.syncNow()
        assertEquals(1, starts.size)
        controller.syncNow()
        assertEquals(1, starts.size, "a sync already running is not started twice")
        fake.state.value = WatchUiState(paired = watch)
        controller.syncNow()
        assertEquals(2, starts.size)
    }
}
