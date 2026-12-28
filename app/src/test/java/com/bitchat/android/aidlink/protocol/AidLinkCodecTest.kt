package com.bitchat.android.aidlink.protocol

import com.bitchat.android.aidlink.data.repository.ConflictResolution
import com.bitchat.android.aidlink.domain.model.ExchangeStatus
import com.bitchat.android.aidlink.domain.model.ItemCategory
import com.bitchat.android.aidlink.domain.model.ItemStatus
import com.bitchat.android.aidlink.domain.model.ItemType
import com.bitchat.android.aidlink.domain.model.UnitType
import com.bitchat.android.aidlink.domain.model.Urgency
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class AidLinkCodecTest {

    private val campA = "a1b2c3d4e5f60708"
    private val campB = "1122334455667788"
    private val exchangeId = "deadbeefcafebabe"

    @Test
    fun inventoryUpdate_roundTripsAndFitsUnder200BytesForTypicalRecord() {
        val payload = AidLinkCodec.InventoryUpdatePayload(
            campIdHex = campA,
            campVersion = 42L,
            lat = 10.123456,
            lon = 76.654321,
            lastUpdatedMs = 1_764_000_000_000L, // exact seconds boundary
            campName = "Camp Alpha",
            items = listOf(
                AidLinkCodec.EncodedItem(
                    itemId = 1,
                    type = ItemType.SHORTAGE,
                    urgency = Urgency.CRITICAL,
                    status = ItemStatus.OPEN,
                    category = ItemCategory.WATER,
                    quantity = 120L,
                    unit = UnitType.LITRE,
                    itemName = "Drinking Water",
                    itemVersion = 0xFFFF_FFFEL, // uint32 high value
                    expiresAtMs = 1_764_086_400_000L
                ),
                AidLinkCodec.EncodedItem(
                    itemId = 2,
                    type = ItemType.SURPLUS,
                    urgency = Urgency.LOW,
                    status = ItemStatus.OPEN,
                    category = ItemCategory.BLANKET,
                    quantity = 40L,
                    unit = UnitType.PIECE,
                    itemName = "Wool Blankets",
                    itemVersion = 7L,
                    expiresAtMs = null
                )
            )
        )

        val encoded = AidLinkCodec.encodeInventoryUpdate(payload)
        assertNotNull(encoded)
        assertTrue("Typical 2-item record was ${encoded!!.size}B (must be <= 200B)", encoded.size <= 200)

        val decoded = AidLinkCodec.decodeInventoryUpdate(encoded)
        assertNotNull(decoded)
        assertEquals(payload.campIdHex, decoded!!.campIdHex)
        assertEquals(payload.campVersion, decoded.campVersion)
        assertEquals(payload.lat, decoded.lat, 1e-6)
        assertEquals(payload.lon, decoded.lon, 1e-6)
        assertEquals(payload.lastUpdatedMs, decoded.lastUpdatedMs)
        assertEquals(payload.campName, decoded.campName)
        assertEquals(2, decoded.items.size)
        assertEquals(0xFFFF_FFFEL, decoded.items[0].itemVersion)
        assertEquals(ItemStatus.OPEN, decoded.items[0].status)
        assertEquals(null, decoded.items[1].expiresAtMs)
    }

    @Test
    fun malayalamAndHindiNames_roundTripWithinByteLimits() {
        val payload = AidLinkCodec.InventoryUpdatePayload(
            campIdHex = campA,
            campVersion = 1L,
            lat = 9.9312,
            lon = 76.2673,
            lastUpdatedMs = 1_700_000_000_000L,
            campName = "राहत शिविर", // 28 UTF-8 bytes <= 32
            items = listOf(
                AidLinkCodec.EncodedItem(
                    itemId = 10,
                    type = ItemType.SHORTAGE,
                    urgency = Urgency.HIGH,
                    status = ItemStatus.OPEN,
                    category = ItemCategory.WATER,
                    quantity = 50L,
                    unit = UnitType.BOTTLE,
                    itemName = "വെള്ളം", // 18 UTF-8 bytes <= 24
                    itemVersion = 1L,
                    expiresAtMs = null
                )
            )
        )

        val encoded = AidLinkCodec.encodeInventoryUpdate(payload)
        assertNotNull(encoded)
        val decoded = AidLinkCodec.decodeInventoryUpdate(encoded!!)
        assertEquals("राहत शिविर", decoded?.campName)
        assertEquals("വെള്ളം", decoded?.items?.firstOrNull()?.itemName)
    }

    @Test
    fun tombstoneAndExchangePayloads_roundTripCleanly() {
        val tombstone = AidLinkCodec.InventoryTombstonePayload(
            campIdHex = campA,
            itemId = 55,
            finalStatus = ItemStatus.RETRACTED,
            itemVersion = 99L,
            timestampMs = 1_764_000_500_000L
        )
        val encTomb = AidLinkCodec.encodeTombstone(tombstone)!!
        assertEquals(20, encTomb.size)
        assertEquals(tombstone, AidLinkCodec.decodeTombstone(encTomb))

        val exchange = AidLinkCodec.ExchangePayload(
            exchangeIdHex = exchangeId,
            fromCampIdHex = campB,
            toCampIdHex = campA,
            category = ItemCategory.MEDICAL,
            quantity = 25L,
            status = ExchangeStatus.ACCEPTED,
            version = 3L,
            timestampMs = 1_764_001_000_000L,
            itemName = "First Aid Kits"
        )
        val encEx = AidLinkCodec.encodeExchange(exchange)!!
        assertTrue(encEx.size <= 100)
        assertEquals(exchange, AidLinkCodec.decodeExchange(encEx))
    }

    @Test
    fun unknownTlvExtensions_arePreservedAndSkippedSafely() {
        val tlv = AidLinkCodec.TlvExtension(tag = 0x7F, value = byteArrayOf(1, 2, 3, 4))
        val payload = AidLinkCodec.InventoryTombstonePayload(
            campIdHex = campA,
            itemId = 1,
            finalStatus = ItemStatus.FULFILLED,
            itemVersion = 2L,
            timestampMs = 1_764_000_000_000L,
            tlvs = listOf(tlv)
        )
        val encoded = AidLinkCodec.encodeTombstone(payload)!!
        val decoded = AidLinkCodec.decodeTombstone(encoded)
        assertNotNull(decoded)
        assertEquals(1, decoded!!.tlvs.size)
        assertEquals(0x7F, decoded.tlvs[0].tag)
    }

    @Test
    fun hardCap500Bytes_rejectsOversizedPayloads() {
        val manyItems = (1..18).map { idx ->
            AidLinkCodec.EncodedItem(
                itemId = idx,
                type = ItemType.SHORTAGE,
                urgency = Urgency.HIGH,
                status = ItemStatus.OPEN,
                category = ItemCategory.FOOD,
                quantity = 10L,
                unit = UnitType.PACKET,
                itemName = "Rice Packet 12345678",
                itemVersion = 1L,
                expiresAtMs = null
            )
        }
        val oversized = AidLinkCodec.InventoryUpdatePayload(
            campIdHex = campA,
            campVersion = 1L,
            lat = 10.0,
            lon = 76.0,
            lastUpdatedMs = 1_764_000_000_000L,
            campName = "Camp Alpha",
            items = manyItems
        )
        assertNull(AidLinkCodec.encodeInventoryUpdate(oversized))
    }

    @Test
    fun truncatedCorruptedAndFuzzedInputs_neverThrowAndReturnNullOnInvalid() {
        val valid = AidLinkCodec.encodeInventoryUpdate(
            AidLinkCodec.InventoryUpdatePayload(
                campIdHex = campA,
                campVersion = 1L,
                lat = 10.0,
                lon = 76.0,
                lastUpdatedMs = 1_764_000_000_000L,
                campName = "Alpha",
                items = listOf(
                    AidLinkCodec.EncodedItem(
                        itemId = 1,
                        type = ItemType.SHORTAGE,
                        urgency = Urgency.HIGH,
                        status = ItemStatus.OPEN,
                        category = ItemCategory.WATER,
                        quantity = 5L,
                        unit = UnitType.BOTTLE,
                        itemName = "Water",
                        itemVersion = 1L,
                        expiresAtMs = null
                    )
                )
            )
        )!!

        // Every truncated prefix must return null without throwing
        for (len in 0 until valid.size) {
            assertNull("Prefix len $len should fail", AidLinkCodec.decodeInventoryUpdate(valid.copyOf(len)))
        }

        // Unknown payload version
        val badVer = valid.copyOf().apply { this[0] = 99 }
        assertNull(AidLinkCodec.decodeInventoryUpdate(badVer))

        // Fuzz 250 random buffers across all decoders
        val rng = Random(12345)
        repeat(250) {
            val size = rng.nextInt(0, 600)
            val noise = rng.nextBytes(size)
            AidLinkCodec.decodeInventoryUpdate(noise)
            AidLinkCodec.decodeTombstone(noise)
            AidLinkCodec.decodeExchange(noise)
        }
    }

    @Test
    fun timestampPrecision_decodedRecordMatchesLocalInConflictResolution() {
        val localMs = 1_764_000_000_987L // has 987ms sub-second fraction
        val wireSecMs = AidLinkCodec.epochSecondsToMs(AidLinkCodec.msToEpochSeconds(localMs))
        // Comparing local (with sub-second ms) and wire-decoded (seconds precision) must be equal (not newer)
        assertFalse(
            ConflictResolution.isIncomingNewer(
                incomingVersion = 1L, incomingTimestamp = localMs, incomingCampId = campA,
                existingVersion = 1L, existingTimestamp = wireSecMs, existingCampId = campA
            )
        )
        assertFalse(
            ConflictResolution.isIncomingNewer(
                incomingVersion = 1L, incomingTimestamp = wireSecMs, incomingCampId = campA,
                existingVersion = 1L, existingTimestamp = localMs, existingCampId = campA
            )
        )
    }

    @Test
    fun strictValidation_rejectsInvalidUtf8ZeroVersionZeroQuantityBadCoordsAndUnknownEnums() {
        val base = AidLinkCodec.InventoryUpdatePayload(
            campIdHex = campA,
            campVersion = 1L,
            lat = 10.0,
            lon = 76.0,
            lastUpdatedMs = 1_764_000_000_000L,
            campName = "Alpha",
            items = listOf(
                AidLinkCodec.EncodedItem(
                    itemId = 1,
                    type = ItemType.SHORTAGE,
                    urgency = Urgency.HIGH,
                    status = ItemStatus.OPEN,
                    category = ItemCategory.WATER,
                    quantity = 5L,
                    unit = UnitType.BOTTLE,
                    itemName = "Water",
                    itemVersion = 1L,
                    expiresAtMs = null
                )
            )
        )
        // Zero version / zero quantity / out-of-range lat
        assertNull(AidLinkCodec.encodeInventoryUpdate(base.copy(campVersion = 0L)))
        assertNull(AidLinkCodec.encodeInventoryUpdate(base.copy(lat = 95.0)))
        assertNull(AidLinkCodec.encodeInventoryUpdate(base.copy(items = listOf(base.items[0].copy(quantity = 0L)))))

        val valid = AidLinkCodec.encodeInventoryUpdate(base)!!
        // Invalid UTF-8 in campName (0xFF is invalid UTF-8)
        val badUtf8 = valid.copyOf().apply { this[26] = 0xFF.toByte() }
        assertNull(AidLinkCodec.decodeInventoryUpdate(badUtf8))

        // Unknown category ordinal (0xFE)
        val badCat = valid.copyOf().apply { this[35] = 0xFE.toByte() }
        assertNull(AidLinkCodec.decodeInventoryUpdate(badCat))
    }

    @Test
    fun trailingGarbageAndOversizedTlvs_areRejected() {
        val tomb = AidLinkCodec.InventoryTombstonePayload(
            campIdHex = campA,
            itemId = 1,
            finalStatus = ItemStatus.RETRACTED,
            itemVersion = 1L,
            timestampMs = 1_764_000_000_000L
        )
        val valid = AidLinkCodec.encodeTombstone(tomb)!!
        // Append 1 trailing garbage byte (too short for TLV header) -> must reject
        assertNull(AidLinkCodec.decodeTombstone(valid + byteArrayOf(0x01)))

        // TLV pushing total over 400 B cap -> encode returns null
        val hugeTlvs = listOf(
            AidLinkCodec.TlvExtension(0x10, ByteArray(200)),
            AidLinkCodec.TlvExtension(0x11, ByteArray(200))
        )
        assertNull(AidLinkCodec.encodeTombstone(tomb.copy(tlvs = hugeTlvs)))
    }

    @Test
    fun goldenVectors_matchByteForByteForAllMessageTypes() {
        // Golden vector 1: INVENTORY_TOMBSTONE (20 bytes)
        val tomb = AidLinkCodec.InventoryTombstonePayload(
            campIdHex = "a1b2c3d4e5f60708",
            itemId = 0x002A,
            finalStatus = ItemStatus.RETRACTED, // ordinal 3
            itemVersion = 0x00000005L,
            timestampMs = 1_700_000_000_000L // 0x6553F100 sec
        )
        val expectedTombHex = "01" + // format version 1
            "a1b2c3d4e5f60708" + // campId
            "002a" + // itemId
            "03" + // RETRACTED
            "00000005" + // itemVersion
            "6553f100" // timestampSec
        val encodedTomb = AidLinkCodec.encodeTombstone(tomb)!!
        assertEquals(expectedTombHex, encodedTomb.joinToString("") { "%02x".format(it) })
        assertEquals(tomb, AidLinkCodec.decodeTombstone(encodedTomb))

        // Golden vector 2: EXCHANGE_PROPOSAL / EXCHANGE_ACK
        val ex = AidLinkCodec.ExchangePayload(
            exchangeIdHex = "1122334455667788",
            fromCampIdHex = "a1b2c3d4e5f60708",
            toCampIdHex = "8877665544332211",
            category = ItemCategory.WATER, // ordinal 0
            quantity = 50L, // 0x00000032
            status = ExchangeStatus.SUGGESTED, // ordinal 0
            version = 1L,
            timestampMs = 1_700_000_000_000L, // 0x6553F100
            itemName = "Water" // 5 bytes: 5761746572
        )
        val expectedExHex = "01" +
            "1122334455667788" +
            "a1b2c3d4e5f60708" +
            "8877665544332211" +
            "00" + // WATER
            "00000032" + // 50
            "00" + // SUGGESTED
            "00000001" + // version 1
            "6553f100" + // timestampSec
            "05" + // len("Water")
            "5761746572"
        val encodedEx = AidLinkCodec.encodeExchange(ex)!!
        assertEquals(expectedExHex, encodedEx.joinToString("") { "%02x".format(it) })
        assertEquals(ex, AidLinkCodec.decodeExchange(encodedEx))
    }
}
