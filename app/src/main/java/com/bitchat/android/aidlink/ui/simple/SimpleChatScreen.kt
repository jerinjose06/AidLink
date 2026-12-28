package com.bitchat.android.aidlink.ui.simple

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.bitchat.android.aidlink.data.preferences.UserRole
import com.bitchat.android.aidlink.data.repository.ChatRepository
import com.bitchat.android.aidlink.domain.model.ChatMessage
import com.bitchat.android.aidlink.domain.model.ChatScope
import com.bitchat.android.aidlink.protocol.CampChatCodec
import com.bitchat.android.aidlink.security.CampKeyShareCodec
import com.bitchat.android.aidlink.security.CampKeyState
import kotlinx.coroutines.launch

object ChatTags {
    const val SWITCH_EVERYONE = "chat_switch_everyone"
    const val SWITCH_CAMPS_ONLY = "chat_switch_camps_only"
    const val EVERYONE_NOTICE = "chat_everyone_notice"
    const val EVERYONE_EMPTY = "chat_everyone_empty"
    const val CAMPS_EMPTY = "chat_camps_empty"
    const val CAMPS_COMING_SOON = "chat_camps_coming_soon"
    const val DIFFERENT_NETWORK_NOTICE = "chat_different_network_notice"
    const val SEND_STATUS = "chat_send_status"
    const val RATE_LIMIT_NOTICE = "chat_rate_limit_notice"
    const val MESSAGE_LIST = "chat_message_list"
    const val INPUT_FIELD = "chat_input_field"
    const val CHAR_COUNTER = "chat_char_counter"
    const val TOO_LONG_ERROR = "chat_too_long_error"
    const val SEND_BUTTON = "chat_send_button"
    const val HIDE_PERSON_PREFIX = "chat_hide_person_"
    const val UNREAD_BADGE_EVERYONE = "chat_unread_everyone"
    const val UNREAD_BADGE_CAMPS = "chat_unread_camps"
}

@Composable
fun SimpleChatScreen(
    userRole: UserRole = UserRole.VOLUNTEER_HELPER,
    campKeyState: CampKeyState = CampKeyState(hasKey = false, shortId = null),
    chatRepository: ChatRepository,
    hiddenPeers: Set<String>,
    onHidePerson: (String) -> Unit,
    onSendEveryone: (String) -> Unit,
    onSendCampsOnly: (String) -> Unit = {},
    initialChannel: ChatScope = ChatScope.EVERYONE,
    nearbyPeersCount: Int = 0,
    differentNetworkCount: Int = 0,
    isEveryoneRateLimited: Boolean = false,
    isCampsRateLimited: Boolean = false,
    onCreateCampNetwork: () -> Unit = {},
    onImportCampKey: (ByteArray) -> Unit = {},
    onGetSharePayload: () -> String? = { null },
    nowMsProvider: () -> Long = { System.currentTimeMillis() },
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    var selectedChannel by remember { mutableStateOf(initialChannel) }
    var inputText by remember { mutableStateOf("") }
    var hasSentEveryone by remember { mutableStateOf(false) }
    var hasSentCamps by remember { mutableStateOf(false) }
    var showShareConfirm by remember { mutableStateOf(false) }
    var showShareQr by remember { mutableStateOf(false) }
    var showJoinDialog by remember { mutableStateOf(false) }
    var showReplaceConfirm by remember { mutableStateOf(false) }
    var showManageCode by remember { mutableStateOf(false) }

    LaunchedEffect(initialChannel) {
        selectedChannel = initialChannel
    }

    val everyoneMessages by chatRepository.observeMessages(ChatScope.EVERYONE).collectAsState(initial = emptyList())
    val campsMessages by chatRepository.observeMessages(ChatScope.CAMPS_ONLY).collectAsState(initial = emptyList())
    val unreadEveryone by chatRepository.observeUnreadCount(ChatScope.EVERYONE).collectAsState(initial = 0)
    val unreadCamps by chatRepository.observeUnreadCount(ChatScope.CAMPS_ONLY).collectAsState(initial = 0)

    LaunchedEffect(selectedChannel, everyoneMessages.size, campsMessages.size, userRole, campKeyState.hasKey) {
        if (selectedChannel == ChatScope.EVERYONE && unreadEveryone > 0) {
            chatRepository.markScopeRead(ChatScope.EVERYONE)
        } else if (
            selectedChannel == ChatScope.CAMPS_ONLY &&
            userRole == UserRole.CAMP_HOST &&
            campKeyState.hasKey &&
            unreadCamps > 0
        ) {
            chatRepository.markScopeRead(ChatScope.CAMPS_ONLY)
        }
    }

    val visibleMessages = remember(selectedChannel, everyoneMessages, campsMessages, hiddenPeers) {
        if (selectedChannel == ChatScope.EVERYONE) {
            everyoneMessages.filterNot { it.senderPeerId.lowercase() in hiddenPeers }
        } else {
            campsMessages
        }
    }

    // Disambiguate colliding sender names across distinct senderPeerIds
    val collidingNames = remember(visibleMessages) {
        visibleMessages
            .groupBy { it.senderName.lowercase() }
            .filter { (_, msgs) -> msgs.map { it.senderPeerId.lowercase() }.distinct().size > 1 }
            .keys
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Big two-way switch: Everyone | Camps only (private)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ChannelSwitchButton(
                label = SimpleStrings.CHAT_SWITCH_EVERYONE,
                icon = "👥",
                selected = selectedChannel == ChatScope.EVERYONE,
                unreadCount = unreadEveryone,
                badgeTag = ChatTags.UNREAD_BADGE_EVERYONE,
                onClick = { selectedChannel = ChatScope.EVERYONE },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 56.dp)
                    .testTag(ChatTags.SWITCH_EVERYONE)
            )
            ChannelSwitchButton(
                label = SimpleStrings.CHAT_SWITCH_CAMPS_ONLY,
                icon = "🔒",
                selected = selectedChannel == ChatScope.CAMPS_ONLY,
                unreadCount = unreadCamps,
                badgeTag = ChatTags.UNREAD_BADGE_CAMPS,
                onClick = { selectedChannel = ChatScope.CAMPS_ONLY },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 56.dp)
                    .testTag(ChatTags.SWITCH_CAMPS_ONLY)
            )
        }

        if (selectedChannel == ChatScope.CAMPS_ONLY) {
            if (userRole != UserRole.CAMP_HOST || !campKeyState.hasKey) {
                CampsOnlyKeyGateContent(
                    userRole = userRole,
                    campKeyState = campKeyState,
                    onCreateNetwork = {
                        if (campKeyState.hasKey) showReplaceConfirm = true else onCreateCampNetwork()
                    },
                    onScanCode = { showJoinDialog = true },
                    onShareCode = { showShareConfirm = true }
                )
            } else {
                // Compact private network header + expandable key controls
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.fillMaxWidth().testTag(CampKeyTags.HAS_KEY_STATE)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = SimpleStrings.campKeyNetworkCode(campKeyState.shortId ?: "----"),
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.testTag(CampKeyTags.NETWORK_CODE_LABEL)
                            )
                            OutlinedButton(
                                onClick = { showManageCode = !showManageCode },
                                modifier = Modifier.heightIn(min = 40.dp)
                            ) {
                                Text(if (showManageCode) "Hide" else "Code", fontSize = 14.sp)
                            }
                        }
                        if (showManageCode) {
                            Button(
                                onClick = { showShareConfirm = true },
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 56.dp)
                                    .testTag(CampKeyTags.SHARE_BUTTON)
                            ) {
                                Text(SimpleStrings.CAMP_KEY_SHARE_BUTTON, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { showReplaceConfirm = true },
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 56.dp)
                                        .testTag(CampKeyTags.NEW_NETWORK_BUTTON)
                                ) {
                                    Text(SimpleStrings.CAMP_KEY_NEW_NETWORK_BUTTON, fontSize = 14.sp)
                                }
                                OutlinedButton(
                                    onClick = { showJoinDialog = true },
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 56.dp)
                                        .testTag(CampKeyTags.JOIN_OTHER_BUTTON)
                                ) {
                                    Text(SimpleStrings.CAMP_KEY_JOIN_OTHER_BUTTON, fontSize = 14.sp)
                                }
                            }
                        }
                    }
                }

                if (differentNetworkCount > 0) {
                    Surface(
                        color = Color(0xFFFFF3E0),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().testTag(ChatTags.DIFFERENT_NETWORK_NOTICE)
                    ) {
                        Text(
                            text = SimpleStrings.CHAT_DIFFERENT_NETWORK_NOTICE,
                            fontSize = 14.sp,
                            color = Color(0xFF5D4037),
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            }

            if (userRole == UserRole.CAMP_HOST) {
                if (showShareConfirm) {
                    Dialog(onDismissRequest = { showShareConfirm = false }) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surface,
                            modifier = Modifier.fillMaxWidth().padding(8.dp).testTag(CampKeyTags.SHARE_CONFIRM_DIALOG)
                        ) {
                            Column(
                                modifier = Modifier.padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Text(SimpleStrings.CAMP_KEY_SHARE_CONFIRM_TITLE, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                                Text(SimpleStrings.CAMP_KEY_SHARE_WARNING, fontSize = 16.sp)
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(
                                        onClick = { showShareConfirm = false },
                                        modifier = Modifier.weight(1f).heightIn(min = 56.dp)
                                    ) { Text("Cancel", fontSize = 16.sp) }
                                    Button(
                                        onClick = {
                                            showShareConfirm = false
                                            showShareQr = true
                                        },
                                        modifier = Modifier.weight(1f).heightIn(min = 56.dp).testTag(CampKeyTags.SHARE_CONFIRM_BUTTON)
                                    ) { Text(SimpleStrings.CAMP_KEY_SHARE_CONFIRM_BUTTON, fontSize = 16.sp) }
                                }
                            }
                        }
                    }
                }

                if (showShareQr) {
                    val payload = onGetSharePayload()
                    val shortId = campKeyState.shortId
                    if (payload != null && shortId != null) {
                        CampKeyShareDialog(
                            userRole = userRole,
                            sharePayload = payload,
                            shortId = shortId,
                            onDismiss = { showShareQr = false }
                        )
                    } else {
                        showShareQr = false
                    }
                }

                if (showJoinDialog) {
                    CampKeyJoinDialog(
                        userRole = userRole,
                        hasExistingKey = campKeyState.hasKey,
                        onImportConfirmed = onImportCampKey,
                        onDismiss = { showJoinDialog = false }
                    )
                }

                if (showReplaceConfirm) {
                    Dialog(onDismissRequest = { showReplaceConfirm = false }) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surface,
                            modifier = Modifier.fillMaxWidth().padding(8.dp).testTag(CampKeyTags.REPLACE_WARNING_DIALOG)
                        ) {
                            Column(
                                modifier = Modifier.padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Text(SimpleStrings.CAMP_KEY_NEW_NETWORK_BUTTON, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                                Text(SimpleStrings.CAMP_KEY_REPLACE_WARNING, fontSize = 16.sp, color = Color(0xFFC62828))
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(
                                        onClick = { showReplaceConfirm = false },
                                        modifier = Modifier.weight(1f).heightIn(min = 56.dp)
                                    ) { Text("Cancel", fontSize = 16.sp) }
                                    Button(
                                        onClick = {
                                            showReplaceConfirm = false
                                            onCreateCampNetwork()
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F)),
                                        modifier = Modifier.weight(1f).heightIn(min = 56.dp).testTag(CampKeyTags.REPLACE_CONFIRM_BUTTON)
                                    ) { Text(SimpleStrings.CAMP_KEY_REPLACE_CONFIRM, fontSize = 16.sp) }
                                }
                            }
                        }
                    }
                }
            }
            if (userRole != UserRole.CAMP_HOST || !campKeyState.hasKey) {
                return@Column
            }
        }

        if (selectedChannel == ChatScope.EVERYONE) {
            // Persistent public-chat warning notice (icon + text, never color alone)
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = Color(0xFFFFF8E1),
                border = BorderStroke(1.dp, Color(0xFFFFB300)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(ChatTags.EVERYONE_NOTICE)
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("⚠️", fontSize = 18.sp)
                    Text(
                        text = SimpleStrings.CHAT_EVERYONE_NOTICE,
                        fontSize = 16.sp,
                        color = Color(0xFF5D4037),
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        // Messages list
        Box(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 120.dp)
                .fillMaxWidth()
        ) {
            if (visibleMessages.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag(if (selectedChannel == ChatScope.EVERYONE) ChatTags.EVERYONE_EMPTY else ChatTags.CAMPS_EMPTY),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (selectedChannel == ChatScope.EVERYONE) SimpleStrings.CHAT_EVERYONE_EMPTY else SimpleStrings.CHAT_CAMPS_EMPTY,
                        fontSize = 18.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                val now = nowMsProvider()
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag(ChatTags.MESSAGE_LIST),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(visibleMessages, key = { it.id }) { msg ->
                        val hasCollision = msg.senderName.lowercase() in collidingNames
                        val displaySender = when {
                            msg.isMine -> "${msg.senderName} (${SimpleStrings.CHAT_YOU})"
                            hasCollision -> "${msg.senderName} (${msg.senderPeerId.take(4)})"
                            else -> msg.senderName
                        }
                        ChatBubble(
                            message = msg,
                            displaySender = displaySender,
                            timeAgo = formatTimeAgo(now - msg.receivedAt),
                            onHidePerson = if (selectedChannel == ChatScope.EVERYONE) {
                                { onHidePerson(msg.senderPeerId) }
                            } else null
                        )
                    }
                }
            }
        }

        // Honest send status line
        val showSendStatus = if (selectedChannel == ChatScope.EVERYONE) hasSentEveryone else hasSentCamps
        if (showSendStatus) {
            Text(
                text = if (nearbyPeersCount > 0) SimpleStrings.CHAT_STATUS_SHARING else SimpleStrings.CHAT_STATUS_WAITING,
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(ChatTags.SEND_STATUS)
            )
        }

        // Input area (240 UTF-8 bytes cap, same for both chats)
        val trimmedBytes = CampChatCodec.utf8ByteLength(inputText.trim())
        val currentBytes = CampChatCodec.utf8ByteLength(inputText)
        val isTooLong = currentBytes > CampChatCodec.MAX_TEXT_BYTES
        val isRateLimited = if (selectedChannel == ChatScope.EVERYONE) isEveryoneRateLimited else isCampsRateLimited
        val canSend = trimmedBytes > 0 && !isTooLong && !isRateLimited

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (isTooLong) {
                Text(
                    text = SimpleStrings.CHAT_TOO_LONG,
                    fontSize = 14.sp,
                    color = Color(0xFFC62828),
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag(ChatTags.TOO_LONG_ERROR)
                )
            }
            if (isRateLimited) {
                Text(
                    text = SimpleStrings.CHAT_RATE_LIMITED,
                    fontSize = 14.sp,
                    color = Color(0xFFE65100),
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag(ChatTags.RATE_LIMIT_NOTICE)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(
                        1.5.dp,
                        if (isTooLong) Color(0xFFC62828) else MaterialTheme.colorScheme.outline
                    ),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 56.dp)
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (inputText.isEmpty()) {
                            Text(
                                text = SimpleStrings.CHAT_INPUT_HINT,
                                fontSize = 18.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        BasicTextField(
                            value = inputText,
                            onValueChange = { inputText = it },
                            textStyle = TextStyle(
                                fontSize = 18.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag(ChatTags.INPUT_FIELD)
                        )
                    }
                }

                Button(
                    onClick = {
                        if (canSend) {
                            val toSend = inputText.trim()
                            inputText = ""
                            if (selectedChannel == ChatScope.EVERYONE) {
                                hasSentEveryone = true
                                scope.launch { onSendEveryone(toSend) }
                            } else {
                                hasSentCamps = true
                                scope.launch { onSendCampsOnly(toSend) }
                            }
                        }
                    },
                    enabled = canSend,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .heightIn(min = 56.dp)
                        .testTag(ChatTags.SEND_BUTTON)
                ) {
                    Text(
                        text = if (isRateLimited) SimpleStrings.CHAT_RATE_LIMITED else SimpleStrings.CHAT_SEND_BUTTON,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            Text(
                text = SimpleStrings.chatLettersRemaining(currentBytes, CampChatCodec.MAX_TEXT_BYTES),
                fontSize = 14.sp,
                color = if (isTooLong) Color(0xFFC62828) else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(ChatTags.CHAR_COUNTER)
            )
        }
    }
}

@Composable
private fun ChannelSwitchButton(
    label: String,
    icon: String,
    selected: Boolean,
    unreadCount: Int,
    badgeTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
        ),
        modifier = modifier.clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "$icon $label",
                fontSize = 16.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
            )
            if (unreadCount > 0) {
                Spacer(modifier = Modifier.widthIn(min = 6.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xFFD32F2F),
                    modifier = Modifier.testTag(badgeTag)
                ) {
                    Text(
                        text = unreadCount.toString(),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun CampsOnlyKeyGateContent(
    userRole: UserRole,
    campKeyState: CampKeyState,
    onCreateNetwork: () -> Unit,
    onScanCode: () -> Unit,
    onShareCode: () -> Unit
) {
    if (userRole != UserRole.CAMP_HOST) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .testTag(CampKeyTags.LOCKED_HELPER),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("🔒", fontSize = 40.sp)
                Text(
                    text = SimpleStrings.CHAT_CAMPS_LOCKED_HELPER,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        return
    }

    if (!campKeyState.hasKey) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp)
                .testTag(CampKeyTags.NO_KEY_STATE),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("🔒", fontSize = 40.sp)
            Spacer(modifier = Modifier.height(12.dp))
            Button(
                onClick = onCreateNetwork,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .testTag(CampKeyTags.CREATE_BUTTON)
            ) {
                Text(SimpleStrings.CAMP_KEY_CREATE_BUTTON, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedButton(
                onClick = onScanCode,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .testTag(CampKeyTags.SCAN_BUTTON)
            ) {
                Text(SimpleStrings.CAMP_KEY_SCAN_BUTTON, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
                .testTag(CampKeyTags.HAS_KEY_STATE),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = SimpleStrings.campKeyNetworkCode(campKeyState.shortId ?: "----"),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(16.dp).testTag(CampKeyTags.NETWORK_CODE_LABEL)
                )
            }

            Button(
                onClick = onShareCode,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .testTag(CampKeyTags.SHARE_BUTTON)
            ) {
                Text(SimpleStrings.CAMP_KEY_SHARE_BUTTON, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }

            OutlinedButton(
                onClick = onCreateNetwork,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .testTag(CampKeyTags.NEW_NETWORK_BUTTON)
            ) {
                Text(SimpleStrings.CAMP_KEY_NEW_NETWORK_BUTTON, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }

            OutlinedButton(
                onClick = onScanCode,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .testTag(CampKeyTags.JOIN_OTHER_BUTTON)
            ) {
                Text(SimpleStrings.CAMP_KEY_JOIN_OTHER_BUTTON, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }

            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = SimpleStrings.CHAT_CAMPS_COMING_NEXT,
                fontSize = 18.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(CampKeyTags.COMING_NEXT_LABEL)
            )
        }
    }
}

@Composable
private fun ChatBubble(
    message: ChatMessage,
    displaySender: String,
    timeAgo: String,
    onHidePerson: (() -> Unit)?
) {
    val bgColor = if (message.isMine) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surface
    }
    val textColor = if (message.isMine) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val senderColor = if (message.isMine) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.primary
    }
    val timeColor = if (message.isMine) {
        MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f)
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val borderColor = if (message.isMine) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (message.isMine) Alignment.End else Alignment.Start
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = bgColor,
            border = BorderStroke(1.dp, borderColor),
            modifier = Modifier.widthIn(max = 320.dp)
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = displaySender,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = senderColor
                    )
                    Spacer(modifier = Modifier.widthIn(min = 8.dp))
                    Text(
                        text = timeAgo,
                        fontSize = 13.sp,
                        color = timeColor
                    )
                }
                Text(
                    text = message.text,
                    fontSize = 18.sp,
                    color = textColor
                )
                if (!message.isMine && onHidePerson != null) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = SimpleStrings.CHAT_HIDE_PERSON,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFF5D4037),
                        modifier = Modifier
                            .clickable(onClick = onHidePerson)
                            .padding(vertical = 4.dp)
                            .testTag("${ChatTags.HIDE_PERSON_PREFIX}${message.senderPeerId}")
                    )
                }
            }
        }
    }
}
