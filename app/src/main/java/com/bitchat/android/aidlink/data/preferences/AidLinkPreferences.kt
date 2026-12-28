package com.bitchat.android.aidlink.data.preferences

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class UserRole {
    UNDECIDED,
    CAMP_HOST,
    VOLUNTEER_HELPER
}

/**
 * Manages user role and local reception timestamps for AidLink.
 * Stored in standard SharedPreferences. Cleared on panic wipe.
 */
class AidLinkPreferences private constructor(context: Context) {

    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    private val _roleFlow = MutableStateFlow(getUserRole())
    val roleFlow: StateFlow<UserRole> = _roleFlow.asStateFlow()

    private val _hiddenChatPeersFlow = MutableStateFlow(getHiddenChatPeers())
    val hiddenChatPeersFlow: StateFlow<Set<String>> = _hiddenChatPeersFlow.asStateFlow()

    private val _everyoneChatNotificationsFlow = MutableStateFlow(isEveryoneChatNotificationsEnabled())
    val everyoneChatNotificationsFlow: StateFlow<Boolean> = _everyoneChatNotificationsFlow.asStateFlow()

    private val _batterySaverFlow = MutableStateFlow(isBatterySaverEnabled())
    val batterySaverFlow: StateFlow<Boolean> = _batterySaverFlow.asStateFlow()

    private val _locationSharingFlow = MutableStateFlow(isLocationSharingEnabled())
    val locationSharingFlow: StateFlow<Boolean> = _locationSharingFlow.asStateFlow()

    fun getUserRole(): UserRole {
        val raw = prefs.getString(KEY_ROLE, null) ?: return UserRole.UNDECIDED
        return try {
            UserRole.valueOf(raw)
        } catch (_: Exception) {
            UserRole.UNDECIDED
        }
    }

    fun setUserRole(role: UserRole) {
        prefs.edit().putString(KEY_ROLE, role.name).apply()
        _roleFlow.value = role
    }

    fun recordItemReceivedAt(campId: String, itemId: String, timestampMs: Long) {
        val key = "$KEY_PREFIX_ITEM_RCV${campId.lowercase()}_$itemId"
        prefs.edit().putLong(key, timestampMs).apply()
    }

    fun getItemReceivedAt(campId: String, itemId: String): Long? {
        val key = "$KEY_PREFIX_ITEM_RCV${campId.lowercase()}_$itemId"
        val v = prefs.getLong(key, -1L)
        return if (v != -1L) v else null
    }

    fun recordCampReceivedAt(campId: String, timestampMs: Long) {
        val key = "$KEY_PREFIX_CAMP_RCV${campId.lowercase()}"
        prefs.edit().putLong(key, timestampMs).apply()
    }

    fun getCampReceivedAt(campId: String): Long? {
        val key = "$KEY_PREFIX_CAMP_RCV${campId.lowercase()}"
        val v = prefs.getLong(key, -1L)
        return if (v != -1L) v else null
    }

    fun isItemRead(campId: String, itemId: String): Boolean {
        val key = "$KEY_PREFIX_ITEM_READ${campId.lowercase()}_$itemId"
        return prefs.getBoolean(key, false)
    }

    fun markItemRead(campId: String, itemId: String) {
        val key = "$KEY_PREFIX_ITEM_READ${campId.lowercase()}_$itemId"
        prefs.edit().putBoolean(key, true).apply()
    }

    fun recordHelpOffered(targetCampId: String, targetItemId: String, quantity: Int) {
        val key = "$KEY_PREFIX_HELP_OFFERED${targetCampId.lowercase()}_$targetItemId"
        prefs.edit().putInt(key, quantity).apply()
    }

    fun getHelpOffered(targetCampId: String, targetItemId: String): Int? {
        val key = "$KEY_PREFIX_HELP_OFFERED${targetCampId.lowercase()}_$targetItemId"
        val q = prefs.getInt(key, -1)
        return if (q != -1) q else null
    }

    fun getHiddenChatPeers(): Set<String> {
        return prefs.getStringSet(KEY_HIDDEN_CHAT_PEERS, emptySet())
            ?.map { it.lowercase() }
            ?.toSet()
            ?: emptySet()
    }

    fun isChatPeerHidden(peerId: String): Boolean =
        peerId.lowercase() in getHiddenChatPeers()

    fun hideChatPeer(peerId: String) {
        val updated = getHiddenChatPeers() + peerId.lowercase()
        prefs.edit().putStringSet(KEY_HIDDEN_CHAT_PEERS, updated).apply()
        _hiddenChatPeersFlow.value = updated
    }

    fun unhideChatPeer(peerId: String) {
        val updated = getHiddenChatPeers() - peerId.lowercase()
        prefs.edit().putStringSet(KEY_HIDDEN_CHAT_PEERS, updated).apply()
        _hiddenChatPeersFlow.value = updated
    }

    fun isEveryoneChatNotificationsEnabled(): Boolean =
        prefs.getBoolean(KEY_EVERYONE_CHAT_NOTIFS, false)

    fun setEveryoneChatNotificationsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_EVERYONE_CHAT_NOTIFS, enabled).apply()
        _everyoneChatNotificationsFlow.value = enabled
    }

    fun isBatterySaverEnabled(): Boolean =
        prefs.getBoolean(KEY_BATTERY_SAVER, false)

    fun setBatterySaverEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_BATTERY_SAVER, enabled).apply()
        _batterySaverFlow.value = enabled
    }

    fun isLocationSharingEnabled(): Boolean =
        prefs.getBoolean(KEY_LOCATION_SHARING, false)

    fun setLocationSharingEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LOCATION_SHARING, enabled).apply()
        _locationSharingFlow.value = enabled
    }

    fun clearAll() {
        prefs.edit().clear().apply()
        _roleFlow.value = UserRole.UNDECIDED
        _hiddenChatPeersFlow.value = emptySet()
        _everyoneChatNotificationsFlow.value = false
        _batterySaverFlow.value = false
        _locationSharingFlow.value = false
    }

    companion object {
        private const val PREFS_NAME = "aidlink_user_prefs"
        private const val KEY_ROLE = "user_role"
        private const val KEY_PREFIX_ITEM_RCV = "rcv_item_"
        private const val KEY_PREFIX_CAMP_RCV = "rcv_camp_"
        private const val KEY_PREFIX_ITEM_READ = "read_item_"
        private const val KEY_PREFIX_HELP_OFFERED = "help_offered_"
        private const val KEY_HIDDEN_CHAT_PEERS = "hidden_chat_peers"
        private const val KEY_EVERYONE_CHAT_NOTIFS = "everyone_chat_notifs"
        private const val KEY_BATTERY_SAVER = "battery_saver"
        private const val KEY_LOCATION_SHARING = "location_sharing"

        @Volatile
        private var instance: AidLinkPreferences? = null

        fun getInstance(context: Context): AidLinkPreferences {
            return instance ?: synchronized(this) {
                instance ?: AidLinkPreferences(context).also { instance = it }
            }
        }
    }
}
