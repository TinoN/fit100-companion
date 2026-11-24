package app.fit100companion

import java.time.Clock
import java.time.Instant
import java.time.ZoneId

/**
 * The phone's clock in the phone's time zone as it is now: unlike [Clock.systemDefaultZone], which
 * keeps the zone it was created in, it reads the zone each time, so a change of zone (travel, or
 * the user setting it) shows at once: the dashboard's day, and the time a sync sets on the watch.
 */
object PhoneClock : Clock() {
    override fun getZone(): ZoneId = ZoneId.systemDefault()

    override fun withZone(zone: ZoneId): Clock = system(zone)

    override fun instant(): Instant = Instant.now()

    override fun millis(): Long = System.currentTimeMillis()
}
