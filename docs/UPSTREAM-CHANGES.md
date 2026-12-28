# Upstream `bitchat-android` Changes (`f6bfceac`)

This document tracks every non-AidLink upstream file modified relative to base commit `f6bfceac` so upstream merges and battery/security audits remain transparent.

| File | Reason for Change |
|---|---|
| `app/src/main/java/com/bitchat/android/BitchatApplication.kt` | Initialize `AidLinkAppContainer` and bind `BluetoothMeshService` at startup |
| `app/src/main/java/com/bitchat/android/MainActivity.kt` | Host `AidLinkNavHost` as the primary UI instead of `ChatScreen` |
| `app/src/main/java/com/bitchat/android/mesh/BluetoothConnectionTracker.kt` | Retain scan-discovered `peerID` in `addressPeerMap` across connection setup |
| `app/src/main/java/com/bitchat/android/mesh/BluetoothGattClientManager.kt` | Request `CONNECTION_PRIORITY_HIGH`, reduce setup delays, add RSSI liveness probe, and resolve `peerID` on disconnect |
| `app/src/main/java/com/bitchat/android/mesh/BluetoothGattServerManager.kt` | Reduce connection callback delay, record `addressPeerMap` on packet write, and resolve `peerID` on disconnect |
| `app/src/main/java/com/bitchat/android/mesh/BluetoothMeshService.kt` | Wire AidLink & Everyone/Camp chat callbacks, immediate peer disconnect cleanup, and `forgetProcessedMessage` on rate limit |
| `app/src/main/java/com/bitchat/android/mesh/PacketProcessor.kt` | Dispatch `0x30`–`0x34` AidLink packet types to `handleAidLinkPacket` |
| `app/src/main/java/com/bitchat/android/mesh/SecurityManager.kt` | Require mandatory Ed25519 signatures for `0x30`–`0x34` and add `forgetProcessedMessage` |
| `app/src/main/java/com/bitchat/android/protocol/BinaryProtocol.kt` | Register `MessageType` `0x30`–`0x34` (`INVENTORY_UPDATE`, `INVENTORY_TOMBSTONE`, `EXCHANGE_PROPOSAL`, `EXCHANGE_ACK`, `CAMP_CHAT`) |
| `app/src/main/java/com/bitchat/android/protocol/PacketPayloadLimits.kt` | Cap `0x30`–`0x34` payloads at `CONTROL_BYTES` (4 KiB) |
| `app/src/main/java/com/bitchat/android/service/MeshForegroundService.kt` | Update foreground notification text to AidLink wording (`Nearby phones: N`) |
| `app/src/main/java/com/bitchat/android/services/MessageRouter.kt` | Minor routing integration for AidLink transport |
| `app/src/main/java/com/bitchat/android/services/NicknameProvider.kt` | Provide camp name or `Helper-<4hex>` fallback instead of raw 16-hex peer ID |
| `app/src/main/java/com/bitchat/android/sync/GossipSyncManager.kt` | Add separate bounded AidLink inventory (`0x30`–`0x33`), Everyone-chat, and `CAMP_CHAT` (`0x34`) caches |
| `app/src/main/java/com/bitchat/android/ui/ChatViewModel.kt` | Wire AidLink panic-wipe / peer hooks |
| `app/src/main/java/com/bitchat/android/util/AppConstants.kt` | Add `ENABLE_NOSTR = false` and `ENABLE_ADVANCED_MODE` flags |
| `app/src/main/res/xml/locales_config.xml` | Add Malayalam (`ml`) locale |
| `app/src/main/res/values*/strings.xml` | App name / launcher label updates |
