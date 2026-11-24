package app.fit100companion.ui.navigation

import kotlinx.serialization.Serializable

@Serializable
data object HomeRoute

@Serializable
data object ActivitiesRoute

@Serializable
data object ProfileRoute

@Serializable
data class AnalysisRoute(val sessionId: String)

@Serializable
data object CalendarRoute

@Serializable
data object GoalsRoute

@Serializable
data object LiveHeartRateRoute

@Serializable
data class HeartRateRecordingRoute(val recordingId: Long)

/** The Sleep screen on the night that ended on the morning of [date] (ISO yyyy-MM-dd). */
@Serializable
data class SleepRoute(val date: String)

@Serializable
data object MeditationRoute

@Serializable
data class MeditationSitRoute(val meditationId: String)
