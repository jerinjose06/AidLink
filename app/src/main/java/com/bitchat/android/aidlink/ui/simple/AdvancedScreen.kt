package com.bitchat.android.aidlink.ui.simple

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.bitchat.android.aidlink.data.preferences.AidLinkPreferences
import com.bitchat.android.aidlink.data.preferences.UserRole
import com.bitchat.android.aidlink.data.repository.CampRepository
import com.bitchat.android.aidlink.data.repository.ExchangeRepository
import com.bitchat.android.aidlink.data.repository.InventoryRepository
import com.bitchat.android.aidlink.data.repository.SyncStateRepository
import com.bitchat.android.aidlink.map.OfflineMapRenderer
import com.bitchat.android.aidlink.security.OrganizerKeyRepository
import com.bitchat.android.aidlink.ui.campsetup.CampSetupScreen
import com.bitchat.android.aidlink.ui.dashboard.CommandDashboardScreen
import com.bitchat.android.aidlink.ui.exchanges.ExchangeListScreen
import com.bitchat.android.aidlink.ui.onboarding.AidLinkPermissionsBanner
import com.bitchat.android.aidlink.ui.security.OrganizerProvisioningScreen
import com.bitchat.android.aidlink.ui.status.MeshStatusScreen
import kotlinx.coroutines.launch

object AdvancedTags {
    const val TITLE = "advanced_title"
    const val RESET_CAMP_BUTTON = "advanced_reset_camp_button"
    const val SWITCH_ROLE_BUTTON = "advanced_switch_role_button"
    const val PANIC_WIPE_BUTTON = "advanced_panic_wipe_button"
    const val PANIC_INPUT = "advanced_panic_input"
    const val CONFIRM_PANIC_BUTTON = "advanced_confirm_panic_button"
}

@Composable
fun SimpleTopBar(
    nearbyPeersCount: Int,
    onTitleLongPress: () -> Unit,
    onSettingsClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 2.dp,
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(
                    WindowInsets.statusBars
                        .union(WindowInsets.displayCutout)
                        .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                )
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .testTag("top_bar_content_row"),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Title with 3-second long press detector; weight+ellipsis prevents colliding with pill/gear on narrow or large-font displays
            Text(
                text = "AidLink",
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onLongPress = { onTitleLongPress() }
                        )
                    }
                    .testTag("app_title_text")
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Friendly connection indicator: "Nearby phones: N"
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (nearbyPeersCount > 0) Color(0xFFE8F5E9) else Color(0xFFF5F5F5),
                    border = BorderStroke(1.dp, if (nearbyPeersCount > 0) Color(0xFF81C784) else Color.LightGray)
                ) {
                    Text(
                        text = "Nearby phones: $nearbyPeersCount",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (nearbyPeersCount > 0) Color(0xFF2E7D32) else Color.Gray,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp).testTag("top_bar_nearby_phones")
                    )
                }

                if (onSettingsClick != null) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        onClick = onSettingsClick,
                        modifier = Modifier.testTag("top_bar_settings_button")
                    ) {
                        Text(
                            text = "⚙️",
                            fontSize = 18.sp,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun AdvancedScreen(
    localCampId: String,
    campRepository: CampRepository,
    inventoryRepository: InventoryRepository,
    exchangeRepository: ExchangeRepository,
    syncStateRepository: SyncStateRepository,
    organizerKeyRepository: OrganizerKeyRepository,
    mapRenderer: OfflineMapRenderer,
    onPanicWipe: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember(context) { AidLinkPreferences.getInstance(context) }
    var showPanicDialog by remember { mutableStateOf(false) }
    var panicConfirmInput by remember { mutableStateOf("") }
    var advancedTab by remember { mutableStateOf("TOOLS") } // "TOOLS" | "MAP" | "KEYS" | "STATS"

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .safeDrawingPadding()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Advanced Tools",
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.testTag(AdvancedTags.TITLE)
            )
            Button(onClick = onClose) {
                Text("Back to Simple")
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedButton(
                onClick = { advancedTab = "TOOLS" },
                colors = if (advancedTab == "TOOLS") ButtonDefaults.outlinedButtonColors(containerColor = MaterialTheme.colorScheme.primaryContainer) else ButtonDefaults.outlinedButtonColors(),
                modifier = Modifier.weight(1f)
            ) { Text("Tools") }
            OutlinedButton(
                onClick = { advancedTab = "MAP" },
                colors = if (advancedTab == "MAP") ButtonDefaults.outlinedButtonColors(containerColor = MaterialTheme.colorScheme.primaryContainer) else ButtonDefaults.outlinedButtonColors(),
                modifier = Modifier.weight(1f)
            ) { Text("Map") }
            OutlinedButton(
                onClick = { advancedTab = "KEYS" },
                colors = if (advancedTab == "KEYS") ButtonDefaults.outlinedButtonColors(containerColor = MaterialTheme.colorScheme.primaryContainer) else ButtonDefaults.outlinedButtonColors(),
                modifier = Modifier.weight(1f)
            ) { Text("Keys") }
            OutlinedButton(
                onClick = { advancedTab = "STATS" },
                colors = if (advancedTab == "STATS") ButtonDefaults.outlinedButtonColors(containerColor = MaterialTheme.colorScheme.primaryContainer) else ButtonDefaults.outlinedButtonColors(),
                modifier = Modifier.weight(1f)
            ) { Text("Stats") }
        }

        when (advancedTab) {
            "TOOLS" -> {
                if (com.bitchat.android.BuildConfig.DEBUG) {
                    val diag by com.bitchat.android.aidlink.debug.BatteryDiagnosticsTracker.snapshot.collectAsState()
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth().testTag("advanced_battery_diagnostics")
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Battery diagnostics (Debug)", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                            Text(diag.formatOneLine(), fontSize = 12.sp)
                        }
                    }
                }
                val hasLimitedMtu by com.bitchat.android.services.AppStateStore.hasLimitedMtu.collectAsState()
                if (hasLimitedMtu) {
                    Surface(
                        color = androidx.compose.ui.graphics.Color(0xFFFFF3E0),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth().testTag("advanced_limited_mtu_warning")
                    ) {
                        Text(
                            text = "This phone connection is slow or limited",
                            fontSize = 15.sp,
                            color = androidx.compose.ui.graphics.Color(0xFF5D4037),
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
                Button(
                    onClick = {
                        scope.launch {
                            campRepository.clearAll()
                            prefs.setUserRole(UserRole.UNDECIDED)
                            onClose()
                        }
                    },
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag(AdvancedTags.RESET_CAMP_BUTTON)
                ) {
                    Text("Reset My Camp (For Demos)")
                }

                OutlinedButton(
                    onClick = {
                        prefs.setUserRole(UserRole.UNDECIDED)
                        onClose()
                    },
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag(AdvancedTags.SWITCH_ROLE_BUTTON)
                ) {
                    Text("Switch Role")
                }

                Spacer(modifier = Modifier.height(16.dp))

                Button(
                    onClick = { showPanicDialog = true },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F)),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag(AdvancedTags.PANIC_WIPE_BUTTON)
                ) {
                    Text("Panic Wipe All Data", color = Color.White, fontWeight = FontWeight.Bold)
                }
            }
            "MAP" -> {
                Box(modifier = Modifier.fillMaxWidth().height(400.dp)) {
                    CommandDashboardScreen(
                        campRepository = campRepository,
                        inventoryRepository = inventoryRepository,
                        exchangeRepository = exchangeRepository,
                        mapRenderer = mapRenderer,
                        isDebugBuild = true
                    )
                }
            }
            "KEYS" -> {
                OrganizerProvisioningScreen(repository = organizerKeyRepository)
            }
            "STATS" -> {
                MeshStatusScreen(
                    syncStateRepository = syncStateRepository,
                    organizerKeyRepository = organizerKeyRepository,
                    onPanicWipe = { showPanicDialog = true }
                )
            }
        }
    }

    if (showPanicDialog) {
        Dialog(onDismissRequest = { showPanicDialog = false }) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth().padding(8.dp)
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Text(
                        text = "Confirm Emergency Wipe",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFFD32F2F)
                    )
                    Text("This will permanently delete all stored camps, items, messages, and role settings.")
                    Text("Type WIPE below to confirm:")

                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, Color.Gray),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                    ) {
                        BasicTextField(
                            value = panicConfirmInput,
                            onValueChange = { panicConfirmInput = it },
                            textStyle = TextStyle(fontSize = 18.sp, color = MaterialTheme.colorScheme.onSurface),
                            modifier = Modifier.fillMaxWidth().padding(14.dp).testTag(AdvancedTags.PANIC_INPUT)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { showPanicDialog = false },
                            modifier = Modifier.weight(1f)
                        ) { Text("Cancel") }

                        Button(
                            onClick = {
                                if (panicConfirmInput.trim() == "WIPE") {
                                    prefs.clearAll()
                                    onPanicWipe()
                                    showPanicDialog = false
                                    onClose()
                                }
                            },
                            enabled = panicConfirmInput.trim() == "WIPE",
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F)),
                            modifier = Modifier.weight(1f).testTag(AdvancedTags.CONFIRM_PANIC_BUTTON)
                        ) { Text("Wipe All") }
                    }
                }
            }
        }
    }
}
