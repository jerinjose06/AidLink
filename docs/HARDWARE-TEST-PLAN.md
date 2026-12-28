# AidLink Hardware Test Plan (3–4 Phones, Airplane Mode + Bluetooth ON)

**Status:** All test cases below are **UNVERIFIED** (not yet executed on physical devices).

## Test Topology & Setup

- **Devices:** 3 to 4 Android phones (`Phone A`, `Phone B`, `Phone C`, `Phone D`) running Android 10–15.
- **Network Isolation:** Enable **Airplane Mode ON** on all phones, then manually turn **Bluetooth ON** (keep Wi-Fi and cellular OFF unless explicitly testing Wi-Fi Aware).
- **Spatial Layout (Linear Multi-Hop Chain):**
  - `A <-> B <-> C <-> D` where `A` cannot directly reach `C` or `D`, and `B` bridges `A` and `C` (or `C` bridges `B` and `D`).
- **Privacy:** Use synthetic camp names and synthetic coordinates (e.g., `10.0000, 76.0000`, `10.0100, 76.0100`). Do not publish raw device logs or real locations.

---

## Test Cases

### 1. Install, Permissions & Foreground Service (`UNVERIFIED`)
- **Steps:**
  1. Install `app-debug.apk` on Phones `A`, `B`, `C`, `D`.
  2. Complete onboarding and grant Bluetooth (`SCAN`/`ADVERTISE`/`CONNECT`), Location, and Notification permissions.
  3. Grant battery optimization exemption when prompted.
- **Expected:**
  - Persistent mesh foreground notification appears on all 4 phones.
  - **Mesh** tab shows connected neighbor peers (`A<->B`, `B<->C`, `C<->D`) within ~30 seconds.

### 2. Camp Setup (`UNVERIFIED`)
- **Steps:**
  1. On each phone, open **Settings -> Camp Setup**.
  2. Configure synthetic camp names (`Camp A`, `Camp B`, `Camp C`, `Camp D`), headcounts, and synthetic coordinates.
  3. Save on each phone.
- **Expected:**
  - `CAMP_ANNOUNCE` (`0x30`) propagates across the chain; **Dashboard** on all phones eventually lists all 4 camps.

### 3. Organizer QR Provisioning (`UNVERIFIED`)
- **Steps:**
  1. Generate an organizer Ed25519 keypair offline (using the `aidlink-org:v1:<hex>` format).
  2. Open **Settings -> Organizer Key** on Phones `A` and `D`.
  3. Scan QR / paste hex, verify the 16-hex fingerprint matches, and confirm.
- **Expected:**
  - **Mesh** tab displays the matching 16-hex organizer fingerprint on `A` and `D`.
  - Screenshot capture is blocked (`FLAG_SECURE`) on the provisioning screen.

### 4. Shortage Propagation (`A -> D`) (`UNVERIFIED`)
- **Steps:**
  1. On `Phone A`, open **Log -> Shortage** and add `Drinking Water`, quantity `20`, unit `Liters`, urgency `CRITICAL`.
  2. Record timestamp `t0` when saved.
  3. Observe `Phone D` **Dashboard** and **Mesh** tab.
- **Expected:**
  - `INVENTORY_UPDATE` (`0x31`) hops `A -> B -> C -> D`.
  - `Phone D` displays `Camp A` shortage (`20 Liters Drinking Water`, `CRITICAL`).
  - Record hop count and convergence latency (`t_received - t0`).

### 5. Surplus & Match Suggestion (`D -> Suggestion`) (`UNVERIFIED`)
- **Steps:**
  1. On `Phone D`, open **Log -> Surplus** and add `Drinking Water`, quantity `30`, unit `Liters`.
  2. Wait for gossip propagation back to `Phone A`.
- **Expected:**
  - **Exchanges** tab on both `Phone A` and `Phone D` shows a `SUGGESTED` match (`Camp D -> Camp A`, `20 Liters Drinking Water`) with Haversine distance.
  - No `EXCHANGE_PROPOSAL` (`0x32`) packet is auto-broadcast for `SUGGESTED` matches.

### 6. Retraction & Anti-Resurrection (`UNVERIFIED`)
- **Steps:**
  1. On `Phone A`, retract the `Drinking Water` shortage.
  2. Wait for the `RETRACTED` update (higher version) to reach `Phone D`.
- **Expected:**
  - The shortage disappears from **Dashboard** open items and the **Exchanges** suggestion clears on all phones.
  - Re-receiving older-version packets from a temporarily offline relay does not resurrect the retracted item.

### 7. Network Partition & Moving Carrier ("Data Mule") (`UNVERIFIED`)
- **Steps:**
  1. Move `Phone B` out of range of both `A` and `C` (or toggle Bluetooth OFF on `B`).
  2. Add a new `CRITICAL` shortage on `Phone A` (`Bandages`, `10 Boxes`).
  3. Walk `Phone B` into range of `A`, wait 15 seconds for gossip sync, then walk `Phone B` into range of `C`/`D` (out of `A`'s range).
- **Expected:**
  - `Phone B` carries the cached item across the physical partition and syncs it to `C` and `D` on reconnect.

### 8. 1-Hour Battery Drain & Stability (`UNVERIFIED`)
- **Steps:**
  1. Fully charge (or record starting battery %) on `Phones A, B, C, D`.
  2. Leave all 4 phones in Airplane Mode + Bluetooth ON with AidLink running in the foreground/background for 60 minutes, sending 1 inventory update every 10 minutes.
- **Expected:**
  - Record battery % drop per phone over 1 hour.
  - Verify foreground service stays alive without OS kill or ANR.

### 9. Simplified-UI 3-Phone Field Demo (`UNVERIFIED`)

Tests the non-technical 3-role disaster relief demo story across 3 physical devices:

- **Roles & Devices:**
  - `Phone 1` (Camp A host): Selects *"I run a camp"*, names it synthetic *"Camp A"*.
  - `Phone 2` (Volunteer Helper): Selects *"I'm here to help"*, no camp setup.
  - `Phone 3` (Camp B host): Selects *"I run a camp"*, names it synthetic *"Camp B"*.
- **Steps & Verification:**
  1. **Peer Discovery:**
     - Open AidLink on all 3 phones with Bluetooth ON.
     - Top bar shows *"Nearby phones: N"*. On `Phone 1`, status banner says *"Nearby phones: N. Your list is being shared."*
  2. **Need Broadcast & Notification (`Phone 1 -> Phone 2 & 3`):**
     - On `Phone 1`, tap *"+ Add a need"* -> select *"Drinking Water"*, quantity `50`, urgency *"▲ Urgent"*, save.
     - Within seconds, `Phone 2` (Helper) and `Phone 3` (Camp B) show a notification:
       > 📢 *Camp A needs Drinking Water (50 litres • ▲ Urgent)*
     - On `Phone 2` and `Phone 3`, open the **Requests** tab. The card is listed with a red `NEW` badge and *"Just now"*.
  3. **Helper Action (`Phone 2`):**
     - On `Phone 2`, tap *"Can help"* on Camp A's card.
     - An informational dialog displays: *"Please call or tell the camp directly."*
  4. **Camp Host Surplus Offer (`Phone 3 -> Phone 1`):**
     - On `Phone 3`, tap *"Can help"* on Camp A's card.
     - An offer dialog appears pre-filled with *"Drinking Water"* and quantity `50`. Tap *"Share Offer"*.
     - Note confirms: *"Other camps will see that you have this."*
  5. **Camps Tab Synchronization (`All Phones`):**
     - Switch to the **Camps** tab on all phones.
     - `Phone 1` sees *"Camp B"* with *"Has available (1)"* listing *"• Drinking Water (50 litres)"*.
     - `Phone 3` sees *"Camp A"* with *"Needs (1)"* listing *"• Drinking Water (50 litres)"*.
     - `Phone 2` sees both *"Camp A"* and *"Camp B"*.
  6. **Stale Camp Detection:**
     - If a camp has not updated in >12 hours, the badge *"No update for a while"* is shown in place of recent update times.

---

### 10. Prioritized Hardware Verification Checklist (`UNVERIFIED`)

#### P1 — Needed for the Demo (`UNVERIFIED`)
- [ ] **Multi-Hop `A — Helper — C` Relay** (`UNVERIFIED`): Place `Camp A` and `Camp C` out of direct BLE range with `Helper` in between; verify needs, offers, and chat messages propagate across `Helper`.
- [ ] **Requests, Offers & Notifications** (`UNVERIFIED`): `Camp A` posts a need; `Helper` and `Camp C` receive the notification (`"Camp A needs ..."`), `Camp C` taps **Can help** -> **Share Offer**, and `Camp A` sees the offer.
- [ ] **Everyone Chat Across Real Phones** (`UNVERIFIED`): `Camp A` and `Helper` exchange plain-text messages on **Chat -> Everyone**; verify sender names, `"Just now"` timestamps, `"Hide this person"`, and nickname update after camp rename.
- [ ] **Camps-Only Private Chat Privacy & Notifications** (`UNVERIFIED`): Send/reply between `Camp A` and `Camp C` (with shared key) across `Helper` and an `Outsider` (no key / different key). Confirm `Camp A` & `Camp C` decrypt and show `"New message from a camp"` on lock screen (no plaintext), while `Helper` & `Outsider` receive **zero** notifications and **zero** plaintext (and `Outsider` with a different key sees `"Some messages use a different network code and cannot be opened."`).
- [ ] **Key Sharing by QR (and Paste Fallback)** (`UNVERIFIED`): `Camp A` opens **Create camp network -> Share camp code**; `Camp C` scans QR (or pastes text) and both show the exact same 4-hex **Network code: XXXX**.

#### P2 — Battery, MTU, and Lifecycle (`UNVERIFIED`)
- [ ] **Battery Measurement (30-min Diagnostic + 1h Idle + 1h Periodic Messages)** (`UNVERIFIED`):
  1. Start on the **same phone model** at **100% battery** with screen off.
  2. Capture `adb logcat -s AidLinkBatteryDiag` (once-per-minute summary: scan on/off & mode, active GATT links, priority per link, RSSI poll count, advertising on/off, wake locks, gossip runs, notifications).
  3. **Run A (1 hour idle, no messages)**: Screen off, record `%` battery drop for old defaults vs. new balanced defaults vs. **Settings -> Battery saver**.
  4. **Run B (1 hour periodic messages)**: Screen off, send 1 request + 1 chat message every 5 minutes across a second phone, record `%` drop and delivery latency.
- [ ] **Small-MTU Phones (`< 515 B`)** (`UNVERIFIED`): Pair with a phone that negotiates ATT MTU `< 515` (e.g., `247` or `185`), send a 240-byte `CAMP_CHAT` and `MESSAGE`, confirm delivery without truncation and verify `"This phone connection is slow or limited"` appears in Advanced tools.
- [ ] **Fresh Start, Room 1 -> 2 -> 3 -> 4 Upgrade & Clear-Data Reset** (`UNVERIFIED`): Verify clean install first run, in-place upgrade over a previous debug build (preserving camps, inventory, and exchanges), and clean recovery after Android **Clear data** / Panic Wipe.
- [ ] **Map Tab & Location Sharing (`UNVERIFIED`)**:
  1. Enable **Settings -> Share my location** on two phones with Precise GPS; place one west and one east and verify geographic left/right placement, direct solid link line, and straight-line haversine distance against known distance.
  2. Revoke Precise location (leave Approximate only) and verify the `"Approximate location only"` warning appears.
  3. Toggle location sharing OFF and tap **Clear my shared location**; verify the device stops broadcasting and clears its own position.
- [ ] **System Bar, Cutout & Keyboard Insets (`UNVERIFIED`)**:
  1. Verify on a phone with a punch-hole/notch that the `AidLink` title, `Nearby phones` pill, and settings gear sit cleanly below the status bar with light icons and no stripe.
  2. Verify with **gesture navigation** and **3-button navigation** that the 5 bottom tabs (`Requests`, `My Camp`, `Camps`, `Chat`, `Map`) sit cleanly above the system navigation bar.
  3. Verify in **landscape orientation** that display cutouts do not clip top bar, bottom bar, or screen content.
  4. Open **Chat** and tap the message input box; verify the input box rises above the soft keyboard and the bottom tab bar does not float above the keyboard.

#### P3 — OEM Quirks (`UNVERIFIED`)
- [ ] **Aggressive OEM Battery Managers** (`UNVERIFIED`): Verify background BLE relay survives 30+ minutes with screen off on Xiaomi/OPPO/Samsung/Vivo devices after granting battery-optimization exemption.
- [ ] **`FLAG_SECURE` Enforcement** (`UNVERIFIED`): Attempt system screenshot / screen recording while **Share camp code** QR dialog or Organizer key dialog is open on different OEM Android versions.

---

### 11. Hop Count & Latency Log Template (`UNVERIFIED`)

| Run | Scenario | Hops (`A -> D`) | Latency (seconds) | Battery Drain (%/hr) | Notes |
|---|---|---|---|---|---|
| 1 | Shortage `A -> D` | _TBD_ | _TBD_ | _N/A_ | UNVERIFIED |
| 2 | Surplus `D -> A` | _TBD_ | _TBD_ | _N/A_ | UNVERIFIED |
| 3 | Data Mule Partition | _TBD_ | _TBD_ | _N/A_ | UNVERIFIED |
| 4 | 1h Stability | _N/A_ | _N/A_ | _TBD_ | UNVERIFIED |
