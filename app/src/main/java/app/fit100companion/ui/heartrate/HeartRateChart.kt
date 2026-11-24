package app.fit100companion.ui.heartrate

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.fit100companion.R
import app.fit100companion.insights.MetricFormatter
import app.fit100companion.model.HeartRateSample
import app.fit100companion.model.HeartRateSummary
import app.fit100companion.ui.components.LabeledQuantity
import app.fit100companion.ui.theme.AppTheme

/**
 * Heart rate over time, from [fromMillis] to [toMillis], as a line that breaks where readings
 * were missing for a while, so a gap never looks like a steady heart rate.
 */
@Composable
fun HeartRateChart(
    samples: List<HeartRateSample>,
    fromMillis: Long,
    toMillis: Long,
    startLabel: String,
    endLabel: String,
    description: String,
    modifier: Modifier = Modifier,
    height: Dp = 132.dp,
    /** Marks the latest reading, as the live trend does. */
    markLast: Boolean = false,
    /** Thinner for long recordings, whose readings lie close together. */
    lineWidth: Dp = 2.5.dp,
) {
    val color = AppTheme.data.heartRate
    val grid = MaterialTheme.colorScheme.outlineVariant
    val halo = MaterialTheme.colorScheme.surfaceContainerLowest
    val (low, high) = chartBounds(samples)
    Column(modifier.fillMaxWidth().semantics { contentDescription = description }) {
        Row(Modifier.fillMaxWidth().height(height)) {
            Column(Modifier.width(AxisWidth).fillMaxHeight().padding(vertical = 2.dp), verticalArrangement = Arrangement.SpaceBetween) {
                AxisText(high.toString())
                AxisText(((low + high) / 2).toString())
                AxisText(low.toString())
            }
            Canvas(Modifier.weight(1f).fillMaxHeight()) {
                val inset = 8.dp.toPx()
                val span = (toMillis - fromMillis).coerceAtLeast(1)
                fun x(at: Long) = size.width * ((at - fromMillis).toFloat() / span).coerceIn(0f, 1f)
                fun y(bpm: Int) = inset + (size.height - 2 * inset) * (1f - (bpm - low) / (high - low).toFloat())
                listOf(high, (low + high) / 2, low).forEach { v ->
                    drawLine(grid, Offset(0f, y(v)), Offset(size.width, y(v)), strokeWidth = 1.dp.toPx())
                }
                val stroke = Stroke(lineWidth.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                segments(samples).forEach { segment ->
                    if (segment.size == 1) {
                        drawCircle(color, 1.75.dp.toPx(), Offset(x(segment[0].atEpochMillis), y(segment[0].bpm)))
                    } else {
                        val path = Path()
                        segment.forEachIndexed { i, s ->
                            if (i == 0) path.moveTo(x(s.atEpochMillis), y(s.bpm)) else path.lineTo(x(s.atEpochMillis), y(s.bpm))
                        }
                        drawPath(path, color, style = stroke)
                    }
                }
                if (markLast) {
                    samples.lastOrNull()?.let { last ->
                        val center = Offset(x(last.atEpochMillis), y(last.bpm))
                        drawCircle(halo, 6.dp.toPx(), center)
                        drawCircle(color, 4.5.dp.toPx(), center)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = AxisWidth, top = 4.dp)) {
            AxisText(startLabel, Modifier.weight(1f))
            AxisText(endLabel, Modifier.weight(1f), TextAlign.End)
        }
    }
}

/** Round bounds a little beyond the readings, at least 30 bpm apart, so small changes stay small. */
internal fun chartBounds(samples: List<HeartRateSample>): Pair<Int, Int> {
    if (samples.isEmpty()) return 60 to 120
    var low = (samples.minOf { it.bpm } - 5).coerceAtLeast(0) / 10 * 10
    var high = (samples.maxOf { it.bpm } + 5 + 9) / 10 * 10
    while (high - low < MIN_SPAN) {
        if (low > 0) low -= 10
        if (high - low < MIN_SPAN) high += 10
    }
    return low to high
}

/** The readings in runs without a gap longer than [MAX_GAP_MILLIS]. */
internal fun segments(samples: List<HeartRateSample>): List<List<HeartRateSample>> {
    val runs = mutableListOf<MutableList<HeartRateSample>>()
    samples.forEach { s ->
        val run = runs.lastOrNull()
        if (run == null || s.atEpochMillis - run.last().atEpochMillis > MAX_GAP_MILLIS) runs += mutableListOf(s) else run += s
    }
    return runs
}

private const val MIN_SPAN = 30

/** The watch sends a reading a second; this long without one is a gap. */
private const val MAX_GAP_MILLIS = 5_000L

private val AxisWidth = 32.dp

@Composable
private fun AxisText(text: String, modifier: Modifier = Modifier, align: TextAlign = TextAlign.Start) {
    Box(modifier) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = align,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** Duration, average, lowest and highest heart rate of a recording, side by side. */
@Composable
fun SummaryValues(summary: HeartRateSummary, formatter: MetricFormatter, modifier: Modifier = Modifier, withDuration: Boolean = true) {
    Row(modifier.fillMaxWidth().testTag("live-hr-summary"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (withDuration) {
            LabeledQuantity(stringResource(R.string.live_hr_duration), formatter.duration(summary.durationMillis / 1_000), Modifier.weight(1f))
        }
        LabeledQuantity(stringResource(R.string.live_hr_average), formatter.heartRate(summary.averageBpm), Modifier.weight(1f))
        LabeledQuantity(stringResource(R.string.live_hr_lowest), formatter.heartRate(summary.minBpm), Modifier.weight(1f))
        LabeledQuantity(stringResource(R.string.live_hr_highest), formatter.heartRate(summary.maxBpm), Modifier.weight(1f))
    }
}
