package app.fit100companion.ui

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import app.fit100companion.FakeWatchController
import app.fit100companion.ble.BluetoothPermissions
import app.fit100companion.data.PairedWatch
import app.fit100companion.protocol.sync.WatchInfo
import app.fit100companion.sync.WatchPhase
import app.fit100companion.sync.WatchUiState
import app.fit100companion.testContainer
import app.fit100companion.ui.theme.Fit100CompanionTheme
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame

/** Before a sync, Android 13 and newer ask once whether the sync's notification may show; the sync runs whatever the answer. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class SyncNotificationAskTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val paired = PairedWatch("C0:FF:EE:00:00:01", "FIT100 M 0001")
    private val controller = FakeWatchController(WatchUiState(paired, WatchPhase.Idle, WatchInfo("1.2.3", 83, ByteArray(18))))

    @Before
    fun bluetoothReady() {
        val activity = compose.activity
        shadowOf(activity.packageManager).setSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE, true)
        shadowOf(activity.packageManager).setSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP, true)
        shadowOf(activity.application).grantPermissions(*BluetoothPermissions.runtime.toTypedArray())
        shadowOf(activity.getSystemService(BluetoothManager::class.java).adapter).setEnabled(true)
        val container = testContainer(sampleMode = false, controller = controller)
        compose.setContent { Fit100CompanionTheme { CompanionApp(container) } }
    }

    @Test
    fun `the first sync asks once to show notifications and syncs whatever the answer`() {
        compose.onNodeWithTag("watch-sync").performClick()
        val ask = assertNotNull(shadowOf(compose.activity).lastRequestedPermission)
        assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), ask.requestedPermissions.toList())
        assertEquals(emptyList(), controller.actions, "the sync waits for the answer")

        @Suppress("DEPRECATION")
        compose.activity.onRequestPermissionsResult(ask.requestCode, ask.requestedPermissions, intArrayOf(PackageManager.PERMISSION_DENIED))
        compose.waitForIdle()
        assertEquals(listOf("sync"), controller.actions, "declining only means no notification")

        compose.onNodeWithTag("watch-sync").performClick()
        assertSame(ask, shadowOf(compose.activity).lastRequestedPermission, "asked once, not at every sync")
        assertEquals(listOf("sync", "sync"), controller.actions)
    }

    @Test
    fun `once notifications are allowed a sync starts at once`() {
        shadowOf(compose.activity.application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        compose.onNodeWithTag("watch-sync").performClick()
        assertEquals(null, shadowOf(compose.activity).lastRequestedPermission)
        assertEquals(listOf("sync"), controller.actions)
    }
}
