package app.fit100companion.ui

import app.fit100companion.export.BatchExport
import app.fit100companion.export.ShareExport
import app.fit100companion.export.ShareRunStore
import app.fit100companion.ui.activities.ShareRunHost
import app.fit100companion.ui.activities.ShareRunViewModel
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import app.fit100companion.AppContainer
import app.fit100companion.R
import app.fit100companion.export.AndroidExportDestinations
import app.fit100companion.meditation.SitState
import app.fit100companion.model.MeditationSession
import app.fit100companion.ui.activities.ActivitiesScreen
import app.fit100companion.ui.activities.ActivitiesViewModel
import app.fit100companion.ui.analysis.AnalysisScreen
import app.fit100companion.ui.analysis.AnalysisViewModel
import app.fit100companion.ui.analysis.LocalTrackMapProvider
import app.fit100companion.ui.calendar.CalendarScreen
import app.fit100companion.ui.calendar.CalendarViewModel
import app.fit100companion.ui.goals.GoalsScreen
import app.fit100companion.ui.goals.GoalsViewModel
import app.fit100companion.ui.heartrate.HeartRateRecordingScreen
import app.fit100companion.ui.heartrate.HeartRateRecordingViewModel
import app.fit100companion.ui.heartrate.LiveHeartRateScreen
import app.fit100companion.ui.heartrate.LiveHeartRateViewModel
import app.fit100companion.insights.GoalInput
import app.fit100companion.insights.MetricFormatter
import app.fit100companion.ui.components.AppIcons
import app.fit100companion.ui.components.LocalFormatter
import app.fit100companion.ui.home.HomeScreen
import app.fit100companion.ui.home.HomeViewModel
import app.fit100companion.ui.meditation.MeditationDetailScreen
import app.fit100companion.ui.meditation.MeditationDetailViewModel
import app.fit100companion.ui.meditation.MeditationScreen
import app.fit100companion.ui.meditation.MeditationViewModel
import app.fit100companion.ui.navigation.ActivitiesRoute
import app.fit100companion.ui.navigation.AnalysisRoute
import app.fit100companion.ui.navigation.CalendarRoute
import app.fit100companion.ui.navigation.GoalsRoute
import app.fit100companion.ui.navigation.HeartRateRecordingRoute
import app.fit100companion.ui.navigation.HomeRoute
import app.fit100companion.ui.navigation.LiveHeartRateRoute
import app.fit100companion.ui.navigation.MeditationRoute
import app.fit100companion.ui.navigation.MeditationSitRoute
import app.fit100companion.ui.navigation.SleepRoute
import app.fit100companion.ui.sleep.SleepScreen
import app.fit100companion.ui.sleep.SleepViewModel
import app.fit100companion.ui.navigation.ProfileRoute
import app.fit100companion.ui.profile.DataExportSection
import app.fit100companion.ui.profile.DataExportViewModel
import app.fit100companion.ui.profile.AssistSourceViewModel
import app.fit100companion.ui.profile.ProfileScreen
import app.fit100companion.ui.watch.SyncStatusBar
import app.fit100companion.ui.watch.rememberWatchActions
import kotlinx.coroutines.flow.map
import java.time.LocalDate
import java.time.temporal.WeekFields
import kotlin.reflect.KClass

private enum class Tab(val route: Any, val routeClass: KClass<*>, val label: Int, val icon: ImageVector) {
    HOME(HomeRoute, HomeRoute::class, R.string.tab_home, AppIcons.Home),
    ACTIVITIES(ActivitiesRoute, ActivitiesRoute::class, R.string.tab_activities, AppIcons.Activities),
    MEDITATE(MeditationRoute, MeditationRoute::class, R.string.tab_meditate, AppIcons.Meditation),
    PROFILE(ProfileRoute, ProfileRoute::class, R.string.tab_profile, AppIcons.Profile),
}

/**
 * The app shell: four tabs, and the session analysis, a meditation sit, the calendar, goals and
 * live heart rate on top of them.
 */
@Composable
fun CompanionApp(container: AppContainer, navController: NavHostController = rememberNavController()) {
    val backStack by navController.currentBackStackEntryAsState()
    val destination = backStack?.destination
    val currentTab = Tab.entries.firstOrNull { tab -> destination?.hasRoute(tab.routeClass) == true }

    fun openTab(tab: Tab) {
        navController.navigate(tab.route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    /** Opens an activity from a list: a meditation sit on its own screen, a workout in its analysis. */
    fun openSession(id: String) {
        navController.navigate(if (MeditationSession.isMeditationId(id)) MeditationSitRoute(id) else AnalysisRoute(id))
    }

    // A running sit fills the whole screen, without the tabs.
    val sit by container.meditationSits.state.collectAsStateWithLifecycle()
    val sitting = currentTab == Tab.MEDITATE && sit is SitState.Running

    // Files being sent one by one show where they stand over whatever screen is open.
    val appContext = LocalContext.current.applicationContext
    val runs = viewModel {
        ShareRunViewModel(
            ShareRunStore(appContext),
            container.data,
            BatchExport(container.data, container.exporter),
            runFolder = { ShareExport.runFolder(appContext) },
        )
    }
    ShareRunHost(runs)

    val locale = LocalConfiguration.current.locales[0]
    val formatter = remember(locale) { MetricFormatter(locale) }
    CompositionLocalProvider(LocalTrackMapProvider provides container.trackMap, LocalFormatter provides formatter) {
        Scaffold(
            contentWindowInsets = WindowInsets(0),
            bottomBar = {
                if (currentTab != null && !sitting) {
                    NavigationBar {
                        Tab.entries.forEach { tab ->
                            NavigationBarItem(
                                selected = tab == currentTab,
                                onClick = { openTab(tab) },
                                icon = { Icon(tab.icon, contentDescription = null) },
                                label = { Text(stringResource(tab.label)) },
                                // Material's default amber label is too faint on the light background.
                                colors = NavigationBarItemDefaults.colors(selectedTextColor = MaterialTheme.colorScheme.onSurface),
                                modifier = Modifier.testTag("tab-${tab.name.lowercase()}"),
                            )
                        }
                    }
                }
            },
        ) { padding ->
            NavHost(navController, startDestination = HomeRoute, modifier = Modifier.fillMaxSize().padding(padding)) {
                composable<HomeRoute> {
                    val vm = viewModel { HomeViewModel(container.data, container.clock, container.goals.goals, container.today) }
                    val watch by container.watch.state.collectAsStateWithLifecycle()
                    val actions = rememberWatchActions(container.watch)
                    HomeScreen(
                        viewModel = vm,
                        onOpenSession = ::openSession,
                        onSeeAll = { openTab(Tab.ACTIVITIES) },
                        onOpenSettings = { openTab(Tab.PROFILE) },
                        syncBar = if (watch.paired == null) null else {
                            { SyncStatusBar(watch, actions, container.watch::stop, container.clock) }
                        },
                        onOpenCalendar = { navController.navigate(CalendarRoute) },
                        onEditGoals = { navController.navigate(GoalsRoute) },
                        onOpenLiveHeartRate = if (watch.paired == null) null else {
                            { navController.navigate(LiveHeartRateRoute) }
                        },
                        onOpenSleep = { navController.navigate(SleepRoute(it.toString())) },
                    )
                }
                composable<SleepRoute> { entry ->
                    val date = LocalDate.parse(entry.toRoute<SleepRoute>().date)
                    val vm = viewModel(key = "sleep-$date") { SleepViewModel(container.data, date, container.clock, container.today) }
                    SleepScreen(viewModel = vm, onBack = { navController.popBackStack() })
                }
                composable<ActivitiesRoute> {
                    val context = LocalContext.current.applicationContext
                    val vm = viewModel {
                        ActivitiesViewModel(
                            container.data,
                            container.clock,
                            container.imports,
                            container.exporter,
                            exportFolder = { ShareExport.emptyFolder(context) },
                            runFolder = { ShareExport.runFolder(context) },
                        )
                    }
                    ActivitiesScreen(
                        viewModel = vm,
                        onOpenSession = ::openSession,
                        onOpenSettings = { openTab(Tab.PROFILE) },
                        onShareOneByOne = runs::start,
                    )
                }
                composable<MeditationRoute> {
                    val vm = viewModel {
                        MeditationViewModel(
                            sits = container.meditationSits,
                            store = container.meditations,
                            settings = container.meditationSettings,
                            quietAccess = container.quietAccess,
                            watchPaired = container.watch.state.map { it.paired != null },
                            preview = container.gongPreview,
                            clock = container.clock,
                            firstDayOfWeek = WeekFields.of(locale).firstDayOfWeek,
                        )
                    }
                    MeditationScreen(
                        viewModel = vm,
                        today = LocalDate.now(container.clock),
                        onOpenSit = ::openSession,
                        onOpenCalendar = { navController.navigate(CalendarRoute) },
                    )
                }
                composable<MeditationSitRoute> { entry ->
                    val id = entry.toRoute<MeditationSitRoute>().meditationId
                    val vm = viewModel(key = id) {
                        MeditationDetailViewModel(id, container.meditations, rename = container.data::rename, delete = container.data::delete)
                    }
                    MeditationDetailScreen(viewModel = vm, today = LocalDate.now(container.clock), onBack = { navController.popBackStack() })
                }
                composable<ProfileRoute> {
                    val goals by container.goals.goals.collectAsStateWithLifecycle()
                    val context = LocalContext.current
                    val export = viewModel {
                        DataExportViewModel(
                            source = container.dataExchange,
                            imports = container.imports,
                            destinations = AndroidExportDestinations(context.applicationContext),
                            metadata = container.exportMetadata,
                            clock = container.clock,
                            backups = container.backups,
                        )
                    }
                    val assistSource = viewModel { AssistSourceViewModel(container.settings, container.assistSourceLookup) }
                    ProfileScreen(
                        container.settings,
                        container.watch,
                        container.clock,
                        goals,
                        onEditGoals = { navController.navigate(GoalsRoute) },
                        onOpenLiveHeartRate = { navController.navigate(LiveHeartRateRoute) },
                        dataExport = { DataExportSection(export) },
                        assistSource = assistSource,
                    )
                }
                composable<AnalysisRoute> { entry ->
                    val id = entry.toRoute<AnalysisRoute>().sessionId
                    val vm = viewModel(key = id) { AnalysisViewModel(id, container.data, container.exporter, container.settings) }
                    AnalysisScreen(viewModel = vm, onBack = { navController.popBackStack() })
                }
                composable<CalendarRoute> {
                    val vm = viewModel { CalendarViewModel(container.data, container.clock, container.goals.goals) }
                    CalendarScreen(
                        viewModel = vm,
                        onBack = { navController.popBackStack() },
                        onOpenSession = ::openSession,
                        onEditGoals = { navController.navigate(GoalsRoute) },
                    )
                }
                composable<GoalsRoute> {
                    val vm = viewModel { GoalsViewModel(container.goals, GoalInput(locale)) }
                    GoalsScreen(viewModel = vm, onBack = { navController.popBackStack() })
                }
                composable<LiveHeartRateRoute> {
                    val vm = viewModel {
                        LiveHeartRateViewModel(container.heartRateLink, container.heartRateRecordings, container.watch, container.background, container.clock::millis)
                    }
                    LiveHeartRateScreen(
                        viewModel = vm,
                        clock = container.clock,
                        onBack = { navController.popBackStack() },
                        onOpenRecording = { navController.navigate(HeartRateRecordingRoute(it)) },
                    )
                }
                composable<HeartRateRecordingRoute> { entry ->
                    val id = entry.toRoute<HeartRateRecordingRoute>().recordingId
                    val vm = viewModel(key = "heart-rate-recording-$id") { HeartRateRecordingViewModel(id, container.heartRateRecordings) }
                    HeartRateRecordingScreen(viewModel = vm, clock = container.clock, onBack = { navController.popBackStack() })
                }
            }
        }
    }
}
