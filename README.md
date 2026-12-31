# AidLink — Offline Disaster Resource-Matching Mesh

[![Latest Release](https://img.shields.io/github/v/release/jerinjose06/AidLink)](https://github.com/jerinjose06/AidLink/releases/latest)
[![Platform](https://img.shields.io/badge/Platform-Android%208.0%2B-3DDC84?logo=android&logoColor=white)](https://github.com/jerinjose06/AidLink/releases/latest)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.x-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Offline First](https://img.shields.io/badge/Internet-Not%20Required-blue)](#required-permissions)

AidLink is an offline, Bluetooth Low Energy (BLE) mesh Android application forked from `bitchat-android`. It enables relief camps, field volunteers, and command coordinators to log resource shortages and surpluses, gossip inventory state across multi-hop BLE mesh links with zero internet or cellular connectivity, and compute deterministic local resource-matching suggestions on every device.

## Download

- **[Download latest APK (`AidLink v2.2.1`)](https://github.com/jerinjose06/AidLink/releases/latest)** — `app-universal-debug.apk` (Android 8.0 / API 26+).
- For offline testing: enable **Airplane Mode**, then turn **Bluetooth ON**.

## How It Works

<p align="center">
  <img src="docs/media/aidlink-demo.gif" alt="AidLink offline BLE mesh relay demo: Camp A to Helper to Camp C" width="100%" />
</p>

<p align="center">
  <img src="docs/media/aidlink-security.gif" alt="AidLink encrypted camp-only chat relay demo (AES-256-GCM)" width="100%" />
</p>

> [!NOTE]
> All physical-device radio, battery, and multi-hop mesh tests are currently **UNVERIFIED** pending physical hardware testing. See [docs/HARDWARE-TEST-PLAN.md](docs/HARDWARE-TEST-PLAN.md) and [docs/DEVICE-TEST-CHECKLIST.md](docs/DEVICE-TEST-CHECKLIST.md).

## Architecture Overview

- **Transport & Packet Layer (`bitchat` reuse)**:
  - Uses `BluetoothMeshService`, `PacketProcessor`, `SecurityManager` (Ed25519 signatures, 5-minute packet deduplication), `FragmentManager` (512 B threshold), and `GossipSyncManager` (72-hour retention, 500-record cache cap with priority eviction).
  - Battery-aware BLE scheduling (`PowerManager` / `PowerProfileResolver`): `BALANCED` steady-state priority, temporary `HIGH` boost for bulk transfers, event-driven RSSI polling, and a **Battery saver** toggle that drives real BLE scan duty cycles (`8s/32s` foreground, `12s/18s` discovery, `1s/59s` background/critical).
  - Nostr / internet relays are disabled at runtime via `AppConstants.ENABLE_NOSTR = false`.
- **AidLink Wire Protocol (`aidlink/protocol/`)**:
  - Hand-packed big-endian binary codec (`AidLinkCodec`) for `MessageType` `0x30` (`CAMP_ANNOUNCE`), `0x31` (`INVENTORY_UPDATE`), `0x32` (`EXCHANGE_PROPOSAL`), and `0x33` (`EXCHANGE_ACK`).
  - `400 B` payload cap ensures signed `BitchatPacket` frames stay at `<= 493 B` (below the `512 B` fragmentation threshold).
  - One item per `INVENTORY_UPDATE` packet, coalesced outbound broadcast (`5 min` normal / `5 s` CRITICAL cooldown), and inbound per-camp token bucket (`60` burst, `10/min` refill) with `campId == senderID` binding.
- **Persistence (`aidlink/data/`)**:
  - Room database (`AidLinkDatabase`) storing camps, inventory items, exchanges, sync states, peers, and 30-day `PurgedItemMarkerEntity` tombstones to prevent offline resurrection.
  - Deterministic Last-Writer-Wins (LWW) conflict resolution: `(version, timestamp_sec, campId)`.
- **Matching Engine (`aidlink/domain/matching/`)**:
  - Pure-Kotlin `GreedyMatchingEngine` matching normalized item names, categories, and compatible units (`UnitNormalizer`), prioritizing `CRITICAL` shortages and nearest Haversine camp distance.
  - Local `SUGGESTED` exchanges are never auto-broadcast; official exchanges require an organizer-signed `EXCHANGE_PROPOSAL`.
- **UI & Security (`aidlink/ui/`, `aidlink/security/`)**:
  - Simplified 5-tab UI (`AidLinkNavHost`): **Requests** (incoming camp needs & "Can help" offers), **My Camp** (camp host needs & offers), **Camps** (nearby camps & their needs/offers), **Chat** (**Everyone** public chat + **Camps only (private)** encrypted chat), and **Map** (offline `osmdroid` map showing GPS-located devices, direct vs. multi-hop links, and straight-line haversine distances).
  - **Map & Location Sharing**: Location sharing (`Share my location` in Settings) is **OFF by default**, uses a low-power profile (2-minute / 25 m updates), stores only the latest position per device (24-hour expiry, cleared on panic wipe), and never sends positions to the internet. GPS is inaccurate indoors and positions may be stale; display names come only from verified camp/peer records, never from the location packet.
  - Notifications (`SupplyRequestNotifier` for urgent needs/offers; `ChatNotifier` on a separate channel with generic lock-screen text for private camp chat and an opt-in Settings toggle for Everyone chat).
  - Advanced tools (3-second long-press on the `AidLink` title in debug/enabled builds): **Tools** (reset/demo/panic wipe), **Map** (`OsmdroidMapRenderer`), **Keys** (`OrganizerProvisioningScreen` with `"aidlink-org:v1:<hex>"`), and **Stats** (`MeshStatusScreen`).
  - Shared camp-network key (`SecureCampKeyRepository` in `EncryptedSharedPreferences`, shared via `"aidlink-camp:v1:<base64>"` QR/text with `FLAG_SECURE` and 4-hex network code).

## Not Built / Future Work

- **Wi-Fi Direct** transport (BLE mesh is the active transport; Wi-Fi Aware is upstream-only).
- **Free-text distress parser (NLP)** (needs/offers use structured items + categories).
- **USB-OTG export** of inventory/chat logs.
- **Organizer-approved camp delegation** (camp identity is bound to the phone's `senderID`).
- **Multiple phones per camp** (one phone per camp ID).
- **Per-member key removal** from a camp network (removing a camp requires creating/sharing a new camp network key in person).

## Build Steps

Requires **JDK 21** and Android SDK (`compileSdk = 37`, `minSdk = 26`).

```sh
# Debug APK
./gradlew :app:assembleDebug

# Unit tests
./gradlew :app:testDebugUnitTest
```

On Windows PowerShell:

```powershell
$env:JAVA_HOME = "C:\Program Files\Eclipse Adoptium\jdk-21.0.13.10002-hotspot"
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:testDebugUnitTest
```

## Required Permissions

- **Bluetooth (Android 12+)**: `BLUETOOTH_SCAN`, `BLUETOOTH_ADVERTISE`, `BLUETOOTH_CONNECT` for BLE mesh discovery and GATT transport.
- **Location**: `ACCESS_FINE_LOCATION` (and `ACCESS_COARSE_LOCATION`) for BLE scanning on older Android versions and optional GNSS camp coordinates.
- **Notifications**: `POST_NOTIFICATIONS` (Android 13+) for the foreground mesh service notification.
- **Nearby Wi-Fi (Android 13+)**: `NEARBY_WIFI_DEVICES` if Wi-Fi Aware transport is enabled.
- **Battery Optimization Exemption**: Recommended so Android Doze does not suspend background BLE relay.

## Offline Demo Script (Debug Builds)

1. Install the debug APK and complete onboarding + BLE/location permissions (`Settings` -> `Permissions & Mesh Setup` if needed).
2. Open **Settings -> Camp Setup**, enter a synthetic camp name (e.g., `Camp Alpha`), tap **Use Current GPS** or enter synthetic coordinates (e.g., `10.0000, 76.0000`), and save.
3. Open **Dashboard** and tap **Load Demo Data (Debug Only)** to seed 2 synthetic camps (`DEMO Camp Alpha`, `DEMO Camp Beta`) and 2 inventory items locally (not broadcast).
4. Inspect the **Dashboard** summary card, category/camp filters, and map markers.
5. Open **Exchanges** to view computed `SUGGESTED` matches, tap **Accept** or **Mark Delivered** (updates local inventory version and broadcasts the inventory change), and verify **Mesh** status counters.

## Known Limitations

- **Physical Mesh Unverified**: Multi-phone BLE hop propagation and latency are not yet fully benchmarked on physical hardware (initial BLE discovery and >1-hour battery endurance were user-confirmed on real phones).
- **Everyone Chat Catch-Up Window**: Everyone chat has a separate bounded gossip retention of 1 hour / 200 messages (independent of upstream `messages` and AidLink inventory); phones that join after 1 hour or outside the 200-message cap may miss earlier Everyone-chat messages. Both Everyone and Camps-only chats enforce a 240-byte UTF-8 limit per message so frames never fragment over BLE.
- **Unit Suite Baseline**: Clean upstream `f6bfceac` has 29 pre-existing Robolectric/Windows unit test failures documented in [docs/KNOWN-TEST-FAILURES.md](docs/KNOWN-TEST-FAILURES.md).
- **Network Permissions in Manifest**: `INTERNET` / `ACCESS_NETWORK_STATE` remain declared in the base manifest; Nostr traffic is gated off via `AppConstants.ENABLE_NOSTR = false`, pending a dedicated offline-only manifest variant and runtime StrictMode/network-profiler verification.
- **Offline Map Tiles**: If no `.mbtiles`/`.zip`/`.sqlite` raster archive is placed in `AidLink/maps/` or selected via SAF, `OsmdroidMapRenderer` falls back to an offline coordinate grid.
