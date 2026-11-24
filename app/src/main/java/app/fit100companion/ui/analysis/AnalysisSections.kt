package app.fit100companion.ui.analysis

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.fit100companion.R
import app.fit100companion.export.ExportFormat
import app.fit100companion.insights.HeartRateZone
import app.fit100companion.insights.SplitRow
import app.fit100companion.insights.TrainingEffect
import app.fit100companion.insights.TrainingEffectLevel
import app.fit100companion.insights.ZoneShare
import app.fit100companion.model.SwimLap
import app.fit100companion.ui.components.AppIcons
import app.fit100companion.ui.components.LocalFormatter
import app.fit100companion.ui.theme.AppTheme

/**
 * The watch's km splits, or the laps an imported file recorded ([laps]): pace with a bar, time and
 * average heart rate per kilometre or lap.
 */
@Composable
fun SplitsCard(splits: List<SplitRow>, laps: Boolean, selected: Int?, hasMap: Boolean, onToggle: (Int) -> Unit) {
    val unit = stringResource(if (laps) R.string.splits_lap else R.string.splits_km)
    val formatter = LocalFormatter.current
    val accent = AppTheme.data.pace
    val highlight = AppTheme.data.trackHighlight
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    // Paces of a session differ by a few percent; stretch the bars so the differences show.
    val slowest = splits.minOf { it.relativeSpeed }
    fun barLength(relative: Double): Float =
        if (slowest >= 1.0) 1f else (0.25 + 0.75 * (relative - slowest) / (1.0 - slowest)).toFloat()
    AnalysisCard(Modifier.testTag("splits")) {
        Text(stringResource(if (laps) R.string.laps_title else R.string.splits_title), style = MaterialTheme.typography.titleSmall)
        if (hasMap) {
            Text(stringResource(if (laps) R.string.laps_hint else R.string.splits_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(10.dp))
        val header = MaterialTheme.typography.labelMedium
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
            Text(unit, style = header, color = muted, modifier = Modifier.width(44.dp))
            Text(stringResource(R.string.splits_pace), style = header, color = muted, modifier = Modifier.weight(1f))
            Text(stringResource(R.string.splits_time), style = header, color = muted, modifier = Modifier.width(64.dp), textAlign = TextAlign.End)
            Text(stringResource(R.string.splits_hr), style = header, color = muted, modifier = Modifier.width(60.dp), textAlign = TextAlign.End)
        }
        Spacer(Modifier.height(4.dp))
        splits.forEach { split ->
            val isSelected = split.number == selected
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (isSelected) highlight.copy(alpha = 0.14f) else androidx.compose.ui.graphics.Color.Transparent)
                    .clickable(enabled = hasMap, role = Role.Button) { onToggle(split.number) }
                    .padding(horizontal = 8.dp, vertical = 8.dp)
                    .testTag("split-${split.number}"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val km = if (split.isPartial) formatter.distance(split.distanceMeters).number else split.number.toString()
                Text(km, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(44.dp))
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        formatter.pace(split.paceSecondsPerKm).number,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (split.isFastest) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.width(44.dp),
                    )
                    Canvas(Modifier.weight(1f).height(8.dp).padding(end = 8.dp)) {
                        val r = androidx.compose.ui.geometry.CornerRadius(size.height / 2)
                        drawRoundRect(track, cornerRadius = r)
                        drawRoundRect(
                            if (isSelected) highlight else accent.copy(alpha = if (split.isPartial) 0.45f else 1f),
                            size = Size(size.width * barLength(split.relativeSpeed), size.height),
                            cornerRadius = r,
                        )
                    }
                }
                Text(
                    formatter.duration(split.durationSeconds.toLong()).number,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.width(64.dp),
                    textAlign = TextAlign.End,
                )
                Text(
                    split.avgHeartRateBpm?.toString() ?: "--",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.width(60.dp),
                    textAlign = TextAlign.End,
                )
            }
        }
        splits.firstOrNull { it.isFastest }?.let {
            Spacer(Modifier.height(6.dp))
            Text(
                "${stringResource(R.string.splits_fastest)}: $unit ${it.number} · ${formatter.pace(it.paceSecondsPerKm)}",
                style = MaterialTheme.typography.labelMedium,
                color = accent,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
        }
    }
}

/** The laps of a pool swim as the watch recorded them: distance, time, strokes and SWOLF of each. */
@Composable
fun SwimLapsCard(laps: List<SwimLap>) {
    val formatter = LocalFormatter.current
    val header = MaterialTheme.typography.labelMedium
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    AnalysisCard(Modifier.testTag("swim-laps")) {
        Text(stringResource(R.string.laps_title), style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
            Text(stringResource(R.string.splits_lap), style = header, color = muted, modifier = Modifier.width(44.dp))
            Text(stringResource(R.string.swim_laps_distance), style = header, color = muted, modifier = Modifier.weight(1f))
            Text(stringResource(R.string.splits_time), style = header, color = muted, modifier = Modifier.width(64.dp), textAlign = TextAlign.End)
            Text(stringResource(R.string.metric_swim_strokes), style = header, color = muted, modifier = Modifier.width(64.dp), textAlign = TextAlign.End)
            Text(stringResource(R.string.swim_laps_swolf), style = header, color = muted, modifier = Modifier.width(56.dp), textAlign = TextAlign.End)
        }
        Spacer(Modifier.height(4.dp))
        laps.forEachIndexed { i, lap ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp).testTag("swim-lap-${i + 1}")) {
                val body = MaterialTheme.typography.bodyMedium
                Text((i + 1).toString(), style = body, modifier = Modifier.width(44.dp))
                Text("${lap.distanceMeters} m", style = body, modifier = Modifier.weight(1f))
                Text(formatter.duration(lap.durationSeconds.toLong()).number, style = body, modifier = Modifier.width(64.dp), textAlign = TextAlign.End)
                Text(lap.strokes.toString(), style = body, modifier = Modifier.width(64.dp), textAlign = TextAlign.End)
                Text(lap.swolf.toString(), style = body, modifier = Modifier.width(56.dp), textAlign = TextAlign.End)
            }
        }
    }
}

@Composable
fun zoneLabel(zone: HeartRateZone): String = stringResource(
    when (zone) {
        HeartRateZone.WARM_UP -> R.string.zone_warm_up
        HeartRateZone.FAT_BURN -> R.string.zone_fat_burn
        HeartRateZone.AEROBIC -> R.string.zone_aerobic
        HeartRateZone.ANAEROBIC -> R.string.zone_anaerobic
        HeartRateZone.MAXIMUM -> R.string.zone_maximum
    },
)

/** Time in each of the watch's five heart-rate zones, highest zone on top. */
@Composable
fun ZonesCard(zones: List<ZoneShare>) {
    val formatter = LocalFormatter.current
    val colors = AppTheme.data.zones
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val maxFraction = zones.maxOf { it.fraction }.coerceAtLeast(0.01)
    AnalysisCard(Modifier.testTag("zones")) {
        Text(stringResource(R.string.zones_title), style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(12.dp))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            zones.reversed().forEach { share ->
                val color = colors[share.zone.ordinal]
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(Modifier.size(28.dp), shape = RoundedCornerShape(8.dp), color = color) {
                        Box(contentAlignment = Alignment.Center) {
                            Text("${share.zone.ordinal + 1}", style = MaterialTheme.typography.labelMedium, color = androidx.compose.ui.graphics.Color.White)
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row {
                            Text(zoneLabel(share.zone), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                            Text(
                                "${formatter.duration(share.seconds).number}  ·  ${share.percent} %",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Canvas(Modifier.fillMaxWidth().height(8.dp)) {
                            val r = androidx.compose.ui.geometry.CornerRadius(size.height / 2)
                            drawRoundRect(track, cornerRadius = r)
                            val w = size.width * (share.fraction / maxFraction).toFloat()
                            if (w > 0f) drawRoundRect(color, size = Size(w.coerceAtLeast(size.height), size.height), cornerRadius = r)
                        }
                    }
                }
            }
        }
    }
}

/** The watch's training effect on a half-circle gauge from 0 to 5. */
@Composable
fun TrainingEffectCard(effect: TrainingEffect) {
    val formatter = LocalFormatter.current
    val colors = AppTheme.data.zones
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val color = colors[(effect.value.toInt()).coerceIn(0, colors.lastIndex)]
    val (title, body) = when (effect.level) {
        TrainingEffectLevel.NONE -> R.string.effect_none to R.string.effect_none_body
        TrainingEffectLevel.MINOR -> R.string.effect_minor to R.string.effect_minor_body
        TrainingEffectLevel.MAINTAINING -> R.string.effect_maintaining to R.string.effect_maintaining_body
        TrainingEffectLevel.IMPROVING -> R.string.effect_improving to R.string.effect_improving_body
        TrainingEffectLevel.HIGHLY_IMPROVING -> R.string.effect_highly_improving to R.string.effect_highly_improving_body
        TrainingEffectLevel.OVERREACHING -> R.string.effect_overreaching to R.string.effect_overreaching_body
    }
    AnalysisCard(Modifier.testTag("effect")) {
        Text(stringResource(R.string.effect_title), style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(width = 120.dp, height = 70.dp), contentAlignment = Alignment.BottomCenter) {
                Canvas(Modifier.size(width = 120.dp, height = 70.dp)) {
                    val stroke = 12.dp.toPx()
                    val d = size.width - stroke
                    val topLeft = Offset(stroke / 2, stroke / 2)
                    drawArc(track, 180f, 180f, false, topLeft, Size(d, d), style = Stroke(stroke, cap = StrokeCap.Round))
                    drawArc(color, 180f, (180f * (effect.value / 5.0).toFloat()).coerceIn(2f, 180f), false, topLeft, Size(d, d), style = Stroke(stroke, cap = StrokeCap.Round))
                }
                Text(formatter.oneDecimal(effect.value), style = MaterialTheme.typography.headlineSmall)
            }
            Spacer(Modifier.width(16.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(title), style = MaterialTheme.typography.titleMedium, color = color)
                Text(stringResource(body), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.effect_scale), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Lets the user pick an export format; FIT, the most complete, comes first. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportSheet(formats: List<ExportFormat>, onPick: (ExportFormat) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, modifier = Modifier.testTag("export-sheet")) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
            Column(Modifier.padding(horizontal = 24.dp)) {
                Text(stringResource(R.string.export_title), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.export_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(8.dp))
            formats.forEach { format ->
                val (title, body) = when (format) {
                    ExportFormat.FIT -> R.string.export_fit to R.string.export_fit_body
                    ExportFormat.TCX -> R.string.export_tcx to R.string.export_tcx_body
                    ExportFormat.GPX -> R.string.export_gpx to R.string.export_gpx_body
                    ExportFormat.JSON_ARCHIVE -> R.string.export_json to R.string.export_json_body
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button) { onPick(format) }
                        .padding(horizontal = 24.dp, vertical = 12.dp)
                        .testTag("export-${format.name}"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(Modifier.size(44.dp), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(".${format.extension}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                    }
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
                            if (format == ExportFormat.FIT) {
                                Spacer(Modifier.width(8.dp))
                                Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                                    Text(
                                        stringResource(R.string.export_recommended),
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }
                        Text(stringResource(body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    androidx.compose.material3.Icon(AppIcons.Share, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
