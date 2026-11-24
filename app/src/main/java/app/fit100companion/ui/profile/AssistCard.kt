package app.fit100companion.ui.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fit100companion.R
import app.fit100companion.assist.AssistAttempt
import app.fit100companion.assist.AssistPolicy
import app.fit100companion.assist.AssistRecord
import app.fit100companion.assist.AssistStatus
import app.fit100companion.assist.SdkLookup
import app.fit100companion.export.ShareSyncLog
import app.fit100companion.sync.WatchController
import app.fit100companion.sync.WatchPhase
import java.time.Clock
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * GPS assist data: how current the watch's data is and until when, the user's "update now", the
 * update's log, the download address and its setup, and, always visible, that only the user
 * starts an update and where the data comes from. Without a download address (as every install
 * starts) the card asks for one instead of offering the update.
 */
@Composable
fun AssistCard(watch: WatchController, clock: Clock, source: AssistSourceViewModel? = null) {
    val record by watch.assist.collectAsStateWithLifecycle()
    val state by watch.state.collectAsStateWithLifecycle()
    val current = record ?: return
    val baseUrl = source?.baseUrl?.collectAsStateWithLifecycle()?.value
    val sourceState = source?.state?.collectAsStateWithLifecycle()?.value ?: AssistSourceState.Idle
    var confirming by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val now = clock.millis()
    val updating = state.phase as? WatchPhase.UpdatingAssist
    val subject = stringResource(R.string.assist_log_subject)
    val chooser = stringResource(R.string.assist_log_chooser)
    Card(
        Modifier.fillMaxWidth().testTag("assist"),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.assist_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.assist_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (source != null && baseUrl == null) {
                Text(
                    stringResource(R.string.assist_source_missing),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 4.dp).testTag("assist-source-missing"),
                )
                SourceSetup(source, sourceState, hasAddress = false)
            }
            if (source == null || baseUrl != null) Text(
                statusText(current, now, clock),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 4.dp).testTag("assist-status").semantics { liveRegion = LiveRegionMode.Polite },
            )
            current.lastSuccess?.let {
                Text(stringResource(R.string.assist_last_updated, dateTime(it.atMillis, clock)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (updating == null) attemptText(current, clock)?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("assist-attempt"))
            }
            if (updating != null) {
                Text(
                    if (updating.total == 0) stringResource(R.string.watch_step_assist_preparing) else stringResource(R.string.watch_step_assist_sending, updating.acknowledged, updating.total),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("assist-progress").semantics { liveRegion = LiveRegionMode.Polite },
                )
                if (updating.total == 0) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(progress = { updating.acknowledged.toFloat() / updating.total }, modifier = Modifier.fillMaxWidth())
                }
            }
            val next = AssistPolicy.nextManualMillis(current, now)
            // The watch was not reachable: the user already said yes to this update, so trying again starts it at once.
            val retry = failedAttempt(current)?.outcome == AssistAttempt.UNREACHABLE
            if (source == null || baseUrl != null) Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(
                    onClick = { if (current.lastSuccess == null && !retry) confirming = true else watch.updateAssistData() },
                    enabled = !state.phase.busy && next == null,
                    modifier = Modifier.testTag("assist-update"),
                ) { Text(stringResource(if (retry) R.string.assist_try_again else R.string.assist_update_now)) }
                Spacer(Modifier.weight(1f))
                if (current.lastAttempt != null) {
                    TextButton(
                        onClick = { watch.assistLog()?.let { context.startActivity(ShareSyncLog.intent(context, it, subject, chooser, "fit100-companion-gps-assist-log.txt")) } },
                        modifier = Modifier.testTag("assist-share"),
                    ) { Text(stringResource(R.string.assist_share_log)) }
                }
            }
            if (next != null && (source == null || baseUrl != null)) {
                Text(stringResource(R.string.assist_next_possible, dateTime(next, clock)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (source != null && baseUrl != null) {
                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
                Text(stringResource(R.string.assist_source_title), style = MaterialTheme.typography.titleSmall)
                // Only that an address is set: the app never shows the address itself.
                Text(
                    stringResource(R.string.assist_source_set),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("assist-source-set"),
                )
                SourceSetup(source, sourceState, hasAddress = true)
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
            Text(
                stringResource(R.string.assist_manual_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("assist-manual"),
            )
            Text(
                stringResource(R.string.assist_source_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp).testTag("assist-source"),
            )
        }
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(stringResource(R.string.assist_confirm_title)) },
            text = { Text(stringResource(R.string.assist_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirming = false
                        watch.updateAssistData()
                    },
                    modifier = Modifier.testTag("assist-confirm"),
                ) { Text(stringResource(R.string.assist_confirm_run)) }
            },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text(stringResource(R.string.filter_cancel)) } },
        )
    }
}

/**
 * Reading the download address from IDO's SDK, or entering it by hand, and what came of it. The
 * field for entering it always starts empty: the address set is never shown.
 */
@Composable
private fun SourceSetup(source: AssistSourceViewModel, state: AssistSourceState, hasAddress: Boolean) {
    var manual by rememberSaveable { mutableStateOf(false) }
    var text by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(state) {
        if (state is AssistSourceState.Saved) {
            manual = false
            text = ""
        }
    }
    val reading = state == AssistSourceState.Reading
    Column(Modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(
            onClick = source::readFromSdk,
            enabled = !reading,
            modifier = Modifier.testTag("assist-source-fetch"),
        ) { Text(stringResource(R.string.assist_source_fetch)) }
        if (reading) {
            Text(
                stringResource(R.string.assist_source_reading),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("assist-source-reading").semantics { liveRegion = LiveRegionMode.Polite },
            )
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        SourceMessage(state, hasAddress)
        if (!manual) {
            TextButton(
                onClick = { manual = true },
                enabled = !reading,
                modifier = Modifier.testTag("assist-source-manual"),
            ) { Text(stringResource(R.string.assist_source_manual)) }
        } else {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(stringResource(R.string.assist_source_field)) },
                placeholder = { Text(stringResource(R.string.assist_source_field_hint)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (source.enter(text)) text = "" }),
                modifier = Modifier.fillMaxWidth().testTag("assist-source-field"),
            )
            OutlinedButton(
                onClick = { if (source.enter(text)) text = "" },
                enabled = !reading && text.isNotBlank(),
                modifier = Modifier.testTag("assist-source-save"),
            ) { Text(stringResource(R.string.assist_source_save)) }
        }
    }
}

/** The outcome of the last setup step, in plain words; nothing while idle or reading. */
@Composable
private fun SourceMessage(state: AssistSourceState, hasAddress: Boolean) {
    val kept = if (hasAddress) " " + stringResource(R.string.assist_source_kept) else ""
    val (message, error) = when (state) {
        AssistSourceState.Idle, AssistSourceState.Reading -> return
        is AssistSourceState.Saved -> stringResource(if (state.fromSdk) R.string.assist_source_saved_sdk else R.string.assist_source_saved_manual) to false
        AssistSourceState.InvalidEntry -> stringResource(R.string.assist_source_invalid) + kept to true
        is AssistSourceState.LookupFailed -> when (val result = state.result) {
            is SdkLookup.HttpStatus -> stringResource(R.string.assist_source_http, result.code)
            SdkLookup.UnexpectedContent -> stringResource(R.string.assist_source_unexpected)
            SdkLookup.Unreachable, is SdkLookup.Found -> stringResource(R.string.assist_source_unreachable)
        } + kept to true
    }
    Text(
        message,
        style = MaterialTheme.typography.bodySmall,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("assist-source-message").semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun statusText(record: AssistRecord, now: Long, clock: Clock): String {
    val until = AssistPolicy.validUntilMillis(record)?.let { dateTime(it, clock) }.orEmpty()
    return when (AssistPolicy.status(record, now)) {
        AssistStatus.NEVER -> stringResource(R.string.assist_status_never)
        AssistStatus.CURRENT -> stringResource(R.string.assist_status_current, until)
        AssistStatus.EXPIRING -> stringResource(R.string.assist_status_expiring, until)
        AssistStatus.EXPIRED -> stringResource(R.string.assist_status_expired, until)
    }
}

/** The last attempt, when it did not succeed and came after the last success; null otherwise. */
private fun failedAttempt(record: AssistRecord): AssistAttempt? {
    val attempt = record.lastAttempt ?: return null
    if (attempt.succeeded) return null
    if (record.lastSuccess?.let { it.atMillis >= attempt.atMillis } == true) return null
    return attempt
}

/** What became of [failedAttempt], in plain words; null when there is none. */
@Composable
private fun attemptText(record: AssistRecord, clock: Clock): String? {
    val attempt = failedAttempt(record) ?: return null
    if (attempt.outcome == AssistAttempt.UNREACHABLE) return stringResource(R.string.assist_attempt_unreachable, dateTime(attempt.atMillis, clock))
    val reason = when (attempt.outcome) {
        AssistAttempt.STOPPED -> stringResource(R.string.assist_attempt_stopped)
        AssistAttempt.DOWNLOAD_FAILED -> stringResource(R.string.assist_attempt_download)
        AssistAttempt.NOT_CONNECTED -> stringResource(R.string.assist_attempt_not_connected)
        AssistAttempt.NOTHING_NEWER -> stringResource(R.string.assist_attempt_nothing_newer)
        AssistAttempt.STARTED -> stringResource(R.string.assist_attempt_unfinished)
        "GPS_IN_USE" -> stringResource(R.string.assist_attempt_gps_in_use)
        else -> stringResource(R.string.assist_attempt_watch, attempt.outcome.lowercase().replace('_', ' '))
    }
    return stringResource(R.string.assist_attempt, dateTime(attempt.atMillis, clock), reason)
}

private val format = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)

private fun dateTime(millis: Long, clock: Clock): String = format.format(Instant.ofEpochMilli(millis).atZone(clock.zone))
