package app.fit100companion.ui.activities

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fit100companion.R
import app.fit100companion.export.ExportFormat
import app.fit100companion.export.NotExportable
import app.fit100companion.export.ShareExport
import app.fit100companion.export.ShareRun
import app.fit100companion.importer.ImportSummary
import app.fit100companion.insights.DateFilter
import app.fit100companion.insights.PeriodSummary
import app.fit100companion.model.SportKind
import app.fit100companion.ui.analysis.ExportSheet
import app.fit100companion.ui.components.ActivityRowCard
import app.fit100companion.ui.components.AppIcons
import app.fit100companion.ui.components.EmptyState
import app.fit100companion.ui.components.EmptyStateIcon
import app.fit100companion.ui.components.InUiLocale
import app.fit100companion.ui.components.LabeledQuantity
import app.fit100companion.ui.components.LoadingState
import app.fit100companion.ui.components.LocalFormatter
import app.fit100companion.ui.components.SampleDataBanner
import app.fit100companion.ui.components.SessionEdit
import app.fit100companion.ui.components.SessionEditing
import app.fit100companion.ui.components.formatSessionStart
import app.fit100companion.ui.components.fullBleed
import app.fit100companion.ui.components.sessionTitle
import app.fit100companion.ui.components.uiDatePattern
import app.fit100companion.ui.sport.ActivityImage
import app.fit100companion.ui.sport.labelRes
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@Composable
fun ActivitiesScreen(
    viewModel: ActivitiesViewModel,
    onOpenSession: (String) -> Unit,
    onOpenSettings: () -> Unit,
    /** Takes over several files the user wants to send one at a time. */
    onShareOneByOne: (ShareRun) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // GPX, TCX and FIT files carry no MIME type every file manager agrees on, so every file can be
    // picked; the import tells them apart by their content and counts the ones that are none of them.
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), viewModel::importFiles)
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let(viewModel::importFolder) }
    val failure by viewModel.editFailure.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val failedMessage = stringResource(R.string.session_edit_failed, "%s")
    LaunchedEffect(failure) {
        failure?.let {
            viewModel.clearEditFailure()
            snackbar.showSnackbar(failedMessage.format(it))
        }
    }
    val selecting = state?.selection != null
    BackHandler(enabled = selecting) { viewModel.endSelection() }
    var picking by rememberSaveable { mutableStateOf(false) }
    var formats by remember { mutableStateOf<List<ExportFormat>?>(null) }
    LaunchedEffect(picking) { formats = if (picking) viewModel.shareFormats() else null }
    // The format picked for several activities, while the user says how to send them.
    var howFor by rememberSaveable { mutableStateOf<ExportFormat?>(null) }
    val count = state?.selected?.size ?: 0
    formats?.takeIf { picking }?.let { offered ->
        ExportSheet(
            formats = offered,
            onPick = {
                picking = false
                if (count > 1) howFor = it else viewModel.shareSelected(it)
            },
            onDismiss = { picking = false },
        )
    }
    howFor?.takeIf { count > 1 }?.let { format ->
        ShareWayDialog(
            count = count,
            onPick = { oneByOne ->
                howFor = null
                viewModel.shareSelected(format, oneByOne)
            },
            onDismiss = { howFor = null },
        )
    }
    ShareSteps(viewModel, snackbar, onShareOneByOne)
    Box(Modifier.fillMaxSize()) {
        ActivitiesContent(
            state = state,
            onOpenSession = onOpenSession,
            onOpenSettings = onOpenSettings,
            onToggleSport = viewModel::toggleSport,
            onAllSports = viewModel::clearSports,
            onDates = viewModel::setDates,
            onReset = viewModel::reset,
            onShowWatchData = viewModel::showWatchData,
            onImportFiles = { filePicker.launch(arrayOf("*/*")) },
            onImportFolder = { folderPicker.launch(null) },
            onDismissImport = viewModel::dismissImport,
            canEdit = viewModel::canEdit,
            onRename = viewModel::rename,
            onDelete = viewModel::delete,
            onSelect = viewModel::select,
            onToggleSelected = viewModel::toggleSelected,
            onClearSelection = viewModel::clearSelection,
            onEndSelection = viewModel::endSelection,
            onShare = { picking = true },
        )
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

/** What follows the choice of a format: progress, what cannot be sent, then the share sheet. */
@Composable
private fun ShareSteps(viewModel: ActivitiesViewModel, snackbar: SnackbarHostState, onShareOneByOne: (ShareRun) -> Unit) {
    val share by viewModel.share.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val chooser = stringResource(R.string.selection_chooser)
    val failed = stringResource(R.string.selection_failed, "%s")
    LaunchedEffect(share) {
        when (val current = share) {
            is ShareState.Ready -> {
                viewModel.cancelShare()
                val single = current.files.singleOrNull()
                when {
                    single != null -> context.startActivity(ShareExport.intent(context, single, current.format.mimeType, chooser))
                    current.oneByOne -> onShareOneByOne(ShareRun.of(current.format, current.sessions, current.files))
                    else -> context.startActivity(ShareExport.intent(context, current.files, current.format.mimeType, chooser))
                }
            }
            is ShareState.Failed -> {
                viewModel.cancelShare()
                snackbar.showSnackbar(failed.format(current.reason))
            }
            else -> Unit
        }
    }
    when (val current = share) {
        is ShareState.Exporting -> AlertDialog(
            onDismissRequest = viewModel::cancelShare,
            modifier = Modifier.testTag("share-progress"),
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(pluralStringResource(R.plurals.selection_preparing, current.total, current.total, (current.done + 1).coerceAtMost(current.total)))
                    LinearProgressIndicator(progress = { current.done.toFloat() / current.total }, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = { TextButton(onClick = viewModel::cancelShare) { Text(stringResource(R.string.dialog_cancel)) } },
        )
        is ShareState.Unavailable -> UnavailableDialog(current, onSendRest = viewModel::shareRest, onDismiss = viewModel::cancelShare)
        else -> Unit
    }
}

/** Names every picked activity that has no file in the format, and why; nothing is left out unsaid. */
@Composable
private fun UnavailableDialog(state: ShareState.Unavailable, onSendRest: () -> Unit, onDismiss: () -> Unit) {
    val rest = state.rest.files.size
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("share-unavailable"),
        title = { Text(pluralStringResource(R.plurals.selection_unavailable_title, state.missing.size, state.missing.size, state.format.extension)) },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(state.missing) { missing ->
                    val reason = when (missing.reason) {
                        NotExportable.MEDITATION -> R.string.selection_reason_meditation
                        NotExportable.NO_ROUTE -> R.string.selection_reason_no_route
                        NotExportable.GONE -> R.string.selection_reason_gone
                    }
                    val name = "${sessionTitle(missing.session)}, ${formatSessionStart(missing.session.startLocal, LocalDate.now())}"
                    Text(stringResource(reason, name), style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            if (rest > 0) {
                TextButton(onClick = onSendRest, modifier = Modifier.testTag("share-rest")) {
                    Text(pluralStringResource(R.plurals.selection_send_rest, rest, rest))
                }
            } else {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.selection_ok)) }
            }
        },
        dismissButton = if (rest > 0) {
            { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_cancel)) } }
        } else {
            null
        },
    )
}

/** Stays above the list while picking: how many, and what to do with them. */
@Composable
private fun SelectionBar(count: Int, onClear: () -> Unit, onShare: () -> Unit, onLeave: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 8.dp, bottom = 8.dp).testTag("selection-bar"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onLeave, modifier = Modifier.testTag("selection-leave")) {
            Icon(AppIcons.Close, contentDescription = stringResource(R.string.selection_leave))
        }
        Text(
            pluralStringResource(R.plurals.selection_count, count, count),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.weight(1f).padding(start = 4.dp).semantics { heading() },
        )
        TextButton(onClick = onClear, enabled = count > 0, modifier = Modifier.testTag("selection-clear")) {
            Text(stringResource(R.string.selection_clear))
        }
        Spacer(Modifier.width(4.dp))
        FilledTonalButton(
            onClick = onShare,
            enabled = count > 0,
            contentPadding = PaddingValues(start = 12.dp, end = 16.dp),
            modifier = Modifier.testTag("selection-share"),
        ) {
            Icon(AppIcons.Share, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.selection_share))
        }
    }
}

/** The activity list; while [state] is still null, its title and a loading state. */
@Composable
fun ActivitiesContent(
    state: ActivitiesUiState?,
    onOpenSession: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onToggleSport: (SportKind) -> Unit,
    onAllSports: () -> Unit,
    onDates: (DateFilter) -> Unit,
    onReset: () -> Unit,
    onShowWatchData: () -> Unit = {},
    onImportFiles: () -> Unit = {},
    onImportFolder: () -> Unit = {},
    onDismissImport: () -> Unit = {},
    /** Whether a long press offers renaming and deleting the session; never for sample sessions. */
    canEdit: (String) -> Boolean = { false },
    onRename: (id: String, title: String?) -> Unit = { _, _ -> },
    onDelete: (id: String) -> Unit = {},
    /** Opens the selection mode, with the session of the id picked when given. */
    onSelect: (id: String?) -> Unit = {},
    onToggleSelected: (id: String) -> Unit = {},
    onClearSelection: () -> Unit = {},
    onEndSelection: () -> Unit = {},
    onShare: () -> Unit = {},
) {
    val selection = state?.selection
    var showDates by rememberSaveable { mutableStateOf(false) }
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var edit by rememberSaveable { mutableStateOf<SessionEdit?>(null) }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars)) {
    if (selection != null) SelectionBar(selection.size, onClearSelection, onShare, onEndSelection)
        LazyColumn(
            modifier = Modifier.fillMaxSize().testTag("activities"),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (selection == null) item {
                Row(Modifier.fillMaxWidth().padding(top = 12.dp, start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.activities_title),
                        style = MaterialTheme.typography.headlineLarge,
                        modifier = Modifier.weight(1f).semantics { heading() },
                    )
                    if (state != null && state.totalCount > 0) {
                        TextButton(onClick = { onSelect(null) }, modifier = Modifier.testTag("select")) {
                            Text(stringResource(R.string.session_select))
                        }
                        Spacer(Modifier.width(4.dp))
                    }
                    ImportButton(enabled = state?.import !is ImportState.Importing, onFiles = onImportFiles, onFolder = onImportFolder)
                }
            }
            if (state == null) {
                item(key = "loading") { LoadingState() }
                return@LazyColumn
            }
            if (state.import != ImportState.Idle) {
                item(key = "import-notice") { ImportNotice(state.import, onOpenSession = onOpenSession, onDismiss = onDismissImport) }
            }
            if (state.isSample) item { SampleDataBanner(onClick = onOpenSettings, hiddenWorkouts = state.hiddenWatchSessions, onShowWatchData = onShowWatchData) }
            if (state.totalCount == 0) {
                item(key = "empty") {
                    EmptyState(
                        stringResource(R.string.activities_empty_title),
                        stringResource(R.string.activities_empty_body),
                        image = { EmptyStateIcon(AppIcons.Activities) },
                        modifier = Modifier.testTag("activities-empty"),
                    )
                }
                return@LazyColumn
            }
            item {
                FilterRow(state, onToggleSport = onToggleSport, onAllSports = onAllSports, onOpenDates = { showDates = true })
            }
            item { SummaryCard(state.summary) }
            if (state.groups.isEmpty()) {
                item(key = "none-match") {
                    EmptyState(
                        stringResource(R.string.activities_none_match_title),
                        stringResource(R.string.activities_none_match_body),
                        image = { EmptyStateIcon(AppIcons.Calendar) },
                        action = stringResource(R.string.filter_reset),
                        onAction = onReset,
                    )
                }
            }
            state.groups.forEach { group ->
                item(key = group.month.toString()) {
                    Text(
                        uiDatePattern("MMMM yyyy").format(group.month),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.animateItem().padding(top = 8.dp, start = 4.dp).semantics { heading() },
                    )
                }
                items(group.sessions, key = { it.id }) { session ->
                    val editable = canEdit(session.id)
                    ActivityRowCard(
                        session,
                        state.today,
                        onClick = { if (selection == null) onOpenSession(session.id) else onToggleSelected(session.id) },
                        selected = selection?.let { session.id in it },
                        modifier = Modifier.animateItem(),
                        onLongClick = if (editable) {
                            {
                                editId = session.id
                                edit = SessionEdit.ACTIONS
                            }
                        } else {
                            null
                        },
                        onLongClickLabel = if (editable) stringResource(R.string.session_actions) else null,
                    )
                }
            }
        }
    }
    val editing = state?.groups?.firstNotNullOfOrNull { group -> group.sessions.firstOrNull { it.id == editId } }
    val currentEdit = edit
    if (editing != null && currentEdit != null) {
        SessionEditing(
            session = editing,
            edit = currentEdit,
            today = state.today,
            onEdit = { next ->
                edit = next
                if (next == null) editId = null
            },
            onRename = { onRename(editing.id, it) },
            onDelete = { onDelete(editing.id) },
            onSelect = { onSelect(editing.id) },
        )
    }
    if (showDates && state != null) {
        DateFilterSheet(
            current = state.filter.dates,
            today = state.today,
            onPick = {
                onDates(it)
                showDates = false
            },
            onDismiss = { showDates = false },
        )
    }
}

/** "Import", with a choice of files (one or many) or a whole folder. */
@Composable
private fun ImportButton(enabled: Boolean, onFiles: () -> Unit, onFolder: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilledTonalButton(
            onClick = { open = true },
            enabled = enabled,
            contentPadding = PaddingValues(start = 12.dp, end = 16.dp),
            modifier = Modifier.testTag("import"),
        ) {
            Icon(AppIcons.Download, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.import_action))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.import_files)) },
                onClick = {
                    open = false
                    onFiles()
                },
                modifier = Modifier.testTag("import-files"),
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.import_folder)) },
                onClick = {
                    open = false
                    onFolder()
                },
                modifier = Modifier.testTag("import-folder"),
            )
        }
    }
}

/** How the import is going or went, with a way to open the activity when it brought exactly one. */
@Composable
private fun ImportNotice(state: ImportState, onOpenSession: (String) -> Unit, onDismiss: () -> Unit) {
    val summary = (state as? ImportState.Finished)?.summary
    val importing = state as? ImportState.Importing
    val counted = importing != null && importing.total > 1
    val failed = summary != null && !summary.foundAny
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("import-notice"),
        shape = RoundedCornerShape(16.dp),
        color = if (failed) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
        contentColor = if (failed) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Column {
            Row(Modifier.padding(start = 14.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                when {
                    // A counted batch shows its progress in the bar below.
                    counted -> Icon(AppIcons.Download, contentDescription = null, modifier = Modifier.size(20.dp))
                    summary == null -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    failed -> Icon(AppIcons.Info, contentDescription = null, modifier = Modifier.size(20.dp))
                    else -> Icon(AppIcons.Check, contentDescription = null, modifier = Modifier.size(20.dp))
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    if (summary == null) progressMessage(importing) else importMessage(summary),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f).padding(vertical = 10.dp),
                )
                summary?.onlySessionId?.let { id ->
                    TextButton(onClick = { onOpenSession(id) }, modifier = Modifier.testTag("import-open")) {
                        Text(stringResource(R.string.import_open))
                    }
                }
                if (summary != null) {
                    IconButton(onClick = onDismiss, modifier = Modifier.testTag("import-dismiss")) {
                        Icon(AppIcons.Close, contentDescription = stringResource(R.string.import_dismiss), modifier = Modifier.size(18.dp))
                    }
                } else {
                    Spacer(Modifier.width(14.dp))
                }
            }
            if (counted) {
                LinearProgressIndicator(
                    progress = { importing.done.toFloat() / importing.total },
                    trackColor = LocalContentColor.current.copy(alpha = 0.16f),
                    modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 14.dp).testTag("import-progress"),
                )
            }
        }
    }
}

@Composable
private fun progressMessage(state: ImportState.Importing?): String = when {
    state == null || state.total <= 1 -> stringResource(R.string.import_working)
    else -> stringResource(R.string.import_progress, (state.done + 1).coerceAtMost(state.total), state.total)
}

/**
 * The import's outcome in words: what it brought, then each kind of file it could not use. A
 * single file that brought nothing gets one plain sentence saying why.
 */
/** What restoring backups and raw-records exports brought besides activities. */
@Composable
fun restoredSentences(summary: ImportSummary): List<String> = listOfNotNull(
    summary.restoredMeditations.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.backup_restored_meditations, it, it) },
    summary.restoredDays.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.backup_restored_days, it, it) },
    summary.restoredNights.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.backup_restored_nights, it, it) },
    summary.restoredRoutes.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.backup_restored_routes, it, it) },
    summary.restoredHeartRateRecordings.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.backup_restored_recordings, it, it) },
)

/** Whether the files held only backups and raw-records exports that brought nothing new. */
fun ImportSummary.restoredNothingNew(): Boolean =
    backups + rawRecordFiles == files && added.isEmpty() && restoredDays == 0 && restoredMeditations == 0 &&
        restoredHeartRateRecordings == 0 && restoredNights == 0 && restoredRoutes == 0

@Composable
private fun importMessage(summary: ImportSummary): String {
    val added = summary.added.size
    val existing = summary.existing.size
    if (summary.files == 0) return stringResource(R.string.import_folder_empty)
    if (summary.restoredNothingNew()) return stringResource(R.string.backup_restored_nothing_new)
    if (summary.files == 1 && !summary.foundAny) {
        return stringResource(
            when {
                summary.notActivityFiles > 0 -> R.string.import_not_activity_file
                summary.noRecording > 0 -> R.string.import_no_recording
                else -> R.string.import_unreadable
            },
        )
    }
    val sentences = listOfNotNull(
        when {
            added == 0 && existing == 0 -> null
            added == 0 -> pluralStringResource(R.plurals.import_already, existing, existing)
            existing == 0 -> pluralStringResource(R.plurals.import_added, added, added)
            else -> pluralStringResource(R.plurals.import_added_and_already, added, added, existing)
        },
        summary.notActivityFiles.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.import_skipped_not_activity, it, it) },
        summary.noRecording.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.import_skipped_no_recording, it, it) },
        summary.unreadable.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.import_skipped_unreadable, it, it) },
    )
    return (sentences + restoredSentences(summary)).joinToString(" ")
}

@Composable
private fun FilterRow(state: ActivitiesUiState, onToggleSport: (SportKind) -> Unit, onAllSports: () -> Unit, onOpenDates: () -> Unit) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 16.dp),
        modifier = Modifier.fullBleed(16.dp).testTag("filters"),
    ) {
        item {
            FilterChip(
                selected = state.filter.dates != DateFilter.AllTime,
                onClick = onOpenDates,
                label = { Text(dateFilterLabel(state.filter.dates)) },
                leadingIcon = { Icon(AppIcons.Calendar, contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize)) },
                modifier = Modifier.testTag("filter-dates"),
            )
        }
        item {
            FilterChip(selected = state.filter.sports.isEmpty(), onClick = onAllSports, label = { Text(stringResource(R.string.filter_all_sports)) })
        }
        items(state.sports) { sport ->
            val selected = sport in state.filter.sports
            FilterChip(
                selected = selected,
                onClick = { onToggleSport(sport) },
                label = { Text(stringResource(sport.labelRes)) },
                leadingIcon = {
                    ActivityImage(sport, Modifier.size(20.dp).clip(CircleShape), pictogramScale = 0.9f)
                },
                modifier = Modifier.testTag("filter-${sport.name}"),
            )
        }
    }
}

@Composable
fun dateFilterLabel(filter: DateFilter): String = when (filter) {
    DateFilter.AllTime -> stringResource(R.string.filter_all_time)
    DateFilter.Today -> stringResource(R.string.filter_today)
    DateFilter.ThisMonth -> stringResource(R.string.filter_this_month)
    DateFilter.ThisYear -> stringResource(R.string.filter_this_year)
    is DateFilter.LastDays -> stringResource(if (filter.days <= 7) R.string.filter_last_7_days else R.string.filter_last_30_days)
    is DateFilter.Between -> {
        val f = uiDatePattern("d MMM")
        stringResource(R.string.filter_range, f.format(minOf(filter.from, filter.to)), f.format(maxOf(filter.from, filter.to)))
    }
}

@Composable
private fun SummaryCard(summary: PeriodSummary) {
    val formatter = LocalFormatter.current
    Card(
        Modifier.fillMaxWidth().testTag("summary"),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
    ) {
        val cells = listOf(
            stringResource(R.string.summary_activities) to app.fit100companion.insights.Quantity(summary.count.toString()),
            stringResource(R.string.summary_duration) to formatter.hoursMinutes(summary.durationSeconds),
            stringResource(R.string.summary_distance) to formatter.distance(summary.distanceMeters),
            stringResource(R.string.summary_calories) to formatter.calories(summary.calories),
        )
        Column(Modifier.padding(horizontal = 18.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            cells.chunked(2).forEach { row ->
                Row(Modifier.fillMaxWidth()) {
                    row.forEach { (label, value) ->
                        LabeledQuantity(label, value, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateFilterSheet(current: DateFilter, today: LocalDate, onPick: (DateFilter) -> Unit, onDismiss: () -> Unit) {
    var pickRange by remember { mutableStateOf(false) }
    val presets = listOf(DateFilter.AllTime, DateFilter.Today, DateFilter.LastDays(7), DateFilter.LastDays(30), DateFilter.ThisMonth, DateFilter.ThisYear)
    if (pickRange) {
        RangePickerDialog(today, onPick = onPick, onDismiss = { pickRange = false })
        return
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
            Text(
                stringResource(R.string.filter_sheet_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            presets.forEach { preset ->
                DateOption(dateFilterLabel(preset), selected = preset == current) { onPick(preset) }
            }
            DateOption(
                if (current is DateFilter.Between) dateFilterLabel(current) else stringResource(R.string.filter_custom),
                selected = current is DateFilter.Between,
            ) { pickRange = true }
        }
    }
}

@Composable
private fun DateOption(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(52.dp).selectable(selected, onClick = onClick, role = Role.RadioButton).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(12.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RangePickerDialog(today: LocalDate, onPick: (DateFilter) -> Unit, onDismiss: () -> Unit) {
    InUiLocale {
        val todayMillis = today.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
        // Future days hold no sessions, so they cannot be picked.
        val state = rememberDateRangePickerState(
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= todayMillis

                override fun isSelectableYear(year: Int) = year <= today.year
            },
        )
        fun Long.date(): LocalDate = Instant.ofEpochMilli(this).atZone(ZoneOffset.UTC).toLocalDate()
        DatePickerDialog(
            onDismissRequest = onDismiss,
            confirmButton = {
                TextButton(
                    enabled = state.selectedStartDateMillis != null,
                    onClick = {
                        val from = state.selectedStartDateMillis!!.date()
                        val to = state.selectedEndDateMillis?.date() ?: from
                        onPick(DateFilter.Between(from, to))
                    },
                ) { Text(stringResource(R.string.filter_apply)) }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.filter_cancel)) } },
        ) {
            InUiLocale {
                DateRangePicker(state = state, modifier = Modifier.weight(1f), showModeToggle = false)
            }
        }
    }
}
