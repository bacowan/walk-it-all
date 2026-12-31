package dev.walkitall.app

import android.annotation.SuppressLint
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.walkitall.core.Bounds
import dev.walkitall.core.Fix
import dev.walkitall.core.LatLon
import dev.walkitall.core.Region
import dev.walkitall.core.Way
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression.exponential
import org.maplibre.android.style.expressions.Expression.interpolate
import org.maplibre.android.style.expressions.Expression.stop
import org.maplibre.android.style.expressions.Expression.zoom
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.fillColor
import org.maplibre.android.style.layers.PropertyFactory.fillOpacity
import org.maplibre.android.style.layers.PropertyFactory.lineCap
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineDasharray
import org.maplibre.android.style.layers.PropertyFactory.lineJoin
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Geometry
import org.maplibre.geojson.LineString
import org.maplibre.geojson.MultiLineString
import org.maplibre.geojson.MultiPoint
import org.maplibre.geojson.Point

private const val STYLE = "https://tiles.openfreemap.org/styles/positron"
const val WALKED_COLOR = "#E8590C"
private const val ROAD_COLOR = "#A3A3A3"
private const val AREA_COLOR = "#1C5D99"

/** The map with, from the bottom up: grey roads, walked stretches, area outline, and the current walk. */
@SuppressLint("MissingPermission")
@Composable
fun WalkMap(
    roads: List<Way>,
    walked: List<List<LatLon>>,
    live: List<Fix>,
    area: Region?,
    draft: List<LatLon>,
    showLocation: Boolean,
    recenter: Int,
    onView: (Bounds, Double) -> Unit,
    onTap: (LatLon) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = remember {
        MapLibre.getInstance(context)
        MapView(context).apply { onCreate(null) }
    }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    val currentOnView by rememberUpdatedState(onView)
    val currentOnTap by rememberUpdatedState(onTap)

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> view.onStart()
                Lifecycle.Event.ON_RESUME -> view.onResume()
                Lifecycle.Event.ON_PAUSE -> view.onPause()
                Lifecycle.Event.ON_STOP -> view.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            view.onPause(); view.onStop(); view.onDestroy()
        }
    }

    AndroidView({ view }, modifier)

    LaunchedEffect(view) {
        view.getMapAsync { m ->
            m.uiSettings.isRotateGesturesEnabled = false
            m.uiSettings.isTiltGesturesEnabled = false
            // MapCredit shows the credit instead, where the controls can't cover it.
            m.uiSettings.isAttributionEnabled = false
            m.uiSettings.isLogoEnabled = false
            fun report() {
                val b = m.projection.visibleRegion.latLngBounds
                currentOnView(Bounds(b.latitudeSouth, b.longitudeWest, b.latitudeNorth, b.longitudeEast), m.cameraPosition.zoom)
            }
            m.addOnCameraIdleListener(::report)
            m.addOnMapClickListener { currentOnTap(LatLon(it.latitude, it.longitude)); true }
            m.setStyle(STYLE) { s ->
                addLayers(s)
                map = m
                style = s
                report()
            }
        }
    }

    LaunchedEffect(style, roads) {
        style?.set("roads") { MultiLineString.fromLngLats(roads.map { w -> List(w.size) { Point.fromLngLat(w.lon[it], w.lat[it]) } }) }
    }
    LaunchedEffect(style, walked) { style?.set("walked") { lines(walked) } }
    LaunchedEffect(style, live) { style?.set("live") { lines(listOf(live.map { LatLon(it.lat, it.lon) }).filter { it.size > 1 }) } }
    LaunchedEffect(style, area) { style?.set("area") { polygon(area?.rings.orEmpty()) } }
    LaunchedEffect(style, draft) {
        style?.set("draft") { polygon(if (draft.size > 1) listOf(draft) else emptyList()) }
        style?.set("corners") { MultiPoint.fromLngLats(draft.map(::point)) }
    }

    LaunchedEffect(map, area) {
        val b = area?.bounds ?: return@LaunchedEffect
        map?.locationComponent?.run { if (isLocationComponentActivated) cameraMode = CameraMode.NONE }
        map?.animateCamera(CameraUpdateFactory.newLatLngBounds(LatLngBounds.from(b.maxLat, b.maxLon, b.minLat, b.minLon), 80))
    }
    LaunchedEffect(style, showLocation, recenter) {
        val m = map ?: return@LaunchedEffect
        val s = style ?: return@LaunchedEffect
        if (!showLocation) return@LaunchedEffect
        m.locationComponent.apply {
            if (!isLocationComponentActivated) activateLocationComponent(LocationComponentActivationOptions.builder(context, s).build())
            isLocationComponentEnabled = true
            // Moving the map by hand ends the following; the button starts it again.
            if (area == null || recenter > 0) setCameraMode(CameraMode.TRACKING, 750, 15.5, null, null, null)
        }
    }
}

private fun addLayers(s: Style) {
    for (id in listOf("roads", "walked", "live", "area", "draft", "corners")) s.addSource(GeoJsonSource(id))
    fun line(id: String, source: String, color: String, scale: Float) = LineLayer(id, source).withProperties(
        lineColor(color), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND),
        lineWidth(interpolate(exponential(1.5f), zoom(), stop(10, 0.8f * scale), stop(14, 2f * scale), stop(18, 8f * scale))),
    )
    // The style's labels come last, so going under the first keeps every name and road number readable.
    val firstLabel = s.layers.firstOrNull { it is SymbolLayer }?.id
    fun add(layer: Layer) = if (firstLabel == null) s.addLayer(layer) else s.addLayerBelow(layer, firstLabel)

    add(FillLayer("area-fill", "area").withProperties(fillColor(AREA_COLOR), fillOpacity(0.06f)))
    add(FillLayer("draft-fill", "draft").withProperties(fillColor(AREA_COLOR), fillOpacity(0.12f)))
    add(line("roads-line", "roads", ROAD_COLOR, 1f))
    add(line("walked-line", "walked", WALKED_COLOR, 1.5f))
    add(LineLayer("area-line", "area").withProperties(lineColor(AREA_COLOR), lineWidth(2.5f)))
    add(LineLayer("draft-line", "draft").withProperties(lineColor(AREA_COLOR), lineWidth(2.5f), lineDasharray(arrayOf(2f, 1.5f))))
    add(LineLayer("live-line", "live").withProperties(lineColor(AREA_COLOR), lineWidth(4f), lineDasharray(arrayOf(1f, 1f))))
    // The corners being drawn stay on top: they are what the user is working on.
    s.addLayer(CircleLayer("corners-dots", "corners").withProperties(circleColor(AREA_COLOR), circleRadius(5f)))
}

private suspend fun Style.set(source: String, build: () -> Geometry) {
    val g = withContext(Dispatchers.Default) { build() }
    getSourceAs<GeoJsonSource>(source)?.setGeoJson(g)
}

private fun point(p: LatLon) = Point.fromLngLat(p.lon, p.lat)

private fun lines(l: List<List<LatLon>>) = MultiLineString.fromLngLats(l.map { it.map(::point) })

/** Rings in one polygon fill by the even-odd rule only roughly, so each is its own outer or hole by nesting. */
private fun polygon(rings: List<List<LatLon>>): Geometry {
    val regions = rings.filter { it.size >= 3 }.map { it to Region(listOf(it)) }
    if (regions.isEmpty()) return lines(rings)
    val (holes, outers) = regions.partition { (r, self) ->
        regions.count { (_, other) -> other !== self && other.contains(r[0].lat, r[0].lon) } % 2 == 1
    }
    fun closed(r: List<LatLon>) = (r + r.first()).map(::point)
    return org.maplibre.geojson.MultiPolygon.fromLngLats(
        outers.map { (r, self) -> listOf(closed(r)) + holes.filter { (h, _) -> self.contains(h[0].lat, h[0].lon) }.map { closed(it.first) } },
    )
}
