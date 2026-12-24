package app.fit100companion.ui.calendar

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fit100companion.R
import app.fit100companion.insights.CalendarDay
import app.fit100companion.insights.GoalKind
import app.fit100companion.insights.GoalProgress
import app.fit100companion.insights.MetricFormatter
import app.fit100companion.insights.Quantity
import app.fit100companion.ui.components.ActivityRowCard
import app.fit100companion.ui.components.AppIcons
import app.fit100companion.ui.components.LocalFormatter
import app.fit100companion.ui.components.QuantityText
import app.fit100companion.ui.components.SampleDataBanner
import app.fit100companion.ui.components.SectionHeader
import app.fit100companion.ui.components.uiDatePattern
import app.fit100companion.ui.components.uiLocale
import app.fit100companion.ui.home.GoalRings
import app.fit100companion.ui.home.goalColor
import app.fit100companion.ui.home.goalLabel
import app.fit100companion.ui.home.goalQuantity
import app.fit100companion.ui.sport.family
import app.fit100companion.ui.theme.AppTheme
import java.time.LocalDate
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale

@Composable
fun CalendarScreen(
    viewModel: CalendarViewModel,
    onBack: () -> Unit,
    onOpenSession: (String) -> Unit,
    onEditGoals: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    state?.let {
        CalendarContent(
            state = it,
            onBack = onBack,
            onPrevious = viewModel::previousMonth,
            onNext = viewModel::nextMonth,
            onToday = viewModel::showToday,
            onSelect = viewModel::select,
            onOpenSession = onOpenSession,
            onEditGoals = onEditGoals,
        )
    }
}

/** A month of training history; tapping a day shows its daily goals and workouts below. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CalendarContent(
    state: CalendarUiState,
    onBack: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToday: () -> Unit,
    onSelect: (LocalDate) -> Unit,
    onOpenSession: (String) -> Unit,
    onEditGoals: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.calendar_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(AppIcons.Back, contentDescription = stringResource(R.string.action_back)) }
                },
                actions = {
                    if (!state.isCurrentMonth) {
                        TextButton(onClick = onToday, modifier = Modifier.testTag("calendar-today")) { Text(stringResource(R.string.calendar_today)) }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).testTag("calendar"),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (state.isSample) item(key = "sample") { SampleDataBanner() }
            item(key = "month") { MonthCard(state, onPrevious, onNext, onSelect) }
            val day = state.selectedDay
            if (day == null) {
                item(key = "hint") {
                    Text(
                        stringResource(R.string.calendar_pick_day),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    )
                }
            } else {
                item(key = "day-${day.date}") { DayCard(day, state.today, onEditGoals) }
                item(key = "workouts-title") { SectionHeader(stringResource(R.string.calendar_workouts_title)) }
                if (day.sessions.isEmpty()) {
                    item(key = "no-workouts") {
                        Text(
                            stringResource(R.string.calendar_no_workouts_day),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 4.dp).testTag("calendar-no-workouts"),
                        )
                    }
                } else {
                    items(day.sessions, key = { it.id }) { session ->
                        ActivityRowCard(session, state.today, onClick = { onOpenSession(session.id) })
                    }
                }
            }
        }
    }
}

private val CellHeight = 50.dp

@Composable
private fun MonthCard(state: CalendarUiState, onPrevious: () -> Unit, onNext: () -> Unit, onSelect: (LocalDate) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val formatter = LocalFormatter.current
    val month = state.month
    val totals = month.totals
    val firstDayOfWeek = WeekFields.of(locale).firstDayOfWeek
    val workoutsText = if (totals.workouts == 0) {
        null
    } else {
        listOfNotNull(
            pluralStringResource(R.plurals.calendar_workouts, totals.workouts, totals.workouts),
            formatter.hoursMinutes(totals.durationSeconds).toString(),
            totals.distanceMeters.takeIf { it > 0 }?.let { formatter.distance(it).toString() },
        ).joinToString(" · ")
    }
    // Meditation sits count apart from the workouts, with the time sat.
    val meditationsText = if (totals.meditations == 0) {
        null
    } else {
        pluralStringResource(R.plurals.calendar_meditations, totals.meditations, totals.meditations) + ", " +
            formatter.hoursMinutes(totals.meditationSeconds).toString()
    }
    val totalsText = listOfNotNull(workoutsText, meditationsText).joinToString(" · ").ifEmpty { stringResource(R.string.calendar_no_workouts_month) }
    CalendarCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onPrevious, modifier = Modifier.testTag("calendar-previous")) {
                Icon(AppIcons.ChevronLeft, contentDescription = stringResource(R.string.calendar_previous))
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    uiDatePattern("LLLL yyyy").format(month.month),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { heading() }.testTag("calendar-month"),
                )
                Text(
                    totalsText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("calendar-totals"),
                )
            }
            IconButton(onClick = onNext, enabled = state.canShowNext, modifier = Modifier.testTag("calendar-next")) {
                Icon(AppIcons.ChevronRight, contentDescription = stringResource(R.string.calendar_next))
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.clearAndSetSemantics {}) {
            (0L..6L).map { firstDayOfWeek.plus(it) }.forEach { dayOfWeek ->
                Text(
                    dayOfWeek.getDisplayName(TextStyle.NARROW, uiLocale()),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        month.weeks(firstDayOfWeek).forEach { week ->
            Row {
                week.forEach { day ->
                    if (day == null) {
                        Spacer(Modifier.weight(1f).height(CellHeight))
                    } else {
                        DayCell(
                            day = day,
                            isToday = day.date == state.today,
                            isSelected = day.date == state.selected,
                            isFuture = day.date.isAfter(state.today),
                            onClick = { onSelect(day.date) },
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Legend()
    }
}

/**
 * One day: its number, a ring for the share of daily goals reached (only where the watch has
 * daily data), and a dot per workout in its sport's colour.
 */
@Composable
private fun RowScope.DayCell(day: CalendarDay, isToday: Boolean, isSelected: Boolean, isFuture: Boolean, onClick: () -> Unit) {
    val ringColor = AppTheme.data.activeTime
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    // The lighter end of each sport's palette keeps the dots visible on a dark card.
    val darkCard = MaterialTheme.colorScheme.surfaceContainerLowest.luminance() < 0.5f
    val description = dayDescription(day, isToday)
    val numberColor = when {
        isSelected -> MaterialTheme.colorScheme.onPrimary
        isToday -> MaterialTheme.colorScheme.primary
        isFuture -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
        else -> MaterialTheme.colorScheme.onSurface
    }
    Column(
        Modifier
            .weight(1f)
            .height(CellHeight)
            .clip(RoundedCornerShape(12.dp))
            .selectable(selected = isSelected, enabled = !isFuture, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }
            .testTag("day-${day.date}"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(Modifier.size(38.dp), contentAlignment = Alignment.Center) {
            day.goals?.let { goals ->
                val fraction = day.goalsReached / goals.size.toFloat()
                Canvas(Modifier.matchParentSize()) {
                    val stroke = 2.5.dp.toPx()
                    val topLeft = Offset(stroke / 2, stroke / 2)
                    val arc = Size(size.width - stroke, size.height - stroke)
                    drawArc(track, 0f, 360f, false, topLeft, arc, style = Stroke(stroke))
                    if (fraction > 0f) {
                        drawArc(ringColor, -90f, 360f * fraction, false, topLeft, arc, style = Stroke(stroke, cap = StrokeCap.Round))
                    }
                }
            }
            if (isSelected) Box(Modifier.size(29.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
            Text(
                day.date.dayOfMonth.toString(),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (isToday || isSelected) FontWeight.Bold else FontWeight.Medium,
                color = numberColor,
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
        Spacer(Modifier.height(3.dp))
        Row(Modifier.height(5.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            day.sessions.take(MAX_DOTS).forEach { session ->
                val family = session.sportKind.family
                Box(Modifier.size(5.dp).clip(CircleShape).background(if (darkCard) family.end else family.start))
            }
        }
    }
}

private const val MAX_DOTS = 3

@Composable
private fun dayDescription(day: CalendarDay, isToday: Boolean): String {
    val parts = buildList {
        add(uiDatePattern("EEEE d MMMM").format(day.date).let { if (isToday) "${stringResource(R.string.calendar_today)}, $it" else it })
        day.workouts.size.takeIf { it > 0 }?.let { add(pluralStringResource(R.plurals.calendar_workouts, it, it)) }
        day.meditations.size.takeIf { it > 0 }?.let { add(pluralStringResource(R.plurals.calendar_meditations, it, it)) }
        day.goals?.let { add(pluralStringResource(R.plurals.calendar_goals_reached, it.size, day.goalsReached, it.size)) }
    }
    return parts.joinToString(", ")
}

@Composable
private fun Legend() {
    val ringColor = AppTheme.data.activeTime
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val dot = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(dot))
            Spacer(Modifier.width(6.dp))
            LegendText(stringResource(R.string.calendar_legend_workout))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(12.dp)) {
                val stroke = 2.dp.toPx()
                val topLeft = Offset(stroke / 2, stroke / 2)
                val arc = Size(size.width - stroke, size.height - stroke)
                drawArc(track, 0f, 360f, false, topLeft, arc, style = Stroke(stroke))
                drawArc(ringColor, -90f, 216f, false, topLeft, arc, style = Stroke(stroke, cap = StrokeCap.Round))
            }
            Spacer(Modifier.width(6.dp))
            LegendText(stringResource(R.string.calendar_legend_goals))
        }
    }
}

@Composable
private fun LegendText(text: String) {
    Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** The picked day: its date, how many daily goals it reached and each goal's progress. */
@Composable
private fun DayCard(day: CalendarDay, today: LocalDate, onEditGoals: () -> Unit) {
    val pattern = if (day.date.year == today.year) "EEEE, d MMMM" else "EEEE, d MMMM yyyy"
    CalendarCard(Modifier.testTag("calendar-day")) {
        Column {
            Text(
                uiDatePattern(pattern).format(day.date),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 10.dp).semantics { heading() },
            )
            val goals = day.goals
            if (goals == null) {
                Text(
                    stringResource(R.string.calendar_no_daily_data),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
                )
            } else {
                Row(Modifier.padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        pluralStringResource(R.plurals.calendar_goals_reached, goals.size, day.goalsReached, goals.size),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onEditGoals, modifier = Modifier.testTag("calendar-edit-goals")) { Text(stringResource(R.string.goals_edit)) }
                }
                Spacer(Modifier.height(4.dp))
                Row(Modifier.fillMaxWidth()) {
                    goals.forEach { GoalMini(it, Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun GoalMini(goal: GoalProgress, modifier: Modifier) {
    val formatter = LocalFormatter.current
    val color = goalColor(goal.kind)
    val label = goalLabel(goal.kind)
    val current = goalQuantity(goal.kind, goal.current, formatter)
    val target = goalQuantity(goal.kind, goal.target, formatter)
    val shown = compactQuantity(goal.kind, goal.current, formatter)
    val description = stringResource(
        if (goal.reached) R.string.goal_progress_reached else R.string.goal_progress,
        label,
        current.toString(),
        target.toString(),
    )
    Column(
        modifier.clearAndSetSemantics { contentDescription = description },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(38.dp), contentAlignment = Alignment.Center) {
            GoalRings(listOf(goal.fraction to color), Modifier.matchParentSize())
            if (goal.reached) Icon(AppIcons.Check, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
        }
        Spacer(Modifier.height(6.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        QuantityText(shown, style = MaterialTheme.typography.labelLarge, unitStyle = MaterialTheme.typography.labelSmall)
    }
}

/** Five goals share one row, so durations show as `7:29 h` rather than `7 h 29 min`. */
private fun compactQuantity(kind: GoalKind, value: Long, formatter: MetricFormatter): Quantity = when (kind) {
    GoalKind.ACTIVE_TIME, GoalKind.SLEEP ->
        if (value >= 60) Quantity("%d:%02d".format(Locale.ROOT, value / 60, value % 60), "h") else Quantity(value.toString(), "min")
    else -> goalQuantity(kind, value, formatter)
}

@Composable
private fun CalendarCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Card(
        modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 14.dp)) { content() }
    }
}
