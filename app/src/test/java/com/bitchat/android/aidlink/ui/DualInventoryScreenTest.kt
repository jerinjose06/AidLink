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
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.bitchat.android.aidlink.data.repository.ConflictResolution
import com.bitchat.android.aidlink.data.repository.InventoryRepository
import com.bitchat.android.aidlink.domain.model.InventoryItem
import com.bitchat.android.aidlink.domain.model.ItemStatus
import com.bitchat.android.aidlink.domain.model.ItemType
import com.bitchat.android.aidlink.mesh.InventoryBroadcastHook
import com.bitchat.android.aidlink.ui.inventory.DualInventoryScreen
import com.bitchat.android.aidlink.ui.inventory.DualInventoryTags
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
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
class DualInventoryScreenTest {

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

    private class FakeInventoryRepository(
        private var failNextVersion: Boolean = false
    ) : InventoryRepository {
        private val itemsFlow = MutableStateFlow<List<InventoryItem>>(emptyList())

        override fun observeAllItems(): Flow<List<InventoryItem>> = itemsFlow
        override fun observeOpenItems(): Flow<List<InventoryItem>> =
            itemsFlow.map { list -> list.filter { it.status == ItemStatus.OPEN } }
        override fun observeCampItems(campId: String): Flow<List<InventoryItem>> =
            itemsFlow.map { list -> list.filter { it.campId == campId } }

        override suspend fun getItemOnce(campId: String, itemId: String): InventoryItem? =
            itemsFlow.value.firstOrNull { it.campId == campId && it.itemId == itemId }

        override suspend fun nextVersionForCamp(campId: String): Result<Long> {
            if (failNextVersion) {
                return Result.failure(IllegalStateException("Version overflow"))
            }
            val maxV = itemsFlow.value.filter { it.campId == campId }.maxOfOrNull { it.version } ?: 0L
            return Result.success(maxV + 1L)
        }

        override suspend fun upsertIfNewer(item: InventoryItem, nowMs: Long): Boolean {
            val existing = getItemOnce(item.campId, item.itemId)
            if (existing != null && !ConflictResolution.isIncomingNewer(
                    item.version, item.lastUpdated, item.campId,
                    existing.version, existing.lastUpdated, existing.campId
                )
            ) {
                return false
            }
            itemsFlow.value = itemsFlow.value.filterNot {
                it.campId == item.campId && it.itemId == item.itemId
            } + item
            return true
        }

        override suspend fun retractItem(campId: String, itemId: String, nowMs: Long): InventoryItem? = null
        override suspend fun fulfillItem(campId: String, itemId: String, nowMs: Long): InventoryItem? = null
        override suspend fun purgeExpiredTombstones(nowMs: Long, retentionMs: Long): Int = 0
        override suspend fun purgeExpiredMarkers(nowMs: Long, markerRetentionMs: Long): Int = 0
        override suspend fun clearAll() { itemsFlow.value = emptyList() }
        fun currentItems(): List<InventoryItem> = itemsFlow.value
    }

    @Test
    fun shortageTabShowsUrgencyChips_andSurplusTabHidesThem() {
        val repo = FakeInventoryRepository()
        composeRule.setContent {
            MaterialTheme {
                DualInventoryScreen(localCampId = "campA", inventoryRepository = repo)
            }
        }
        composeRule.onNodeWithTag(DualInventoryTags.URGENCY_ROW).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(DualInventoryTags.TAB_SURPLUS).performClick()
        composeRule.onNodeWithTag(DualInventoryTags.URGENCY_ROW).assertDoesNotExist()
    }

    @Test
    fun emptyItemName_showsValidationErrorAndDoesNotBroadcast() {
        val repo = FakeInventoryRepository()
        var hookCalls = 0
        composeRule.setContent {
            MaterialTheme {
                DualInventoryScreen(
                    localCampId = "campA",
                    inventoryRepository = repo,
                    broadcastHook = { hookCalls++ }
                )
            }
        }
        composeRule.onNodeWithTag(DualInventoryTags.SUBMIT_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(DualInventoryTags.ERROR_TEXT).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Item name is required").assertIsDisplayed()
        assertEquals(0, hookCalls)
    }

    @Test
    fun over24ByteMalayalamName_onShortageTab_showsValidationError() {
        val repo = FakeInventoryRepository()
        composeRule.setContent {
            MaterialTheme {
                DualInventoryScreen(localCampId = "campA", inventoryRepository = repo)
            }
        }
        composeRule.onNodeWithTag(DualInventoryTags.ITEM_NAME_INPUT).performScrollTo().performTextInput("വെള്ളംകുടി")
        composeRule.onNodeWithTag(DualInventoryTags.QUANTITY_INPUT).performScrollTo().performTextInput("10")
        composeRule.onNodeWithTag(DualInventoryTags.SUBMIT_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(DualInventoryTags.ERROR_TEXT).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun over24ByteMalayalamName_onSurplusTab_showsValidationError() {
        val repo = FakeInventoryRepository()
        composeRule.setContent {
            MaterialTheme {
                DualInventoryScreen(localCampId = "campA", inventoryRepository = repo)
            }
        }
        composeRule.onNodeWithTag(DualInventoryTags.TAB_SURPLUS).performClick()
        composeRule.onNodeWithTag(DualInventoryTags.ITEM_NAME_INPUT).performScrollTo().performTextInput("വെള്ളംകുടി")
        composeRule.onNodeWithTag(DualInventoryTags.QUANTITY_INPUT).performScrollTo().performTextInput("10")
        composeRule.onNodeWithTag(DualInventoryTags.SUBMIT_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(DualInventoryTags.ERROR_TEXT).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun zeroQuantity_showsValidationErrorAndDoesNotBroadcast() {
        val repo = FakeInventoryRepository()
        var hookCalls = 0
        composeRule.setContent {
            MaterialTheme {
                DualInventoryScreen(
                    localCampId = "campA",
                    inventoryRepository = repo,
                    broadcastHook = { hookCalls++ }
                )
            }
        }
        composeRule.onNodeWithTag(DualInventoryTags.ITEM_NAME_INPUT).performScrollTo().performTextInput("Drinking Water")
        composeRule.onNodeWithTag(DualInventoryTags.QUANTITY_INPUT).performScrollTo().performTextInput("0")
        composeRule.onNodeWithTag(DualInventoryTags.SUBMIT_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithText("Quantity must be greater than 0").performScrollTo().assertIsDisplayed()
        assertEquals(0, hookCalls)
    }

    @Test
    fun validSave_writesToRepositoryBumpsVersionAndTriggersBroadcastHook() {
        val repo = FakeInventoryRepository()
        val broadcasted = mutableListOf<InventoryItem>()
        val hook = InventoryBroadcastHook { broadcasted.add(it) }

        composeRule.setContent {
            MaterialTheme {
                DualInventoryScreen(
                    localCampId = "campA",
                    inventoryRepository = repo,
                    broadcastHook = hook
                )
            }
        }

        composeRule.onNodeWithTag(DualInventoryTags.TAB_SURPLUS).performScrollTo().performClick()
        composeRule.onNodeWithTag(DualInventoryTags.ITEM_NAME_INPUT).performScrollTo().performTextInput("Water Bottles")
        composeRule.onNodeWithTag(DualInventoryTags.QUANTITY_INPUT).performScrollTo().performTextInput("50")
        composeRule.onNodeWithTag(DualInventoryTags.SUBMIT_BUTTON).performScrollTo().performClick()

        composeRule.waitForIdle()
        assertEquals(1, repo.currentItems().size)
        val saved = repo.currentItems().first()
        assertEquals(ItemType.SURPLUS, saved.type)
        assertEquals("Water Bottles", saved.itemName)
        assertEquals(50, saved.quantity)
        assertEquals(1L, saved.version)
        assertEquals(1, broadcasted.size)
        assertEquals(saved, broadcasted.first())
        composeRule.onNodeWithTag(DualInventoryTags.SUCCESS_TEXT).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun versionAllocationFailure_showsErrorWithoutCrashingAndDoesNotBroadcast() {
        val repo = FakeInventoryRepository(failNextVersion = true)
        var hookCalls = 0
        composeRule.setContent {
            MaterialTheme {
                DualInventoryScreen(
                    localCampId = "campA",
                    inventoryRepository = repo,
                    broadcastHook = { hookCalls++ }
                )
            }
        }

        composeRule.onNodeWithTag(DualInventoryTags.ITEM_NAME_INPUT).performScrollTo().performTextInput("Blankets")
        composeRule.onNodeWithTag(DualInventoryTags.QUANTITY_INPUT).performScrollTo().performTextInput("20")
        composeRule.onNodeWithTag(DualInventoryTags.SUBMIT_BUTTON).performScrollTo().performClick()

        composeRule.waitForIdle()
        composeRule.onNodeWithTag(DualInventoryTags.ERROR_TEXT).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Version overflow").assertIsDisplayed()
        assertEquals(0, repo.currentItems().size)
        assertEquals(0, hookCalls)
    }
}
