package com.bitchat.android.aidlink.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bitchat.android.aidlink.data.local.AidLinkDatabase
import com.bitchat.android.aidlink.data.local.repository.RoomCampRepository
import com.bitchat.android.aidlink.data.local.repository.RoomExchangeRepository
import com.bitchat.android.aidlink.data.local.repository.RoomInventoryRepository
import com.bitchat.android.aidlink.data.local.repository.RoomSyncStateRepository
import com.bitchat.android.aidlink.domain.model.Camp
import com.bitchat.android.aidlink.domain.model.Exchange
import com.bitchat.android.aidlink.domain.model.ExchangeStatus
import com.bitchat.android.aidlink.domain.model.InventoryItem
import com.bitchat.android.aidlink.domain.model.ItemCategory
import com.bitchat.android.aidlink.domain.model.ItemStatus
import com.bitchat.android.aidlink.domain.model.ItemType
import com.bitchat.android.aidlink.domain.model.UnitType
import com.bitchat.android.aidlink.domain.model.Urgency
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AidLinkDaoTest {

    private lateinit var db: AidLinkDatabase
    private lateinit var campRepo: RoomCampRepository
    private lateinit var inventoryRepo: RoomInventoryRepository
    private lateinit var exchangeRepo: RoomExchangeRepository
    private lateinit var syncStateRepo: RoomSyncStateRepository

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AidLinkDatabase::class.java
        ).allowMainThreadQueries().build()
        campRepo = RoomCampRepository(db.campDao())
        inventoryRepo = RoomInventoryRepository(db.inventoryItemDao(), db.purgedItemMarkerDao())
        exchangeRepo = RoomExchangeRepository(db.exchangeDao())
        syncStateRepo = RoomSyncStateRepository(db.syncStateDao(), db.peerDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun campUpsertRespectsMonotonicVersionOverClockSkew() = runBlocking {
        val v2 = Camp("campA", "Alpha", 10.0, 76.0, lastUpdated = 1_000L, version = 2L)
        val staleV1WithHigherClock = Camp("campA", "Alpha Old", 10.0, 76.0, lastUpdated = 9_999L, version = 1L)
        val v3 = Camp("campA", "Alpha Updated", 10.1, 76.1, lastUpdated = 500L, version = 3L)

        assertTrue(campRepo.upsertIfNewer(v2))
        assertFalse(campRepo.upsertIfNewer(staleV1WithHigherClock))
        assertEquals("Alpha", campRepo.getCampOnce("campA")?.name)

        assertTrue(campRepo.upsertIfNewer(v3))
        assertEquals("Alpha Updated", campRepo.getCampOnce("campA")?.name)
        assertEquals(3L, campRepo.getCampOnce("campA")?.version)
    }

    @Test
    fun inventoryItemKeyedByCampAndItemWithTombstoneAndVersionIncrement() = runBlocking {
        val itemV1 = InventoryItem(
            itemId = "item-1",
            campId = "campA",
            type = ItemType.SHORTAGE,
            category = ItemCategory.WATER,
            itemName = "Drinking Water",
            quantity = 100,
            unit = UnitType.LITRE,
            urgency = Urgency.CRITICAL,
            expiresAt = null,
            status = ItemStatus.OPEN,
            version = 1L,
            lastUpdated = 1_000L
        )
        assertTrue(inventoryRepo.upsertIfNewer(itemV1, nowMs = 1_000L))
        assertEquals(2L, inventoryRepo.nextVersionForCamp("campA").getOrThrow())

        val retracted = inventoryRepo.retractItem("campA", "item-1", nowMs = 2_000L)
        assertEquals(ItemStatus.RETRACTED, retracted?.status)
        assertEquals(2L, retracted?.version)
        assertTrue(inventoryRepo.observeOpenItems().first().isEmpty())
    }

    @Test
    fun exchangeStatusUpdatePreservesAcceptedOverSuggestedReplacement() = runBlocking {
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

        // Re-running matching suggestions must not overwrite ACCEPTED
        exchangeRepo.replaceSuggestedExchanges(listOf(suggested.copy(quantity = 30)))
        val stored = exchangeRepo.getExchangeOnce("ex-1")
        assertEquals(ExchangeStatus.ACCEPTED, stored?.status)
        assertEquals(50, stored?.quantity)
    }
}
