package com.bitchat.android.aidlink.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationBeaconCodecTest {

    private val sampleId = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08)

    @Test
    fun `round-trip encode and decode preserves all fields`() {
        val nowSec = 1_700_000_000L
        val original = LocationBeaconCodec.LocationBeacon(
            formatVersion = 1,
            senderIdBytes = sampleId,
            latitudeDeg = 12.345678,
            longitudeDeg = -45.678901,
            accuracyMetres = 18,
            sentAtSec = nowSec,
            isPrecise = true
        )
        val encoded = LocationBeaconCodec.encode(original)
        assertEquals(LocationBeaconCodec.PAYLOAD_SIZE, encoded.size)

        val decoded = LocationBeaconCodec.decode(encoded, nowSec = nowSec)
        assertNotNull(decoded)
        decoded!!
        assertEquals(1, decoded.formatVersion)
        assertArrayEquals(sampleId, decoded.senderIdBytes)
        assertEquals(12.345678, decoded.latitudeDeg, 1e-6)
        assertEquals(-45.678901, decoded.longitudeDeg, 1e-6)
        assertEquals(18, decoded.accuracyMetres)
        assertEquals(nowSec, decoded.sentAtSec)
        assertTrue(decoded.isPrecise)
    }

    @Test
    fun `golden vector matches exact big-endian byte layout`() {
        val nowSec = 0x6553F100L // 1700000000
        val beacon = LocationBeaconCodec.LocationBeacon(
            formatVersion = 1,
            senderIdBytes = byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, 0x88.toByte()),
            latitudeDeg = 10.0,   // 10_000_000 = 0x00989680
            longitudeDeg = -20.0, // -20_000_000 = 0xFECECE00 (signed 32-bit: 0xFECED300? wait: -20000000 = -0x1312D00 = 0xFECED300)
            accuracyMetres = 250, // 0x00FA
            sentAtSec = nowSec,
            isPrecise = false
        )
        val bytes = LocationBeaconCodec.encode(beacon)
        assertEquals(24, bytes.size)
        // version
        assertEquals(0x01.toByte(), bytes[0])
        // senderIdBytes
        assertEquals(0x11.toByte(), bytes[1])
        assertEquals(0x88.toByte(), bytes[8])
        // lat = 10_000_000 = 0x00989680
        assertEquals(0x00.toByte(), bytes[9])
        assertEquals(0x98.toByte(), bytes[10])
        assertEquals(0x96.toByte(), bytes[11])
        assertEquals(0x80.toByte(), bytes[12])
        // accuracy = 250 = 0x00FA
        assertEquals(0x00.toByte(), bytes[17])
        assertEquals(0xFA.toByte(), bytes[18])
        // flags = 0 (isPrecise = false)
        assertEquals(0x00.toByte(), bytes[23])

        val decoded = LocationBeaconCodec.decode(bytes, nowSec = nowSec)!!
        assertFalse(decoded.isPrecise)
        assertEquals(10.0, decoded.latitudeDeg, 1e-6)
        assertEquals(-20.0, decoded.longitudeDeg, 1e-6)
        assertEquals(250, decoded.accuracyMetres)
    }

    @Test
    fun `rejects out-of-range latitude and longitude`() {
        val nowSec = 1_700_000_000L
        val badLat = LocationBeaconCodec.encode(
            LocationBeaconCodec.LocationBeacon(1, sampleId, 91.0, 0.0, 10, nowSec, true)
        )
        assertNull(LocationBeaconCodec.decode(badLat, nowSec = nowSec))

        val badLon = LocationBeaconCodec.encode(
            LocationBeaconCodec.LocationBeacon(1, sampleId, 0.0, -181.0, 10, nowSec, true)
        )
        assertNull(LocationBeaconCodec.decode(badLon, nowSec = nowSec))
    }

    @Test
    fun `rejects stale timestamp older than 7 days or future timestamp more than 1 day`() {
        val nowSec = 1_700_000_000L
        val tooOld = LocationBeaconCodec.encode(
            LocationBeaconCodec.LocationBeacon(1, sampleId, 1.0, 1.0, 10, nowSec - 8 * 24 * 3600L, true)
        )
        assertNull(LocationBeaconCodec.decode(tooOld, nowSec = nowSec))

        val tooFuture = LocationBeaconCodec.encode(
            LocationBeaconCodec.LocationBeacon(1, sampleId, 1.0, 1.0, 10, nowSec + 2 * 24 * 3600L, true)
        )
        assertNull(LocationBeaconCodec.decode(tooFuture, nowSec = nowSec))
    }

    @Test
    fun `rejects truncated payload or wrong version`() {
        val nowSec = 1_700_000_000L
        assertNull(LocationBeaconCodec.decode(ByteArray(10), nowSec = nowSec))

        val valid = LocationBeaconCodec.encode(
            LocationBeaconCodec.LocationBeacon(1, sampleId, 1.0, 1.0, 10, nowSec, true)
        )
        valid[0] = 99 // wrong version
        assertNull(LocationBeaconCodec.decode(valid, nowSec = nowSec))
    }
}
