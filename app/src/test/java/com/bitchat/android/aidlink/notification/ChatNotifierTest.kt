package com.bitchat.android.aidlink.notification

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import com.bitchat.android.aidlink.domain.model.ChatMessage
import com.bitchat.android.aidlink.domain.model.ChatScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChatNotifierTest {

    private lateinit var context: Context
    private val posted = mutableListOf<Pair<Int, Notification>>()
    private var nowMs = 1_764_000_000_000L

    @Before
    fun setup() {
        context = RuntimeEnvironment.getApplication()
        posted.clear()
        nowMs = 1_764_000_000_000L
    }

    private fun newNotifier(localId: String = "cccc000000000003"): ChatNotifier {
        return ChatNotifier(
            context = context,
            localCampIdProvider = { localId },
            nowMsProvider = { nowMs },
            notificationPoster = { id, notif -> posted.add(id to notif) }
        )
    }

    @Test
    fun campChat_notifiesOnlyKeyHoldingCampHosts_andUsesGenericLockScreenText() {
        val notifier = newNotifier()
        val secretText = "Secret generator fuel at East Gate"
        val msg = ChatMessage(
            id = "camp_abcd_0001",
            scope = ChatScope.CAMPS_ONLY,
            senderPeerId = "aaaa000000000001",
            senderName = "River Camp",
            text = secretText,
            sentAt = nowMs - 5_000L,
            receivedAt = nowMs,
            isMine = false,
            isRead = false,
            keyId = "ABCD"
        )

        // Helper is NEVER notified
        notifier.onInboundCampChat(msg, isCampHost = false, hasKey = false)
        assertEquals(0, posted.size)

        // Camp without key is NEVER notified
        notifier.onInboundCampChat(msg, isCampHost = true, hasKey = false)
        assertEquals(0, posted.size)

        // Own message is NEVER notified
        notifier.onInboundCampChat(msg.copy(isMine = true), isCampHost = true, hasKey = true)
        assertEquals(0, posted.size)

        // Key-holding camp host IS notified with private text & generic lock-screen publicVersion
        notifier.onInboundCampChat(msg, isCampHost = true, hasKey = true)
        assertEquals(1, posted.size)
        val (id, notif) = posted[0]
        assertEquals(ChatNotifier.NOTIFICATION_CAMP_CHAT_ID, id)
        assertEquals(ChatNotifier.CHANNEL_ID, notif.channelId)
        assertTrue(ChatNotifier.CHANNEL_ID != SupplyRequestNotifier.CHANNEL_ID)
        assertEquals("Camp chat: River Camp", notif.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(secretText, notif.extras.getString(Notification.EXTRA_TEXT))

        val pub = notif.publicVersion
        assertNotNull(pub)
        val pubText = pub!!.extras.getString(Notification.EXTRA_TEXT) ?: ""
        val pubTitle = pub.extras.getString(Notification.EXTRA_TITLE) ?: ""
        assertEquals("New message from a camp", pubText)
        assertFalse(pubText.contains("East Gate"))
        assertFalse(pubTitle.contains("River Camp"))

        // Duplicate message is suppressed
        notifier.onInboundCampChat(msg, isCampHost = true, hasKey = true)
        assertEquals(1, posted.size)
    }

    @Test
    fun campChat_groupsBursts_andSummarizesOldCatchUpMessages() {
        val notifier = newNotifier()
        val m1 = ChatMessage("m1", ChatScope.CAMPS_ONLY, "aaaa1111", "Camp A", "Hi 1", nowMs - 1000L, nowMs, false, false)
        val m2 = ChatMessage("m2", ChatScope.CAMPS_ONLY, "bbbb2222", "Camp B", "Hi 2", nowMs - 500L, nowMs, false, false)
        notifier.onInboundCampChat(m1, isCampHost = true, hasKey = true, nowMs = nowMs)
        notifier.onInboundCampChat(m2, isCampHost = true, hasKey = true, nowMs = nowMs + 500L)

        assertEquals(2, posted.size)
        assertEquals("2 new messages from camps", posted[1].second.extras.getString(Notification.EXTRA_TEXT))

        // Catch-up > 2 hours old is summarized, never spams plaintext
        val old = ChatMessage("m3", ChatScope.CAMPS_ONLY, "aaaa1111", "Camp A", "Old secret", nowMs - 3 * 3600 * 1000L, nowMs, false, false)
        notifier.onInboundCampChat(old, isCampHost = true, hasKey = true, nowMs = nowMs + 5_000L)
        assertEquals(3, posted.size)
        val catchUpText = posted[2].second.extras.getString(Notification.EXTRA_TEXT) ?: ""
        assertTrue(catchUpText.contains("while you were away"))
        assertFalse(catchUpText.contains("Old secret"))
    }

    @Test
    fun everyoneChat_respectsToggle_andCreatesDistinctChannel() {
        val notifier = newNotifier()
        val msg = ChatMessage("e1", ChatScope.EVERYONE, "aaaa1111", "Helper", "Hello all", nowMs - 1000L, nowMs, false, false)

        // Disabled by default
        notifier.onInboundEveryoneChat(msg, enabledByUser = false)
        assertEquals(0, posted.size)

        // Enabled
        notifier.onInboundEveryoneChat(msg, enabledByUser = true)
        assertEquals(1, posted.size)
        assertEquals(ChatNotifier.NOTIFICATION_EVERYONE_CHAT_ID, posted[0].first)
        assertEquals("New public chat message", posted[0].second.extras.getString(Notification.EXTRA_TEXT))

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            assertNotNull(nm.getNotificationChannel(ChatNotifier.CHANNEL_ID))
        }
    }
}
