package app.fit100companion.ui.sport

import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import app.fit100companion.model.SportKind
import kotlin.math.min

/**
 * Our own image for a session's sport: a colour field with a backdrop and the sport's pictogram.
 * Used as list thumbnails and as the analysis header for sessions without a GPS track.
 *
 * @param pictogramScale size of the pictogram relative to the shorter side.
 */
@Composable
fun ActivityImage(sport: SportKind, modifier: Modifier = Modifier, pictogramScale: Float = 0.62f) {
    val label = stringResource(sport.labelRes)
    Canvas(modifier.semantics { contentDescription = label }) {
        drawSportImage(sport.family, SportPictograms.of(sport), pictogramScale)
    }
}

/** Shown while a session is still loading: the backdrop without a pictogram. */
@Composable
fun ActivityImagePlaceholder(modifier: Modifier = Modifier) {
    val start = MaterialTheme.colorScheme.surfaceContainerHigh
    val end = MaterialTheme.colorScheme.surfaceContainerHighest
    Canvas(modifier) {
        drawRect(Brush.linearGradient(listOf(start, end), Offset.Zero, Offset(size.width, size.height)))
        val c = Offset(size.width / 2, size.height / 2)
        val r = min(size.width, size.height) * 0.18f
        drawCircle(Color.White.copy(alpha = 0.25f), r * 1.6f, c, style = Stroke(r * 0.12f))
        drawCircle(Color.White.copy(alpha = 0.18f), r, c)
    }
}

fun DrawScope.drawSportImage(family: SportFamily, pictogram: Pictogram?, pictogramScale: Float) {
    drawRect(Brush.linearGradient(listOf(family.start, family.end), Offset.Zero, Offset(size.width, size.height)))
    when (family.backdrop) {
        Backdrop.HILLS -> drawHills()
        Backdrop.MOUNTAINS -> drawMountains()
        Backdrop.WAVES -> drawWaves()
        Backdrop.ROOM -> drawRoom()
    }
    if (pictogram != null) {
        val side = min(size.width, size.height) * pictogramScale
        val origin = Offset((size.width - side) / 2, (size.height - side) / 2)
        drawPictogram(pictogram, Color.White, origin, side)
    }
}

private val Soft = Color.White.copy(alpha = 0.14f)
private val Softer = Color.White.copy(alpha = 0.09f)

private fun DrawScope.drawHills() {
    val w = size.width
    val h = size.height
    drawCircle(Softer, min(w, h) * 0.16f, Offset(w * 0.2f, h * 0.24f))
    drawPath(
        Path().apply {
            moveTo(0f, h * 0.78f)
            cubicTo(w * 0.25f, h * 0.62f, w * 0.45f, h * 0.7f, w * 0.62f, h * 0.76f)
            cubicTo(w * 0.8f, h * 0.82f, w * 0.9f, h * 0.7f, w, h * 0.68f)
            lineTo(w, h)
            lineTo(0f, h)
            close()
        },
        Softer,
    )
    drawPath(
        Path().apply {
            moveTo(0f, h * 0.9f)
            cubicTo(w * 0.3f, h * 0.8f, w * 0.6f, h * 0.95f, w, h * 0.84f)
            lineTo(w, h)
            lineTo(0f, h)
            close()
        },
        Soft,
    )
}

private fun DrawScope.drawMountains() {
    val w = size.width
    val h = size.height
    drawPath(
        Path().apply {
            moveTo(0f, h * 0.85f)
            lineTo(w * 0.22f, h * 0.52f)
            lineTo(w * 0.38f, h * 0.72f)
            lineTo(w * 0.6f, h * 0.38f)
            lineTo(w * 0.86f, h * 0.76f)
            lineTo(w, h * 0.62f)
            lineTo(w, h)
            lineTo(0f, h)
            close()
        },
        Softer,
    )
    drawPath(
        Path().apply {
            moveTo(0f, h * 0.92f)
            cubicTo(w * 0.35f, h * 0.84f, w * 0.65f, h * 0.96f, w, h * 0.88f)
            lineTo(w, h)
            lineTo(0f, h)
            close()
        },
        Soft,
    )
}

private fun DrawScope.drawWaves() {
    val w = size.width
    val h = size.height
    for ((i, y) in listOf(0.7f, 0.82f, 0.94f).withIndex()) {
        val amp = h * 0.025f
        val path = Path().apply {
            moveTo(0f, h * y)
            var x = 0f
            val step = w / 6
            while (x < w) {
                quadraticTo(x + step / 2, h * y - amp, x + step, h * y)
                x += step
            }
            lineTo(w, h)
            lineTo(0f, h)
            close()
        }
        drawPath(path, if (i == 0) Softer else Soft.copy(alpha = 0.08f))
    }
}

private fun DrawScope.drawRoom() {
    val w = size.width
    val h = size.height
    drawRect(Softer, Offset(0f, h * 0.8f), Size(w, h * 0.2f))
    val stroke = Stroke(width = min(w, h) * 0.012f)
    for (i in -3..3) {
        val x = w / 2 + i * w * 0.2f
        drawLine(Softer, Offset(w / 2 + i * w * 0.08f, h * 0.8f), Offset(x, h), stroke.width)
    }
    drawRoundRect(
        Softer,
        Offset(w * 0.08f, h * 0.12f),
        Size(w * 0.18f, h * 0.38f),
        androidx.compose.ui.geometry.CornerRadius(min(w, h) * 0.03f),
    )
}
