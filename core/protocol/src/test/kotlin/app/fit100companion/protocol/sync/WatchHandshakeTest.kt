package app.fit100companion.protocol.sync

import app.fit100companion.protocol.SyntheticSync
import app.fit100companion.protocol.frame.ShortPacket
import app.fit100companion.protocol.hex
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WatchHandshakeTest {
    private val clock = Clock.fixed(Instant.parse("2015-11-15T09:08:07Z"), ZoneId.of("Europe/Berlin"))
    private val features = hex("FB 0A FF 43 3F 6F 68 15 3F 0A 88 00 02 00 51 CF 63 3F")

    private val connectQueries = listOf("0201", "0202", "0207", "02eb", "0205", "0323", "0301")

    /** A watch that answers the queries like a Fit100 M (bound already), and the bind with [bindAnswer], or not at all. */
    private fun TestScope.watch(
        silent: Set<String> = emptySet(),
        eventAfterDeviceInfo: ByteArray? = null,
        deviceInfo: ByteArray = SyntheticSync.deviceInfoPayload(bound = true),
        bindAnswer: ByteArray? = null,
        mainTable: ByteArray = features,
        extendedTable: ByteArray = ByteArray(18),
        watchLanguage: Int = 2,
    ): Pair<FakeWatchLink, WatchSession> {
        val link = FakeWatchLink(backgroundScope, { testScheduler.currentTime })
        link.shortResponder = { p ->
            val reply = when (p.command to p.key) {
                0x02 to 0x01 -> deviceInfo
                0x04 to 0x01 -> bindAnswer
                0x02 to 0x02 -> mainTable
                0x02 to 0x07 -> extendedTable
                0x02 to 0xEB -> byteArrayOf(1, 2, 3, 0)
                0x02 to 0x05 -> byteArrayOf(0, 0x10, 0x0F, 0, 83)
                0x03 to 0x23 -> byteArrayOf(0)
                0x03 to 0x01 -> byteArrayOf(0)
                0x03 to 0x11 -> ByteArray(0)
                0x02 to 0x22 -> byteArrayOf(1, 1, 1, watchLanguage.toByte())
                else -> null
            }
            if (reply != null && "%02x%02x".format(p.command, p.key) !in silent) {
                send(ShortPacket(p.command, p.key, reply))
                if (p.command == 0x02 && p.key == 0x01 && eventAfterDeviceInfo != null) send(ShortPacket(0x07, 0x40, eventAfterDeviceInfo))
            }
        }
        return link to WatchSession(link, backgroundScope, SyncLedger(), timeSource = testScheduler.timeSource)
    }

    private fun FakeWatchLink.sent() = shortRequests.map { "%02x%02x".format(it.command, it.key) }

    @Test
    fun `a connection reads the watch, names the phone system and sets the clock, in that order, with no bind`() = runTest {
        val (link, client) = watch()
        val info = WatchHandshake(client, clock).run()

        assertEquals(WatchInfo("1.2.3", 83, features, extendedTable = ByteArray(18)), info)
        assertEquals(connectQueries, link.sent(), "no bind and no authorization: the watch declares it needs none")
        assertContentEquals(hex("02 00"), link.shortRequests[5].payload, "the phone runs Android")
        // 10:08:07 local (UTC+1), a Sunday; the zone in hundredths of an hour, 100 = 64 00, as Hub sends it.
        assertContentEquals(hex("DF 07 0B 0F 0A 08 07 06 00 00 00 00 64 00"), link.shortRequests[6].payload)
        assertEquals("every connect request answered", info.summary)
    }

    @Test
    fun `unanswered steps are passed over after a short wait, without faulting the client`() = runTest {
        val (link, client) = watch(silent = setOf("0201", "0323"))
        val info = WatchHandshake(client, clock).run()
        assertEquals(connectQueries, link.sent(), "nothing is resent")
        assertEquals(listOf("device info", "host system"), info.unanswered)
        assertEquals("no answer to device info, host system", info.summary)
        assertEquals("1.2.3", info.firmware)
        assertEquals(SessionState.Ready, client.state.value)
        // Every request still waits for its answer (or its answer time) and keeps the pause.
        assertEquals(emptyList(), WireCheck.violations(link.transcript))
        assertTrue(testScheduler.currentTime < 30_000, "the whole sequence stays bounded")
    }

    @Test
    fun `a watch event is acknowledged with 07 40 01 after the answer it came with, before the next request`() = runTest {
        val event = hex("18 00 00 00 00 00 00 00 00 00 00 00")
        val (link, client) = watch(eventAfterDeviceInfo = event)
        WatchHandshake(client, clock).run()
        assertEquals(listOf("0201", "0740") + connectQueries.drop(1), link.sent())
        assertContentEquals(hex("01"), link.shortRequests[1].payload, "success, as Hub acknowledges every event")
        assertEquals(1, client.acknowledgedEvents)
        assertEquals(emptyList(), WireCheck.violations(link.transcript))
    }

    @Test
    fun `a watch never set up (bound 0) gets Hub's one-time bind right after the device info, then the host system and the clock`() = runTest {
        val (link, client) = watch(deviceInfo = SyntheticSync.deviceInfoPayload(bound = false), bindAnswer = hex("00 00"))
        val info = WatchHandshake(client, clock, hostVersion = 36).run()

        assertEquals(listOf("0201", "0401") + connectQueries.drop(1), link.sent(), "bind, then the rest of the sequence: setOS and set time follow")
        assertContentEquals(hex("F1 01 01 02 24 01 11"), link.shortRequests[1].payload, "Hub's exact bind: Android (02), API level 36, clean data 01")
        assertContentEquals(hex("02 24"), link.shortRequests[6].payload, "the host system names Android and its API level, as Hub does")
        assertEquals(BindOutcome.BOUND, info.bind)
        assertEquals(emptyList(), info.unanswered)
        assertEquals("first setup: bind bound; every connect request answered", info.summary)
        assertEquals(emptyList(), WireCheck.violations(link.transcript))
    }

    @Test
    fun `a watch bound already (bound 1) gets no bind and no bind wait`() = runTest {
        val (link, client) = watch(deviceInfo = SyntheticSync.deviceInfoPayload(bound = true), bindAnswer = hex("02 00"))
        val info = WatchHandshake(client, clock, hostVersion = 36).run()

        assertEquals(connectQueries, link.sent())
        assertEquals(BindOutcome.NOT_NEEDED, info.bind)
        assertTrue(testScheduler.currentTime < 7 * 1_000, "seven requests with their pauses, no 3 s or 15 s bind wait: ${testScheduler.currentTime} ms")
        assertEquals(emptyList(), WireCheck.violations(link.transcript))
    }

    @Test
    fun `a device info without the bound flag sends no bind`() = runTest {
        val (link, client) = watch(deviceInfo = byteArrayOf(0x11), bindAnswer = hex("00 00"))
        assertEquals(BindOutcome.NOT_ASKED, WatchHandshake(client, clock, hostVersion = 36).run().bind)
        assertEquals(connectQueries, link.sent())
        assertEquals(null, WatchHandshake.boundFlag(hex("54 1f 01 01 00 56")), "too short to say")
        assertEquals(true, WatchHandshake.boundFlag(SyntheticSync.deviceInfoPayload(bound = true)))
        assertEquals(false, WatchHandshake.boundFlag(SyntheticSync.deviceInfoPayload(bound = false)))
    }

    @Test
    fun `an unanswered bind is passed over after Hub's 15 s, the sequence goes on, and a reconnect of the same sync does not send it again`() = runTest {
        val (link, client) = watch(deviceInfo = SyntheticSync.deviceInfoPayload(bound = false))
        val info = WatchHandshake(client, clock, hostVersion = 36).run()
        assertEquals(listOf("0201", "0401") + connectQueries.drop(1), link.sent(), "nothing is resent")
        assertEquals(BindOutcome.UNANSWERED, info.bind)
        assertEquals(listOf("bind"), info.unanswered)
        assertEquals(emptyList(), WireCheck.violations(link.transcript), "the next request waited out the bind's 15 s")

        val (again, reconnect) = watch(deviceInfo = SyntheticSync.deviceInfoPayload(bound = false))
        assertEquals(BindOutcome.NOT_ASKED, WatchHandshake(reconnect, clock, hostVersion = 36, bindAllowed = false).run().bind)
        assertEquals(connectQueries, again.sent())
    }

    @Test
    fun `a bind the watch turns down, or answers with an authorization it is not known to need, is refused and the sequence goes on`() = runTest {
        for (answer in listOf("01 00", "00 0C")) {
            val (link, client) = watch(deviceInfo = SyntheticSync.deviceInfoPayload(bound = false), bindAnswer = hex(answer))
            val info = WatchHandshake(client, clock, hostVersion = 36).run()
            assertEquals(BindOutcome.REFUSED, info.bind, answer)
            assertEquals(listOf("0201", "0401") + connectQueries.drop(1), link.sent(), "no authorization is sent: $answer")
            assertEquals(emptyList(), WireCheck.violations(link.transcript))
        }
    }

    @Test
    fun `a bind in any other shape than Hub's is caught by the wire check`() {
        fun bind(payload: String) = WireChunk(0, true, ShortPacket(0x04, 0x01, hex(payload)).encode())
        val deviceInfo = WireChunk(0, true, ShortPacket(0x02, 0x01, ByteArray(0)).encode())
        assertTrue(WireCheck.violations(listOf(deviceInfo, bind("02 02 01 03"))).any { "undocumented" in it }, "the old malformed bind")
        assertTrue(WireCheck.violations(listOf(bind("F1 01 01 02 24 01 11"))).any { "right after the device info" in it })
    }

    @Test
    fun `the round asks for steps, workouts and routes, then the other daily types the feature tables list, then the trial types last`() {
        val known = listOf(SyncDataType.STEPS, SyncDataType.TRAINING, SyncDataType.GPS, SyncDataType.SLEEP, SyncDataType.HEART_RATE, SyncDataType.SPO2)
        val extended = hex("24 00 40 bf 38 2c b3 ff 0b 99 00 60 95 df 06 01 00 14")
        val fit100 = known + SyncDataType.STRESS + SyncDataType.SWIM
        assertEquals(fit100, syncPlanFor(features, extended), "the Fit100 M's extended table lists V3 stress data (byte 3, bit 4)")
        assertEquals(fit100, WatchInfo(null, null, features, extendedTable = extended).syncPlan)
        assertEquals(known + SyncDataType.SWIM, syncPlanFor(features), "no extended table: no stress")
        val noStress = extended.copyOf().also { it[3] = (it[3].toInt() and 0b1110_1111).toByte() }
        assertEquals(known + SyncDataType.SWIM, syncPlanFor(features, noStress))
        val noSleepNoSpo2 = features.copyOf().also { it[0] = (it[0].toInt() and 0b1111_1101).toByte(); it[5] = (it[5].toInt() and 0b1111_1011).toByte() }
        assertEquals(listOf(SyncDataType.STEPS, SyncDataType.TRAINING, SyncDataType.GPS, SyncDataType.HEART_RATE, SyncDataType.SWIM), syncPlanFor(noSleepNoSpo2))
        assertEquals(DEFAULT_SYNC_PLAN, syncPlanFor(ByteArray(0), extended), "no main table: the default round, without trial types")
        assertEquals(listOf(SyncDataType.STRESS, SyncDataType.SWIM), SyncDataType.entries.filter { it.trial })
    }

    @Test
    fun `the clock's zone goes out in hundredths of an hour, west of utc above 1200, as Hub sends it`() {
        fun zone(offset: ZoneOffset) = ConnectCommand.SetTime(LocalDateTime.of(2015, 1, 5, 6, 0), offset).packet().payload.copyOfRange(12, 14)
        assertContentEquals(hex("64 00"), zone(ZoneOffset.ofHours(1)))
        assertContentEquals(hex("C8 00"), zone(ZoneOffset.ofHours(2)))
        assertContentEquals(hex("00 00"), zone(ZoneOffset.UTC))
        assertContentEquals(hex("26 02"), zone(ZoneOffset.ofHoursMinutes(5, 30)), "550")
        assertContentEquals(hex("A4 06"), zone(ZoneOffset.ofHours(-5)), "1200 + 500 = 1700")
        assertContentEquals(hex("0E 06"), zone(ZoneOffset.ofHoursMinutes(-3, -30)), "1200 + 350 = 1550")
        assertEquals(0, ConnectCommand.SetTime(LocalDateTime.of(2015, 1, 5, 6, 0), ZoneOffset.UTC).packet().payload[7].toInt(), "Monday is 0")
    }

    /** The extended table of a Fit100 M, which lists Dutch, Polish and Portuguese. */
    private val fit100Extended = hex("24 00 40 bf 38 2c b3 ff 0b 99 00 60 95 df 06 01 00 14")

    private val german = PhonePreferences(Locale.GERMANY, uses24HourClock = true, firstDayOfWeek = DayOfWeek.MONDAY)

    @Test
    fun `a watch showing another language than the phone's is read, then set to the phone's, last, with Hub's units`() = runTest {
        val (link, client) = watch(extendedTable = fit100Extended, watchLanguage = 2)
        val info = WatchHandshake(client, clock, preferences = german).run()

        assertEquals(connectQueries + "0222" + "0311", link.sent(), "no bind on a watch bound already; English on the watch, German on the phone")
        // km, kg, Celsius, stride 80 cm, German (4), 24 hours (1), running stride 80 cm, GPS calibration on, Monday (1).
        assertContentEquals(hex("01 01 01 50 04 01 50 01 01"), link.shortRequests[8].payload)
        assertEquals(WatchLanguage.GERMAN, info.language)
        assertTrue(info.languageSent)
        assertEquals("every connect request answered; watch language set to german", info.summary)
        assertEquals(emptyList(), WireCheck.violations(link.transcript))
    }

    @Test
    fun `a watch already showing the phone's language is only read, and nothing is set`() = runTest {
        val (link, client) = watch(extendedTable = fit100Extended, watchLanguage = 4)
        val info = WatchHandshake(client, clock, preferences = german).run()

        assertEquals(connectQueries + "0222", link.sent(), "German on both: no set-units command")
        assertEquals(WatchLanguage.GERMAN, info.language)
        assertEquals(false, info.languageSent)
        assertEquals("every connect request answered; watch language already german", info.summary)
        assertEquals(emptyList(), WireCheck.violations(link.transcript))
    }

    @Test
    fun `a watch that does not report its language gets the phone's all the same`() = runTest {
        val (link, client) = watch(silent = setOf("0222"), extendedTable = fit100Extended)
        val info = WatchHandshake(client, clock, preferences = german).run()

        assertEquals(connectQueries + "0222" + "0311", link.sent())
        assertEquals(listOf("units"), info.unanswered)
        assertEquals(WatchLanguage.GERMAN, info.language)
        assertTrue(info.languageSent)
        assertEquals(emptyList(), WireCheck.violations(link.transcript))
    }

    @Test
    fun `a watch never set up gets the bind first and the language last`() = runTest {
        val (link, client) = watch(deviceInfo = SyntheticSync.deviceInfoPayload(bound = false), bindAnswer = hex("00 00"), extendedTable = fit100Extended)
        val info = WatchHandshake(client, clock, hostVersion = 36, preferences = german).run()

        assertEquals(listOf("0201", "0401") + connectQueries.drop(1) + "0222" + "0311", link.sent())
        assertEquals(BindOutcome.BOUND, info.bind)
        assertEquals(WatchLanguage.GERMAN, info.language)
        assertEquals(emptyList(), WireCheck.violations(link.transcript))
    }

    @Test
    fun `a phone language the watch does not list sets English, with the phone's clock format and week`() = runTest {
        val (link, client) = watch(extendedTable = fit100Extended, watchLanguage = 4)
        val swedish = PhonePreferences(Locale.forLanguageTag("sv-SE"), uses24HourClock = false, firstDayOfWeek = DayOfWeek.SUNDAY)
        val info = WatchHandshake(client, clock, preferences = swedish).run()

        // English (2), 12 hours (2), Sunday (0), as Hub numbers the days.
        assertContentEquals(hex("01 01 01 50 02 02 50 01 00"), link.shortRequests.last().payload)
        assertEquals(WatchLanguage.ENGLISH, info.language)
    }

    @Test
    fun `no language goes out without the phone's preferences, on a watch whose table lacks the units setting, or one that lists no language`() = runTest {
        val (plain, plainClient) = watch()
        assertEquals(null, WatchHandshake(plainClient, clock).run().language)
        assertEquals(connectQueries, plain.sent())

        val noUnitSet = features.copyOf().also { it[14] = (it[14].toInt() and 0b1110_1111).toByte() }
        val (withoutUnits, withoutUnitsClient) = watch(mainTable = noUnitSet)
        assertEquals(null, WatchHandshake(withoutUnitsClient, clock, preferences = german).run().language)
        assertEquals(connectQueries, withoutUnits.sent())

        val noLanguages = features.copyOf().also { it[17] = 0 }
        val (silentTables, silentTablesClient) = watch(mainTable = noLanguages)
        assertEquals(null, WatchHandshake(silentTablesClient, clock, preferences = german).run().language)
        assertEquals(connectQueries, silentTables.sent())
    }

    @Test
    fun `an unanswered language is passed over like any connect step, and its language is not claimed`() = runTest {
        val (link, client) = watch(silent = setOf("0311"), extendedTable = fit100Extended)
        val info = WatchHandshake(client, clock, preferences = german).run()

        assertEquals(connectQueries + "0222" + "0311", link.sent(), "nothing is resent")
        assertEquals(null, info.language)
        assertEquals(listOf("set units and language"), info.unanswered)
        assertEquals(SessionState.Ready, client.state.value)
        assertEquals(emptyList(), WireCheck.violations(link.transcript))
    }

    @Test
    fun `the set-units command goes out only in Hub's shape`() {
        fun setUnits(payload: String) = WireChunk(0, true, ShortPacket(0x03, 0x11, hex(payload)).encode())
        assertEquals(emptyList(), WireCheck.violations(listOf(setUnits("01 01 01 50 04 01 50 01 01"))))
        assertTrue(WireCheck.violations(listOf(setUnits("02 02 02 50 04 01 50 01 01"))).any { "undocumented" in it }, "imperial units are never sent")
        assertTrue(WireCheck.violations(listOf(setUnits("01 01 01 50 04 01 50 01"))).any { "undocumented" in it }, "a short payload")
        assertTrue(WireCheck.violations(listOf(setUnits("01 01 01 50 04 01 50 01 07"))).any { "undocumented" in it }, "a weekday Hub never sends")
    }
}
