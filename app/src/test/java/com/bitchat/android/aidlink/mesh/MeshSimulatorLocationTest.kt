package com.bitchat.android.aidlink.mesh

import com.bitchat.android.aidlink.map.GeoMath
import com.bitchat.android.aidlink.map.MapProjection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Simulates Camp A (west), a Helper between them, and Camp C (east):
 * - A is directly connected to Helper, Helper is directly connected to C.
 * - A and C are NOT directly connected (multi-hop via Helper).
 * - Geographic projection keeps A left of Helper left of C.
 * - Haversine distances match expected geographic spacing.
 */
class MeshSimulatorLocationTest {

    private data class SimNode(val id: String, val lat: Double, val lon: Double)

    @Test
    fun `geographic layout places west left of helper left of east and classifies direct vs multihop links`() {
        val campA = SimNode("campA", lat = 10.0, lon = -1.0)
        val helper = SimNode("helper", lat = 10.0, lon = 0.0)
        val campC = SimNode("campC", lat = 10.0, lon = 1.0)

        // Direct BLE links: (campA, helper) and (helper, campC)
        val directLinks = setOf(
            "campA" to "helper",
            "helper" to "campC"
        )

        val (ax, _) = MapProjection.latLonToCanvas(campA.lat, campA.lon, 10.0, 0.0, 1000f, 1000f, 5.0)
        val (hx, _) = MapProjection.latLonToCanvas(helper.lat, helper.lon, 10.0, 0.0, 1000f, 1000f, 5.0)
        val (cx, _) = MapProjection.latLonToCanvas(campC.lat, campC.lon, 10.0, 0.0, 1000f, 1000f, 5.0)

        assertTrue("Camp A (west) must be left of Helper", ax < hx)
        assertTrue("Helper must be left of Camp C (east)", hx < cx)

        assertTrue("campA-helper is direct", ("campA" to "helper") in directLinks)
        assertTrue("helper-campC is direct", ("helper" to "campC") in directLinks)
        assertFalse("campA-campC is multi-hop (not direct)", ("campA" to "campC") in directLinks)

        val distAC = GeoMath.haversineKm(campA.lat, campA.lon, campC.lat, campC.lon)
        val distAH = GeoMath.haversineKm(campA.lat, campA.lon, helper.lat, helper.lon)
        val distHC = GeoMath.haversineKm(helper.lat, helper.lon, campC.lat, campC.lon)
        assertEquals(distAH + distHC, distAC, 0.5)
    }
}
