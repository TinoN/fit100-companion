package app.fit100companion.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.fit100companion.R
import app.fit100companion.insights.MetricFormatter
import app.fit100companion.insights.Quantity
import app.fit100companion.model.SessionOverview
import app.fit100companion.model.SportKind
import app.fit100companion.ui.sport.labelRes
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** The formatter for the current locale. */
val LocalFormatter = staticCompositionLocalOf { MetricFormatter() }

/** A number in [style] followed by its unit in a smaller, quieter style. */
@Composable
fun QuantityText(
    quantity: Quantity,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.titleLarge,
    unitStyle: TextStyle = MaterialTheme.typography.labelMedium,
    color: Color = MaterialTheme.colorScheme.onSurface,
) {
    val unitColor = MaterialTheme.colorScheme.onSurfaceVariant
    Text(
        text = buildAnnotatedString {
            append(quantity.number)
            if (quantity.unit.isNotEmpty()) {
                withStyle(SpanStyle(fontSize = unitStyle.fontSize, fontWeight = unitStyle.fontWeight, color = unitColor)) {
                    append(if (quantity.unit.startsWith("/") || quantity.unit == "%") quantity.unit else " ${quantity.unit}")
                }
            }
        },
        modifier = modifier,
        style = style,
        color = color,
        maxLines = 1,
    )
}

/** A value with its label underneath. */
@Composable
fun LabeledQuantity(
    label: String,
    quantity: Quantity,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.titleLarge,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        QuantityText(quantity, style = style)
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

/** A section title with an optional action on the right. */
@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier, action: String? = null, onAction: () -> Unit = {}) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        if (action != null) TextButton(onClick = onAction) { Text(action) }
    }
}

/**
 * Says clearly that the screen shows invented sample data, not the user's own. Shown at the
 * top of every screen while sample mode is on.
 */
@Composable
fun SampleDataBanner(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    /** Workouts from the watch the sample data stands in front of; the banner says so and offers them. */
    hiddenWorkouts: Int = 0,
    onShowWatchData: (() -> Unit)? = null,
) {
    val offersWatchData = hiddenWorkouts > 0 && onShowWatchData != null
    Surface(
        modifier = modifier.fillMaxWidth().testTag("sample-banner").let { if (onClick != null) it.clickable(onClick = onClick) else it },
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = if (offersWatchData) 4.dp else 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(AppIcons.Info, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(stringResource(R.string.sample_banner_title), style = MaterialTheme.typography.labelLarge)
                    Text(
                        if (offersWatchData) {
                            pluralStringResource(R.plurals.sample_banner_hides, hiddenWorkouts, hiddenWorkouts)
                        } else {
                            stringResource(R.string.sample_banner_body)
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            if (offersWatchData) {
                TextButton(
                    onClick = onShowWatchData,
                    modifier = Modifier.align(Alignment.End).testTag("show-watch-data"),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSecondaryContainer),
                ) {
                    Text(stringResource(R.string.sample_banner_show_watch_data), style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

/** The session's own title, or else its sport's name, such as "Yoga". */
@Composable
@ReadOnlyComposable
fun sessionTitle(session: SessionOverview): String = session.title ?: defaultTitle(session.sportKind)

/**
 * A session's title until the user names it: its sport's name, and "Workout" for a sport code no
 * version maps yet. The start time is shown beside it, so the title does not repeat it.
 */
@Composable
@ReadOnlyComposable
fun defaultTitle(sport: SportKind): String = stringResource(sport.labelRes)

/** The line under a session's title: its sport, unless the title already is its sport's name, and its start. */
@Composable
@ReadOnlyComposable
fun sessionSubtitle(session: SessionOverview, today: LocalDate): String {
    val start = formatSessionStart(session.startLocal, today)
    return if (session.title == null) start else "${stringResource(session.sportKind.labelRes)} · $start"
}

private val shortDate = DateTimeFormatter.ofPattern("EEE d MMM")
private val shortDateYear = DateTimeFormatter.ofPattern("d MMM yyyy")
private val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)

/** "Sat 14 Nov · 07:30" this year, "14 Nov 2025 · 07:30" before. */
fun formatSessionStart(start: LocalDateTime, today: LocalDate): String {
    val date = if (start.year == today.year) shortDate.format(start) else shortDateYear.format(start)
    return "$date · ${time.format(start)}"
}

fun formatTime(value: java.time.LocalTime): String = time.format(value)

/** A minute of the day (may exceed a day) as local time. */
fun formatMinuteOfDay(minute: Int): String = time.format(java.time.LocalTime.of((minute / 60) % 24, minute % 60))
