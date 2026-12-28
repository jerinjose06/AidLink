# AidLink Binary Wire Protocol Specification

All AidLink payloads travel inside `bitchat-android`'s `BitchatPacket` envelope (`BinaryProtocol`), signed with Ed25519 (excluding the `ttl` byte so relays can decrement `ttl` without invalidating signatures). All multi-byte integers are **big-endian**.

## MessageType Extensions (`BinaryProtocol.kt`)
| `MessageType` | Value | Scope |
|---|---|---|
| `INVENTORY_UPDATE` | `0x30` | Public broadcast (`TTL = 7`, gossip-synced, 72h retention) |
| `INVENTORY_TOMBSTONE` | `0x31` | Public broadcast (`TTL = 7`, gossip-synced, 72h retention) |
| `EXCHANGE_PROPOSAL` | `0x32` | Public broadcast (`TTL = 7`) |
| `EXCHANGE_ACK` | `0x33` | Public broadcast (`TTL = 7`; `isOfficial` requires Organizer Ed25519 signature) |

*(Note: `0x01`–`0x04` and `0x10`–`0x29` are reserved by `bitchat` Android/iOS.)*

---

## 1. `INVENTORY_UPDATE (0x30)` Byte Layout
| Offset / Field | Type | Size | Notes |
|---|---|---|---|
| `payloadVersion` | `uint8` | 1 B | Currently `1` |
| `campId` | `bytes[8]` | 8 B | Derived from Noise identity fingerprint (first 8 bytes) |
| `campVersion` | `uint32` | 4 B | Monotonic per-camp counter |
| `latMicrodeg` | `int32` | 4 B | `round(lat * 1_000_000)` |
| `lonMicrodeg` | `int32` | 4 B | `round(lon * 1_000_000)` |
| `lastUpdatedSec` | `uint32` | 4 B | Epoch seconds (`ms / 1000`) |
| `campNameLen` | `uint8` | 1 B | `0..32` |
| `campName` | `utf8` | 0..32 B | Truncated/validated at `<= 32` UTF-8 bytes |
| `itemCount` | `uint8` | 1 B | Number of items in this packet |

**Camp header size**: `27 + campNameLen` bytes (typical `~39 B` for a 12-byte camp name).

### Per-Item Entry (repeated `itemCount` times)
| Field | Type | Size | Notes |
|---|---|---|---|
| `itemId` | `uint16` | 2 B | Compact per-camp item identifier |
| `packedFlags` | `uint8` | 1 B | Bits `7..6`: `ItemType` (`0`=SHORTAGE, `1`=SURPLUS); Bits `5..4`: `Urgency` (`0`=LOW..`3`=CRITICAL); Bits `3..0`: `ItemStatus` (`0`=OPEN, `1`=MATCHED, `2`=FULFILLED, `3`=RETRACTED) |
| `category` | `uint8` | 1 B | `ItemCategory` ordinal (`0..6`) |
| `quantity` | `uint32` | 4 B | Unsigned quantity |
| `unit` | `uint8` | 1 B | `UnitType` ordinal |
| `itemNameLen` | `uint8` | 1 B | `1..24` |
| `itemName` | `utf8` | 1..24 B | UTF-8 (`<= 24` bytes) |
| `itemVersion` | `uint32` | 4 B | **Widened to 32-bit** (`1..0xFFFFFFFF`) to match `campVersion` |
| `expiresAtSec` | `uint32` | 4 B | Epoch seconds (`0` = no expiry) |

**Per-item size**: `18 + itemNameLen` bytes (typical `~30 B` for a 12-byte item name).

### Optional TLV Extension Section (at end of payload)
| Field | Type | Size | Notes |
|---|---|---|---|
| `tlvTag` | `uint8` | 1 B | Extension tag |
| `tlvLen` | `uint8` | 1 B | Value byte length |
| `tlvValue` | `bytes` | `tlvLen` B | Decoder skips unknown tags for forward compatibility |

### Size Budget Check
- **Signed v1 broadcast `BitchatPacket` envelope overhead**: `13 B (header) + 8 B (senderID) + 8 B (recipientID) + 64 B (Ed25519 signature) = 93 B`.
- **1-item typical record**: `39 B (header) + 30 B (item) = 69 B` payload -> `162 B` on-air.
- **3-item typical record**: `39 B + 3 * 30 B = 129 B` payload -> `222 B` on-air.
- **Packet Granularity (One Item per Packet)**: Outbound AidLink `INVENTORY_UPDATE` packets carry **one item per packet** (`itemCount == 1`, `~69–100 B` payload) and `INVENTORY_TOMBSTONE` carries one item (`20 B`). Camp metadata (`campName`, `lat`, `lon`, `campVersion`) is repeated in each `INVENTORY_UPDATE` header so any phone receiving a single item learns the camp's coordinates (updated via LWW on `campVersion`). This makes `(campId, itemId)` gossip eviction exact and unambiguous.
- **Hard payload cap**: **`400 B`** per AidLink payload -> **`493 B`** max on-air packet, strictly below `FragmentManager`'s `512 B` `FRAGMENT_SIZE_THRESHOLD` so AidLink packets **never fragment** (note: `BluetoothGattClientManager` requests `requestMtu(517)` and disconnects if MTU negotiation fails).
- **Rate Limiting & Storage Caps (Step 4d)**: Inbound AidLink packets use a **per-`senderID` token bucket** (burst capacity `60`, refill `10` packets/minute — allowing a full `50`-item camp catch-up while bounding floods), capped at **`50`** items per camp and **`500`** total stored records (matching `GossipSyncManager.DEFAULT_AIDLINK_MAX_RECORDS`). Outbound inventory rebroadcasts immediately on first change, coalesces rapid edits within `5` minutes (`5` seconds for `CRITICAL` shortages).
- **`campId` Binding & Identity Lifecycle**: `campId` is the first 8 bytes (16 hex chars) of the SHA-256 fingerprint of the device's Noise static key. `AnnouncementIdentityValidator.verify()` enforces `derivedPeerID == packet.senderID == claimedPeerID` and verifies the Ed25519 `signingPublicKey`, and `SecurityManager` pins both keys per peer. `AidLinkMeshBridge` rejects any `INVENTORY_UPDATE` or `INVENTORY_TOMBSTONE` where `payload.campIdHex != senderId`. Panic-wipe or reinstall generates a new identity/campId, leaving old camp records on peers until 72h expiry (organizer-signed camp retirement is future work). For this 48-hour build, **one phone per camp** is enforced.
- **Eviction Policy at 500-Record Cap**: Evict (1) expired entries (>72h), (2) tombstones (`INVENTORY_TOMBSTONE`), (3) non-CRITICAL `OPEN` items by lowest urgency then oldest timestamp, and (4) oldest `CRITICAL` `OPEN` shortages only as a last resort.
- **Strict Decoding Policy**: Invalid UTF-8, version `0`, quantity `0`, out-of-range lat/lon, unknown enum ordinals, oversized counts, and trailing non-TLV bytes are all rejected (`null`). Unknown TLV tags are preserved/skipped up to the `400 B` cap.

---

## 2. `INVENTORY_TOMBSTONE (0x31)` Byte Layout
| Field | Type | Size |
|---|---|---|
| `payloadVersion` | `uint8` | 1 B |
| `campId` | `bytes[8]` | 8 B |
| `itemId` | `uint16` | 2 B |
| `finalStatus` | `uint8` | 1 B (`FULFILLED` or `RETRACTED`) |
| `itemVersion` | `uint32` | 4 B |
| `timestampSec` | `uint32` | 4 B |
| Optional TLVs | `TLV*` | variable |

Total: **20 bytes** + optional TLVs.

---

## 3. `EXCHANGE_PROPOSAL (0x32)` & `EXCHANGE_ACK (0x33)` Byte Layout
| Field | Type | Size |
|---|---|---|
| `payloadVersion` | `uint8` | 1 B |
| `exchangeIdHash` | `bytes[8]` | 8 B |
| `fromCampId` | `bytes[8]` | 8 B |
| `toCampId` | `bytes[8]` | 8 B |
| `category` | `uint8` | 1 B |
| `quantity` | `uint32` | 4 B |
| `status` | `uint8` | 1 B (`ExchangeStatus`) |
| `version` | `uint32` | 4 B |
| `timestampSec` | `uint32` | 4 B |
| `itemNameLen` | `uint8` | 1 B (`<= 24`) |
| `itemName` | `utf8` | `itemNameLen` B |
| Optional TLVs | `TLV*` | variable |

Total: **`40 + itemNameLen` bytes** (~`52 B` typical). `EXCHANGE_ACK` (`0x33`) uses the same layout; if signed by the provisioned Organizer Ed25519 key, the receiver marks `isOfficial = true`.

---

## `CAMP_CHAT` (`0x34`) — Encrypted Camp-Network Private Chat

### Key Derivation
- **Camp-network key**: 32 random bytes (`SecureRandom`), shared in person via `aidlink-camp:v1:<base64url>` QR/text.
- **Displayed network code**: First 4 uppercase hex chars of `SHA-256("aidlink-camp-key-id" || key)` (for visual comparison only).
- **AEAD subkey**: `HKDF-SHA256(ikm = key, salt = 0x00*32, info = "aidlink-camp-chat-v1", len = 32)`.
- **Wire key ID**: `HKDF-SHA256(ikm = key, salt = 0x00*32, info = "aidlink-camp-chat-keyid-v1", len = 2)`.

### Wire Payload Layout (`<= 319 B` payload; `<= 412 B` signed `BitchatPacket`)

| Offset | Size | Field | Description |
|---|---|---|---|
| `0` | `1 B` | `formatVersion` | `0x01` |
| `1` | `2 B` | `wireKeyId` | HKDF-derived 2-byte key ID |
| `3` | `12 B` | `nonce` | Random 96-bit AES-256-GCM nonce per message |
| `15` | `144 B` or `304 B` | `ciphertextAndTag` | AES-256-GCM ciphertext over padded plaintext (`128 B` or `288 B`) + `16 B` auth tag |

**Associated Data (AAD, 12 B)**: `0x34 (1 B) || formatVersion (1 B) || wireKeyId (2 B) || senderID (8 B)`.

---

## `LOCATION_BEACON` (`0x35`) — GPS Location Beacon

Fixed **24-byte** big-endian payload (`<= 117 B` signed `BitchatPacket`; never fragments). Shared only when the user enables **Share my location** (default OFF).

| Offset | Size | Field | Description |
|---|---|---|---|
| `0` | `1 B` | `formatVersion` | `0x01` |
| `1` | `8 B` | `senderIdBytes` | Raw 8-byte `senderID` (must match `BitchatPacket.senderID`) |
| `9` | `4 B` | `latitudeMicro` | `int32` (`round(lat * 1_000_000)`, range `±90_000_000`) |
| `13` | `4 B` | `longitudeMicro` | `int32` (`round(lon * 1_000_000)`, range `±180_000_000`) |
| `17` | `2 B` | `accuracyMetres` | `uint16` (`0..10_000`) |
| `19` | `4 B` | `sentAtSec` | `uint32` Unix epoch seconds |
| `23` | `1 B` | `flags` | Bit `0` = `isPrecise` |

**Guards**: Ed25519 signature required (`SecurityManager`), `senderIdBytes == packet.senderID`, rate limit `1` beacon per sender per `60 s`, deduplication by `(senderID, sentAtSec)`, and clock skew guard (`-7 d` to `+1 d`).

### Padded Plaintext Layout (`128 B` or `288 B`)

| Offset | Size | Field | Description |
|---|---|---|---|
| `0` | `8 B` | `messageId` | Random 64-bit ID (used for 48-hour replay tombstones) |
| `8` | `8 B` | `campId` | Must equal authenticated outer `senderID` |
| `16` | `4 B` | `sentAtSec` | Big-endian uint32 epoch seconds |
| `20` | `2 B` | `textByteLen` | Big-endian uint16 UTF-8 byte length (`1..240`) |
| `22` | `textByteLen` | `textBytes` | UTF-8 message text (max `240` bytes) |
| `22+textByteLen` | to bucket end | `zeroPadding` | `0x00` bytes padding to `128 B` (if `<=106 B` text) or `288 B` (if `107..240 B` text) |

### Key Rotation & Security Properties
- **Key replacement**: Replacing the camp key (`Create camp network` / `Join another camp`) keeps previously decrypted `CAMPS_ONLY` messages readable in local `chat_messages` tagged with their `keyId` (cleared only on panic wipe).
- **Replay window & clock-bounds guard**: Message-ID tombstones are retained for 48 hours and gossip cache entries for 24 hours. If a very old `CAMP_CHAT` ciphertext (>48 hours old) is re-injected after its tombstone expires, it could otherwise be accepted as new; as an extra cheap guard (not the main protection), `AidLinkCampChatBridge` drops messages whose `sentAtSec` is more than 7 days in the past or more than 1 day in the future relative to local clock.
- **Honest limitations**: No forward secrecy, no member removal without rotating the shared key in person, anyone holding the key can read all messages encrypted under it, and relays/helpers observe outer `senderID`, timing, and padded bucket size (`159 B` or `319 B`).
