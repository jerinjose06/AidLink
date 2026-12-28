package com.bitchat.android.aidlink.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.bitchat.android.BuildConfig
import com.bitchat.android.R
import com.bitchat.android.aidlink.AidLinkAppContainer
import com.bitchat.android.aidlink.data.preferences.AidLinkPreferences
import com.bitchat.android.aidlink.data.preferences.UserRole
import com.bitchat.android.aidlink.ui.onboarding.AidLinkPermissionChecker
import com.bitchat.android.aidlink.ui.onboarding.AidLinkPermissionsBanner
import com.bitchat.android.aidlink.ui.simple.AdvancedScreen
import com.bitchat.android.aidlink.ui.simple.MapScreen
import com.bitchat.android.aidlink.ui.simple.SimpleCampsScreen
import com.bitchat.android.aidlink.ui.simple.SimpleChatScreen
import com.bitchat.android.aidlink.ui.simple.SimpleMyCampScreen
import com.bitchat.android.aidlink.ui.simple.SimpleRequestsScreen
import com.bitchat.android.aidlink.ui.simple.SimpleRoleSelectionScreen
import com.bitchat.android.aidlink.ui.simple.SimpleStrings
import com.bitchat.android.aidlink.ui.simple.SimpleTopBar
import com.bitchat.android.util.AppConstants
import kotlinx.coroutines.launch

enum class SimpleTab {
    REQUESTS,
    MY_CAMP,
    CAMPS,
    CHAT,
    MAP
}

@Composable
fun AidLinkNavHost(
    localCampId: String,
    onPanicWipe: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val container = remember(context) { AidLinkAppContainer.getInstance(context) }
    val prefs = remember(context) { AidLinkPreferences.getInstance(context) }

    val userRole by prefs.roleFlow.collectAsState()
    val campKeyState by container.campKeyRepository.keyStateFlow.collectAsState()
    val hiddenChatPeers by prefs.hiddenChatPeersFlow.collectAsState()
    val everyoneNotifEnabled by prefs.everyoneChatNotificationsFlow.collectAsState()
    val batterySaverEnabled by prefs.batterySaverFlow.collectAsState()
    val locationSharingEnabled by prefs.locationSharingFlow.collectAsState()
    val mapState by container.mapViewModel.mapState.collectAsState()
    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val fine = grants[android.Manifest.permission.ACCESS_FINE_LOCATION] == true
        val coarse = grants[android.Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (fine || coarse) {
            prefs.setLocationSharingEnabled(true)
        }
    }
    LaunchedEffect(batterySaverEnabled) {
        com.bitchat.android.mesh.PowerManager.getInstance(context).setBatterySaverEnabled(batterySaverEnabled)
    }
    val unreadEveryone by container.chatRepository.observeUnreadCount(com.bitchat.android.aidlink.domain.model.ChatScope.EVERYONE).collectAsState(initial = 0)
    val unreadCamps by container.chatRepository.observeUnreadCount(com.bitchat.android.aidlink.domain.model.ChatScope.CAMPS_ONLY).collectAsState(initial = 0)
    val totalChatUnread = unreadEveryone + if (userRole == UserRole.CAMP_HOST && campKeyState.hasKey) unreadCamps else 0
    val differentNetworkCount by (container.campChatBridge?.differentNetworkCountFlow
        ?: kotlinx.coroutines.flow.MutableStateFlow(0)).collectAsState()
    val pendingChatNav by container.pendingChatNavigation.collectAsState()
    val directPeers by com.bitchat.android.services.AppStateStore.directPeers.collectAsState()
    val connectedPeersCount = directPeers.size

    var selectedTab by remember { mutableStateOf(SimpleTab.REQUESTS) }
    LaunchedEffect(selectedTab) {
        val onDiscovery = selectedTab == SimpleTab.REQUESTS ||
            selectedTab == SimpleTab.CAMPS ||
            selectedTab == SimpleTab.CHAT ||
            selectedTab == SimpleTab.MAP
        com.bitchat.android.mesh.PowerManager.getInstance(context).setOnDiscoveryScreen(onDiscovery)
    }
    var initialChatChannel by remember { mutableStateOf(com.bitchat.android.aidlink.domain.model.ChatScope.EVERYONE) }
    var isEveryoneRateLimited by remember { mutableStateOf(false) }
    var isCampsRateLimited by remember { mutableStateOf(false) }
    var inAdvancedMode by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showOnboarding by remember { mutableStateOf(!AidLinkPermissionChecker.hasAllPermissions(context)) }

    LaunchedEffect(pendingChatNav) {
        val target = pendingChatNav ?: return@LaunchedEffect
        initialChatChannel = target
        selectedTab = SimpleTab.CHAT
        container.consumePendingChatNavigation()
    }

    LaunchedEffect(isEveryoneRateLimited) {
        if (isEveryoneRateLimited) {
            kotlinx.coroutines.delay(12_000L)
            isEveryoneRateLimited = false
        }
    }

    LaunchedEffect(isCampsRateLimited) {
        if (isCampsRateLimited) {
            kotlinx.coroutines.delay(12_000L)
            isCampsRateLimited = false
        }
    }

    // 1. Mandatory Permissions Onboarding Banner
    if (showOnboarding) {
        AidLinkPermissionsBanner(onPermissionsReady = { showOnboarding = false })
        return
    }

    // 2. First-Run Role Selection (Camp Host vs Volunteer Helper)
    if (userRole == UserRole.UNDECIDED) {
        SimpleRoleSelectionScreen(
            localCampId = localCampId,
            campRepository = container.campRepository,
            onRoleSelected = { role ->
                scope.launch {
                    val camp = container.campRepository.getCampOnce(localCampId)
                    container.syncLocalNicknameAndAnnounce(role, camp?.name)
                }
                selectedTab = if (role == UserRole.CAMP_HOST) SimpleTab.MY_CAMP else SimpleTab.REQUESTS
            }
        )
        return
    }

    // 3. Advanced Screen (Gated behind 3-second long-press on AidLink title)
    val advancedAllowed = BuildConfig.DEBUG || AppConstants.ENABLE_ADVANCED_MODE
    if (inAdvancedMode && advancedAllowed) {
        AdvancedScreen(
            localCampId = localCampId,
            campRepository = container.campRepository,
            inventoryRepository = container.inventoryRepository,
            exchangeRepository = container.exchangeRepository,
            syncStateRepository = container.syncStateRepository,
            organizerKeyRepository = container.organizerKeyRepository,
            mapRenderer = container.mapRenderer,
            onPanicWipe = {
                prefs.clearAll()
                container.campKeyRepository.clear()
                container.locationProvider.clearSharedLocation()
                scope.launch {
                    container.chatRepository.clearAll()
                    container.locationRepository.clearAll()
                }
                onPanicWipe()
                inAdvancedMode = false
            },
            onClose = { inAdvancedMode = false }
        )
        return
    }

    // 4. Simplified 3-Tab Main Interface
    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
        topBar = {
            SimpleTopBar(
                nearbyPeersCount = connectedPeersCount,
                onTitleLongPress = {
                    if (advancedAllowed) {
                        inAdvancedMode = true
                    }
                },
                onSettingsClick = { showSettingsDialog = true }
            )
        },
        bottomBar = {
            NavigationBar(
                windowInsets = WindowInsets.navigationBars
                    .union(WindowInsets.displayCutout)
                    .only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
                modifier = Modifier.testTag("aidlink_bottom_bar")
            ) {
                // Tab 1: Requests
                NavigationBarItem(
                    selected = selectedTab == SimpleTab.REQUESTS,
                    onClick = { selectedTab = SimpleTab.REQUESTS },
                    icon = { Text("📢", fontSize = 20.sp) },
                    label = { Text(SimpleStrings.TAB_REQUESTS, fontWeight = FontWeight.SemiBold) },
                    modifier = Modifier.testTag("tab_requests")
                )

                // Tab 2: My Camp (Only for Camp Hosts)
                if (userRole == UserRole.CAMP_HOST) {
                    NavigationBarItem(
                        selected = selectedTab == SimpleTab.MY_CAMP,
                        onClick = { selectedTab = SimpleTab.MY_CAMP },
                        icon = { Text("🏕️", fontSize = 20.sp) },
                        label = { Text(SimpleStrings.TAB_MY_CAMP, fontWeight = FontWeight.SemiBold) },
                        modifier = Modifier.testTag("tab_my_camp")
                    )
                }

                // Tab 3: Camps
                NavigationBarItem(
                    selected = selectedTab == SimpleTab.CAMPS,
                    onClick = { selectedTab = SimpleTab.CAMPS },
                    icon = { Text("⛺", fontSize = 20.sp) },
                    label = { Text(SimpleStrings.TAB_CAMPS, fontWeight = FontWeight.SemiBold) },
                    modifier = Modifier.testTag("tab_camps")
                )

                // Tab 4: Chat
                NavigationBarItem(
                    selected = selectedTab == SimpleTab.CHAT,
                    onClick = { selectedTab = SimpleTab.CHAT },
                    icon = {
                        BadgedBox(
                            badge = {
                                if (totalChatUnread > 0) {
                                    Badge(modifier = Modifier.testTag("tab_chat_unread_badge")) {
                                        Text(totalChatUnread.toString())
                                    }
                                }
                            }
                        ) {
                            Text("💬", fontSize = 20.sp)
                        }
                    },
                    label = { Text(SimpleStrings.TAB_CHAT, fontWeight = FontWeight.SemiBold) },
                    modifier = Modifier.testTag("tab_chat")
                )

                // Tab 5: Map
                NavigationBarItem(
                    selected = selectedTab == SimpleTab.MAP,
                    onClick = { selectedTab = SimpleTab.MAP },
                    icon = { Text("🗺️", fontSize = 20.sp) },
                    label = { Text(SimpleStrings.TAB_MAP, fontWeight = FontWeight.SemiBold) },
                    modifier = Modifier.testTag("tab_map")
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                .imePadding()
        ) {
            when (selectedTab) {
                SimpleTab.MY_CAMP -> {
                    SimpleMyCampScreen(
                        localCampId = localCampId,
                        campRepository = container.campRepository,
                        inventoryRepository = container.inventoryRepository,
                        broadcastHook = container.broadcastHook,
                        nearbyPeersCount = connectedPeersCount
                    )
                }
                SimpleTab.REQUESTS -> {
                    SimpleRequestsScreen(
                        localCampId = localCampId,
                        userRole = userRole,
                        campRepository = container.campRepository,
                        inventoryRepository = container.inventoryRepository,
                        broadcastHook = container.broadcastHook
                    )
                }
                SimpleTab.CAMPS -> {
                    SimpleCampsScreen(
                        localCampId = localCampId,
                        campRepository = container.campRepository,
                        inventoryRepository = container.inventoryRepository
                    )
                }
                SimpleTab.CHAT -> {
                    SimpleChatScreen(
                        userRole = userRole,
                        campKeyState = campKeyState,
                        chatRepository = container.chatRepository,
                        hiddenPeers = hiddenChatPeers,
                        onHidePerson = { peerId -> prefs.hideChatPeer(peerId) },
                        onSendEveryone = { text ->
                            val res = container.everyoneChatBridge?.sendEveryoneMessage(text)
                            if (res is com.bitchat.android.aidlink.mesh.AidLinkEveryoneChatBridge.SendResult.RateLimited) {
                                isEveryoneRateLimited = true
                            }
                        },
                        onSendCampsOnly = { text ->
                            val res = container.campChatBridge?.sendCampMessage(text)
                            if (res is com.bitchat.android.aidlink.mesh.AidLinkCampChatBridge.SendResult.RateLimited) {
                                isCampsRateLimited = true
                            }
                        },
                        initialChannel = initialChatChannel,
                        nearbyPeersCount = connectedPeersCount,
                        differentNetworkCount = differentNetworkCount,
                        isEveryoneRateLimited = isEveryoneRateLimited,
                        isCampsRateLimited = isCampsRateLimited,
                        onCreateCampNetwork = {
                            if (userRole == UserRole.CAMP_HOST) {
                                container.campKeyRepository.createNetwork()
                            }
                        },
                        onImportCampKey = { keyBytes ->
                            if (userRole == UserRole.CAMP_HOST) {
                                container.campKeyRepository.importKey(keyBytes)
                            }
                        },
                        onGetSharePayload = {
                            if (userRole == UserRole.CAMP_HOST) {
                                container.campKeyRepository.currentKey()?.let {
                                    com.bitchat.android.aidlink.security.CampKeyShareCodec.encode(it)
                                }
                            } else null
                        }
                    )
                }
                SimpleTab.MAP -> {
                    val hasApproxOnly = container.locationProvider.hasCoarsePermission() &&
                        !container.locationProvider.hasFinePermission()
                    MapScreen(
                        mapState = mapState,
                        locationSharingEnabled = locationSharingEnabled,
                        hasApproxLocationOnly = hasApproxOnly,
                        mapTilesDir = java.io.File(context.filesDir, "AidLink/maps"),
                        onFitAll = { view ->
                            val pts = mapState.devices.map { org.osmdroid.util.GeoPoint(it.lat, it.lon) }
                            if (pts.size >= 2) {
                                val box = org.osmdroid.util.BoundingBox.fromGeoPoints(pts)
                                view.zoomToBoundingBox(box, true, 64)
                            } else if (pts.size == 1) {
                                view.controller.animateTo(pts.first())
                            }
                        }
                    )
                }
            }
        }
    }

    if (showSettingsDialog) {
        Dialog(onDismissRequest = { showSettingsDialog = false }) {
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
                        text = SimpleStrings.SETTINGS_TITLE,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = SimpleStrings.SETTINGS_EVERYONE_NOTIF,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = SimpleStrings.SETTINGS_EVERYONE_NOTIF_DESC,
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = everyoneNotifEnabled,
                            onCheckedChange = { prefs.setEveryoneChatNotificationsEnabled(it) },
                            modifier = Modifier.testTag("settings_everyone_notif_switch")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = SimpleStrings.SETTINGS_LOCATION_SHARING,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = SimpleStrings.SETTINGS_LOCATION_SHARING_DESC,
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (locationSharingEnabled &&
                                container.locationProvider.hasCoarsePermission() &&
                                !container.locationProvider.hasFinePermission()
                            ) {
                                Text(
                                    text = SimpleStrings.SETTINGS_LOCATION_SHARING_APPROX_WARNING,
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                        Switch(
                            checked = locationSharingEnabled,
                            onCheckedChange = { enabled ->
                                if (enabled && !container.locationProvider.hasCoarsePermission()) {
                                    locationPermissionLauncher.launch(
                                        arrayOf(
                                            android.Manifest.permission.ACCESS_FINE_LOCATION,
                                            android.Manifest.permission.ACCESS_COARSE_LOCATION
                                        )
                                    )
                                } else {
                                    prefs.setLocationSharingEnabled(enabled)
                                }
                            },
                            modifier = Modifier.testTag("settings_location_sharing_switch")
                        )
                    }

                    if (locationSharingEnabled || mapState.ownLocation != null) {
                        OutlinedButton(
                            onClick = {
                                prefs.setLocationSharingEnabled(false)
                                container.locationProvider.clearSharedLocation()
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                        ) {
                            Text(SimpleStrings.SETTINGS_LOCATION_CLEAR, fontSize = 16.sp)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = SimpleStrings.SETTINGS_BATTERY_SAVER,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = SimpleStrings.SETTINGS_BATTERY_SAVER_DESC,
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = batterySaverEnabled,
                            onCheckedChange = {
                                prefs.setBatterySaverEnabled(it)
                                com.bitchat.android.mesh.PowerManager.getInstance(context).setBatterySaverEnabled(it)
                            },
                            modifier = Modifier.testTag("settings_battery_saver_switch")
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            showSettingsDialog = false
                            prefs.setUserRole(UserRole.UNDECIDED)
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                    ) {
                        Text(SimpleStrings.SETTINGS_SWITCH_ROLE, fontSize = 16.sp)
                    }

                    if (hiddenChatPeers.isNotEmpty()) {
                        OutlinedButton(
                            onClick = {
                                hiddenChatPeers.forEach { prefs.unhideChatPeer(it) }
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                        ) {
                            Text(SimpleStrings.SETTINGS_UNHIDE_ALL, fontSize = 16.sp)
                        }
                    }

                    Button(
                        onClick = { showSettingsDialog = false },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                    ) {
                        Text(SimpleStrings.SETTINGS_CLOSE, fontSize = 16.sp)
                    }

                    Text(
                        text = "Version ${BuildConfig.VERSION_NAME}",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("settings_version_label")
                    )
                }
            }
        }
    }
}
