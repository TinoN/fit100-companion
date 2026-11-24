package app.fit100companion.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.fit100companion.insights.DailyGoals
import app.fit100companion.insights.GoalRules
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GoalSettingsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun clean() {
        context.getSharedPreferences("goals", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun `a fresh phone starts with the default goals`() {
        assertEquals(GoalRules.Defaults, PreferenceGoalSettings(context).goals.value)
    }

    @Test
    fun `edited goals are kept on the phone and read back after a restart`() {
        val edited = DailyGoals(steps = 12_000, calories = 600, distanceMeters = 7_500, activeMinutes = 60, sleepMinutes = 450)
        PreferenceGoalSettings(context).setGoals(edited)
        assertEquals(edited, PreferenceGoalSettings(context).goals.value)
    }

    @Test
    fun `resetting goes back to the defaults, also after a restart`() {
        val settings = PreferenceGoalSettings(context)
        settings.setGoals(GoalRules.Defaults.copy(steps = 15_000))
        settings.resetGoals()
        assertEquals(GoalRules.Defaults, settings.goals.value)
        assertEquals(GoalRules.Defaults, PreferenceGoalSettings(context).goals.value)
    }

    @Test
    fun `goals out of range are refused and change nothing`() {
        val settings = PreferenceGoalSettings(context)
        assertFailsWith<IllegalArgumentException> { settings.setGoals(GoalRules.Defaults.copy(steps = 0)) }
        assertFailsWith<IllegalArgumentException> { settings.setGoals(GoalRules.Defaults.copy(sleepMinutes = 5_000)) }
        assertEquals(GoalRules.Defaults, settings.goals.value)
        assertEquals(GoalRules.Defaults, PreferenceGoalSettings(context).goals.value)
    }

    @Test
    fun `a stored value out of range reads as that goal's default`() {
        context.getSharedPreferences("goals", Context.MODE_PRIVATE).edit()
            .putLong("steps", -5)
            .putLong("calories_kcal", 650)
            .commit()
        assertEquals(GoalRules.Defaults.copy(calories = 650), PreferenceGoalSettings(context).goals.value)
    }
}
