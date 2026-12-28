package com.bitchat.android.aidlink.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GridProjectionTest {

    @Test
    fun haversineReturnsZeroForSamePointAndAccurateKnownDistance() {
        assertEquals(0.0, GeoMath.haversineKm(10.0, 76.0, 10.0, 76.0), 1e-6)

        // ~111.19 km per degree of latitude
        val oneDegLatKm = GeoMath.haversineKm(10.0, 76.0, 11.0, 76.0)
        assertTrue(oneDegLatKm in 110.5..111.8)
    }

    @Test
    fun gridProjectionRoundTripsCoordinatesAccurately() {
        val centerLat = 10.0
        val centerLon = 76.2
        val targetLat = 10.045
        val targetLon = 76.265
        val span = MapProjection.spanDegreesForZoom(13.0)

        val (x, y) = MapProjection.latLonToCanvas(
            lat = targetLat,
            lon = targetLon,
            centerLat = centerLat,
            centerLon = centerLon,
            widthPx = 1000f,
            heightPx = 800f,
            spanDeg = span
        )
        val (decodedLat, decodedLon) = MapProjection.canvasToLatLon(
            x = x,
            y = y,
            centerLat = centerLat,
            centerLon = centerLon,
            widthPx = 1000f,
            heightPx = 800f,
            spanDeg = span
        )
        assertEquals(targetLat, decodedLat, 1e-4)
        assertEquals(targetLon, decodedLon, 1e-4)
    }
}
