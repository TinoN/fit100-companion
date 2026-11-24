package app.fit100companion.ui.sport

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import app.fit100companion.model.SportKind

/**
 * Our own pictograms for the Fit100 M sports: simple figures drawn from round-capped strokes
 * on a 48 x 48 grid. Drawn in code, so they scale to any size and need no image files.
 */
sealed interface Glyph {
    /** An open polyline. */
    data class Line(val points: List<Offset>) : Glyph

    /** A filled dot, such as a head. */
    data class Dot(val center: Offset, val radius: Float) : Glyph

    /** A stroked circle or ellipse, such as a wheel. */
    data class Ring(val center: Offset, val radiusX: Float, val radiusY: Float = radiusX) : Glyph

    /** A filled rounded bar, such as a weight plate or a mat. */
    data class Bar(val topLeft: Offset, val size: Size) : Glyph
}

/** One pictogram: its glyphs on the 48-unit grid. */
class Pictogram(val glyphs: List<Glyph>) {
    companion object {
        const val GRID = 48f
    }
}

private fun line(vararg xy: Float): Glyph.Line = Glyph.Line(xy.toList().chunked(2) { (x, y) -> Offset(x, y) })
private fun head(x: Float, y: Float, r: Float = 3.6f) = Glyph.Dot(Offset(x, y), r)
private fun ring(x: Float, y: Float, rx: Float, ry: Float = rx) = Glyph.Ring(Offset(x, y), rx, ry)
private fun bar(x: Float, y: Float, w: Float, h: Float) = Glyph.Bar(Offset(x, y), Size(w, h))

object SportPictograms {

    private val runner = listOf(
        head(29f, 8.5f),
        line(27f, 14f, 23f, 25f),
        line(26.5f, 15.5f, 32f, 20f, 36.5f, 16.5f),
        line(26f, 15.5f, 20.5f, 18.5f, 17f, 23.5f),
        line(23f, 25f, 30f, 30f, 28.5f, 38.5f),
        line(23f, 25f, 18f, 31.5f, 10.5f, 32.5f),
    )

    private val walker = listOf(
        head(25f, 8.5f),
        line(24.5f, 14f, 23.5f, 26f),
        line(24.5f, 15.5f, 28.5f, 21f, 30f, 25.5f),
        line(24.5f, 15.5f, 21f, 20.5f, 19.5f, 25f),
        line(23.5f, 26f, 27.5f, 32.5f, 29.5f, 39.5f),
        line(23.5f, 26f, 20.5f, 33f, 17f, 39.5f),
    )

    private val running = Pictogram(runner + line(7f, 42f, 41f, 42f))
    private val treadmill = Pictogram(
        runner.map { it.shift(-3f, -2f) } + listOf(
            line(5f, 40f, 37f, 40f),
            line(37f, 40f, 41f, 40f, 42f, 18f),
            line(42f, 18f, 35f, 18f),
            ring(8f, 40f, 2f),
            ring(34f, 40f, 2f),
        ),
    )
    private val walking = Pictogram(walker + line(7f, 42f, 41f, 42f))
    private val indoorWalking = Pictogram(
        walker.map { it.shift(-6f, 1f) } + listOf(
            // A doorway: walking indoors.
            line(32f, 43f, 32f, 12f, 42f, 12f, 42f, 43f),
            line(5f, 43f, 44f, 43f),
        ),
    )
    private val hiking = Pictogram(
        listOf(
            head(24f, 8.5f),
            line(23f, 14f, 21f, 26f),
            bar(14.5f, 14f, 6.5f, 10f),
            line(23f, 15.5f, 28f, 20f, 31f, 21f),
            line(31f, 15f, 33f, 42f),
            line(21f, 26f, 26.5f, 32f, 26.5f, 40f),
            line(21f, 26f, 17f, 33f, 13.5f, 39.5f),
            line(7f, 43f, 41f, 43f),
        ),
    )
    private val swimming = Pictogram(
        listOf(
            head(12f, 21f),
            line(16f, 23f, 32f, 26f),
            line(17f, 22.5f, 22f, 14.5f, 29.5f, 17f),
            line(32f, 26f, 38f, 24f),
            line(4f, 33f, 9f, 30.5f, 14f, 33f, 19f, 30.5f, 24f, 33f, 29f, 30.5f, 34f, 33f, 39f, 30.5f, 44f, 33f),
            line(4f, 40f, 9f, 37.5f, 14f, 40f, 19f, 37.5f, 24f, 40f, 29f, 37.5f, 34f, 40f, 39f, 37.5f, 44f, 40f),
        ),
    )
    private val cycling = Pictogram(
        listOf(
            ring(11f, 34f, 7f),
            ring(37f, 34f, 7f),
            line(11f, 34f, 19f, 24f, 31f, 24f, 37f, 34f),
            line(19f, 24f, 23f, 34f, 11f, 34f),
            line(31f, 24f, 30f, 20f),
            head(29f, 7.5f),
            line(27f, 12.5f, 20f, 20f),
            line(26.5f, 13.5f, 31f, 19.5f),
            line(20f, 20f, 26f, 27f, 23f, 34f),
        ),
    )
    private val indoorCycling = Pictogram(
        listOf(
            ring(34f, 31f, 6f),
            line(8f, 42f, 40f, 42f),
            line(12f, 42f, 18f, 25f, 32f, 25f, 34f, 31f),
            line(34f, 31f, 37f, 42f),
            line(32f, 25f, 34f, 18f, 38f, 18f),
            line(18f, 25f, 16f, 22f),
            head(24f, 7.5f),
            line(22f, 12.5f, 17f, 21f),
            line(22f, 13.5f, 31f, 17.5f, 35f, 18f),
            line(17f, 21f, 25f, 27f, 23f, 34f),
        ),
    )
    private val fitness = Pictogram(
        listOf(
            head(24f, 8f),
            line(24f, 13.5f, 24f, 26f),
            line(24f, 15f, 16f, 9f, 12f, 4f),
            line(24f, 15f, 32f, 9f, 36f, 4f),
            line(24f, 26f, 17f, 34f, 13f, 41f),
            line(24f, 26f, 31f, 34f, 35f, 41f),
            line(6f, 43f, 42f, 43f),
        ),
    )
    private val rowing = Pictogram(
        listOf(
            line(4f, 40f, 44f, 40f),
            line(39f, 40f, 41f, 30f),
            bar(14f, 34.5f, 8f, 3.5f),
            head(15f, 15f),
            line(17f, 20f, 18f, 33f),
            line(17.5f, 22f, 27f, 26f, 37f, 28f),
            line(18f, 33f, 29f, 27f, 36f, 35f),
        ),
    )
    private val strength = Pictogram(
        listOf(
            line(6f, 9f, 42f, 9f),
            bar(4f, 4f, 4f, 10f),
            bar(40f, 4f, 4f, 10f),
            bar(9f, 5.5f, 3f, 7f),
            bar(36f, 5.5f, 3f, 7f),
            head(24f, 15.5f, 3.4f),
            line(24f, 20f, 24f, 30f),
            line(24f, 21.5f, 17f, 17f, 16f, 9f),
            line(24f, 21.5f, 31f, 17f, 32f, 9f),
            line(24f, 30f, 18f, 35f, 17f, 42f),
            line(24f, 30f, 30f, 35f, 31f, 42f),
        ),
    )
    private val yoga = Pictogram(
        listOf(
            head(24f, 14.5f, 3.4f),
            line(24f, 19.5f, 24f, 30f),
            line(24f, 20.5f, 16.5f, 13f, 23.2f, 4f),
            line(24f, 20.5f, 31.5f, 13f, 24.8f, 4f),
            line(24f, 30f, 24f, 43f),
            line(24f, 30f, 31.5f, 34f, 24.5f, 37.5f),
            line(10f, 44.5f, 38f, 44.5f),
        ),
    )
    private val pilates = Pictogram(
        listOf(
            bar(4f, 40f, 40f, 3f),
            head(11f, 25f),
            line(14f, 28f, 23f, 37f),
            line(23f, 37f, 33f, 24f, 41f, 17f),
            line(15f, 29f, 24f, 24f, 31f, 20f),
        ),
    )
    private val dance = Pictogram(
        listOf(
            head(22f, 8f),
            line(22f, 13.5f, 24f, 26f),
            line(22.5f, 15f, 15f, 10f, 13f, 4f),
            line(22.5f, 15f, 30f, 19f, 36f, 16f),
            line(24f, 26f, 22f, 34f, 22f, 42f),
            line(24f, 26f, 32f, 30f, 39f, 27f),
            line(36f, 5f, 36f, 11f),
            head(34.2f, 11.5f, 2.2f),
            line(36f, 5f, 40f, 6.5f),
        ),
    )
    private val elliptical = Pictogram(
        listOf(
            ring(24f, 38f, 13f, 4.5f),
            line(8f, 44f, 40f, 44f),
            head(24f, 7f),
            line(24f, 12.5f, 24f, 24f),
            line(24f, 14f, 30f, 19f, 35f, 13f),
            line(24f, 14f, 18f, 19f, 13f, 13f),
            line(35f, 13f, 37f, 38f),
            line(24f, 24f, 29f, 30f, 32f, 37f),
            line(24f, 24f, 19f, 31f, 15f, 36f),
        ),
    )
    private val crossTraining = Pictogram(
        listOf(
            bar(28f, 30f, 14f, 12f),
            head(17f, 8.5f),
            line(17f, 14f, 19f, 25f),
            line(17.5f, 15.5f, 11f, 19f, 9f, 13f),
            line(17.5f, 15.5f, 24f, 19f, 26f, 13f),
            line(19f, 25f, 26f, 26f, 30f, 22f),
            line(19f, 25f, 15f, 32f, 10f, 34f),
            line(4f, 43f, 44f, 43f),
        ),
    )
    private val hiit = Pictogram(
        listOf(
            head(18f, 9f),
            line(18f, 14.5f, 18f, 26f),
            line(18f, 16f, 11f, 10f, 9f, 4f),
            line(18f, 16f, 25f, 10f, 27f, 4f),
            line(18f, 26f, 12f, 32f, 13f, 38f),
            line(18f, 26f, 24f, 32f, 23f, 38f),
            line(6f, 43f, 30f, 43f),
            line(38f, 14f, 32f, 26f, 39f, 26f, 33f, 38f),
        ),
    )

    /** For a sport the app cannot name: a stopwatch. */
    /** Seated cross-legged, hands resting on the knees. */
    private val meditation = Pictogram(
        listOf(
            head(24f, 11.5f),
            line(24f, 17f, 24f, 29f),
            line(24f, 19f, 16.5f, 25f, 12.5f, 32.5f),
            line(24f, 19f, 31.5f, 25f, 35.5f, 32.5f),
            line(24f, 29f, 10.5f, 34f, 29.5f, 38.5f),
            line(24f, 29f, 37.5f, 34f, 18.5f, 38.5f),
            line(9f, 43f, 39f, 43f),
        ),
    )

    val fallback = Pictogram(
        listOf(
            ring(24f, 27f, 14f),
            line(24f, 27f, 24f, 18f),
            line(24f, 27f, 30f, 31f),
            line(20f, 7f, 28f, 7f),
            line(24f, 7f, 24f, 13f),
            line(36f, 13f, 39f, 10f),
        ),
    )

    fun of(kind: SportKind): Pictogram = when (kind) {
        SportKind.OUTDOOR_RUNNING -> running
        SportKind.TREADMILL -> treadmill
        SportKind.OUTDOOR_WALKING -> walking
        SportKind.INDOOR_WALKING -> indoorWalking
        SportKind.HIKING -> hiking
        SportKind.POOL_SWIMMING -> swimming
        SportKind.OUTDOOR_CYCLING -> cycling
        SportKind.INDOOR_CYCLING -> indoorCycling
        SportKind.FITNESS -> fitness
        SportKind.ROWING_MACHINE -> rowing
        SportKind.STRENGTH_TRAINING -> strength
        SportKind.YOGA -> yoga
        SportKind.PILATES -> pilates
        SportKind.DANCE -> dance
        SportKind.ELLIPTICAL -> elliptical
        SportKind.CROSS_TRAINING -> crossTraining
        SportKind.HIIT -> hiit
        SportKind.MEDITATION -> meditation
        SportKind.UNKNOWN -> fallback
    }
}

private fun Glyph.shift(dx: Float, dy: Float): Glyph {
    val d = Offset(dx, dy)
    return when (this) {
        is Glyph.Line -> Glyph.Line(points.map { it + d })
        is Glyph.Dot -> copy(center = center + d)
        is Glyph.Ring -> copy(center = center + d)
        is Glyph.Bar -> copy(topLeft = topLeft + d)
    }
}

/** Draws [pictogram] into a square of [size] pixels whose top-left corner is at [origin]. */
fun DrawScope.drawPictogram(pictogram: Pictogram, color: Color, origin: Offset, size: Float) {
    val scale = size / Pictogram.GRID
    val stroke = Stroke(width = 3.2f * scale, cap = StrokeCap.Round, join = StrokeJoin.Round)
    fun p(o: Offset) = Offset(origin.x + o.x * scale, origin.y + o.y * scale)
    for (glyph in pictogram.glyphs) {
        when (glyph) {
            is Glyph.Line -> {
                val path = Path().apply {
                    moveTo(p(glyph.points.first()).x, p(glyph.points.first()).y)
                    glyph.points.drop(1).forEach { val q = p(it); lineTo(q.x, q.y) }
                }
                drawPath(path, color, style = stroke)
            }
            is Glyph.Dot -> drawCircle(color, glyph.radius * scale, p(glyph.center))
            is Glyph.Ring -> {
                val topLeft = p(glyph.center - Offset(glyph.radiusX, glyph.radiusY))
                drawOval(color, topLeft, Size(glyph.radiusX * 2 * scale, glyph.radiusY * 2 * scale), style = stroke)
            }
            is Glyph.Bar -> drawRoundRect(
                color,
                p(glyph.topLeft),
                Size(glyph.size.width * scale, glyph.size.height * scale),
                androidx.compose.ui.geometry.CornerRadius(1.2f * scale),
            )
        }
    }
}
