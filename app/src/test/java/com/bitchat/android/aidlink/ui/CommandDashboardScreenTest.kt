package com.bitchat.android.aidlink.ui

import android.app.Application
import android.content.ComponentName
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
import com.bitchat.android.aidlink.map.MapExchangeOverlay
import com.bitchat.android.aidlink.map.MapMarker
import com.bitchat.android.aidlink.map.MapViewport
import com.bitchat.android.aidlink.map.OfflineMapRenderer
import com.bitchat.android.aidlink.map.TileArchiveStatus
import com.bitchat.android.aidlink.ui.dashboard.CommandDashboardScreen
import com.bitchat.android.aidlink.ui.dashboard.DashboardTags
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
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
class CommandDashboardScreenTest {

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

    private class FakeCampRepo(initial: List<Camp> = emptyList()) : CampRepository {
        val flow = MutableStateFlow(initial)
        override fun observeAllCamps(): Flow<List<Camp>> = flow
        override fun observeCamp(campId: String): Flow<Camp?> = flow.map { l -> l.firstOrNull { it.campId == campId } }
        override suspend fun getCampOnce(campId: String): Camp? = flow.value.firstOrNull { it.campId == campId }
        override suspend fun upsertIfNewer(camp: Camp): Boolean {
            flow.value = flow.value.filterNot { it.campId == camp.campId } + camp
            return true
        }
        override suspend fun clearAll() { flow.value = emptyList() }
    }

    private class FakeInventoryRepo(initial: List<InventoryItem> = emptyList()) : InventoryRepository {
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
        override suspend fun fulfillItem(campId: String, itemId: String, nowMs: Long) = null
        override suspend fun purgeExpiredTombstones(nowMs: Long, retentionMs: Long) = 0
        override suspend fun purgeExpiredMarkers(nowMs: Long, markerRetentionMs: Long) = 0
        override suspend fun clearAll() { flow.value = emptyList() }
    }

    private class FakeExchangeRepo : ExchangeRepository {
        val flow = MutableStateFlow<List<Exchange>>(emptyList())
        override fun observeAllExchanges(): Flow<List<Exchange>> = flow
        override suspend fun getExchangeOnce(exchangeId: String) = flow.value.firstOrNull { it.exchangeId == exchangeId }
        override suspend fun replaceSuggestedExchanges(suggested: List<Exchange>) {
            val nonSuggested = flow.value.filterNot { it.status == ExchangeStatus.SUGGESTED }
            flow.value = nonSuggested + suggested
        }
        override suspend fun upsertIfNewer(exchange: Exchange) = true
        override suspend fun updateStatus(exchangeId: String, newStatus: ExchangeStatus, isOfficial: Boolean, nowMs: Long) = null
        override suspend fun clearAll() { flow.value = emptyList() }
    }

    private class FakeMapRenderer : OfflineMapRenderer {
        var lastMarkers: List<MapMarker> = emptyList()
        override fun getArchiveStatus() = TileArchiveStatus(loaded = false)
        override fun loadArchiveFromUri(uri: Uri) = TileArchiveStatus(loaded = false)

        @Composable
        override fun RenderMap(
            viewport: MapViewport,
            markers: List<MapMarker>,
            exchanges: List<MapExchangeOverlay>,
            pinSelectionMode: Boolean,
            selectedPin: Pair<Double, Double>?,
            onPinMoved: (Double, Double) -> Unit,
            onMarkerClick: (MapMarker) -> Unit,
            modifier: Modifier
        ) {
            lastMarkers = markers
        }
    }

    @Test
    fun summaryCard_displaysShortagesSurplusesMatchedAndUnmetCounts() {
        val now = 1_700_000_000_000L
        val campA = Camp("campA", "Alpha", 10.0, 76.0, now, 1L)
        val campB = Camp("campB", "Beta", 10.01, 76.01, now, 1L)
        val items = listOf(
            InventoryItem("s1", "campA", ItemType.SHORTAGE, ItemCategory.WATER, "Drinking Water", 10, UnitType.LITRE, Urgency.CRITICAL, null, ItemStatus.OPEN, 1L, now),
            InventoryItem("s2", "campA", ItemType.SHORTAGE, ItemCategory.MEDICAL, "Bandages", 5, UnitType.BOX, Urgency.HIGH, null, ItemStatus.OPEN, 2L, now),
            InventoryItem("p1", "campB", ItemType.SURPLUS, ItemCategory.WATER, "Drinking Water", 12, UnitType.LITRE, Urgency.LOW, null, ItemStatus.OPEN, 1L, now)
        )
        composeRule.setContent {
            MaterialTheme {
                CommandDashboardScreen(
                    campRepository = FakeCampRepo(listOf(campA, campB)),
                    inventoryRepository = FakeInventoryRepo(items),
                    exchangeRepository = FakeExchangeRepo(),
                    mapRenderer = FakeMapRenderer(),
                    nowMsProvider = { now }
                )
            }
        }

        composeRule.onNodeWithTag(DashboardTags.SUMMARY_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag(DashboardTags.SHORTAGES_COUNT).assertTextContains("2")
        composeRule.onNodeWithTag(DashboardTags.SURPLUSES_COUNT).assertTextContains("1")
        composeRule.onNodeWithTag(DashboardTags.MATCHED_COUNT).assertTextContains("1")
        composeRule.onNodeWithTag(DashboardTags.UNMET_COUNT).assertTextContains("1")
    }

    @Test
    fun categoryFilter_filtersVisibleMarkers() {
        val now = 1_700_000_000_000L
        val campA = Camp("campA", "Alpha", 10.0, 76.0, now, 1L)
        val campB = Camp("campB", "Beta", 10.01, 76.01, now, 1L)
        val items = listOf(
            InventoryItem("s1", "campA", ItemType.SHORTAGE, ItemCategory.WATER, "Water", 10, UnitType.LITRE, Urgency.CRITICAL, null, ItemStatus.OPEN, 1L, now),
            InventoryItem("m1", "campB", ItemType.SURPLUS, ItemCategory.MEDICAL, "ORS", 20, UnitType.BOX, Urgency.LOW, null, ItemStatus.OPEN, 1L, now)
        )
        val mapRenderer = FakeMapRenderer()
        composeRule.setContent {
            MaterialTheme {
                CommandDashboardScreen(
                    campRepository = FakeCampRepo(listOf(campA, campB)),
                    inventoryRepository = FakeInventoryRepo(items),
                    exchangeRepository = FakeExchangeRepo(),
                    mapRenderer = mapRenderer,
                    nowMsProvider = { now }
                )
            }
        }

        composeRule.waitForIdle()
        assertTrue(mapRenderer.lastMarkers.size == 2)
        composeRule.onNodeWithTag(DashboardTags.SHORTAGES_COUNT).assertTextContains("1")

        composeRule.onNodeWithTag("filter_cat_MEDICAL").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(DashboardTags.SHORTAGES_COUNT).assertTextContains("0")
        composeRule.onNodeWithTag(DashboardTags.SURPLUSES_COUNT).assertTextContains("1")
        assertTrue(mapRenderer.lastMarkers.first { it.id == "campA" }.subtitle == "0 open items")
        assertTrue(mapRenderer.lastMarkers.first { it.id == "campB" }.subtitle == "1 open items")

        composeRule.onNodeWithTag(DashboardTags.FILTER_ALL).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(DashboardTags.SHORTAGES_COUNT).assertTextContains("1")
    }

    @Test
    fun debugBuild_loadDemoData_populatesCampsAndItemsLocally() {
        val campRepo = FakeCampRepo()
        val invRepo = FakeInventoryRepo()
        composeRule.setContent {
            MaterialTheme {
                CommandDashboardScreen(
                    campRepository = campRepo,
                    inventoryRepository = invRepo,
                    exchangeRepository = FakeExchangeRepo(),
                    mapRenderer = FakeMapRenderer(),
                    isDebugBuild = true
                )
            }
        }

        composeRule.onNodeWithTag(DashboardTags.DEMO_BUTTON).performClick()
        composeRule.waitUntil(timeoutMillis = 3_000) {
            campRepo.flow.value.size == 2 && invRepo.flow.value.size == 2
        }
        assertTrue(campRepo.flow.value.any { it.name == "DEMO Camp Alpha" })
    }
}
