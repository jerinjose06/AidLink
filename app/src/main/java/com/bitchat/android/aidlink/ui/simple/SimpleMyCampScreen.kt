package com.bitchat.android.aidlink.ui.simple

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.bitchat.android.R
import com.bitchat.android.aidlink.data.preferences.AidLinkPreferences
import com.bitchat.android.aidlink.data.repository.CampRepository
import com.bitchat.android.aidlink.data.repository.InventoryRepository
import com.bitchat.android.aidlink.domain.model.Camp
import com.bitchat.android.aidlink.domain.model.InventoryItem
import com.bitchat.android.aidlink.domain.model.ItemCategory
import com.bitchat.android.aidlink.domain.model.ItemStatus
import com.bitchat.android.aidlink.domain.model.ItemType
import com.bitchat.android.aidlink.domain.model.UnitType
import com.bitchat.android.aidlink.domain.model.Urgency
import com.bitchat.android.aidlink.mesh.InventoryBroadcastHook
import kotlinx.coroutines.launch
import java.util.UUID

object MyCampTags {
    const val ADD_NEED_BUTTON = "my_camp_add_need"
    const val ADD_HAVE_BUTTON = "my_camp_add_have"
    const val STATUS_LINE = "my_camp_status_line"
    const val ITEM_QTY_INPUT = "my_camp_item_qty_input"
    const val SAVE_ITEM_BUTTON = "my_camp_save_item_button"
    const val NEEDS_LIST = "my_camp_needs_list"
    const val HAVES_LIST = "my_camp_haves_list"
}

data class SimpleItemPreset(
    val category: ItemCategory,
    val defaultName: String,
    val iconEmoji: String,
    val defaultUnit: UnitType
)

val PRESET_ITEMS = listOf(
    SimpleItemPreset(ItemCategory.WATER, "Drinking Water", "\uD83D\uDCA7", UnitType.LITRE),
    SimpleItemPreset(ItemCategory.FOOD, "Food Packs", "\uD83C\uDF5E", UnitType.PACKET),
    SimpleItemPreset(ItemCategory.MEDICAL, "Medicine & First Aid", "\uD83D\uDC8A", UnitType.KIT),
    SimpleItemPreset(ItemCategory.BLANKET, "Blankets", "\uD83E\uDDE3", UnitType.UNIT),
    SimpleItemPreset(ItemCategory.SHELTER, "Tents", "\u26FA", UnitType.UNIT),
    SimpleItemPreset(ItemCategory.OTHER, "Clothes", "\uD83D\uDC55", UnitType.PIECE),
    SimpleItemPreset(ItemCategory.OTHER, "Baby Items", "\uD83C\uDF7C", UnitType.UNIT),
    SimpleItemPreset(ItemCategory.FUEL, "Fuel", "\u26FD", UnitType.LITRE),
    SimpleItemPreset(ItemCategory.OTHER, "Other Supplies", "\uD83D\uDCE6", UnitType.UNIT)
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SimpleMyCampScreen(
    localCampId: String,
    campRepository: CampRepository,
    inventoryRepository: InventoryRepository,
    broadcastHook: InventoryBroadcastHook,
    nearbyPeersCount: Int,
    nowMsProvider: () -> Long = { System.currentTimeMillis() },
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember(context) { AidLinkPreferences.getInstance(context) }
    val camp by campRepository.observeCamp(localCampId).collectAsState(initial = null)
    val items by inventoryRepository.observeCampItems(localCampId).collectAsState(initial = emptyList())
    val allItems by inventoryRepository.observeAllItems().collectAsState(initial = emptyList())
    val allCamps by campRepository.observeAllCamps().collectAsState(initial = emptyList())
    val campsById = remember(allCamps) { allCamps.associateBy { it.campId.lowercase() } }

    val openItems = items.filter { it.status == ItemStatus.OPEN }
    val needs = openItems.filter { it.type == ItemType.SHORTAGE }
    val haves = openItems.filter { it.type == ItemType.SURPLUS }

    var addingType by remember { mutableStateOf<ItemType?>(null) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Camp Title Header
        Text(
            text = camp?.name ?: "My Camp",
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.headlineMedium
        )

        // Honest Wording Status Line: Never claim delivery
        val statusText = if (nearbyPeersCount > 0) {
            SimpleStrings.statusSharingActive(nearbyPeersCount)
        } else {
            SimpleStrings.STATUS_SHARING_WAITING
        }
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = if (nearbyPeersCount > 0) Color(0xFFE8F5E9) else Color(0xFFFFF3E0),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = statusText,
                fontSize = 15.sp,
                color = if (nearbyPeersCount > 0) Color(0xFF1B5E20) else Color(0xFFE65100),
                modifier = Modifier.padding(12.dp).testTag(MyCampTags.STATUS_LINE)
            )
        }

        // Section 1: What We Need
        Surface(
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, Color(0xFFD32F2F).copy(alpha = 0.5f)),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = SimpleStrings.MY_CAMP_NEEDS_TITLE,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFFD32F2F)
                )

                if (needs.isEmpty()) {
                    Text(
                        text = SimpleStrings.MY_CAMP_EMPTY_NEEDS,
                        fontSize = 16.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Column(
                        modifier = Modifier.testTag(MyCampTags.NEEDS_LIST),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        needs.forEach { item ->
                            val matchingOffers = allItems.filter {
                                it.type == ItemType.SURPLUS &&
                                    it.status == ItemStatus.OPEN &&
                                    !it.campId.equals(localCampId, ignoreCase = true) &&
                                    (it.category == item.category || it.itemName.equals(item.itemName, ignoreCase = true))
                            }.map { surplus ->
                                val giverCamp = campsById[surplus.campId.lowercase()]
                                val giverName = giverCamp?.name ?: "Camp-${surplus.campId.take(4)}"
                                Pair(giverName, surplus)
                            }
                            SimpleItemRow(
                                item = item,
                                matchingOffers = matchingOffers,
                                onFinish = {
                                    scope.launch {
                                        val now = nowMsProvider()
                                        val updated = inventoryRepository.fulfillItem(localCampId, item.itemId, now)
                                        if (updated != null) {
                                            prefs.recordItemReceivedAt(localCampId, item.itemId, now)
                                            broadcastHook.onItemSaved(updated)
                                        }
                                    }
                                }
                            )
                        }
                    }
                }

                Button(
                    onClick = { addingType = ItemType.SHORTAGE },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F)),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(MyCampTags.ADD_NEED_BUTTON)
                ) {
                    Text(SimpleStrings.MY_CAMP_ADD_NEED, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        // Section 2: What We Have
        Surface(
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, Color(0xFF2E7D32).copy(alpha = 0.5f)),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = SimpleStrings.MY_CAMP_HAVES_TITLE,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF2E7D32)
                )

                if (haves.isEmpty()) {
                    Text(
                        text = SimpleStrings.MY_CAMP_EMPTY_HAVES,
                        fontSize = 16.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Column(
                        modifier = Modifier.testTag(MyCampTags.HAVES_LIST),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        haves.forEach { item ->
                            SimpleItemRow(
                                item = item,
                                onFinish = {
                                    scope.launch {
                                        val now = nowMsProvider()
                                        val updated = inventoryRepository.fulfillItem(localCampId, item.itemId, now)
                                        if (updated != null) {
                                            prefs.recordItemReceivedAt(localCampId, item.itemId, now)
                                            broadcastHook.onItemSaved(updated)
                                        }
                                    }
                                }
                            )
                        }
                    }
                }

                Button(
                    onClick = { addingType = ItemType.SURPLUS },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32)),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(MyCampTags.ADD_HAVE_BUTTON)
                ) {
                    Text(SimpleStrings.MY_CAMP_ADD_HAVE, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    // 3-Step Add Item Flow Dialog
    addingType?.let { type ->
        SimpleAddItemDialog(
            type = type,
            onDismiss = { addingType = null },
            onSave = { preset, qty, urgency ->
                scope.launch {
                    val now = nowMsProvider()
                    val nextV = inventoryRepository.nextVersionForCamp(localCampId).getOrNull() ?: 1L
                    val newItem = InventoryItem(
                        itemId = UUID.randomUUID().toString().take(12),
                        campId = localCampId.lowercase(),
                        type = type,
                        category = preset.category,
                        itemName = preset.defaultName,
                        quantity = qty,
                        unit = preset.defaultUnit,
                        urgency = urgency,
                        expiresAt = null,
                        status = ItemStatus.OPEN,
                        version = nextV,
                        lastUpdated = now
                    )
                    inventoryRepository.upsertIfNewer(newItem, now)
                    prefs.recordItemReceivedAt(localCampId, newItem.itemId, now)
                    broadcastHook.onItemSaved(newItem)
                    addingType = null
                }
            }
        )
    }
}

@Composable
private fun SimpleItemRow(
    item: InventoryItem,
    matchingOffers: List<Pair<String, InventoryItem>> = emptyList(),
    onFinish: () -> Unit
) {
    val hasOffers = matchingOffers.isNotEmpty()

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (hasOffers) Color(0xFFE8F5E9) else MaterialTheme.colorScheme.surfaceVariant,
        border = if (hasOffers) BorderStroke(1.dp, Color(0xFF2E7D32)) else null,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.itemName,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${item.quantity} ${item.unit.displayLabel}" +
                            if (item.type == ItemType.SHORTAGE) " • ${formatUrgency(item.urgency)}" else "",
                        fontSize = 15.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (hasOffers) {
                    Button(
                        onClick = onFinish,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32)),
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.heightIn(min = 44.dp)
                    ) {
                        Text("Got Supplies ✓", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    }
                } else {
                    OutlinedButton(
                        onClick = onFinish,
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.heightIn(min = 44.dp)
                    ) {
                        Text(SimpleStrings.ITEM_ACTION_MARK_FINISHED, fontSize = 14.sp)
                    }
                }
            }

            if (hasOffers) {
                matchingOffers.forEach { (giverName, surplus) ->
                    Text(
                        text = "✨ $giverName has ${surplus.quantity} ${surplus.unit.displayLabel} available!",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFF2E7D32)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SimpleAddItemDialog(
    type: ItemType,
    onDismiss: () -> Unit,
    onSave: (preset: SimpleItemPreset, quantity: Int, urgency: Urgency) -> Unit
) {
    var selectedPreset by remember { mutableStateOf(PRESET_ITEMS[0]) }
    var quantityText by remember { mutableStateOf("10") }
    var selectedUrgency by remember { mutableStateOf(Urgency.CRITICAL) }
    var errorText by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth().padding(8.dp)
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text(
                    text = if (type == ItemType.SHORTAGE) {
                        SimpleStrings.ADD_ITEM_TITLE_NEED
                    } else {
                        SimpleStrings.ADD_ITEM_TITLE_HAVE
                    },
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold
                )

                // Step 1: Pick an item from visual grid/list
                Text(SimpleStrings.ADD_ITEM_STEP_ITEM, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    PRESET_ITEMS.forEach { preset ->
                        val isSelected = selectedPreset == preset
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent),
                            modifier = Modifier
                                .clickable { selectedPreset = preset }
                                .padding(2.dp)
                        ) {
                            Text(
                                text = "${preset.iconEmoji} ${preset.defaultName}",
                                fontSize = 15.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                            )
                        }
                    }
                }

                // Step 2: How many?
                Text(SimpleStrings.ADD_ITEM_STEP_QTY, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, Color.Gray),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                ) {
                    BasicTextField(
                        value = quantityText,
                        onValueChange = {
                            quantityText = it
                            errorText = null
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        textStyle = TextStyle(fontSize = 18.sp, color = MaterialTheme.colorScheme.onSurface),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp)
                            .testTag(MyCampTags.ITEM_QTY_INPUT)
                    )
                }

                // Step 3: Urgency (only for needs)
                if (type == ItemType.SHORTAGE) {
                    Text(SimpleStrings.ADD_ITEM_STEP_URGENCY, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        UrgencyOption(
                            label = "▲ Urgent",
                            color = Color(0xFFD32F2F),
                            selected = selectedUrgency == Urgency.CRITICAL,
                            onSelect = { selectedUrgency = Urgency.CRITICAL },
                            modifier = Modifier.weight(1f)
                        )
                        UrgencyOption(
                            label = "■ Soon",
                            color = Color(0xFFF57C00),
                            selected = selectedUrgency == Urgency.HIGH,
                            onSelect = { selectedUrgency = Urgency.HIGH },
                            modifier = Modifier.weight(1f)
                        )
                        UrgencyOption(
                            label = "● Can wait",
                            color = Color(0xFF1976D2),
                            selected = selectedUrgency == Urgency.LOW || selectedUrgency == Urgency.MEDIUM,
                            onSelect = { selectedUrgency = Urgency.LOW },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                errorText?.let {
                    Text(text = it, color = MaterialTheme.colorScheme.error, fontSize = 14.sp)
                }

                // Action buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f).heightIn(min = 52.dp)
                    ) {
                        Text("Cancel", fontSize = 16.sp)
                    }

                    Button(
                        onClick = {
                            val qty = quantityText.toIntOrNull()
                            if (qty == null || qty <= 0) {
                                errorText = "Please enter a valid number greater than 0."
                                return@Button
                            }
                            val urgency = if (type == ItemType.SHORTAGE) selectedUrgency else Urgency.LOW
                            onSave(selectedPreset, qty, urgency)
                        },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 52.dp)
                            .testTag(MyCampTags.SAVE_ITEM_BUTTON)
                    ) {
                        Text(SimpleStrings.ADD_ITEM_SAVE_BUTTON, fontSize = 16.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun UrgencyOption(
    label: String,
    color: Color,
    selected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(2.dp, if (selected) color else Color.LightGray),
        color = if (selected) color.copy(alpha = 0.15f) else Color.Transparent,
        modifier = modifier
            .clickable(onClick = onSelect)
            .heightIn(min = 48.dp)
    ) {
        Column(
            modifier = Modifier.padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = label,
                fontSize = 14.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                color = if (selected) color else MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

fun formatUrgency(urgency: Urgency): String {
    return when (urgency) {
        Urgency.CRITICAL -> "▲ Urgent"
        Urgency.HIGH -> "■ Soon"
        Urgency.MEDIUM, Urgency.LOW -> "● Can wait"
    }
}
