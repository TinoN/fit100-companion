package app.fit100companion.ui.meditation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fit100companion.R
import app.fit100companion.model.MeditationSession
import app.fit100companion.model.SportKind
import app.fit100companion.ui.components.AppIcons
import app.fit100companion.ui.components.EmptyState
import app.fit100companion.ui.components.EmptyStateIcon
import app.fit100companion.ui.components.LoadingState
import app.fit100companion.ui.components.LocalFormatter
import app.fit100companion.ui.components.SessionEdit
import app.fit100companion.ui.components.SessionEditing
import app.fit100companion.ui.components.formatSessionStart
import app.fit100companion.ui.components.formatTime
import app.fit100companion.ui.components.sessionTitle
import app.fit100companion.ui.heartrate.HeartRateChart
import app.fit100companion.ui.meditation.MeditationDetailViewModel.UiState
import app.fit100companion.ui.sport.ActivityImage
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@Composable
fun MeditationDetailScreen(viewModel: MeditationDetailViewModel, today: LocalDate, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val failure by viewModel.editFailure.collectAsStateWithLifecycle()
    LaunchedEffect(state) { if (state == UiState.Deleted) onBack() }
    MeditationDetailContent(
        state = state,
        today = today,
        editFailure = failure,
        onBack = onBack,
        onRename = viewModel::rename,
        onDelete = viewModel::delete,
        onFailureShown = viewModel::clearEditFailure,
    )
}

/** One saved sit: when it was, how it divided into Vipassana and Metta, and how the pulse settled. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MeditationDetailContent(
    state: UiState,
    today: LocalDate,
    editFailure: String? = null,
    onBack: () -> Unit = {},
    onRename: (String?) -> Unit = {},
    onDelete: () -> Unit = {},
    onFailureShown: () -> Unit = {},
) {
    var edit by rememberSaveable { mutableStateOf<SessionEdit?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val failureText = editFailure?.let { stringResource(R.string.session_edit_failed, it) }
    LaunchedEffect(failureText) {
        if (failureText != null) {
            snackbar.showSnackbar(failureText)
            onFailureShown()
        }
    }
    val loaded = state as? UiState.Loaded
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        loaded?.let { sessionTitle(it.session.toOverview()) } ?: stringResource(R.string.meditation_title),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(AppIcons.Back, contentDescription = stringResource(R.string.action_back)) }
                },
                actions = {
                    if (loaded != null) {
                        IconButton(onClick = { edit = SessionEdit.ACTIONS }, modifier = Modifier.testTag("meditation-more")) {
                            Icon(AppIcons.More, contentDescription = stringResource(R.string.session_more))
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        when (state) {
            UiState.Loading, UiState.Deleted -> LoadingState(Modifier.padding(padding))
            UiState.Missing -> EmptyState(
                stringResource(R.string.meditation_title),
                stringResource(R.string.analysis_not_found_body),
                image = { EmptyStateIcon(AppIcons.Meditation) },
                modifier = Modifier.padding(padding).padding(start = 16.dp, end = 16.dp, top = 4.dp).testTag("meditation-missing"),
                action = stringResource(R.string.analysis_not_found_back),
                onAction = onBack,
            )
            is UiState.Loaded -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding).testTag("meditation-detail"),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item { SitCard(state.session, today) }
                if (state.heartRate.isNotEmpty() && state.session.heartRate != null) {
                    item { HeartRateCard(state) }
                }
            }
        }
    }
    val current = edit
    if (current != null && loaded != null) {
        SessionEditing(
            session = loaded.session.toOverview(),
            edit = current,
            today = today,
            onEdit = { edit = it },
            onRename = onRename,
            onDelete = onDelete,
        )
    }
}

@Composable
private fun SitCard(session: MeditationSession, today: LocalDate) {
    val formatter = LocalFormatter.current
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ActivityImage(SportKind.MEDITATION, Modifier.size(64.dp).clip(RoundedCornerShape(14.dp)))
            Spacer(Modifier.width(14.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(formatSessionStart(session.startLocal, today), style = MaterialTheme.typography.titleMedium)
                val end = Instant.ofEpochMilli(session.endEpochMillis).atOffset(ZoneOffset.ofTotalSeconds(session.utcOffsetSeconds)).toLocalTime()
                Text(
                    "${formatTime(session.startLocal.toLocalTime())} – ${formatTime(end)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    stringResource(if (session.completed) R.string.meditation_detail_completed else R.string.meditation_detail_ended_early),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("meditation-detail-ending"),
                )
            }
        }
        Spacer(Modifier.height(20.dp))
        SitValues(session, formatter, Modifier.fillMaxWidth())
        Spacer(Modifier.height(12.dp))
        val planned = buildList {
            add(stringResource(R.string.metric_vipassana) + " " + formatter.hoursMinutes(session.plannedMainSeconds))
            add(session.plannedMettaSeconds?.let { stringResource(R.string.metric_metta) + " " + formatter.hoursMinutes(it) } ?: stringResource(R.string.meditation_detail_no_metta))
            add(stringResource(R.string.meditation_settle_title) + " " + stringResource(R.string.meditation_seconds, session.settleSeconds))
        }.joinToString(" · ")
        Text(
            stringResource(R.string.meditation_detail_planned, planned),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("meditation-detail-planned"),
        )
    }
}

@Composable
private fun HeartRateCard(state: UiState.Loaded) {
    val session = state.session
    val hr = session.heartRate ?: return
    val offset = ZoneOffset.ofTotalSeconds(session.utcOffsetSeconds)
    fun time(millis: Long) = formatTime(Instant.ofEpochMilli(millis).atOffset(offset).toLocalTime())
    Panel {
        Text(stringResource(R.string.meditation_detail_heart_rate), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(12.dp))
        HeartRateChart(
            samples = state.heartRate,
            fromMillis = session.startEpochMillis,
            toMillis = session.endEpochMillis,
            startLabel = time(session.startEpochMillis),
            endLabel = time(session.endEpochMillis),
            description = stringResource(R.string.meditation_detail_hr_chart, hr.minBpm, hr.maxBpm),
            height = 180.dp,
            lineWidth = 2.dp,
            modifier = Modifier.testTag("meditation-detail-chart"),
        )
    }
}

@Composable
private fun Panel(content: @Composable () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.padding(18.dp)) { content() }
    }
}
