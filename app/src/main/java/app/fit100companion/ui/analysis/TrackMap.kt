package app.fit100companion.ui.analysis

import android.annotation.SuppressLint
import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.fit100companion.R
import app.fit100companion.model.GpsPoint
import app.fit100companion.ui.theme.AppTheme
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/** What a route map shows. */
data class TrackMapState(
    val track: List<GpsPoint>,
    /** The point picked on a chart, marked on the map. */
    val highlight: GpsPoint? = null,
    /** The split picked in the table, drawn over the track. */
    val segment: List<GpsPoint> = emptyList(),
    /** Whether map tiles may be loaded from OpenStreetMap. */
    val tilesEnabled: Boolean = false,
)

/** Draws a route map. Swappable so tests and previews can avoid the native map renderer. */
interface TrackMapRenderer {
    @Composable
    fun TrackMap(state: TrackMapState, interactive: Boolean, modifier: Modifier)
}

val LocalTrackMapProvider = staticCompositionLocalOf<TrackMapRenderer> { SketchTrackMap }

/** A light map drawing without tiles: the route on a plain background. No native code, no network. */
object SketchTrackMap : TrackMapRenderer {
    @Composable
    override fun TrackMap(state: TrackMapState, interactive: Boolean, modifier: Modifier) {
        TrackSketch(state, modifier)
    }
}

/** Projects positions to Web Mercator so the sketch keeps the map's proportions. */
private fun mercatorY(lat: Double): Double = ln(tan(PI / 4 + lat * PI / 360))

@Composable
fun TrackSketch(state: TrackMapState, modifier: Modifier = Modifier) {
    val background = MaterialTheme.colorScheme.surfaceContainerHigh
    val grid = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
    val track = AppTheme.data.track
    val accent = AppTheme.data.trackHighlight
    val description = stringResource(R.string.map_description)
    Canvas(modifier.semantics { contentDescription = description }) {
        drawRect(background)
        val step = size.minDimension / 6
        var gx = step / 2
        while (gx < size.width) { drawLine(grid, Offset(gx, 0f), Offset(gx, size.height), 1f); gx += step }
        var gy = step / 2
        while (gy < size.height) { drawLine(grid, Offset(0f, gy), Offset(size.width, gy), 1f); gy += step }
        if (state.track.size < 2) return@Canvas
        val xs = state.track.map { it.longitude * PI / 180 }
        val ys = state.track.map { mercatorY(it.latitude) }
        val minX = xs.min(); val maxX = xs.max(); val minY = ys.min(); val maxY = ys.max()
        val pad = size.minDimension * 0.12f
        val scale = min((size.width - 2 * pad) / max(maxX - minX, 1e-9), (size.height - 2 * pad) / max(maxY - minY, 1e-9))
        val ox = (size.width - (maxX - minX) * scale) / 2
        val oy = (size.height - (maxY - minY) * scale) / 2
        fun project(p: GpsPoint) = Offset(
            (ox + (p.longitude * PI / 180 - minX) * scale).toFloat(),
            (oy + (maxY - mercatorY(p.latitude)) * scale).toFloat(),
        )
        fun path(points: List<GpsPoint>) = Path().apply {
            points.forEachIndexed { i, p -> val o = project(p); if (i == 0) moveTo(o.x, o.y) else lineTo(o.x, o.y) }
        }
        val w = size.minDimension * 0.022f
        drawPath(path(state.track), Color.White, style = Stroke(w * 2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawPath(path(state.track), track, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
        if (state.segment.size >= 2) {
            drawPath(path(state.segment), accent, style = Stroke(w * 1.6f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        // End first, so on a loop the start marker stays visible on top.
        drawCircle(Color.White, w * 2.4f, project(state.track.last()))
        drawCircle(END_COLOR, w * 1.6f, project(state.track.last()))
        drawCircle(Color.White, w * 2.4f, project(state.track.first()))
        drawCircle(START_COLOR, w * 1.6f, project(state.track.first()))
        state.highlight?.let {
            drawCircle(Color.White, w * 3.2f, project(it))
            drawCircle(accent, w * 2.2f, project(it))
        }
    }
}

private val START_COLOR = Color(0xFF2E9E5B)
private val END_COLOR = Color(0xFF222826)

/**
 * The real map: MapLibre (open source) with OpenStreetMap raster tiles when the user allowed
 * them, otherwise a plain background. The route itself is drawn on the phone and never sent.
 */
object MapLibreTrackMap : TrackMapRenderer {
    @Composable
    override fun TrackMap(state: TrackMapState, interactive: Boolean, modifier: Modifier) {
        val context = LocalContext.current
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val density = LocalDensity.current.density
        val colors = MapColors(
            background = MaterialTheme.colorScheme.surfaceContainerHigh.toArgb(),
            track = AppTheme.data.track.toArgb(),
            accent = AppTheme.data.trackHighlight.toArgb(),
        )
        val description = stringResource(R.string.map_description)
        val controller = remember { MapController(density) }
        val mapView = remember { controller.createView(context, interactive) }

        DisposableEffect(lifecycle, mapView) {
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> mapView.onStart()
                    Lifecycle.Event.ON_RESUME -> mapView.onResume()
                    Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                    Lifecycle.Event.ON_STOP -> mapView.onStop()
                    else -> Unit
                }
            }
            lifecycle.addObserver(observer)
            onDispose {
                lifecycle.removeObserver(observer)
                mapView.onPause()
                mapView.onStop()
                mapView.onDestroy()
            }
        }
        LaunchedEffect(state.track, state.tilesEnabled, colors) { controller.setRoute(state.track, state.tilesEnabled, colors) }
        LaunchedEffect(state.highlight, state.segment) { controller.setSelection(state.highlight, state.segment) }
        AndroidView(factory = { mapView }, modifier = modifier.semantics { contentDescription = description })
    }
}

private data class MapColors(val background: Int, val track: Int, val accent: Int)

/** Owns one MapLibre view and keeps its sources in step with the composable's state. */
private class MapController(private val density: Float) {
    private var map: MapLibreMap? = null
    private var style: Style? = null
    private var route: List<GpsPoint> = emptyList()
    private var tiles = false
    private var colors: MapColors? = null
    private var highlight: GpsPoint? = null
    private var segment: List<GpsPoint> = emptyList()
    private var styledFor: Pair<Boolean, MapColors>? = null

    @SuppressLint("ClickableViewAccessibility")
    fun createView(context: Context, interactive: Boolean): MapView {
        MapLibre.getInstance(context)
        val options = MapLibreMapOptions.createFromAttributes(context)
            .textureMode(true)
            .logoEnabled(false)
            .compassEnabled(false)
            .rotateGesturesEnabled(false)
            .tiltGesturesEnabled(false)
            .scrollGesturesEnabled(interactive)
            .zoomGesturesEnabled(interactive)
            .doubleTapGesturesEnabled(interactive)
        return MapView(context, options).apply {
            onCreate(null)
            getMapAsync { m ->
                map = m
                applyStyle()
            }
        }
    }

    fun setRoute(points: List<GpsPoint>, tilesEnabled: Boolean, mapColors: MapColors) {
        val routeChanged = points != route
        route = points
        tiles = tilesEnabled
        colors = mapColors
        if (styledFor != (tilesEnabled to mapColors)) applyStyle() else if (routeChanged) updateSources(fitCamera = true)
    }

    fun setSelection(point: GpsPoint?, split: List<GpsPoint>) {
        highlight = point
        segment = split
        updateSources(fitCamera = false)
    }

    private fun applyStyle() {
        val m = map ?: return
        val c = colors ?: return
        styledFor = tiles to c
        style = null
        m.setStyle(Style.Builder().fromJson(styleJson(tiles, c.background))) { loaded ->
            loaded.addSource(GeoJsonSource(SRC_TRACK))
            loaded.addSource(GeoJsonSource(SRC_SEGMENT))
            loaded.addSource(GeoJsonSource(SRC_ENDS))
            loaded.addSource(GeoJsonSource(SRC_HIGHLIGHT))
            val round = arrayOf(
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            )
            loaded.addLayer(LineLayer("track-casing", SRC_TRACK).withProperties(*round, PropertyFactory.lineColor(WHITE), PropertyFactory.lineWidth(7f)))
            loaded.addLayer(LineLayer("track", SRC_TRACK).withProperties(*round, PropertyFactory.lineColor(c.track), PropertyFactory.lineWidth(4f)))
            loaded.addLayer(LineLayer("segment", SRC_SEGMENT).withProperties(*round, PropertyFactory.lineColor(c.accent), PropertyFactory.lineWidth(6f)))
            loaded.addLayer(
                CircleLayer("ends", SRC_ENDS).withProperties(
                    PropertyFactory.circleRadius(6f),
                    PropertyFactory.circleColor(Expression.toColor(Expression.get("color"))),
                    PropertyFactory.circleStrokeColor(WHITE),
                    PropertyFactory.circleStrokeWidth(2.5f),
                ),
            )
            loaded.addLayer(
                CircleLayer("highlight", SRC_HIGHLIGHT).withProperties(
                    PropertyFactory.circleRadius(8f),
                    PropertyFactory.circleColor(c.accent),
                    PropertyFactory.circleStrokeColor(WHITE),
                    PropertyFactory.circleStrokeWidth(3f),
                ),
            )
            style = loaded
            updateSources(fitCamera = true)
        }
    }

    private fun updateSources(fitCamera: Boolean) {
        val s = style ?: return
        val m = map ?: return
        fun points(list: List<GpsPoint>) = list.map { Point.fromLngLat(it.longitude, it.latitude) }
        fun lines(list: List<GpsPoint>) = FeatureCollection.fromFeatures(
            if (list.size >= 2) listOf(Feature.fromGeometry(LineString.fromLngLats(points(list)))) else emptyList(),
        )
        s.getSourceAs<GeoJsonSource>(SRC_TRACK)?.setGeoJson(lines(route))
        s.getSourceAs<GeoJsonSource>(SRC_SEGMENT)?.setGeoJson(lines(segment))
        s.getSourceAs<GeoJsonSource>(SRC_ENDS)?.setGeoJson(
            FeatureCollection.fromFeatures(
                listOfNotNull(
                    route.lastOrNull()?.let { endFeature(it, END_COLOR.toArgb()) },
                    route.firstOrNull()?.let { endFeature(it, START_COLOR.toArgb()) },
                ),
            ),
        )
        s.getSourceAs<GeoJsonSource>(SRC_HIGHLIGHT)?.setGeoJson(
            FeatureCollection.fromFeatures(listOfNotNull(highlight?.let { Feature.fromGeometry(Point.fromLngLat(it.longitude, it.latitude)) })),
        )
        if (fitCamera && route.size >= 2) {
            val bounds = LatLngBounds.Builder().includes(route.map { LatLng(it.latitude, it.longitude) }).build()
            m.moveCamera(CameraUpdateFactory.newLatLngBounds(bounds, (36 * density).toInt()))
        }
    }

    private fun endFeature(p: GpsPoint, color: Int): Feature =
        Feature.fromGeometry(Point.fromLngLat(p.longitude, p.latitude)).apply { addStringProperty("color", colorHex(color)) }

    private companion object {
        const val SRC_TRACK = "track"
        const val SRC_SEGMENT = "segment"
        const val SRC_ENDS = "ends"
        const val SRC_HIGHLIGHT = "highlight"
        val WHITE = android.graphics.Color.WHITE

        /** OpenStreetMap's standard tiles; requested only when the user turned the map background on. */
        const val OSM_TILES = "https://tile.openstreetmap.org/{z}/{x}/{y}.png"

        fun colorHex(argb: Int) = "#%06X".format(argb and 0xFFFFFF)

        fun styleJson(tiles: Boolean, background: Int): String {
            val bg = """{"id":"background","type":"background","paint":{"background-color":"${colorHex(background)}"}}"""
            return if (tiles) {
                """{"version":8,"sources":{"osm":{"type":"raster","tiles":["$OSM_TILES"],"tileSize":256,"maxzoom":19,""" +
                    """"attribution":"© OpenStreetMap contributors"}},"layers":[$bg,{"id":"osm","type":"raster","source":"osm"}]}"""
            } else {
                """{"version":8,"sources":{},"layers":[$bg]}"""
            }
        }
    }
}
