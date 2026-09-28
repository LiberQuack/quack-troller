# Quack-Troller 🎮

A low-latency, full-featured virtual Bluetooth Low Energy (BLE HOGP) Gamepad for Android built with Jetpack Compose. It turns your Android device (e.g. Galaxy Z Fold 5) into a native hardware Bluetooth controller recognized directly by Linux, Windows, macOS, Android, and gaming consoles without requiring custom client software on the host.

---

## ✨ Features

- **BLE HOGP (HID over GATT Profile)**:
  - Implements genuine Human Interface Device Profile over Bluetooth Low Energy.
  - **Device Information Service (`0x180A`)**: Spoofs Vendor ID `0x045E` (Microsoft) and Product ID `0x02FD` (Xbox Wireless Controller) with Manufacturer Name `"Microsoft"`.
  - **Battery Service (`0x180F`)**: Battery Level reporting (`100%`).
  - **HOGP Service (`0x1812`)**: HID Info, Gamepad Report Map, Control Point, Protocol Mode, and Input Report notifications (`0x2A4D`) with CCCD (`0x2902`) and Report Reference (`0x2908`).
  - **Gamepad BLE Advertising**: Broadcasts with Appearance `0x03C4` (Gamepad) and `ADVERTISE_MODE_LOW_LATENCY` for instant recognition with a controller icon on host PCs.
- **Xbox-Style Header Icon with 8-Bit Pixel Duck**:
  - Centralized circular button reminiscent of the Xbox guide button.
  - Features an authentic 8-bit retro pixel art duck.
  - **Blinks** when discoverable / advertising.
  - Clicking the duck or the refresh button re-triggers discoverability and BLE scanning.
  - **Connected State & Auto-Dismiss**: When a host connects, the border transforms into a solid glowing green indicator for **1.5 seconds**, then automatically dismisses the dialog.
- **Unified Merged Device List**:
  - Single scrollable list merging **Paired Hosts** at the top and **Available Nearby** hosts at the bottom.
- **Auto-Pair Accessibility Service**:
  - Background accessibility service automatically handles and confirms OS Bluetooth pairing dialogs ("Pair", "Parear", "Conectar", OK) without interrupting gameplay.
- **Automatic Bluetooth Renaming**:
  - Automatically derives friendly model name (e.g. `Fold 5`) and sets Bluetooth name to `Xbox Gamepad` (or friendly identifier) during controller usage, restoring original name on shutdown.
- **Complete Gamepad Controls**:
  - **D-Pad (Directional Pad)**: Digital Forward (▲), Backward (▼), Left (◀), and Right (▶) inputs.
  - **Dual Analog Thumbsticks**: Draggable left and right thumbsticks with deadzone normalization and clickable **L3** / **R3** stick clicks.
  - **Face Buttons**: Colored action buttons (**A**, **B**, **X**, **Y**).
  - **Shoulder Bumpers**: Digital **LB** and **RB**.
  - **Trigger Controls**: Dedicated **LT** and **RT** triggers (dual-mode: digital button click + full analog brake/accelerator axis sweep).
  - **System Buttons**: **SELECT**, **START**, and **MODE** (Home).
- **Embedded Dev / Debug Mode HTTP REST API (Port 8080)**:
  - Multi-threaded REST API over WiFi to query status, view logs, trigger discovery/advertising, and dispatch synthetic gamepad inputs.

---

## 🚀 Installation & Deployment

> [!IMPORTANT]
> When installing the APK via ADB, **always pass the argument `--user 0`**. On modern Samsung devices (like Galaxy Z Fold 5 running One UI / Android 14+), omitting `--user 0` can lead to profile ambiguity or installation failures across user spaces.

### Build and Install Command

```bash
# 1. Build Debug APK
JAVA_HOME=/usr/lib/jvm/java-21-openjdk ./gradlew assembleDebug

# 2. Install on Device (ALWAYS use --user 0)
adb -s <DEVICE_IP_OR_SERIAL> install --user 0 -r app/build/outputs/apk/debug/app-debug.apk

# Example:
adb -s RFCW712NTZV install --user 0 -r app/build/outputs/apk/debug/app-debug.apk

# 3. Launch MainActivity
adb -s RFCW712NTZV shell am start -n com.example.btgamepad/.MainActivity
```

---

## 📱 In-App Controls & Connection

1. **Launch the App**: Grant requested Bluetooth permissions (`BLUETOOTH_CONNECT`, `BLUETOOTH_ADVERTISE`, `BLUETOOTH_SCAN`).
2. **Centralized 8-Bit Duck Button**:
   - Central Xbox-style circular duck button in the connection dialog header.
   - Pulses/blinks while discoverable and advertising BLE gamepad services.
   - Turns solid glowing green upon successful host connection for 1.5 seconds, then auto-closes.
3. **Connecting from PC**:
   - On the PC, open Bluetooth settings.
   - Scan for nearby devices. You will see **Xbox Gamepad** with a joystick/gamepad icon.
   - Click pair/connect. The host OS pairs seamlessly.
4. **Auto-Pair Accessibility Service**:
   - Tap "Auto-Pair Service" at the bottom of the dialog to open Android Accessibility settings and enable the service for automated pairing dialog confirmation.

---

## 🕹️ HID Report Descriptor & Button Mapping

The app broadcasts standard 8-byte HID gamepad reports:
- **Bytes 0–1**: 16 Digital Button Bitmask
  - `Bit 0`: Button A (`BTN_SOUTH` / Code 304)
  - `Bit 1`: Button B (`BTN_EAST` / Code 305)
  - `Bit 2`: Button C (`BTN_C` / Code 306)
  - `Bit 3`: Button X (`BTN_NORTH` / Code 307)
  - `Bit 4`: Button Y (`BTN_WEST` / Code 308)
  - `Bit 5`: Button Z (`BTN_Z` / Code 309)
  - `Bit 6`: Left Bumper LB (`BTN_TL` / Code 310)
  - `Bit 7`: Right Bumper RB (`BTN_TR` / Code 311)
  - `Bit 8`: Left Trigger LT (`BTN_TL2` / Code 312)
  - `Bit 9`: Right Trigger RT (`BTN_TR2` / Code 313)
  - `Bit 10`: Select (`BTN_SELECT` / Code 314)
  - `Bit 11`: Start (`BTN_START` / Code 315)
  - `Bit 12`: Mode / Home (`BTN_MODE` / Code 316)
  - `Bit 13`: Left Stick Click L3 (`BTN_THUMBL` / Code 317)
  - `Bit 14`: Right Stick Click R3 (`BTN_THUMBR` / Code 318)
  - `Bit 15`: Extra (`BTN_16` / Code 319)
- **Bytes 2–5**: Left Stick X/Y, Right Stick X/Y (`0..255`, neutral = `128`)
- **Bytes 6–7**: Left Trigger (Brake) & Right Trigger (Gas) (`0..255`, rest = `0`)

---

## 🌐 Debug HTTP API (Port 8080)

When the app is open and connected to the local network, you can interact with it via HTTP REST endpoints at `http://<PHONE_IP>:8080`:

| Method | Endpoint | Description | Example Request Body |
| :--- | :--- | :--- | :--- |
| `GET` | `/status` | Connection state, advertising, device info, bonded hosts, report stats | None |
| `GET` | `/discovered` | List nearby discovered Bluetooth devices from active scan | None |
| `POST` | `/scan` | Start or stop Bluetooth inquiry scan | `{"action": "start"}` or `{"action": "stop"}` |
| `POST` | `/advertise` | Start or stop BLE advertising | `{"action": "start"}` or `{"action": "stop"}` |
| `GET` | `/logs?limit=50` | In-memory ring buffer debug logs | None |
| `POST` | `/button` | Tap, press, or release a button | `{"button": "A", "tapMs": 100}` or `{"button": "LT", "pressed": true}` |
| `POST` | `/stick` | Deflect analog stick (`-1.0` to `1.0`) | `{"stick": "left", "x": 1.0, "y": 0.0}` |
| `POST` | `/disconnect` | Disconnect current BLE session | `{}` |
| `POST` | `/send_report` | Send arbitrary 8-byte gamepad report | `{"buttons": 1, "lx": 0.5, "lt": 1.0}` |
| `POST` | `/clear_logs` | Clear in-memory log buffer | `{}` |

---

## 🐧 Linux Verification

Verify gamepad input recognition on Linux using `jstest` or `evtest`:

```bash
# High-level joystick interface
jstest --event /dev/input/js0

# Low-level evdev interface
evtest /dev/input/eventX
```
