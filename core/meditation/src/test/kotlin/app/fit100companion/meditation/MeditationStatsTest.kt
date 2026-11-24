package app.fit100companion.meditation

import app.fit100companion.model.MeditationSession
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals

class MeditationStatsTest {
    // Wednesday.
    private val today = LocalDate.of(2015, 11, 18)

    @Test
    fun `this week counts from the week's first day to today, total counts every sit`() {
        val sits = listOf(
            sit(LocalDateTime.of(2015, 11, 18, 7, 0), minutes = 45),
            sit(LocalDateTime.of(2015, 11, 16, 7, 0), minutes = 30, metta = 10),
            sit(LocalDateTime.of(2015, 11, 15, 21, 0), minutes = 20),
            sit(LocalDateTime.of(2015, 10, 1, 7, 0), minutes = 60),
        )
        val stats = MeditationStatistics.of(sits, today, DayOfWeek.MONDAY)
        assertEquals(SitTotals(2, (45 + 40) * 60L), stats.thisWeek)
        assertEquals(SitTotals(4, (45 + 40 + 20 + 60) * 60L), stats.total)
        val sundayWeek = MeditationStatistics.of(sits, today, DayOfWeek.SUNDAY)
        assertEquals(SitTotals(3, (45 + 40 + 20) * 60L), sundayWeek.thisWeek, "a week starting on Sunday holds the 15th")
    }

    @Test
    fun `the streak counts days in a row up to today`() {
        val sits = listOf(18, 17, 17, 16, 14).map { sit(LocalDateTime.of(2015, 11, it, 7, 0)) }
        val stats = MeditationStatistics.of(sits, today, DayOfWeek.MONDAY)
        assertEquals(3, stats.streakDays, "the 18th, 17th and 16th; the 15th breaks it")
        assertEquals(true, stats.satToday)
    }

    @Test
    fun `a day without a sit yet today keeps yesterday's streak`() {
        val sits = listOf(17, 16).map { sit(LocalDateTime.of(2015, 11, it, 7, 0)) }
        val stats = MeditationStatistics.of(sits, today, DayOfWeek.MONDAY)
        assertEquals(2, stats.streakDays)
        assertEquals(false, stats.satToday)
        assertEquals(0, MeditationStatistics.of(listOf(sit(LocalDateTime.of(2015, 11, 16, 7, 0))), today, DayOfWeek.MONDAY).streakDays)
    }

    @Test
    fun `a sit belongs to the local day of its start gong`() {
        // Half past midnight on the 18th in UTC+1 is still the 17th in UTC; it counts for the 18th.
        val lateNight = sit(LocalDateTime.of(2015, 11, 18, 0, 30), offsetHours = 1)
        val stats = MeditationStatistics.of(listOf(lateNight), today, DayOfWeek.MONDAY)
        assertEquals(true, stats.satToday)
        assertEquals(1, stats.streakDays)
    }

    @Test
    fun `no sits add up to nothing`() {
        assertEquals(MeditationStats.None, MeditationStatistics.of(emptyList(), today, DayOfWeek.MONDAY))
    }

    private fun sit(start: LocalDateTime, minutes: Int = 30, metta: Int? = null, offsetHours: Int = 1): MeditationSession {
        val offset = ZoneOffset.ofHours(offsetHours)
        val millis = start.toInstant(offset).toEpochMilli()
        return MeditationSession(
            id = MeditationSession.idFor(millis),
            startEpochMillis = millis,
            utcOffsetSeconds = offset.totalSeconds,
            endEpochMillis = millis + (minutes + (metta ?: 0)) * 60_000L,
            settleSeconds = 8,
            plannedMainSeconds = minutes * 60L,
            plannedMettaSeconds = metta?.let { it * 60L },
            mainSeconds = minutes * 60L,
            mettaSeconds = (metta ?: 0) * 60L,
            completed = true,
        )
    }
}
