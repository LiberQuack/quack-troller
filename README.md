# Quack-Troller 🎮

A low-latency, streamlined virtual **Bluetooth Low Energy Gamepad (BLE HOGP)** for Android built with Jetpack Compose. It turns your Android device (e.g. Samsung Galaxy Z Fold 5) into a native hardware controller recognized directly by Linux, Windows, macOS, Android, and gaming consoles without requiring any companion software or drivers on the host.

---

## ✨ Key Highlights & Architecture

### Pure BLE HOGP (HID over GATT Profile, Service 0x1812)
By focusing exclusively on **BLE HOGP**, Quack-Troller eliminates dual-mode L2CAP collisions, false disconnects, and transport race conditions:
- **BLE HOGP (`BluetoothGattServer`, Service `0x1812`)**: Exposes HID Information (`0x2A4A`), Report Map (`0x2A4B`), Protocol Mode (`0x2A4E`), and Input Report characteristics (`0x2A4D`) with Client Characteristic Configuration Descriptors (CCCD `0x2902`) and Report Reference Descriptors (`0x2908`).
- **Device Information Service (`0x180A`)**: Spoofs authentic Xbox Wireless Controller PnP ID (VID `0x045E`, PID `0x02FD`, v`0x0100`) and Manufacturer `"Microsoft"` for instant native driver binding.
- **Battery Service (`0x180F`)**: Exposes 100% battery level.
- **Zero-Latency Notification Streaming**: Dispatches 8-byte HID reports directly to the connected host over BLE notifications.

### Streamlined Connecting & Pairing Handshake
- **Disconnect REALLY Disconnects**:
  - When you tap **Disconnect** (or send `POST /disconnect`), advertising and discovery are immediately shut down, GATT connections are severed cleanly, and incoming connection attempts while in `OFF` mode are proactively rejected.
  - The controller will not enter zombie reconnect loops.
- **Pairing Mode Accepts All Connections**:
  - When in `PAIRING` mode (Guide long-press / sync), the controller accepts incoming connections in **all scenarios no matter what**.
  - Auto-confirms incoming Bluetooth pairing requests (`ACTION_PAIRING_REQUEST`) and suppresses confirmation prompts using `AutoPairAccessibilityService`.
  - Handles characteristic and descriptor reads/writes gracefully without dropping bonds.

### Authentic Xbox Guide Button Interaction
- **Centered Triad UI**: The header features `[Status Indicator Label]` — `[Quack Guide Button]` — `[Announced BT Name Label]` grouped tightly in the center, with the `Advanced` button positioned in the corner.
- **8-Bit Retro Duck Icon**:
  - **OFF / Disconnected**: Dimmed icon with no border (transparent). Low power mode.
  - **Reconnecting (Single Tap)**: Pulsing **Blue Ring (~1.0 Hz)**. Actively initiates connection to bonded hosts.
  - **Pairing / Sync (Long Press)**: Fast-flashing **Yellow Ring (~3.5 Hz)**. Automatically unpairs/clears previously bonded hosts, opens high-frequency connectable discovery, and accepts incoming connections from new hosts.
  - **Connected**: Glowing **Green Ring**. Input streaming is active.

### Complete Gamepad Controls
- **D-Pad (Directional Pad)**: Digital Up (▲), Down (▼), Left (◀), and Right (▶).
- **Dual Analog Thumbsticks**: Draggable left and right thumbsticks with deadzone normalization and clickable **L3** / **R3** stick clicks.
- **Action Face Buttons**: Color-coded **A**, **B**, **X**, **Y**.
- **Bumpers & Triggers**: Digital **LB** / **RB** bumpers, and dual-mode **LT** / **RT** triggers (digital button click + full analog brake/accelerator axis sweep).
- **Menu Controls**: **SELECT**, **START**, and **HOME** (Mode).

---

## 🚀 Installation & Deployment

> [!IMPORTANT]
> 1. **Always specify `--user 0`**: When installing the APK via ADB, **always pass the argument `--user 0`**. On modern Samsung devices (like Galaxy Z Fold 5 running One UI 6+ / Android 14+), omitting `--user 0` can result in multi-user profile installation failures or missing system Bluetooth permissions.
> 2. **Grant Accessibility Permissions Every Time App is Installed**: Every time the app is installed or updated via ADB, Android resets or disables accessibility service permissions. You **must grant accessibility permissions to `com.example.btgamepad/.AutoPairAccessibilityService`** via ADB immediately after installation so that incoming Bluetooth pairing prompts and dialogs are automatically confirmed hands-free.

### Build and Install via ADB

```bash
# 1. Build Debug APK
JAVA_HOME=/usr/lib/jvm/java-21-openjdk ./gradlew assembleDebug

# 2. Install on Device (ALWAYS specify --user 0)
adb -s <DEVICE_SERIAL_OR_IP> install --user 0 -r app/build/outputs/apk/debug/app-debug.apk

# Example:
adb -s RFCW712NTZV install --user 0 -r app/build/outputs/apk/debug/app-debug.apk

# 3. Grant Accessibility Service Permissions (REQUIRED every time app is installed/reinstalled)
adb -s <DEVICE_SERIAL_OR_IP> shell settings put secure enabled_accessibility_services com.example.btgamepad/.AutoPairAccessibilityService
adb -s <DEVICE_SERIAL_OR_IP> shell settings put secure accessibility_enabled 1

# Example:
adb -s RFCW712NTZV shell settings put secure enabled_accessibility_services com.example.btgamepad/.AutoPairAccessibilityService
adb -s RFCW712NTZV shell settings put secure accessibility_enabled 1

# Optional on Android 13+ (if configuring accessibility via system UI):
adb -s <DEVICE_SERIAL_OR_IP> shell appops set com.example.btgamepad ACCESS_RESTRICTED_SETTINGS allow

# 4. Launch MainActivity
adb -s <DEVICE_SERIAL_OR_IP> shell am start -n com.example.btgamepad/.MainActivity

# Example:
adb -s RFCW712NTZV shell am start -n com.example.btgamepad/.MainActivity
```

---

## 🎮 HID Report Descriptor & Button Mapping

The controller sends standard 8-byte HID gamepad input reports:

| Byte Index | Purpose | Values | Linux Kernel Mapping |
| :--- | :--- | :--- | :--- |
| **Bytes 0–1** | 16 Digital Buttons | 16-bit Bitmask | See Table Below |
| **Byte 2** | Left Stick X Axis | `0` (Left) .. `128` (Center) .. `255` (Right) | `ABS_X` |
| **Byte 3** | Left Stick Y Axis | `0` (Up) .. `128` (Center) .. `255` (Down) | `ABS_Y` |
| **Byte 4** | Right Stick X Axis | `0` (Left) .. `128` (Center) .. `255` (Right) | `ABS_Z` |
| **Byte 5** | Right Stick Y Axis | `0` (Up) .. `128` (Center) .. `255` (Down) | `ABS_RZ` |
| **Byte 6** | Left Trigger (LT / Brake) | `0` (Released) .. `255` (Fully Depressed) | `ABS_BRAKE` |
| **Byte 7** | Right Trigger (RT / Gas) | `0` (Released) .. `255` (Fully Depressed) | `ABS_GAS` |

### Digital Button Bitmask (Bytes 0–1)

| Bit | Button Name | Linux Event Code (`evdev`) | EV Key Name |
| :---: | :--- | :---: | :--- |
| `0` | **A** | `304` | `BTN_SOUTH` / `BTN_A` |
| `1` | **B** | `305` | `BTN_EAST` / `BTN_B` |
| `2` | **C** (Unused) | `306` | `BTN_C` |
| `3` | **X** | `307` | `BTN_NORTH` / `BTN_X` |
| `4` | **Y** | `308` | `BTN_WEST` / `BTN_Y` |
| `5` | **Z** (Unused) | `309` | `BTN_Z` |
| `6` | **LB** (Left Bumper) | `310` | `BTN_TL` |
| `7` | **RB** (Right Bumper) | `311` | `BTN_TR` |
| `8` | **LT** (Digital Click) | `312` | `BTN_TL2` |
| `9` | **RT** (Digital Click) | `313` | `BTN_TR2` |
| `10` | **SELECT** | `314` | `BTN_SELECT` |
| `11` | **START** | `315` | `BTN_START` |
| `12` | **HOME** (Mode) | `316` | `BTN_MODE` |
| `13` | **L3** (Left Stick Click) | `317` | `BTN_THUMBL` |
| `14` | **R3** (Right Stick Click) | `318` | `BTN_THUMBR` |

---

## 🌐 Embedded Debug HTTP API (Port 8080)

When running on local Wi-Fi, the app hosts an embedded REST API at `http://<PHONE_IP>:8080` (or `localhost:8080` via `adb forward tcp:8080 tcp:8080`) for diagnostics, test automation, and synthetic input injection:

| Method | Endpoint | Description | Example Request Payload |
| :--- | :--- | :--- | :--- |
| `GET` | `/status` | Connection state, advertising, bonded devices, and report statistics | None |
| `POST` | `/connect` | Actively initiate BLE GATT connection to a specific device | `{"address": "14:75:5B:C0:1B:46"}` |
| `POST` | `/disconnect` | Disconnect current active Bluetooth session and cease advertising | `{}` |
| `POST` | `/guide_button` | Trigger synthetic Xbox Guide button interaction | `{"action": "short_press"}` or `{"action": "long_press"}` |
| `POST` | `/button` | Tap, press, or release a controller button | `{"button": "A", "tapMs": 100}` or `{"button": "X", "pressed": true}` |
| `POST` | `/stick` | Deflect analog thumbstick (`-1.0` to `1.0`) | `{"stick": "left", "x": 0.8, "y": -0.5}` |
| `POST` | `/trigger` | Sweep analog trigger axis (`0.0` to `1.0`) | `{"trigger": "RT", "value": 0.75}` |
| `POST` | `/send_report` | Dispatch raw 8-byte input report | `{"buttons": 1, "lx": 0.5, "lt": 1.0}` |
| `GET` | `/discovered` | List nearby devices from inquiry scan | None |
| `POST` | `/scan` | Start or stop Bluetooth inquiry scan | `{"action": "start"}` or `{"action": "stop"}` |
| `GET` | `/logs?limit=50` | Retrieve recent in-memory log buffer | None |
| `POST` | `/clear_logs` | Clear in-memory log buffer | `{}` |

---

## 🐧 Linux Verification & Testing

Verify that your Linux system recognizes the controller and receives input events:

```bash
# 1. Forward debug port via ADB (optional for easy curl access)
adb forward tcp:8080 tcp:8080

# 2. Check if the Linux kernel registered the joystick device node
ls -l /dev/input/js*
cat /proc/bus/input/devices | grep -A 8 -B 2 -i "045e:02fd\|gamepad"

# 3. Monitor high-level joystick events
jstest /dev/input/js1

# 4. Monitor raw evdev kernel events
evtest /dev/input/eventX

# 5. Web Gamepad Tester
# Open in Google Chrome / Brave / Firefox:
https://hardwaretester.com/gamepad
```

---

## 🔍 Troubleshooting: "Connected" on App but Inputs Not Recognized on Linux

If the phone UI shows **Connected** (Green duck icon), but inputs do not appear on `https://hardwaretester.com/gamepad` or in `jstest`, check the following three common causes:

### 1. Dual-Mode Trap: Classic Bluetooth (BR/EDR) vs. BLE HOGP Link
- **The Issue**: Dual-mode Android devices (e.g. Galaxy Z Fold 5) present both Classic Bluetooth (BR/EDR) and Bluetooth Low Energy (BLE) transports. If your Linux host connects only to the phone's Classic Bluetooth profile, BlueZ binds it as an audio/media endpoint (`Gamepad - Fold 5 (AVRCP)` under `/proc/bus/input/devices`), but **not** as a joystick.
- **Symptom**: `curl http://localhost:8080/status` reports `"controllerState": "CONNECTED"`, but `"lastSendSuccess": false`.
- **Diagnosis**:
  ```bash
  # Check if an actual HID input node exists (Vendor 045e Product 02fd)
  cat /proc/bus/input/devices | grep -E "045e|02fd|uhid"
  ```
  If you only see `(AVRCP)` and no `uhid/0005:045E:02FD` node, the BLE HOGP session is not connected.
- **Resolution**:
  - Connect specifically to the BLE HOGP advertisement:
    ```bash
    # Scan for LE devices
    bluetoothctl --timeout 5 scan le
    # Connect to the BLE advertisement address for the controller
    bluetoothctl connect <BLE_DEVICE_MAC>
    ```
  - Or trigger an active reconnect from the controller to your Linux host:
    ```bash
    curl -X POST http://localhost:8080/guide_button -H "Content-Type: application/json" -d '{"action": "short_press"}'
    ```
  - Once HOGP completes the GATT handshake, BlueZ's `uhid` driver registers `/dev/input/jsX` and `/dev/input/eventX`.

### 2. Auto-Pairing Accessibility Permissions Revoked by ADB
- **The Issue**: Every time `com.example.btgamepad` is reinstalled or updated via `adb install`, Android automatically revokes its accessibility permissions. Without this service active, incoming Bluetooth pairing prompts on the phone remain unconfirmed and time out.
- **Fix**: Re-grant accessibility permissions via ADB:
  ```bash
  adb shell settings put secure enabled_accessibility_services com.example.btgamepad/.AutoPairAccessibilityService
  adb shell settings put secure accessibility_enabled 1
  ```

### 3. Browser Gamepad API Activation Requirement
- **The Issue**: By HTML5 Gamepad specification, browsers (Google Chrome, Brave, Edge, Firefox) **will NOT expose any connected gamepad** to web pages (including `https://hardwaretester.com/gamepad`) or fire `gamepadconnected` until a physical button is pressed while the browser tab is focused and active.
- **Fix**:
  - Click on the `https://hardwaretester.com/gamepad` browser tab to focus the window.
  - Press any button on the controller (or send a synthetic tap via `curl -X POST http://localhost:8080/button -d '{"button":"A","tapMs":100}' -H "Content-Type: application/json"`).
  - The controller `Gamepad - Fold 5 (STANDARD GAMEPAD Vendor: 045e Product: 02fd)` will immediately appear on the tester with 17 buttons and 4 axes.
