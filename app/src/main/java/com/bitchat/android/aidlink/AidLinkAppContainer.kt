package com.bitchat.android.aidlink

import android.content.Context
import com.bitchat.android.aidlink.data.local.AidLinkDatabase
import com.bitchat.android.aidlink.data.local.repository.RoomCampRepository
import com.bitchat.android.aidlink.data.local.repository.RoomExchangeRepository
import com.bitchat.android.aidlink.data.local.repository.RoomInventoryRepository
import com.bitchat.android.aidlink.data.local.repository.RoomSyncStateRepository
import com.bitchat.android.aidlink.data.preferences.AidLinkPreferences
import com.bitchat.android.aidlink.data.preferences.UserRole
import com.bitchat.android.aidlink.data.repository.CampRepository
import com.bitchat.android.aidlink.data.repository.ChatRepository
import com.bitchat.android.aidlink.data.repository.ExchangeRepository
import com.bitchat.android.aidlink.data.repository.InventoryRepository
import com.bitchat.android.aidlink.data.repository.LocationRepository
import com.bitchat.android.aidlink.data.repository.RoomChatRepository
import com.bitchat.android.aidlink.data.repository.RoomLocationRepository
import com.bitchat.android.aidlink.data.repository.SyncStateRepository
import com.bitchat.android.aidlink.location.AidLinkLocationProvider
import com.bitchat.android.aidlink.map.OfflineMapRenderer
import com.bitchat.android.aidlink.map.OsmdroidMapRenderer
import com.bitchat.android.aidlink.mesh.AidLinkCampChatBridge
import com.bitchat.android.aidlink.mesh.AidLinkEveryoneChatBridge
import com.bitchat.android.aidlink.mesh.AidLinkMeshBridge
import com.bitchat.android.aidlink.mesh.AidLinkMeshTransport
import com.bitchat.android.aidlink.mesh.InventoryBroadcastHook
import com.bitchat.android.aidlink.mesh.LocationBeaconBridge
import com.bitchat.android.aidlink.security.CampKeyRepository
import com.bitchat.android.aidlink.security.OrganizerKeyRepository
import com.bitchat.android.aidlink.security.SecureCampKeyRepository
import com.bitchat.android.aidlink.security.SecureOrganizerKeyRepository
import com.bitchat.android.aidlink.ui.MapViewModel
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.services.NicknameProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * Process-wide AidLink dependency container wiring Room repositories, [OrganizerKeyRepository],
 * [OsmdroidMapRenderer], and [AidLinkMeshBridge] to [BluetoothMeshService].
 */
class AidLinkAppContainer private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        com.bitchat.android.aidlink.debug.BatteryDiagnosticsTracker.setDebugEnabled(
            com.bitchat.android.BuildConfig.DEBUG
        )
    }

    private val database: AidLinkDatabase = AidLinkDatabase.getInstance(appContext)
    val campRepository: CampRepository = RoomCampRepository(database.campDao())
    val inventoryRepository: InventoryRepository =
        RoomInventoryRepository(database.inventoryItemDao(), database.purgedItemMarkerDao())
    val exchangeRepository: ExchangeRepository = RoomExchangeRepository(database.exchangeDao())
    val syncStateRepository: SyncStateRepository =
        RoomSyncStateRepository(database.syncStateDao(), database.peerDao())
    val chatRepository: ChatRepository = RoomChatRepository(
        dao = database.chatMessageDao(),
        tombstoneDao = database.chatTombstoneDao()
    )
    val locationRepository: LocationRepository = RoomLocationRepository(database.deviceLocationDao())
    val organizerKeyRepository: OrganizerKeyRepository = SecureOrganizerKeyRepository(appContext)
    val campKeyRepository: CampKeyRepository by lazy { SecureCampKeyRepository(appContext) }
    val mapRenderer: OfflineMapRenderer by lazy { OsmdroidMapRenderer(appContext) }

    val locationProvider: AidLinkLocationProvider by lazy {
        AidLinkLocationProvider(
            context = appContext,
            prefs = AidLinkPreferences.getInstance(appContext),
            scope = scope,
            meshServiceProvider = { boundMeshService }
        )
    }

    val locationBeaconBridge: LocationBeaconBridge by lazy {
        LocationBeaconBridge(
            locationRepository = locationRepository,
            scope = scope
        )
    }

    val mapViewModel: MapViewModel by lazy {
        MapViewModel(
            locationRepository = locationRepository,
            locationProvider = locationProvider,
            campRepository = campRepository,
            localPeerIdProvider = { boundMeshService?.myPeerID ?: "" },
            scope = scope
        )
    }
    val supplyRequestNotifier: com.bitchat.android.aidlink.notification.SupplyRequestNotifier by lazy {
        com.bitchat.android.aidlink.notification.SupplyRequestNotifier(
            context = appContext,
            localCampIdProvider = { meshBridge?.transport?.localCampId ?: "" }
        )
    }

    val chatNotifier: com.bitchat.android.aidlink.notification.ChatNotifier by lazy {
        com.bitchat.android.aidlink.notification.ChatNotifier(
            context = appContext,
            localCampIdProvider = { meshBridge?.transport?.localCampId ?: "" }
        )
    }

    private val _pendingChatNavigation = kotlinx.coroutines.flow.MutableStateFlow<com.bitchat.android.aidlink.domain.model.ChatScope?>(null)
    val pendingChatNavigation: kotlinx.coroutines.flow.StateFlow<com.bitchat.android.aidlink.domain.model.ChatScope?> = _pendingChatNavigation

    fun requestOpenChat(scope: com.bitchat.android.aidlink.domain.model.ChatScope) {
        _pendingChatNavigation.value = scope
    }

    fun consumePendingChatNavigation() {
        _pendingChatNavigation.value = null
    }

    @Volatile
    var meshBridge: AidLinkMeshBridge? = null
        private set

    @Volatile
    var everyoneChatBridge: AidLinkEveryoneChatBridge? = null
        private set

    @Volatile
    var campChatBridge: AidLinkCampChatBridge? = null
        private set

    @Volatile
    private var boundMeshService: BluetoothMeshService? = null

    fun syncLocalNicknameAndAnnounce(role: UserRole, campName: String? = null) {
        val peerId = boundMeshService?.myPeerID ?: meshBridge?.transport?.localCampId ?: "0000"
        val nick = when {
            role == UserRole.CAMP_HOST && !campName.isNullOrBlank() -> campName.trim()
            else -> "Helper-${peerId.take(4)}"
        }
        NicknameProvider.setNickname(appContext, nick)
        boundMeshService?.sendBroadcastAnnounce()
    }

    val broadcastHook: InventoryBroadcastHook = InventoryBroadcastHook { item ->
        meshBridge?.onItemSaved(item)
    }

    fun bindMeshService(meshService: BluetoothMeshService): AidLinkMeshBridge {
        val transport = object : AidLinkMeshTransport {
            override val localCampId: String get() = meshService.myPeerID
            override fun sendBroadcastAnnounce() = meshService.sendBroadcastAnnounce()
            override fun broadcastAidLinkPacket(type: MessageType, payload: ByteArray) =
                meshService.broadcastAidLinkPacket(type, payload)
            override fun seedGossipPacket(packet: BitchatPacket) =
                meshService.seedAidLinkGossipPacket(packet)
        }
        val bridge = AidLinkMeshBridge(
            transport = transport,
            campRepository = campRepository,
            inventoryRepository = inventoryRepository,
            exchangeRepository = exchangeRepository,
            syncStateRepository = syncStateRepository,
            organizerKeyRepository = organizerKeyRepository,
            scope = scope,
            onItemAccepted = { campName, item, receivedAt ->
                val prefs = com.bitchat.android.aidlink.data.preferences.AidLinkPreferences.getInstance(appContext)
                prefs.recordItemReceivedAt(item.campId, item.itemId, receivedAt)
                prefs.recordCampReceivedAt(item.campId, receivedAt)
                if (item.type == com.bitchat.android.aidlink.domain.model.ItemType.SHORTAGE) {
                    supplyRequestNotifier.onInboundItem(campName, item, receivedAt)
                } else if (item.type == com.bitchat.android.aidlink.domain.model.ItemType.SURPLUS) {
                    scope.launch {
                        try {
                            val localCampId = transport.localCampId
                            val myItems = inventoryRepository.observeCampItems(localCampId).first()
                            val hasMatchingNeed = myItems.any {
                                it.type == com.bitchat.android.aidlink.domain.model.ItemType.SHORTAGE &&
                                    it.status == com.bitchat.android.aidlink.domain.model.ItemStatus.OPEN &&
                                    (it.category == item.category || it.itemName.equals(item.itemName, ignoreCase = true))
                            }
                            if (hasMatchingNeed) {
                                supplyRequestNotifier.onInboundSurplusMatch(campName, item, receivedAt)
                            }
                        } catch (_: Exception) { }
                    }
                }
            }
        )
        meshService.onAidLinkPacketReceived = { routed ->
            runBlocking { bridge.onInboundPacketWithResult(routed) }
        }
        val chatBridge = AidLinkEveryoneChatBridge(
            localPeerIdProvider = { meshService.myPeerID },
            localSenderNameProvider = { NicknameProvider.getNickname(appContext, meshService.myPeerID) },
            isPeerVerified = { pid -> meshService.isPeerVerified(pid) },
            peerNicknameProvider = { pid -> meshService.getPeerNicknames()[pid] },
            campRepository = campRepository,
            chatRepository = chatRepository,
            sendBroadcastText = { text -> meshService.sendMessage(text) },
            scope = scope,
            onAcceptedNotification = { msg ->
                val enabled = AidLinkPreferences.getInstance(appContext).everyoneChatNotificationsFlow.value
                chatNotifier.onInboundEveryoneChat(msg, enabledByUser = enabled)
            }
        )
        meshService.onEveryoneChatPacketReceived = { routed ->
            runBlocking { chatBridge.onInboundPacket(routed) }
        }
        val privateChatBridge = AidLinkCampChatBridge(
            localPeerIdProvider = { meshService.myPeerID },
            localCampNameProvider = { NicknameProvider.getNickname(appContext, meshService.myPeerID) },
            userRoleProvider = { AidLinkPreferences.getInstance(appContext).getUserRole() },
            peerNicknameProvider = { pid -> meshService.getPeerNicknames()[pid] },
            campKeyRepository = campKeyRepository,
            campRepository = campRepository,
            chatRepository = chatRepository,
            broadcastCampChatPayload = { payload ->
                meshService.broadcastAidLinkPacket(MessageType.CAMP_CHAT, payload)
            },
            scope = scope,
            onAcceptedNotification = { msg ->
                val isCampHost = AidLinkPreferences.getInstance(appContext).getUserRole() == UserRole.CAMP_HOST
                val hasKey = campKeyRepository.currentKey() != null
                chatNotifier.onInboundCampChat(msg, isCampHost = isCampHost, hasKey = hasKey)
            }
        )
        meshService.onCampChatPacketReceived = { routed ->
            runBlocking { privateChatBridge.onInboundPacket(routed) }
        }
        // Wire LOCATION_BEACON handler
        meshService.onLocationBeaconPacketReceived = { routed ->
            locationBeaconBridge.onInboundPacket(routed)
        }
        boundMeshService = meshService
        everyoneChatBridge = chatBridge
        campChatBridge = privateChatBridge
        meshBridge = bridge
        scope.launch {
            val prefs = AidLinkPreferences.getInstance(appContext)
            val role = prefs.getUserRole()
            if (role == UserRole.CAMP_HOST) {
                val campName = campRepository.getCampOnce(meshService.myPeerID)?.name
                if (!campName.isNullOrBlank()) {
                    NicknameProvider.setNickname(appContext, campName)
                }
            } else if (role == UserRole.VOLUNTEER_HELPER) {
                NicknameProvider.setNickname(appContext, "Helper-${meshService.myPeerID.take(4)}")
            }
            runCatching {
                val now = System.currentTimeMillis()
                chatRepository.purgeOlderThan(now - 7L * 24L * 3600L * 1000L)
                chatRepository.purgeExpiredTombstones(now)
            }
        }
        scope.launch {
            runCatching {
                bridge.seedGossipFromDatabase { pkt -> meshService.signPacketForAidLink(pkt) }
            }
        }
        // Mirror live BLE mesh peers into AidLink's syncStateRepository
        scope.launch {
            try {
                // Reset persisted connected flags on startup so stale peers don't linger
                runCatching {
                    val initial = syncStateRepository.observePeers().first()
                    initial.forEach { if (it.isConnected) syncStateRepository.upsertPeer(it.copy(isConnected = false)) }
                }
                com.bitchat.android.services.AppStateStore.peers.collect { peerIds ->
                    val now = System.currentTimeMillis()
                    val activeSet = peerIds.toSet()
                    peerIds.forEach { pid ->
                        val nick = meshService.getPeerNicknames()[pid] ?: pid.take(8)
                        val rssi = meshService.getPeerRSSI()[pid] ?: -60
                        syncStateRepository.upsertPeer(
                            com.bitchat.android.aidlink.domain.model.PeerSummary(
                                peerId = pid,
                                nickname = nick,
                                lastSeen = now,
                                hopCount = 1,
                                isConnected = true
                            )
                        )
                    }
                    // Mark disconnected peers as isConnected = false
                    runCatching {
                        val existing = syncStateRepository.observePeers().first()
                        existing.forEach { p ->
                            if (p.peerId !in activeSet && p.isConnected) {
                                syncStateRepository.upsertPeer(p.copy(isConnected = false))
                            }
                        }
                    }
                }
            } catch (_: Exception) { }
        }
        return bridge
    }

    companion object {
        @Volatile
        private var instance: AidLinkAppContainer? = null

        fun getInstance(context: Context): AidLinkAppContainer {
            return instance ?: synchronized(this) {
                instance ?: AidLinkAppContainer(context).also { instance = it }
            }
        }
    }
}
