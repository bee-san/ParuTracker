package app.parutracker.core.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import app.parutracker.core.model.ActivityType
import app.parutracker.core.model.Coordinate
import app.parutracker.core.model.Freshness
import app.parutracker.core.model.MemberLocation
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circleOpacity
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth
import org.maplibre.android.style.layers.PropertyFactory.fillColor
import org.maplibre.android.style.layers.PropertyFactory.fillOpacity
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineDasharray
import org.maplibre.android.style.layers.PropertyFactory.lineOpacity
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.layers.PropertyFactory.textAllowOverlap
import org.maplibre.android.style.layers.PropertyFactory.textColor
import org.maplibre.android.style.layers.PropertyFactory.textField
import org.maplibre.android.style.layers.PropertyFactory.textIgnorePlacement
import org.maplibre.android.style.layers.PropertyFactory.textSize
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import java.util.Locale
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

data class MapPathSegment(
    val id: String,
    val coordinates: List<Coordinate>,
    val activity: ActivityType,
    val confidence: Float,
)

data class MapContent(
    val styleUrl: String,
    val members: List<MemberLocation>,
    val paths: List<MapPathSegment> = emptyList(),
    val selectedMemberId: String? = null,
)

object MapStyles {
    const val DEMO = "https://demotiles.maplibre.org/style.json"
}

@Composable
fun MapLibreViewport(
    content: MapContent,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestContent by rememberUpdatedState(content)
    val mapView = remember {
        MapLibre.getInstance(context)
        MapView(context).also { it.onCreate(null) }
    }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var focusedMemberId by remember { mutableStateOf<String?>(null) }

    AndroidView(
        factory = {
            mapView.apply {
                getMapAsync { readyMap ->
                    map = readyMap
                    applyContent(readyMap, latestContent)
                    focusMember(readyMap, latestContent)
                    focusedMemberId = focusKey(latestContent)
                }
            }
        },
        modifier = modifier,
        update = {
            map?.let { readyMap ->
                applyContent(readyMap, content)
                val nextFocus = focusKey(content)
                if (nextFocus != focusedMemberId) {
                    focusMember(readyMap, content)
                    focusedMemberId = nextFocus
                }
            }
        },
    )

    DisposableEffect(mapView, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                Lifecycle.Event.ON_DESTROY -> mapView.onDestroy()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            mapView.onStart()
        }
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            mapView.onResume()
        }
        onDispose {
            if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                mapView.onPause()
            }
            if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                mapView.onStop()
            }
            lifecycleOwner.lifecycle.removeObserver(observer)
            mapView.onDestroy()
        }
    }
}

private fun applyContent(map: MapLibreMap, content: MapContent) {
    val loadedStyle = map.style
    if (loadedStyle?.uri != content.styleUrl) {
        map.setStyle(Style.Builder().fromUri(content.styleUrl)) { style ->
            updateStyle(style, content)
            focusMember(map, content)
        }
    } else {
        updateStyle(loadedStyle, content)
    }
}

private fun updateStyle(style: Style, content: MapContent) {
    ensureLayers(style)
    style.source(MEMBER_SOURCE).setGeoJson(memberFeatures(content))
    style.source(ACCURACY_SOURCE).setGeoJson(accuracyFeatures(content))
    style.source(PATH_SOURCE).setGeoJson(pathFeatures(content, lowConfidence = false))
    style.source(UNCERTAIN_PATH_SOURCE).setGeoJson(pathFeatures(content, lowConfidence = true))
}

private fun ensureLayers(style: Style) {
    if (style.getSource(MEMBER_SOURCE) == null) {
        style.addSource(
            GeoJsonSource(
                MEMBER_SOURCE,
                emptyFeatures(),
                GeoJsonOptions()
                    .withCluster(true)
                    .withClusterRadius(44)
                    .withClusterMaxZoom(13)
                    .withClusterMinPoints(2),
            ),
        )
    }
    if (style.getSource(ACCURACY_SOURCE) == null) {
        style.addSource(GeoJsonSource(ACCURACY_SOURCE, emptyFeatures()))
    }
    if (style.getSource(PATH_SOURCE) == null) {
        style.addSource(GeoJsonSource(PATH_SOURCE, emptyFeatures()))
    }
    if (style.getSource(UNCERTAIN_PATH_SOURCE) == null) {
        style.addSource(GeoJsonSource(UNCERTAIN_PATH_SOURCE, emptyFeatures()))
    }

    if (style.getLayer(ACCURACY_LAYER) == null) {
        style.addLayer(
            FillLayer(ACCURACY_LAYER, ACCURACY_SOURCE).withProperties(
                fillColor(Expression.get(PROPERTY_COLOR)),
                fillOpacity(0.13f),
            ),
        )
    }
    if (style.getLayer(PATH_LAYER) == null) {
        style.addLayer(
            LineLayer(PATH_LAYER, PATH_SOURCE).withProperties(
                lineColor(Expression.get(PROPERTY_COLOR)),
                lineWidth(5f),
                lineOpacity(0.88f),
            ),
        )
    }
    if (style.getLayer(UNCERTAIN_PATH_LAYER) == null) {
        style.addLayer(
            LineLayer(UNCERTAIN_PATH_LAYER, UNCERTAIN_PATH_SOURCE).withProperties(
                lineColor(Expression.get(PROPERTY_COLOR)),
                lineWidth(4f),
                lineOpacity(0.72f),
                lineDasharray(arrayOf(1.5f, 1.5f)),
            ),
        )
    }
    if (style.getLayer(CLUSTER_LAYER) == null) {
        style.addLayer(
            CircleLayer(CLUSTER_LAYER, MEMBER_SOURCE)
                .withFilter(Expression.has("point_count"))
                .withProperties(
                    circleColor(COLOR_CLUSTER),
                    circleRadius(19f),
                    circleStrokeColor(COLOR_SURFACE),
                    circleStrokeWidth(2f),
                ),
        )
    }
    if (style.getLayer(MEMBER_LAYER) == null) {
        style.addLayer(
            CircleLayer(MEMBER_LAYER, MEMBER_SOURCE)
                .withFilter(Expression.not(Expression.has("point_count")))
                .withProperties(
                    circleColor(Expression.get(PROPERTY_COLOR)),
                    circleRadius(
                        Expression.switchCase(
                            Expression.get(PROPERTY_SELECTED),
                            Expression.literal(16),
                            Expression.literal(13),
                        ),
                    ),
                    circleStrokeColor(COLOR_SURFACE),
                    circleStrokeWidth(
                        Expression.switchCase(
                            Expression.get(PROPERTY_SELECTED),
                            Expression.literal(4),
                            Expression.literal(2),
                        ),
                    ),
                ),
        )
    }
    if (style.getLayer(MEMBER_TEXT_LAYER) == null) {
        style.addLayer(
            SymbolLayer(MEMBER_TEXT_LAYER, MEMBER_SOURCE)
                .withFilter(Expression.not(Expression.has("point_count")))
                .withProperties(
                    textField(Expression.get(PROPERTY_INITIALS)),
                    textSize(12f),
                    textColor(COLOR_SURFACE),
                    textAllowOverlap(true),
                    textIgnorePlacement(true),
                ),
        )
    }
    if (style.getLayer(CLUSTER_TEXT_LAYER) == null) {
        style.addLayer(
            SymbolLayer(CLUSTER_TEXT_LAYER, MEMBER_SOURCE)
                .withFilter(Expression.has("point_count"))
                .withProperties(
                    textField(Expression.toString(Expression.get("point_count"))),
                    textSize(12f),
                    textColor(COLOR_SURFACE),
                    textAllowOverlap(true),
                    textIgnorePlacement(true),
                ),
        )
    }
}

private fun Style.source(id: String): GeoJsonSource =
    requireNotNull(getSourceAs<GeoJsonSource>(id)) { "Map source $id was not installed" }

internal fun memberFeatures(content: MapContent): FeatureCollection {
    val features = content.members.map { member ->
        Feature.fromGeometry(
            Point.fromLngLat(member.coordinate.longitude, member.coordinate.latitude),
            null,
            member.id,
        ).apply {
            addStringProperty(PROPERTY_MEMBER_ID, member.id)
            addStringProperty(PROPERTY_INITIALS, initials(member.displayName))
            addStringProperty(PROPERTY_COLOR, memberColor(member))
            addBooleanProperty(PROPERTY_SELECTED, member.id == content.selectedMemberId)
        }
    }
    return FeatureCollection.fromFeatures(features)
}

internal fun accuracyFeatures(content: MapContent): FeatureCollection {
    val features = content.members.mapNotNull { member ->
        if (!member.accuracyMetres.isFinite() || member.accuracyMetres <= 0f) {
            return@mapNotNull null
        }
        Feature.fromGeometry(
            accuracyPolygon(member.coordinate, member.accuracyMetres.toDouble()),
            null,
            "accuracy-${member.id}",
        ).apply {
            addStringProperty(PROPERTY_COLOR, memberColor(member))
        }
    }
    return FeatureCollection.fromFeatures(features)
}

internal fun pathFeatures(
    content: MapContent,
    lowConfidence: Boolean,
): FeatureCollection {
    val features = content.paths.mapNotNull { segment ->
        val uncertain = segment.activity == ActivityType.UNKNOWN || segment.confidence < 0.65f
        if (uncertain != lowConfidence || segment.coordinates.size < 2) {
            return@mapNotNull null
        }
        Feature.fromGeometry(
            LineString.fromLngLats(
                segment.coordinates.map { Point.fromLngLat(it.longitude, it.latitude) },
            ),
            null,
            segment.id,
        ).apply {
            addStringProperty(PROPERTY_COLOR, activityColor(segment.activity))
        }
    }
    return FeatureCollection.fromFeatures(features)
}

private fun accuracyPolygon(center: Coordinate, radiusMetres: Double): Polygon {
    val latitude = Math.toRadians(center.latitude)
    val longitude = Math.toRadians(center.longitude)
    val angularDistance = radiusMetres.coerceIn(1.0, 100_000.0) / EARTH_RADIUS_METRES
    val ring = (0..ACCURACY_CIRCLE_STEPS).map { step ->
        val bearing = 2.0 * Math.PI * step / ACCURACY_CIRCLE_STEPS
        val pointLatitude = asin(
            sin(latitude) * cos(angularDistance) +
                cos(latitude) * sin(angularDistance) * cos(bearing),
        )
        val pointLongitude = longitude + atan2(
            sin(bearing) * sin(angularDistance) * cos(latitude),
            cos(angularDistance) - sin(latitude) * sin(pointLatitude),
        )
        Point.fromLngLat(Math.toDegrees(pointLongitude), Math.toDegrees(pointLatitude))
    }
    return Polygon.fromLngLats(listOf(ring))
}

private fun memberColor(member: MemberLocation): String = when (member.freshness) {
    Freshness.STALE -> COLOR_STALE
    Freshness.LOST -> COLOR_LOST
    Freshness.LIVE -> activityColor(member.activity)
}

private fun activityColor(activity: ActivityType): String = when (activity) {
    ActivityType.STATIONARY -> "#167C6C"
    ActivityType.WALKING -> "#0B6E99"
    ActivityType.RUNNING -> "#A33A72"
    ActivityType.CYCLING -> "#5C50A8"
    ActivityType.DRIVING -> "#B45A18"
    ActivityType.UNKNOWN -> COLOR_LOST
}

private fun initials(displayName: String): String {
    val parts = displayName.trim().split(Regex("\\s+")).filter(String::isNotBlank)
    return when {
        parts.isEmpty() -> "?"
        parts.size == 1 -> parts.first().take(2)
        else -> "${parts.first().first()}${parts.last().first()}"
    }.uppercase(Locale.ROOT)
}

private fun emptyFeatures(): FeatureCollection = FeatureCollection.fromFeatures(emptyList())

private fun focusKey(content: MapContent): String? =
    content.selectedMemberId ?: content.members.firstOrNull()?.id

private fun focusMember(map: MapLibreMap, content: MapContent) {
    val member = content.members.firstOrNull { it.id == content.selectedMemberId }
        ?: content.members.firstOrNull()
        ?: return
    map.cameraPosition = CameraPosition.Builder()
        .target(LatLng(member.coordinate.latitude, member.coordinate.longitude))
        .zoom(14.0)
        .build()
}

private const val MEMBER_SOURCE = "parutracker-members"
private const val ACCURACY_SOURCE = "parutracker-accuracy"
private const val PATH_SOURCE = "parutracker-paths"
private const val UNCERTAIN_PATH_SOURCE = "parutracker-paths-uncertain"
private const val ACCURACY_LAYER = "parutracker-accuracy-fill"
private const val PATH_LAYER = "parutracker-path-lines"
private const val UNCERTAIN_PATH_LAYER = "parutracker-path-lines-uncertain"
private const val CLUSTER_LAYER = "parutracker-member-clusters"
private const val MEMBER_LAYER = "parutracker-member-points"
private const val MEMBER_TEXT_LAYER = "parutracker-member-labels"
private const val CLUSTER_TEXT_LAYER = "parutracker-cluster-labels"
private const val PROPERTY_MEMBER_ID = "member_id"
private const val PROPERTY_INITIALS = "initials"
private const val PROPERTY_COLOR = "color"
private const val PROPERTY_SELECTED = "selected"
private const val COLOR_CLUSTER = "#243B53"
private const val COLOR_SURFACE = "#FFFFFF"
private const val COLOR_STALE = "#A45D00"
private const val COLOR_LOST = "#66727A"
private const val EARTH_RADIUS_METRES = 6_371_008.8
private const val ACCURACY_CIRCLE_STEPS = 48
