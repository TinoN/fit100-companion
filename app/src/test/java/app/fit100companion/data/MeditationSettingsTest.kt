package app.fit100companion.data

import app.fit100companion.meditation.GongTone
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MeditationSettingsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun clean() {
        context.getSharedPreferences("meditation", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun `on a new phone the heart rate is not recorded during a sit`() {
        assertFalse(MeditationPreferences().recordHeartRate)
        assertFalse(PreferenceMeditationSettings(context).preferences.value.recordHeartRate)
        assertEquals(MeditationPreferences(), PreferenceMeditationSettings(context).preferences.value)
    }

    @Test
    fun `a user who turned it on keeps that choice after a restart, and one who turned it off again too`() {
        val settings = PreferenceMeditationSettings(context)
        settings.update(settings.preferences.value.copy(recordHeartRate = true))
        assertTrue(PreferenceMeditationSettings(context).preferences.value.recordHeartRate)

        settings.update(settings.preferences.value.copy(recordHeartRate = false))
        assertFalse(PreferenceMeditationSettings(context).preferences.value.recordHeartRate)
    }

    @Test
    fun `the gong tone is bright until the user picks, and is remembered`() {
        assertEquals(GongTone.BRIGHT, PreferenceMeditationSettings(context).preferences.value.tone)
        PreferenceMeditationSettings(context).update(MeditationPreferences(tone = GongTone.DEEP))
        assertEquals(GongTone.DEEP, PreferenceMeditationSettings(context).preferences.value.tone)
    }
}
