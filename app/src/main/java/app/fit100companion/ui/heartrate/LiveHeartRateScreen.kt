package app.fit100companion.ui.heartrate

import android.bluetooth.BluetoothAdapter
import android.content.Intent
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fit100companion.R
import app.fit100companion.ble.BluetoothPermissions
import app.fit100companion.heartrate.HeartRateProblem
import app.fit100companion.heartrate.LiveHeartRateState
import app.fit100companion.heartrate.LiveStatus
import app.fit100companion.heartrate.RecordingResult
import app.fit100companion.insights.MetricFormatter
import app.fit100companion.model.HeartRateRecording
import app.fit100companion.ui.components.AppIcons
import app.fit100companion.ui.components.LabeledQuantity
import app.fit100companion.ui.components.LocalFormatter
import app.fit100companion.ui.components.SectionHeader
import app.fit100companion.ui.components.formatSessionStart
import app.fit100companion.ui.theme.AppTheme
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * The live heart rate. The watch is read only while this screen is shown: leaving it, or the
 * app, closes the connection and saves a running recording. Turning the phone keeps both.
 * The display stays on while the screen is shown, so it can be watched during a workout.
 */
@Composable
fun LiveHeartRateScreen(viewModel: LiveHeartRateViewModel, clock: Clock, onBack: () -> Unit, onOpenRecording: (Long) -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val saved by viewModel.saved.collectAsStateWithLifecycle()
    val watchName by viewModel.watchName.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    LifecycleStartEffect(viewModel) {
        viewModel.setShown(true)
        onStopOrDispose {
            // A turn of the phone recreates the screen at once; the connection and recording carry on.
            if (activity?.isChangingConfigurations != true) viewModel.setShown(false)
        }
    }
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { viewModel.retry() }
    val enableBluetooth = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { viewModel.retry() }
    LiveHeartRateContent(
        state = state,
        saved = saved,
        watchName = watchName ?: stringResource(R.string.live_hr_your_watch),
        clock = clock,
        onBack = onBack,
        onRetry = viewModel::retry,
        onAllow = { permissions.launch(BluetoothPermissions.runtime.toTypedArray()) },
        onTurnOnBluetooth = { enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) },
        onStartRecording = viewModel::startRecording,
        onStopRecording = viewModel::stopRecording,
        onOpenRecording = onOpenRecording,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveHeartRateContent(
    state: LiveHeartRateState,
    saved: List<HeartRateRecording>?,
    watchName: String,
    clock: Clock,
    onBack: () -> Unit = {},
    onRetry: () -> Unit = {},
    onAllow: () -> Unit = {},
    onTurnOnBluetooth: () -> Unit = {},
    onStartRecording: () -> Unit = {},
    onStopRecording: () -> Unit = {},
    onOpenRecording: (Long) -> Unit = {},
) {
    val formatter = LocalFormatter.current
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.live_hr_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(AppIcons.Back, contentDescription = stringResource(R.string.action_back)) }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).testTag("live-hr"),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "live") { LiveCard(state, watchName, onRetry, onAllow, onTurnOnBluetooth) }
            item(key = "record") { RecordCard(state, formatter, onStartRecording, onStopRecording) }
            item(key = "recordings-title") {
                SectionHeader(stringResource(R.string.live_hr_recordings_title), Modifier.padding(top = 8.dp, start = 4.dp))
            }
            when {
                saved == null -> Unit
                saved.isEmpty() -> item(key = "recordings-empty") {
                    Text(
                        stringResource(R.string.live_hr_recordings_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp).testTag("live-hr-recordings-empty"),
                    )
                }
                else -> items(saved, key = { it.id }) { recording ->
                    RecordingRow(recording, clock, formatter, onClick = { onOpenRecording(recording.id) })
                }
            }
            item(key = "privacy") {
                Text(
                    stringResource(R.string.live_hr_privacy),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun LiveCard(
    state: LiveHeartRateState,
    watchName: String,
    onRetry: () -> Unit,
    onAllow: () -> Unit,
    onTurnOnBluetooth: () -> Unit,
) {
    val status = state.status
    val live = status == LiveStatus.Live
    Panel(Modifier.testTag("live-hr-card")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                AppIcons.Heart,
                contentDescription = null,
                tint = if (live) AppTheme.data.heartRate else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                statusText(status, watchName),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }.testTag("live-hr-status"),
            )
            if (status.isUnderWay) {
                Spacer(Modifier.width(8.dp))
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            }
        }
        Spacer(Modifier.height(4.dp))
        CurrentBpm(state.bpm)
        Spacer(Modifier.height(4.dp))
        val trend = state.trend
        if (trend.isEmpty()) {
            Text(
                stringResource(R.string.live_hr_trend_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            )
        } else {
            // The right edge is now: when readings stop, the line ends short of it.
            val end = maxOf(state.atEpochMillis ?: 0L, trend.last().atEpochMillis)
            HeartRateChart(
                samples = trend,
                fromMillis = end - TREND_MILLIS,
                toMillis = end,
                startLabel = stringResource(R.string.live_hr_trend_start),
                endLabel = stringResource(R.string.live_hr_trend_end),
                description = stringResource(R.string.live_hr_trend_description, trend.minOf { it.bpm }, trend.maxOf { it.bpm }),
                markLast = live,
                modifier = Modifier.testTag("live-hr-trend"),
            )
        }
        hint(status)?.let { hint ->
            Spacer(Modifier.height(14.dp))
            Hint(
                text = stringResource(hint),
                action = when ((status as? LiveStatus.Failed)?.problem) {
                    null -> null
                    HeartRateProblem.NO_PERMISSION -> stringResource(R.string.live_hr_allow) to onAllow
                    HeartRateProblem.BLUETOOTH_OFF -> stringResource(R.string.live_hr_turn_on_bluetooth) to onTurnOnBluetooth
                    else -> stringResource(R.string.live_hr_retry) to onRetry
                },
            )
        }
    }
}

private const val TREND_MILLIS = 2 * 60_000L

private val LiveStatus.isUnderWay: Boolean
    get() = this == LiveStatus.Connecting || this == LiveStatus.Reconnecting || this == LiveStatus.Listening || this == LiveStatus.WaitingForSync

/** The current heart rate in large figures, or a dash when none is arriving. */
@Composable
private fun CurrentBpm(bpm: Int?) {
    val description = if (bpm != null) pluralStringResource(R.plurals.live_hr_bpm_description, bpm, bpm) else stringResource(R.string.live_hr_no_value_description)
    Row(
        Modifier.fillMaxWidth().testTag("live-hr-bpm").clearAndSetSemantics { contentDescription = description },
        horizontalArrangement = Arrangement.Center,
    ) {
        Text(
            bpm?.toString() ?: "--",
            style = MaterialTheme.typography.displayLarge.copy(
                fontSize = 80.sp,
                lineHeight = 88.sp,
                // The dashes in a light weight, so no reading does not look like a heavy figure.
                fontWeight = if (bpm != null) FontWeight.SemiBold else FontWeight.Light,
                fontFeatureSettings = "tnum",
            ),
            color = if (bpm != null) AppTheme.data.heartRate else MaterialTheme.colorScheme.outline,
            modifier = Modifier.alignByBaseline(),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            stringResource(R.string.live_hr_unit),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.alignByBaseline(),
        )
    }
}

@Composable
private fun statusText(status: LiveStatus, watchName: String): String = when (status) {
    LiveStatus.Idle, LiveStatus.Connecting -> stringResource(R.string.live_hr_status_connecting, watchName)
    LiveStatus.WaitingForSync -> stringResource(R.string.live_hr_status_waiting_for_sync)
    LiveStatus.Listening -> stringResource(R.string.live_hr_status_listening)
    LiveStatus.Live -> stringResource(R.string.live_hr_status_live, watchName)
    LiveStatus.NoSignal -> stringResource(R.string.live_hr_status_no_signal, watchName)
    LiveStatus.NoContact -> stringResource(R.string.live_hr_status_no_contact)
    LiveStatus.Reconnecting -> stringResource(R.string.live_hr_status_reconnecting)
    is LiveStatus.Failed -> stringResource(
        when (status.problem) {
            HeartRateProblem.NO_WATCH -> R.string.live_hr_status_no_watch
            HeartRateProblem.NO_PERMISSION -> R.string.live_hr_status_no_permission
            HeartRateProblem.BLUETOOTH_OFF -> R.string.live_hr_status_bluetooth_off
            HeartRateProblem.NOT_REACHED, HeartRateProblem.LOST -> R.string.live_hr_status_not_reached
            HeartRateProblem.NO_HEART_RATE -> R.string.live_hr_status_no_heart_rate
        },
    )
}

/** What the user can do about [status], when there is something. */
private fun hint(status: LiveStatus): Int? = when (status) {
    LiveStatus.NoSignal -> R.string.live_hr_hint_broadcast
    LiveStatus.NoContact -> R.string.live_hr_hint_no_contact
    LiveStatus.WaitingForSync -> R.string.live_hr_hint_waiting_for_sync
    is LiveStatus.Failed -> when (status.problem) {
        HeartRateProblem.NO_WATCH -> R.string.live_hr_hint_no_watch
        HeartRateProblem.NO_PERMISSION -> R.string.live_hr_hint_no_permission
        HeartRateProblem.BLUETOOTH_OFF -> R.string.live_hr_hint_bluetooth_off
        HeartRateProblem.NOT_REACHED -> R.string.live_hr_hint_not_reached
        HeartRateProblem.LOST -> R.string.live_hr_hint_lost
        // The watch may offer its heart rate only while the broadcast is on.
        HeartRateProblem.NO_HEART_RATE -> R.string.live_hr_hint_broadcast
    }
    else -> null
}

@Composable
private fun Hint(text: String, action: Pair<String, () -> Unit>?) {
    Surface(
        Modifier.fillMaxWidth().testTag("live-hr-hint"),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = if (action == null) 12.dp else 8.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(AppIcons.Info, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text(text, style = MaterialTheme.typography.bodyMedium)
            }
            if (action != null) {
                Spacer(Modifier.height(8.dp))
                FilledTonalButton(onClick = action.second, modifier = Modifier.align(Alignment.End).testTag("live-hr-action")) {
                    Text(action.first)
                }
            }
        }
    }
}

@Composable
private fun RecordCard(state: LiveHeartRateState, formatter: MetricFormatter, onStart: () -> Unit, onStop: () -> Unit) {
    Panel(Modifier.testTag("live-hr-record")) {
        val recording = state.recording
        if (recording != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(AppTheme.data.heartRate))
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.live_hr_recording), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(
                    formatter.duration(recording.elapsedMillis / 1_000).number,
                    style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                    modifier = Modifier.testTag("live-hr-elapsed"),
                )
            }
            Spacer(Modifier.height(14.dp))
            val soFar = recording.soFar
            if (soFar == null) {
                Text(
                    stringResource(R.string.live_hr_recording_waiting),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                SummaryValues(soFar, formatter, withDuration = false)
            }
            Spacer(Modifier.height(16.dp))
            Button(onClick = onStop, modifier = Modifier.fillMaxWidth().testTag("live-hr-stop")) {
                Text(stringResource(R.string.live_hr_record_stop))
            }
        } else {
            when (val result = state.lastResult) {
                null -> {
                    Text(stringResource(R.string.live_hr_record_title), style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Body(stringResource(R.string.live_hr_record_body))
                }
                is RecordingResult.Saved -> {
                    Text(stringResource(R.string.live_hr_saved_title), style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(12.dp))
                    SummaryValues(result.summary, formatter)
                }
                is RecordingResult.NotSaved -> {
                    Text(
                        stringResource(R.string.live_hr_not_saved_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.height(12.dp))
                    SummaryValues(result.summary, formatter)
                }
                RecordingResult.Empty -> {
                    Text(stringResource(R.string.live_hr_empty_title), style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Body(stringResource(R.string.live_hr_empty_body))
                }
            }
            Spacer(Modifier.height(16.dp))
            Button(onClick = onStart, enabled = state.canRecord, modifier = Modifier.fillMaxWidth().testTag("live-hr-start")) {
                Text(stringResource(R.string.live_hr_record_start))
            }
        }
    }
}

@Composable
private fun Body(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun RecordingRow(recording: HeartRateRecording, clock: Clock, formatter: MetricFormatter, onClick: () -> Unit) {
    val summary = recording.summary
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().testTag("live-hr-recording-${recording.id}"),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(AppIcons.Heart, contentDescription = null, tint = AppTheme.data.heartRate, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(recordingStart(summary.startedAtEpochMillis, clock), style = MaterialTheme.typography.titleSmall, maxLines = 1)
                Text(
                    stringResource(
                        R.string.live_hr_recording_row,
                        formatter.duration(summary.durationMillis / 1_000).number,
                        summary.minBpm,
                        summary.maxBpm,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.width(8.dp))
            LabeledQuantity(stringResource(R.string.live_hr_average), formatter.heartRate(summary.averageBpm))
            Icon(AppIcons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp))
        }
    }
}

/** "Sun 15 Nov · 18:00", in the phone's time zone. */
internal fun recordingStart(epochMillis: Long, clock: Clock): String =
    formatSessionStart(LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), clock.zone), LocalDate.now(clock))

/** The cards of the heart-rate screens, alike the app's other cards. */
@Composable
internal fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.padding(18.dp), content = content)
    }
}
