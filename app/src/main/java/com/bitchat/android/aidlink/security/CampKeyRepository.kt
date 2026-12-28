package com.bitchat.android.aidlink.security

import kotlinx.coroutines.flow.StateFlow

data class CampKeyState(
    val hasKey: Boolean,
    val shortId: String?
) {
    override fun toString(): String = "CampKeyState(hasKey=$hasKey, shortId=$shortId)"
}

/**
 * Domain repository for the shared 32-byte camp-network key used for private camp chat.
 * Implementations must store key material in encrypted storage and never expose raw key bytes
 * in UI state, logs, or toString().
 */
interface CampKeyRepository {
    val keyStateFlow: StateFlow<CampKeyState>
    fun hasKey(): Boolean
    fun keyShortId(): String?
    fun createNetwork(): String
    fun importKey(bytes: ByteArray): Boolean
    fun currentKey(): ByteArray?
    fun clear()
}
