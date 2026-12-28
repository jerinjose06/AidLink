package com.bitchat.android.aidlink.ui

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.bitchat.android.aidlink.data.preferences.AidLinkPreferences
import com.bitchat.android.aidlink.data.preferences.UserRole
import com.bitchat.android.aidlink.data.repository.CampRepository
import com.bitchat.android.aidlink.data.repository.InventoryRepository
import com.bitchat.android.aidlink.domain.model.Camp
import com.bitchat.android.aidlink.domain.model.InventoryItem
import com.bitchat.android.aidlink.domain.model.ItemCategory
import com.bitchat.android.aidlink.domain.model.ItemStatus
import com.bitchat.android.aidlink.domain.model.ItemType
import com.bitchat.android.aidlink.domain.model.UnitType
import com.bitchat.android.aidlink.domain.model.Urgency
import com.bitchat.android.aidlink.mesh.InventoryBroadcastHook
import com.bitchat.android.aidlink.ui.simple.CampsTags
import com.bitchat.android.aidlink.ui.simple.RequestsTags
import com.bitchat.android.aidlink.ui.simple.SimpleCampsScreen
import com.bitchat.android.aidlink.ui.simple.SimpleRequestsScreen
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SimpleRequestsAndCampsTest {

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

    private class FakeCampRepo : CampRepository {
        val flow = MutableStateFlow<List<Camp>>(emptyList())
        override fun observeAllCamps(): Flow<List<Camp>> = flow
        override fun observeCamp(campId: String): Flow<Camp?> = flow.map { l -> l.firstOrNull { it.campId == campId } }
        override suspend fun getCampOnce(campId: String): Camp? = flow.value.firstOrNull { it.campId == campId }
        override suspend fun upsertIfNewer(camp: Camp): Boolean {
            flow.value = flow.value.filterNot { it.campId == camp.campId } + camp
            return true
        }
        override suspend fun clearAll() { flow.value = emptyList() }
    }

    private class FakeInventoryRepo : InventoryRepository {
        val flow = MutableStateFlow<List<InventoryItem>>(emptyList())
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
            val fulfilled = existing.copy(status = ItemStatus.FULFILLED, version = existing.version + 1, lastUpdated = nowMs)
            upsertIfNewer(fulfilled, nowMs)
            return fulfilled
        }
        override suspend fun purgeExpiredTombstones(nowMs: Long, retentionMs: Long): Int = 0
        override suspend fun purgeExpiredMarkers(nowMs: Long, markerRetentionMs: Long): Int = 0
        override suspend fun clearAll() { flow.value = emptyList() }
    }

    private lateinit var campRepo: FakeCampRepo
    private lateinit var inventoryRepo: FakeInventoryRepo
    private lateinit var prefs: AidLinkPreferences
    private val broadcastItems = mutableListOf<InventoryItem>()
    private val broadcastHook = InventoryBroadcastHook { broadcastItems.add(it) }

    private val localCampId = "1111222233334444"
    private val otherCampId = "5555666677778888"

    @Before
    fun setup() {
        val app = RuntimeEnvironment.getApplication()
        prefs = AidLinkPreferences.getInstance(app)
        prefs.clearAll()
        campRepo = FakeCampRepo()
        inventoryRepo = FakeInventoryRepo()
        broadcastItems.clear()
    }

    @Test
    fun testRequestsScreenDisplaysEmptyState() {
        composeRule.setContent {
            MaterialTheme {
                SimpleRequestsScreen(
                    localCampId = localCampId,
                    userRole = UserRole.VOLUNTEER_HELPER,
                    campRepository = campRepo,
                    inventoryRepository = inventoryRepo,
                    broadcastHook = broadcastHook
                )
            }
        }
        composeRule.onNodeWithTag(RequestsTags.EMPTY_STATE).assertIsDisplayed()
    }

    @Test
    fun testRequestsScreenShowsNeedWithUrgencyAndCanHelpHostAction() {
        val now = 10_000_000L
        campRepo.flow.value = listOf(
            Camp(campId = otherCampId, name = "South School", lat = 0.0, lon = 0.0, lastUpdated = now, version = 1L)
        )
        val needItem = InventoryItem(
            itemId = "need-1",
            campId = otherCampId,
            type = ItemType.SHORTAGE,
            category = ItemCategory.FOOD,
            itemName = "Food Packs",
            quantity = 100,
            unit = UnitType.PACKET,
            urgency = Urgency.CRITICAL,
            expiresAt = null,
            status = ItemStatus.OPEN,
            version = 1L,
            lastUpdated = now
        )
        inventoryRepo.flow.value = listOf(needItem)

        composeRule.setContent {
            MaterialTheme {
                SimpleRequestsScreen(
                    localCampId = localCampId,
                    userRole = UserRole.CAMP_HOST,
                    campRepository = campRepo,
                    inventoryRepository = inventoryRepo,
                    broadcastHook = broadcastHook,
                    nowMsProvider = { now }
                )
            }
        }

        // Verify request card content
        composeRule.onNodeWithText("South School").assertIsDisplayed()
        composeRule.onNodeWithText("100 packets of Food Packs").assertIsDisplayed()
        composeRule.onNodeWithText("▲ Urgent").assertIsDisplayed()

        // Click "Can help"
        composeRule.onNodeWithTag("can_help_button_${otherCampId}_need-1").performClick()
        composeRule.onNodeWithTag(RequestsTags.CAN_HELP_DIALOG).assertIsDisplayed()

        // Submit offer
        composeRule.onNodeWithTag(RequestsTags.CAN_HELP_SAVE_BUTTON).performClick()

        // Check surplus item created and broadcast
        assertEquals(1, broadcastItems.size)
        val offered = broadcastItems[0]
        assertEquals(localCampId, offered.campId)
        assertEquals(ItemType.SURPLUS, offered.type)
        assertEquals("Food Packs", offered.itemName)
        assertEquals(100, offered.quantity)

        // Verify it is no longer pending on this camp: "✓ You offered 100 packets" is shown
        composeRule.onNodeWithText("✓ You offered 100 packets").assertIsDisplayed()
    }

    @Test
    fun testRequesterShowsGotSuppliesWhenOfferReceived() {
        val now = 10_000_000L
        campRepo.flow.value = listOf(
            Camp(campId = localCampId, name = "My Camp", lat = 0.0, lon = 0.0, lastUpdated = now, version = 1L),
            Camp(campId = otherCampId, name = "Camp B", lat = 0.0, lon = 0.0, lastUpdated = now, version = 1L)
        )
        // My need + other camp's surplus offer
        inventoryRepo.flow.value = listOf(
            InventoryItem(
                itemId = "my-need-1",
                campId = localCampId,
                type = ItemType.SHORTAGE,
                category = ItemCategory.WATER,
                itemName = "Drinking Water",
                quantity = 50,
                unit = UnitType.LITRE,
                urgency = Urgency.CRITICAL,
                expiresAt = null,
                status = ItemStatus.OPEN,
                version = 1L,
                lastUpdated = now
            ),
            InventoryItem(
                itemId = "b-surplus-1",
                campId = otherCampId,
                type = ItemType.SURPLUS,
                category = ItemCategory.WATER,
                itemName = "Drinking Water",
                quantity = 50,
                unit = UnitType.LITRE,
                urgency = Urgency.LOW,
                expiresAt = null,
                status = ItemStatus.OPEN,
                version = 1L,
                lastUpdated = now
            )
        )

        composeRule.setContent {
            MaterialTheme {
                SimpleRequestsScreen(
                    localCampId = localCampId,
                    userRole = UserRole.CAMP_HOST,
                    campRepository = campRepo,
                    inventoryRepository = inventoryRepo,
                    broadcastHook = broadcastHook,
                    nowMsProvider = { now }
                )
            }
        }

        // Verify offer banner and "Got Supplies ✓" button are shown
        composeRule.onNodeWithText("✨ Camp B has 50 litres available").assertIsDisplayed()
        composeRule.onNodeWithTag("got_supplies_button_${localCampId}_my-need-1").assertIsDisplayed()

        // Click "Got Supplies ✓"
        composeRule.onNodeWithTag("got_supplies_button_${localCampId}_my-need-1").performClick()

        // Check fulfillment broadcast
        assertEquals(1, broadcastItems.size)
        assertEquals(ItemStatus.FULFILLED, broadcastItems[0].status)
    }

    @Test
    fun testRequestsScreenHelperGuidanceDialog() {
        val now = 10_000_000L
        campRepo.flow.value = listOf(
            Camp(campId = otherCampId, name = "South School", lat = 0.0, lon = 0.0, lastUpdated = now, version = 1L)
        )
        inventoryRepo.flow.value = listOf(
            InventoryItem(
                itemId = "need-1",
                campId = otherCampId,
                type = ItemType.SHORTAGE,
                category = ItemCategory.WATER,
                itemName = "Drinking Water",
                quantity = 50,
                unit = UnitType.LITRE,
                urgency = Urgency.HIGH,
                expiresAt = null,
                status = ItemStatus.OPEN,
                version = 1L,
                lastUpdated = now
            )
        )

        composeRule.setContent {
            MaterialTheme {
                SimpleRequestsScreen(
                    localCampId = localCampId,
                    userRole = UserRole.VOLUNTEER_HELPER,
                    campRepository = campRepo,
                    inventoryRepository = inventoryRepo,
                    broadcastHook = broadcastHook,
                    nowMsProvider = { now }
                )
            }
        }

        // Click "Can help" as volunteer helper
        composeRule.onNodeWithTag("can_help_button_${otherCampId}_need-1").performClick()
        composeRule.onNodeWithTag(RequestsTags.HELPER_INFO_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("Please call or tell the camp directly.").assertIsDisplayed()
    }

    @Test
    fun testCampsScreenShowsCampNeedsAndHavesAndFlagsStale() {
        val now = 100_000_000L
        val freshCampTime = now - (10 * 60 * 1000L) // 10 minutes ago
        val staleCampTime = now - (15 * 3600 * 1000L) // 15 hours ago (>12h)

        campRepo.flow.value = listOf(
            Camp(campId = localCampId, name = "My Camp", lat = 0.0, lon = 0.0, lastUpdated = freshCampTime, version = 1L),
            Camp(campId = otherCampId, name = "Stale Camp", lat = 0.0, lon = 0.0, lastUpdated = staleCampTime, version = 1L)
        )

        inventoryRepo.flow.value = listOf(
            InventoryItem(
                itemId = "need-1",
                campId = localCampId,
                type = ItemType.SHORTAGE,
                category = ItemCategory.FOOD,
                itemName = "Food Packs",
                quantity = 20,
                unit = UnitType.PACKET,
                urgency = Urgency.HIGH,
                expiresAt = null,
                status = ItemStatus.OPEN,
                version = 1L,
                lastUpdated = freshCampTime
            ),
            InventoryItem(
                itemId = "have-1",
                campId = otherCampId,
                type = ItemType.SURPLUS,
                category = ItemCategory.WATER,
                itemName = "Drinking Water",
                quantity = 200,
                unit = UnitType.LITRE,
                urgency = Urgency.LOW,
                expiresAt = null,
                status = ItemStatus.OPEN,
                version = 1L,
                lastUpdated = staleCampTime
            )
        )

        composeRule.setContent {
            MaterialTheme {
                SimpleCampsScreen(
                    localCampId = localCampId,
                    campRepository = campRepo,
                    inventoryRepository = inventoryRepo,
                    nowMsProvider = { now }
                )
            }
        }

        composeRule.onNodeWithText("My Camp").assertIsDisplayed()
        composeRule.onNodeWithText("Your camp").assertIsDisplayed()
        composeRule.onNodeWithText("• Food Packs (20 packets)").assertIsDisplayed()

        composeRule.onNodeWithText("Stale Camp").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("No update for a while").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("• Drinking Water (200 litres)").performScrollTo().assertIsDisplayed()
    }
}
