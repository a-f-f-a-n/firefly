# Firefly Physical Device Test Playbook (Phase 3)

Use this checklist to validate Bluetooth LE discovery, direct messaging, multi-hop relaying, and store-and-forward recovery on **3 to 5 physical Android devices** (Android 8.0+ / API 26+, Bluetooth LE supported).

## Pre-Test Setup

1. Build and install the debug APK on each device:
   ```bash
   cd android && ./gradlew assembleDebug
   adb -s <serial> install -r app/build/outputs/apk/debug/app-debug.apk
   ```
2. Disable Wi-Fi, mobile data, and VPN (or enable Airplane Mode and re-enable Bluetooth only) to prove **zero internet dependency**.
3. On each device:
   - Complete **Onboarding** with distinct names (`Alice`, `Bob`, `Charlie`, `David`).
   - Grant Camera, Bluetooth (`BLUETOOTH_SCAN`, `BLUETOOTH_ADVERTISE`, `BLUETOOTH_CONNECT`, or Location on Android 8–11), and Notification permissions.
   - Explicitly opt in to **Participate in message relaying** on intermediate relay nodes (e.g., `Bob`, `Charlie`).
4. Exchange identities offline using **Contacts → My QR / Scan QR** for each communicating pair (e.g., `Alice ↔ Bob`, `Alice ↔ Charlie`, `Alice ↔ David`). Verify matching 60-digit safety numbers.
5. Open **Nearby → Start Mesh Service** on every device and confirm the persistent foreground notification reads `Connected peers: X • Relay ON/OFF`.

---

## Scenarios

### 1. Two-Device Direct Delivery (< 2 seconds target)
- **Setup**: Place `Alice` and `Bob` within 3 meters.
- **Steps**: Confirm `Bob` appears under **Nearby** on `Alice` as `Connected`. Send `"Direct ping"` from `Alice` to `Bob`.
- **Expected**:
  - Message arrives on `Bob` within **2 seconds** showing `0 hops` (no hop badge).
  - `Alice` state progresses `Queued → Sending → Relayed → Delivered`.
  - Opening the conversation on `Bob` sends a read receipt (if enabled).

### 2. Three-Device Chain Multi-Hop
- **Setup**: Arrange `Alice` — `Bob` — `Charlie` so `Alice` and `Charlie` are **out of BLE range** of each other, while both connect to `Bob` (or temporarily disconnect `Alice ↔ Charlie` in **Nearby**). Confirm `Bob` has **Relay ON**.
- **Steps**: Send `"Over Bob"` from `Alice` to `Charlie`.
- **Expected**:
  - `Bob` does **not** display any plaintext message in **Chats**.
  - `Charlie` receives `"Over Bob"` displaying **`1 hop`** badge.
  - `Alice` receives an end-to-end encrypted delivery receipt and updates state to **`Delivered`**.

### 3. Intermediate Disconnect & Route Recovery
- **Setup**: Arrange `Alice — Bob — Charlie — David` with an alternate path via `Emily` (`Bob — Emily — David`).
- **Steps**: Toggle Bluetooth off on `Charlie` (or move out of range). Send `"Reroute test"` from `Alice` to `David`.
- **Expected**: Message routes around `Charlie` through `Emily` and reaches `David`; `Alice` updates state to **`Delivered`**.

### 4. Offline Queue & Reconnect Delivery
- **Setup**: Disconnect / turn off Bluetooth on `Bob`.
- **Steps**: Send `"Stored offline"` from `Alice` to `Bob`. Re-enable Bluetooth on `Bob` after 60 seconds.
- **Expected**:
  - While offline, message stays **`Queued`** on `Alice`.
  - After `AutoReconnectManager` / scanning reconnects `Alice ↔ Bob`, message delivers automatically and updates to **`Delivered`**.

### 5. Duplicate Prevention Across Multiple Paths
- **Setup**: Connect diamond topology (`Alice → Relay1 → Bob` and `Alice → Relay2 → Bob`).
- **Steps**: Send `"Diamond test"` from `Alice` to `Bob`.
- **Expected**: `Bob` displays **exactly one** copy of `"Diamond test"`.

### 6. Force-Stop & Restart Recovery
- **Setup**: Queue an outgoing message while `Bob` is offline (and verify a relay holds an encrypted packet).
- **Steps**: Force-stop Firefly from Android App Info on both `Alice` and the relay, relaunch, and bring `Bob` back in range.
- **Expected**: `StorageMaintenance.recoverAndPurge()` + `MeshNode::RecoverFromStorage()` restore queued outgoing and relay records from Room (`outgoing_queue`, `relay_queue`), delivering pending messages after restart without loss.

### 7. Message Details & Deletion
- **Steps**: Tap any sent/received message bubble.
- **Expected**: **Message Details** displays Message ID, status, created/received/expiry timestamps, hop count / max hops, forwarded peers, and delivery receipts. Tapping **Delete Message** removes it locally and refreshes the conversation preview.
