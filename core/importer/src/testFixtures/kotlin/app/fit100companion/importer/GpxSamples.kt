package app.fit100companion.importer

import java.io.InputStream

/**
 * Synthetic GPX files for tests: made-up coordinates around an arbitrary point, never anyone's
 * real route, in the shapes real exports have.
 */
object GpxSamples {
    /** Shaped like a Decathlon Hub export: `ele` and `time` only, no extensions; 300 points 2 s apart, one 4 s gap; 1.8 km at 3 m/s. */
    const val HUB_SHAPE_BARE = "hub-shape-bare.gpx"

    /** One point a second for 239 s at 2.5 m/s, with Garmin TrackPointExtension heart rate (120 + s / 5) and cadence (84). */
    const val WITH_HR_CADENCE = "with-hr-cadence.gpx"

    fun open(name: String): InputStream = checkNotNull(GpxSamples::class.java.getResourceAsStream("/gpx/$name")) { "missing sample $name" }

    fun bytes(name: String): ByteArray = open(name).use { it.readBytes() }
}
