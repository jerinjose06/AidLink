package com.bitchat.android.aidlink.ui.simple

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.window.Dialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.aidlink.data.preferences.AidLinkPreferences
import com.bitchat.android.aidlink.data.preferences.UserRole
import com.bitchat.android.aidlink.data.repository.CampRepository
import com.bitchat.android.aidlink.data.repository.InventoryRepository
import com.bitchat.android.aidlink.domain.model.InventoryItem
import com.bitchat.android.aidlink.domain.model.ItemStatus
import com.bitchat.android.aidlink.domain.model.ItemType
import com.bitchat.android.aidlink.domain.model.Urgency
import com.bitchat.android.aidlink.mesh.InventoryBroadcastHook
import kotlinx.coroutines.launch
import java.util.UUID

object RequestsTags {
    const val EMPTY_STATE = "requests_empty_state"
    const val REQUESTS_LIST = "requests_list"
    const val CAN_HELP_DIALOG = "requests_can_help_dialog"
    const val CAN_HELP_QTY_INPUT = "requests_can_help_qty_input"
    const val CAN_HELP_SAVE_BUTTON = "requests_can_help_save_button"
    const val HELPER_INFO_DIALOG = "requests_helper_info_dialog"
    const val CAMP_DETAILS_DIALOG = "requests_camp_details_dialog"
}

@Composable
fun SimpleRequestsScreen(
    localCampId: String,
    userRole: UserRole,
    campRepository: CampRepository,
    inventoryRepository: InventoryRepository,
    broadcastHook: InventoryBroadcastHook,
    nowMsProvider: () -> Long = { System.currentTimeMillis() },
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember(context) { AidLinkPreferences.getInstance(context) }

    val allItems by inventoryRepository.observeAllItems().collectAsState(initial = emptyList())
    val allCamps by campRepository.observeAllCamps().collectAsState(initial = emptyList())
    val campsById = remember(allCamps) { allCamps.associateBy { it.campId.lowercase() } }

    val now = nowMsProvider()

    // Filter to open shortages
    val openShortages = remember(allItems, now) {
        allItems.filter { it.type == ItemType.SHORTAGE && it.status == ItemStatus.OPEN }
            .sortedWith(
                compareByDescending<InventoryItem> { it.urgency.weight }
                    .thenByDescending { prefs.getItemReceivedAt(it.campId, it.itemId) ?: it.lastUpdated }
            )
    }

    var viewingCampDetailsFor by remember { mutableStateOf<InventoryItem?>(null) }
    var helpingItem by remember { mutableStateOf<InventoryItem?>(null) }
    var showHelperGuidance by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = SimpleStrings.REQUESTS_TITLE,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold
        )

        if (openShortages.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag(RequestsTags.EMPTY_STATE),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = SimpleStrings.REQUESTS_EMPTY,
                    fontSize = 16.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag(RequestsTags.REQUESTS_LIST),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(openShortages, key = { "${it.campId}:${it.itemId}" }) { item ->
                    val isOwnCamp = item.campId.equals(localCampId, ignoreCase = true)
                    val camp = campsById[item.campId.lowercase()]
                    val campName = camp?.name ?: if (isOwnCamp) "Your Camp" else "Camp-${item.campId.take(4)}"
                    val receivedAt = prefs.getItemReceivedAt(item.campId, item.itemId) ?: item.lastUpdated
                    val timeAgo = formatTimeAgo(now - receivedAt)
                    val isRead = prefs.isItemRead(item.campId, item.itemId)

                    val matchingSurpluses = allItems.filter {
                        it.type == ItemType.SURPLUS &&
                            it.status == ItemStatus.OPEN &&
                            (it.category == item.category || it.itemName.equals(item.itemName, ignoreCase = true))
                    }.map { surplus ->
                        val giverCamp = campsById[surplus.campId.lowercase()]
                        val giverName = if (surplus.campId.equals(localCampId, ignoreCase = true)) "Your camp" else (giverCamp?.name ?: "Camp-${surplus.campId.take(4)}")
                        Pair(giverName, surplus)
                    }

                    val myOfferedQty = prefs.getHelpOffered(item.campId, item.itemId)
                        ?: matchingSurpluses.firstOrNull { it.second.campId.equals(localCampId, ignoreCase = true) }?.second?.quantity

                    RequestCard(
                        item = item,
                        campName = campName,
                        isOwnCamp = isOwnCamp,
                        timeAgo = timeAgo,
                        isUnread = !isRead && !isOwnCamp,
                        myOfferedQty = myOfferedQty,
                        matchingSurpluses = matchingSurpluses,
                        onCardClick = {
                            prefs.markItemRead(item.campId, item.itemId)
                            viewingCampDetailsFor = item
                        },
                        onCanHelpClick = {
                            prefs.markItemRead(item.campId, item.itemId)
                            if (userRole == UserRole.CAMP_HOST) {
                                helpingItem = item
                            } else {
                                showHelperGuidance = true
                            }
                        },
                        onGotSuppliesClick = {
                            scope.launch {
                                val currentTime = nowMsProvider()
                                val updated = inventoryRepository.fulfillItem(localCampId, item.itemId, currentTime)
                                if (updated != null) {
                                    prefs.recordItemReceivedAt(localCampId, updated.itemId, currentTime)
                                    broadcastHook.onItemSaved(updated)
                                }
                            }
                        }
                    )
                }
            }
        }
    }

    // Modal 1: Details of other needs from this camp
    viewingCampDetailsFor?.let { item ->
        val camp = campsById[item.campId.lowercase()]
        val campName = camp?.name ?: "Camp-${item.campId.take(4)}"
        val campNeeds = allItems.filter {
            it.campId.equals(item.campId, ignoreCase = true) &&
                it.type == ItemType.SHORTAGE &&
                it.status == ItemStatus.OPEN
        }

        Dialog(onDismissRequest = { viewingCampDetailsFor = null }) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth().padding(16.dp)
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Text(
                        text = "$campName Needs",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        campNeeds.forEach { need ->
                            Text(
                                text = "• ${need.itemName}: ${need.quantity} ${need.unit.displayLabel} (${formatUrgency(need.urgency)})",
                                fontSize = 15.sp
                            )
                        }
                    }
                    Button(
                        onClick = { viewingCampDetailsFor = null },
                        modifier = Modifier.fillMaxWidth().testTag(RequestsTags.CAMP_DETAILS_DIALOG)
                    ) {
                        Text("Close")
                    }
                }
            }
        }
    }

    // Modal 2: Host "Can help" supply offer dialog
    helpingItem?.let { targetItem ->
        val targetCamp = campsById[targetItem.campId.lowercase()]
        val targetCampName = targetCamp?.name ?: "Camp-${targetItem.campId.take(4)}"
        var qtyText by remember { mutableStateOf(targetItem.quantity.toString()) }
        var errorMsg by remember { mutableStateOf<String?>(null) }

        Dialog(onDismissRequest = { helpingItem = null }) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
                    .testTag(RequestsTags.CAN_HELP_DIALOG)
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Text(
                        text = "Offer ${targetItem.itemName}",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text("How many can your camp provide to $targetCampName? (${targetItem.unit.displayLabel})")
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, if (errorMsg != null) MaterialTheme.colorScheme.error else Color.Gray),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                    ) {
                        BasicTextField(
                            value = qtyText,
                            onValueChange = { qtyText = it; errorMsg = null },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            textStyle = TextStyle(fontSize = 18.sp, color = MaterialTheme.colorScheme.onSurface),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp)
                                .testTag(RequestsTags.CAN_HELP_QTY_INPUT)
                        )
                    }
                    errorMsg?.let {
                        Text(text = it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                    }
                    Text(
                        text = SimpleStrings.CAN_HELP_HOST_NOTE,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TextButton(
                            onClick = { helpingItem = null },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Cancel")
                        }
                        Button(
                            onClick = {
                                val qty = qtyText.toIntOrNull()
                                if (qty == null || qty <= 0) {
                                    errorMsg = "Please enter a valid number greater than 0."
                                    return@Button
                                }
                                scope.launch {
                                    val currentTime = nowMsProvider()
                                    val surplusItem = InventoryItem(
                                        itemId = UUID.randomUUID().toString(),
                                        campId = localCampId,
                                        type = ItemType.SURPLUS,
                                        category = targetItem.category,
                                        itemName = targetItem.itemName,
                                        quantity = qty,
                                        unit = targetItem.unit,
                                        urgency = Urgency.LOW,
                                        expiresAt = null,
                                        status = ItemStatus.OPEN,
                                        version = 1L,
                                        lastUpdated = currentTime
                                    )
                                    inventoryRepository.upsertIfNewer(surplusItem, currentTime)
                                    prefs.recordItemReceivedAt(localCampId, surplusItem.itemId, currentTime)
                                    prefs.recordHelpOffered(targetItem.campId, targetItem.itemId, qty)
                                    broadcastHook.onItemSaved(surplusItem)
                                    helpingItem = null
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag(RequestsTags.CAN_HELP_SAVE_BUTTON)
                        ) {
                            Text("Share Offer")
                        }
                    }
                }
            }
        }
    }

    // Modal 3: Helper "Can help" guidance dialog
    if (showHelperGuidance) {
        Dialog(onDismissRequest = { showHelperGuidance = false }) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
                    .testTag(RequestsTags.HELPER_INFO_DIALOG)
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Text(
                        text = "How to Help",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = SimpleStrings.CAN_HELP_HELPER_NOTE,
                        fontSize = 16.sp
                    )
                    Button(
                        onClick = { showHelperGuidance = false },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Got it")
                    }
                }
            }
        }
    }
}

@Composable
private fun RequestCard(
    item: InventoryItem,
    campName: String,
    isOwnCamp: Boolean,
    timeAgo: String,
    isUnread: Boolean,
    myOfferedQty: Int?,
    matchingSurpluses: List<Pair<String, InventoryItem>>,
    onCardClick: () -> Unit,
    onCanHelpClick: () -> Unit,
    onGotSuppliesClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val urgencyColor = when (item.urgency) {
        Urgency.CRITICAL -> Color(0xFFD32F2F)
        Urgency.HIGH -> Color(0xFFF57C00)
        Urgency.MEDIUM, Urgency.LOW -> Color(0xFF2E7D32)
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(
            if (isUnread) 2.dp else 1.dp,
            if (isUnread) MaterialTheme.colorScheme.primary else Color.LightGray.copy(alpha = 0.5f)
        ),
        color = if (isUnread) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.15f) else MaterialTheme.colorScheme.surface,
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onCardClick)
            .testTag("request_card_${item.campId}_${item.itemId}")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = campName,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (isUnread) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = MaterialTheme.colorScheme.error
                        ) {
                            Text(
                                text = SimpleStrings.BADGE_NEW,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                Text(
                    text = timeAgo,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Text(
                text = "${item.quantity} ${item.unit.displayLabel} of ${item.itemName}",
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold
            )

            // Section: Display matching offers if any exist
            if (matchingSurpluses.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    matchingSurpluses.forEach { (giverName, surplus) ->
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = Color(0xFFE8F5E9),
                            border = BorderStroke(1.dp, Color(0xFF2E7D32).copy(alpha = 0.6f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "✨ $giverName has ${surplus.quantity} ${surplus.unit.displayLabel} available",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFF2E7D32),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = urgencyColor.copy(alpha = 0.15f),
                    border = BorderStroke(1.dp, urgencyColor)
                ) {
                    Text(
                        text = formatUrgency(item.urgency),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = urgencyColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }

                if (isOwnCamp) {
                    val hasExternalOffer = matchingSurpluses.any { !it.second.campId.equals(item.campId, ignoreCase = true) }
                    if (hasExternalOffer) {
                        Button(
                            onClick = onGotSuppliesClick,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32)),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .heightIn(min = 44.dp)
                                .testTag("got_supplies_button_${item.campId}_${item.itemId}")
                        ) {
                            Text("Got Supplies ✓", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        }
                    } else {
                        Text(
                            text = "Waiting for responses",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    if (myOfferedQty != null) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFFE8F5E9),
                            border = BorderStroke(1.dp, Color(0xFF2E7D32))
                        ) {
                            Text(
                                text = "✓ You offered $myOfferedQty ${item.unit.displayLabel}",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF2E7D32),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                            )
                        }
                    } else {
                        Button(
                            onClick = onCanHelpClick,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .heightIn(min = 44.dp)
                                .testTag("can_help_button_${item.campId}_${item.itemId}")
                        ) {
                            Text(SimpleStrings.CAN_HELP_BUTTON, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

fun formatTimeAgo(diffMs: Long): String {
    val sec = (diffMs / 1000).coerceAtLeast(0)
    return when {
        sec < 60 -> "Just now"
        sec < 3600 -> "${sec / 60}m ago"
        sec < 86400 -> "${sec / 3600}h ago"
        else -> "${sec / 86400}d ago"
    }
}
