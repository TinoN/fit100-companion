package app.fit100companion.protocol.sync

import java.time.DayOfWeek
import java.time.temporal.WeekFields
import java.util.Locale

/**
 * A language the watch can show, with its IDO language code (byte 4 of the set-units payload,
 * section 3.6 of `docs/fit100-protocol.md`) and the feature-table bit by which the watch says it
 * has the language: a bit of the main table (`02 02`) or of the extended table (`02 07`), given as
 * payload byte and bit. These are all the languages either table can list; the rest of IDO's
 * languages (Swedish, Finnish, Persian, Norwegian, Malay, Brazilian Portuguese, Bengali, Khmer)
 * are listed only in the framed function table `0x001A`, which the app never reads, so the app
 * never sets them.
 *
 * A Fit100 M lists exactly the nine languages Decathlon's app offers for it: Chinese,
 * English, French, German, Italian, Spanish, Dutch, Polish and Portuguese.
 */
enum class WatchLanguage(
    val code: Int,
    private val extended: Boolean,
    private val index: Int,
    private val bit: Int,
    /** ISO 639 language codes of the phone that ask for this language, legacy codes included. */
    private val languages: Set<String>,
) {
    CHINESE(1, false, 17, 0, setOf("zh")),
    ENGLISH(2, false, 17, 1, setOf("en")),
    FRENCH(3, false, 17, 2, setOf("fr")),
    GERMAN(4, false, 17, 3, setOf("de")),
    ITALIAN(5, false, 17, 4, setOf("it")),
    SPANISH(6, false, 17, 5, setOf("es")),
    JAPANESE(7, false, 17, 6, setOf("ja")),
    CZECH(9, false, 17, 7, setOf("cs")),
    ROMANIAN(10, true, 0, 0, setOf("ro")),
    LITHUANIAN(11, true, 0, 1, setOf("lt")),
    DUTCH(12, true, 0, 2, setOf("nl")),
    SLOVENIAN(13, true, 0, 3, setOf("sl")),
    HUNGARIAN(14, true, 0, 4, setOf("hu")),
    POLISH(8, true, 0, 5, setOf("pl")),
    RUSSIAN(15, true, 0, 6, setOf("ru")),
    UKRAINIAN(16, true, 0, 7, setOf("uk")),
    SLOVAK(17, true, 2, 0, setOf("sk")),
    DANISH(18, true, 2, 1, setOf("da")),
    CROATIAN(19, true, 2, 2, setOf("hr")),
    INDONESIAN(20, true, 2, 3, setOf("id", "in")),
    KOREAN(21, true, 2, 4, setOf("ko")),
    HINDI(22, true, 2, 5, setOf("hi")),
    PORTUGUESE(23, true, 2, 6, setOf("pt")),
    TURKISH(24, true, 2, 7, setOf("tr")),
    THAI(25, true, 10, 0, setOf("th")),
    VIETNAMESE(26, true, 10, 1, setOf("vi")),
    BURMESE(27, true, 10, 2, setOf("my")),
    FILIPINO(28, true, 10, 3, setOf("fil", "tl")),
    TRADITIONAL_CHINESE(29, true, 10, 4, emptySet()),
    GREEK(30, true, 10, 5, setOf("el")),
    ARABIC(31, true, 10, 6, setOf("ar")),
    ;

    /** True when the watch's tables list this language: [featureTable] is the `02 02` payload, [extendedTable] the `02 07` payload. */
    fun listedBy(featureTable: ByteArray, extendedTable: ByteArray): Boolean {
        val table = if (extended) extendedTable else featureTable
        return table.size > index && (table[index].toInt() shr bit) and 1 != 0
    }

    companion object {
        /**
         * The language the watch should show for a phone set to [locale], as Decathlon's app picks
         * it: the phone's own language when the watch has it, a regional variant first
         * (traditional Chinese for Taiwan, Hong Kong, Macao or the Hant script), then the plain
         * language (Chinese, Portuguese), and English otherwise. Null when the watch lists none of
         * them, English included, so nothing is set.
         */
        fun forPhone(locale: Locale, featureTable: ByteArray, extendedTable: ByteArray): WatchLanguage? =
            candidates(locale).firstOrNull { it.listedBy(featureTable, extendedTable) }

        /** The languages to try for [locale], most specific first, English last. */
        internal fun candidates(locale: Locale): List<WatchLanguage> {
            val language = locale.language.lowercase(Locale.ROOT)
            val plain = entries.firstOrNull { language in it.languages }
            val traditional = language == "zh" && (locale.script == "Hant" || locale.country in setOf("TW", "HK", "MO"))
            return listOfNotNull(TRADITIONAL_CHINESE.takeIf { traditional }, plain, ENGLISH).distinct()
        }
    }
}

/**
 * What the phone tells the watch about its user's preferences on every connection, with the
 * set-units command ([ConnectCommand.SetUnits]): its language, its clock format and the first day
 * of its week, all taken from the phone's own settings as Decathlon's app takes them.
 */
data class PhonePreferences(
    val locale: Locale,
    val uses24HourClock: Boolean,
    val firstDayOfWeek: DayOfWeek,
) {
    companion object {
        /** The preferences of a phone set to [locale]: its language and the first day of its week, as Decathlon's app reads them. */
        fun ofLocale(locale: Locale, uses24HourClock: Boolean): PhonePreferences =
            PhonePreferences(locale, uses24HourClock, WeekFields.of(locale).firstDayOfWeek)
    }
}
