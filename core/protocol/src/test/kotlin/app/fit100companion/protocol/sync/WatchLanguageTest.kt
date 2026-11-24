package app.fit100companion.protocol.sync

import app.fit100companion.protocol.hex
import java.time.DayOfWeek
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WatchLanguageTest {
    /** The Fit100 M tables (`docs/fit100-protocol.md` section 4.1). */
    private val main = hex("fb 0a ff 43 3f 6f 68 15 3f 0a 88 00 02 00 51 cf 63 3f")
    private val extended = hex("24 00 40 bf 38 2c b3 ff 0b 99 00 60 95 df 06 01 00 14")

    /** Tables listing every language either of them can list. */
    private val everything = ByteArray(18).also { it[17] = -1 }
    private val everythingExtended = ByteArray(18).also { it[0] = -1; it[2] = -1; it[10] = 0x7F }

    private fun watchLanguage(tag: String, main: ByteArray = this.main, extended: ByteArray = this.extended) =
        WatchLanguage.forPhone(Locale.forLanguageTag(tag), main, extended)

    @Test
    fun `the watch lists exactly the nine languages Decathlon's app offers for the Fit100 M`() {
        val listed = WatchLanguage.entries.filter { it.listedBy(main, extended) }
        assertEquals(
            setOf(
                WatchLanguage.CHINESE, WatchLanguage.ENGLISH, WatchLanguage.FRENCH, WatchLanguage.GERMAN, WatchLanguage.ITALIAN,
                WatchLanguage.SPANISH, WatchLanguage.DUTCH, WatchLanguage.POLISH, WatchLanguage.PORTUGUESE,
            ),
            listed.toSet(),
        )
    }

    @Test
    fun `the language codes are IDO's, as Decathlon's app and both IDO SDKs number them`() {
        val codes = mapOf(
            "CHINESE" to 1, "ENGLISH" to 2, "FRENCH" to 3, "GERMAN" to 4, "ITALIAN" to 5, "SPANISH" to 6, "JAPANESE" to 7,
            "POLISH" to 8, "CZECH" to 9, "ROMANIAN" to 10, "LITHUANIAN" to 11, "DUTCH" to 12, "SLOVENIAN" to 13,
            "HUNGARIAN" to 14, "RUSSIAN" to 15, "UKRAINIAN" to 16, "SLOVAK" to 17, "DANISH" to 18, "CROATIAN" to 19,
            "INDONESIAN" to 20, "KOREAN" to 21, "HINDI" to 22, "PORTUGUESE" to 23, "TURKISH" to 24, "THAI" to 25,
            "VIETNAMESE" to 26, "BURMESE" to 27, "FILIPINO" to 28, "TRADITIONAL_CHINESE" to 29, "GREEK" to 30, "ARABIC" to 31,
        )
        assertEquals(codes, WatchLanguage.entries.associate { it.name to it.code })
    }

    @Test
    fun `a phone in a language the watch has sets that language, whatever its region`() {
        assertEquals(WatchLanguage.GERMAN, watchLanguage("de-DE"))
        assertEquals(WatchLanguage.GERMAN, watchLanguage("de-AT"))
        assertEquals(WatchLanguage.GERMAN, watchLanguage("de-CH"))
        assertEquals(WatchLanguage.FRENCH, watchLanguage("fr-CA"))
        assertEquals(WatchLanguage.ENGLISH, watchLanguage("en-US"))
        assertEquals(WatchLanguage.SPANISH, watchLanguage("es-419"))
        assertEquals(WatchLanguage.DUTCH, watchLanguage("nl-BE"))
        assertEquals(WatchLanguage.POLISH, watchLanguage("pl-PL"))
        assertEquals(WatchLanguage.ITALIAN, watchLanguage("it"))
    }

    @Test
    fun `regional variants fall back to the plain language when the watch lacks them, as Decathlon's app does`() {
        assertEquals(WatchLanguage.PORTUGUESE, watchLanguage("pt-BR"), "Brazilian Portuguese is never set: no table this app reads lists it")
        assertEquals(WatchLanguage.CHINESE, watchLanguage("zh-TW"), "the watch has no traditional Chinese")
        assertEquals(WatchLanguage.TRADITIONAL_CHINESE, watchLanguage("zh-TW", everything, everythingExtended))
        assertEquals(WatchLanguage.TRADITIONAL_CHINESE, watchLanguage("zh-Hant-HK", everything, everythingExtended))
        assertEquals(WatchLanguage.CHINESE, watchLanguage("zh-Hans-CN", everything, everythingExtended))
    }

    @Test
    fun `a phone language the watch does not have sets English, and a watch without English sets nothing`() {
        assertEquals(WatchLanguage.ENGLISH, watchLanguage("sv-SE"), "Swedish is listed only in a table the app never reads")
        assertEquals(WatchLanguage.ENGLISH, watchLanguage("ja-JP"), "the watch has no Japanese")
        assertEquals(WatchLanguage.ENGLISH, watchLanguage("und"))
        assertNull(watchLanguage("de-DE", ByteArray(18), ByteArray(18)))
        assertNull(watchLanguage("de-DE", ByteArray(0), ByteArray(0)), "no tables: nothing is known to be listed")
    }

    @Test
    fun `legacy language codes reach their language`() {
        assertEquals(WatchLanguage.INDONESIAN, WatchLanguage.forPhone(Locale("in", "ID"), everything, everythingExtended))
        assertEquals(WatchLanguage.INDONESIAN, watchLanguage("id-ID", everything, everythingExtended))
        assertEquals(WatchLanguage.FILIPINO, watchLanguage("fil-PH", everything, everythingExtended))
        assertEquals(WatchLanguage.FILIPINO, watchLanguage("tl", everything, everythingExtended))
    }

    @Test
    fun `the set-units command carries metric units, Hub's strides, the language, the clock format and the first day of the week`() {
        fun payload(language: WatchLanguage, h24: Boolean, day: DayOfWeek) = ConnectCommand.SetUnits(language, h24, day).packet().payload
        assertContentEquals(hex("01 01 01 50 04 01 50 01 01"), payload(WatchLanguage.GERMAN, true, DayOfWeek.MONDAY))
        assertContentEquals(hex("01 01 01 50 02 02 50 01 00"), payload(WatchLanguage.ENGLISH, false, DayOfWeek.SUNDAY))
        assertContentEquals(hex("01 01 01 50 03 01 50 01 06"), payload(WatchLanguage.FRENCH, true, DayOfWeek.SATURDAY))
        val packet = ConnectCommand.SetUnits(WatchLanguage.GERMAN, true, DayOfWeek.MONDAY).packet()
        assertEquals(0x03 to 0x11, packet.command to packet.key)
    }

    @Test
    fun `the phone's preferences take the first day of the week from its locale`() {
        assertEquals(DayOfWeek.MONDAY, PhonePreferences.ofLocale(Locale.GERMANY, uses24HourClock = true).firstDayOfWeek)
        assertEquals(DayOfWeek.SUNDAY, PhonePreferences.ofLocale(Locale.US, uses24HourClock = false).firstDayOfWeek)
    }
}
