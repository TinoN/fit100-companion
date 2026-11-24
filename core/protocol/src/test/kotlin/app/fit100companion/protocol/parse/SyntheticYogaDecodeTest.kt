package app.fit100companion.protocol.parse

import app.fit100companion.model.SportKind
import app.fit100companion.protocol.SyntheticYoga
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals

/** The synthetic yoga session ([SyntheticYoga]) through the real decoder. */
class SyntheticYogaDecodeTest {
    private val session = ActivityRecordParser().parse(SyntheticYoga.training, ZoneId.of("Europe/Berlin"))

    @Test
    fun `a session started on the watch as Yoga decodes as yoga`() {
        assertEquals(LocalDateTime.of(2015, 11, 18, 22, 18, 18), session.startLocal)
        assertEquals(194L, session.summary.durationSeconds)
        assertEquals(0x12, session.sport.idoCode)
        assertEquals(SportKind.YOGA, session.sport.kind)
        assertEquals(39, session.series.heartRate.values.size)
    }
}
