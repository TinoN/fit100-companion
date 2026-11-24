package app.fit100companion.ui.analysis

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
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
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fit100companion.R
import app.fit100companion.export.ExportFormat
import app.fit100companion.export.ShareExport
import app.fit100companion.insights.SessionAnalysis
import app.fit100companion.insights.SportProfiles
import app.fit100companion.ui.components.AppIcons
import app.fit100companion.ui.components.EmptyState
import app.fit100companion.ui.components.EmptyStateIcon
import app.fit100companion.ui.components.LabeledQuantity
import app.fit100companion.ui.components.LocalFormatter
import app.fit100companion.ui.components.QuantityText
import app.fit100companion.ui.components.SampleDataBanner
import app.fit100companion.ui.components.SectionHeader
import app.fit100companion.ui.components.SessionEdit
import app.fit100companion.ui.components.SessionEditing
import app.fit100companion.ui.components.keyMetricLabel
import app.fit100companion.ui.components.sessionSubtitle
import app.fit100companion.ui.components.sessionTitle
import app.fit100companion.ui.sport.ActivityImage
import app.fit100companion.ui.sport.ActivityImagePlaceholder
import kotlinx.coroutines.launch
import java.time.LocalDate

@Composable
fun AnalysisScreen(viewModel: AnalysisViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val selection by viewModel.selection.collectAsStateWithLifecycle()
    val tiles by viewModel.mapTiles.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val chooserTitle = stringResource(R.string.export_chooser)
    val failed = stringResource(R.string.export_failed, "%s")
    val editFailure by viewModel.editFailure.collectAsStateWithLifecycle()
    val editFailed = stringResource(R.string.session_edit_failed, "%s")
    LaunchedEffect(editFailure) {
        editFailure?.let {
            viewModel.clearEditFailure()
            snackbar.showSnackbar(editFailed.format(it))
        }
    }
    // Once the session is deleted there is nothing left to show here.
    LaunchedEffect(state) { if (state == AnalysisUiState.Deleted) onBack() }
    AnalysisContent(
        state = state,
        selection = selection,
        tilesEnabled = tiles,
        snackbar = snackbar,
        onBack = onBack,
        onSelectMoment = viewModel::selectMoment,
        onToggleSplit = viewModel::toggleSplit,
        onClearSelection = viewModel::clearSelection,
        onEnableTiles = viewModel::enableMapTiles,
        exportFormats = viewModel::availableFormats,
        onExport = { format ->
            scope.launch {
                runCatching { viewModel.export(format) }
                    .onSuccess { context.startActivity(ShareExport.intent(context, it, chooserTitle)) }
                    .onFailure { snackbar.showSnackbar(failed.format(it.message ?: it.javaClass.simpleName)) }
            }
        },
        onRename = viewModel::rename,
        onDelete = viewModel::delete,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AnalysisContent(
    state: AnalysisUiState,
    selection: Selection,
    tilesEnabled: Boolean,
    onBack: () -> Unit,
    onSelectMoment: (Int) -> Unit,
    onToggleSplit: (Int) -> Unit,
    onClearSelection: () -> Unit,
    onEnableTiles: () -> Unit,
    exportFormats: () -> List<ExportFormat>,
    onExport: (ExportFormat) -> Unit,
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
    /** Renames the session; null gives it its default title back. */
    onRename: (String?) -> Unit = {},
    onDelete: () -> Unit = {},
) {
    var showExport by rememberSaveable { mutableStateOf(false) }
    var showMenu by rememberSaveable { mutableStateOf(false) }
    var edit by rememberSaveable { mutableStateOf<SessionEdit?>(null) }
    val ready = state as? AnalysisUiState.Ready
    val listState = rememberLazyListState()
    // The session's name is the page's own heading below the header; once it scrolls away,
    // the top bar takes it over.
    val headingGone by remember(listState) {
        derivedStateOf {
            val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "info" }
            if (info == null) listState.firstVisibleItemIndex > 1 else info.offset + info.size / 2 < 0
        }
    }
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = WindowInsets.systemBars,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    AnimatedVisibility(ready != null && headingGone, enter = fadeIn(), exit = fadeOut()) {
                        if (ready != null) {
                            Text(
                                sessionTitle(ready.analysis.overview.copy(title = ready.title)),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("top-bar-title"),
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(AppIcons.Back, contentDescription = stringResource(R.string.action_back)) }
                },
                actions = {
                    if (ready != null) {
                        IconButton(onClick = { showExport = true }, modifier = Modifier.testTag("share")) {
                            Icon(AppIcons.Share, contentDescription = stringResource(R.string.action_share))
                        }
                        if (ready.canEdit) {
                            Box {
                                IconButton(onClick = { showMenu = true }, modifier = Modifier.testTag("more")) {
                                    Icon(AppIcons.More, contentDescription = stringResource(R.string.session_more))
                                }
                                SessionMenu(
                                    expanded = showMenu,
                                    onDismiss = { showMenu = false },
                                    onPick = {
                                        showMenu = false
                                        edit = it
                                    },
                                )
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
            when (state) {
                AnalysisUiState.Loading -> Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp).testTag("analysis-loading")) {
                    ActivityImagePlaceholder(Modifier.fillMaxWidth().height(HeaderHeight).clip(RoundedCornerShape(24.dp)))
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                }
                AnalysisUiState.NotFound -> EmptyState(
                    stringResource(R.string.analysis_not_found),
                    stringResource(R.string.analysis_not_found_body),
                    image = { EmptyStateIcon(AppIcons.Activities) },
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp).testTag("analysis-not-found"),
                    action = stringResource(R.string.analysis_not_found_back),
                    onAction = onBack,
                )
                AnalysisUiState.Deleted -> Unit
                is AnalysisUiState.Ready -> ReadyContent(
                    state, selection, tilesEnabled, listState, onSelectMoment, onToggleSplit, onClearSelection, onEnableTiles,
                )
            }
        }
    }
    if (showExport && ready != null) {
        ExportSheet(formats = exportFormats(), onPick = { showExport = false; onExport(it) }, onDismiss = { showExport = false })
    }
    val currentEdit = edit
    if (ready != null && ready.canEdit && currentEdit != null) {
        SessionEditing(
            session = ready.analysis.overview.copy(title = ready.title),
            edit = currentEdit,
            today = remember { LocalDate.now() },
            onEdit = { edit = it },
            onRename = onRename,
            onDelete = onDelete,
        )
    }
}

/** The user's edits of the session, under the top bar's "more" button. */
@Composable
private fun SessionMenu(expanded: Boolean, onDismiss: () -> Unit, onPick: (SessionEdit) -> Unit) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.session_rename)) },
            leadingIcon = { Icon(AppIcons.Edit, contentDescription = null) },
            onClick = { onPick(SessionEdit.RENAME) },
            modifier = Modifier.testTag("action-rename"),
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.session_delete), color = MaterialTheme.colorScheme.error) },
            leadingIcon = { Icon(AppIcons.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            onClick = { onPick(SessionEdit.DELETE) },
            modifier = Modifier.testTag("action-delete"),
        )
    }
}

private val HeaderHeight = 240.dp

@Composable
private fun ReadyContent(
    state: AnalysisUiState.Ready,
    selection: Selection,
    tilesEnabled: Boolean,
    listState: LazyListState,
    onSelectMoment: (Int) -> Unit,
    onToggleSplit: (Int) -> Unit,
    onClearSelection: () -> Unit,
    onEnableTiles: () -> Unit,
) {
    val analysis = state.analysis
    val mapState = remember(analysis, selection, tilesEnabled) { mapStateFor(analysis, selection, tilesEnabled) }
    var fullScreenMap by rememberSaveable { mutableStateOf(false) }
    val duration = analysis.session.summary.durationSeconds.toInt()
    val today = remember { LocalDate.now() }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().testTag("analysis"),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "header") {
                Header(analysis, mapState, onEnableTiles, onExpand = { fullScreenMap = true })
            }
            item(key = "info") { Info(state, today) }
            if (state.isSample) item(key = "sample") { SampleDataBanner() }
            item(key = "key") { KeyMetrics(analysis) }
            item(key = "details") { Details(analysis) }
            if (analysis.charts.isNotEmpty()) {
                item(key = "charts-title") {
                    Column {
                        SectionHeader(
                            stringResource(R.string.analysis_charts),
                            action = if (selection.offsetSeconds != null) stringResource(R.string.chart_clear) else null,
                            onAction = onClearSelection,
                        )
                        Text(
                            stringResource(if (analysis.track.isNotEmpty()) R.string.analysis_charts_hint else R.string.analysis_charts_hint_indoor),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                analysis.charts.forEach { chart ->
                    item(key = "chart-${chart.kind}") {
                        SessionChart(chart, duration, selection.offsetSeconds, onSelectMoment)
                    }
                }
            }
            if (analysis.splits.isNotEmpty()) {
                item(key = "splits") { SplitsCard(analysis.splits, analysis.splitsAreLaps, selection.splitNumber, analysis.track.isNotEmpty(), onToggleSplit) }
            }
            analysis.session.swim?.laps?.takeIf { it.isNotEmpty() }?.let { laps -> item(key = "swim-laps") { SwimLapsCard(laps) } }
            if (analysis.zones.isNotEmpty()) item(key = "zones") { ZonesCard(analysis.zones) }
            analysis.trainingEffect?.let { effect -> item(key = "effect") { TrainingEffectCard(effect) } }
            item(key = "bottom") { Spacer(Modifier.windowInsetsPadding(WindowInsets.navigationBars)) }
        }
        MiniMap(analysis, mapState, selection, listState, Modifier.align(Alignment.TopEnd).padding(12.dp))
    }
    if (fullScreenMap) {
        FullScreenMap(mapState, onClose = { fullScreenMap = false })
    }
}

private fun mapStateFor(analysis: SessionAnalysis, selection: Selection, tilesEnabled: Boolean): TrackMapState {
    val split = selection.splitNumber?.let { n -> analysis.splits.firstOrNull { it.number == n } }
    return TrackMapState(
        track = analysis.track.map { it.position },
        highlight = selection.offsetSeconds?.let { analysis.positionAt(it) },
        segment = split?.let { analysis.trackBetween(it.startOffsetSeconds, it.endOffsetSeconds) }.orEmpty(),
        tilesEnabled = tilesEnabled,
    )
}

/** The route map when there is a GPS track, otherwise the sport's image. */
@Composable
private fun Header(analysis: SessionAnalysis, mapState: TrackMapState, onEnableTiles: () -> Unit, onExpand: () -> Unit) {
    val shape = RoundedCornerShape(24.dp)
    Box(Modifier.fillMaxWidth().height(HeaderHeight).clip(shape).testTag("header")) {
        if (analysis.track.isEmpty()) {
            ActivityImage(analysis.session.sport.kind, Modifier.fillMaxSize(), pictogramScale = 0.66f)
            return@Box
        }
        LocalTrackMapProvider.current.TrackMap(mapState, interactive = false, modifier = Modifier.fillMaxSize().testTag("map"))
        FilledTonalIconButton(onClick = onExpand, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)) {
            Icon(AppIcons.Expand, contentDescription = stringResource(R.string.map_expand))
        }
        if (mapState.tilesEnabled) {
            Attribution(Modifier.align(Alignment.BottomStart))
        } else {
            TilesPrompt(onEnableTiles, Modifier.align(Alignment.BottomCenter).padding(10.dp))
        }
    }
}

@Composable
private fun Attribution(modifier: Modifier) {
    Surface(modifier.padding(6.dp), shape = RoundedCornerShape(6.dp), color = Color.White.copy(alpha = 0.85f), contentColor = Color(0xFF333333)) {
        Text(stringResource(R.string.map_attribution), style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
    }
}

/** Asks before the first tile is loaded: tiles are the app's only network use. */
@Composable
private fun TilesPrompt(onEnable: () -> Unit, modifier: Modifier) {
    Surface(modifier.fillMaxWidth().testTag("tiles-prompt"), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f)) {
        Row(Modifier.padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.map_tiles_off_title), style = MaterialTheme.typography.labelLarge)
                Text(stringResource(R.string.map_tiles_off_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(8.dp))
            Button(onClick = onEnable, contentPadding = PaddingValues(horizontal = 14.dp)) { Text(stringResource(R.string.map_tiles_on)) }
        }
    }
}

/** While the header map is scrolled away, a small map keeps the picked spot in view. */
@Composable
private fun MiniMap(analysis: SessionAnalysis, mapState: TrackMapState, selection: Selection, listState: LazyListState, modifier: Modifier) {
    val headerGone by remember(listState) { derivedStateOf { listState.firstVisibleItemIndex > 0 } }
    val visible = analysis.track.isNotEmpty() && headerGone && (selection.offsetSeconds != null || selection.splitNumber != null)
    AnimatedVisibility(visible, modifier, enter = fadeIn() + scaleIn(initialScale = 0.8f), exit = fadeOut() + scaleOut(targetScale = 0.8f)) {
        TrackSketch(
            mapState,
            Modifier.size(120.dp).shadow(6.dp, RoundedCornerShape(18.dp)).clip(RoundedCornerShape(18.dp)).testTag("mini-map"),
        )
    }
}

@Composable
private fun FullScreenMap(mapState: TrackMapState, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize()) {
            LocalTrackMapProvider.current.TrackMap(mapState, interactive = true, modifier = Modifier.fillMaxSize())
            FilledTonalIconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd).windowInsetsPadding(WindowInsets.systemBars).padding(12.dp)) {
                Icon(AppIcons.Close, contentDescription = stringResource(R.string.map_close))
            }
            if (mapState.tilesEnabled) Attribution(Modifier.align(Alignment.BottomStart).navigationBarsPadding())
        }
    }
}

@Composable
private fun Info(state: AnalysisUiState.Ready, today: LocalDate) {
    val overview = state.analysis.overview.copy(title = state.title)
    Column(Modifier.testTag("info"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(sessionTitle(overview), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
        Text(
            sessionSubtitle(overview, today),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // Sample sessions say so in the banner right below.
        if (!state.isSample) {
            val origin = state.analysis.session.origin
            val format = origin.kind.fileFormat
            Text(
                when {
                    format == null -> stringResource(R.string.watch_session_source)
                    origin.creator != null -> stringResource(R.string.imported_session_source_creator, format, origin.creator!!)
                    else -> stringResource(R.string.imported_session_source, format)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun KeyMetrics(analysis: SessionAnalysis) {
    val formatter = LocalFormatter.current
    Row(Modifier.fillMaxWidth().testTag("key-metrics"), horizontalArrangement = Arrangement.SpaceBetween) {
        analysis.keyMetrics.forEach { metric ->
            LabeledQuantity(
                keyMetricLabel(metric),
                SportProfiles.format(metric, analysis.overview, formatter),
                style = MaterialTheme.typography.headlineMedium,
            )
        }
    }
}

/** Every further value the watch recorded for the session, three per row. */
@Composable
private fun Details(analysis: SessionAnalysis) {
    val formatter = LocalFormatter.current
    val s = analysis.session.summary
    val kind = analysis.session.sport.kind
    val shown = analysis.keyMetrics.toSet()
    val items = buildList {
        if (s.heartRate.avg > 0 && app.fit100companion.insights.KeyMetric.AVG_HEART_RATE !in shown) {
            add(stringResource(R.string.metric_avg_heart_rate) to formatter.heartRate(s.heartRate.avg))
        }
        if (s.heartRate.max > 0) add(stringResource(R.string.metric_max_heart_rate) to formatter.heartRate(s.heartRate.max))
        // A file import carries no calories; an unknown value is left out rather than shown as a dash.
        if (s.calories > 0 && app.fit100companion.insights.KeyMetric.CALORIES !in shown) {
            add(stringResource(R.string.metric_calories) to formatter.calories(s.calories))
        }
        if (s.steps > 0) add(stringResource(R.string.metric_steps) to app.fit100companion.insights.Quantity(formatter.count(s.steps)))
        if (s.stepFrequency.avg > 0 && SportProfiles.showsCadence(kind)) add(stringResource(R.string.metric_avg_cadence) to formatter.cadence(s.stepFrequency.avg))
        if (s.strideLengthCm.avg > 0 && SportProfiles.showsCadence(kind)) add(stringResource(R.string.metric_stride) to formatter.stride(s.strideLengthCm.avg))
        // Only km splits give the fastest kilometre; a file's laps can be any length.
        analysis.splits.takeUnless { analysis.splitsAreLaps }?.filter { !it.isPartial }?.minByOrNull { it.durationSeconds }?.let {
            add(stringResource(R.string.metric_fastest_km) to formatter.pace(it.paceSecondsPerKm))
        }
        if (s.speedRaw.max > 0 && SportProfiles.showsSpeed(kind)) {
            add(stringResource(R.string.metric_max_speed) to formatter.speed(app.fit100companion.model.WatchUnits.speedMetersPerSecond(s.speedRaw.max)))
        }
        if (s.vo2Max > 0) add(stringResource(R.string.metric_vo2max) to app.fit100companion.insights.Quantity(s.vo2Max.toString()))
        analysis.session.swim?.let { swim ->
            add(stringResource(R.string.metric_swim_lengths) to app.fit100companion.insights.Quantity(formatter.count(swim.lengths.toLong())))
            if (swim.poolLengthMeters > 0) add(stringResource(R.string.metric_swim_pool) to app.fit100companion.insights.Quantity(swim.poolLengthMeters.toString(), "m"))
            if (swim.totalStrokes > 0) add(stringResource(R.string.metric_swim_strokes) to app.fit100companion.insights.Quantity(formatter.count(swim.totalStrokes.toLong())))
            if (swim.averageSwolf > 0) add(stringResource(R.string.metric_swim_swolf) to app.fit100companion.insights.Quantity(swim.averageSwolf.toString()))
            swim.restSeconds?.takeIf { it > 0 }?.let { add(stringResource(R.string.metric_swim_rest) to formatter.duration(it.toLong())) }
        }
    }
    if (items.isEmpty()) return
    AnalysisCard(Modifier.testTag("details")) {
        Text(stringResource(R.string.analysis_details), style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(12.dp))
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            items.chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth()) {
                    row.forEach { (label, value) -> LabeledQuantity(label, value, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium) }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
fun AnalysisCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    androidx.compose.material3.Card(
        modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
        elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.padding(16.dp)) { content() }
    }
}
