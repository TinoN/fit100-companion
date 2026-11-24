package app.fit100companion.ui.heartrate

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fit100companion.R
import app.fit100companion.model.HeartRateRecording
import app.fit100companion.model.HeartRateSample
import app.fit100companion.ui.components.AppIcons
import app.fit100companion.ui.components.EmptyState
import app.fit100companion.ui.components.EmptyStateIcon
import app.fit100companion.ui.components.LoadingState
import app.fit100companion.ui.components.LocalFormatter
import app.fit100companion.ui.components.formatTime
import app.fit100companion.ui.heartrate.HeartRateRecordingViewModel.UiState
import java.time.Clock
import java.time.Instant

@Composable
fun HeartRateRecordingScreen(viewModel: HeartRateRecordingViewModel, clock: Clock, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(state) { if (state == UiState.Deleted) onBack() }
    HeartRateRecordingContent(state, clock, onBack, onDelete = viewModel::delete)
}

/** A saved recording: when it ran, its summary, and its heart rate over the whole time. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HeartRateRecordingContent(state: UiState, clock: Clock, onBack: () -> Unit = {}, onDelete: () -> Unit = {}) {
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.live_hr_recording_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(AppIcons.Back, contentDescription = stringResource(R.string.action_back)) }
                },
                actions = {
                    if (state is UiState.Loaded) {
                        IconButton(onClick = { confirmDelete = true }, modifier = Modifier.testTag("live-hr-delete")) {
                            Icon(AppIcons.Delete, contentDescription = stringResource(R.string.live_hr_delete))
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        when (state) {
            UiState.Loading, UiState.Deleted -> LoadingState(Modifier.padding(padding))
            UiState.Missing -> EmptyState(
                stringResource(R.string.live_hr_recording_missing),
                stringResource(R.string.analysis_not_found_body),
                image = { EmptyStateIcon(AppIcons.Heart) },
                modifier = Modifier.padding(padding).padding(start = 16.dp, end = 16.dp, top = 4.dp).testTag("live-hr-recording-missing"),
                action = stringResource(R.string.analysis_not_found_back),
                onAction = onBack,
            )
            is UiState.Loaded -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding).testTag("live-hr-recording"),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item { RecordingCard(state.recording, state.samples, clock) }
            }
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            modifier = Modifier.testTag("live-hr-delete-dialog"),
            icon = { Icon(AppIcons.Delete, contentDescription = null) },
            iconContentColor = MaterialTheme.colorScheme.error,
            title = { Text(stringResource(R.string.live_hr_delete_confirm_title)) },
            text = { Text(stringResource(R.string.live_hr_delete_confirm_body), style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        onDelete()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("live-hr-delete-confirm"),
                ) { Text(stringResource(R.string.live_hr_delete_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.dialog_cancel)) }
            },
        )
    }
}

@Composable
private fun RecordingCard(recording: HeartRateRecording, samples: List<HeartRateSample>, clock: Clock) {
    val summary = recording.summary
    val formatter = LocalFormatter.current
    val start = timeOfDay(summary.startedAtEpochMillis, clock)
    val end = timeOfDay(summary.endedAtEpochMillis, clock)
    Panel {
        Text(recordingStart(summary.startedAtEpochMillis, clock), style = MaterialTheme.typography.titleLarge)
        Text(
            stringResource(R.string.live_hr_recording_span, start, end) + " · " +
                pluralStringResource(R.plurals.live_hr_recording_readings, summary.sampleCount, formatter.count(summary.sampleCount.toLong())),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
        SummaryValues(summary, formatter)
        Spacer(Modifier.height(20.dp))
        HeartRateChart(
            samples = samples,
            fromMillis = summary.startedAtEpochMillis,
            toMillis = summary.endedAtEpochMillis,
            startLabel = start,
            endLabel = end,
            description = stringResource(R.string.live_hr_recording_chart_description, summary.minBpm, summary.maxBpm),
            height = 180.dp,
            lineWidth = 2.dp,
            modifier = Modifier.testTag("live-hr-recording-chart"),
        )
    }
}

private fun timeOfDay(epochMillis: Long, clock: Clock): String = formatTime(Instant.ofEpochMilli(epochMillis).atZone(clock.zone).toLocalTime())
