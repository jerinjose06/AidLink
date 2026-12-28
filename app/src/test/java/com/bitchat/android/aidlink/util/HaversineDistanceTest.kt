package com.bitchat.android.aidlink.util

import com.bitchat.android.aidlink.map.GeoMath
import com.bitchat.android.aidlink.map.MapProjection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HaversineDistanceTest {

    @Test
    fun `one degree of latitude is approximately 111195 metres`() {
        val km = GeoMath.haversineKm(0.0, 0.0, 1.0, 0.0)
        val metres = km * 1000.0
        // Earth radius 6371 km -> 1 deg = 111,194.9 m
        assertEquals(111_195.0, metres, 111_195.0 * 0.01)
    }

    @Test
    fun `same coordinates return zero distance`() {
        val km = GeoMath.haversineKm(10.5, 76.2, 10.5, 76.2)
        assertEquals(0.0, km, 1e-9)
    }

    @Test
    fun `antimeridian crossing calculates short path across 180 degrees`() {
        val km = GeoMath.haversineKm(0.0, 179.0, 0.0, -179.0)
        // 2 degrees along equator ≈ 222.39 km
        assertEquals(222.39, km, 2.5)
    }

    @Test
    fun `geographic projection places west camp left of east camp`() {
        val (ax, _) = MapProjection.latLonToCanvas(
            lat = 10.0, lon = -1.0,
            centerLat = 10.0, centerLon = 0.0,
            widthPx = 1000f, heightPx = 1000f, spanDeg = 5.0
        )
        val (cx, _) = MapProjection.latLonToCanvas(
            lat = 10.0, lon = 1.0,
            centerLat = 10.0, centerLon = 0.0,
            widthPx = 1000f, heightPx = 1000f, spanDeg = 5.0
        )
        assertTrue("West (lon -1) must have smaller X than East (lon +1)", ax < cx)
    }
}
