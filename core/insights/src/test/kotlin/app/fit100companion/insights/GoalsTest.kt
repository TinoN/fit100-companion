package app.fit100companion.insights

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GoalsTest {
    private val english = GoalInput(Locale.UK)
    private val german = GoalInput(Locale.GERMANY)

    @Test
    fun `the defaults are valid and every kind has a sensible range`() {
        assertTrue(GoalRules.isValid(GoalRules.Defaults))
        assertEquals(DailyGoals(), GoalRules.Defaults)
        GoalKind.entries.forEach { kind ->
            val range = GoalRules.range(kind)
            assertTrue(range.min > 0, "$kind must stay positive")
            assertTrue(GoalRules.Defaults.target(kind) in range, "$kind default in range")
            assertEquals(0L, range.min % range.step, "$kind range starts on its step grid")
        }
    }

    @Test
    fun `setting one goal leaves the others as they were`() {
        val goals = GoalRules.Defaults.with(GoalKind.DISTANCE, 7_500).with(GoalKind.SLEEP, 450)
        assertEquals(7_500, goals.distanceMeters)
        assertEquals(450, goals.sleepMinutes)
        assertEquals(GoalRules.Defaults.steps, goals.steps)
        GoalKind.entries.forEach { kind -> assertEquals(1_234L, GoalRules.Defaults.with(kind, 1_234).target(kind)) }
    }

    @Test
    fun `goals outside their range are not valid`() {
        assertFalse(GoalRules.isValid(GoalRules.Defaults.with(GoalKind.STEPS, 0)))
        assertFalse(GoalRules.isValid(GoalRules.Defaults.with(GoalKind.CALORIES, 99_999)))
        assertFalse(GoalRules.isValid(GoalRules.Defaults.with(GoalKind.SLEEP, 60)))
    }

    @Test
    fun `stepping lands on the step grid and stops at the range ends`() {
        assertEquals(8_500, GoalRules.stepUp(GoalKind.STEPS, 8_000))
        assertEquals(7_500, GoalRules.stepDown(GoalKind.STEPS, 8_000))
        assertEquals(8_500, GoalRules.stepUp(GoalKind.STEPS, 8_250))
        assertEquals(8_000, GoalRules.stepDown(GoalKind.STEPS, 8_250))
        assertEquals(50_000, GoalRules.stepUp(GoalKind.STEPS, 50_000))
        assertEquals(1_000, GoalRules.stepDown(GoalKind.STEPS, 1_000))
        assertEquals(240, GoalRules.stepDown(GoalKind.SLEEP, 240))
        assertEquals(495, GoalRules.stepUp(GoalKind.SLEEP, 480))
    }

    @Test
    fun `values are shown in the units the user types`() {
        assertEquals("8000", english.format(GoalKind.STEPS, 8_000))
        assertEquals("400", english.format(GoalKind.CALORIES, 400))
        assertEquals("5", english.format(GoalKind.DISTANCE, 5_000))
        assertEquals("5.5", english.format(GoalKind.DISTANCE, 5_500))
        assertEquals("5,25", german.format(GoalKind.DISTANCE, 5_250))
        assertEquals("45", english.format(GoalKind.ACTIVE_TIME, 45))
        assertEquals("8:00", english.format(GoalKind.SLEEP, 480))
        assertEquals("7:15", english.format(GoalKind.SLEEP, 435))
    }

    @Test
    fun `typed values are read in the goal's unit`() {
        assertEquals(12_000L, english.parse(GoalKind.STEPS, "12000"))
        assertEquals(12_000L, english.parse(GoalKind.STEPS, " 12,000 "))
        assertEquals(12_000L, german.parse(GoalKind.STEPS, "12.000"))
        assertEquals(7_500L, english.parse(GoalKind.DISTANCE, "7.5"))
        assertEquals(7_500L, german.parse(GoalKind.DISTANCE, "7,5"))
        assertEquals(10_000L, english.parse(GoalKind.DISTANCE, "10"))
        assertEquals(450L, english.parse(GoalKind.SLEEP, "7:30"))
        assertEquals(450L, english.parse(GoalKind.SLEEP, "7.5"))
        assertEquals(480L, english.parse(GoalKind.SLEEP, "8"))
        assertEquals(60L, english.parse(GoalKind.ACTIVE_TIME, "60"))
    }

    @Test
    fun `what cannot be read is reported as unreadable, not guessed`() {
        listOf("", "  ", "abc", "-500", "8000x", "7.5").forEach { text ->
            assertEquals(GoalEntry.Unreadable, english.read(GoalKind.STEPS, text), "steps '$text'")
        }
        assertEquals(GoalEntry.Unreadable, english.read(GoalKind.DISTANCE, "5.555"))
        assertEquals(GoalEntry.Unreadable, english.read(GoalKind.SLEEP, "7:75"))
        assertNull(english.parse(GoalKind.CALORIES, "1e3"))
    }

    @Test
    fun `values outside the range are reported with the range`() {
        assertEquals(GoalEntry.OutOfRange(200, GoalRules.range(GoalKind.STEPS)), english.read(GoalKind.STEPS, "200"))
        assertEquals(GoalEntry.OutOfRange(0, GoalRules.range(GoalKind.DISTANCE)), english.read(GoalKind.DISTANCE, "0"))
        assertEquals(GoalEntry.OutOfRange(900, GoalRules.range(GoalKind.SLEEP)), english.read(GoalKind.SLEEP, "15:00"))
        assertEquals(GoalEntry.Valid(10_000), english.read(GoalKind.STEPS, "10000"))
    }

    @Test
    fun `a formatted value reads back as itself`() {
        listOf(Locale.UK, Locale.GERMANY, Locale.FRANCE).forEach { locale ->
            val input = GoalInput(locale)
            GoalKind.entries.forEach { kind ->
                val range = GoalRules.range(kind)
                listOf(range.min, GoalRules.Defaults.target(kind), range.max).forEach { value ->
                    assertEquals(GoalEntry.Valid(value), input.read(kind, input.format(kind, value)), "$locale $kind $value")
                }
            }
        }
    }
}
