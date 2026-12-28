package com.bitchat.android.aidlink.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.aidlink.data.local.AidLinkDatabase
import com.bitchat.android.aidlink.data.local.TombstonePurgeScheduler
import com.bitchat.android.aidlink.data.local.repository.RoomCampRepository
import com.bitchat.android.aidlink.data.local.repository.RoomExchangeRepository
import com.bitchat.android.aidlink.data.local.repository.RoomInventoryRepository
import com.bitchat.android.aidlink.data.repository.ConflictResolution
import com.bitchat.android.aidlink.data.repository.InventoryRepository
import com.bitchat.android.aidlink.domain.model.Camp
import com.bitchat.android.aidlink.domain.model.Exchange
import com.bitchat.android.aidlink.domain.model.ExchangeStatus
import com.bitchat.android.aidlink.domain.model.InventoryItem
import com.bitchat.android.aidlink.domain.model.ItemCategory
import com.bitchat.android.aidlink.domain.model.ItemStatus
import com.bitchat.android.aidlink.domain.model.ItemType
import com.bitchat.android.aidlink.domain.model.UnitType
import com.bitchat.android.aidlink.domain.model.Urgency
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Workaround: targetSdk 37 is not supported by Robolectric 4.15, so pin sdk = 35 here
 * rather than applying a global robolectric.properties override.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RoomConflictResolutionTest {

    private lateinit var db: AidLinkDatabase
    private lateinit var campRepo: RoomCampRepository
    private lateinit var inventoryRepo: RoomInventoryRepository
    private lateinit var exchangeRepo: RoomExchangeRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AidLinkDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        campRepo = RoomCampRepository(db.campDao())
        inventoryRepo = RoomInventoryRepository(db.inventoryItemDao(), db.purgedItemMarkerDao())
        exchangeRepo = RoomExchangeRepository(db.exchangeDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun equalVersionAndEqualTimestamp_usesCampIdTiebreakDeterministically() {
        assertTrue(
            ConflictResolution.isIncomingNewer(
                incomingVersion = 2L, incomingTimestamp = 100L, incomingCampId = "campB",
                existingVersion = 2L, existingTimestamp = 100L, existingCampId = "campA"
            )
        )
        assertFalse(
            ConflictResolution.isIncomingNewer(
                incomingVersion = 2L, incomingTimestamp = 100L, incomingCampId = "campA",
                existingVersion = 2L, existingTimestamp = 100L, existingCampId = "campB"
            )
        )
    }

    @Test
    fun higherVersionWithOlderTimestamp_winsOverNewerClock() = runBlocking {
        val v2 = Camp("campA", "Alpha", 10.0, 76.0, lastUpdated = 1_000L, version = 2L)
        val v3OlderClock = Camp("campA", "Alpha v3", 10.1, 76.1, lastUpdated = 500L, version = 3L)

        assertTrue(campRepo.upsertIfNewer(v2))
        assertTrue(campRepo.upsertIfNewer(v3OlderClock))
        assertEquals("Alpha v3", campRepo.getCampOnce("campA")?.name)
        assertEquals(3L, campRepo.getCampOnce("campA")?.version)
    }

    @Test
    fun staleUpdateAfterNewerOne_isIgnored() = runBlocking {
        val v2 = Camp("campA", "Alpha", 10.0, 76.0, lastUpdated = 1_000L, version = 2L)
        val staleV1 = Camp("campA", "Alpha Old", 10.0, 76.0, lastUpdated = 9_999L, version = 1L)

        assertTrue(campRepo.upsertIfNewer(v2))
        assertFalse(campRepo.upsertIfNewer(staleV1))
        assertEquals("Alpha", campRepo.getCampOnce("campA")?.name)
    }

    @Test
    fun concurrentUpsertsOfSameItem_yieldOneConsistentWinner() = runBlocking {
        val base = sampleItem("race-1", version = 1L, lastUpdated = 1_000L)
        val higher = sampleItem("race-1", version = 5L, lastUpdated = 1_000L).copy(quantity = 777)

        val results = listOf(
            async(Dispatchers.Default) { inventoryRepo.upsertIfNewer(base, nowMs = 1_000L) },
            async(Dispatchers.Default) { inventoryRepo.upsertIfNewer(higher, nowMs = 1_000L) }
        ).awaitAll()

        assertTrue(results.any { it })
        val winner = inventoryRepo.getItemOnce("camp-1", "race-1")
        assertEquals(5L, winner?.version)
        assertEquals(777, winner?.quantity)
    }

    @Test
    fun tombstonesStayInDbForGossipAndArePurgedOnlyAfterRetentionWindow() = runBlocking {
        val t0 = 1_000_000L
        val openItem = sampleItem("open-1", version = 1L, lastUpdated = t0)
        val toRetract = sampleItem("ret-1", version = 1L, lastUpdated = t0)
        val toFulfill = sampleItem("ful-1", version = 1L, lastUpdated = t0)

        inventoryRepo.upsertIfNewer(openItem, nowMs = t0)
        inventoryRepo.upsertIfNewer(toRetract, nowMs = t0)
        inventoryRepo.upsertIfNewer(toFulfill, nowMs = t0)

        val retracted = inventoryRepo.retractItem("camp-1", "ret-1", nowMs = t0 + 1_000L)
        val fulfilled = inventoryRepo.fulfillItem("camp-1", "ful-1", nowMs = t0 + 5_000L)

        assertEquals(ItemStatus.RETRACTED, retracted?.status)
        assertEquals(2L, retracted?.version)
        assertEquals(ItemStatus.FULFILLED, fulfilled?.status)
        assertEquals(2L, fulfilled?.version)

        assertEquals(1, inventoryRepo.observeOpenItems().first().size)
        assertEquals(3, inventoryRepo.observeAllItems().first().size)

        val purgedEarly = inventoryRepo.purgeExpiredTombstones(
            nowMs = t0 + InventoryRepository.DEFAULT_TOMBSTONE_RETENTION_MS - 1_000L
        )
        assertEquals(0, purgedEarly)

        val purgedPartial = inventoryRepo.purgeExpiredTombstones(
            nowMs = t0 + InventoryRepository.DEFAULT_TOMBSTONE_RETENTION_MS + 2_000L
        )
        assertEquals(1, purgedPartial)
        assertNull(inventoryRepo.getItemOnce("camp-1", "ret-1"))
        assertNotNull(inventoryRepo.getItemOnce("camp-1", "ful-1"))
        assertNotNull(inventoryRepo.getItemOnce("camp-1", "open-1"))
    }

    @Test
    fun oldOpenRecordFromOfflineCamp_isAcceptedEvenBeyond72Hours() = runBlocking {
        val t0 = 1_000_000L
        val oldOpenItem = sampleItem("offline-open-1", version = 1L, lastUpdated = t0)
        val nowAfter72h = t0 + InventoryRepository.DEFAULT_TOMBSTONE_RETENTION_MS + 86_400_000L

        assertTrue(inventoryRepo.upsertIfNewer(oldOpenItem, nowMs = nowAfter72h))
        assertNotNull(inventoryRepo.getItemOnce("camp-1", "offline-open-1"))
    }

    @Test
    fun staleCopyOfPurgedTombstone_isRejectedByPurgeMarker() = runBlocking {
        val t0 = 1_000_000L
        inventoryRepo.upsertIfNewer(sampleItem("ghost-1", version = 1L, lastUpdated = t0), nowMs = t0)
        inventoryRepo.retractItem("camp-1", "ghost-1", nowMs = t0 + 100L) // finalVersion = 2
        val nowAfterRetention = t0 + InventoryRepository.DEFAULT_TOMBSTONE_RETENTION_MS + 1_000L
        assertEquals(1, inventoryRepo.purgeExpiredTombstones(nowMs = nowAfterRetention))

        // Late gossip packet with version <= finalVersion (2) must be rejected
        val staleCopy = sampleItem("ghost-1", version = 2L, lastUpdated = t0 + 500L)
            .copy(status = ItemStatus.RETRACTED)
        assertFalse(inventoryRepo.upsertIfNewer(staleCopy, nowMs = nowAfterRetention))
        assertNull(inventoryRepo.getItemOnce("camp-1", "ghost-1"))
    }

    @Test
    fun newItemWithHigherVersionForPurgedKey_isAccepted() = runBlocking {
        val t0 = 1_000_000L
        inventoryRepo.upsertIfNewer(sampleItem("reuse-1", version = 1L, lastUpdated = t0), nowMs = t0)
        inventoryRepo.retractItem("camp-1", "reuse-1", nowMs = t0 + 100L) // finalVersion = 2
        val nowAfterRetention = t0 + InventoryRepository.DEFAULT_TOMBSTONE_RETENTION_MS + 1_000L
        assertEquals(1, inventoryRepo.purgeExpiredTombstones(nowMs = nowAfterRetention))

        // Higher version (3 > 2) supersedes the purge marker and is accepted
        val newerItem = sampleItem("reuse-1", version = 3L, lastUpdated = nowAfterRetention)
        assertTrue(inventoryRepo.upsertIfNewer(newerItem, nowMs = nowAfterRetention))
        assertEquals(3L, inventoryRepo.getItemOnce("camp-1", "reuse-1")?.version)
    }

    @Test
    fun purgeMarkerForOneKey_doesNotBlockOtherKeys() = runBlocking {
        val t0 = 1_000_000L
        inventoryRepo.upsertIfNewer(sampleItem("key-1", version = 1L, lastUpdated = t0), nowMs = t0)
        inventoryRepo.retractItem("camp-1", "key-1", nowMs = t0 + 100L)
        val after72h = t0 + InventoryRepository.DEFAULT_TOMBSTONE_RETENTION_MS + 1_000L
        assertEquals(1, inventoryRepo.purgeExpiredTombstones(nowMs = after72h))

        // Different itemId on same camp must not be blocked
        val otherItem = sampleItem("key-2", version = 1L, lastUpdated = t0)
        assertTrue(inventoryRepo.upsertIfNewer(otherItem, nowMs = after72h))
        assertNotNull(inventoryRepo.getItemOnce("camp-1", "key-2"))
    }

    @Test
    fun expiredPurgeMarker_isCleanedUpAfterMarkerRetentionWindow() = runBlocking {
        val t0 = 1_000_000L
        inventoryRepo.upsertIfNewer(sampleItem("old-1", version = 1L, lastUpdated = t0), nowMs = t0)
        inventoryRepo.retractItem("camp-1", "old-1", nowMs = t0 + 100L)
        val after72h = t0 + InventoryRepository.DEFAULT_TOMBSTONE_RETENTION_MS + 1_000L
        assertEquals(1, inventoryRepo.purgeExpiredTombstones(nowMs = after72h))

        val after30d = after72h + InventoryRepository.DEFAULT_MARKER_RETENTION_MS + 1_000L
        assertEquals(1, inventoryRepo.purgeExpiredMarkers(nowMs = after30d))
    }

    @Test
    fun scheduledTombstonePurge_runsOnStart() = runBlocking {
        val t0 = 1_000_000L
        val toRetract = sampleItem("sched-1", version = 1L, lastUpdated = t0)
        inventoryRepo.upsertIfNewer(toRetract, nowMs = t0)
        inventoryRepo.retractItem("camp-1", "sched-1", nowMs = t0 + 100L)

        val scheduler = TombstonePurgeScheduler(
            inventoryRepository = inventoryRepo,
            scope = this,
            intervalMs = 60_000L,
            clockMs = { t0 + InventoryRepository.DEFAULT_TOMBSTONE_RETENTION_MS + 5_000L }
        )
        scheduler.start()
        delay(100L)
        scheduler.stop()

        assertNull(inventoryRepo.getItemOnce("camp-1", "sched-1"))
    }

    @Test
    fun itemVersionOverflowAboveUint32_returnsFailureWithoutCrashing() = runBlocking {
        val overflow = sampleItem("ovf-1", version = InventoryRepository.MAX_ITEM_VERSION + 1L, lastUpdated = 1_000L)
        assertFalse(inventoryRepo.upsertIfNewer(overflow, nowMs = 1_000L))
        assertNull(inventoryRepo.getItemOnce("camp-1", "ovf-1"))

        val maxItem = sampleItem("ovf-2", version = InventoryRepository.MAX_ITEM_VERSION, lastUpdated = 1_000L)
        assertTrue(inventoryRepo.upsertIfNewer(maxItem, nowMs = 1_000L))
        val nextResult = inventoryRepo.nextVersionForCamp("camp-1")
        assertTrue(nextResult.isFailure)
    }

    @Test
    fun exchangeStatusUpdate_preservesAcceptedOverSuggestedReplacement() = runBlocking {
        val suggested = Exchange(
            exchangeId = "ex-1",
            fromCampId = "campB",
            toCampId = "campA",
            category = ItemCategory.WATER,
            itemName = "Drinking Water",
            quantity = 50,
            score = 0.95,
            status = ExchangeStatus.SUGGESTED,
            lastUpdated = 1_000L,
            version = 1L
        )
        exchangeRepo.replaceSuggestedExchanges(listOf(suggested))
        val accepted = exchangeRepo.updateStatus("ex-1", ExchangeStatus.ACCEPTED, isOfficial = true, nowMs = 2_000L)
        assertEquals(ExchangeStatus.ACCEPTED, accepted?.status)
        assertTrue(accepted?.isOfficial == true)

        exchangeRepo.replaceSuggestedExchanges(listOf(suggested.copy(quantity = 30)))
        val stored = exchangeRepo.getExchangeOnce("ex-1")
        assertEquals(ExchangeStatus.ACCEPTED, stored?.status)
        assertEquals(50, stored?.quantity)
    }

    private fun sampleItem(itemId: String, version: Long, lastUpdated: Long) = InventoryItem(
        itemId = itemId,
        campId = "camp-1",
        type = ItemType.SURPLUS,
        category = ItemCategory.WATER,
        itemName = "Water Bottles",
        quantity = 50,
        unit = UnitType.BOTTLE,
        urgency = Urgency.MEDIUM,
        expiresAt = null,
        status = ItemStatus.OPEN,
        version = version,
        lastUpdated = lastUpdated
    )
}
