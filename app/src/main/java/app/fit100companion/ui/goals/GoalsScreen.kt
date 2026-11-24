package app.fit100companion.ui.goals

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fit100companion.R
import app.fit100companion.insights.DailyGoals
import app.fit100companion.insights.GoalEntry
import app.fit100companion.insights.GoalInput
import app.fit100companion.insights.GoalKind
import app.fit100companion.insights.GoalRules
import app.fit100companion.insights.MetricFormatter
import app.fit100companion.ui.components.AppIcons
import app.fit100companion.ui.components.LocalFormatter
import app.fit100companion.ui.home.goalColor
import app.fit100companion.ui.home.goalLabel
import app.fit100companion.ui.home.goalQuantity

@Composable
fun GoalsScreen(viewModel: GoalsViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    GoalsContent(
        state = state,
        onBack = onBack,
        onEdit = viewModel::edit,
        onStep = viewModel::step,
        onReset = viewModel::resetToDefaults,
    )
}

/** The daily goals, each with a field and minus and plus buttons, and a way back to the defaults. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GoalsContent(
    state: GoalsUiState,
    onBack: () -> Unit,
    onEdit: (GoalKind, String) -> Unit,
    onStep: (GoalKind, Boolean) -> Unit,
    onReset: () -> Unit,
) {
    val locale = LocalConfiguration.current.locales[0]
    val input = remember(locale) { GoalInput(locale) }
    val formatter = LocalFormatter.current
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.goals_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(AppIcons.Back, contentDescription = stringResource(R.string.action_back)) }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).imePadding().testTag("goals-editor"),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "intro") {
                Text(
                    stringResource(R.string.goals_intro),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                )
            }
            items(state.fields, key = { it.kind }) { field ->
                GoalEditor(
                    field = field,
                    saved = state.saved.target(field.kind),
                    input = input,
                    formatter = formatter,
                    isLast = field.kind == GoalKind.entries.last(),
                    onEdit = { onEdit(field.kind, it) },
                    onStep = { up -> onStep(field.kind, up) },
                )
            }
            item(key = "reset") {
                Column(
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(onClick = onReset, enabled = !state.isDefault, modifier = Modifier.testTag("goals-reset")) {
                        Text(stringResource(R.string.goals_reset))
                    }
                    Text(
                        stringResource(R.string.goals_defaults, defaultsText(GoalRules.Defaults, formatter)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
private fun GoalEditor(
    field: GoalField,
    saved: Long,
    input: GoalInput,
    formatter: MetricFormatter,
    isLast: Boolean,
    onEdit: (String) -> Unit,
    onStep: (Boolean) -> Unit,
) {
    val kind = field.kind
    val tag = kind.name.lowercase()
    val label = goalLabel(kind)
    val range = GoalRules.range(kind)
    val unit = stringResource(unitRes(kind))
    val rangeText = stringResource(R.string.goals_range, displayValue(kind, range.min, input, formatter), displayValue(kind, range.max, input, formatter), unit)
    val savedText = goalQuantity(kind, saved, formatter).toString()
    val support = when (field.entry) {
        is GoalEntry.Valid -> rangeText
        is GoalEntry.OutOfRange -> stringResource(R.string.goals_error_range, rangeText, savedText)
        GoalEntry.Unreadable -> stringResource(if (kind == GoalKind.SLEEP) R.string.goals_error_sleep else R.string.goals_error_number, savedText)
    }
    val isError = field.entry !is GoalEntry.Valid
    val current = (field.entry as? GoalEntry.Valid)?.value
    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(goalColor(kind)))
                Spacer(Modifier.width(10.dp))
                Text(label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilledTonalIconButton(
                    onClick = { onStep(false) },
                    enabled = current == null || current > range.min,
                    modifier = Modifier.testTag("goal-minus-$tag"),
                ) {
                    Icon(AppIcons.Minus, contentDescription = stringResource(R.string.goals_lower, label))
                }
                OutlinedTextField(
                    value = field.text,
                    onValueChange = onEdit,
                    modifier = Modifier.weight(1f).padding(horizontal = 10.dp).testTag("goal-field-$tag"),
                    textStyle = MaterialTheme.typography.titleLarge.copy(textAlign = TextAlign.End),
                    suffix = { Text(unit, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) },
                    singleLine = true,
                    isError = isError,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (kind == GoalKind.DISTANCE || kind == GoalKind.SLEEP) KeyboardType.Decimal else KeyboardType.Number,
                        imeAction = if (isLast) ImeAction.Done else ImeAction.Next,
                    ),
                    shape = RoundedCornerShape(14.dp),
                )
                FilledTonalIconButton(
                    onClick = { onStep(true) },
                    enabled = current == null || current < range.max,
                    modifier = Modifier.testTag("goal-plus-$tag"),
                ) {
                    Icon(AppIcons.Plus, contentDescription = stringResource(R.string.goals_raise, label))
                }
            }
            Text(
                support,
                style = MaterialTheme.typography.bodySmall,
                color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp, start = 4.dp).testTag("goal-support-$tag"),
            )
        }
    }
}

private fun unitRes(kind: GoalKind): Int = when (kind) {
    GoalKind.STEPS -> R.string.goals_unit_steps
    GoalKind.CALORIES -> R.string.goals_unit_kcal
    GoalKind.DISTANCE -> R.string.goals_unit_km
    GoalKind.ACTIVE_TIME -> R.string.goals_unit_min
    GoalKind.SLEEP -> R.string.goals_unit_hours
}

/** A range end as the user reads it: grouped whole numbers, kilometres and hours as typed. */
private fun displayValue(kind: GoalKind, value: Long, input: GoalInput, formatter: MetricFormatter): String = when (kind) {
    GoalKind.STEPS, GoalKind.CALORIES, GoalKind.ACTIVE_TIME -> formatter.count(value)
    GoalKind.DISTANCE, GoalKind.SLEEP -> input.format(kind, value)
}

@Composable
private fun defaultsText(goals: DailyGoals, formatter: MetricFormatter): String {
    val steps = stringResource(R.string.goals_unit_steps)
    return GoalKind.entries.joinToString(" · ") { kind ->
        val value = goalQuantity(kind, goals.target(kind), formatter)
        if (kind == GoalKind.STEPS) "$value $steps" else value.toString()
    }
}
