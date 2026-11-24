package app.fit100companion.export.fit

import app.fit100companion.export.ExportMetadata
import app.fit100companion.export.fit.FitBaseType.ENUM
import app.fit100companion.export.fit.FitBaseType.SINT32
import app.fit100companion.export.fit.FitBaseType.UINT16
import app.fit100companion.export.fit.FitBaseType.UINT32
import app.fit100companion.export.fit.FitBaseType.UINT8
import app.fit100companion.export.fit.FitProfile.Message
import app.fit100companion.export.fit.FitProfile.semicircles
import app.fit100companion.export.fit.FitProfile.timestamp
import app.fit100companion.model.Lap
import app.fit100companion.model.SessionLaps
import app.fit100companion.model.SessionTimeline
import app.fit100companion.model.TimelineSample
import app.fit100companion.model.TrainingSession
import app.fit100companion.model.WatchUnits
import kotlin.math.roundToLong

/**
 * Exports a session as a FIT activity file: the most complete exchange format.
 *
 * Contents: file id, a session with all summary values and time in each heart-rate zone,
 * one lap per completed kilometre (from the watch's own splits) plus the remainder, or the laps an
 * imported file recorded, and one record per timeline sample carrying heart rate, cadence, speed,
 * distance, position and pace.
 * Values FIT has no standard field for (steps, VO2max, stride length, pace, the raw sport
 * code) are written as developer fields, described inside the file.
 */
class FitExporter(private val metadata: ExportMetadata = ExportMetadata()) {

    fun export(session: TrainingSession): ByteArray {
        val writer = FitWriter()
        val timeline = SessionTimeline.build(session)
        val laps = SessionLaps.of(session)
        val start = session.startEpochSecond
        val end = session.effectiveEndEpochSecond
        val runLike = session.sport.kind.isRunLike

        writer.write(fileId(session))
        writer.write(developerDataId())
        DeveloperFields.all.forEach { writer.write(fieldDescription(it)) }
        writer.write(event(start, FitProfile.EventType.START))
        timeline.forEach { writer.write(record(start, it, runLike)) }
        laps.forEach { writer.write(lap(session, it, timeline, runLike)) }
        writer.write(event(end, FitProfile.EventType.STOP_ALL))
        writer.write(sessionMessage(session, laps.size, timeline, runLike))
        writer.write(activity(session))
        return writer.toByteArray()
    }

    private fun fileId(session: TrainingSession) = FitMessageBuilder(Message.FILE_ID)
        .put(0, ENUM, FitProfile.FileType.ACTIVITY)
        .put(1, UINT16, FitProfile.MANUFACTURER_DEVELOPMENT)
        .put(2, UINT16, 0)
        .put(4, UINT32, timestamp(session.startEpochSecond))
        .putText(8, metadata.creatorName)
        .build()

    private fun developerDataId() = FitMessageBuilder(Message.DEVELOPER_DATA_ID)
        .putArray(1, FitBaseType.BYTE, APPLICATION_ID)
        .put(3, UINT8, 0)
        .build()

    private fun fieldDescription(field: FitDeveloperField) = FitMessageBuilder(Message.FIELD_DESCRIPTION)
        .put(0, UINT8, 0)
        .put(1, UINT8, field.num.toLong())
        .put(2, UINT8, field.type.id.toLong())
        .putText(3, field.name)
        .putText(8, field.units)
        .put(14, UINT16, field.nativeMessage.toLong())
        .build()

    private fun event(unixSecond: Long, eventType: Long) = FitMessageBuilder(Message.EVENT)
        .put(253, UINT32, timestamp(unixSecond))
        .put(0, ENUM, FitProfile.Event.TIMER)
        .put(1, ENUM, eventType)
        .put(4, UINT8, 0)
        .build()

    private fun record(start: Long, sample: TimelineSample, runLike: Boolean): FitMessage {
        val cadence = sample.cadenceSpm?.let { fitCadence(it, runLike) }
        return FitMessageBuilder(Message.RECORD)
            .put(253, UINT32, timestamp(start + sample.offsetSeconds))
            .put(0, SINT32, sample.position?.let { semicircles(it.latitude) })
            .put(1, SINT32, sample.position?.let { semicircles(it.longitude) })
            .put(2, UINT16, sample.position?.altitudeMeters?.let(FitProfile::altitude))
            .put(3, UINT8, sample.heartRateBpm?.toLong())
            .put(4, UINT8, cadence?.first)
            .put(53, UINT8, cadence?.second)
            .put(5, UINT32, sample.distanceMeters?.let { (it * 100).roundToLong() })
            .put(73, UINT32, sample.speedMetersPerSecond?.let { (it * 1000).roundToLong() })
            .putDeveloper(DeveloperFields.PACE, sample.paceSecondsPerKm?.toLong())
            .build()
    }

    private fun lap(session: TrainingSession, lap: Lap, timeline: List<TimelineSample>, runLike: Boolean): FitMessage {
        val start = session.startEpochSecond + lap.startOffsetSeconds
        val end = session.startEpochSecond + lap.endOffsetSeconds
        val positions = timeline.filter { it.position != null && it.offsetSeconds in lap.startOffsetSeconds..lap.endOffsetSeconds }
        val firstPos = positions.firstOrNull()?.position
        val lastPos = positions.lastOrNull()?.position
        val avgCadence = lap.avgCadenceSpm?.let { fitCadence(it, runLike) }
        val maxCadence = lap.maxCadenceSpm?.let { fitCadence(it, runLike) }
        return FitMessageBuilder(Message.LAP)
            .put(254, UINT16, lap.index.toLong())
            .put(253, UINT32, timestamp(end))
            .put(0, ENUM, FitProfile.Event.LAP)
            .put(1, ENUM, FitProfile.EventType.STOP)
            .put(2, UINT32, timestamp(start))
            .put(3, SINT32, firstPos?.let { semicircles(it.latitude) })
            .put(4, SINT32, firstPos?.let { semicircles(it.longitude) })
            .put(5, SINT32, lastPos?.let { semicircles(it.latitude) })
            .put(6, SINT32, lastPos?.let { semicircles(it.longitude) })
            .put(7, UINT32, lap.elapsedSeconds * 1000L)
            .put(8, UINT32, lap.durationSeconds * 1000L)
            .put(9, UINT32, (lap.distanceMeters * 100).roundToLong())
            .put(110, UINT32, lap.avgSpeedMetersPerSecond?.let { (it * 1000).roundToLong() })
            .put(15, UINT8, lap.avgHeartRateBpm?.toLong())
            .put(16, UINT8, lap.maxHeartRateBpm?.toLong())
            .put(17, UINT8, avgCadence?.first)
            .put(80, UINT8, avgCadence?.second)
            .put(18, UINT8, maxCadence?.first)
            .put(81, UINT8, maxCadence?.second)
            .put(11, UINT16, lap.calories?.toLong())
            .put(24, ENUM, FitProfile.lapTriggerOf(lap.trigger))
            .put(25, ENUM, FitProfile.sportOf(session.sport.kind).first)
            .build()
    }

    private fun sessionMessage(session: TrainingSession, lapCount: Int, timeline: List<TimelineSample>, runLike: Boolean): FitMessage {
        val s = session.summary
        // Steps and the raw sport code are the watch's; an imported session has neither.
        val fromWatch = !session.origin.isImported
        val (sport, subSport) = FitProfile.sportOf(session.sport.kind)
        val avgSpeed = s.speedRaw.avg.takeIf { it > 0 }?.let(WatchUnits::speedMetersPerSecond)
            ?: if (s.durationSeconds > 0) s.distanceMeters.toDouble() / s.durationSeconds else null
        val maxSpeed = s.speedRaw.max.takeIf { it > 0 }?.let(WatchUnits::speedMetersPerSecond)
        val avgCadence = s.stepFrequency.avg.takeIf { it > 0 }?.let { fitCadence(it, runLike) }
        val maxCadence = s.stepFrequency.max.takeIf { it > 0 }?.let { fitCadence(it, runLike) }
        val firstPos = timeline.firstOrNull { it.position != null }?.position
        return FitMessageBuilder(Message.SESSION)
            .put(254, UINT16, 0)
            .put(253, UINT32, timestamp(session.effectiveEndEpochSecond))
            .put(0, ENUM, FitProfile.Event.SESSION)
            .put(1, ENUM, FitProfile.EventType.STOP)
            .put(2, UINT32, timestamp(session.startEpochSecond))
            .put(3, SINT32, firstPos?.let { semicircles(it.latitude) })
            .put(4, SINT32, firstPos?.let { semicircles(it.longitude) })
            .put(5, ENUM, sport)
            .put(6, ENUM, subSport)
            // Elapsed time includes pauses, which an imported session can have; the timer time does not.
            .put(7, UINT32, maxOf(s.durationSeconds, session.effectiveEndEpochSecond - session.startEpochSecond) * 1000)
            .put(8, UINT32, s.durationSeconds * 1000)
            .put(9, UINT32, s.distanceMeters * 100)
            .put(10, UINT32, if (runLike) s.steps / 2 else null)
            .put(11, UINT16, s.calories.coerceAtMost(0xFFFE))
            .put(124, UINT32, avgSpeed?.let { (it * 1000).roundToLong() })
            .put(125, UINT32, maxSpeed?.let { (it * 1000).roundToLong() })
            .put(16, UINT8, WatchUnits.heartRateBpm(s.heartRate.avg)?.toLong())
            .put(17, UINT8, WatchUnits.heartRateBpm(s.heartRate.max)?.toLong())
            .put(64, UINT8, WatchUnits.heartRateBpm(s.heartRate.min)?.toLong())
            .put(18, UINT8, avgCadence?.first)
            .put(92, UINT8, avgCadence?.second)
            .put(19, UINT8, maxCadence?.first)
            .put(93, UINT8, maxCadence?.second)
            .put(24, UINT8, s.trainingEffectRaw.takeIf { it > 0 }?.toLong())
            .put(25, UINT16, 0)
            .put(26, UINT16, lapCount.toLong())
            .put(28, ENUM, FitProfile.SESSION_TRIGGER_ACTIVITY_END)
            .putArray(65, UINT32, s.zoneTimes.asList.map { it * 1000 })
            .putDeveloper(DeveloperFields.TOTAL_STEPS, s.steps.takeIf { fromWatch || it > 0 })
            .putDeveloper(DeveloperFields.VO2_MAX, s.vo2Max.takeIf { it > 0 }?.toLong())
            .putDeveloper(DeveloperFields.AVG_STRIDE, s.strideLengthCm.avg.takeIf { it > 0 }?.toLong())
            .putDeveloper(DeveloperFields.MAX_STRIDE, s.strideLengthCm.max.takeIf { it > 0 }?.toLong())
            .putDeveloper(DeveloperFields.AVG_KM_PACE, s.kmPaceSeconds.avg.takeIf { it > 0 }?.toLong())
            .putDeveloper(DeveloperFields.FASTEST_KM_PACE, s.kmPaceSeconds.fastest.takeIf { it > 0 }?.toLong())
            .putDeveloper(DeveloperFields.WATCH_SPORT_CODE, session.sport.idoCode.toLong().takeIf { fromWatch })
            .build()
    }

    private fun activity(session: TrainingSession): FitMessage {
        val end = session.effectiveEndEpochSecond
        return FitMessageBuilder(Message.ACTIVITY)
            .put(253, UINT32, timestamp(end))
            .put(0, UINT32, session.summary.durationSeconds * 1000)
            .put(1, UINT16, 1)
            .put(2, ENUM, FitProfile.ACTIVITY_TYPE_MANUAL)
            .put(3, ENUM, FitProfile.Event.ACTIVITY)
            .put(4, ENUM, FitProfile.EventType.STOP)
            .put(5, UINT32, timestamp(end + session.utcOffsetSeconds))
            .build()
    }

    /**
     * FIT stores running cadence per leg (strides per minute) plus a 1/128 fraction; the watch
     * reports steps per minute. Other sports keep the watch value unchanged.
     */
    private fun fitCadence(spm: Int, runLike: Boolean): Pair<Long, Long> =
        if (runLike) (spm / 2).toLong() to (if (spm % 2 == 1) 64L else 0L) else spm.toLong() to 0L

    /** Developer fields this app writes; numbers are stable across versions. */
    object DeveloperFields {
        val TOTAL_STEPS = FitDeveloperField(0, "total_steps", UINT32, "steps", Message.SESSION)
        val VO2_MAX = FitDeveloperField(1, "vo2_max", UINT8, "mL/kg/min", Message.SESSION)
        val AVG_STRIDE = FitDeveloperField(2, "avg_stride_length", UINT16, "cm", Message.SESSION)
        val MAX_STRIDE = FitDeveloperField(3, "max_stride_length", UINT16, "cm", Message.SESSION)
        val AVG_KM_PACE = FitDeveloperField(4, "avg_km_pace", UINT16, "s/km", Message.SESSION)
        val FASTEST_KM_PACE = FitDeveloperField(5, "fastest_km_pace", UINT16, "s/km", Message.SESSION)
        val WATCH_SPORT_CODE = FitDeveloperField(6, "watch_sport_code", UINT8, null, Message.SESSION)
        val PACE = FitDeveloperField(10, "pace", UINT16, "s/km", Message.RECORD)

        val all = listOf(TOTAL_STEPS, VO2_MAX, AVG_STRIDE, MAX_STRIDE, AVG_KM_PACE, FASTEST_KM_PACE, WATCH_SPORT_CODE, PACE)
    }

    private companion object {
        /** Random, fixed identifier of this application's developer fields. */
        val APPLICATION_ID: List<Long> = listOf(
            0x6b, 0x1f, 0x3c, 0x9a, 0x52, 0x0e, 0x4d, 0x71, 0xa8, 0x3b, 0x90, 0x2c, 0x5e, 0xd4, 0x17, 0x66,
        ).map { it.toLong() }
    }
}
