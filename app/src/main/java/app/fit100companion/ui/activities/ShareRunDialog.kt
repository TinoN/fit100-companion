package app.fit100companion.ui.activities

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fit100companion.R
import app.fit100companion.export.ShareRun
import app.fit100companion.ui.components.defaultTitle
import app.fit100companion.ui.components.formatSessionStart
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

/** After the format of several activities: one share with every file, or one share each. */
@Composable
internal fun ShareWayDialog(count: Int, onPick: (oneByOne: Boolean) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("share-way"),
        title = { Text(stringResource(R.string.share_way_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Way(stringResource(R.string.share_way_all), pluralStringResource(R.plurals.share_way_all_hint, count, count), "share-all") { onPick(false) }
                Way(stringResource(R.string.share_way_one), stringResource(R.string.share_way_one_hint), "share-one-by-one") { onPick(true) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_cancel)) } },
    )
}

@Composable
private fun Way(title: String, hint: String, tag: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Surface(
        modifier = Modifier.fillMaxWidth().clip(shape).clickable(role = Role.Button, onClick = onClick).testTag(tag),
        shape = shape,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(hint, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/**
 * Where the open run stands, over any screen until the user ends it, and the opening of a file
 * after the user's tap.
 */
@Composable
fun ShareRunHost(viewModel: ShareRunViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val current = state ?: return
    val context = LocalContext.current
    val chooser = stringResource(R.string.selection_chooser)
    LaunchedEffect(current.open) {
        val index = current.open ?: return@LaunchedEffect
        viewModel.store.open(context, current.run, index, chooser)
        viewModel.opened(index)
    }
    ShareRunDialog(current, viewModel)
}

/** Lines a text button's label up with the text above it. */
private val flush = PaddingValues(vertical = 8.dp)

@Composable
private fun ShareRunDialog(state: ShareRunUiState, viewModel: ShareRunViewModel) {
    val run = state.run
    val total = run.items.size
    val finished = run.next >= total
    val shown = run.items[run.next.coerceAtMost(total - 1)]
    AlertDialog(
        // Only Stop or Done end a run: a stray tap or Back must not lose it.
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        modifier = Modifier.testTag("share-run"),
        title = { Text(stringResource(R.string.run_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                when {
                    state.preparing -> {
                        Text(stringResource(R.string.run_preparing))
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                    }
                    state.gone -> Text(stringResource(R.string.run_gone))
                    else -> {
                        Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                            if (finished) {
                                Text(stringResource(R.string.run_finished), style = MaterialTheme.typography.titleMedium)
                            } else {
                                Text(stringResource(R.string.run_up_next), style = MaterialTheme.typography.labelLarge)
                                Text(stringResource(R.string.run_position, run.next + 1, total), style = MaterialTheme.typography.headlineSmall)
                                Text(name(shown), style = MaterialTheme.typography.titleMedium)
                                Text(
                                    formatSessionStart(start(shown), LocalDate.now()),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        run.last?.let { last ->
                            TextButton(onClick = viewModel::again, contentPadding = flush, modifier = Modifier.testTag("run-again")) {
                                Text(stringResource(R.string.run_again, last + 1, total))
                            }
                        }
                        if (state.willAsk) {
                            Text(stringResource(R.string.run_will_ask), style = MaterialTheme.typography.bodyMedium)
                        } else if (run.last != null) {
                            TextButton(onClick = viewModel::useAnotherApp, contentPadding = flush, modifier = Modifier.testTag("run-other-app")) {
                                Text(stringResource(R.string.run_other_app))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    state.preparing -> Unit
                    state.gone -> Button(onClick = viewModel::startAgain, modifier = Modifier.testTag("run-start-again")) {
                        Text(stringResource(R.string.run_start_again))
                    }
                    finished -> Button(onClick = viewModel::stop, modifier = Modifier.testTag("run-done")) {
                        Text(stringResource(R.string.run_done))
                    }
                    else -> {
                        TextButton(onClick = viewModel::skip, modifier = Modifier.testTag("run-skip")) {
                            Text(stringResource(R.string.run_skip))
                        }
                        Button(onClick = viewModel::next, modifier = Modifier.testTag("run-next")) {
                            Text(stringResource(R.string.run_next))
                        }
                    }
                }
            }
        },
        dismissButton = if (finished && !state.gone) {
            null
        } else {
            { TextButton(onClick = viewModel::stop, modifier = Modifier.testTag("run-stop")) { Text(stringResource(R.string.run_stop)) } }
        },
    )
}

@Composable
private fun name(item: ShareRun.Item): String = item.title ?: defaultTitle(item.sport)

private fun start(item: ShareRun.Item): LocalDateTime =
    LocalDateTime.ofEpochSecond(item.startEpochSecond, 0, ZoneOffset.ofTotalSeconds(item.utcOffsetSeconds))
