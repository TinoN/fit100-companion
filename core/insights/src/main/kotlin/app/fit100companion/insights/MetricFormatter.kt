package app.fit100companion.insights

import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** A formatted number and its unit, kept apart so the UI can style them differently. */
data class Quantity(val number: String, val unit: String = "") {
    override fun toString(): String = if (unit.isEmpty()) number else "$number $unit"

    companion object {
        /** Shown when a value is not available. */
        val Missing = Quantity("--")
    }
}

/**
 * Formats training values for display. Metric units throughout; only the decimal and grouping
 * separators follow [locale].
 */
class MetricFormatter(private val locale: Locale = Locale.getDefault()) {

    private fun decimals(digits: Int) = NumberFormat.getNumberInstance(locale).apply {
        minimumFractionDigits = digits
        maximumFractionDigits = digits
        isGroupingUsed = true
    }

    private val integer = NumberFormat.getIntegerInstance(locale).apply { isGroupingUsed = true }

    /** Clock-style duration: `25:30` below an hour, `1:02:03` from an hour on. */
    fun duration(seconds: Long): Quantity {
        val s = seconds.coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        val text = if (h > 0) "%d:%02d:%02d".format(Locale.ROOT, h, m, sec) else "%d:%02d".format(Locale.ROOT, m, sec)
        return Quantity(text)
    }

    /** Compact duration in hours and minutes: `7 h 32 min`, `45 min`. Seconds are rounded. */
    fun hoursMinutes(seconds: Long): Quantity {
        val totalMinutes = ((seconds.coerceAtLeast(0) + 30) / 60)
        val h = totalMinutes / 60
        val m = totalMinutes % 60
        return when {
            h == 0L -> Quantity(m.toString(), "min")
            m == 0L -> Quantity(h.toString(), "h")
            else -> Quantity("$h h ${"%02d".format(Locale.ROOT, m)}", "min")
        }
    }

    /** Kilometres with two decimals (one from 100 km on). */
    fun distance(meters: Double): Quantity {
        val km = meters.coerceAtLeast(0.0) / 1000.0
        return Quantity(decimals(if (km >= 100) 1 else 2).format(km), "km")
    }

    fun distance(meters: Long): Quantity = distance(meters.toDouble())

    /** Pace as minutes and seconds per kilometre, or [Quantity.Missing]. */
    fun pace(secondsPerKm: Int?): Quantity {
        if (secondsPerKm == null || secondsPerKm <= 0) return Quantity("--", "/km")
        return Quantity("%d:%02d".format(Locale.ROOT, secondsPerKm / 60, secondsPerKm % 60), "/km")
    }

    fun pace(secondsPerKm: Double?): Quantity = pace(secondsPerKm?.roundToInt())

    /** Speed in km/h with one decimal. */
    fun speed(metersPerSecond: Double?): Quantity {
        if (metersPerSecond == null || metersPerSecond <= 0.0) return Quantity("--", "km/h")
        return Quantity(decimals(1).format(metersPerSecond * 3.6), "km/h")
    }

    fun heartRate(bpm: Int?): Quantity = whole(bpm, "bpm")

    fun calories(kcal: Long?): Quantity = whole(kcal, "kcal")

    /** Steps, including zero. */
    fun steps(steps: Long): Quantity = Quantity(integer.format(steps.coerceAtLeast(0)), "steps")

    fun cadence(spm: Int?): Quantity = whole(spm, "spm")

    fun percent(value: Int?): Quantity = whole(value, "%")

    /** A plain whole number with grouping, e.g. `8,412`. */
    fun count(value: Long): String = integer.format(value)

    /** Stride length in metres with two decimals, from centimetres. */
    fun stride(centimetres: Int?): Quantity {
        if (centimetres == null || centimetres <= 0) return Quantity("--", "m")
        return Quantity(decimals(2).format(centimetres / 100.0), "m")
    }

    /** A value on a one-decimal scale, such as the training effect. */
    fun oneDecimal(value: Double): String = decimals(1).format(value)

    private fun whole(value: Number?, unit: String): Quantity {
        if (value == null || value.toLong() <= 0L) return Quantity("--", unit)
        return Quantity(integer.format(value.toDouble().roundToLong()), unit)
    }
}
