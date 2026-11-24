package app.fit100companion.protocol.parse

import app.fit100companion.model.RawRecordKind

/**
 * The kind a raw record is kept as, read from the data type in its header (record byte 12): a
 * day or a night ([RawRecordKind.DAILY]), a workout ([RawRecordKind.ACTIVITY]) or a track
 * ([RawRecordKind.GPS]), a pool swim ([RawRecordKind.SWIM]); null for a record too short to say,
 * or of a type this app does not know.
 * The records the history test kept as [RawRecordKind.OTHER] are given their kind by it.
 */
fun keptKindOf(record: ByteArray): RawRecordKind? {
    if (record.size <= SyncRecordAssembler.DATA_TYPE_OFFSET) return null
    return when (record[SyncRecordAssembler.DATA_TYPE_OFFSET].toInt() and 0xFF) {
        DailyRecordParser.TYPE_STEPS, DailyRecordParser.TYPE_SLEEP, DailyRecordParser.TYPE_HEART_RATE,
        DailyRecordParser.TYPE_SPO2, DailyRecordParser.TYPE_STRESS,
        -> RawRecordKind.DAILY
        SyncRecordAssembler.DATA_TYPE_ACTIVITY, 0x0D, 0x0E -> RawRecordKind.ACTIVITY
        SyncRecordAssembler.DATA_TYPE_GPS -> RawRecordKind.GPS
        TYPE_SWIM -> RawRecordKind.SWIM
        else -> null
    }
}

/** The data type of a pool swim's record. */
private const val TYPE_SWIM = 0x06
