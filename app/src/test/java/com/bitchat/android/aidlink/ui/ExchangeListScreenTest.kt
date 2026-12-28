package com.bitchat.android.aidlink.ui

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.bitchat.android.aidlink.data.repository.CampRepository
import com.bitchat.android.aidlink.data.repository.ExchangeRepository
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
import com.bitchat.android.aidlink.mesh.InventoryBroadcastHook
import com.bitchat.android.aidlink.ui.exchanges.ExchangeListScreen
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Workaround: targetSdk 37 is not supported by Robolectric 4.15, so pin sdk = 35 here
 * rather than applying a global robolectric.properties override.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ExchangeListScreenTest {

    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(object : ExternalResource() {
            override fun before() {
                val app = RuntimeEnvironment.getApplication()
                shadowOf(app.packageManager)
                    .addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
            }
        })
        .around(composeRule)

    private class FakeCampRepo(initial: List<Camp>) : CampRepository {
        val flow = MutableStateFlow(initial)
        override fun observeAllCamps(): Flow<List<Camp>> = flow
        override fun observeCamp(campId: String): Flow<Camp?> = flow.map { l -> l.firstOrNull { it.campId == campId } }
        override suspend fun getCampOnce(campId: String): Camp? = flow.value.firstOrNull { it.campId == campId }
        override suspend fun upsertIfNewer(camp: Camp) = true
        override suspend fun clearAll() { flow.value = emptyList() }
    }

    private class FakeInventoryRepo(initial: List<InventoryItem>) : InventoryRepository {
        val flow = MutableStateFlow(initial)
        override fun observeAllItems(): Flow<List<InventoryItem>> = flow
        override fun observeOpenItems(): Flow<List<InventoryItem>> = flow.map { l -> l.filter { it.status == ItemStatus.OPEN } }
        override fun observeCampItems(campId: String): Flow<List<InventoryItem>> = flow.map { l -> l.filter { it.campId == campId } }
        override suspend fun getItemOnce(campId: String, itemId: String) = flow.value.firstOrNull { it.campId == campId && it.itemId == itemId }
        override suspend fun nextVersionForCamp(campId: String) = Result.success((flow.value.filter { it.campId == campId }.maxOfOrNull { it.version } ?: 0L) + 1L)
        override suspend fun upsertIfNewer(item: InventoryItem, nowMs: Long): Boolean {
            flow.value = flow.value.filterNot { it.campId == item.campId && it.itemId == item.itemId } + item
            return true
        }
        override suspend fun retractItem(campId: String, itemId: String, nowMs: Long) = null
        override suspend fun fulfillItem(campId: String, itemId: String, nowMs: Long): InventoryItem? {
            val existing = getItemOnce(campId, itemId) ?: return null
            val updated = existing.copy(status = ItemStatus.FULFILLED, version = existing.version + 1L, lastUpdated = nowMs)
            upsertIfNewer(updated, nowMs)
            return updated
        }
        override suspend fun purgeExpiredTombstones(nowMs: Long, retentionMs: Long) = 0
        override suspend fun purgeExpiredMarkers(nowMs: Long, markerRetentionMs: Long) = 0
        override suspend fun clearAll() { flow.value = emptyList() }
    }

    private class FakeExchangeRepo(initial: List<Exchange> = emptyList()) : ExchangeRepository {
        val flow = MutableStateFlow(initial)
        override fun observeAllExchanges(): Flow<List<Exchange>> = flow
        override suspend fun getExchangeOnce(exchangeId: String) = flow.value.firstOrNull { it.exchangeId == exchangeId }
        override suspend fun replaceSuggestedExchanges(suggested: List<Exchange>) {
            val nonSuggested = flow.value.filterNot { it.status == ExchangeStatus.SUGGESTED }
            flow.value = nonSuggested + suggested
        }
        override suspend fun upsertIfNewer(exchange: Exchange): Boolean {
            flow.value = flow.value.filterNot { it.exchangeId == exchange.exchangeId } + exchange
            return true
        }
        override suspend fun updateStatus(exchangeId: String, newStatus: ExchangeStatus, isOfficial: Boolean, nowMs: Long): Exchange? {
            val existing = getExchangeOnce(exchangeId) ?: return null
            val updated = existing.copy(status = newStatus, isOfficial = isOfficial, lastUpdated = nowMs)
            flow.value = flow.value.filterNot { it.exchangeId == exchangeId } + updated
            return updated
        }
        override suspend fun clearAll() { flow.value = emptyList() }
    }

    private class RecordingBroadcastHook : InventoryBroadcastHook {
        val broadcastItems = mutableListOf<InventoryItem>()
        override fun onItemSaved(item: InventoryItem) {
            broadcastItems.add(item)
        }
    }

    @Test
    fun officialAndStaleExchange_displaysOfficialBadgeAndStaleWarning() {
        val now = 1_700_000_000_000L
        val staleTime = now - 30L * 3600L * 1000L
        val campA = Camp("campA", "Alpha", 10.0, 76.0, staleTime, 1L)
        val campB = Camp("campB", "Beta", 10.01, 76.01, now, 1L)
        val official = Exchange(
            exchangeId = "ex-official-1",
            fromCampId = "campB",
            toCampId = "campA",
            category = ItemCategory.WATER,
            itemName = "Drinking Water",
            quantity = 10,
            score = 0.9,
            status = ExchangeStatus.ACCEPTED,
            isOfficial = true,
            lastUpdated = now,
            version = 1L
        )

        val staleItem = InventoryItem("s-stale", "campA", ItemType.SHORTAGE, ItemCategory.WATER, "Drinking Water", 10, UnitType.LITRE, Urgency.CRITICAL, null, ItemStatus.OPEN, 1L, staleTime)

        composeRule.setContent {
            MaterialTheme {
                ExchangeListScreen(
                    localCampId = "campA",
                    campRepository = FakeCampRepo(listOf(campA, campB)),
                    inventoryRepository = FakeInventoryRepo(listOf(staleItem)),
                    exchangeRepository = FakeExchangeRepo(listOf(official)),
                    nowMsProvider = { now }
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 3_000) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasText("OFFICIAL")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("OFFICIAL").assertIsDisplayed()
        composeRule.onNodeWithText("WARNING: Stale camp data (>12h)").assertIsDisplayed()
    }

    @Test
    fun acceptAndReject_updateLocalStatusWithoutBroadcasting() {
        val now = 1_700_000_000_000L
        val campA = Camp("campA", "Alpha", 10.0, 76.0, now, 1L)
        val campB = Camp("campB", "Beta", 10.01, 76.01, now, 1L)
        val shortage = InventoryItem("s1", "campA", ItemType.SHORTAGE, ItemCategory.WATER, "Drinking Water", 10, UnitType.LITRE, Urgency.CRITICAL, null, ItemStatus.OPEN, 1L, now)
        val surplus = InventoryItem("p1", "campB", ItemType.SURPLUS, ItemCategory.WATER, "Drinking Water", 10, UnitType.LITRE, Urgency.LOW, null, ItemStatus.OPEN, 1L, now)
        val exchangeRepo = FakeExchangeRepo()
        val hook = RecordingBroadcastHook()

        composeRule.setContent {
            MaterialTheme {
                ExchangeListScreen(
                    localCampId = "campA",
                    campRepository = FakeCampRepo(listOf(campA, campB)),
                    inventoryRepository = FakeInventoryRepo(listOf(shortage, surplus)),
                    exchangeRepository = exchangeRepo,
                    broadcastHook = hook,
                    nowMsProvider = { now }
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 3_000) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasText("Accept")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Accept").performClick()
        composeRule.waitUntil(timeoutMillis = 3_000) {
            exchangeRepo.flow.value.any { it.status == ExchangeStatus.ACCEPTED }
        }

        assertEquals(ExchangeStatus.ACCEPTED, exchangeRepo.flow.value.first().status)
        assertTrue(hook.broadcastItems.isEmpty())
    }

    @Test
    fun reject_hidesSuggestedExchangeLocally() {
        val now = 1_700_000_000_000L
        val campA = Camp("campA", "Alpha", 10.0, 76.0, now, 1L)
        val campB = Camp("campB", "Beta", 10.01, 76.01, now, 1L)
        val shortage = InventoryItem("s1", "campA", ItemType.SHORTAGE, ItemCategory.WATER, "Drinking Water", 10, UnitType.LITRE, Urgency.CRITICAL, null, ItemStatus.OPEN, 1L, now)
        val surplus = InventoryItem("p1", "campB", ItemType.SURPLUS, ItemCategory.WATER, "Drinking Water", 10, UnitType.LITRE, Urgency.LOW, null, ItemStatus.OPEN, 1L, now)
        val exchangeRepo = FakeExchangeRepo()
        val hook = RecordingBroadcastHook()

        composeRule.setContent {
            MaterialTheme {
                ExchangeListScreen(
                    localCampId = "campA",
                    campRepository = FakeCampRepo(listOf(campA, campB)),
                    inventoryRepository = FakeInventoryRepo(listOf(shortage, surplus)),
                    exchangeRepository = exchangeRepo,
                    broadcastHook = hook,
                    nowMsProvider = { now }
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 3_000) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasText("Reject")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Reject").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("exchanges_empty_text").assertIsDisplayed()
        assertTrue(hook.broadcastItems.isEmpty())
    }

    @Test
    fun markDelivered_updatesLocalInventoryAndBroadcasts() {
        val now = 1_700_000_000_000L
        val campA = Camp("campA", "Alpha", 10.0, 76.0, now, 1L)
        val campB = Camp("campB", "Beta", 10.01, 76.01, now, 1L)
        val shortage = InventoryItem("s1", "campA", ItemType.SHORTAGE, ItemCategory.WATER, "Drinking Water", 10, UnitType.LITRE, Urgency.CRITICAL, null, ItemStatus.OPEN, 1L, now)
        val surplus = InventoryItem("p1", "campB", ItemType.SURPLUS, ItemCategory.WATER, "Drinking Water", 10, UnitType.LITRE, Urgency.LOW, null, ItemStatus.OPEN, 1L, now)
        val invRepo = FakeInventoryRepo(listOf(shortage, surplus))
        val exchangeRepo = FakeExchangeRepo()
        val hook = RecordingBroadcastHook()

        composeRule.setContent {
            MaterialTheme {
                ExchangeListScreen(
                    localCampId = "campA",
                    campRepository = FakeCampRepo(listOf(campA, campB)),
                    inventoryRepository = invRepo,
                    exchangeRepository = exchangeRepo,
                    broadcastHook = hook,
                    nowMsProvider = { now }
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 3_000) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasText("Delivered")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Delivered").performClick()
        composeRule.waitUntil(timeoutMillis = 3_000) {
            exchangeRepo.flow.value.any { it.status == ExchangeStatus.DONE }
        }

        val updatedShortage = invRepo.flow.value.first { it.campId == "campA" && it.itemId == "s1" }
        assertEquals(ItemStatus.FULFILLED, updatedShortage.status)
        assertEquals(2L, updatedShortage.version)
        assertEquals(1, hook.broadcastItems.size)
        assertEquals(ItemStatus.FULFILLED, hook.broadcastItems.first().status)
        assertEquals(ExchangeStatus.DONE, exchangeRepo.flow.value.first().status)
    }
}
