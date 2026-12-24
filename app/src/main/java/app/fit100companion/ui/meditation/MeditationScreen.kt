package app.fit100companion.ui.meditation

import android.os.SystemClock
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fit100companion.R
import app.fit100companion.data.MeditationPreferences
import app.fit100companion.heartrate.LiveHeartRateState
import app.fit100companion.heartrate.LiveStatus
import app.fit100companion.insights.MetricFormatter
import app.fit100companion.meditation.AndroidGongPlayer
import app.fit100companion.meditation.GongTone
import app.fit100companion.meditation.MeditationPlan
import app.fit100companion.meditation.MeditationStats
import app.fit100companion.meditation.SitPhase
import app.fit100companion.meditation.SitPosition
import app.fit100companion.meditation.SitResult
import app.fit100companion.meditation.SitState
import app.fit100companion.model.MeditationSession
import app.fit100companion.ui.components.ActivityRowCard
import app.fit100companion.ui.components.AppIcons
import app.fit100companion.ui.components.LabeledQuantity
import app.fit100companion.ui.components.LocalFormatter
import app.fit100companion.ui.components.SectionHeader
import app.fit100companion.ui.theme.AppTheme
import java.time.LocalDate

/**
 * The meditation tab: the next sit's setup and what the sits add up to; while a sit runs, a calm
 * screen with the time to the next gong, kept on; afterwards, what the sit came to.
 */
@Composable
fun MeditationScreen(viewModel: MeditationViewModel, today: LocalDate, onOpenSit: (String) -> Unit, onOpenCalendar: () -> Unit) {
    val sit by viewModel.sit.collectAsStateWithLifecycle()
    val active by viewModel.active.collectAsStateWithLifecycle()
    val preferences by viewModel.preferences.collectAsStateWithLifecycle()
    val stats by viewModel.stats.collectAsStateWithLifecycle()
    val sessions by viewModel.sessions.collectAsStateWithLifecycle()
    val paired by viewModel.watchPaired.collectAsStateWithLifecycle()
    val quietAllowed by viewModel.quietAllowed.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LifecycleResumeEffect(viewModel) {
        // The user may come back from the phone's settings with Do Not Disturb access given.
        viewModel.checkQuietAccess()
        onPauseOrDispose {}
    }
    // The volume keys set the gong's volume here.
    val activity = LocalActivity.current
    DisposableEffect(activity) {
        val before = activity?.volumeControlStream
        activity?.volumeControlStream = AndroidGongPlayer.STREAM
        onDispose { if (before != null) activity.volumeControlStream = before }
    }
    DisposableEffect(viewModel) { onDispose { viewModel.quietPreview() } }
    when (val shown = sit) {
        is SitState.Running -> {
            // Looked at again with every tick, so the note goes when the user turns the volume up.
            val muted = remember(shown.position) { AndroidGongPlayer.isMuted(context) }
            SitRunning(shown, onEnd = viewModel::end, onDiscard = viewModel::discard, gongMuted = muted)
        }
        is SitState.Finished -> SitFinished(shown.result, onDone = viewModel::dismiss)
        SitState.Idle -> MeditationSetup(
            preferences = preferences,
            stats = stats,
            recent = sessions.orEmpty().take(RECENT),
            today = today,
            paired = paired,
            quietAllowed = quietAllowed,
            canStart = !active,
            onShorter = viewModel::shorter,
            onLonger = viewModel::longer,
            onMetta = viewModel::setMetta,
            onShorterMetta = viewModel::shorterMetta,
            onLongerMetta = viewModel::longerMetta,
            onShorterSettle = viewModel::shorterSettle,
            onLongerSettle = viewModel::longerSettle,
            onRecordHeartRate = viewModel::setRecordHeartRate,
            onQuiet = viewModel::setQuiet,
            onTone = viewModel::chooseTone,
            onAllowQuiet = { viewModel.quietSettings()?.let(context::startActivity) },
            onStart = viewModel::start,
            onOpenSit = onOpenSit,
            onOpenCalendar = onOpenCalendar,
        )
    }
}

private const val RECENT = 3

@Composable
fun MeditationSetup(
    preferences: MeditationPreferences,
    stats: MeditationStats?,
    recent: List<MeditationSession>,
    today: LocalDate,
    paired: Boolean,
    quietAllowed: Boolean,
    canStart: Boolean = true,
    onShorter: () -> Unit = {},
    onLonger: () -> Unit = {},
    onMetta: (Boolean) -> Unit = {},
    onShorterMetta: () -> Unit = {},
    onLongerMetta: () -> Unit = {},
    onShorterSettle: () -> Unit = {},
    onLongerSettle: () -> Unit = {},
    onRecordHeartRate: (Boolean) -> Unit = {},
    onQuiet: (Boolean) -> Unit = {},
    onTone: (GongTone) -> Unit = {},
    onAllowQuiet: () -> Unit = {},
    onStart: () -> Unit = {},
    onOpenSit: (String) -> Unit = {},
    onOpenCalendar: () -> Unit = {},
) {
    val formatter = LocalFormatter.current
    val plan = preferences.plan
    LazyColumn(
        modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars).testTag("meditation"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(
                stringResource(R.string.meditation_title),
                style = MaterialTheme.typography.headlineLarge,
                modifier = Modifier.padding(top = 12.dp, start = 4.dp).semantics { heading() },
            )
        }
        item { StatsCard(stats ?: MeditationStats.None, formatter) }
        item {
            SetupCard {
                Text(stringResource(R.string.meditation_main_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.meditation_main_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Stepper(
                    value = stringResource(R.string.meditation_minutes, preferences.mainMinutes),
                    what = stringResource(R.string.meditation_main_title),
                    onShorter = onShorter,
                    onLonger = onLonger,
                    canShorten = preferences.mainMinutes > MeditationPlan.MAIN_MINUTES.first,
                    canLengthen = preferences.mainMinutes < MeditationPlan.MAIN_MINUTES.last,
                    big = true,
                    tag = "meditation-main",
                    modifier = Modifier.padding(top = 8.dp),
                )
                Divider()
                SwitchRow(
                    title = stringResource(R.string.meditation_metta_title),
                    body = stringResource(R.string.meditation_metta_body),
                    checked = preferences.metta,
                    onChange = onMetta,
                    tag = "meditation-metta",
                )
                if (preferences.metta) {
                    Stepper(
                        value = stringResource(R.string.meditation_minutes, preferences.mettaMinutes),
                        what = stringResource(R.string.meditation_metta_length),
                        onShorter = onShorterMetta,
                        onLonger = onLongerMetta,
                        canShorten = preferences.mettaMinutes > MeditationPlan.METTA_MINUTES.first,
                        canLengthen = preferences.mettaMinutes < MeditationPlan.METTA_MINUTES.last,
                        tag = "meditation-metta-length",
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                Divider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(stringResource(R.string.meditation_settle_title), style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(R.string.meditation_settle_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Stepper(
                        value = stringResource(R.string.meditation_seconds, preferences.settleSeconds),
                        what = stringResource(R.string.meditation_settle_title),
                        onShorter = onShorterSettle,
                        onLonger = onLongerSettle,
                        canShorten = preferences.settleSeconds > MeditationPlan.SETTLE_SECONDS.first,
                        canLengthen = preferences.settleSeconds < MeditationPlan.SETTLE_SECONDS.last,
                        tag = "meditation-settle",
                    )
                }
                Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(AppIcons.Bell, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    val total = formatter.hoursMinutes((plan.mainMillis + plan.mettaMillis) / 1_000).toString()
                    Text(
                        stringResource(if (plan.mettaMinutes != null) R.string.meditation_gongs_metta else R.string.meditation_gongs_plain, total),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("meditation-gongs"),
                    )
                }
                Divider()
                ToneChoice(preferences.tone, onTone)
            }
        }
        item {
            SetupCard {
                SwitchRow(
                    title = stringResource(R.string.meditation_heart_rate_title),
                    body = stringResource(if (paired) R.string.meditation_heart_rate_body else R.string.meditation_heart_rate_no_watch),
                    checked = preferences.recordHeartRate && paired,
                    onChange = onRecordHeartRate,
                    enabled = paired,
                    tag = "meditation-heart-rate",
                )
                Divider()
                SwitchRow(
                    title = stringResource(R.string.meditation_quiet_title),
                    body = stringResource(if (quietAllowed) R.string.meditation_quiet_body else R.string.meditation_quiet_needs_access),
                    checked = preferences.quiet && quietAllowed,
                    onChange = onQuiet,
                    enabled = quietAllowed,
                    tag = "meditation-quiet",
                )
                if (!quietAllowed) {
                    TextButton(onClick = onAllowQuiet, modifier = Modifier.testTag("meditation-quiet-allow")) { Text(stringResource(R.string.meditation_quiet_allow)) }
                }
                Divider()
                Text(stringResource(R.string.meditation_volume_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        item {
            Button(
                onClick = onStart,
                enabled = canStart,
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("meditation-start"),
                shape = RoundedCornerShape(18.dp),
            ) {
                Text(stringResource(R.string.meditation_start), style = MaterialTheme.typography.titleMedium)
            }
        }
        if (recent.isNotEmpty()) {
            item { SectionHeader(stringResource(R.string.meditation_recent), action = stringResource(R.string.meditation_see_calendar), onAction = onOpenCalendar) }
            items(recent, key = { it.id }) { session ->
                ActivityRowCard(session.toOverview(), today, onClick = { onOpenSit(session.id) })
            }
        }
    }
}

/** Which of the two tones the gongs have; a tap picks it and sounds it, the chosen one too. */
@Composable
private fun ToneChoice(chosen: GongTone, onTone: (GongTone) -> Unit) {
    Text(stringResource(R.string.meditation_tone_title), style = MaterialTheme.typography.titleSmall)
    Text(stringResource(R.string.meditation_tone_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        GongTone.entries.forEachIndexed { index, tone ->
            SegmentedButton(
                selected = tone == chosen,
                onClick = { onTone(tone) },
                shape = SegmentedButtonDefaults.itemShape(index, GongTone.entries.size),
                modifier = Modifier.testTag("meditation-tone-${tone.name.lowercase()}"),
            ) {
                Text(stringResource(if (tone == GongTone.BRIGHT) R.string.meditation_tone_bright else R.string.meditation_tone_deep))
            }
        }
    }
}

@Composable
private fun StatsCard(stats: MeditationStats, formatter: MetricFormatter) {
    SetupCard(Modifier.testTag("meditation-stats")) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatColumn(
                label = stringResource(R.string.meditation_stats_week),
                value = formatter.hoursMinutes(stats.thisWeek.seconds).toString(),
                detail = pluralStringResource(R.plurals.meditation_sits, stats.thisWeek.sits, stats.thisWeek.sits),
                modifier = Modifier.weight(1f).testTag("meditation-stats-week"),
            )
            StatColumn(
                label = stringResource(R.string.meditation_stats_total),
                value = formatter.hoursMinutes(stats.total.seconds).toString(),
                detail = pluralStringResource(R.plurals.meditation_sits, stats.total.sits, stats.total.sits),
                modifier = Modifier.weight(1f).testTag("meditation-stats-total"),
            )
            StatColumn(
                label = stringResource(R.string.meditation_stats_streak),
                value = pluralStringResource(R.plurals.meditation_days, stats.streakDays, stats.streakDays),
                detail = stringResource(
                    when {
                        stats.satToday -> R.string.meditation_streak_today
                        stats.streakDays > 0 -> R.string.meditation_streak_not_yet
                        else -> R.string.meditation_streak_none
                    },
                ),
                modifier = Modifier.weight(1f).testTag("meditation-stats-streak"),
            )
        }
    }
}

@Composable
private fun StatColumn(label: String, value: String, detail: String, modifier: Modifier = Modifier) {
    // Read as one: "This week, 55 min, 1 sit".
    Column(modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        Text(value, style = MaterialTheme.typography.titleLarge, maxLines = 1)
        Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A value with buttons to make it smaller and larger. */
@Composable
private fun Stepper(
    value: String,
    what: String,
    onShorter: () -> Unit,
    onLonger: () -> Unit,
    canShorten: Boolean,
    canLengthen: Boolean,
    tag: String,
    modifier: Modifier = Modifier,
    big: Boolean = false,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = if (big) Arrangement.Center else Arrangement.Start) {
        val boxed = if (big) Modifier.fillMaxWidth() else Modifier
        Row(boxed, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = if (big) Arrangement.Center else Arrangement.Start) {
            IconButton(onClick = onShorter, enabled = canShorten, modifier = Modifier.testTag("$tag-shorter")) {
                Icon(AppIcons.Minus, contentDescription = stringResource(R.string.meditation_shorter, what))
            }
            Text(
                value,
                style = if (big) MaterialTheme.typography.displaySmall else MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(min = if (big) 140.dp else 56.dp).testTag("$tag-value"),
            )
            IconButton(onClick = onLonger, enabled = canLengthen, modifier = Modifier.testTag("$tag-longer")) {
                Icon(AppIcons.Plus, contentDescription = stringResource(R.string.meditation_longer, what))
            }
        }
    }
}

@Composable
private fun SwitchRow(title: String, body: String, checked: Boolean, onChange: (Boolean) -> Unit, tag: String, enabled: Boolean = true) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun Divider() = HorizontalDivider(Modifier.padding(vertical = 14.dp), color = MaterialTheme.colorScheme.outlineVariant)

@Composable
private fun SetupCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Card(
        modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.padding(18.dp)) { content() }
    }
}

/** The quiet colours of a running sit, the same in light and dark, so the screen glows as little as it can. */
private object Night {
    val background = Color(0xFF111518)
    val text = Color(0xFFE8E3DA)
    val muted = Color(0xFF9E9A92)
    val accent = Color(0xFFC995B6)
    val track = Color(0x24FFFFFF)
}

/**
 * Whether the ring sweeps from the frame clock. It always does in the app; a test of the whole
 * screen turns it off, as a frame loop that never ends keeps a Compose test from going idle.
 */
val LocalSmoothRing = staticCompositionLocalOf { true }

/**
 * How far the ring has swept, 0 to 1, read in the draw phase only. It follows the frame clock
 * against the moment the phase ends ([phaseEndsAt] on [clock]), so the ring moves smoothly between
 * the once-a-second ticks of [position] without recomposing anything; without that moment it shows
 * the last tick. It does not depend on the animation scale, which a person may have turned off.
 */
@Composable
private fun rememberRingProgress(position: SitPosition, phaseEndsAt: Long?, clock: () -> Long): () -> Float {
    val phaseMillis = position.phaseMillis.coerceAtLeast(1)
    val atTick = 1f - position.phaseRemainingMillis / phaseMillis.toFloat()
    val frameAt = remember { mutableLongStateOf(clock()) }
    val smooth = LocalSmoothRing.current && phaseEndsAt != null
    if (smooth) {
        LaunchedEffect(phaseEndsAt) {
            while (true) withFrameNanos { frameAt.longValue = clock() }
        }
    }
    return {
        if (!smooth) atTick else 1f - (phaseEndsAt - frameAt.longValue).coerceIn(0, phaseMillis) / phaseMillis.toFloat()
    }
}

/**
 * A running sit: the phase, the time to its next gong in a ring, and what follows. The screen
 * stays on. Ending asks first; within the first minute the user may also discard the sit.
 */
@Composable
fun SitRunning(
    state: SitState.Running,
    onEnd: () -> Unit,
    onDiscard: () -> Unit = {},
    /** Whether the alarm volume is down, so the gong would not be heard. */
    gongMuted: Boolean = false,
    /** The timer's clock, the one [SitState.Running.phaseEndsAtMillis] is on. */
    elapsedClock: () -> Long = SystemClock::elapsedRealtime,
) {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    val formatter = LocalFormatter.current
    val position = state.position
    var confirming by rememberSaveable { mutableStateOf(false) }
    val remainingSeconds = (position.phaseRemainingMillis + 999) / 1_000
    val ringProgress = rememberRingProgress(position, state.phaseEndsAtMillis, elapsedClock)
    val countdown = formatter.duration(remainingSeconds).toString()
    val countdownLabel = stringResource(R.string.meditation_countdown, countdown)
    Box(Modifier.fillMaxSize().background(Night.background).windowInsetsPadding(WindowInsets.systemBars).testTag("meditation-running")) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.weight(1f))
            Text(
                when (position.phase) {
                    SitPhase.SETTLING -> stringResource(R.string.meditation_running_settling)
                    SitPhase.MAIN -> stringResource(R.string.meditation_running_main, formatter.hoursMinutes(state.plan.mainMillis / 1_000).toString())
                    SitPhase.METTA -> stringResource(R.string.meditation_running_metta, formatter.hoursMinutes(state.plan.mettaMillis / 1_000).toString())
                },
                style = MaterialTheme.typography.titleMedium,
                color = Night.accent,
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag("meditation-phase"),
            )
            Spacer(Modifier.height(24.dp))
            Box(Modifier.size(260.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize().testTag("meditation-ring")) {
                    val progress = ringProgress()
                    val stroke = 6.dp.toPx()
                    val topLeft = Offset(stroke / 2, stroke / 2)
                    val arc = Size(size.width - stroke, size.height - stroke)
                    drawArc(Night.track, 0f, 360f, false, topLeft, arc, style = Stroke(stroke))
                    if (progress > 0f) drawArc(Night.accent, -90f, 360f * progress, false, topLeft, arc, style = Stroke(stroke, cap = StrokeCap.Round))
                }
                Text(
                    countdown,
                    color = Night.text,
                    fontSize = 56.sp,
                    fontWeight = FontWeight.Light,
                    // Equal-width digits, so the time does not shift sideways as it counts down.
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    modifier = Modifier.semantics { contentDescription = countdownLabel }.testTag("meditation-countdown"),
                )
            }
            Spacer(Modifier.height(24.dp))
            val next = when {
                position.phase == SitPhase.SETTLING -> null
                position.phase == SitPhase.MAIN && state.plan.mettaMinutes != null ->
                    stringResource(R.string.meditation_running_then_metta, formatter.hoursMinutes(state.plan.mettaMillis / 1_000).toString())
                else -> stringResource(R.string.meditation_running_then_end)
            }
            if (next != null) Text(next, style = MaterialTheme.typography.bodyLarge, color = Night.muted, textAlign = TextAlign.Center)
            if (position.phase != SitPhase.SETTLING && position.remainingMillis > position.phaseRemainingMillis) {
                Text(
                    stringResource(R.string.meditation_running_left, formatter.hoursMinutes((position.remainingMillis + 999) / 1_000).toString()),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Night.muted,
                )
            }
            state.heartRate?.let { HeartRateLine(it) }
            if (gongMuted) {
                Text(
                    stringResource(R.string.meditation_running_gong_muted),
                    style = MaterialTheme.typography.labelMedium,
                    color = Night.muted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 16.dp).testTag("meditation-gong-muted"),
                )
            }
            if (state.quiet) {
                Text(
                    stringResource(R.string.meditation_running_quiet),
                    style = MaterialTheme.typography.labelMedium,
                    color = Night.muted,
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            OutlinedButton(
                onClick = { confirming = true },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Night.text),
                modifier = Modifier.testTag("meditation-end"),
            ) { Text(stringResource(R.string.meditation_end)) }
        }
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(stringResource(R.string.meditation_end_confirm_title)) },
            text = {
                Text(
                    stringResource(
                        when {
                            position.phase == SitPhase.SETTLING -> R.string.meditation_end_confirm_settling
                            state.discardable -> R.string.meditation_end_confirm_body_short
                            else -> R.string.meditation_end_confirm_body
                        },
                    ),
                )
            },
            confirmButton = {
                // Stacked, so three choices read clearly at any width: the one that keeps comes first.
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(
                        onClick = {
                            confirming = false
                            onEnd()
                        },
                        modifier = Modifier.testTag("meditation-end-confirm"),
                    ) { Text(stringResource(if (position.phase == SitPhase.SETTLING) R.string.meditation_end_confirm else R.string.meditation_end_keep)) }
                    if (state.discardable) {
                        TextButton(
                            onClick = {
                                confirming = false
                                onDiscard()
                            },
                            modifier = Modifier.testTag("meditation-end-discard"),
                        ) { Text(stringResource(R.string.meditation_end_discard)) }
                    }
                    TextButton(onClick = { confirming = false }, modifier = Modifier.testTag("meditation-keep-sitting")) {
                        Text(stringResource(R.string.meditation_keep_sitting))
                    }
                }
            },
            modifier = Modifier.testTag("meditation-end-dialog"),
        )
    }
}

/** The watch's heart rate during the sit, or why there is none. */
@Composable
private fun HeartRateLine(heart: LiveHeartRateState) {
    val bpm = heart.bpm
    val text = when {
        bpm != null && heart.status == LiveStatus.Live -> stringResource(R.string.meditation_running_bpm, bpm)
        heart.status == LiveStatus.WaitingForSync -> stringResource(R.string.meditation_running_hr_sync)
        heart.status == LiveStatus.NoSignal -> stringResource(R.string.meditation_running_hr_no_signal)
        heart.status == LiveStatus.NoContact -> stringResource(R.string.meditation_running_hr_no_contact)
        heart.status is LiveStatus.Failed -> stringResource(R.string.meditation_running_hr_failed)
        heart.status == LiveStatus.Listening -> stringResource(R.string.meditation_running_hr_waiting)
        else -> stringResource(R.string.meditation_running_hr_connecting)
    }
    Row(Modifier.padding(top = 16.dp).semantics(mergeDescendants = true) {}.testTag("meditation-heart"), verticalAlignment = Alignment.CenterVertically) {
        Icon(AppIcons.Heart, contentDescription = null, tint = AppTheme.data.heartRate.copy(alpha = 0.8f), modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = Night.muted)
    }
}

/** What the sit came to, until the user is done. */
@Composable
fun SitFinished(result: SitResult, onDone: () -> Unit) {
    val formatter = LocalFormatter.current
    val (title, body, session) = when (result) {
        is SitResult.Saved -> Triple(
            if (result.session.completed) R.string.meditation_finished_complete else R.string.meditation_finished_early,
            R.string.meditation_finished_saved_body,
            result.session,
        )
        is SitResult.NotSaved -> Triple(R.string.meditation_finished_not_saved, R.string.meditation_finished_not_saved_body, result.session)
    }
    Column(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.statusBars)
            .verticalScroll(rememberScrollState())
            .padding(24.dp)
            .testTag("meditation-finished"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Spacer(Modifier.height(48.dp))
        Icon(AppIcons.Meditation, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(56.dp))
        Spacer(Modifier.height(16.dp))
        Text(stringResource(title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, modifier = Modifier.semantics { heading() })
        Text(
            stringResource(body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp),
        )
        Spacer(Modifier.height(24.dp))
        SitValues(session, formatter, Modifier.fillMaxWidth())
        Spacer(Modifier.height(32.dp))
        Button(onClick = onDone, modifier = Modifier.widthIn(min = 160.dp).testTag("meditation-done")) { Text(stringResource(R.string.meditation_done)) }
    }
}

/** A sit's time in all, its main sit and Metta, and its heart rate when recorded. */
@Composable
fun SitValues(session: MeditationSession, formatter: MetricFormatter, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.testTag("meditation-split"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LabeledQuantity(stringResource(R.string.meditation_in_all), formatter.hoursMinutes(session.durationSeconds), Modifier.weight(1f))
            LabeledQuantity(stringResource(R.string.metric_vipassana), formatter.hoursMinutes(session.mainSeconds), Modifier.weight(1f))
            if (session.withMetta) {
                LabeledQuantity(stringResource(R.string.metric_metta), formatter.hoursMinutes(session.mettaSeconds), Modifier.weight(1f))
            }
        }
        session.heartRate?.let { hr ->
            Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.testTag("meditation-heart-values"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LabeledQuantity(stringResource(R.string.live_hr_average), formatter.heartRate(hr.averageBpm), Modifier.weight(1f))
                LabeledQuantity(stringResource(R.string.live_hr_lowest), formatter.heartRate(hr.minBpm), Modifier.weight(1f))
                LabeledQuantity(stringResource(R.string.live_hr_highest), formatter.heartRate(hr.maxBpm), Modifier.weight(1f))
            }
        }
    }
}
