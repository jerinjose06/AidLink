package com.bitchat.android.aidlink.security

import android.app.Application
import android.content.Context
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CampKeyRepositoryAndCodecTest {

    private fun newRepo(): SecureCampKeyRepository {
        val ctx = RuntimeEnvironment.getApplication()
        val prefs = ctx.getSharedPreferences("test_camp_key_${System.nanoTime()}", Context.MODE_PRIVATE)
        return SecureCampKeyRepository(ctx, prefsOverride = prefs)
    }

    @Test
    fun createNetwork_generates32ByteRandomKey_andDeterministicShortId() {
        val repo1 = newRepo()
        val id1 = repo1.createNetwork()
        val key1 = repo1.currentKey()!!

        assertEquals(32, key1.size)
        assertEquals(4, id1.length)
        assertTrue(id1.all { it in '0'..'9' || it in 'A'..'F' })
        assertEquals(id1, CampKeyShareCodec.computeShortId(key1))
        assertEquals(id1, repo1.keyShortId())
        assertTrue(repo1.hasKey())

        val repo2 = newRepo()
        val id2 = repo2.createNetwork()
        val key2 = repo2.currentKey()!!
        assertFalse(key1.contentEquals(key2))
        assertNotEquals(id1, id2)
    }

    @Test
    fun codecParse_validatesPrefixVersionLengthEncodingAndWhitespace() {
        val key = ByteArray(32) { (it + 1).toByte() }
        val encoded = CampKeyShareCodec.encode(key)
        assertTrue(encoded.startsWith("aidlink-camp:v1:"))

        // Valid with extra whitespace
        val parsed = CampKeyShareCodec.parse("  \n $encoded \t ")
        assertTrue(parsed is CampKeyShareCodec.ParseResult.Valid)
        val valid = parsed as CampKeyShareCodec.ParseResult.Valid
        assertArrayEquals(key, valid.keyBytes)
        assertEquals(CampKeyShareCodec.computeShortId(key), valid.shortId)

        // Wrong prefix
        assertTrue(CampKeyShareCodec.parse("other-app:v1:abc") is CampKeyShareCodec.ParseResult.Invalid)
        // Wrong version
        assertTrue(CampKeyShareCodec.parse(encoded.replace(":v1:", ":v2:")) is CampKeyShareCodec.ParseResult.Invalid)
        // Wrong length (16 bytes)
        val shortB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(16) { 7 })
        assertTrue(CampKeyShareCodec.parse("aidlink-camp:v1:$shortB64") is CampKeyShareCodec.ParseResult.Invalid)
        // Bad base64
        assertTrue(CampKeyShareCodec.parse("aidlink-camp:v1:!!!not_base64!!!") is CampKeyShareCodec.ParseResult.Invalid)
        // Empty
        assertTrue(CampKeyShareCodec.parse("   ") is CampKeyShareCodec.ParseResult.Invalid)
    }

    @Test
    fun importReplaceClear_andToStringRedactsKeyMaterial() {
        val repo = newRepo()
        assertFalse(repo.hasKey())
        assertNull(repo.currentKey())

        val keyA = ByteArray(32) { 0x1A.toByte() }
        assertFalse(repo.importKey(ByteArray(16))) // rejects wrong length
        assertTrue(repo.importKey(keyA))
        assertTrue(repo.hasKey())
        assertArrayEquals(keyA, repo.currentKey())

        // Replace with keyB
        val keyB = ByteArray(32) { 0x2B.toByte() }
        assertTrue(repo.importKey(keyB))
        assertArrayEquals(keyB, repo.currentKey())
        assertEquals(CampKeyShareCodec.computeShortId(keyB), repo.keyShortId())

        // toString() must never leak key bytes or base64 encoding
        val b64B = Base64.getUrlEncoder().withoutPadding().encodeToString(keyB)
        val parsed = CampKeyShareCodec.parse(CampKeyShareCodec.encode(keyB)) as CampKeyShareCodec.ParseResult.Valid
        assertFalse(repo.toString().contains(b64B))
        assertFalse(repo.keyStateFlow.value.toString().contains(b64B))
        assertFalse(parsed.toString().contains(b64B))

        // Clear (panic wipe)
        repo.clear()
        assertFalse(repo.hasKey())
        assertNull(repo.keyShortId())
        assertNull(repo.currentKey())
        assertFalse(repo.keyStateFlow.value.hasKey)
    }
}
