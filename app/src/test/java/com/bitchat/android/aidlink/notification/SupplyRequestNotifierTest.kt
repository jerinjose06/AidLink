package com.bitchat.android.aidlink.notification

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bitchat.android.aidlink.domain.model.InventoryItem
import com.bitchat.android.aidlink.domain.model.ItemCategory
import com.bitchat.android.aidlink.domain.model.ItemStatus
import com.bitchat.android.aidlink.domain.model.ItemType
import com.bitchat.android.aidlink.domain.model.UnitType
import com.bitchat.android.aidlink.domain.model.Urgency
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNotificationManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SupplyRequestNotifierTest {

    private lateinit var context: Context
    private lateinit var notificationManager: NotificationManager
    private lateinit var shadowNotificationManager: ShadowNotificationManager
    private val localCampId = "0123456789abcdef"

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        shadowNotificationManager = shadowOf(notificationManager)
        notificationManager.cancelAll()
    }

    private fun createItem(
        campId: String = "fedcba9876543210",
        itemId: String = "item-1",
        type: ItemType = ItemType.SHORTAGE,
        urgency: Urgency = Urgency.CRITICAL,
        status: ItemStatus = ItemStatus.OPEN,
        version: Long = 1L,
        lastUpdated: Long = 1000L
    ) = InventoryItem(
        itemId = itemId,
        campId = campId,
        type = type,
        category = ItemCategory.WATER,
        itemName = "Drinking Water",
        quantity = 50,
        unit = UnitType.LITRE,
        urgency = urgency,
        expiresAt = null,
        status = status,
        version = version,
        lastUpdated = lastUpdated
    )

    @Test
    fun testNotifyNewShortageFromOtherCamp() {
        var currentTime = 2000L
        val notifier = SupplyRequestNotifier(
            context = context,
            localCampIdProvider = { localCampId },
            nowMsProvider = { currentTime }
        )

        val item = createItem(lastUpdated = currentTime)
        notifier.onInboundItem("North Shelter", item, currentTime)

        val notifications = shadowNotificationManager.allNotifications
        assertEquals(1, notifications.size)
        val notif = notifications[0]
        val title = shadowOf(notif).contentTitle.toString()
        val text = shadowOf(notif).contentText.toString()
        assertTrue(title.contains("North Shelter needs Drinking Water"))
        assertTrue(text.contains("50 litres"))
        assertTrue(text.contains("Urgent"))
    }

    @Test
    fun testSuppressesOwnCampRequests() {
        var currentTime = 2000L
        val notifier = SupplyRequestNotifier(
            context = context,
            localCampIdProvider = { localCampId },
            nowMsProvider = { currentTime }
        )

        // Same camp as local
        val item = createItem(campId = localCampId, lastUpdated = currentTime)
        notifier.onInboundItem("My Camp", item, currentTime)

        assertEquals(0, shadowNotificationManager.allNotifications.size)
    }

    @Test
    fun testSuppressesSurplusAndFulfilled() {
        var currentTime = 2000L
        val notifier = SupplyRequestNotifier(
            context = context,
            localCampIdProvider = { localCampId },
            nowMsProvider = { currentTime }
        )

        val surplus = createItem(type = ItemType.SURPLUS, lastUpdated = currentTime)
        notifier.onInboundItem("North Shelter", surplus, currentTime)
        assertEquals(0, shadowNotificationManager.allNotifications.size)

        val fulfilled = createItem(status = ItemStatus.FULFILLED, lastUpdated = currentTime)
        notifier.onInboundItem("North Shelter", fulfilled, currentTime)
        assertEquals(0, shadowNotificationManager.allNotifications.size)
    }

    @Test
    fun testSuppressesHistoricalStaleRequests() {
        var currentTime = 10_000_000L
        val notifier = SupplyRequestNotifier(
            context = context,
            localCampIdProvider = { localCampId },
            nowMsProvider = { currentTime }
        )

        // 3 hours old (> 2 hours cutoff)
        val staleItem = createItem(lastUpdated = currentTime - (3 * 3600 * 1000L))
        notifier.onInboundItem("North Shelter", staleItem, currentTime)

        assertEquals(0, shadowNotificationManager.allNotifications.size)
    }

    @Test
    fun testDeduplicatesSameVersionUnlessUrgencyIncreases() {
        var currentTime = 2000L
        val notifier = SupplyRequestNotifier(
            context = context,
            localCampIdProvider = { localCampId },
            nowMsProvider = { currentTime }
        )

        val itemV1 = createItem(urgency = Urgency.MEDIUM, version = 1L, lastUpdated = currentTime)
        notifier.onInboundItem("North Shelter", itemV1, currentTime)
        assertEquals(1, shadowNotificationManager.allNotifications.size)

        // Duplicate delivery of V1 -> no new notification
        notifier.onInboundItem("North Shelter", itemV1, currentTime)
        assertEquals(1, shadowNotificationManager.allNotifications.size)

        // Urgency increased on same version or new version -> alerts!
        currentTime += 2000L // outside burst window
        val itemV1Higher = createItem(urgency = Urgency.CRITICAL, version = 1L, lastUpdated = currentTime)
        notifier.onInboundItem("North Shelter", itemV1Higher, currentTime)
        assertEquals(1, shadowNotificationManager.allNotifications.size) // Overwrites same notification ID
    }

    @Test
    fun testBurstGrouping() {
        var currentTime = 2000L
        val notifier = SupplyRequestNotifier(
            context = context,
            localCampIdProvider = { localCampId },
            nowMsProvider = { currentTime }
        )

        // Rapid 3 items arriving 200ms apart (burst window is 1500ms)
        val item1 = createItem(itemId = "item-1", lastUpdated = currentTime)
        notifier.onInboundItem("Camp A", item1, currentTime)

        currentTime += 200L
        val item2 = createItem(itemId = "item-2", lastUpdated = currentTime)
        notifier.onInboundItem("Camp B", item2, currentTime)

        currentTime += 200L
        val item3 = createItem(itemId = "item-3", lastUpdated = currentTime)
        notifier.onInboundItem("Camp C", item3, currentTime)

        val notifications = shadowNotificationManager.allNotifications
        assertEquals(1, notifications.size)
        val text = shadowOf(notifications[0]).contentText.toString()
        assertTrue(text.contains("3 requests received from nearby camps"))
    }

    @Test
    fun testNotifyInboundSurplusMatch() {
        var currentTime = 2000L
        val notifier = SupplyRequestNotifier(
            context = context,
            localCampIdProvider = { localCampId },
            nowMsProvider = { currentTime }
        )

        val surplus = createItem(type = ItemType.SURPLUS, lastUpdated = currentTime)
        notifier.onInboundSurplusMatch("Camp B", surplus, currentTime)

        val notifications = shadowNotificationManager.allNotifications
        assertEquals(1, notifications.size)
        val notif = notifications[0]
        val title = shadowOf(notif).contentTitle.toString()
        val text = shadowOf(notif).contentText.toString()
        assertTrue(title.contains("Camp B can help!"))
        assertTrue(text.contains("50 litres of Drinking Water available from Camp B"))
    }
}
