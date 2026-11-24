package app.fit100companion.insights

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals

class MetricFormatterTest {
    private val en = MetricFormatter(Locale.US)
    private val de = MetricFormatter(Locale.GERMANY)

    @Test
    fun `durations switch to hours from one hour on`() {
        assertEquals("0:00", en.duration(0).number)
        assertEquals("25:30", en.duration(1530).number)
        assertEquals("59:59", en.duration(3599).number)
        assertEquals("1:00:00", en.duration(3600).number)
        assertEquals("10:02:03", en.duration(36123).number)
        assertEquals("0:00", en.duration(-5).number)
    }

    @Test
    fun `hours and minutes round to the minute`() {
        assertEquals(Quantity("45", "min"), en.hoursMinutes(45 * 60 + 29))
        assertEquals(Quantity("46", "min"), en.hoursMinutes(45 * 60 + 30))
        assertEquals(Quantity("8", "h"), en.hoursMinutes(8 * 3600))
        assertEquals(Quantity("7 h 05", "min"), en.hoursMinutes(7 * 3600 + 5 * 60))
    }

    @Test
    fun `distance uses kilometres and the locale's decimal separator`() {
        assertEquals(Quantity("4.20", "km"), en.distance(4200))
        assertEquals(Quantity("4,20", "km"), de.distance(4200))
        assertEquals(Quantity("0.05", "km"), en.distance(49))
        assertEquals(Quantity("123.5", "km"), en.distance(123_456))
        assertEquals(Quantity("1,234.5", "km"), en.distance(1_234_456))
    }

    @Test
    fun `pace is minutes and seconds per kilometre`() {
        assertEquals(Quantity("5:12", "/km"), en.pace(312))
        assertEquals(Quantity("6:05", "/km"), en.pace(364.6))
        assertEquals(Quantity("--", "/km"), en.pace(0))
        assertEquals(Quantity("--", "/km"), en.pace(null as Int?))
    }

    @Test
    fun `speed is km per hour with one decimal`() {
        assertEquals(Quantity("10.8", "km/h"), en.speed(3.0))
        assertEquals(Quantity("10,8", "km/h"), de.speed(3.0))
        assertEquals(Quantity("--", "km/h"), en.speed(0.0))
    }

    @Test
    fun `whole values group thousands and treat zero as missing except steps`() {
        assertEquals(Quantity("1,234", "kcal"), en.calories(1234))
        assertEquals(Quantity("--", "bpm"), en.heartRate(0))
        assertEquals(Quantity("142", "bpm"), en.heartRate(142))
        assertEquals(Quantity("0", "steps"), en.steps(0))
        assertEquals(Quantity("8.412", "steps"), de.steps(8412))
        assertEquals(Quantity("0.99", "m"), en.stride(99))
        assertEquals("3.2", en.oneDecimal(3.2))
    }

    @Test
    fun `quantity prints number and unit`() {
        assertEquals("4.20 km", Quantity("4.20", "km").toString())
        assertEquals("25:30", Quantity("25:30").toString())
    }
}
