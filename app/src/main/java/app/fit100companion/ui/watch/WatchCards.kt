package app.fit100companion.ui.watch

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.fit100companion.R
import app.fit100companion.export.ShareSyncLog
import app.fit100companion.protocol.sync.SyncDataType
import app.fit100companion.sync.SyncOutcome
import app.fit100companion.sync.TypeStatus
import app.fit100companion.sync.WatchPhase
import app.fit100companion.sync.WatchUiState
import app.fit100companion.ui.components.AppIcons
import app.fit100companion.ui.components.uiDateTime
import app.fit100companion.ui.components.uiTime
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.format.FormatStyle
import kotlinx.coroutines.launch

/** The watch card in Profile: pairing, syncing, status and details. */
@Composable
fun WatchCard(
    state: WatchUiState,
    actions: WatchActions,
    onStop: () -> Unit,
    onForget: () -> Unit,
    clock: Clock,
    onReadLog: () -> String? = { null },
    onReadRawRecords: suspend () -> String? = { null },
) {
    var confirmForget by remember { mutableStateOf(false) }
    var showLog by remember { mutableStateOf(false) }
    var noRawRecords by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val rawSubject = stringResource(R.string.watch_raw_subject)
    val rawChooser = stringResource(R.string.watch_raw_share_title)
    Card(
        Modifier.fillMaxWidth().testTag("watch-card"),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(AppIcons.Watch, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(14.dp))
                Text(
                    state.paired?.name ?: stringResource(R.string.profile_watch_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
            }
            val paired = state.paired
            if (paired == null) {
                Text(stringResource(R.string.watch_unpaired_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = actions.pair, modifier = Modifier.testTag("watch-pair")) { Text(stringResource(R.string.watch_pair)) }
            } else {
                StatusLine(state, clock)
                val details = listOfNotNull(
                    state.info?.batteryPercent?.let { stringResource(R.string.watch_battery, it) },
                    state.info?.firmware?.let { stringResource(R.string.watch_firmware, it) },
                )
                if (details.isNotEmpty()) {
                    Text(details.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                // The watch answers any device in range without pairing (a device test proved it); say so plainly.
                Text(
                    stringResource(R.string.watch_security_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("watch-security-note"),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    SyncButton(state.phase, actions.sync, onStop)
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { confirmForget = true }, enabled = !state.phase.busy, modifier = Modifier.testTag("watch-forget")) {
                        Text(stringResource(R.string.watch_forget))
                    }
                }
            }
            if (!state.phase.busy && (state.hasDiagnostics || paired != null)) {
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (state.hasDiagnostics) {
                        TextButton(
                            onClick = { showLog = true },
                            contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                            modifier = Modifier.height(36.dp).testTag("watch-log"),
                        ) {
                            Icon(AppIcons.Info, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.watch_log_view))
                        }
                    }
                    // Every byte the watch sent that is kept on the phone, for decoding what the app cannot read yet.
                    TextButton(
                        onClick = {
                            scope.launch {
                                val report = runCatching { onReadRawRecords() }.getOrNull()
                                noRawRecords = report == null
                                if (report != null) {
                                    context.startActivity(
                                        ShareSyncLog.intent(context, report, rawSubject, rawChooser, ShareSyncLog.RAW_RECORDS_FILE_NAME),
                                    )
                                }
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                        modifier = Modifier.height(36.dp).testTag("watch-raw-share"),
                    ) {
                        Icon(AppIcons.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.watch_raw_share))
                    }
                }
                if (noRawRecords) {
                    Text(
                        stringResource(R.string.watch_raw_none),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("watch-raw-none"),
                    )
                }
            }
            actions.notice?.let { Notice(it) }
        }
    }
    if (showLog) SyncLogDialog(onReadLog) { showLog = false }
    if (confirmForget) {
        AlertDialog(
            onDismissRequest = { confirmForget = false },
            title = { Text(stringResource(R.string.watch_forget_confirm_title)) },
            text = { Text(stringResource(R.string.watch_forget_confirm_body)) },
            confirmButton = {
                TextButton(onClick = { confirmForget = false; onForget() }, modifier = Modifier.testTag("watch-forget-confirm")) {
                    Text(stringResource(R.string.watch_forget_confirm))
                }
            },
            dismissButton = { TextButton(onClick = { confirmForget = false }) { Text(stringResource(R.string.watch_cancel)) } },
        )
    }
}

/** A slim sync bar for the top of Home, shown once a watch is paired. */
@Composable
fun SyncStatusBar(state: WatchUiState, actions: WatchActions, onStop: () -> Unit, clock: Clock, modifier: Modifier = Modifier) {
    Card(
        modifier.fillMaxWidth().testTag("sync-bar"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(AppIcons.Watch, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) { StatusLine(state, clock, compact = true) }
                Spacer(Modifier.width(8.dp))
                SyncButton(state.phase, actions.sync, onStop, compact = true)
            }
            actions.notice?.let { Notice(it) }
        }
    }
}

@Composable
private fun SyncButton(phase: WatchPhase, onSync: () -> Unit, onStop: () -> Unit, compact: Boolean = false) {
    if (phase.busy) {
        OutlinedButton(onClick = onStop, enabled = phase != WatchPhase.Stopping, modifier = Modifier.testTag("watch-stop")) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.watch_stop))
        }
    } else if (compact) {
        FilledTonalButton(onClick = onSync, modifier = Modifier.testTag("watch-sync")) { Text(stringResource(R.string.watch_sync_now)) }
    } else {
        Button(onClick = onSync, modifier = Modifier.testTag("watch-sync")) { Text(stringResource(R.string.watch_sync_now)) }
    }
}

@Composable
private fun StatusLine(state: WatchUiState, clock: Clock, compact: Boolean = false) {
    val (text, isProblem) = statusText(state, clock)
    Text(
        text,
        style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
        color = if (isProblem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("watch-status"),
    )
    val outcome = state.lastOutcome
    if (!compact && !state.phase.busy && outcome != null && outcome.kind != SyncOutcome.Kind.COMPLETE) {
        Text(lastSyncText(state.lastSyncMillis, clock), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (outcome.types.isNotEmpty()) TypeRows(outcome.types)
        // Where exactly the watch stopped, for the user who reports a problem back.
        if (isProblem && outcome.detail != null) {
            SelectionContainer {
                Text(
                    stringResource(R.string.watch_outcome_detail, outcome.detail),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("watch-detail"),
                )
            }
        }
    }
}

/** The status sentence, and whether it reports a problem. */
@Composable
private fun statusText(state: WatchUiState, clock: Clock): Pair<String, Boolean> {
    val res = LocalResources.current
    SyncWording.step(res, state.phase)?.let { return it to false }
    val outcome = state.lastOutcome ?: return lastSyncText(state.lastSyncMillis, clock) to false
    return SyncWording.outcome(res, outcome) to SyncWording.isProblem(outcome)
}

@Composable
private fun lastSyncText(millis: Long?, clock: Clock): String {
    millis ?: return stringResource(R.string.watch_never_synced)
    val at = Instant.ofEpochMilli(millis).atZone(clock.zone)
    val formatted = if (at.toLocalDate() == LocalDate.now(clock)) {
        at.format(uiTime(FormatStyle.SHORT))
    } else {
        at.format(uiDateTime(FormatStyle.SHORT))
    }
    return stringResource(R.string.watch_last_sync, formatted)
}

@Composable
private fun typeName(type: SyncDataType): String = SyncWording.typeName(LocalResources.current, type)

/** Each type of the last sync with how it fared, so the user sees at once what is missing. */
@Composable
private fun TypeRows(types: List<TypeStatus>) {
    Column(Modifier.padding(vertical = 2.dp).testTag("watch-types"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (status in types) {
            val name = typeName(status.type).replaceFirstChar { it.uppercase() }
            val (icon, tint, text) = when (status.state) {
                TypeStatus.State.SYNCED -> Triple(AppIcons.Check, MaterialTheme.colorScheme.primary, stringResource(R.string.watch_type_synced, name))
                TypeStatus.State.EMPTY -> Triple(AppIcons.Info, MaterialTheme.colorScheme.onSurfaceVariant, stringResource(R.string.watch_type_empty, name))
                TypeStatus.State.NO_ANSWER -> Triple(AppIcons.Info, MaterialTheme.colorScheme.onSurfaceVariant, stringResource(R.string.watch_type_no_answer, name))
                TypeStatus.State.FAILED -> Triple(AppIcons.Close, MaterialTheme.colorScheme.error, stringResource(R.string.watch_type_failed, name))
                TypeStatus.State.NOT_REACHED -> Triple(AppIcons.Info, MaterialTheme.colorScheme.onSurfaceVariant, stringResource(R.string.watch_type_not_reached, name))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

/** The last sync's diagnostic log, readable on the phone and ready to share. */
@Composable
private fun SyncLogDialog(readLog: () -> String?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val log = remember { runCatching(readLog).getOrNull() }
    val resources = LocalResources.current
    val shown = remember(log, resources) {
        log?.let { logExcerpt(it, earlier = { count -> resources.getQuantityString(R.plurals.watch_log_earlier, count, count) }) }
    }
    val subject = stringResource(R.string.watch_log_subject)
    val chooser = stringResource(R.string.watch_log_share_title)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.watch_log_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.watch_log_body), style = MaterialTheme.typography.bodyMedium)
                if (shown == null) {
                    Text(stringResource(R.string.watch_log_missing), style = MaterialTheme.typography.bodyMedium)
                } else {
                    Surface(color = MaterialTheme.colorScheme.surfaceContainerLowest, shape = RoundedCornerShape(10.dp)) {
                        SelectionContainer {
                            Text(
                                shown,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                lineHeight = 14.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 360.dp)
                                    .verticalScroll(rememberScrollState())
                                    .padding(10.dp)
                                    .testTag("watch-log-text"),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { log?.let { context.startActivity(ShareSyncLog.intent(context, it, subject, chooser)) } },
                enabled = log != null,
                modifier = Modifier.testTag("watch-log-share"),
            ) {
                Icon(AppIcons.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.watch_log_share))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.watch_log_close)) } },
    )
}

/**
 * What the dialog shows of a long log: its header and its last lines, where the sync ended.
 * The shared file always carries the whole log.
 */
internal fun logExcerpt(log: String, earlier: (Int) -> String, maxLines: Int = 400, tailLines: Int = 300): String {
    val lines = log.trimEnd('\n').lines()
    if (lines.size <= maxLines) return lines.joinToString("\n")
    val headerEnd = lines.indexOf("").takeIf { it in 0 until maxLines - tailLines } ?: 0
    val head = lines.subList(0, headerEnd + 1)
    val tail = lines.takeLast(tailLines)
    val left = lines.size - head.size - tail.size
    return (head + earlier(left) + "" + tail).joinToString("\n")
}

@Composable
private fun Notice(res: Int) {
    Text(
        stringResource(res),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.padding(top = 4.dp).testTag("watch-notice"),
    )
}
