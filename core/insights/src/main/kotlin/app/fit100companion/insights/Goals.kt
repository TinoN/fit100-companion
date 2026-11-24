package app.fit100companion.insights

import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.roundToLong

/** The range a goal may be set to, in the goal's unit, and the step of the minus and plus buttons. */
data class GoalRange(val min: Long, val max: Long, val step: Long) {
    operator fun contains(value: Long): Boolean = value in min..max
}

/**
 * What the user may set as daily goals. Goals are the app's own display targets: they live on
 * the phone and are never sent to the watch.
 */
object GoalRules {
    val Defaults = DailyGoals()

    fun range(kind: GoalKind): GoalRange = when (kind) {
        GoalKind.STEPS -> GoalRange(min = 1_000, max = 50_000, step = 500)
        GoalKind.CALORIES -> GoalRange(min = 50, max = 3_000, step = 50)
        GoalKind.DISTANCE -> GoalRange(min = 500, max = 50_000, step = 500)
        GoalKind.ACTIVE_TIME -> GoalRange(min = 10, max = 300, step = 5)
        GoalKind.SLEEP -> GoalRange(min = 240, max = 720, step = 15)
    }

    fun isValid(goals: DailyGoals): Boolean = GoalKind.entries.all { goals.target(it) in range(it) }

    /** The next lower step from [value]: onto the step grid first, never below the range. */
    fun stepDown(kind: GoalKind, value: Long): Long {
        val r = range(kind)
        val onGrid = value % r.step == 0L
        val lower = if (onGrid) value - r.step else value - value % r.step
        return lower.coerceIn(r.min, r.max)
    }

    /** The next higher step from [value]: onto the step grid first, never above the range. */
    fun stepUp(kind: GoalKind, value: Long): Long {
        val r = range(kind)
        val higher = value - value % r.step + r.step
        return higher.coerceIn(r.min, r.max)
    }
}

/** [DailyGoals] with the target for [kind] set to [value]. */
fun DailyGoals.with(kind: GoalKind, value: Long): DailyGoals = when (kind) {
    GoalKind.STEPS -> copy(steps = value)
    GoalKind.CALORIES -> copy(calories = value)
    GoalKind.DISTANCE -> copy(distanceMeters = value)
    GoalKind.ACTIVE_TIME -> copy(activeMinutes = value)
    GoalKind.SLEEP -> copy(sleepMinutes = value)
}

/** What the user typed for one goal, once read. */
sealed interface GoalEntry {
    data class Valid(val value: Long) : GoalEntry

    data object Unreadable : GoalEntry

    data class OutOfRange(val value: Long, val range: GoalRange) : GoalEntry
}

/**
 * Goal values as the user reads and types them: steps, kcal and minutes as whole numbers,
 * distance in kilometres, sleep as hours and minutes (`7:30`, or `7.5` hours).
 */
class GoalInput(locale: Locale = Locale.getDefault()) {
    private val symbols = DecimalFormatSymbols.getInstance(locale)
    private val decimal = symbols.decimalSeparator
    private val grouping = setOf(symbols.groupingSeparator, ' ', ' ', ' ')

    /** [value] as it is shown in the goal's field. */
    fun format(kind: GoalKind, value: Long): String = when (kind) {
        GoalKind.STEPS, GoalKind.CALORIES, GoalKind.ACTIVE_TIME -> value.toString()
        GoalKind.DISTANCE -> {
            // Kilometres with at most two decimals, without trailing zeros: 5, 5.5, 5.25.
            val hundredths = (value + 5) / 10
            val fraction = (hundredths % 100).toString().padStart(2, '0').trimEnd('0')
            if (fraction.isEmpty()) "${hundredths / 100}" else "${hundredths / 100}$decimal$fraction"
        }
        GoalKind.SLEEP -> "%d:%02d".format(Locale.ROOT, value / 60, value % 60)
    }

    /** Reads [text] typed into the field for [kind] and checks it against the goal's range. */
    fun read(kind: GoalKind, text: String): GoalEntry {
        val value = parse(kind, text) ?: return GoalEntry.Unreadable
        val range = GoalRules.range(kind)
        return if (value in range) GoalEntry.Valid(value) else GoalEntry.OutOfRange(value, range)
    }

    /** The value typed for [kind] in the goal's unit (metres, minutes), or null when it cannot be read. */
    fun parse(kind: GoalKind, text: String): Long? {
        val t = text.trim()
        if (t.isEmpty()) return null
        return when (kind) {
            GoalKind.STEPS, GoalKind.CALORIES, GoalKind.ACTIVE_TIME -> wholeNumber(t)
            GoalKind.DISTANCE -> decimalNumber(t)?.let { (it * 1000).roundToLong() }
            GoalKind.SLEEP -> hoursMinutes(t) ?: decimalNumber(t)?.let { (it * 60).roundToLong() }
        }
    }

    private fun wholeNumber(text: String): Long? {
        val digits = text.filterNot { it in grouping }
        return if (digits.isNotEmpty() && digits.length <= 9 && digits.all { it.isDigit() }) digits.toLong() else null
    }

    /** A number with at most two decimals; both `.` and `,` are taken as the decimal mark. */
    private fun decimalNumber(text: String): Double? {
        val match = DECIMAL.matchEntire(text) ?: return null
        return (match.groupValues[1] + "." + match.groupValues[2].ifEmpty { "0" }).toDouble()
    }

    private fun hoursMinutes(text: String): Long? {
        val match = HOURS_MINUTES.matchEntire(text) ?: return null
        val minutes = match.groupValues[2].toLong()
        return if (minutes < 60) match.groupValues[1].toLong() * 60 + minutes else null
    }

    private companion object {
        val DECIMAL = Regex("""(\d{1,4})(?:[.,](\d{1,2}))?""")
        val HOURS_MINUTES = Regex("""(\d{1,2})[:h](\d{2})""")
    }
}
