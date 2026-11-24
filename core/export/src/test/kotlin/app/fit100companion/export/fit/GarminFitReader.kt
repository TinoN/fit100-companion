package app.fit100companion.export.fit

import com.garmin.fit.Decode
import com.garmin.fit.Mesg
import com.garmin.fit.MesgBroadcaster
import com.garmin.fit.MesgNum
import java.io.ByteArrayInputStream

/** Decodes FIT bytes with Garmin's reference SDK, used as an independent oracle in tests. */
class GarminFitReader(private val bytes: ByteArray) {
    val messages: List<Mesg> by lazy {
        val decode = Decode()
        val broadcaster = MesgBroadcaster(decode)
        val out = mutableListOf<Mesg>()
        broadcaster.addListener(com.garmin.fit.MesgListener { out += it })
        decode.read(ByteArrayInputStream(bytes), broadcaster, broadcaster)
        out
    }

    fun isIntact(): Boolean = Decode().checkFileIntegrity(ByteArrayInputStream(bytes))

    fun all(num: Int): List<Mesg> = messages.filter { it.num == num }

    val sessions get() = all(MesgNum.SESSION).map { com.garmin.fit.SessionMesg(it) }
    val laps get() = all(MesgNum.LAP).map { com.garmin.fit.LapMesg(it) }
    val records get() = all(MesgNum.RECORD).map { com.garmin.fit.RecordMesg(it) }
    val events get() = all(MesgNum.EVENT).map { com.garmin.fit.EventMesg(it) }
    val activities get() = all(MesgNum.ACTIVITY).map { com.garmin.fit.ActivityMesg(it) }
    val fileIds get() = all(MesgNum.FILE_ID).map { com.garmin.fit.FileIdMesg(it) }

    /** Developer field values of [mesg] by field name. */
    fun developerValues(mesg: Mesg): Map<String, Number?> =
        mesg.developerFields.associate { it.name to (it.value as? Number) }
}
