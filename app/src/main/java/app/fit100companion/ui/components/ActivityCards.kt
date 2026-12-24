package app.fit100companion.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fit100companion.R
import app.fit100companion.insights.KeyMetric
import app.fit100companion.insights.SportProfiles
import app.fit100companion.model.SessionOverview
import app.fit100companion.ui.sport.ActivityImage
import java.time.LocalDate

@Composable
fun keyMetricLabel(metric: KeyMetric): String = stringResource(
    when (metric) {
        KeyMetric.DISTANCE -> R.string.metric_distance
        KeyMetric.DURATION -> R.string.metric_duration
        KeyMetric.AVG_PACE -> R.string.metric_avg_pace
        KeyMetric.AVG_SPEED -> R.string.metric_avg_speed
        KeyMetric.CALORIES -> R.string.metric_calories
        KeyMetric.AVG_HEART_RATE -> R.string.metric_avg_heart_rate
        KeyMetric.VIPASSANA -> R.string.metric_vipassana
        KeyMetric.METTA -> R.string.metric_metta
    },
)

/**
 * A wide card for the activity list: image, name, sport and date, three key values. A long press
 * calls [onLongClick], which [onLongClickLabel] names for accessibility services. With [selected]
 * set the card is one of a selection: it shows whether it is picked, and a tap ([onClick]) toggles it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ActivityRowCard(
    session: SessionOverview,
    today: LocalDate,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    selected: Boolean? = null,
) {
    val formatter = LocalFormatter.current
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (selected == true) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLowest,
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        // Clickable inside the card, so the card's shape clips the ripple and keeps its shadow.
        Row(
            Modifier
                .fillMaxWidth()
                .then(
                    if (selected == null) {
                        Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = onLongClickLabel)
                    } else {
                        Modifier.toggleable(value = selected, role = Role.Checkbox, onValueChange = { onClick() })
                    },
                )
                .testTag("activity-${session.id}")
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                ActivityImage(session.sportKind, Modifier.size(76.dp).clip(RoundedCornerShape(14.dp)))
                // On the picture, so the three values keep the card's width.
                if (selected != null) SelectionMark(selected, Modifier.align(Alignment.TopStart).padding(4.dp))
            }
            Column(Modifier.padding(start = 14.dp).weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(sessionTitle(session), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    sessionSubtitle(session, today),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    SportProfiles.keyMetrics(session).forEach { metric ->
                        LabeledQuantity(
                            label = keyMetricLabel(metric),
                            quantity = SportProfiles.format(metric, session, formatter),
                            style = MaterialTheme.typography.titleSmall,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectionMark(selected: Boolean, modifier: Modifier) {
    Box(
        modifier
            .size(24.dp)
            .background(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface, CircleShape)
            .border(2.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) Icon(AppIcons.Check, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(16.dp))
    }
}

/** A tall card for the dashboard's recent-activities row. */
@Composable
fun ActivityTileCard(session: SessionOverview, today: LocalDate, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val formatter = LocalFormatter.current
    Card(
        onClick = onClick,
        modifier = modifier.width(212.dp).testTag("recent-${session.id}"),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        ActivityImage(session.sportKind, Modifier.fillMaxWidth().height(104.dp), pictogramScale = 0.78f)
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(sessionTitle(session), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                formatSessionStart(session.startLocal, today),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SportProfiles.keyMetrics(session).forEach { metric ->
                    QuantityText(SportProfiles.format(metric, session, formatter), style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}
