package com.bitchat.android.aidlink.ui.simple

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.aidlink.data.preferences.AidLinkPreferences
import com.bitchat.android.aidlink.data.repository.CampRepository
import com.bitchat.android.aidlink.data.repository.InventoryRepository
import com.bitchat.android.aidlink.domain.model.Camp
import com.bitchat.android.aidlink.domain.model.InventoryItem
import com.bitchat.android.aidlink.domain.model.ItemStatus
import com.bitchat.android.aidlink.domain.model.ItemType

object CampsTags {
    const val EMPTY_STATE = "camps_empty_state"
    const val CAMPS_LIST = "camps_list"
}

private const val STALE_THRESHOLD_MS = 12 * 3600 * 1000L // 12 hours

@Composable
fun SimpleCampsScreen(
    localCampId: String,
    campRepository: CampRepository,
    inventoryRepository: InventoryRepository,
    nowMsProvider: () -> Long = { System.currentTimeMillis() },
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val prefs = remember(context) { AidLinkPreferences.getInstance(context) }

    val allCamps by campRepository.observeAllCamps().collectAsState(initial = emptyList())
    val allItems by inventoryRepository.observeAllItems().collectAsState(initial = emptyList())

    val now = nowMsProvider()

    // Sort: own camp first, then other camps by most recent update
    val sortedCamps = remember(allCamps, allItems, now) {
        allCamps.sortedWith(
            compareByDescending<Camp> { it.campId.equals(localCampId, ignoreCase = true) }
                .thenByDescending { camp ->
                    prefs.getCampReceivedAt(camp.campId) ?: camp.lastUpdated
                }
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = SimpleStrings.CAMPS_TITLE,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold
        )

        if (sortedCamps.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag(CampsTags.EMPTY_STATE),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = SimpleStrings.CAMPS_EMPTY,
                    fontSize = 16.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag(CampsTags.CAMPS_LIST),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                items(sortedCamps, key = { it.campId }) { camp ->
                    val isOwnCamp = camp.campId.equals(localCampId, ignoreCase = true)
                    val campItems = allItems.filter {
                        it.campId.equals(camp.campId, ignoreCase = true) &&
                            it.status == ItemStatus.OPEN
                    }
                    val needs = campItems.filter { it.type == ItemType.SHORTAGE }
                    val haves = campItems.filter { it.type == ItemType.SURPLUS }

                    val lastUpdate = prefs.getCampReceivedAt(camp.campId) ?: camp.lastUpdated
                    val isStale = (now - lastUpdate) > STALE_THRESHOLD_MS

                    CampSummaryCard(
                        camp = camp,
                        isOwnCamp = isOwnCamp,
                        lastUpdateAgo = formatTimeAgo(now - lastUpdate),
                        isStale = isStale,
                        needs = needs,
                        haves = haves
                    )
                }
            }
        }
    }
}

@Composable
private fun CampSummaryCard(
    camp: Camp,
    isOwnCamp: Boolean,
    lastUpdateAgo: String,
    isStale: Boolean,
    needs: List<InventoryItem>,
    haves: List<InventoryItem>,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, Color.LightGray.copy(alpha = 0.5f)),
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier
            .fillMaxWidth()
            .testTag("camp_card_${camp.campId}")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header: Name + Time + Stale indicator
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
                        text = camp.name,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (isOwnCamp) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Text(
                                text = "Your camp",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                if (isStale) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = Color(0xFFFFEBEE),
                        border = BorderStroke(1.dp, Color(0xFFD32F2F))
                    ) {
                        Text(
                            text = SimpleStrings.CAMPS_STALE_LABEL,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFFD32F2F),
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                } else {
                    Text(
                        text = "Updated $lastUpdateAgo",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Section 1: Needs
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Needs (${needs.size})",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFFD32F2F)
                )
                if (needs.isEmpty()) {
                    Text(
                        text = "No open needs",
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    needs.take(5).forEach { need ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "• ${need.itemName} (${need.quantity} ${need.unit.displayLabel})",
                                fontSize = 14.sp
                            )
                            Text(
                                text = formatUrgency(need.urgency),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFFD32F2F)
                            )
                        }
                    }
                    if (needs.size > 5) {
                        Text(
                            text = "+ ${needs.size - 5} more",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            // Section 2: Haves
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Has available (${haves.size})",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF2E7D32)
                )
                if (haves.isEmpty()) {
                    Text(
                        text = "No items shared yet",
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    haves.take(5).forEach { have ->
                        Text(
                            text = "• ${have.itemName} (${have.quantity} ${have.unit.displayLabel})",
                            fontSize = 14.sp
                        )
                    }
                    if (haves.size > 5) {
                        Text(
                            text = "+ ${haves.size - 5} more",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
}
