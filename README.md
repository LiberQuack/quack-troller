# Quack-Troller 🎮

A low-latency, full-featured virtual Bluetooth HID Gamepad for Android built with Jetpack Compose. It turns your Android device (e.g. Galaxy Z Fold 5) into a native hardware Bluetooth controller recognized directly by Linux, Windows, macOS, and gaming consoles without requiring custom client software on the host.

---

## ✨ Features

- **Native Bluetooth HID Device Profile**: Registers via Android's `BluetoothHidDevice` API with `SUBCLASS2_JOYSTICK` and low-latency guaranteed L2CAP Quality of Service (QoS). The host OS recognizes it as a true hardware input joystick (`/dev/input/jsX` & `/dev/input/eventX` on Linux).
- **Streamlined Bluetooth Connection Management (Two-Way)**:
  - **Paired Hosts & Available Devices**: The connection dialog features tabs for **Paired** devices and **Available Nearby** devices (via active Bluetooth inquiry scan), allowing direct pairing and connection from inside the app.
  - **Make Discoverable (2m)**: Dedicated button triggers Android's discoverable mode without leaving the app so your PC can discover and connect to the phone immediately.
  - **Automatic Bluetooth Renaming**: Automatically renames the Bluetooth adapter to `Joystick - <Friendly Model>` (e.g. `Joystick - Fold 5`) on app startup, displaying the active name in a read-only badge, and restores the original name automatically on shutdown.
  - **Status Indicator**: Live state badge (Connected / Ready for host / Disconnected).
  - **One-Tap Reconnect & Disconnect**: Quick buttons to initiate or drop HID sessions.
- **Complete Gamepad Controls**:
  - **D-Pad (Directional Pad)**: Digital Forward (▲), Backward (▼), Left (◀), and Right (▶) inputs.
  - **Dual Analog Thumbsticks**: Draggable left and right thumbsticks with deadzone normalization and clickable **L3** / **R3** stick clicks.
  - **Face Buttons**: Colored action buttons (**A**, **B**, **X**, **Y**).
  - **Shoulder Bumpers**: Digital **LB** and **RB**.
  - **Trigger Controls**: Dedicated **LT** and **RT** triggers (dual-mode: digital button click + full analog brake/accelerator axis sweep).
  - **System Buttons**: **SELECT**, **START**, and **MODE** (Home).
- **Embedded Dev / Debug Mode HTTP REST API**:
  - Runs an in-app multi-threaded HTTP server on port `8080` over WiFi.
  - Query device status, scan for nearby hosts, toggle announced names, view buffered logs, programmatically tap buttons, and deflect analog sticks.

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

1. **Launch the App**: Grant requested Bluetooth permissions (`BLUETOOTH_CONNECT`, `BLUETOOTH_ADVERTISE`, `BLUETOOTH_SCAN`).
2. **Status Indicator**:
   - 🟢 **Green**: Connected to host device.
   - 🟡 **Yellow**: SDP record registered and ready for connection.
   - 🔴 **Red**: Bluetooth disconnected or stopped.
3. **Connecting from Phone to PC**:
   - Tap **Connect BT** in the top action bar to open the devices dialog.
   - Choose a host from the **Paired** tab, or switch to **Available** and tap **Scan Now** to find nearby discoverable computers, then tap **Pair & Connect**.
4. **Connecting from PC to Phone**:
   - Tap **Make Discoverable (2m)** in the connection dialog.
   - On the PC, scan for Bluetooth devices. You will see `Joystick - <Friendly Model>` (e.g. `Joystick - Fold 5`). Click connect; Android's HID service accepts the incoming connection.
5. **Bluetooth Name Display**:
   - A read-only pill badge in the top bar displays `BT: Joystick - <Friendly Model>` (e.g. `BT: Joystick - Fold 5`). When the app is closed, the original device name is restored automatically.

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
| :--- | :--- | :--- | :--- |\n| `GET` | `/status` | Connection state, registration, adapter name, bonded hosts, report stats | None |\n| `GET` | `/discovered` | List nearby discovered Bluetooth devices from active scan | None |\n| `POST` | `/scan` | Start or stop Bluetooth inquiry scan | `{\"action\": \"start\"}` or `{\"action\": \"stop\"}` |\n| `POST` | `/rename` | Set or restore announced Bluetooth name | `{\"action\": \"set\", \"name\": \"Android Joystick\"}` or `{\"action\": \"restore\"}` |\n| `GET` | `/logs?limit=50` | In-memory ring buffer debug logs | None |\n| `POST` | `/button` | Tap, press, or release a button | `{\"button\": \"A\", \"tapMs\": 100}` or `{\"button\": \"LT\", \"pressed\": true}` |\n| `POST` | `/stick` | Deflect analog stick (`-1.0` to `1.0`) | `{\"stick\": \"left\", \"x\": 1.0, \"y\": 0.0}` |\n| `POST` | `/connect` | Connect HID to a target host | `{\"address\": \"14:75:5B:C0:1B:46\"}` |\n| `POST` | `/pair` | Initiate pairing and connection with host | `{\"address\": \"14:75:5B:C0:1B:46\"}` |\n| `POST` | `/disconnect` | Disconnect current HID session | `{}` |\n| `POST` | `/send_report` | Send arbitrary 8-byte gamepad report | `{\"buttons\": 1, \"lx\": 0.5, \"lt\": 1.0}` |\n| `POST` | `/clear_logs` | Clear in-memory log buffer | `{}` |\n\n---\n\n## 🐧 Linux Verification\n\nVerify gamepad input recognition on Linux using `jstest` or `evtest`:\n\n```bash\n# High-level joystick interface\njstest --event /dev/input/js0\n\n# Low-level evdev interface\nevtest /dev/input/eventX\n```\n