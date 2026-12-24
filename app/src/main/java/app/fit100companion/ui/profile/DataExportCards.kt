package app.fit100companion.ui.profile

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fit100companion.R
import app.fit100companion.export.AutoBackupState
import app.fit100companion.export.ShareExport
import app.fit100companion.export.bulk.PortableExportPlan
import app.fit100companion.ui.activities.restoredNothingNew
import app.fit100companion.ui.activities.restoredSentences
import app.fit100companion.ui.components.AppIcons
import app.fit100companion.ui.components.InUiLocale
import app.fit100companion.ui.components.uiDate
import app.fit100companion.ui.components.uiDateTime
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.FormatStyle

/** The two ways to take all data elsewhere: the portable export for other apps, and the full backup for this app. */
@Composable
fun DataExportSection(viewModel: DataExportViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val exportChooser = stringResource(R.string.export_chooser_zip)
    val backupChooser = stringResource(R.string.backup_chooser)
    val share by viewModel.share.collectAsStateWithLifecycle()
    // Counted again whenever Profile is shown, so a sync or an import since shows in the numbers.
    LaunchedEffect(viewModel) { viewModel.refresh() }
    LaunchedEffect(share) {
        val request = share ?: return@LaunchedEffect
        context.startActivity(ShareExport.intent(context, request.file, request.mimeType, if (request.backup) backupChooser else exportChooser))
        viewModel.shareShown()
    }
    val saveExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri -> uri?.let(viewModel::saveExport) }
    val saveBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri -> uri?.let(viewModel::saveBackup) }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(viewModel::restore) }
    val auto by viewModel.autoBackup.collectAsStateWithLifecycle()
    val chooseFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let(viewModel::chooseBackupFolder) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ExportAllCard(
            state = state,
            onDays = viewModel::setDays,
            onAllDays = viewModel::showAllDays,
            onIncludeDaily = viewModel::setIncludeDaily,
            onSave = { viewModel.exportFileName()?.let(saveExport::launch) },
            onShare = viewModel::shareExport,
            onDismiss = viewModel::dismissOutcome,
        )
        BackupCard(
            state = state,
            onSave = { saveBackup.launch(viewModel.backupFileName()) },
            onShare = viewModel::shareBackup,
            onRestore = { restore.launch(arrayOf("*/*")) },
            auto = auto.takeIf { viewModel.hasAutoBackup },
            onBackUpNow = { if (auto.folderName == null) chooseFolder.launch(null) else viewModel.backUpNow() },
            onChooseFolder = { chooseFolder.launch(null) },
        )
    }
}

@Composable
fun ExportAllCard(
    state: DataExportState,
    onDays: (LocalDate, LocalDate) -> Unit = { _, _ -> },
    onAllDays: () -> Unit = {},
    onIncludeDaily: (Boolean) -> Unit = {},
    onSave: () -> Unit = {},
    onShare: () -> Unit = {},
    onDismiss: () -> Unit = {},
) {
    var pickingDays by remember { mutableStateOf(false) }
    val selection = state.selection
    val plan = state.plan
    val busy = state.work != DataExportState.Work.Idle
    ExportCard(Modifier.testTag("export-all")) {
        CardHeading(AppIcons.Download, stringResource(R.string.export_all_title), stringResource(R.string.export_all_body))
        HorizontalDivider(Modifier.padding(vertical = 14.dp), color = MaterialTheme.colorScheme.outlineVariant)
        when {
            state.inventory == null -> Muted(stringResource(R.string.export_loading))
            selection == null || plan == null -> Muted(stringResource(R.string.export_empty), Modifier.testTag("export-empty"))
            else -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.export_days), style = MaterialTheme.typography.labelLarge)
                        Text(
                            stringResource(R.string.export_days_value, longDate(selection.from), longDate(selection.to)),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("export-days"),
                        )
                    }
                    val all = state.inventory.defaultSelection()
                    if (all != null && (all.from != selection.from || all.to != selection.to)) {
                        TextButton(onClick = onAllDays, enabled = !busy, modifier = Modifier.testTag("export-all-days")) { Text(stringResource(R.string.export_days_all)) }
                    }
                    TextButton(onClick = { pickingDays = true }, enabled = !busy, modifier = Modifier.testTag("export-change-days")) {
                        Text(stringResource(R.string.export_days_change))
                    }
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .toggleable(selection.includeDaily, enabled = !busy, role = Role.Checkbox, onValueChange = onIncludeDaily)
                        .testTag("export-include-daily"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = selection.includeDaily, onCheckedChange = null, enabled = !busy, modifier = Modifier.padding(end = 12.dp))
                    Column(Modifier.weight(1f).padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(stringResource(R.string.export_include_daily), style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(R.string.export_include_daily_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = onSave, enabled = !busy && !plan.isEmpty, modifier = Modifier.testTag("export-save")) { Text(stringResource(R.string.export_save)) }
                    IconButton(onClick = onShare, enabled = !busy && !plan.isEmpty, modifier = Modifier.testTag("export-share")) {
                        Icon(AppIcons.Share, contentDescription = stringResource(R.string.export_share))
                    }
                    Spacer(Modifier.width(8.dp))
                    ExportCount(plan, Modifier.weight(1f))
                }
                if (pickingDays) {
                    DaysDialog(
                        first = state.inventory.span?.start ?: selection.from,
                        last = state.inventory.span?.endInclusive ?: selection.to,
                        onPick = { from, to ->
                            pickingDays = false
                            onDays(from, to)
                        },
                        onDismiss = { pickingDays = false },
                    )
                }
            }
        }
        WorkAndOutcome(state, backup = false, onDismiss = onDismiss)
    }
}

/** How many trainings, sits, days and files the export holds, next to its button. */
@Composable
private fun ExportCount(plan: PortableExportPlan, modifier: Modifier = Modifier) {
    val text = if (plan.isEmpty) {
        stringResource(R.string.export_nothing)
    } else {
        listOfNotNull(
            pluralStringResource(R.plurals.export_count_trainings, plan.trainings.size, plan.trainings.size),
            plan.meditations.size.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.export_count_meditations, it, it) },
        ).joinToString(" · ") +
            (if (plan.selection.includeDaily) " " + pluralStringResource(R.plurals.export_count_days, plan.days, plan.days) else "")
    }
    Column(modifier.testTag("export-count").semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, horizontalAlignment = Alignment.End) {
        Text(text, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.End)
        if (!plan.isEmpty) {
            Text(
                pluralStringResource(R.plurals.export_count_files, plan.files.size, plan.files.size),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.End,
            )
        }
    }
}

@Composable
fun BackupCard(
    state: DataExportState,
    onSave: () -> Unit = {},
    onShare: () -> Unit = {},
    onRestore: () -> Unit = {},
    /** The automatic backup; null where the app keeps none. */
    auto: AutoBackupState? = null,
    onBackUpNow: () -> Unit = {},
    onChooseFolder: () -> Unit = {},
) {
    val busy = state.work != DataExportState.Work.Idle
    val inventory = state.inventory
    ExportCard(Modifier.testTag("backup")) {
        Row(verticalAlignment = Alignment.Top) {
            Icon(AppIcons.Shield, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(14.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.backup_title), style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(R.string.backup_badge),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(MaterialTheme.colorScheme.secondaryContainer)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                Text(stringResource(R.string.backup_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 14.dp), color = MaterialTheme.colorScheme.outlineVariant)
        if (inventory != null) {
            val parts = listOfNotNull(
                pluralStringResource(R.plurals.export_count_trainings, inventory.trainings.size, inventory.trainings.size),
                inventory.meditations.size.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.export_count_meditations, it, it) },
                state.backupDays.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.backup_count_days, it, it) },
                state.heartRateRecordings.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.backup_count_recordings, it, it) },
            )
            Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("backup-count"))
        }
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(onClick = onSave, enabled = !busy && inventory != null, modifier = Modifier.testTag("backup-save")) { Text(stringResource(R.string.backup_save)) }
            IconButton(onClick = onShare, enabled = !busy && inventory != null, modifier = Modifier.testTag("backup-share")) {
                Icon(AppIcons.Share, contentDescription = stringResource(R.string.export_share))
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onRestore, enabled = !busy, modifier = Modifier.testTag("backup-restore")) { Text(stringResource(R.string.backup_restore)) }
        }
        WorkAndOutcome(state, backup = true)
        if (auto != null) AutomaticBackup(auto, busy, onBackUpNow, onChooseFolder)
    }
}

/**
 * The automatic backup into the user's folder: where it goes and when it last went, a failure
 * in plain sight until a backup works again, "Back up now", and the folder to choose or change.
 */
@Composable
private fun AutomaticBackup(auto: AutoBackupState, busy: Boolean, onBackUpNow: () -> Unit, onChooseFolder: () -> Unit) {
    HorizontalDivider(Modifier.padding(vertical = 14.dp), color = MaterialTheme.colorScheme.outlineVariant)
    Column(Modifier.testTag("auto-backup"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.auto_backup_title), style = MaterialTheme.typography.titleSmall)
        val folder = auto.folderName
        if (folder == null) {
            Muted(stringResource(R.string.auto_backup_none))
        } else {
            Muted(stringResource(R.string.auto_backup_folder, folder), Modifier.testTag("auto-backup-folder"))
            val last = auto.lastBackupMillis
            Text(
                if (last == null) stringResource(R.string.auto_backup_never) else stringResource(R.string.auto_backup_last, dateTime(last)),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("auto-backup-last").semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        auto.failure?.let { reason ->
            Text(
                stringResource(R.string.auto_backup_failed, reason),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("auto-backup-failure").semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = onBackUpNow, enabled = !busy && !auto.running, modifier = Modifier.testTag("auto-backup-now")) {
            Text(stringResource(R.string.auto_backup_now))
        }
        Spacer(Modifier.weight(1f))
        TextButton(onClick = onChooseFolder, enabled = !auto.running, modifier = Modifier.testTag("auto-backup-folder-choose")) {
            Text(stringResource(if (auto.folderName == null) R.string.auto_backup_choose else R.string.auto_backup_change))
        }
    }
    if (auto.running) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 10.dp))
}

/** Progress while a file is written or a backup restored, and how the last one ended. */
@Composable
private fun WorkAndOutcome(state: DataExportState, backup: Boolean, onDismiss: () -> Unit = {}) {
    when (val work = state.work) {
        is DataExportState.Work.Exporting -> if (work.backup == backup) {
            LinearProgressIndicator(
                progress = { if (work.total > 0) work.done / work.total.toFloat() else 0f },
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            )
            if (work.total > 0) Muted(stringResource(R.string.export_working, work.done, work.total), Modifier.padding(top = 6.dp))
        }
        DataExportState.Work.Restoring -> if (backup) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp))
            Muted(stringResource(R.string.backup_restoring), Modifier.padding(top = 6.dp))
        }
        DataExportState.Work.Idle -> Unit
    }
    val text = when (val outcome = state.outcome) {
        is DataExportState.Outcome.Saved -> stringResource(R.string.export_saved, outcome.fileName)
        is DataExportState.Outcome.Failed -> stringResource(R.string.export_failed_body, outcome.reason)
        is DataExportState.Outcome.Restored -> if (backup) restoreMessage(outcome) else null
        null -> null
    }
    // Each outcome shows once, on the card it belongs to.
    if (text != null && state.outcome?.backup == backup) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 10.dp).testTag(if (backup) "backup-outcome" else "export-outcome").semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

@Composable
private fun restoreMessage(outcome: DataExportState.Outcome.Restored): String {
    val summary = outcome.summary
    if (summary.backups == 0 && summary.rawRecordFiles == 0) {
        return stringResource(if (summary.unreadable > 0) R.string.import_unreadable else R.string.import_not_activity_file)
    }
    if (summary.restoredNothingNew()) return stringResource(R.string.backup_restored_nothing_new)
    val activities = summary.added.size.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.import_added, it, it) }
    return (listOfNotNull(activities) + restoredSentences(summary)).joinToString(" ")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DaysDialog(first: LocalDate, last: LocalDate, onPick: (LocalDate, LocalDate) -> Unit, onDismiss: () -> Unit) {
    InUiLocale {
        fun LocalDate.millis(): Long = atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
        fun Long.date(): LocalDate = Instant.ofEpochMilli(this).atZone(ZoneOffset.UTC).toLocalDate()
        val firstMillis = first.millis()
        val lastMillis = last.millis()
        // Only days the phone holds anything for can be picked.
        val state = rememberDateRangePickerState(
            initialSelectedStartDateMillis = firstMillis,
            initialSelectedEndDateMillis = lastMillis,
            initialDisplayedMonthMillis = lastMillis,
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis in firstMillis..lastMillis

                override fun isSelectableYear(year: Int) = year in first.year..last.year
            },
        )
        DatePickerDialog(
            onDismissRequest = onDismiss,
            confirmButton = {
                TextButton(
                    enabled = state.selectedStartDateMillis != null,
                    onClick = {
                        val from = state.selectedStartDateMillis!!.date()
                        onPick(from, state.selectedEndDateMillis?.date() ?: from)
                    },
                    modifier = Modifier.testTag("export-days-apply"),
                ) { Text(stringResource(R.string.filter_apply)) }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.filter_cancel)) } },
        ) {
            InUiLocale {
                DateRangePicker(state = state, modifier = Modifier.weight(1f), showModeToggle = false, title = {
                    Text(stringResource(R.string.export_days_title), modifier = Modifier.padding(start = 24.dp, end = 12.dp, top = 16.dp))
                })
            }
        }
    }
}

@Composable
private fun ExportCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Card(
        modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.padding(18.dp)) { content() }
    }
}

@Composable
private fun CardHeading(icon: ImageVector, title: String, body: String) {
    Row(verticalAlignment = Alignment.Top) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(14.dp))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Muted(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
}

private val dateFormat get() = uiDate(FormatStyle.MEDIUM)

private fun longDate(date: LocalDate): String = dateFormat.format(date)

private val dateTimeFormat get() = uiDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)

private fun dateTime(millis: Long): String = dateTimeFormat.format(Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault()))
