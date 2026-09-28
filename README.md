# Quack-Troller 🎮

A low-latency, full-featured virtual **Dual-Mode Bluetooth Gamepad** (Classic HID + BLE HOGP) for Android built with Jetpack Compose. It turns your Android device (e.g. Samsung Galaxy Z Fold 5) into a native hardware controller recognized directly by Linux, Windows, macOS, Android, and gaming consoles without requiring any companion software or drivers on the host.

---

## ✨ Key Highlights & Architecture

### Dual-Mode Controller: Classic HID (0x1124) + BLE HOGP (0x1812)
Genuine wireless controllers (like the Xbox Wireless Controller Model 1708/1914) expose both **Classic Bluetooth HID** and **Bluetooth Low Energy (BLE) HOGP**:
- **Classic Bluetooth HID (`BluetoothHidDevice`, Profile `0x1124`)**: Exposes the standard 8-byte Gamepad SDP descriptor over L2CAP (Control PSM `0x11`, Interrupt PSM `0x13`).
- **BLE HOGP (`BluetoothGattServer`, Service `0x1812`)**: Exposes HID Information, Report Map, Protocol Mode, and Input Report characteristics (`0x2A4D`) with Client Characteristic Configuration Descriptors (CCCD `0x2902`).
- **Multi-Transport Input Streaming**: All buttons, analog sticks, and triggers are dispatched simultaneously to whichever transport the host connects over.

### Authentic Xbox Guide Button Interaction
- **Centered Triad UI**: The header features `[Status Indicator Label]` — `[Quack Guide Button]` — `[Announced BT Name Label]` grouped tightly in the center, with the `Advanced` button positioned in the corner.
- **8-Bit Retro Duck Icon**:
  - **OFF / Disconnected**: Dimmed icon with no border (transparent). Low power mode.
  - **Reconnecting (Single Tap)**: Pulsing **Blue Ring (~1.0 Hz)**. Actively initiates L2CAP HID connections to bonded hosts without prompts.
  - **Pairing / Sync (Long Press)**: Fast-flashing **Yellow Ring (~3.5 Hz)**. Clears old bonds and opens discovery for new hosts.
  - **Connected**: Glowing **Green Ring**. Automatically confirms connection on both host and device.

### Complete Gamepad Controls
- **D-Pad (Directional Pad)**: Digital Up (▲), Down (▼), Left (◀), and Right (▶).
- **Dual Analog Thumbsticks**: Draggable left and right thumbsticks with deadzone normalization and clickable **L3** / **R3** stick clicks.
- **Action Face Buttons**: Color-coded **A**, **B**, **X**, **Y**.
- **Bumpers & Triggers**: Digital **LB** / **RB** bumpers, and dual-mode **LT** / **RT** triggers (digital button click + full analog brake/accelerator axis sweep).
- **Menu Controls**: **SELECT**, **START**, and **HOME** (Mode).

---

## ⚠️ Caveats, Bluetooth Quirks & Workarounds

### 1. The "Asymmetric Bond / Forget" Limbo Problem
#### The Problem
When you remove or unpair a Bluetooth device on one side (either clicking "Forget device" in Windows/Linux settings, or clearing bonds on the Android phone):
- **Android retains or wipes keys independently**: If Android clears the bond, it deletes the Long-Term Encryption Key (LTK) from `/data/misc/bluetooth/bt_config.conf`.
- **The PC still caches the old LTK**: The PC's Bluetooth stack (BlueZ on Linux or Windows BT stack) assumes the pairing is still valid.
- **Silent Handshake Rejection**: When reconnecting, the PC attempts to re-encrypt the link using the old cached key. Android rejects this with a **GATT / SMP Authentication Failure**.
- **Limbo State**: Because the PC thinks it is already bonded, it **never prompts the user with a new pairing PIN/dialog**. The connection sits in a half-open state: Linux may show `Connected: yes` for the phone's audio profile (`Gamepad - Fold 5 (AVRCP)`), but the controller HID profile remains unauthenticated, and no `/dev/input/js*` device node is created.

#### The Workaround
To perform a clean re-pair whenever a connection gets desynchronized:
1. **On Android**: Long-press the Duck icon (Xbox Sync mode). A toast will confirm *"Pairing Sync: Cleared old bonds"*, and the duck ring will flash yellow rapidly.
2. **On the Host PC (Linux / Windows)**:
   - On Linux, remove the cached device record completely:
     ```bash
     bluetoothctl remove <PHONE_BLUETOOTH_MAC>
     # Example: bluetoothctl remove CC:F8:26:F3:81:0F
     ```
   - On Windows: Go to **Settings > Bluetooth & devices**, find the controller, click the three dots, and select **Remove device**.
3. **Re-pair Fresh**: Scan for new devices on the host PC. When prompted, confirm the passkey on both devices.

---

### 2. Classic Bluetooth vs BLE Profile Separation
#### The Problem
Modern smartphones possess a single physical Bluetooth controller with:
- A **Public Classic MAC Address** (e.g. `CC:F8:26:F3:81:0F`)
- A **Randomized / Resolvable Private BLE MAC Address** (e.g. `55:E7:63:32:E3:E9`)

If an Android app only implements BLE HOGP (`0x1812`) and the user connects to the phone's preexisting Classic Bluetooth entry in their PC's device list, the PC connects via BR/EDR. BlueZ attaches Android's built-in media AVRCP profile and does not discover any joystick service because the BLE GATT profile is not registered on the Classic SDP record.

#### The Solution (Implemented in Quack-Troller)
Quack-Troller implements **Dual-Mode** (`BluetoothHidDevice` + `BluetoothGattServer`). It registers the SDP record for `0x1124` directly on the Android Classic Bluetooth stack. When connecting to either MAC address, Linux loads `hid-generic` and registers `/dev/input/js*`.

---

### 3. Active Reconnection (Zero-Prompt Quick Connect)
#### The Problem
Unlike PCs or game consoles which passively listen for controller connections, host operating systems do not continuously scan for idle BLE peripherals in the background to save host battery. Simply starting BLE advertising from the phone is often insufficient to trigger a reconnect if the host is idle.

#### The Solution (Implemented in Quack-Troller)
When you short-press the Duck icon (pulsing blue ring), Quack-Troller looks up your bonded host from Android's system storage and actively initiates outgoing connection handshakes over both transports:
- `hidDevice.connect(bondedHost)`
- `gattServer.connect(bondedHost, false)`

This wakes up the host's HID driver and binds `/dev/input/js*` in **< 400ms** without requiring any user interaction or confirmation prompts on the host.

---

## 🚀 Installation & Deployment

> [!IMPORTANT]
> When installing the APK via ADB, **always pass the argument `--user 0`**. On modern Samsung devices (like Galaxy Z Fold 5 running One UI 6+ / Android 14+), omitting `--user 0` can result in multi-user profile installation failures or missing system Bluetooth permissions.

### Build and Install via ADB

```bash
# 1. Build Debug APK
JAVA_HOME=/usr/lib/jvm/java-21-openjdk ./gradlew assembleDebug

# 2. Install on Device (ALWAYS specify --user 0)
adb -s <DEVICE_SERIAL_OR_IP> install --user 0 -r app/build/outputs/apk/debug/app-debug.apk

# Example:
adb -s RFCW712NTZV install --user 0 -r app/build/outputs/apk/debug/app-debug.apk

# 3. Launch MainActivity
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

When running on local Wi-Fi, the app hosts an embedded REST API at `http://<PHONE_IP>:8080` for diagnostics, test automation, and synthetic input injection:

| Method | Endpoint | Description | Example Request Payload |
| :--- | :--- | :--- | :--- |
| `GET` | `/status` | Connection state, advertising, bonded devices, and report statistics | None |
| `POST` | `/connect` | Actively initiate Classic HID and BLE GATT connection to a specific device | `{"address": "14:75:5B:C0:1B:46"}` |
| `POST` | `/disconnect` | Disconnect current active Bluetooth session | `{}` |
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
# 1. Check if the Linux kernel registered the joystick device node
ls -l /dev/input/js*
cat /proc/bus/input/devices | grep -A 8 -B 2 -i "gamepad\|fold"

# 2. Monitor high-level joystick events
jstest /dev/input/js1

# 3. Monitor raw evdev kernel events
evtest /dev/input/eventX

# 4. Web Gamepad Tester
# Open in Google Chrome / Chromium / Firefox:
https://hardwaretester.com/gamepad
```
