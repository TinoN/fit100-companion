package app.fit100companion.protocol.parse

import app.fit100companion.protocol.SyntheticBacklog
import app.fit100companion.protocol.SyntheticRecords
import app.fit100companion.protocol.SyntheticSync
import app.fit100companion.protocol.SyntheticRun
import app.fit100companion.protocol.RecordFixtures
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What each record of the watch is a copy of, read from its head alone. */
class RecordIdentityTest {
    private fun identity(record: ByteArray) = RecordIdentity.of(record)?.let { it.key to it.day }

    @Test
    fun `a day of steps, heart rate or SpO2 is its date`() {
        assertEquals("2015-11-15" to LocalDate.of(2015, 11, 15), identity(SyntheticBacklog.storedSteps1115))
        assertEquals("2015-11-18" to LocalDate.of(2015, 11, 18), identity(SyntheticBacklog.steps1557))
        assertEquals("2015-11-18" to LocalDate.of(2015, 11, 18), identity(SyntheticBacklog.heartRate1557))
        assertEquals("2015-11-15" to LocalDate.of(2015, 11, 15), identity(SyntheticRecords.heartRate1720))
    }

    @Test
    fun `a night is its falling asleep, and belongs to the day it ended`() {
        assertEquals("2015-11-16 22:58" to LocalDate.of(2015, 11, 17), identity(SyntheticBacklog.storedNight1116))
    }

    @Test
    fun `a workout and its track are their start`() {
        assertEquals("2015-11-16 15:30:41" to LocalDate.of(2015, 11, 16), identity(SyntheticBacklog.training1557))
        assertEquals("2015-11-18 13:46:51" to LocalDate.of(2015, 11, 18), identity(SyntheticBacklog.training1644))
        assertEquals("2015-11-15 18:53:09", identity(SyntheticRun.training)?.first)
        assertEquals(identity(SyntheticRun.training), identity(SyntheticRun.gps), "the track starts with its workout")
    }

    @Test
    fun `an empty answer has no identity and is told apart from a record that holds data`() {
        listOf(SyntheticBacklog.spo2Empty1557, SyntheticSync.training.record(), SyntheticSync.gps.record()).forEach { empty ->
            assertTrue(RecordIdentity.isEmpty(empty))
            assertNull(RecordIdentity.of(empty))
        }
        listOf(SyntheticBacklog.storedSteps1115, SyntheticBacklog.storedNight1116, SyntheticBacklog.training1557, SyntheticRun.gps).forEach { assertFalse(RecordIdentity.isEmpty(it)) }
        // A workout with a summary and no series is a workout, not an empty answer.
        assertFalse(RecordIdentity.isEmpty(RecordFixtures.dailyRecord(0x04, SyntheticBacklog.training1557.copyOfRange(25, 25 + 112), ByteArray(0), today = 0)))
    }

    @Test
    fun `a date that is no date gives no identity`() {
        assertNull(RecordIdentity.of(RecordFixtures.dailyRecord(0x08, RecordFixtures.stepsHead(2015, 13, 1, 15), RecordFixtures.stepsItem(1, 0, 1, 1))))
        assertNull(RecordIdentity.of(RecordFixtures.dailyRecord(0x15, ByteArray(20), ByteArray(4))), "a type without a known head")
    }
}
