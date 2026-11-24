package app.fit100companion.ui.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.fit100companion.R
import app.fit100companion.insights.Vo2MaxTrend
import java.time.format.DateTimeFormatter
import kotlin.math.max

private val shortDate = DateTimeFormatter.ofPattern("d MMM")
private val dayDate = DateTimeFormatter.ofPattern("EEE d MMM")

/** Lines and dots get crowded beyond this many estimates; then only the latest gets a dot. */
private const val MAX_DOTS = 40

/**
 * The watch's VO2max estimates over time: the latest value, its change since the first, and a
 * small line chart with one point per workout that came with an estimate.
 */
@Composable
internal fun Vo2MaxCard(trend: Vo2MaxTrend) {
    val color = MaterialTheme.colorScheme.tertiary
    HomeCard(Modifier.testTag("vo2max")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.vo2_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            trend.change?.let { change -> ChangeChip(change, trend.first.date.format(shortDate)) }
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(trend.latest.value.toString(), style = MaterialTheme.typography.headlineMedium)
            Text(
                " " + stringResource(R.string.vo2_unit),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 5.dp),
            )
        }
        Text(
            stringResource(R.string.vo2_latest, trend.latest.date.format(dayDate)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(14.dp))
        Vo2MaxChart(trend, color)
        Spacer(Modifier.height(10.dp))
        Text(
            stringResource(if (trend.points.size == 1) R.string.vo2_single else R.string.vo2_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ChangeChip(change: Int, since: String) {
    val sign = when {
        change > 0 -> "+$change"
        change < 0 -> "−${-change}"
        else -> "±0"
    }
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.tertiaryContainer, contentColor = MaterialTheme.colorScheme.onTertiaryContainer) {
        Text(
            stringResource(R.string.vo2_change, sign, since),
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp).testTag("vo2max-change"),
        )
    }
}

@Composable
private fun Vo2MaxChart(trend: Vo2MaxTrend, color: Color) {
    val grid = MaterialTheme.colorScheme.outlineVariant
    val halo = MaterialTheme.colorScheme.surfaceContainerLowest
    // Round bounds a little beyond the values, at least ten units apart, so small changes stay small.
    val low = (trend.min - 1).coerceAtLeast(0) / 5 * 5
    val high = max((trend.max + 1 + 4) / 5 * 5, low + 10)
    val points = trend.points
    val description = pluralStringResource(
        R.plurals.vo2_chart_description,
        points.size,
        trend.first.value,
        trend.first.date.format(shortDate),
        trend.latest.value,
        trend.latest.date.format(shortDate),
        points.size,
    )
    Column(Modifier.fillMaxWidth().semantics { contentDescription = description }.testTag("vo2max-chart")) {
        Row(Modifier.fillMaxWidth().height(112.dp)) {
            Column(Modifier.width(AxisWidth).fillMaxHeight().padding(vertical = 2.dp), verticalArrangement = Arrangement.SpaceBetween) {
                AxisText(high.toString())
                AxisText(low.toString())
            }
            Canvas(Modifier.weight(1f).fillMaxHeight()) {
                val inset = 8.dp.toPx()
                val t0 = trend.first.epochSecond
                val span = (trend.latest.epochSecond - t0).coerceAtLeast(1)
                fun y(value: Int) = inset + (size.height - 2 * inset) * (1f - (value - low) / (high - low).toFloat())
                fun x(epochSecond: Long) =
                    if (points.size == 1) size.width / 2 else inset + (size.width - 2 * inset) * ((epochSecond - t0).toFloat() / span)
                listOf(high, low).forEach { v -> drawLine(grid, Offset(0f, y(v)), Offset(size.width, y(v)), strokeWidth = 1.dp.toPx()) }
                if (points.size > 1) {
                    val path = Path()
                    points.forEachIndexed { i, p -> if (i == 0) path.moveTo(x(p.epochSecond), y(p.value)) else path.lineTo(x(p.epochSecond), y(p.value)) }
                    drawPath(path, color, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
                val dotted = if (points.size > MAX_DOTS) listOf(points.last()) else points
                dotted.forEach { p ->
                    val center = Offset(x(p.epochSecond), y(p.value))
                    drawCircle(halo, 5.dp.toPx(), center)
                    drawCircle(color, if (p == points.last()) 4.dp.toPx() else 3.dp.toPx(), center)
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = AxisWidth, top = 4.dp)) {
            if (points.size == 1) {
                AxisText(trend.latest.date.format(shortDate), Modifier.weight(1f), TextAlign.Center)
            } else {
                AxisText(trend.first.date.format(shortDate), Modifier.weight(1f))
                AxisText(trend.latest.date.format(shortDate), Modifier.weight(1f), TextAlign.End)
            }
        }
    }
}

private val AxisWidth = 28.dp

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
