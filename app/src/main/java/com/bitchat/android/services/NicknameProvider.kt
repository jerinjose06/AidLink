package com.bitchat.android.services

import android.content.Context
import com.bitchat.android.aidlink.data.preferences.AidLinkPreferences
import com.bitchat.android.aidlink.data.preferences.UserRole
import com.bitchat.android.ui.DataManager

/**
 * Provides current user's nickname for announcements and leave messages.
 * For AidLink: Camp hosts announce their camp name; helpers announce "Helper-<shortId>".
 */
object NicknameProvider {
    fun getNickname(context: Context, myPeerID: String): String {
        return try {
            val appCtx = context.applicationContext
            val rawSaved = appCtx.getSharedPreferences("bitchat_prefs", Context.MODE_PRIVATE)
                .getString("nickname", null)
            if (!rawSaved.isNullOrBlank()) {
                return rawSaved
            }
            "Helper-${myPeerID.take(4)}"
        } catch (_: Exception) {
            "Helper-${myPeerID.take(4)}"
        }
    }

    fun setNickname(context: Context, nickname: String) {
        try {
            val trimmed = nickname.trim()
            if (trimmed.isNotEmpty()) {
                DataManager(context.applicationContext).saveNickname(trimmed)
                AppStateStore.setNickname(trimmed)
            }
        } catch (_: Exception) { }
    }
}
