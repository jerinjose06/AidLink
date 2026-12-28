package com.bitchat.android.aidlink.ui.exchanges

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bitchat.android.aidlink.data.repository.CampRepository
import com.bitchat.android.aidlink.data.repository.ExchangeRepository
import com.bitchat.android.aidlink.data.repository.InventoryRepository
import com.bitchat.android.aidlink.domain.matching.Haversine
import com.bitchat.android.aidlink.domain.matching.MatchingResult
import com.bitchat.android.aidlink.domain.matching.ObserveMatchingSuggestionsUseCase
import com.bitchat.android.aidlink.domain.model.ExchangeStatus
import com.bitchat.android.aidlink.domain.model.ItemStatus
import com.bitchat.android.aidlink.domain.model.ItemType
import com.bitchat.android.aidlink.mesh.InventoryBroadcastHook
import com.bitchat.android.aidlink.mesh.NoOpInventoryBroadcastHook
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun ExchangeListScreen(
    localCampId: String,
    campRepository: CampRepository,
    inventoryRepository: InventoryRepository,
    exchangeRepository: ExchangeRepository,
    broadcastHook: InventoryBroadcastHook = NoOpInventoryBroadcastHook,
    nowMsProvider: () -> Long = { System.currentTimeMillis() },
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val camps by campRepository.observeAllCamps().collectAsState(initial = emptyList())
    val campById = remember(camps) { camps.associateBy { it.campId } }
    val matchingUseCase = remember(campRepository, inventoryRepository, exchangeRepository) {
        ObserveMatchingSuggestionsUseCase(campRepository, inventoryRepository, exchangeRepository, clockMs = nowMsProvider)
    }
    val matchingResult by matchingUseCase().collectAsState(
        initial = MatchingResult(emptyList(), emptyList(), emptyList())
    )
    var rejectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    val visibleExchanges = remember(matchingResult, rejectedIds) {
        matchingResult.suggestedExchanges.filterNot { it.exchangeId in rejectedIds }
    }

    Column(
        modifier = modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Suggested & Official Exchanges",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )

        if (visibleExchanges.isEmpty()) {
            Text(
                text = "No matching exchanges available yet.",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("exchanges_empty_text")
            )
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(visibleExchanges, key = { it.exchangeId }) { ex ->
                    val fromCamp = campById[ex.fromCampId]
                    val toCamp = campById[ex.toCampId]
                    val distKm = if (fromCamp != null && toCamp != null) {
                        Haversine.distanceKm(fromCamp.lat, fromCamp.lon, toCamp.lat, toCamp.lon)
                    } else null
                    val isStale = ex.fromCampId in matchingResult.staleSourceCampIds ||
                        ex.toCampId in matchingResult.staleSourceCampIds

                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, if (ex.isOfficial) Color(0xFF1976D2) else Color.Gray),
                        modifier = Modifier.fillMaxWidth().testTag("exchange_card_${ex.exchangeId}")
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = if (ex.isOfficial) "OFFICIAL" else ex.status.name,
                                    color = if (ex.isOfficial) Color(0xFF1976D2) else MaterialTheme.colorScheme.secondary,
                                    fontWeight = FontWeight.Bold
                                )
                                distKm?.let {
                                    Text(String.format(Locale.US, "%.1f km", it))
                                }
                            }
                            Text(
                                text = "${fromCamp?.name ?: ex.fromCampId.take(6)} -> ${toCamp?.name ?: ex.toCampId.take(6)}",
                                fontWeight = FontWeight.Bold
                            )
                            Text("${ex.quantity} × ${ex.itemName} (${ex.category.name})")
                            if (isStale) {
                                Text(
                                    text = "WARNING: Stale camp data (>12h)",
                                    color = Color(0xFFD32F2F),
                                    fontWeight = FontWeight.SemiBold
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (ex.status == ExchangeStatus.SUGGESTED) {
                                    Button(
                                        onClick = {
                                            scope.launch {
                                                exchangeRepository.upsertIfNewer(ex.copy(status = ExchangeStatus.ACCEPTED))
                                            }
                                        },
                                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                                            .testTag("accept_exchange_${ex.exchangeId}")
                                    ) { Text("Accept") }

                                    OutlinedButton(
                                        onClick = { rejectedIds = rejectedIds + ex.exchangeId },
                                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                                            .testTag("reject_exchange_${ex.exchangeId}")
                                    ) { Text("Reject") }
                                }
                                if (ex.status != ExchangeStatus.DONE) {
                                    Button(
                                        onClick = {
                                            scope.launch {
                                                val now = nowMsProvider()
                                                // Reduce or tombstone our own camp's matching surplus/shortage
                                                val localItems = inventoryRepository.observeCampItems(localCampId).first()
                                                val targetType = if (localCampId == ex.fromCampId) ItemType.SURPLUS else ItemType.SHORTAGE
                                                val matchingItem = localItems.firstOrNull {
                                                    it.status == ItemStatus.OPEN && it.type == targetType && it.category == ex.category
                                                }
                                                if (matchingItem != null) {
                                                    val remaining = matchingItem.quantity - ex.quantity
                                                    val updated = if (remaining <= 0) {
                                                        inventoryRepository.fulfillItem(localCampId, matchingItem.itemId, now)
                                                    } else {
                                                        val v = inventoryRepository.nextVersionForCamp(localCampId).getOrNull() ?: (matchingItem.version + 1)
                                                        val reduced = matchingItem.copy(quantity = remaining, version = v, lastUpdated = now)
                                                        inventoryRepository.upsertIfNewer(reduced, now)
                                                        reduced
                                                    }
                                                    updated?.let { broadcastHook.onItemSaved(it) }
                                                }
                                                exchangeRepository.upsertIfNewer(ex.copy(status = ExchangeStatus.DONE, lastUpdated = now))
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32)),
                                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                                            .testTag("deliver_exchange_${ex.exchangeId}")
                                    ) { Text("Delivered") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
