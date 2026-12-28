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
import com.bitchat.android.aidlink.data.repository.SyncStateRepository
import com.bitchat.android.aidlink.domain.model.PeerSummary
import com.bitchat.android.aidlink.domain.model.SyncState
import com.bitchat.android.aidlink.security.OrganizerKeyRepository
import com.bitchat.android.aidlink.security.TrustedOrganizerKey
import com.bitchat.android.aidlink.ui.status.MeshStatusScreen
import com.bitchat.android.aidlink.ui.status.MeshStatusTags
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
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
class MeshStatusScreenTest {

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

    private class FakeSyncRepo(
        peers: List<PeerSummary> = emptyList(),
        states: List<SyncState> = emptyList()
    ) : SyncStateRepository {
        val peersFlow = MutableStateFlow(peers)
        val statesFlow = MutableStateFlow(states)
        override fun observeAllSyncStates(): Flow<List<SyncState>> = statesFlow
        override fun observePeers(): Flow<List<PeerSummary>> = peersFlow
        override suspend fun recordSync(campId: String, version: Long, timestampMs: Long) {}
        override suspend fun incrementPacketsRelayed(campId: String, delta: Long) {}
        override suspend fun upsertPeer(peer: PeerSummary) {}
        override suspend fun clearAll() {
            peersFlow.value = emptyList()
            statesFlow.value = emptyList()
        }
    }

    private class FakeOrgKeyRepo(initial: TrustedOrganizerKey? = null) : OrganizerKeyRepository {
        val flow = MutableStateFlow(initial)
        override fun observeTrustedKey(): Flow<TrustedOrganizerKey?> = flow
        override fun getTrustedKeyOnce(): TrustedOrganizerKey? = flow.value
        override fun hasOrganizerPrivateKey(): Boolean = false
        override fun getOrganizerPublicKey(): TrustedOrganizerKey? = flow.value
        override fun generateOrganizerKeypair(): TrustedOrganizerKey {
            val k = TrustedOrganizerKey("00".repeat(32), "0000000000000000", 0L)
            flow.value = k
            return k
        }
        override fun trustPublicKey(rawInput: String): Result<TrustedOrganizerKey> {
            val k = TrustedOrganizerKey(rawInput, "ABCD1234", 0L)
            flow.value = k
            return Result.success(k)
        }
        override fun revokeTrustedKey() {
            flow.value = null
        }
        override fun signAsOrganizer(payload: ByteArray): ByteArray? = null
        override fun verifyWithTrustedKey(payload: ByteArray, signature: ByteArray): Boolean = false
        override fun clearAllOnPanic() {
            flow.value = null
        }
    }

    @Test
    fun noPeersConnected_showsOfflineBluetoothWarning() {
        composeRule.setContent {
            MaterialTheme {
                MeshStatusScreen(
                    syncStateRepository = FakeSyncRepo(),
                    organizerKeyRepository = FakeOrgKeyRepo()
                )
            }
        }

        composeRule.onNodeWithTag(MeshStatusTags.NO_PEERS_WARNING).assertIsDisplayed()
        composeRule.onNodeWithTag(MeshStatusTags.ORG_FINGERPRINT).assertTextContains("Not provisioned")
    }

    @Test
    fun organizerKeyAndDropCounters_displayedAndPanicWipeInvoked() {
        var wiped = false
        val now = 1_700_000_000_000L
        val peer = PeerSummary("peer-1", "Relay Node", now, 1, true)
        val orgKey = TrustedOrganizerKey("01".repeat(32), "AABBCCDD11223344", now)

        composeRule.setContent {
            MaterialTheme {
                MeshStatusScreen(
                    syncStateRepository = FakeSyncRepo(peers = listOf(peer)),
                    organizerKeyRepository = FakeOrgKeyRepo(orgKey),
                    droppedRateLimit = 3L,
                    droppedBinding = 1L,
                    droppedCap = 2L,
                    onPanicWipe = { wiped = true },
                    nowMsProvider = { now }
                )
            }
        }

        composeRule.onNodeWithText("• Relay Node (peer-1) — hops: 1").assertIsDisplayed()
        composeRule.onNodeWithTag(MeshStatusTags.ORG_FINGERPRINT).assertTextContains("AABBCCDD11223344")
        composeRule.onNodeWithTag(MeshStatusTags.DROPPED_COUNTERS)
            .assertTextContains("Rate-Limit: 3 | Binding: 1 | Cap: 2", substring = true)

        composeRule.onNodeWithTag(MeshStatusTags.PANIC_WIPE_BUTTON).performScrollTo().performClick()
        assertTrue(wiped)
    }
}
