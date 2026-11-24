package app.fit100companion.meditation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class MeditationPlanTest {
    @Test
    fun `without Metta the sit has a start gong after the settle moment and an end gong`() {
        val plan = MeditationPlan(settleSeconds = 8, mainMinutes = 45)
        assertEquals(
            listOf(GongCue(Gong.START, 8_000), GongCue(Gong.END, 8_000 + 45 * 60_000L)),
            plan.gongs,
        )
    }

    @Test
    fun `with Metta a mid gong ends the main sit and starts Metta`() {
        val plan = MeditationPlan(settleSeconds = 8, mainMinutes = 45, mettaMinutes = 10)
        assertEquals(
            listOf(
                GongCue(Gong.START, 8_000),
                GongCue(Gong.MID, 8_000 + 45 * 60_000L),
                GongCue(Gong.END, 8_000 + 55 * 60_000L),
            ),
            plan.gongs,
        )
    }

    @Test
    fun `custom durations and settle moments move every gong`() {
        val plan = MeditationPlan(settleSeconds = 30, mainMinutes = 20, mettaMinutes = 7)
        assertEquals(listOf(30_000L, 30_000L + 20 * 60_000, 30_000L + 27 * 60_000), plan.gongs.map { it.atMillis })
        assertEquals(30_000L + 27 * 60_000, plan.totalMillis)
    }

    @Test
    fun `without a settle moment the start gong sounds at Start`() {
        val plan = MeditationPlan(settleSeconds = 0, mainMinutes = 1)
        assertEquals(listOf(GongCue(Gong.START, 0), GongCue(Gong.END, 60_000)), plan.gongs)
        assertEquals(SitPhase.MAIN, plan.positionAt(0)?.phase)
    }

    @Test
    fun `the position names the phase and what is left of it and of the sit`() {
        val plan = MeditationPlan(settleSeconds = 8, mainMinutes = 2, mettaMinutes = 1)
        assertEquals(SitPosition(SitPhase.SETTLING, 8_000, 5_000, 185_000), plan.positionAt(3_000))
        assertEquals(SitPosition(SitPhase.MAIN, 120_000, 120_000, 180_000), plan.positionAt(8_000))
        assertEquals(SitPosition(SitPhase.MAIN, 120_000, 1, 60_001), plan.positionAt(127_999))
        assertEquals(SitPosition(SitPhase.METTA, 60_000, 60_000, 60_000), plan.positionAt(128_000))
        assertNull(plan.positionAt(188_000), "the end gong is due")
    }

    @Test
    fun `the time sat leaves out the settle moment and splits at the mid gong`() {
        val plan = MeditationPlan(settleSeconds = 8, mainMinutes = 2, mettaMinutes = 1)
        assertEquals(0L to 0L, plan.satAt(5_000))
        assertEquals(61L to 0L, plan.satAt(69_500))
        assertEquals(120L to 30L, plan.satAt(158_000))
        assertEquals(120L to 60L, plan.satAt(10_000_000), "never more than planned")
    }

    @Test
    fun `steppers go one at a time below ten and in fives above`() {
        val range = MeditationPlan.MAIN_MINUTES
        assertEquals(listOf(2, 9, 10, 15, 15, 20), listOf(1, 8, 9, 10, 12, 15).map { MeditationPlan.stepUp(it, range) })
        assertEquals(listOf(1, 8, 9, 10, 10, 15), listOf(2, 9, 10, 12, 15, 20).map { MeditationPlan.stepDown(it, range) })
        assertEquals(1, MeditationPlan.stepDown(1, range), "never below the range")
        assertEquals(240, MeditationPlan.stepUp(240, range), "never above the range")
        assertEquals(0, MeditationPlan.stepDown(1, MeditationPlan.SETTLE_SECONDS))
    }

    @Test
    fun `a plan outside the limits is refused`() {
        assertFailsWith<IllegalArgumentException> { MeditationPlan(settleSeconds = 61, mainMinutes = 10) }
        assertFailsWith<IllegalArgumentException> { MeditationPlan(settleSeconds = 8, mainMinutes = 0) }
        assertFailsWith<IllegalArgumentException> { MeditationPlan(settleSeconds = 8, mainMinutes = 10, mettaMinutes = 0) }
    }
}
