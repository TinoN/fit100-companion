package app.fit100companion.ui.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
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
import app.fit100companion.insights.GoalKind
import app.fit100companion.insights.GoalProgress
import app.fit100companion.insights.HeartRateCard
import app.fit100companion.insights.MetricFormatter
import app.fit100companion.insights.Quantity
import app.fit100companion.insights.SleepCard
import app.fit100companion.insights.Spo2Card
import app.fit100companion.insights.StressCard
import app.fit100companion.model.TimedReading
import app.fit100companion.ui.components.ActivityTileCard
import app.fit100companion.ui.components.AppIcons
import app.fit100companion.ui.components.EmptyState
import app.fit100companion.ui.components.EmptyStateIcon
import app.fit100companion.ui.components.LoadingState
import app.fit100companion.ui.components.LocalFormatter
import app.fit100companion.ui.components.QuantityText
import app.fit100companion.ui.components.SampleDataBanner
import app.fit100companion.ui.components.SectionHeader
import app.fit100companion.ui.components.formatMinuteOfDay
import app.fit100companion.ui.components.fullBleed
import app.fit100companion.ui.theme.AppTheme
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle as DayTextStyle

@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    onOpenSession: (String) -> Unit,
    onSeeAll: () -> Unit,
    onOpenSettings: () -> Unit,
    syncBar: (@Composable () -> Unit)? = null,
    onOpenCalendar: () -> Unit = {},
    onEditGoals: () -> Unit = {},
    /** Opens the live heart rate; null while no watch is paired. */
    onOpenLiveHeartRate: (() -> Unit)? = null,
    /** Opens the Sleep screen on the night that ended on the given day. */
    onOpenSleep: (LocalDate) -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    state?.let {
        HomeContent(
            it, onOpenSession, onSeeAll, onOpenSettings, syncBar,
            onShowWatchData = viewModel::showWatchData,
            onOpenCalendar = onOpenCalendar,
            onEditGoals = onEditGoals,
            onPreviousDay = viewModel::showPreviousDay,
            onNextDay = viewModel::showNextDay,
            onShowDay = viewModel::showDay,
            onShowToday = viewModel::showToday,
            onOpenLiveHeartRate = onOpenLiveHeartRate,
            onOpenSleep = onOpenSleep,
        )
    } ?: LoadingState(Modifier.windowInsetsPadding(WindowInsets.statusBars).padding(top = 64.dp))
}

@Composable
fun HomeContent(
    state: HomeUiState,
    onOpenSession: (String) -> Unit,
    onSeeAll: () -> Unit,
    onOpenSettings: () -> Unit,
    /** The watch's sync bar, shown at the top once a watch is paired. */
    syncBar: (@Composable () -> Unit)? = null,
    onShowWatchData: () -> Unit = {},
    onOpenCalendar: () -> Unit = {},
    onEditGoals: () -> Unit = {},
    onPreviousDay: () -> Unit = {},
    onNextDay: () -> Unit = {},
    onShowDay: (LocalDate) -> Unit = {},
    onShowToday: () -> Unit = {},
    /** Opens the live heart rate; null while no watch is paired. */
    onOpenLiveHeartRate: (() -> Unit)? = null,
    /** Opens the Sleep screen on the night that ended on the given day. */
    onOpenSleep: (LocalDate) -> Unit = {},
) {
    val dashboard = state.dashboard
    val formatter = LocalFormatter.current
    val isToday = state.day == state.today
    LazyColumn(
        modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars).testTag("home"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item { DayHeader(state, onPreviousDay, onNextDay, onShowToday, onOpenCalendar) }
        if (syncBar != null) item { syncBar() }
        if (state.isSample) item { SampleDataBanner(onClick = onOpenSettings, hiddenWorkouts = state.hiddenWatchSessions, onShowWatchData = onShowWatchData) }
        if (state.isEmpty) {
            item { EmptyHome(paired = syncBar != null, onOpenSettings = onOpenSettings) }
            return@LazyColumn
        }
        item { GoalsCard(dashboard.goals, formatter, onEditGoals) }
        item { WeekCard(state, dashboard.goals.first { it.kind == GoalKind.STEPS }.target, formatter, onShowDay) }
        if (dashboard.recent.isNotEmpty()) {
            item { SectionHeader(stringResource(R.string.home_recent_title), action = stringResource(R.string.home_recent_all), onAction = onSeeAll) }
            item {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    modifier = Modifier.fullBleed(16.dp),
                ) {
                    items(dashboard.recent, key = { it.id }) { session ->
                        ActivityTileCard(session, state.today, onClick = { onOpenSession(session.id) })
                    }
                }
            }
        }
        // The sleep tile is always there: without a night it says how one gets there.
        val healthCards = listOfNotNull<@Composable (Modifier) -> Unit>(
            dashboard.heartRate?.let { hr -> { m -> HeartRateTile(hr, isToday, formatter, m) } },
            { m -> SleepTile(dashboard.sleep, state.day, formatter, m, onClick = { onOpenSleep(state.day) }) },
            dashboard.stress?.let { s -> { m -> StressTile(s, isToday, m) } },
            dashboard.spo2?.let { s -> { m -> Spo2Tile(s, m) } },
        )
        if (healthCards.isNotEmpty()) {
            item {
                SectionHeader(
                    stringResource(R.string.home_health_title),
                    action = onOpenLiveHeartRate?.let { stringResource(R.string.live_hr_title) },
                    onAction = { onOpenLiveHeartRate?.invoke() },
                )
            }
            healthCards.chunked(2).forEach { pair ->
                item {
                    Row(Modifier.fillMaxWidth().height(IntrinsicTileHeight), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        pair.forEach { tile -> tile(Modifier.weight(1f).fillMaxHeight()) }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
        dashboard.vo2Max?.let { trend -> item { Vo2MaxCard(trend) } }
    }
}

private val IntrinsicTileHeight = 176.dp

/**
 * The day shown, with the arrows that move a day back and forward around it. The arrows stay in
 * place whatever the day is called, so the user can tap through days without chasing them.
 * Tapping the day's name on an earlier day comes back to today.
 */
@Composable
private fun DayHeader(
    state: HomeUiState,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToday: () -> Unit,
    onOpenCalendar: () -> Unit,
) {
    val (title, subtitle) = dayLabel(state.day, state.today)
    val backToToday = stringResource(R.string.home_day_back_to_today)
    Row(Modifier.padding(top = 12.dp).testTag("day-header"), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onPrevious, enabled = state.canShowPrevious, modifier = Modifier.testTag("day-previous")) {
            Icon(AppIcons.ChevronLeft, contentDescription = stringResource(R.string.home_day_previous))
        }
        Column(
            Modifier
                .weight(1f)
                .clip(RoundedCornerShape(16.dp))
                .clickable(enabled = state.day != state.today, onClickLabel = backToToday, onClick = onToday)
                .padding(vertical = 2.dp)
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
                .testTag("day-label"),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(title, style = MaterialTheme.typography.headlineLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        IconButton(onClick = onNext, enabled = state.canShowNext, modifier = Modifier.testTag("day-next")) {
            Icon(AppIcons.ChevronRight, contentDescription = stringResource(R.string.home_day_next))
        }
        Spacer(Modifier.width(4.dp))
        FilledTonalIconButton(onClick = onOpenCalendar, modifier = Modifier.testTag("open-calendar")) {
            Icon(AppIcons.Calendar, contentDescription = stringResource(R.string.calendar_title))
        }
    }
}

/**
 * What the header calls [day]: "Today" or "Yesterday" over the full date, otherwise the weekday
 * over the date, with the year only when it is not this year's.
 */
@Composable
private fun dayLabel(day: LocalDate, today: LocalDate): Pair<String, String> {
    val date = DateTimeFormatter.ofPattern(if (day.year == today.year) "d MMMM" else "d MMMM yyyy").format(day)
    val weekday = DateTimeFormatter.ofPattern("EEEE").format(day)
    return when (day) {
        today -> stringResource(R.string.home_today) to "$weekday, $date"
        today.minusDays(1) -> stringResource(R.string.home_yesterday) to "$weekday, $date"
        else -> weekday to date
    }
}

/** Nothing synced yet: what will appear here, and, before pairing, the way to Profile. */
@Composable
private fun EmptyHome(paired: Boolean, onOpenSettings: () -> Unit) {
    EmptyState(
        stringResource(R.string.home_empty_title),
        stringResource(if (paired) R.string.home_empty_body_paired else R.string.home_empty_body),
        image = { EmptyStateIcon(AppIcons.Watch) },
        modifier = Modifier.testTag("home-empty"),
        action = if (paired) null else stringResource(R.string.home_empty_action),
        onAction = onOpenSettings,
    )
}

@Composable
internal fun goalColor(kind: GoalKind): Color = when (kind) {
    GoalKind.STEPS -> AppTheme.data.steps
    GoalKind.CALORIES -> AppTheme.data.calories
    GoalKind.DISTANCE -> AppTheme.data.distance
    GoalKind.ACTIVE_TIME -> AppTheme.data.activeTime
    GoalKind.SLEEP -> AppTheme.data.sleep
}

@Composable
internal fun goalLabel(kind: GoalKind): String = stringResource(
    when (kind) {
        GoalKind.STEPS -> R.string.goal_steps
        GoalKind.CALORIES -> R.string.goal_calories
        GoalKind.DISTANCE -> R.string.goal_distance
        GoalKind.ACTIVE_TIME -> R.string.goal_active_time
        GoalKind.SLEEP -> R.string.goal_sleep
    },
)

internal fun goalQuantity(kind: GoalKind, value: Long, formatter: MetricFormatter): Quantity = when (kind) {
    GoalKind.STEPS -> Quantity(formatter.count(value))
    GoalKind.CALORIES -> Quantity(formatter.count(value), "kcal")
    GoalKind.DISTANCE -> formatter.distance(value)
    GoalKind.ACTIVE_TIME, GoalKind.SLEEP -> formatter.hoursMinutes(value * 60)
}

/** Today's progress: three rings for steps, calories and active time, bars for distance and sleep. */
@Composable
private fun GoalsCard(goals: List<GoalProgress>, formatter: MetricFormatter, onEdit: () -> Unit) {
    val ringKinds = listOf(GoalKind.STEPS, GoalKind.CALORIES, GoalKind.ACTIVE_TIME)
    val rings = ringKinds.map { kind -> goals.first { it.kind == kind } }
    val bars = goals.filter { it.kind !in ringKinds }
    HomeCard(Modifier.testTag("goals")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.home_goals_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = onEdit, modifier = Modifier.height(32.dp).testTag("edit-goals"), contentPadding = PaddingValues(horizontal = 10.dp)) {
                Text(stringResource(R.string.home_goals_edit))
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            GoalRings(rings.map { it.fraction to goalColor(it.kind) }, Modifier.size(136.dp))
            Spacer(Modifier.width(20.dp))
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                rings.forEach { GoalLegend(it, formatter) }
            }
        }
        Spacer(Modifier.height(16.dp))
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            bars.forEach { GoalBar(it, formatter) }
        }
    }
}

@Composable
private fun GoalLegend(goal: GoalProgress, formatter: MetricFormatter) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(goalColor(goal.kind)))
        Spacer(Modifier.width(10.dp))
        Column {
            Text(goalLabel(goal.kind), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            // On a narrow phone the target moves under the value as a whole instead of breaking up.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.Bottom) {
                QuantityText(goalQuantity(goal.kind, goal.current, formatter), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.goal_of, goalQuantity(goal.kind, goal.target, formatter).toString()),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.padding(bottom = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun GoalBar(goal: GoalProgress, formatter: MetricFormatter) {
    val color = goalColor(goal.kind)
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(goalLabel(goal.kind), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            QuantityText(goalQuantity(goal.kind, goal.current, formatter), style = MaterialTheme.typography.labelLarge)
            Text(
                " " + stringResource(R.string.goal_of, goalQuantity(goal.kind, goal.target, formatter).toString()),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Canvas(Modifier.fillMaxWidth().height(8.dp)) {
            val r = size.height / 2
            drawRoundRect(track, cornerRadius = androidx.compose.ui.geometry.CornerRadius(r))
            if (goal.fraction > 0f) {
                drawRoundRect(color, size = Size(size.width * goal.fraction, size.height), cornerRadius = androidx.compose.ui.geometry.CornerRadius(r))
            }
        }
    }
}

/** Concentric progress rings, outermost first. */
@Composable
fun GoalRings(rings: List<Pair<Float, Color>>, modifier: Modifier = Modifier) {
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    Canvas(modifier) {
        val stroke = size.minDimension * 0.095f
        val gap = stroke * 0.35f
        rings.forEachIndexed { i, (fraction, color) ->
            val inset = stroke / 2 + i * (stroke + gap)
            val topLeft = Offset(inset, inset)
            val arcSize = Size(size.width - 2 * inset, size.height - 2 * inset)
            drawArc(track, 0f, 360f, false, topLeft, arcSize, style = Stroke(stroke))
            if (fraction > 0f) {
                drawArc(color, -90f, 360f * fraction.coerceAtLeast(0.02f), false, topLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
            }
        }
    }
}

/**
 * Seven days of steps that hold the day shown, which stands out so the user sees where they are.
 * Tapping a day shows it, as far as the header's arrows could reach it.
 */
@Composable
private fun WeekCard(state: HomeUiState, goal: Long, formatter: MetricFormatter, onShowDay: (LocalDate) -> Unit) {
    val week = state.dashboard.week
    val color = AppTheme.data.steps
    val muted = color.copy(alpha = 0.35f)
    val highlight = color.copy(alpha = 0.14f)
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val maxSteps = maxOf(goal, week.maxOf { it.steps }).toFloat()
    val locale = LocalConfiguration.current.locales[0]
    val title = if (week.last().date == state.today) {
        stringResource(R.string.home_week_title)
    } else {
        stringResource(R.string.home_week_title_earlier, weekRange(week.first().date, week.last().date))
    }
    HomeCard(Modifier.testTag("week")) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).testTag("week-title"))
            Text(
                formatter.count(week.sumOf { it.steps }),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth().height(108.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            week.forEach { day ->
                val selected = day.date == state.day
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (selected) highlight else Color.Transparent)
                        .selectable(selected = selected, enabled = day.date in state.days, role = Role.Tab) { onShowDay(day.date) }
                        .semantics { contentDescription = "${day.date}: ${day.steps}" }
                        .testTag("week-day-${day.date}")
                        .padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Canvas(Modifier.weight(1f).width(18.dp)) {
                        val r = androidx.compose.ui.geometry.CornerRadius(size.width / 2)
                        drawRoundRect(track, cornerRadius = r)
                        val h = size.height * (day.steps / maxSteps).coerceIn(0f, 1f)
                        if (h > 0f) {
                            drawRoundRect(
                                if (day.goalReached || selected) color else muted,
                                topLeft = Offset(0f, size.height - h),
                                size = Size(size.width, h),
                                cornerRadius = r,
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        day.date.dayOfWeek.getDisplayName(DayTextStyle.NARROW, locale),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (selected) FontWeight.Bold else null,
                        color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

/** An earlier week's days, such as "2 to 8 November", with both months or years only where they differ. */
@Composable
private fun weekRange(first: LocalDate, last: LocalDate): String {
    val start = when {
        first.year != last.year -> "d MMMM yyyy"
        first.month != last.month -> "d MMMM"
        else -> "d"
    }
    return stringResource(
        R.string.home_week_range,
        DateTimeFormatter.ofPattern(start).format(first),
        DateTimeFormatter.ofPattern("d MMMM").format(last),
    )
}

@Composable
internal fun HomeCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Card(
        modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.padding(18.dp)) { content() }
    }
}

@Composable
private fun HealthTile(
    icon: ImageVector,
    title: String,
    color: Color,
    modifier: Modifier,
    /** Opens the tile's own screen; null for a tile without one. */
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(24.dp)
    val colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest)
    val elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    val body: @Composable ColumnScope.() -> Unit = {
        Column(Modifier.padding(16.dp).fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(title, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                if (onClick != null) {
                    Icon(AppIcons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                }
            }
            content()
        }
    }
    if (onClick == null) {
        Card(modifier, shape = shape, colors = colors, elevation = elevation, content = body)
    } else {
        Card(onClick = onClick, modifier = modifier, shape = shape, colors = colors, elevation = elevation, content = body)
    }
}

@Composable
private fun Caption(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun HeartRateTile(card: HeartRateCard, isToday: Boolean, formatter: MetricFormatter, modifier: Modifier) {
    HealthTile(AppIcons.Heart, stringResource(R.string.health_heart_rate), AppTheme.data.heartRate, modifier.testTag("health-hr")) {
        QuantityText(formatter.heartRate(card.restingBpm), style = MaterialTheme.typography.headlineSmall)
        Caption(stringResource(R.string.health_resting))
        DayCurve(card.samples, AppTheme.data.heartRate, Modifier.fillMaxWidth().weight(1f).testTag("health-hr-curve"))
        card.maxBpm?.let { Caption("${stringResource(if (isToday) R.string.health_max_today else R.string.health_max_day)}: ${formatter.heartRate(it)}") }
        card.weekRestingAvgBpm?.let { Caption("${stringResource(R.string.health_week_avg)}: ${formatter.heartRate(it)}") }
    }
}

/**
 * The day's readings across the whole day, midnight to midnight, scaled between their lowest and
 * highest; a stretch of more than half an hour without a reading leaves a gap. Draws nothing
 * without readings, so the space stays as it was.
 */
@Composable
private fun DayCurve(samples: List<TimedReading>, color: Color, modifier: Modifier) {
    Canvas(modifier.padding(vertical = 4.dp)) {
        if (samples.size < 2) return@Canvas
        val low = samples.minOf { it.value }.toFloat()
        val span = (samples.maxOf { it.value } - low).coerceAtLeast(1f)
        fun at(reading: TimedReading) = Offset(
            size.width * reading.secondOfDay.coerceIn(0, SECONDS_PER_DAY) / SECONDS_PER_DAY,
            size.height * (1f - (reading.value - low) / span),
        )
        val path = Path()
        samples.forEachIndexed { i, reading ->
            val point = at(reading)
            if (i == 0 || reading.secondOfDay - samples[i - 1].secondOfDay > CURVE_GAP_SECONDS) path.moveTo(point.x, point.y) else path.lineTo(point.x, point.y)
        }
        drawPath(path, color, style = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round))
    }
}

private const val SECONDS_PER_DAY = 24 * 3600
private const val CURVE_GAP_SECONDS = 30 * 60

/**
 * Last night: time asleep, from when to when, the stages as one bar, and the week's average. The
 * night is the last one in the week up to [day]; one that did not end on [day] says which it is.
 * Without a night in that week, the tile says how one gets here. Tapping it opens the Sleep screen.
 */
@Composable
private fun SleepTile(card: SleepCard?, day: LocalDate, formatter: MetricFormatter, modifier: Modifier, onClick: () -> Unit) {
    HealthTile(AppIcons.Moon, stringResource(R.string.health_sleep), AppTheme.data.sleep, modifier.testTag("health-sleep"), onClick = onClick) {
        if (card == null) {
            Text(stringResource(R.string.health_sleep_none), style = MaterialTheme.typography.titleSmall, modifier = Modifier.testTag("health-sleep-none"))
            Caption(stringResource(R.string.health_sleep_hint))
            return@HealthTile
        }
        val night = card.lastNight
        val colors = AppTheme.data.sleepStages
        QuantityText(formatter.hoursMinutes(night.asleepMinutes * 60L), style = MaterialTheme.typography.headlineSmall)
        Caption(
            stringResource(R.string.health_sleep_window, formatMinuteOfDay(night.fallAsleepMinuteOfDay), formatMinuteOfDay(night.wakeUpMinuteOfDay)),
        )
        if (card.date != day) Caption(stringResource(R.string.health_sleep_night_to, DateTimeFormatter.ofPattern("EEE d MMM").format(card.date)))
        Spacer(Modifier.weight(1f))
        val stages = listOf(night.deepMinutes, night.lightMinutes, night.remMinutes, night.awakeMinutes)
        val stageNames = listOf(R.string.sleep_deep, R.string.sleep_light, R.string.sleep_rem, R.string.sleep_awake).map { stringResource(it) }
        val stagesDescription = stageNames.zip(stages).joinToString { (name, minutes) -> "$name ${formatter.hoursMinutes(minutes * 60L)}" }
        Canvas(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)).semantics { contentDescription = stagesDescription }) {
            val total = stages.sum().toFloat().coerceAtLeast(1f)
            var x = 0f
            stages.forEachIndexed { i, minutes ->
                val w = size.width * minutes / total
                drawRect(colors[i], Offset(x, 0f), Size(w, size.height))
                x += w
            }
        }
        card.weekAvgAsleepMinutes?.let { Caption("${stringResource(R.string.health_week_avg)}: ${formatter.hoursMinutes(it * 60L)}") }
    }
}

@Composable
private fun StressTile(card: StressCard, isToday: Boolean, modifier: Modifier) {
    val level = when {
        card.day.average < 26 -> R.string.stress_relaxed
        card.day.average < 51 -> R.string.stress_normal
        card.day.average < 76 -> R.string.stress_medium
        else -> R.string.stress_high
    }
    val color = AppTheme.data.stress
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    HealthTile(AppIcons.Stress, stringResource(R.string.health_stress), color, modifier.testTag("health-stress")) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(card.day.average.toString(), style = MaterialTheme.typography.headlineSmall)
            Text("  " + stringResource(level), style = MaterialTheme.typography.labelLarge, color = color, modifier = Modifier.padding(bottom = 3.dp))
        }
        Caption(stringResource(if (isToday) R.string.health_stress_today else R.string.health_stress_day))
        Spacer(Modifier.weight(1f))
        Canvas(Modifier.fillMaxWidth().height(10.dp)) {
            val r = androidx.compose.ui.geometry.CornerRadius(size.height / 2)
            drawRoundRect(track, cornerRadius = r)
            val from = size.width * card.day.min / 100f
            val to = size.width * card.day.max / 100f
            drawRoundRect(color.copy(alpha = 0.35f), Offset(from, 0f), Size(to - from, size.height), r)
            drawCircle(color, size.height * 0.8f, Offset(size.width * card.day.average / 100f, size.height / 2))
        }
        Caption(stringResource(R.string.health_stress_range, card.day.min, card.day.max))
    }
}

@Composable
private fun Spo2Tile(card: Spo2Card, modifier: Modifier) {
    HealthTile(AppIcons.Drop, stringResource(R.string.health_spo2), AppTheme.data.spo2, modifier.testTag("health-spo2")) {
        QuantityText(Quantity(card.latest.latestPercent.toString(), "%"), style = MaterialTheme.typography.headlineSmall)
        Caption(stringResource(R.string.health_spo2_latest))
        Spacer(Modifier.weight(1f))
        Caption(stringResource(R.string.health_spo2_range, card.latest.minPercent, card.latest.maxPercent))
    }
}
