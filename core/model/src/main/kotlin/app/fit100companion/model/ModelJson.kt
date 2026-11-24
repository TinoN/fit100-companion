package app.fit100companion.model

import kotlinx.serialization.json.Json

/** The JSON settings shared by local storage and the archive export. */
object ModelJson {
    /** Compact form for the local database. */
    val compact: Json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    /** Human-readable form for files the user keeps. */
    val pretty: Json = Json(compact) {
        prettyPrint = true
    }

    fun encodeSession(session: TrainingSession): String = compact.encodeToString(TrainingSession.serializer(), session)

    fun decodeSession(json: String): TrainingSession = compact.decodeFromString(TrainingSession.serializer(), json)

    fun encodeDaily(daily: DailyActivity): String = compact.encodeToString(DailyActivity.serializer(), daily)

    fun decodeDaily(json: String): DailyActivity = compact.decodeFromString(DailyActivity.serializer(), json)

    fun encodeHealth(health: DailyHealth): String = compact.encodeToString(DailyHealth.serializer(), health)

    fun decodeHealth(json: String): DailyHealth = compact.decodeFromString(DailyHealth.serializer(), json)
}
