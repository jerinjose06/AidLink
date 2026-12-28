package com.bitchat.android.aidlink.notification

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
import com.bitchat.android.aidlink.domain.model.InventoryItem
import com.bitchat.android.aidlink.domain.model.ItemStatus
import com.bitchat.android.aidlink.domain.model.ItemType
import com.bitchat.android.aidlink.domain.model.Urgency
import com.bitchat.android.aidlink.ui.simple.formatUrgency
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Manages user-facing Android notifications for incoming emergency supply requests.
 *
 * Rules:
 * - Creates high-importance "Supply requests" channel with sound and vibration.
 * - Triggers on NEW need (or higher urgency update) from another camp.
 * - Suppresses own camp's items.
 * - Suppresses items older than 2 hours (catch-up bursts from historic gossip).
 * - Groups rapid bursts (<1.5s) into a single summary notification.
 */
class SupplyRequestNotifier(
    private val context: Context,
    private val localCampIdProvider: () -> String,
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() }
) {
    private val notificationManager: NotificationManager? =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

    // key = "campId:itemId", value = pair(highestSeenVersion, highestSeenUrgency)
    private val seenRequests = ConcurrentHashMap<String, Pair<Long, Urgency>>()

    private val burstCount = AtomicInteger(0)
    private var lastNotificationMs = 0L

    init {
        createNotificationChannel()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Alerts when a nearby camp urgently needs supplies"
                enableVibration(true)
                enableLights(true)
            }
            notificationManager?.createNotificationChannel(channel)
        }
    }

    fun onInboundItem(campName: String, item: InventoryItem, receivedAtMs: Long = nowMsProvider()) {
        // 1. Only notify for open shortages
        if (item.type != ItemType.SHORTAGE || item.status != ItemStatus.OPEN) {
            return
        }

        // 2. Ignore own camp requests
        val localCampId = localCampIdProvider()
        if (item.campId.equals(localCampId, ignoreCase = true)) {
            return
        }

        // 3. Stale cutoff: Ignore items older than 2 hours to avoid spam on initial sync
        val ageMs = receivedAtMs - item.lastUpdated
        if (ageMs > STALE_CUTOFF_MS) {
            Log.d(TAG, "Suppressed notification for historical item (${ageMs / 1000}s old)")
            return
        }

        // 4. Deduplicate: only notify on new version or higher urgency
        val key = "${item.campId.lowercase()}:${item.itemId}"
        val previous = seenRequests[key]
        if (previous != null) {
            val (prevVer, prevUrgency) = previous
            val higherUrgency = item.urgency.weight > prevUrgency.weight
            if (item.version <= prevVer && !higherUrgency) {
                return
            }
        }
        seenRequests[key] = Pair(item.version, item.urgency)

        // 5. Post notification (single item or burst summary)
        postNotification(campName, item, receivedAtMs)
    }

    fun onInboundSurplusMatch(campName: String, item: InventoryItem, receivedAtMs: Long = nowMsProvider()) {
        if (item.type != ItemType.SURPLUS || item.status != ItemStatus.OPEN) return
        val localCampId = localCampIdProvider()
        if (item.campId.equals(localCampId, ignoreCase = true)) return
        val ageMs = receivedAtMs - item.lastUpdated
        if (ageMs > STALE_CUTOFF_MS) return

        val key = "surplus:${item.campId.lowercase()}:${item.itemId}"
        val prev = seenRequests[key]
        if (prev != null && item.version <= prev.first) return
        seenRequests[key] = Pair(item.version, item.urgency)

        postNotificationRaw(
            title = "\uD83D\uDCE2 $campName can help!",
            body = "${item.quantity} ${item.unit.displayLabel} of ${item.itemName} available from $campName",
            notificationId = NOTIFICATION_SURPLUS_ID
        )
    }

    private fun postNotification(campName: String, item: InventoryItem, nowMs: Long) {
        val timeSinceLast = nowMs - lastNotificationMs
        lastNotificationMs = nowMs

        val (title, body) = if (timeSinceLast < BURST_WINDOW_MS) {
            val count = burstCount.incrementAndGet()
            Pair(
                "\uD83D\uDCE2 Nearby camps need supplies",
                "$count requests received from nearby camps"
            )
        } else {
            burstCount.set(1)
            val urgencyLabel = formatUrgency(item.urgency)
            Pair(
                "\uD83D\uDCE2 $campName needs ${item.itemName}",
                "${item.quantity} ${item.unit.displayLabel} • $urgencyLabel"
            )
        }

        postNotificationRaw(title, body, NOTIFICATION_ID)
    }

    private fun postNotificationRaw(title: String, body: String, notificationId: Int) {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            return
        }

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pendingIntent = PendingIntent.getActivity(context, notificationId, openIntent, flags)

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        try {
            notificationManager?.notify(notificationId, notification)
            com.bitchat.android.aidlink.debug.BatteryDiagnosticsTracker.recordNotificationPost()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to post notification: ${e.message}")
        }
    }

    fun clearSeenRequests() {
        seenRequests.clear()
        burstCount.set(0)
    }

    companion object {
        private const val TAG = "SupplyRequestNotifier"
        const val CHANNEL_ID = "aidlink_supply_requests"
        const val CHANNEL_NAME = "Supply requests"
        private const val NOTIFICATION_ID = 20002
        private const val NOTIFICATION_SURPLUS_ID = 20004
        private const val NOTIFICATION_REQ_CODE = 20003
        const val STALE_CUTOFF_MS = 2 * 3600 * 1000L // 2 hours
        const val BURST_WINDOW_MS = 1500L // 1.5 seconds
    }
}
