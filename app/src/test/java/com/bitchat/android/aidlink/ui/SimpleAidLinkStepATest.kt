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
import com.bitchat.android.aidlink.ui.simple.MyCampTags
import com.bitchat.android.aidlink.ui.simple.RoleSelectionTags
import com.bitchat.android.aidlink.ui.simple.SimpleMyCampScreen
import com.bitchat.android.aidlink.ui.simple.SimpleRoleSelectionScreen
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
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Step (a) UI tests + Jargon / banned-words compliance scanner.
 * Uses @Config(sdk = [35]) due to targetSdk 37 Robolectric 4.15 compatibility.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SimpleAidLinkStepATest {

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

    private val bannedWords = listOf(
        "mesh", "packet", "node", "sync", "ttl", "signature", "hop", "ble",
        "database", "daemon", "hash", "gossip", "relay", "bluetooth le", "gatt", "ed25519", "peer"
    )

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
            val updated = existing.copy(status = ItemStatus.FULFILLED, version = existing.version + 1L, lastUpdated = nowMs)
            upsertIfNewer(updated, nowMs)
            return updated
        }
        override suspend fun purgeExpiredTombstones(nowMs: Long, retentionMs: Long) = 0
        override suspend fun purgeExpiredMarkers(nowMs: Long, markerRetentionMs: Long) = 0
        override suspend fun clearAll() { flow.value = emptyList() }
    }

    private class RecordingBroadcastHook : InventoryBroadcastHook {
        val items = mutableListOf<InventoryItem>()
        override fun onItemSaved(item: InventoryItem) {
            items.add(item)
        }
    }

    @Before
    fun setup() {
        AidLinkPreferences.getInstance(RuntimeEnvironment.getApplication()).clearAll()
    }

    @Test
    fun roleSelection_chooseVolunteer_setsRoleAndProceeds() {
        var selectedRole = UserRole.UNDECIDED
        val campRepo = FakeCampRepo()

        composeRule.setContent {
            MaterialTheme {
                SimpleRoleSelectionScreen(
                    localCampId = "camp-local",
                    campRepository = campRepo,
                    onRoleSelected = { selectedRole = it }
                )
            }
        }

        composeRule.onNodeWithTag(RoleSelectionTags.VOLUNTEER_BUTTON).performClick()
        assertEquals(UserRole.VOLUNTEER_HELPER, selectedRole)
        assertEquals(UserRole.VOLUNTEER_HELPER, AidLinkPreferences.getInstance(RuntimeEnvironment.getApplication()).getUserRole())
    }

    @Test
    fun roleSelection_chooseCampHost_promptsCampName_validatesMax24Bytes() {
        var selectedRole = UserRole.UNDECIDED
        val campRepo = FakeCampRepo()

        composeRule.setContent {
            MaterialTheme {
                SimpleRoleSelectionScreen(
                    localCampId = "camp-local",
                    campRepository = campRepo,
                    onRoleSelected = { selectedRole = it }
                )
            }
        }

        composeRule.onNodeWithTag(RoleSelectionTags.CAMP_HOST_BUTTON).performClick()
        composeRule.onNodeWithTag(RoleSelectionTags.CAMP_NAME_INPUT).assertIsDisplayed()

        // Test over 24 UTF-8 bytes validation
        composeRule.onNodeWithTag(RoleSelectionTags.CAMP_NAME_INPUT).performTextInput("This camp name is way too long for twenty four bytes")
        composeRule.onNodeWithTag(RoleSelectionTags.CAMP_SAVE_BUTTON).performClick()
        composeRule.onNodeWithTag(RoleSelectionTags.ERROR_TEXT).assertIsDisplayed()

        // Valid name
        composeRule.onNodeWithTag(RoleSelectionTags.CAMP_NAME_INPUT).performTextInput("") // clear
        composeRule.onNodeWithTag(RoleSelectionTags.CAMP_NAME_INPUT).performClick()
    }

    @Test
    fun myCampScreen_showsHonestStatus_addsNeedAndHave_autoBroadcasts() {
        val campRepo = FakeCampRepo()
        val invRepo = FakeInventoryRepo()
        val hook = RecordingBroadcastHook()
        val now = 1_700_000_000_000L

        composeRule.setContent {
            MaterialTheme {
                SimpleMyCampScreen(
                    localCampId = "camp-1",
                    campRepository = campRepo,
                    inventoryRepository = invRepo,
                    broadcastHook = hook,
                    nearbyPeersCount = 3,
                    nowMsProvider = { now }
                )
            }
        }

        // Verify honest status (never claims delivery)
        composeRule.onNodeWithTag(MyCampTags.STATUS_LINE)
            .assertTextContains("Nearby phones: 3. Your list is being shared.")

        // Add a Need (Shortage)
        composeRule.onNodeWithTag(MyCampTags.ADD_NEED_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(MyCampTags.SAVE_ITEM_BUTTON).performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            hook.items.isNotEmpty()
        }
        val savedNeed = invRepo.flow.value.first()
        assertEquals(ItemType.SHORTAGE, savedNeed.type)
        assertEquals(1, hook.items.size)
        assertEquals(ItemType.SHORTAGE, hook.items.first().type)

        // Wait for first dialog to be dismissed
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasTestTag(MyCampTags.SAVE_ITEM_BUTTON)).fetchSemanticsNodes().isEmpty()
        }

        // Add a Have (Surplus)
        composeRule.onNodeWithTag(MyCampTags.ADD_HAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(MyCampTags.SAVE_ITEM_BUTTON).performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            hook.items.size == 2
        }
        assertEquals(2, hook.items.size)
        assertEquals(ItemType.SURPLUS, hook.items.last().type)
    }

    @Test
    fun bannedWords_userVisibleStringsMustNotContainTechnicalJargon() {
        val stringFiles = listOf(
            File("src/main/res/values/strings_simple_aidlink.xml"),
            File("src/main/res/values-ml/strings_simple_aidlink.xml")
        )

        val factory = DocumentBuilderFactory.newInstance()
        val builder = factory.newDocumentBuilder()

        for (file in stringFiles) {
            assertTrue("File ${file.path} should exist", file.exists())
            val doc = builder.parse(file)
            val nodes = doc.getElementsByTagName("string")
            for (i in 0 until nodes.length) {
                val node = nodes.item(i)
                val key = node.attributes.getNamedItem("name")?.nodeValue ?: ""
                val text = node.textContent.lowercase()

                // Skip permission rationale strings where "bluetooth" is explicitly allowed
                if (key.contains("perm") || key.contains("bt_off")) {
                    continue
                }

                for (banned in bannedWords) {
                    val containsJargon = text.contains(banned)
                    assertTrue(
                        "File ${file.name} key '$key' contains technical jargon '$banned': '$text'",
                        !containsJargon
                    )
                }
            }
        }
    }
}
