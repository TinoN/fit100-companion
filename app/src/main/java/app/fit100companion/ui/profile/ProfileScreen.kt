package app.fit100companion.ui.profile

import androidx.core.content.ContextCompat
import androidx.compose.ui.platform.LocalContext
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import android.os.Build
import android.content.pm.PackageManager
import android.Manifest
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fit100companion.BuildConfig
import app.fit100companion.R
import app.fit100companion.data.AppSettings
import app.fit100companion.insights.DailyGoals
import app.fit100companion.ui.components.AppIcons
import app.fit100companion.sync.WatchController
import app.fit100companion.ui.components.LocalFormatter
import app.fit100companion.ui.theme.AppTheme
import app.fit100companion.ui.watch.WatchCard
import app.fit100companion.ui.watch.rememberWatchActions
import java.time.Clock

/**
 * Settings: the watch and its live heart rate, sample data, map background, goals, exporting all
 * data and the full backup, and the privacy promise.
 */
@Composable
fun ProfileScreen(
    settings: AppSettings,
    watch: WatchController,
    clock: Clock,
    goals: DailyGoals = DailyGoals(),
    onEditGoals: (() -> Unit)? = null,
    /** Opens the live heart rate; offered once a watch is paired. */
    onOpenLiveHeartRate: (() -> Unit)? = null,
    /** Exporting everything at once, and the full backup. */
    dataExport: (@Composable () -> Unit)? = null,
    /** Sets up the GPS assist download address; null leaves the setup out, as in previews. */
    assistSource: AssistSourceViewModel? = null,
) {
    val watchState by watch.state.collectAsStateWithLifecycle()
    val actions = rememberWatchActions(watch)
    val sample by settings.sampleMode.collectAsStateWithLifecycle()
    val tiles by settings.mapTiles.collectAsStateWithLifecycle()
    val formatter = LocalFormatter.current
    LazyColumn(
        modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars).testTag("profile"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(
                stringResource(R.string.profile_title),
                style = MaterialTheme.typography.headlineLarge,
                modifier = Modifier.padding(top = 12.dp, start = 4.dp).semantics { heading() },
            )
        }
        item {
            WatchCard(
                watchState,
                actions,
                onStop = watch::stop,
                onForget = watch::forget,
                clock = clock,
                onReadLog = watch::diagnosticLog,
                onReadRawRecords = watch::rawRecordsReport,
            )
        }
        if (watchState.paired != null && onOpenLiveHeartRate != null) {
            item {
                LinkCard(
                    icon = AppIcons.Heart,
                    tint = AppTheme.data.heartRate,
                    title = stringResource(R.string.live_hr_title),
                    body = stringResource(R.string.live_hr_profile_body),
                    onClick = onOpenLiveHeartRate,
                    modifier = Modifier.testTag("profile-live-hr"),
                )
            }
        }
        if (watchState.paired != null) {
            item { DailySyncCard(settings) }
            item { AssistCard(watch, clock, assistSource) }
        }
        item {
            ToggleCard(
                title = stringResource(R.string.profile_sample_title),
                body = stringResource(R.string.profile_sample_body),
                checked = sample,
                onChange = settings::setSampleMode,
                tag = "toggle-sample",
            )
        }
        item {
            ToggleCard(
                title = stringResource(R.string.profile_tiles_title),
                body = stringResource(R.string.profile_tiles_body),
                checked = tiles,
                onChange = settings::setMapTiles,
                tag = "toggle-tiles",
            )
        }
        item {
            val values = listOf(
                stringResource(R.string.goal_steps) to formatter.count(goals.steps),
                stringResource(R.string.goal_calories) to formatter.calories(goals.calories).toString(),
                stringResource(R.string.goal_distance) to formatter.distance(goals.distanceMeters).toString(),
                stringResource(R.string.goal_active_time) to formatter.hoursMinutes(goals.activeMinutes * 60).toString(),
                stringResource(R.string.goal_sleep) to formatter.hoursMinutes(goals.sleepMinutes * 60).toString(),
            )
            SettingsCard {
                Text(stringResource(R.string.profile_goals_title), style = MaterialTheme.typography.titleMedium)
                values.forEach { (label, value) ->
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Text(value, style = MaterialTheme.typography.labelLarge)
                    }
                }
                Text(
                    stringResource(R.string.profile_goals_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
                if (onEditGoals != null) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = onEditGoals, modifier = Modifier.testTag("profile-edit-goals")) {
                            Text(stringResource(R.string.goals_edit))
                        }
                    }
                }
            }
        }
        if (dataExport != null) item { dataExport() }
        item { InfoCard(AppIcons.Shield, stringResource(R.string.profile_privacy_title), stringResource(R.string.profile_privacy_body)) }
        item {
            InfoCard(
                AppIcons.Info,
                stringResource(R.string.profile_about_title),
                stringResource(R.string.profile_about_body) + "\n" + stringResource(R.string.profile_version, BuildConfig.VERSION_NAME, BuildConfig.BUILD_DATE),
            )
        }
    }
}

/**
 * The opt-in daily sync. Turning it on asks to show notifications (Android 13 and newer), for the
 * reminder after two days without a sync; the daily sync runs whatever the answer.
 */
@Composable
private fun DailySyncCard(settings: AppSettings) {
    val daily by settings.dailySync.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    ToggleCard(
        title = stringResource(R.string.profile_daily_sync_title),
        body = stringResource(R.string.profile_daily_sync_body),
        checked = daily,
        onChange = { on ->
            settings.setDailySync(on)
            if (on && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        },
        tag = "toggle-daily-sync",
    )
}

@Composable
private fun SettingsCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Card(
        modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.padding(18.dp)) { content() }
    }
}

/** A card that opens another screen. */
@Composable
private fun LinkCard(icon: ImageVector, tint: Color, title: String, body: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Card(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Row(Modifier.padding(start = 18.dp, end = 12.dp, top = 18.dp, bottom = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            // Level with the title, as on the other cards; the chevron stays centred.
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.align(Alignment.Top).size(24.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(8.dp))
            Icon(AppIcons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun InfoCard(icon: ImageVector, title: String, body: String) {
    SettingsCard {
        Row(verticalAlignment = Alignment.Top) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(14.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ToggleCard(title: String, body: String, checked: Boolean, onChange: (Boolean) -> Unit, tag: String) {
    SettingsCard(Modifier.toggleable(checked, role = Role.Switch, onValueChange = onChange).testTag(tag)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(12.dp))
            Switch(checked = checked, onCheckedChange = null)
        }
    }
}
