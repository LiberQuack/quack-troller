# Quack-Troller 🎮

A low-latency, full-featured virtual Bluetooth HID Gamepad for Android built with Jetpack Compose. It turns your Android device (e.g. Galaxy Z Fold 5) into a native hardware Bluetooth controller recognized directly by Linux, Windows, macOS, and gaming consoles without requiring custom client software on the host.

---

## ✨ Features

- **Native Bluetooth HID Device Profile**: Registers via Android's `BluetoothHidDevice` API. The host OS recognizes it as a true hardware input joystick (`/dev/input/jsX` & `/dev/input/eventX` on Linux).
- **In-App Bluetooth Connection Management**:
  - Live connection status banner with real-time state indicator (Connected / Ready / Error).
  - One-tap **Connect BT** button that opens a paired device selector dialog to establish HID links directly from the app.
  - One-tap **Disconnect** button to release active HID sessions.
  - Shortcut button to open system Bluetooth settings.
- **Complete Gamepad Controls**:
  - **D-Pad (Directional Pad)**: Digital Forward (▲), Backward (▼), Left (◀), and Right (▶) inputs.
  - **Dual Analog Thumbsticks**: Draggable left and right thumbsticks with deadzone normalization and clickable **L3** / **R3** stick clicks.
  - **Face Buttons**: Colored action buttons (**A**, **B**, **X**, **Y**).
  - **Shoulder Bumpers**: Digital **LB** and **RB**.
  - **Trigger Controls**: Dedicated **LT** and **RT** triggers (dual-mode: digital button click + full analog brake/accelerator axis sweep).
  - **System Buttons**: **SELECT**, **START**, and **MODE** (Home).
- **Embedded Dev / Debug Mode HTTP REST API**:
  - Runs an in-app multi-threaded HTTP server on port `8080` over WiFi.
  - Query device status, view buffered logs, programmatically tap buttons, move analog sticks, and manage pairing.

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
adb -s 192.168.15.27:36071 install --user 0 -r app/build/outputs/apk/debug/app-debug.apk

# 3. Launch MainActivity
adb -s 192.168.15.27:36071 shell am start -n com.example.btgamepad/.MainActivity
```

---

## 📱 In-App Controls & Connection

1. **Launch the App**: Grant requested Bluetooth permissions (`BLUETOOTH_CONNECT`, `BLUETOOTH_ADVERTISE`).
2. **Status Indicator**:
   - 🟢 **Green**: Connected to host device.
   - 🟡 **Yellow**: SDP record registered and ready for connection.
   - 🔴 **Red**: Bluetooth disconnected or stopped.
3. **Connecting**:
   - Tap **Connect BT** in the top action bar to open the paired host dialog.
   - Select your PC/host from the paired list to connect immediately.
   - Or tap the **Settings** icon to open the Android system Bluetooth screen and pair with a new host.
   - When connected, the button changes to a red **Disconnect** button.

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
| `GET` | `/status` | Connection state, registration, bonded hosts, report stats | None |
| `GET` | `/logs?limit=50` | In-memory ring buffer debug logs | None |
| `POST` | `/button` | Tap, press, or release a button | `{"button": "A", "tapMs": 100}` or `{"button": "LT", "pressed": true}` |
| `POST` | `/stick` | Deflect analog stick (`-1.0` to `1.0`) | `{"stick": "left", "x": 1.0, "y": 0.0}` |
| `POST` | `/connect` | Connect HID to a target host | `{"address": "14:75:5B:C0:1B:46"}` |
| `POST` | `/disconnect` | Disconnect current HID session | `{}` |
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
