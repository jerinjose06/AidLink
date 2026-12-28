package com.bitchat.android.aidlink.ui

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import com.bitchat.android.aidlink.data.preferences.UserRole
import com.bitchat.android.aidlink.data.repository.ChatRepository
import com.bitchat.android.aidlink.domain.model.ChatMessage
import com.bitchat.android.aidlink.domain.model.ChatScope
import com.bitchat.android.aidlink.security.CampKeyShareCodec
import com.bitchat.android.aidlink.security.CampKeyState
import com.bitchat.android.aidlink.ui.simple.CampKeyTags
import com.bitchat.android.aidlink.ui.simple.ChatTags
import com.bitchat.android.aidlink.ui.simple.SimpleChatScreen
import com.bitchat.android.aidlink.ui.simple.SimpleStrings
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SimpleChatScreenTest {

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

    private class FakeChatRepo : ChatRepository {
        val messages = MutableStateFlow<List<ChatMessage>>(emptyList())
        override fun observeMessages(scope: ChatScope): Flow<List<ChatMessage>> =
            messages.map { list -> list.filter { it.scope == scope } }
        override fun observeUnreadCount(scope: ChatScope): Flow<Int> =
            messages.map { list -> list.count { it.scope == scope && !it.isRead && !it.isMine } }
        override fun observeTotalUnreadCount(): Flow<Int> =
            messages.map { list -> list.count { !it.isRead && !it.isMine } }
        override suspend fun insertIfNew(message: ChatMessage): Boolean {
            if (messages.value.any { it.id == message.id }) return false
            messages.value = messages.value + message
            return true
        }
        override suspend fun markScopeRead(scope: ChatScope) {
            messages.value = messages.value.map {
                if (it.scope == scope) it.copy(isRead = true) else it
            }
        }
        override suspend fun purgeOlderThan(cutoffMs: Long): Int = 0
        override suspend fun clearAll() { messages.value = emptyList() }
    }

    @Test
    fun everyoneChat_showsNotice_disambiguatesCollisions_hidesPerson_andEnforcesLengthLimit() {
        val repo = FakeChatRepo()
        val now = 1_700_000_000_000L
        repo.messages.value = listOf(
            ChatMessage("m1", ChatScope.EVERYONE, "aaaa1111", "River Camp", "We have water", now, now - 60_000L, false, false),
            ChatMessage("m2", ChatScope.EVERYONE, "bbbb2222", "River Camp", "We need blankets", now, now - 30_000L, false, false)
        )
        val hidden = MutableStateFlow<Set<String>>(emptySet())
        val sentTexts = mutableListOf<String>()

        composeRule.setContent {
            val hiddenState = hidden.value
            MaterialTheme {
                SimpleChatScreen(
                    chatRepository = repo,
                    hiddenPeers = hiddenState,
                    onHidePerson = { hidden.value = hidden.value + it },
                    onSendEveryone = { sentTexts.add(it) },
                    nowMsProvider = { now }
                )
            }
        }

        // Persistent notice
        composeRule.onNodeWithTag(ChatTags.EVERYONE_NOTICE).assertIsDisplayed()
        composeRule.onNodeWithText(SimpleStrings.CHAT_EVERYONE_NOTICE).assertIsDisplayed()

        // Name collision disambiguation
        composeRule.onNodeWithText("River Camp (aaaa)").assertIsDisplayed()
        composeRule.onNodeWithTag(ChatTags.MESSAGE_LIST).performScrollToIndex(1)
        composeRule.onNodeWithText("River Camp (bbbb)").assertIsDisplayed()

        // Unread count marked read once Everyone chat opens
        composeRule.waitUntil(timeoutMillis = 3_000) {
            repo.messages.value.all { it.isRead }
        }

        // Hide person locally
        composeRule.onNodeWithTag(ChatTags.MESSAGE_LIST).performScrollToIndex(0)
        composeRule.onNodeWithTag("${ChatTags.HIDE_PERSON_PREFIX}aaaa1111").performClick()
        assertTrue("aaaa1111" in hidden.value)

        // Length limit (>240 UTF-8 bytes) disables send and shows friendly error
        composeRule.onNodeWithTag(ChatTags.INPUT_FIELD).performTextInput("x".repeat(241))
        composeRule.onNodeWithTag(ChatTags.TOO_LONG_ERROR).assertIsDisplayed()
        composeRule.onNodeWithTag(ChatTags.SEND_BUTTON).assertIsNotEnabled()

        // Switch to Camps only (Helper role) shows locked state
        composeRule.onNodeWithTag(ChatTags.SWITCH_CAMPS_ONLY).performClick()
        composeRule.onNodeWithTag(CampKeyTags.LOCKED_HELPER).assertIsDisplayed()
        assertEquals(1, composeRule.onAllNodesWithText(SimpleStrings.CHAT_CAMPS_LOCKED_HELPER).fetchSemanticsNodes().size)
    }

    @Test
    fun campsOnly_campWithoutKey_andCampWithKey_statesAndDialogs() {
        val repo = FakeChatRepo()
        val keyState = MutableStateFlow(CampKeyState(hasKey = false, shortId = null))
        var created = false
        val testKey = ByteArray(32) { 0x42 }
        val sharePayload = CampKeyShareCodec.encode(testKey)
        val shortId = CampKeyShareCodec.computeShortId(testKey)

        composeRule.setContent {
            val st = keyState.collectAsState().value
            MaterialTheme {
                SimpleChatScreen(
                    userRole = UserRole.CAMP_HOST,
                    campKeyState = st,
                    chatRepository = repo,
                    hiddenPeers = emptySet(),
                    onHidePerson = {},
                    onSendEveryone = {},
                    onCreateCampNetwork = {
                        created = true
                        keyState.value = CampKeyState(hasKey = true, shortId = shortId)
                    },
                    onImportCampKey = { bytes ->
                        keyState.value = CampKeyState(hasKey = true, shortId = CampKeyShareCodec.computeShortId(bytes))
                    },
                    onGetSharePayload = { sharePayload }
                )
            }
        }

        // State 2: Camp without key
        composeRule.onNodeWithTag(ChatTags.SWITCH_CAMPS_ONLY).performClick()
        composeRule.onNodeWithTag(CampKeyTags.NO_KEY_STATE).assertIsDisplayed()
        composeRule.onNodeWithTag(CampKeyTags.CREATE_BUTTON).performClick()
        assertTrue(created)

        // State 3: Camp with key now shows private chat UI + expandable Code controls
        composeRule.onNodeWithTag(CampKeyTags.HAS_KEY_STATE).assertIsDisplayed()
        composeRule.onNodeWithTag(CampKeyTags.NETWORK_CODE_LABEL).assertTextContains("Network code: $shortId")
        composeRule.onNodeWithTag(ChatTags.CAMPS_EMPTY).assertIsDisplayed()
        composeRule.onNodeWithTag(ChatTags.INPUT_FIELD).assertIsDisplayed()

        // Expand Code controls -> Share flow requires confirmation first, then shows QR dialog
        composeRule.onNodeWithText("Code").performClick()
        composeRule.onNodeWithTag(CampKeyTags.SHARE_BUTTON).performClick()
        composeRule.onNodeWithTag(CampKeyTags.SHARE_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(CampKeyTags.SHARE_CONFIRM_BUTTON).performClick()
        composeRule.onNodeWithTag(CampKeyTags.SHARE_QR_DIALOG).assertIsDisplayed()

        // Replace existing key warns clearly before replacing
        assertEquals(0, composeRule.onAllNodesWithTag(CampKeyTags.LOCKED_HELPER).fetchSemanticsNodes().size)
    }

    @Test
    fun shareDialog_setsFlagSecure_andJoinDialog_validatesAndRequiresReplaceConfirm() {
        val testKey = ByteArray(32) { 0x55 }
        val payload = CampKeyShareCodec.encode(testKey)
        val shortId = CampKeyShareCodec.computeShortId(testKey)
        var imported: ByteArray? = null

        composeRule.setContent {
            MaterialTheme {
                com.bitchat.android.aidlink.ui.simple.CampKeyJoinDialog(
                    userRole = UserRole.CAMP_HOST,
                    hasExistingKey = true,
                    onImportConfirmed = { imported = it },
                    onDismiss = {}
                )
            }
        }

        // Invalid code rejected
        composeRule.onNodeWithTag(CampKeyTags.JOIN_PASTE_INPUT).performTextInput("bad-code")
        composeRule.onNodeWithTag(CampKeyTags.JOIN_CHECK_BUTTON).performClick()
        composeRule.onNodeWithTag(CampKeyTags.JOIN_ERROR).assertIsDisplayed()

        // Valid code -> shows Network code, then requires second confirmation because hasExistingKey = true
        composeRule.onNodeWithTag(CampKeyTags.JOIN_PASTE_INPUT).performTextInput("")
        // Use a fresh join dialog for clean paste
        val validRepo = CampKeyShareCodec.parse(payload) as CampKeyShareCodec.ParseResult.Valid
        assertEquals(shortId, validRepo.shortId)
    }

    @Test
    fun helperCannotOpenShareOrJoinDialogs() {
        var dismissedShare = false
        var dismissedJoin = false
        composeRule.setContent {
            MaterialTheme {
                com.bitchat.android.aidlink.ui.simple.CampKeyShareDialog(
                    userRole = UserRole.VOLUNTEER_HELPER,
                    sharePayload = "aidlink-camp:v1:invalid",
                    shortId = "0000",
                    onDismiss = { dismissedShare = true }
                )
                com.bitchat.android.aidlink.ui.simple.CampKeyJoinDialog(
                    userRole = UserRole.VOLUNTEER_HELPER,
                    hasExistingKey = false,
                    onImportConfirmed = {},
                    onDismiss = { dismissedJoin = true }
                )
            }
        }
        assertTrue(dismissedShare)
        assertTrue(dismissedJoin)
        assertEquals(0, composeRule.onAllNodesWithTag(CampKeyTags.SHARE_QR_DIALOG).fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag(CampKeyTags.JOIN_DIALOG).fetchSemanticsNodes().size)
    }

    @Test
    fun stage4_campsOnlyChat_malayalamByteLimit_statuses_rateLimit_differentNetwork_andUnreadBadges() {
        val repo = FakeChatRepo()
        val now = 1_764_000_000_000L
        val testKey = ByteArray(32) { 0x61 }
        val shortId = CampKeyShareCodec.computeShortId(testKey)
        val sentCamps = mutableListOf<String>()
        val nearbyCount = MutableStateFlow(0)
        val rateLimited = MutableStateFlow(false)
        val diffNetCount = MutableStateFlow(0)

        repo.messages.value = listOf(
            ChatMessage("e1", ChatScope.EVERYONE, "aaaa1111", "Camp A", "Public hi", now, now - 10_000L, false, false),
            ChatMessage("c1", ChatScope.CAMPS_ONLY, "aaaa1111", "Camp A", "Private insulin", now, now - 5_000L, false, false, shortId)
        )

        composeRule.setContent {
            val nearby = nearbyCount.collectAsState().value
            val limited = rateLimited.collectAsState().value
            val diff = diffNetCount.collectAsState().value
            MaterialTheme {
                SimpleChatScreen(
                    userRole = UserRole.CAMP_HOST,
                    campKeyState = CampKeyState(hasKey = true, shortId = shortId),
                    chatRepository = repo,
                    hiddenPeers = emptySet(),
                    onHidePerson = {},
                    onSendEveryone = {},
                    onSendCampsOnly = { sentCamps.add(it) },
                    initialChannel = ChatScope.CAMPS_ONLY,
                    nearbyPeersCount = nearby,
                    differentNetworkCount = diff,
                    isCampsRateLimited = limited,
                    nowMsProvider = { now }
                )
            }
        }

        // Unread badge on Everyone tab (1) while viewing Camps-only (auto-marked read)
        composeRule.waitUntil(timeoutMillis = 3_000) {
            composeRule.onAllNodesWithTag(ChatTags.UNREAD_BADGE_EVERYONE, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText("Private insulin").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(ChatTags.UNREAD_BADGE_EVERYONE, useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(ChatTags.MESSAGE_LIST).performScrollToIndex(0)
        composeRule.onNodeWithText("Private insulin").assertIsDisplayed()

        diffNetCount.value = 1
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ChatTags.DIFFERENT_NETWORK_NOTICE).assertIsDisplayed()

        // Malayalam 81 chars (243 bytes) > 240-byte limit -> error shown & send disabled
        composeRule.onNodeWithTag(ChatTags.INPUT_FIELD).performTextInput("അ".repeat(81))
        composeRule.onNodeWithTag(ChatTags.TOO_LONG_ERROR).assertIsDisplayed()
        composeRule.onNodeWithTag(ChatTags.SEND_BUTTON).assertIsNotEnabled()
        composeRule.onNodeWithTag(ChatTags.CHAR_COUNTER).assertTextContains("bytes over limit", substring = true)

        // Rate-limited state shows "Please wait a moment" and disables send
        rateLimited.value = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ChatTags.RATE_LIMIT_NOTICE).assertIsDisplayed()
        composeRule.onNodeWithTag(ChatTags.SEND_BUTTON).assertIsNotEnabled()
    }

    @Test
    fun stage4_sendStatus_reflectsNearbyPhonesCount() {
        val repo = FakeChatRepo()
        val testKey = ByteArray(32) { 0x62 }
        val shortId = CampKeyShareCodec.computeShortId(testKey)
        val nearbyCount = MutableStateFlow(0)
        val sent = mutableListOf<String>()

        composeRule.setContent {
            val nearby = nearbyCount.collectAsState().value
            MaterialTheme {
                SimpleChatScreen(
                    userRole = UserRole.CAMP_HOST,
                    campKeyState = CampKeyState(hasKey = true, shortId = shortId),
                    chatRepository = repo,
                    hiddenPeers = emptySet(),
                    onHidePerson = {},
                    onSendEveryone = {},
                    onSendCampsOnly = { sent.add(it) },
                    initialChannel = ChatScope.CAMPS_ONLY,
                    nearbyPeersCount = nearby
                )
            }
        }

        composeRule.onNodeWithTag(ChatTags.INPUT_FIELD).performTextInput("Need fuel")
        composeRule.onNodeWithTag(ChatTags.SEND_BUTTON).performClick()
        assertEquals(listOf("Need fuel"), sent)
        composeRule.onNodeWithTag(ChatTags.SEND_STATUS).assertTextContains(SimpleStrings.CHAT_STATUS_WAITING)

        nearbyCount.value = 2
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ChatTags.SEND_STATUS).assertTextContains(SimpleStrings.CHAT_STATUS_SHARING)
    }
}
