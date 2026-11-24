package app.fit100companion.ui.analysis

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import app.fit100companion.R
import app.fit100companion.insights.ChartKind
import app.fit100companion.insights.ChartSeries
import app.fit100companion.insights.MetricFormatter
import app.fit100companion.insights.Quantity
import app.fit100companion.ui.components.LocalFormatter
import app.fit100companion.ui.components.QuantityText
import app.fit100companion.ui.theme.AppTheme
import kotlin.math.roundToInt

@Composable
fun chartTitle(kind: ChartKind): String = stringResource(
    when (kind) {
        ChartKind.HEART_RATE -> R.string.chart_heart_rate
        ChartKind.PACE -> R.string.chart_pace
        ChartKind.CADENCE -> R.string.chart_cadence
        ChartKind.SPEED -> R.string.chart_speed
    },
)

@Composable
fun chartColor(kind: ChartKind): Color = when (kind) {
    ChartKind.HEART_RATE -> AppTheme.data.heartRate
    ChartKind.PACE -> AppTheme.data.pace
    ChartKind.CADENCE -> AppTheme.data.cadence
    ChartKind.SPEED -> AppTheme.data.speed
}

fun formatChartValue(kind: ChartKind, value: Double, formatter: MetricFormatter): Quantity = when (kind) {
    ChartKind.HEART_RATE -> formatter.heartRate(value.roundToInt())
    ChartKind.PACE -> formatter.pace(value)
    ChartKind.CADENCE -> formatter.cadence(value.roundToInt())
    ChartKind.SPEED -> formatter.speed(value / 3.6)
}

/**
 * One curve of the session over time. Tapping or dragging picks a moment, which every chart
 * and the map then show; the picked value is read out in the header.
 */
@Composable
fun SessionChart(
    series: ChartSeries,
    durationSeconds: Int,
    selectedOffset: Int?,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val formatter = LocalFormatter.current
    val color = chartColor(series.kind)
    val title = chartTitle(series.kind)
    val selected = selectedOffset?.let { series.valueAt(it) }
    Card(
        modifier.fillMaxWidth().testTag("chart-${series.kind.name}"),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (selected != null) {
                    QuantityText(formatChartValue(series.kind, selected.value, formatter), style = MaterialTheme.typography.titleSmall, color = color)
                    Text(
                        "  " + formatter.duration(selected.offsetSeconds.toLong()).number,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    val best = if (series.invertedAxis) series.min else series.max
                    Text(
                        stringResource(R.string.chart_avg, formatChartValue(series.kind, series.average, formatter).toString()) + "  ·  " +
                            stringResource(
                                if (series.invertedAxis) R.string.chart_best else R.string.chart_max,
                                formatChartValue(series.kind, best, formatter).toString(),
                            ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            ChartCanvas(series, durationSeconds, selectedOffset, color, onSelect, title)
        }
    }
}

@Composable
private fun ChartCanvas(
    series: ChartSeries,
    durationSeconds: Int,
    selectedOffset: Int?,
    color: Color,
    onSelect: (Int) -> Unit,
    title: String,
) {
    val formatter = LocalFormatter.current
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val surface = MaterialTheme.colorScheme.surfaceContainerLowest
    val onSelectState = rememberUpdatedState(onSelect)
    val duration = durationSeconds.coerceAtLeast(1)

    // Y range with a little headroom, so the line never touches the edges. A nearly flat curve
    // gets a minimum range around its middle, so tiny steps do not fill the whole plot.
    val span = (series.max - series.min).coerceAtLeast(if (series.kind == ChartKind.SPEED) 1.0 else 5.0)
    val middle = (series.min + series.max) / 2
    val low = middle - span * 0.62
    val high = middle + span * 0.62
    val leftGutter = 44.dp
    val bottomGutter = 18.dp

    val summary = "$title: ${formatChartValue(series.kind, series.min, formatter)} – ${formatChartValue(series.kind, series.max, formatter)}"
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(150.dp)
            .semantics { contentDescription = summary }
            .pointerInput(duration) {
                val left = leftGutter.toPx()
                fun offsetAt(x: Float) = (((x - left) / (size.width - left)) * duration).roundToInt().coerceIn(0, duration)
                detectTapGestures { onSelectState.value(offsetAt(it.x)) }
            }
            .pointerInput(duration) {
                val left = leftGutter.toPx()
                fun offsetAt(x: Float) = (((x - left) / (size.width - left)) * duration).roundToInt().coerceIn(0, duration)
                detectHorizontalDragGestures(onDragStart = { onSelectState.value(offsetAt(it.x)) }) { change, _ ->
                    change.consume()
                    onSelectState.value(offsetAt(change.position.x))
                }
            },
    ) {
        val left = leftGutter.toPx()
        val plotW = size.width - left
        val plotH = size.height - bottomGutter.toPx()
        fun x(offset: Int) = left + plotW * offset / duration
        fun y(value: Double): Float {
            val t = ((value - low) / (high - low)).toFloat()
            return if (series.invertedAxis) plotH * t else plotH * (1 - t)
        }

        // Grid and axis labels: lowest, highest and middle value, each label only once.
        val ticks = listOf(series.min, series.max, middle)
            .map { it to formatChartValue(series.kind, it, formatter).number }
            .distinctBy { it.second }
        ticks.forEach { (v, text) ->
            val yy = y(v)
            drawLine(gridColor, Offset(left, yy), Offset(size.width, yy), 1f)
            val layout = measurer.measure(text, labelStyle)
            drawText(layout, topLeft = Offset(left - layout.size.width - 6.dp.toPx(), yy - layout.size.height / 2))
        }
        listOf(0, duration / 2, duration).forEachIndexed { i, off ->
            val layout = measurer.measure(formatter.duration(off.toLong()).number, labelStyle)
            val tx = when (i) {
                0 -> x(off)
                2 -> x(off) - layout.size.width
                else -> x(off) - layout.size.width / 2
            }
            drawText(layout, topLeft = Offset(tx, plotH + 3.dp.toPx()))
        }

        // The curve, broken at gaps, with a soft fill underneath.
        val stroke = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val fill = Brush.verticalGradient(listOf(color.copy(alpha = 0.28f), color.copy(alpha = 0.02f)), 0f, plotH)
        series.segments().forEach { segment ->
            val line = Path()
            segment.forEachIndexed { i, p -> if (i == 0) line.moveTo(x(p.offsetSeconds), y(p.value)) else line.lineTo(x(p.offsetSeconds), y(p.value)) }
            val area = Path().apply {
                addPath(line)
                lineTo(x(segment.last().offsetSeconds), plotH)
                lineTo(x(segment.first().offsetSeconds), plotH)
                close()
            }
            drawPath(area, fill)
            drawPath(line, color, style = stroke)
        }

        // Average line.
        val avgY = y(series.average)
        drawLine(
            color.copy(alpha = 0.7f),
            Offset(left, avgY),
            Offset(size.width, avgY),
            1.5.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx())),
        )

        // The picked moment.
        if (selectedOffset != null) {
            val sx = x(selectedOffset.coerceIn(0, duration))
            drawLine(color.copy(alpha = 0.8f), Offset(sx, 0f), Offset(sx, plotH), 1.5.dp.toPx())
            series.valueAt(selectedOffset)?.let { p ->
                val c = Offset(x(p.offsetSeconds), y(p.value))
                drawCircle(surface, 6.dp.toPx(), c)
                drawCircle(color, 4.dp.toPx(), c)
            }
        }
    }
}
