# AidLink Hardware Verification Checklist

All items below remain **UNVERIFIED** on physical Android hardware until executed and recorded before the Phase 4 multi-phone demo.

## Persistence Layer (`AidLinkDaoTest`)
- [ ] Run `.\gradlew.bat :app:connectedDebugAndroidTest` on a physical phone/emulator and confirm `AidLinkDaoTest` passes.

## Camp Setup (`CampSetupScreen`) — Airplane Mode
- [ ] Load a real raster `.mbtiles` archive via SAF and confirm offline tiles render.
- [ ] Remove the archive and confirm the coordinate-grid fallback renders with north arrow and coordinates.
- [ ] Place camp pin by tap, long-press, and drag.
- [ ] Test **Use GNSS** outdoors (fix acquired) and indoors / with no fix (graceful fallback, no crash).
- [ ] Deny location permission and confirm `CampSetupScreen` handles it gracefully without crashing.
- [ ] Save camp and confirm `Camp` persists with an incremented `version`.

## Organizer Key Provisioning
- [ ] Scan an Organizer QR code via CameraX on a physical phone and verify fingerprint display.
- [ ] Compare the 8-byte grouped fingerprint by eye between two physical phones and verify `Confirm` / `Replace` / `Revoke` flows.
- [ ] Deny camera permission and confirm fallback to hex paste without crashing.

## D.3 Offline / Zero-Network Verification (`ENABLE_NOSTR = false`)
- [ ] Run debug build on a physical phone with `StrictMode` / Android Studio Network Profiler / `logcat` and confirm zero Tor, Nostr WebSocket, or outbound network connections occur at startup or during normal usage.
- [ ] Evaluate a `manifest` override (`tools:node="remove"` on `INTERNET` / `ACCESS_NETWORK_STATE` / `CHANGE_NETWORK_STATE`) in a dedicated `offlineDisaster` build variant.

## Phase 4 Remaining UI & Permission Debt
- [ ] Replace `ChatScreen` in `MainActivity` with the AidLink navigation host (`CommandDashboardScreen`, `CampSetupScreen`, `DualInventoryScreen`, `ExchangeListScreen`, `MeshStatusScreen`, `OrganizerProvisioningScreen`).
- [ ] Wire Android 12+ (`BLUETOOTH_SCAN`, `BLUETOOTH_ADVERTISE`, `BLUETOOTH_CONNECT`, `ACCESS_FINE_LOCATION`) permission flow and `MeshForegroundService` startup for the AidLink UX.

## Phase 4 Multi-Phone Mesh Demo
- [ ] 3–4 physical phones in airplane mode (Bluetooth ON) arranged `A-B-C-D` (>= 3 hops).
- [ ] Verify BLE ATT MTU 517 negotiation on older Android phones (confirm `493 B` AidLink packets do not fail or truncate if a peer negotiates a smaller MTU).
- [ ] Record hop count, propagation latency, and matching convergence.
- [ ] 1-hour battery drain test.
