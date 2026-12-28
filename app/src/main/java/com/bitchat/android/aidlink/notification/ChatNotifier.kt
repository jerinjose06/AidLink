package com.bitchat.android.aidlink.notification

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.bitchat.android.MainActivity
import com.bitchat.android.R
import com.bitchat.android.aidlink.domain.model.ChatMessage
import com.bitchat.android.aidlink.domain.model.ChatScope
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/**
 * Manages notifications for AidLink's simplified Chat tabs on a dedicated channel
 * distinct from [SupplyRequestNotifier].
 *
 * Privacy & grouping rules:
 * - Camps-only (private) chat: notifies ONLY camp hosts who hold the camp key,
 *   for newly decrypted messages from OTHER camps. Lock-screen `publicVersion`
 *   is always generic ("New message from a camp") with zero message text.
 * - Helpers and camps without the key are NEVER notified for camps-only messages.
 * - Everyone chat: notifies ONLY if the user enabled the Settings toggle (default off),
 *   with generic grouped text.
 * - Historic catch-up bursts (>2h old) are summarized rather than spammed.
 */
class ChatNotifier(
    private val context: Context,
    private val localCampIdProvider: () -> String,
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() },
    private val notificationPoster: ((Int, Notification) -> Unit)? = null
) {
    private val notificationManager: NotificationManager? =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

    private val seenIds: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet())
    private val campBurstCount = AtomicInteger(0)
    private var lastCampNotifyMs = 0L
    private val campCatchUpCount = AtomicInteger(0)

    private val everyoneBurstCount = AtomicInteger(0)
    private var lastEveryoneNotifyMs = 0L

    init {
        createNotificationChannel()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Alerts for private camp chat and optional public chat messages"
                enableVibration(true)
            }
            notificationManager?.createNotificationChannel(channel)
        }
    }

    fun onInboundCampChat(
        message: ChatMessage,
        isCampHost: Boolean,
        hasKey: Boolean,
        nowMs: Long = nowMsProvider()
    ) {
        if (!isCampHost || !hasKey) return
        if (message.scope != ChatScope.CAMPS_ONLY) return
        if (message.isMine || message.senderPeerId.equals(localCampIdProvider(), ignoreCase = true)) return
        if (!recordSeenId(message.id)) return

        val ageMs = nowMs - message.sentAt
        val publicVersion = buildPublicGenericNotification(
            title = "Camp chat",
            body = "New message from a camp",
            scope = ChatScope.CAMPS_ONLY,
            notificationId = NOTIFICATION_CAMP_CHAT_ID
        )

        if (ageMs > STALE_CUTOFF_MS) {
            val count = campCatchUpCount.incrementAndGet()
            postNotification(
                notificationId = NOTIFICATION_CAMP_CHAT_ID,
                title = "Camp chat",
                body = if (count == 1) "1 message received while you were away" else "$count messages received while you were away",
                scope = ChatScope.CAMPS_ONLY,
                publicVersion = publicVersion
            )
            return
        }

        val timeSinceLast = nowMs - lastCampNotifyMs
        lastCampNotifyMs = nowMs
        val (title, body) = if (timeSinceLast < BURST_WINDOW_MS) {
            val count = campBurstCount.incrementAndGet()
            "Camp chat" to "$count new messages from camps"
        } else {
            campBurstCount.set(1)
            "Camp chat: ${message.senderName}" to message.text
        }

        postNotification(
            notificationId = NOTIFICATION_CAMP_CHAT_ID,
            title = title,
            body = body,
            scope = ChatScope.CAMPS_ONLY,
            publicVersion = publicVersion
        )
    }

    fun onInboundEveryoneChat(
        message: ChatMessage,
        enabledByUser: Boolean,
        nowMs: Long = nowMsProvider()
    ) {
        if (!enabledByUser) return
        if (message.scope != ChatScope.EVERYONE) return
        if (message.isMine || message.senderPeerId.equals(localCampIdProvider(), ignoreCase = true)) return
        if (!recordSeenId(message.id)) return

        val ageMs = nowMs - message.sentAt
        if (ageMs > STALE_CUTOFF_MS) {
            return
        }

        val timeSinceLast = nowMs - lastEveryoneNotifyMs
        lastEveryoneNotifyMs = nowMs
        val body = if (timeSinceLast < BURST_WINDOW_MS) {
            val count = everyoneBurstCount.incrementAndGet()
            "$count new public chat messages"
        } else {
            everyoneBurstCount.set(1)
            "New public chat message"
        }

        postNotification(
            notificationId = NOTIFICATION_EVERYONE_CHAT_ID,
            title = "Everyone chat",
            body = body,
            scope = ChatScope.EVERYONE,
            publicVersion = null
        )
    }

    fun clear() {
        seenIds.clear()
        campBurstCount.set(0)
        campCatchUpCount.set(0)
        everyoneBurstCount.set(0)
        lastCampNotifyMs = 0L
        lastEveryoneNotifyMs = 0L
    }

    private fun recordSeenId(id: String): Boolean {
        synchronized(seenIds) {
            if (!seenIds.add(id)) return false
            if (seenIds.size > MAX_SEEN_IDS) {
                val iter = seenIds.iterator()
                if (iter.hasNext()) {
                    iter.next()
                    iter.remove()
                }
            }
            return true
        }
    }

    private fun buildPublicGenericNotification(
        title: String,
        body: String,
        scope: ChatScope,
        notificationId: Int
    ): Notification {
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(buildOpenChatIntent(scope, notificationId))
            .build()
    }

    private fun postNotification(
        notificationId: Int,
        title: String,
        body: String,
        scope: ChatScope,
        publicVersion: Notification?
    ) {
        if (notificationPoster == null && !NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            return
        }

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(buildOpenChatIntent(scope, notificationId))

        if (publicVersion != null) {
            builder.setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            builder.setPublicVersion(publicVersion)
        }

        val notification = builder.build()
        if (notificationPoster != null) {
            notificationPoster.invoke(notificationId, notification)
            return
        }
        try {
            notificationManager?.notify(notificationId, notification)
            com.bitchat.android.aidlink.debug.BatteryDiagnosticsTracker.recordNotificationPost()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to post chat notification: ${e.message}")
        }
    }

    private fun buildOpenChatIntent(scope: ChatScope, requestCode: Int): PendingIntent {
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_CHAT, true)
            putExtra(EXTRA_CHAT_SCOPE, scope.name)
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        return PendingIntent.getActivity(context, requestCode, openIntent, flags)
    }

    companion object {
        private const val TAG = "ChatNotifier"
        const val CHANNEL_ID = "aidlink_chat_messages"
        const val CHANNEL_NAME = "Camp & Public Chat"
        const val EXTRA_OPEN_CHAT = "com.bitchat.android.aidlink.OPEN_CHAT"
        const val EXTRA_CHAT_SCOPE = "com.bitchat.android.aidlink.CHAT_SCOPE"
        const val NOTIFICATION_CAMP_CHAT_ID = 20010
        const val NOTIFICATION_EVERYONE_CHAT_ID = 20011
        const val STALE_CUTOFF_MS = 2 * 3600 * 1000L
        const val BURST_WINDOW_MS = 1500L
        private const val MAX_SEEN_IDS = 500
    }
}
