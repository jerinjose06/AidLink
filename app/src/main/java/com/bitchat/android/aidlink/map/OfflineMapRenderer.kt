package com.bitchat.android.aidlink.map

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

enum class MapMarkerKind {
    SHORTAGE_CRITICAL,
    SHORTAGE,
    SURPLUS,
    STALE,
    SELECTED_PIN
}

data class MapMarker(
    val id: String,
    val title: String,
    val subtitle: String,
    val lat: Double,
    val lon: Double,
    val kind: MapMarkerKind
)

data class MapExchangeOverlay(
    val id: String,
    val fromLat: Double,
    val fromLon: Double,
    val toLat: Double,
    val toLon: Double,
    val label: String
)

data class MapViewport(
    val centerLat: Double,
    val centerLon: Double,
    val zoomLevel: Double = 13.0
)

data class TileArchiveStatus(
    val loaded: Boolean,
    val fileName: String? = null,
    val tileSourceName: String? = null
)

/**
 * Abstraction over the offline map implementation so UI screens never depend
 * directly on osmdroid or any specific map SDK.
 */
interface OfflineMapRenderer {
    fun getArchiveStatus(): TileArchiveStatus
    fun loadArchiveFromUri(uri: Uri): TileArchiveStatus

    @Composable
    fun RenderMap(
        viewport: MapViewport,
        markers: List<MapMarker>,
        exchanges: List<MapExchangeOverlay>,
        pinSelectionMode: Boolean,
        selectedPin: Pair<Double, Double>?,
        onPinMoved: (lat: Double, lon: Double) -> Unit,
        onMarkerClick: (MapMarker) -> Unit,
        modifier: Modifier
    )
}

/**
 * Pure Kotlin geographic & coordinate-grid projection math shared by the fallback
 * grid renderer and the MatchingEngine.
 */
object GeoMath {
    private const val EARTH_RADIUS_KM = 6371.0

    fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val rLat1 = Math.toRadians(lat1)
        val rLat2 = Math.toRadians(lat2)

        val a = sin(dLat / 2).pow(2) +
            cos(rLat1) * cos(rLat2) * sin(dLon / 2).pow(2)
        val c = 2.0 * asin(sqrt(a.coerceIn(0.0, 1.0)))
        return EARTH_RADIUS_KM * c
    }
}

object MapProjection {
    /**
     * Converts (lat, lon) into canvas pixel coordinates (x, y) around [centerLat], [centerLon]
     * for a given [spanDeg] (degrees visible across the shorter canvas dimension).
     */
    fun latLonToCanvas(
        lat: Double,
        lon: Double,
        centerLat: Double,
        centerLon: Double,
        widthPx: Float,
        heightPx: Float,
        spanDeg: Double
    ): Pair<Float, Float> {
        val minDim = minOf(widthPx, heightPx).coerceAtLeast(1f)
        val pxPerDeg = minDim / spanDeg.coerceAtLeast(1e-6)
        val cosLat = cos(Math.toRadians(centerLat)).coerceAtLeast(0.1)
        val x = (widthPx / 2f) + ((lon - centerLon) * cosLat * pxPerDeg).toFloat()
        val y = (heightPx / 2f) - ((lat - centerLat) * pxPerDeg).toFloat()
        return x to y
    }

    /**
     * Inverse of [latLonToCanvas]: maps canvas pixel coordinates back to (lat, lon).
     */
    fun canvasToLatLon(
        x: Float,
        y: Float,
        centerLat: Double,
        centerLon: Double,
        widthPx: Float,
        heightPx: Float,
        spanDeg: Double
    ): Pair<Double, Double> {
        val minDim = minOf(widthPx, heightPx).coerceAtLeast(1f)
        val pxPerDeg = minDim / spanDeg.coerceAtLeast(1e-6)
        val cosLat = cos(Math.toRadians(centerLat)).coerceAtLeast(0.1)
        val lat = (centerLat - (y - heightPx / 2f) / pxPerDeg).coerceIn(-85.0, 85.0)
        val lon = (centerLon + (x - widthPx / 2f) / (pxPerDeg * cosLat)).coerceIn(-180.0, 180.0)
        return lat to lon
    }

    /**
     * Approximate visible degree span for a web-mercator zoom level.
     */
    fun spanDegreesForZoom(zoomLevel: Double): Double {
        return (360.0 / 2.0.pow(zoomLevel.coerceIn(2.0, 19.0))) * 2.0
    }
}
