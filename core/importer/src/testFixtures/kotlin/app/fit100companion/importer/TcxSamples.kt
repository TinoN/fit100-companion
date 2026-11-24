package app.fit100companion.importer

import java.io.InputStream

/**
 * Synthetic TCX files for tests: made-up coordinates around an arbitrary point, never anyone's
 * real route, in the shapes Garmin's exports have.
 */
object TcxSamples {
    /**
     * Running from 2026-04-12T07:30:00Z, one track point every 2 s: 1200 s moving at 2.5 m/s with a
     * 60 s pause from 600 s, in three 1 km laps (Distance, Distance, Manual; the second spans the
     * pause in two tracks), each stating 400 s, 1000 m, 70 kcal, top speed 2.8 m/s, its average and
     * highest heart rate, and run cadence 84/86/88 (highest 90/92/94) strides per minute. Points carry
     * altitude, the foot pod's distance (GPS reads 2 % short of it), heart rate 130 + moving s / 20,
     * the lap's run cadence and speed. Recorded by "Synthetic Watch", written by "Synthetic Exporter".
     */
    const val WITH_HR_CADENCE_LAPS = "with-hr-cadence-laps.tcx"

    /** Biking from 2026-04-18T16:00:00Z: positions and times only, a point every 5 s for 600 s at 6 m/s, in one lap stating nothing. */
    const val BARE = "bare.tcx"

    fun open(name: String): InputStream = checkNotNull(TcxSamples::class.java.getResourceAsStream("/tcx/$name")) { "missing sample $name" }

    fun bytes(name: String): ByteArray = open(name).use { it.readBytes() }
}
