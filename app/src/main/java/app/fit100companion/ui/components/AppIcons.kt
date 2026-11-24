package app.fit100companion.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** The app's own line icons on a 24-unit grid; [androidx.compose.material3.Icon] tints them. */
object AppIcons {
    val Home: ImageVector = icon("home") {
        moveTo(4f, 10.5f); lineTo(12f, 4f); lineTo(20f, 10.5f)
        moveTo(6f, 9f); lineTo(6f, 20f); lineTo(18f, 20f); lineTo(18f, 9f)
        moveTo(10f, 20f); lineTo(10f, 14f); lineTo(14f, 14f); lineTo(14f, 20f)
    }

    val Activities: ImageVector = icon("activities") {
        moveTo(3f, 12f); lineTo(7f, 12f); lineTo(9.5f, 6f); lineTo(14f, 18f); lineTo(16.5f, 12f); lineTo(21f, 12f)
    }

    val Profile: ImageVector = icon("profile") {
        moveTo(12f, 4f)
        arcTo(4f, 4f, 0f, true, true, 11.99f, 4f)
        moveTo(4.5f, 20f)
        curveTo(5.5f, 15.5f, 8.5f, 14f, 12f, 14f)
        curveTo(15.5f, 14f, 18.5f, 15.5f, 19.5f, 20f)
    }

    val Back: ImageVector = icon("back") {
        moveTo(19f, 12f); lineTo(5f, 12f)
        moveTo(11f, 6f); lineTo(5f, 12f); lineTo(11f, 18f)
    }

    val Share: ImageVector = icon("share") {
        moveTo(12f, 15f); lineTo(12f, 3.5f)
        moveTo(7.5f, 8f); lineTo(12f, 3.5f); lineTo(16.5f, 8f)
        moveTo(8f, 11f); lineTo(5f, 11f); lineTo(5f, 20.5f); lineTo(19f, 20.5f); lineTo(19f, 11f); lineTo(16f, 11f)
    }

    /** More actions: three dots in a column, each a tiny closed circle the stroke fills. */
    val More: ImageVector = icon("more") {
        listOf(5.5f, 12f, 18.5f).forEach { y ->
            moveTo(12f, y - 0.9f)
            arcTo(0.9f, 0.9f, 0f, true, true, 11.99f, y - 0.9f)
            close()
        }
    }

    /** Editing, for renaming an activity and editing the daily goals alike: a pencil, its tip at the lower left. */
    val Edit: ImageVector = icon("edit") {
        moveTo(4.5f, 19.5f); lineTo(5.4f, 15.6f); lineTo(15.6f, 5.4f); lineTo(18.6f, 8.4f); lineTo(8.4f, 18.6f); close()
        moveTo(13.4f, 7.6f); lineTo(16.4f, 10.6f)
    }

    val Delete: ImageVector = icon("delete") {
        moveTo(4.5f, 7f); lineTo(19.5f, 7f)
        moveTo(9.5f, 7f); lineTo(9.5f, 4.5f); lineTo(14.5f, 4.5f); lineTo(14.5f, 7f)
        moveTo(6.5f, 7f); lineTo(7.4f, 20f); lineTo(16.6f, 20f); lineTo(17.5f, 7f)
        moveTo(10.25f, 11f); lineTo(10.25f, 16f)
        moveTo(13.75f, 11f); lineTo(13.75f, 16f)
    }

    /** Bringing something onto the phone: Share's arrow turned round, into the tray. */
    val Download: ImageVector = icon("download") {
        moveTo(12f, 3.5f); lineTo(12f, 15f)
        moveTo(7.5f, 10.5f); lineTo(12f, 15f); lineTo(16.5f, 10.5f)
        moveTo(5f, 14f); lineTo(5f, 20.5f); lineTo(19f, 20.5f); lineTo(19f, 14f)
    }

    val Calendar: ImageVector = icon("calendar") {
        moveTo(4f, 6f); lineTo(20f, 6f); lineTo(20f, 20f); lineTo(4f, 20f); close()
        moveTo(4f, 10.5f); lineTo(20f, 10.5f)
        moveTo(8f, 3.5f); lineTo(8f, 7.5f)
        moveTo(16f, 3.5f); lineTo(16f, 7.5f)
    }

    val ChevronLeft: ImageVector = icon("chevron-left") {
        moveTo(15f, 5.5f); lineTo(8.5f, 12f); lineTo(15f, 18.5f)
    }

    val ChevronRight: ImageVector = icon("chevron-right") {
        moveTo(9f, 5.5f); lineTo(15.5f, 12f); lineTo(9f, 18.5f)
    }

    val Minus: ImageVector = icon("minus") {
        moveTo(5.5f, 12f); lineTo(18.5f, 12f)
    }

    val Plus: ImageVector = icon("plus") {
        moveTo(5.5f, 12f); lineTo(18.5f, 12f)
        moveTo(12f, 5.5f); lineTo(12f, 18.5f)
    }

    val Close: ImageVector = icon("close") {
        moveTo(6f, 6f); lineTo(18f, 18f)
        moveTo(18f, 6f); lineTo(6f, 18f)
    }

    val Check: ImageVector = icon("check") {
        moveTo(5f, 12.5f); lineTo(10f, 17.5f); lineTo(19f, 7f)
    }

    val Expand: ImageVector = icon("expand") {
        moveTo(14f, 4f); lineTo(20f, 4f); lineTo(20f, 10f)
        moveTo(20f, 4f); lineTo(13.5f, 10.5f)
        moveTo(10f, 20f); lineTo(4f, 20f); lineTo(4f, 14f)
        moveTo(4f, 20f); lineTo(10.5f, 13.5f)
    }

    val Map: ImageVector = icon("map") {
        moveTo(3.5f, 6f); lineTo(9f, 4f); lineTo(15f, 6.5f); lineTo(20.5f, 4.5f); lineTo(20.5f, 18f)
        lineTo(15f, 20f); lineTo(9f, 17.5f); lineTo(3.5f, 19.5f); close()
        moveTo(9f, 4f); lineTo(9f, 17.5f)
        moveTo(15f, 6.5f); lineTo(15f, 20f)
    }

    val Heart: ImageVector = icon("heart") {
        moveTo(12f, 19.5f)
        curveTo(5f, 15f, 3f, 11.5f, 3.5f, 8.5f)
        curveTo(4f, 5.5f, 7.5f, 4f, 10f, 5.5f)
        curveTo(11f, 6.1f, 11.6f, 6.8f, 12f, 7.5f)
        curveTo(12.4f, 6.8f, 13f, 6.1f, 14f, 5.5f)
        curveTo(16.5f, 4f, 20f, 5.5f, 20.5f, 8.5f)
        curveTo(21f, 11.5f, 19f, 15f, 12f, 19.5f)
        close()
    }

    val Moon: ImageVector = icon("moon") {
        moveTo(19.5f, 14.5f)
        curveTo(15f, 16.5f, 9.5f, 13.5f, 9.5f, 8f)
        curveTo(9.5f, 6.5f, 9.9f, 5.2f, 10.5f, 4f)
        curveTo(6.5f, 4.8f, 3.8f, 8.3f, 4f, 12.4f)
        curveTo(4.3f, 16.8f, 8f, 20.2f, 12.4f, 20f)
        curveTo(15.6f, 19.8f, 18.3f, 17.6f, 19.5f, 14.5f)
        close()
    }

    val Stress: ImageVector = icon("stress") {
        moveTo(3f, 15f); curveTo(5f, 9f, 7f, 9f, 9f, 15f); curveTo(11f, 21f, 13f, 21f, 15f, 15f)
        curveTo(17f, 9f, 19f, 9f, 21f, 15f)
        moveTo(12f, 3.5f); lineTo(12f, 6.5f)
    }

    val Drop: ImageVector = icon("drop") {
        moveTo(12f, 3.5f)
        curveTo(9f, 8f, 6f, 11f, 6f, 14.5f)
        curveTo(6f, 18f, 8.7f, 20.5f, 12f, 20.5f)
        curveTo(15.3f, 20.5f, 18f, 18f, 18f, 14.5f)
        curveTo(18f, 11f, 15f, 8f, 12f, 3.5f)
        close()
    }

    val Info: ImageVector = icon("info") {
        moveTo(12f, 3.5f)
        arcTo(8.5f, 8.5f, 0f, true, true, 11.99f, 3.5f)
        moveTo(12f, 11f); lineTo(12f, 16.5f)
        moveTo(12f, 7.6f); lineTo(12f, 7.8f)
    }

    val Watch: ImageVector = icon("watch") {
        moveTo(8f, 7f); lineTo(16f, 7f); lineTo(16f, 17f); lineTo(8f, 17f); close()
        moveTo(9f, 7f); lineTo(10f, 3f); lineTo(14f, 3f); lineTo(15f, 7f)
        moveTo(9f, 17f); lineTo(10f, 21f); lineTo(14f, 21f); lineTo(15f, 17f)
        moveTo(12f, 10f); lineTo(12f, 12f); lineTo(13.5f, 13f)
    }

    val Shield: ImageVector = icon("shield") {
        moveTo(12f, 3.5f); lineTo(19f, 6f); lineTo(19f, 11.5f)
        curveTo(19f, 15.5f, 16f, 19f, 12f, 20.5f)
        curveTo(8f, 19f, 5f, 15.5f, 5f, 11.5f)
        lineTo(5f, 6f); close()
        moveTo(9f, 12f); lineTo(11.2f, 14.2f); lineTo(15.2f, 9.8f)
    }

    /** Seated cross-legged, as the meditation tab and its notification show it. */
    val Meditation: ImageVector = icon("meditation") {
        moveTo(12f, 3.9f)
        arcTo(1.85f, 1.85f, 0f, true, true, 11.99f, 3.9f)
        moveTo(12f, 8.6f); lineTo(12f, 14.4f)
        moveTo(12f, 9.6f); lineTo(8.3f, 12.5f); lineTo(6.3f, 16.2f)
        moveTo(12f, 9.6f); lineTo(15.7f, 12.5f); lineTo(17.7f, 16.2f)
        moveTo(12f, 14.4f); lineTo(5.3f, 17f); lineTo(14.7f, 19.3f)
        moveTo(12f, 14.4f); lineTo(18.7f, 17f); lineTo(9.3f, 19.3f)
    }

    /** A bowl struck once, for the gongs. */
    val Bell: ImageVector = icon("bell") {
        moveTo(4f, 12f); curveTo(4f, 17f, 7.5f, 19.5f, 12f, 19.5f); curveTo(16.5f, 19.5f, 20f, 17f, 20f, 12f); lineTo(4f, 12f)
        moveTo(8f, 8.5f); curveTo(9f, 7f, 10.5f, 6.5f, 12f, 6.5f)
        moveTo(14.5f, 4f); lineTo(17.5f, 7f)
    }

    val Flag: ImageVector = icon("flag") {
        moveTo(6f, 21f); lineTo(6f, 4f)
        moveTo(6f, 4.5f); lineTo(18f, 4.5f); lineTo(15.5f, 8.5f); lineTo(18f, 12.5f); lineTo(6f, 12.5f)
    }

    private fun icon(name: String, block: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
                pathBuilder = block,
            )
            .build()
}
