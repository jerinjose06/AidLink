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
import com.bitchat.android.aidlink.security.OrganizerKeyCrypto
import com.bitchat.android.aidlink.security.OrganizerKeyRepository
import com.bitchat.android.aidlink.security.TrustedOrganizerKey
import com.bitchat.android.aidlink.ui.security.OrganizerProvisioningScreen
import com.bitchat.android.aidlink.ui.security.OrganizerProvisioningTags
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
class OrganizerProvisioningScreenTest {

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

    private class FakeOrganizerKeyRepository : OrganizerKeyRepository {
        private val flow = MutableStateFlow<TrustedOrganizerKey?>(null)
        private var priv: ByteArray? = null
        private var orgPub: TrustedOrganizerKey? = null

        override fun observeTrustedKey(): Flow<TrustedOrganizerKey?> = flow
        override fun getTrustedKeyOnce(): TrustedOrganizerKey? = flow.value
        override fun hasOrganizerPrivateKey(): Boolean = priv != null
        override fun getOrganizerPublicKey(): TrustedOrganizerKey? = orgPub

        override fun generateOrganizerKeypair(): TrustedOrganizerKey {
            val (pr, pu) = OrganizerKeyCrypto.generateEd25519Keypair()
            priv = pr
            val trusted = TrustedOrganizerKey(
                publicKeyHex = OrganizerKeyCrypto.bytesToHex(pu),
                fingerprint = OrganizerKeyCrypto.computeFingerprint(pu),
                addedAtMs = 1_000L
            )
            orgPub = trusted
            flow.value = trusted
            return trusted
        }

        override fun trustPublicKey(rawInput: String): Result<TrustedOrganizerKey> {
            val bytes = OrganizerKeyCrypto.parsePublicKeyInput(rawInput).getOrElse {
                return Result.failure(it)
            }
            val trusted = TrustedOrganizerKey(
                publicKeyHex = OrganizerKeyCrypto.bytesToHex(bytes),
                fingerprint = OrganizerKeyCrypto.computeFingerprint(bytes),
                addedAtMs = 2_000L
            )
            flow.value = trusted
            return Result.success(trusted)
        }

        override fun revokeTrustedKey() { flow.value = null }
        override fun signAsOrganizer(payload: ByteArray): ByteArray? =
            priv?.let { OrganizerKeyCrypto.signEd25519(it, payload) }

        override fun verifyWithTrustedKey(payload: ByteArray, signature: ByteArray): Boolean {
            val hex = flow.value?.publicKeyHex ?: return false
            val bytes = OrganizerKeyCrypto.hexToBytesOrNull(hex) ?: return false
            return OrganizerKeyCrypto.verifyEd25519(bytes, payload, signature)
        }

        override fun clearAllOnPanic() {
            priv = null
            orgPub = null
            flow.value = null
        }
    }

    @Test
    fun firstTimeConfirmDialog_showsFingerprintAndSavesOnlyOnConfirm_cancelSavesNothing() {
        val repo = FakeOrganizerKeyRepository()
        val (_, pub1) = OrganizerKeyCrypto.generateEd25519Keypair()
        val payload1 = OrganizerKeyCrypto.formatQrPayload(OrganizerKeyCrypto.bytesToHex(pub1))
        val fp1 = OrganizerKeyCrypto.computeFingerprint(pub1)

        composeRule.setContent {
            MaterialTheme { OrganizerProvisioningScreen(repository = repo) }
        }

        // Cancel saves nothing
        composeRule.onNodeWithTag(OrganizerProvisioningTags.HEX_INPUT).performScrollTo().performTextInput(payload1)
        composeRule.onNodeWithTag(OrganizerProvisioningTags.PROVISION_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(OrganizerProvisioningTags.CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText(fp1).assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").performClick()
        assertNull(repo.getTrustedKeyOnce())

        // Confirm saves key
        composeRule.onNodeWithTag(OrganizerProvisioningTags.PROVISION_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(OrganizerProvisioningTags.CONFIRM_BUTTON).performClick()
        assertEquals(fp1, repo.getTrustedKeyOnce()?.fingerprint)
    }

    @Test
    fun replaceExistingKey_requiresSecondConfirmation_andCancelKeepsOldKey() {
        val repo = FakeOrganizerKeyRepository()
        val (_, pub1) = OrganizerKeyCrypto.generateEd25519Keypair()
        val (_, pub2) = OrganizerKeyCrypto.generateEd25519Keypair()
        val fp1 = OrganizerKeyCrypto.computeFingerprint(pub1)
        val payload2 = OrganizerKeyCrypto.formatQrPayload(OrganizerKeyCrypto.bytesToHex(pub2))
        val fp2 = OrganizerKeyCrypto.computeFingerprint(pub2)
        repo.trustPublicKey(OrganizerKeyCrypto.bytesToHex(pub1))

        composeRule.setContent {
            MaterialTheme { OrganizerProvisioningScreen(repository = repo) }
        }

        // Cancel on second confirmation keeps old key
        composeRule.onNodeWithTag(OrganizerProvisioningTags.HEX_INPUT).performScrollTo().performTextInput(payload2)
        composeRule.onNodeWithTag(OrganizerProvisioningTags.PROVISION_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(OrganizerProvisioningTags.CONFIRM_BUTTON).performClick()
        composeRule.onNodeWithTag(OrganizerProvisioningTags.REPLACE_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").performClick()
        assertEquals(fp1, repo.getTrustedKeyOnce()?.fingerprint)

        // Confirm on second dialog replaces key
        composeRule.onNodeWithTag(OrganizerProvisioningTags.PROVISION_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(OrganizerProvisioningTags.CONFIRM_BUTTON).performClick()
        composeRule.onNodeWithTag(OrganizerProvisioningTags.REPLACE_CONFIRM_BUTTON).performClick()
        assertEquals(fp2, repo.getTrustedKeyOnce()?.fingerprint)
    }

    @Test
    fun revokeButton_removesTrustedKey() {
        val repo = FakeOrganizerKeyRepository()
        val (_, pub1) = OrganizerKeyCrypto.generateEd25519Keypair()
        repo.trustPublicKey(OrganizerKeyCrypto.bytesToHex(pub1))

        composeRule.setContent {
            MaterialTheme { OrganizerProvisioningScreen(repository = repo) }
        }

        composeRule.onNodeWithTag(OrganizerProvisioningTags.REVOKE_BUTTON).performScrollTo().performClick()
        assertNull(repo.getTrustedKeyOnce())
    }

    @Test
    fun malformedInput_showsClearErrorMessageAndDoesNotShowConfirmDialog() {
        val repo = FakeOrganizerKeyRepository()
        composeRule.setContent {
            MaterialTheme { OrganizerProvisioningScreen(repository = repo) }
        }

        composeRule.onNodeWithTag(OrganizerProvisioningTags.HEX_INPUT).performScrollTo().performTextInput("aidlink-org:v2:abcd")
        composeRule.onNodeWithTag(OrganizerProvisioningTags.PROVISION_BUTTON).performScrollTo().performClick()

        composeRule.onNodeWithTag(OrganizerProvisioningTags.ERROR_TEXT).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(OrganizerProvisioningTags.CONFIRM_DIALOG).assertDoesNotExist()
        assertNull(repo.getTrustedKeyOnce())
    }
}
