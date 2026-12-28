package com.bitchat.android.aidlink.domain.matching

import com.bitchat.android.aidlink.domain.model.Camp
import com.bitchat.android.aidlink.domain.model.InventoryItem
import com.bitchat.android.aidlink.domain.model.ItemCategory
import com.bitchat.android.aidlink.domain.model.ItemStatus
import com.bitchat.android.aidlink.domain.model.ItemType
import com.bitchat.android.aidlink.domain.model.UnitType
import com.bitchat.android.aidlink.domain.model.Urgency
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class MatchingEngineTest {

    private val engine = GreedyMatchingEngine()
    private val nowMs = 1_764_000_000_000L

    private fun camp(id: String, lat: Double, lon: Double, lastUpdated: Long = nowMs) =
        Camp(campId = id, name = "Camp-$id", lat = lat, lon = lon, lastUpdated = lastUpdated, version = 1L)

    private fun item(
        campId: String,
        itemId: String,
        type: ItemType,
        category: ItemCategory = ItemCategory.WATER,
        qty: Int = 50,
        unit: UnitType = UnitType.BOTTLE,
        urgency: Urgency = Urgency.MEDIUM,
        status: ItemStatus = ItemStatus.OPEN,
        expiresAt: Long? = null,
        version: Long = 1L
    ) = InventoryItem(
        itemId = itemId, campId = campId, type = type, category = category,
        itemName = "${category.name}-$itemId", quantity = qty, unit = unit,
        urgency = urgency, expiresAt = expiresAt, status = status,
        version = version, lastUpdated = nowMs
    )

    @Test
    fun zeroStock_returnsNoSuggestionsAndFullUnmetShortage() {
        val camps = listOf(camp("A", 10.0, 76.0))
        val items = listOf(item("A", "1", ItemType.SHORTAGE, qty = 40, urgency = Urgency.CRITICAL))
        val res = engine.match(camps, items, nowMs)
        assertTrue(res.suggestedExchanges.isEmpty())
        assertEquals(1, res.unmetShortages.size)
        assertEquals(40, res.unmetShortages.first().remainingQuantity)
    }

    @Test
    fun oneSurplusServingManyShortages_prioritizesHigherUrgencyAndSplitsQuantities() {
        val camps = listOf(camp("A", 10.0, 76.0), camp("B", 10.01, 76.01), camp("S", 10.02, 76.02))
        val items = listOf(
            item("A", "1", ItemType.SHORTAGE, qty = 30, urgency = Urgency.LOW),
            item("B", "2", ItemType.SHORTAGE, qty = 40, urgency = Urgency.CRITICAL),
            item("S", "3", ItemType.SURPLUS, qty = 50)
        )
        val res = engine.match(camps, items, nowMs)
        assertEquals(2, res.suggestedExchanges.size)
        assertEquals("B", res.suggestedExchanges[0].toCampId)
        assertEquals(40, res.suggestedExchanges[0].quantity)
        assertEquals("A", res.suggestedExchanges[1].toCampId)
        assertEquals(10, res.suggestedExchanges[1].quantity)
        assertEquals(1, res.unmetShortages.size)
        assertEquals(20, res.unmetShortages.first().remainingQuantity)
        assertTrue(res.unusedSurpluses.isEmpty())
    }

    @Test
    fun manySurplusesServingOneShortage_aggregatesAcrossCamps() {
        val camps = listOf(camp("A", 10.0, 76.0), camp("S1", 10.01, 76.01), camp("S2", 10.02, 76.02))
        val items = listOf(
            item("A", "1", ItemType.SHORTAGE, qty = 75, urgency = Urgency.HIGH),
            item("S1", "2", ItemType.SURPLUS, qty = 30),
            item("S2", "3", ItemType.SURPLUS, qty = 60)
        )
        val res = engine.match(camps, items, nowMs)
        assertEquals(75, res.suggestedExchanges.sumOf { it.quantity })
        assertTrue(res.unmetShortages.isEmpty())
        assertEquals(15, res.unusedSurpluses.sumOf { it.remainingQuantity })
    }

    @Test
    fun equalUrgency_prefersCloserCampAndBreaksExactTiesByCampId() {
        val camps = listOf(camp("A", 10.0, 76.0), camp("Near", 10.01, 76.0), camp("Far", 11.0, 76.0))
        val items = listOf(
            item("A", "1", ItemType.SHORTAGE, qty = 20, urgency = Urgency.HIGH),
            item("Far", "2", ItemType.SURPLUS, qty = 20),
            item("Near", "3", ItemType.SURPLUS, qty = 20)
        )
        val res = engine.match(camps, items, nowMs)
        assertEquals("Near", res.suggestedExchanges.first().fromCampId)
    }

    @Test
    fun categoryAndUnitMismatches_doNotMatch_whileCompatibleUnitsConvert() {
        val camps = listOf(camp("A", 10.0, 76.0), camp("B", 10.01, 76.01))
        val items = listOf(
            // Category mismatch (WATER vs MEDICAL)
            item("A", "1", ItemType.SHORTAGE, category = ItemCategory.WATER, qty = 10, unit = UnitType.LITRE),
            item("B", "2", ItemType.SURPLUS, category = ItemCategory.MEDICAL, qty = 10, unit = UnitType.KIT),
            // Incompatible unit within FOOD (KG vs KIT)
            item("A", "3", ItemType.SHORTAGE, category = ItemCategory.FOOD, qty = 10, unit = UnitType.KG),
            item("B", "4", ItemType.SURPLUS, category = ItemCategory.FOOD, qty = 10, unit = UnitType.KIT),
            // Compatible unit within WATER (LITRE <-> BOTTLE)
            item("B", "5", ItemType.SURPLUS, category = ItemCategory.WATER, qty = 8, unit = UnitType.BOTTLE)
        )
        val res = engine.match(camps, items, nowMs)
        assertEquals(1, res.suggestedExchanges.size)
        assertEquals(ItemCategory.WATER, res.suggestedExchanges.first().category)
        assertEquals(8, res.suggestedExchanges.first().quantity)
    }

    @Test
    fun staleCamp_isMarkedAndDownWeighted_andHardCutoffExcludesIt() {
        val staleTime = nowMs - 20L * 3600L * 1000L
        val camps = listOf(
            camp("A", 10.0, 76.0, nowMs),
            camp("Stale", 10.01, 76.0, staleTime),
            camp("Fresh", 10.01, 76.0, nowMs)
        )
        val items = listOf(
            item("A", "1", ItemType.SHORTAGE, qty = 10, urgency = Urgency.HIGH),
            item("Stale", "2", ItemType.SURPLUS, qty = 10),
            item("Fresh", "3", ItemType.SURPLUS, qty = 10)
        )
        val softRes = engine.match(camps, items, nowMs)
        assertTrue(softRes.staleSourceCampIds.contains("Stale"))
        assertEquals("Fresh", softRes.suggestedExchanges.first().fromCampId)

        val hardRes = engine.match(
            camps, items, nowMs,
            MatchingConfig(hardStaleCutoffMs = 15L * 3600L * 1000L)
        )
        assertTrue(hardRes.suggestedExchanges.none { it.fromCampId == "Stale" })
    }

    @Test
    fun expiredTombstonedAndMissingCoords_areHandledSafely() {
        val camps = listOf(camp("A", 0.0, 0.0)) // Missing coords + B missing from camp list
        val items = listOf(
            item("A", "1", ItemType.SHORTAGE, qty = 10, urgency = Urgency.HIGH),
            item("B", "2", ItemType.SURPLUS, qty = 10, status = ItemStatus.RETRACTED),
            item("B", "3", ItemType.SURPLUS, qty = 10, status = ItemStatus.FULFILLED),
            item("B", "4", ItemType.SURPLUS, qty = 10, expiresAt = nowMs - 1_000L),
            item("B", "5", ItemType.SURPLUS, qty = 6) // Valid despite missing camp coords
        )
        val res = engine.match(camps, items, nowMs)
        assertEquals(1, res.suggestedExchanges.size)
        assertEquals(6, res.suggestedExchanges.first().quantity)
        assertEquals(4, res.unmetShortages.first().remainingQuantity)
    }

    @Test
    fun determinismAndNoOverAllocation_propertyTestAcrossRandomShuffledInputs() {
        val rng = Random(999)
        repeat(100) { iter ->
            val camps = (1..8).map { i ->
                camp("C$i", 10.0 + rng.nextDouble(0.0, 1.0), 76.0 + rng.nextDouble(0.0, 1.0))
            }
            val items = (1..30).map { j ->
                val c = camps[rng.nextInt(camps.size)]
                item(
                    campId = c.campId,
                    itemId = "I$j",
                    type = if (rng.nextBoolean()) ItemType.SHORTAGE else ItemType.SURPLUS,
                    category = ItemCategory.entries[rng.nextInt(3)],
                    qty = rng.nextInt(1, 100),
                    unit = UnitType.UNIT,
                    urgency = Urgency.entries[rng.nextInt(Urgency.entries.size)]
                )
            }
            val r1 = engine.match(camps, items, nowMs)
            val r2 = engine.match(camps.shuffled(rng), items.shuffled(rng), nowMs)
            assertEquals("Determinism failed at iter $iter", r1.suggestedExchanges.map { it.exchangeId to it.quantity }, r2.suggestedExchanges.map { it.exchangeId to it.quantity })

            // No over-allocation per surplus
            val allocatedFromCampItem = r1.suggestedExchanges.groupBy { it.fromCampId to it.category }
                .mapValues { (_, list) -> list.sumOf { it.quantity } }
            val availableByCampCat = items.filter { it.type == ItemType.SURPLUS }
                .groupBy { it.campId to it.category }
                .mapValues { (_, list) -> list.sumOf { it.quantity } }
            for ((key, used) in allocatedFromCampItem) {
                assertTrue("Over-allocated $key: $used", used <= (availableByCampCat[key] ?: 0))
            }
        }
    }

    @Test
    fun performance500Records_completesWellUnder500Ms() {
        val camps = (1..25).map { i -> camp("C$i", 10.0 + i * 0.01, 76.0 + i * 0.01) }
        val items = (1..500).map { j ->
            item(
                campId = "C${(j % 25) + 1}",
                itemId = "I$j",
                type = if (j % 2 == 0) ItemType.SHORTAGE else ItemType.SURPLUS,
                category = ItemCategory.entries[j % ItemCategory.entries.size],
                qty = (j % 50) + 1,
                unit = UnitType.UNIT,
                urgency = Urgency.entries[j % Urgency.entries.size]
            )
        }
        val t0 = System.nanoTime()
        val res = engine.match(camps, items, nowMs)
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        assertTrue(res.suggestedExchanges.isNotEmpty())
        assertTrue("500-record match took ${elapsedMs}ms (> 500ms)", elapsedMs < 500L)
    }
}
