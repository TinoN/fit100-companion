package app.fit100companion.ui.sleep

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fit100companion.R
import app.fit100companion.insights.MetricFormatter
import app.fit100companion.insights.SleepWeek
import app.fit100companion.model.SleepStageKind
import app.fit100companion.model.SleepSummary
import app.fit100companion.ui.components.AppIcons
import app.fit100companion.ui.components.EmptyState
import app.fit100companion.ui.components.EmptyStateIcon
import app.fit100companion.ui.components.LoadingState
import app.fit100companion.ui.components.LocalFormatter
import app.fit100companion.ui.components.QuantityText
import app.fit100companion.ui.components.formatMinuteOfDay
import app.fit100companion.ui.components.uiDatePattern
import app.fit100companion.ui.components.uiLocale
import app.fit100companion.ui.home.HomeCard
import app.fit100companion.ui.theme.AppTheme
import java.time.LocalDate
import java.time.format.TextStyle as DayTextStyle

@Composable
fun SleepScreen(viewModel: SleepViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    SleepContent(state, onBack, viewModel::showPrevious, viewModel::showNext, viewModel::show)
}

/**
 * One night and its week: the night that ended on the morning shown, with when it began and
 * ended and its stages through the night; then the seven nights up to it and their average.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SleepContent(
    state: SleepUiState?,
    onBack: () -> Unit = {},
    onPrevious: () -> Unit = {},
    onNext: () -> Unit = {},
    onShow: (LocalDate) -> Unit = {},
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.sleep_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(AppIcons.Back, contentDescription = stringResource(R.string.action_back)) }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        if (state == null) {
            LoadingState(Modifier.padding(padding))
            return@Scaffold
        }
        val formatter = LocalFormatter.current
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).testTag("sleep"),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item { NightHeader(state, onPrevious, onNext) }
            val night = state.week.night
            if (night == null) {
                item {
                    EmptyState(
                        stringResource(R.string.sleep_none_title),
                        stringResource(R.string.sleep_none_body),
                        image = { EmptyStateIcon(AppIcons.Moon) },
                        modifier = Modifier.testTag("sleep-none"),
                    )
                }
            } else {
                item { NightCard(night, formatter) }
                item { StagesCard(night, formatter) }
            }
            item { WeekCard(state.week, formatter, onShow) }
        }
    }
}

/** The morning shown, between the arrows that move a night back and forward. */
@Composable
private fun NightHeader(state: SleepUiState, onPrevious: () -> Unit, onNext: () -> Unit) {
    val date = state.date
    val pattern = if (date.year == state.today.year) "EEEE, d MMMM" else "EEEE, d MMMM yyyy"
    Row(Modifier.testTag("sleep-header"), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onPrevious, enabled = state.canShowPrevious, modifier = Modifier.testTag("sleep-previous")) {
            Icon(AppIcons.ChevronLeft, contentDescription = stringResource(R.string.sleep_previous))
        }
        Column(
            Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                stringResource(if (date == state.today) R.string.sleep_last_night else R.string.sleep_night),
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                stringResource(R.string.sleep_night_to, uiDatePattern(pattern).format(date)),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("sleep-date"),
            )
        }
        IconButton(onClick = onNext, enabled = state.canShowNext, modifier = Modifier.testTag("sleep-next")) {
            Icon(AppIcons.ChevronRight, contentDescription = stringResource(R.string.sleep_next))
        }
    }
}

/** Time asleep, and when the night began and ended. */
@Composable
private fun NightCard(night: SleepSummary, formatter: MetricFormatter) {
    HomeCard(Modifier.testTag("sleep-night")) {
        Text(stringResource(R.string.sleep_asleep), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        QuantityText(formatter.hoursMinutes(night.asleepMinutes * 60L), style = MaterialTheme.typography.displaySmall)
        Spacer(Modifier.height(4.dp))
        Text(
            stringResource(R.string.health_sleep_window, formatMinuteOfDay(night.fallAsleepMinuteOfDay), formatMinuteOfDay(night.wakeUpMinuteOfDay)),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("sleep-window"),
        )
        if (night.awakeMinutes > 0) {
            Text(
                stringResource(R.string.sleep_awake_during, formatter.hoursMinutes(night.awakeMinutes * 60L).toString()),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val facts = listOfNotNull(
            night.score?.let { stringResource(R.string.sleep_score, it) to "sleep-score" },
            night.averageHeartRate?.let { stringResource(R.string.sleep_average_heart_rate, formatter.heartRate(it).toString()) to "sleep-heart-rate" },
            night.wakeCount?.let { pluralStringResource(R.plurals.sleep_wake_count, it, it) to "sleep-wake-count" },
        )
        if (facts.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            facts.forEach { (text, tag) ->
                Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag(tag))
            }
        }
    }
}

/** The order of the stages, deepest last, and the color of each as the dashboard draws them. */
private val STAGES = listOf(SleepStageKind.AWAKE, SleepStageKind.REM, SleepStageKind.LIGHT, SleepStageKind.DEEP)

@Composable
private fun stageColor(kind: SleepStageKind): Color = when (kind) {
    SleepStageKind.DEEP -> AppTheme.data.sleepStages[0]
    SleepStageKind.LIGHT -> AppTheme.data.sleepStages[1]
    SleepStageKind.REM -> AppTheme.data.sleepStages[2]
    SleepStageKind.AWAKE -> AppTheme.data.sleepStages[3]
    SleepStageKind.OTHER -> MaterialTheme.colorScheme.outline
}

@Composable
private fun stageName(kind: SleepStageKind): String = stringResource(
    when (kind) {
        SleepStageKind.DEEP -> R.string.sleep_deep
        SleepStageKind.LIGHT -> R.string.sleep_light
        SleepStageKind.REM -> R.string.sleep_rem
        SleepStageKind.AWAKE -> R.string.sleep_awake
        SleepStageKind.OTHER -> R.string.sleep_other
    },
)

/** The head's minutes of a stage; the watch counts none as "other". */
private fun SleepSummary.minutesIn(kind: SleepStageKind): Int = when (kind) {
    SleepStageKind.DEEP -> deepMinutes
    SleepStageKind.LIGHT -> lightMinutes
    SleepStageKind.REM -> remMinutes
    SleepStageKind.AWAKE -> awakeMinutes
    SleepStageKind.OTHER -> 0
}

/**
 * The stages through the night, one row per stage from awake down to deep, as the watch recorded
 * them; a night kept without its stages shows their shares as one bar. Below, each stage's time.
 */
@Composable
private fun StagesCard(night: SleepSummary, formatter: MetricFormatter) {
    val colors = STAGES.associateWith { stageColor(it) }
    val names = STAGES.associateWith { stageName(it) }
    val description = STAGES.joinToString { "${names.getValue(it)} ${formatter.hoursMinutes(night.minutesIn(it) * 60L)}" }
    HomeCard(Modifier.testTag("sleep-stages")) {
        Text(stringResource(R.string.sleep_stages_title), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(12.dp))
        if (night.stages.isNotEmpty()) {
            val track = MaterialTheme.colorScheme.surfaceContainerHighest
            Canvas(Modifier.fillMaxWidth().height(120.dp).semantics { contentDescription = description }.testTag("sleep-hypnogram")) {
                val total = night.stages.sumOf { it.minutes }.toFloat().coerceAtLeast(1f)
                val row = size.height / STAGES.size
                val bar = row * 0.62f
                STAGES.forEachIndexed { level, _ ->
                    drawRect(track, Offset(0f, level * row + row / 2 - 0.5f), Size(size.width, 1f))
                }
                var minute = 0
                for (stage in night.stages) {
                    // A stage the watch gave no known code for keeps its time on the axis, drawn as a gap.
                    val level = STAGES.indexOf(stage.kind)
                    if (level < 0) {
                        minute += stage.minutes
                        continue
                    }
                    val x = size.width * minute / total
                    val w = (size.width * stage.minutes / total).coerceAtLeast(1f)
                    drawRoundRect(
                        colors.getValue(stage.kind),
                        topLeft = Offset(x, level * row + (row - bar) / 2),
                        size = Size(w, bar),
                        cornerRadius = CornerRadius(bar / 4),
                    )
                    minute += stage.minutes
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                Text(formatMinuteOfDay(night.fallAsleepMinuteOfDay), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                Text(formatMinuteOfDay(night.wakeUpMinuteOfDay), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            val shares = STAGES.reversed()
            Canvas(Modifier.fillMaxWidth().height(14.dp).clip(RoundedCornerShape(7.dp)).semantics { contentDescription = description }) {
                val total = shares.sumOf { night.minutesIn(it) }.toFloat().coerceAtLeast(1f)
                var x = 0f
                for (kind in shares) {
                    val w = size.width * night.minutesIn(kind) / total
                    drawRect(colors.getValue(kind), Offset(x, 0f), Size(w, size.height))
                    x += w
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            STAGES.reversed().forEach { kind ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.semantics(mergeDescendants = true) {}.testTag("sleep-stage-${kind.name.lowercase()}"),
                ) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(colors.getValue(kind)))
                    Spacer(Modifier.width(10.dp))
                    Text(names.getValue(kind), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    QuantityText(formatter.hoursMinutes(night.minutesIn(kind) * 60L), style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

/** The seven nights up to the morning shown, with their average; tapping one shows it. */
@Composable
private fun WeekCard(week: SleepWeek, formatter: MetricFormatter, onShow: (LocalDate) -> Unit) {
    val color = AppTheme.data.sleep
    val muted = color.copy(alpha = 0.4f)
    val highlight = color.copy(alpha = 0.14f)
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val averageColor = MaterialTheme.colorScheme.onSurfaceVariant
    val locale = LocalConfiguration.current.locales[0]
    HomeCard(Modifier.testTag("sleep-week")) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(stringResource(R.string.sleep_week_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Text(
                week.averageAsleepMinutes?.let { stringResource(R.string.sleep_week_average, formatter.hoursMinutes(it * 60L).toString()) }
                    ?: stringResource(R.string.sleep_week_none),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("sleep-week-average"),
            )
        }
        Spacer(Modifier.height(8.dp))
        val longest = week.longestMinutes.toFloat()
        Box(Modifier.fillMaxWidth().height(120.dp)) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                week.week.forEach { day ->
                    val selected = day.date == week.date
                    val minutes = day.night?.asleepMinutes ?: 0
                    Column(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (selected) highlight else Color.Transparent)
                            .selectable(selected = selected, role = Role.Tab) { onShow(day.date) }
                            .semantics { contentDescription = "${day.date}: ${formatter.hoursMinutes(minutes * 60L)}" }
                            .testTag("sleep-week-day-${day.date}")
                            .padding(vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Canvas(Modifier.weight(1f).width(18.dp)) {
                            val r = CornerRadius(size.width / 2)
                            drawRoundRect(track, cornerRadius = r)
                            val h = size.height * (minutes / longest).coerceIn(0f, 1f)
                            if (h > 0f) drawRoundRect(if (selected) color else muted, topLeft = Offset(0f, size.height - h), size = Size(size.width, h), cornerRadius = r)
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            day.date.dayOfWeek.getDisplayName(DayTextStyle.NARROW, uiLocale()),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (selected) FontWeight.Bold else null,
                            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
            // The week's average across the bars, where the bars stand (above the day letters).
            week.averageAsleepMinutes?.let { average ->
                Canvas(Modifier.fillMaxWidth().fillMaxHeight().padding(top = 6.dp, bottom = 6.dp + 22.dp)) {
                    val y = size.height * (1f - (average / longest).coerceIn(0f, 1f))
                    drawLine(averageColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f)))
                }
            }
        }
    }
}
