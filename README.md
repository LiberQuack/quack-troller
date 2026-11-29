# Quack-Troller 🎮

A low-latency, streamlined virtual **Bluetooth Low Energy Gamepad (BLE HOGP)** for Android built with Jetpack Compose. It turns your Android device (e.g. Samsung Galaxy Z Fold 5) into a native hardware controller recognized directly by Linux, Windows, macOS, Android, and gaming consoles without requiring any companion software or drivers on the host.

---

## ✨ Key Highlights & Architecture

### Pure BLE HOGP (HID over GATT Profile, Service 0x1812)
By focusing exclusively on **BLE HOGP**, Quack-Troller eliminates dual-mode L2CAP collisions, false disconnects, and transport race conditions:
- **BLE HOGP (`BluetoothGattServer`, Service `0x1812`)**: Exposes HID Information (`0x2A4A`), Report Map (`0x2A4B`), Protocol Mode (`0x2A4E`), and Input Report characteristics (`0x2A4D`) with Client Characteristic Configuration Descriptors (CCCD `0x2902`) and Report Reference Descriptors (`0x2908`).
- **Device Information Service (`0x180A`)**: Reports Valve Steam Controller PnP ID (VID `0x28DE`, PID `0x11FF`, v`0x0100`) and Manufacturer `"Valve Software"` for instant native driver binding.
- **Battery Service (`0x180F`)**: Exposes 100% battery level.
- **Zero-Latency Notification Streaming**: Dispatches 8-byte HID reports directly to the connected host over BLE notifications.

### Streamlined Connecting & Pairing Handshake
- **Disconnect REALLY Disconnects**:
  - When you tap **Disconnect** (or send `POST /disconnect`), advertising and discovery are immediately shut down, GATT connections are severed cleanly, and incoming connection attempts while in `OFF` mode are proactively rejected.
  - The controller will not enter zombie reconnect loops.
- **Pairing Mode Accepts All Connections**:
  - When in `PAIRING` mode (Guide long-press / sync), the controller accepts incoming connections in **all scenarios no matter what**.
  - Pairing uses **Numeric Comparison** (both Android and desktop hosts report `DisplayYesNo` IO capability, so the Bluetooth spec mandates it). The status label switches to **"Confirm pairing on phone and on <host>"** — accept the system dialog on both sides. There is no auto-confirm; Android only lets privileged system apps (`BLUETOOTH_PRIVILEGED`) auto-accept or change IO capability, so a stock phone cannot do Just Works here.
  - **Host still remembers, phone forgot** (Guide long-press wipes bonds): no need to `bluetoothctl remove` on the host. When the host encrypts with its stale LTK the phone answers *Key Missing*; BlueZ then starts a fresh SMP pairing and the same confirm dialogs appear on both sides. Bonds are rewritten in place.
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
> **Always specify `--user 0`**: When installing the APK via ADB, **always pass the argument `--user 0`**. On modern Samsung devices (like Galaxy Z Fold 5 running One UI 6+ / Android 14+), omitting `--user 0` can result in multi-user profile installation failures or missing system Bluetooth permissions.

### Build and Install via ADB

```bash
# 1. Build Debug APK
JAVA_HOME=/usr/lib/jvm/java-21-openjdk ./gradlew assembleDebug

# 2. Install on Device (ALWAYS specify --user 0)
adb -s <DEVICE_SERIAL_OR_IP> install --user 0 -r app/build/outputs/apk/debug/app-debug.apk

# Example:
adb -s RFCW712NTZV install --user 0 -r app/build/outputs/apk/debug/app-debug.apk

# 3. Launch MainActivity
adb -s <DEVICE_SERIAL_OR_IP> shell am start -n com.example.btgamepad/.MainActivity

# Example:
adb -s RFCW712NTZV shell am start -n com.example.btgamepad/.MainActivity
```

---

## 🖥️ Desktop Web & Gamepad Server (`quack-troller-server`)

Serve the Quack-Troller gamepad directly from your desktop! Any web client (mobile phone, tablet, or secondary PC browser) on your local Wi-Fi can open the web link, render the identical gamepad UI, and stream inputs with sub-millisecond latency directly into a Linux `/dev/uinput` virtual controller recognized by Steam, emulators, and games.

### ✨ Highlights
- **Blazing-Fast Rust Daemon**: Single standalone binary (~4 MB) built with `tokio` and `axum` with zero external runtime dependencies.
- **Same controller UI as the app**: the web client is the Android app's Compose widgets and layout editor (`controller/` module) compiled to WebAssembly. Layouts edited in the browser are saved on the desktop and synced to every connected browser.
- **Smart Network Adapter Selection**: Queries the kernel routing table to automatically select the reachable LAN/Wi-Fi adapter, ignoring Docker bridges (`docker0`, `br-*`), loopback, or VM interfaces (`virbr0`).
- **QR Code Quick Connect**:
  - **Desktop GUI Window**: When a display (`$WAYLAND_DISPLAY` or `$DISPLAY`) is detected, opens a clean desktop GUI with the QR code, plain text URL, "Copy Link" button, and live network adapter switcher.
  - **Terminal / Headless Mode**: When running over SSH or without a display (or with `--terminal-only`), renders a crisp Unicode QR code directly inside the terminal.
- **Direct Linux `/dev/uinput` Controller**: Registers as `/dev/input/jsX` and `/dev/input/eventX` (Valve Steam Controller VID `0x28DE`, PID `0x11FF`).
- **Browser support**: needs WebAssembly GC (Chrome/Edge 119+, Firefox 120+, Safari 18.2+). First load is about 5 MB (gzipped).

### 🚀 Running the Desktop Server

```bash
# 1. Build the web client (Compose for Web) into desktop-server/web
./gradlew :controller:syncWebClient

# 2. Build release binary
cd desktop-server
cargo build --release

# 3. Run the server (auto-detects display, network adapter, and binds to port 8080)
./target/release/quack-troller-server --port 8080

# Optional flags:
# Force terminal-only QR code (headless / SSH):
./target/release/quack-troller-server --terminal-only

# Manually specify network interface or IP:
./target/release/quack-troller-server --interface wlan0
./target/release/quack-troller-server --ip 192.168.1.216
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

## 🛠 Debugging over ADB

The app has no debug server; everything goes through `adb`:

```bash
# Logs
adb logcat -s BleGamepadServer MainActivity GamepadOverlayService

# Find on-screen controls (duck, buttons) and their bounds
adb shell uiautomator dump /sdcard/ui.xml && adb pull /sdcard/ui.xml

# Tap / long-press / hold a control at its center (x y)
adb shell input tap 1200 60                       # duck: connect / disconnect
adb shell input swipe 1200 60 1200 60 1500        # duck long-press: forget host + pair
adb shell input swipe 1900 700 1900 700 2000      # hold a button for 2s
adb shell input swipe 300 700 450 700 800         # drag a stick

# Saved host
adb shell run-as com.example.btgamepad cat shared_prefs/bt_gamepad_prefs.xml
```

---

## 🐧 Linux Verification & Testing

Verify that your Linux system recognizes the controller and receives input events:

```bash
# 1. Check if the Linux kernel registered the joystick device node
ls -l /dev/input/js*
cat /proc/bus/input/devices | grep -A 8 -B 2 -i "28de:11ff\|gamepad"

# 2. Monitor high-level joystick events
jstest /dev/input/js1

# 3. Monitor raw evdev kernel events
evtest /dev/input/eventX

# 4. Web Gamepad Tester
# Open in Google Chrome / Brave / Firefox:
https://hardwaretester.com/gamepad
```

---

## 🔍 Troubleshooting: "Connected" on App but Inputs Not Recognized on Linux

If the phone UI shows **Connected** (Green duck icon), but inputs do not appear on `https://hardwaretester.com/gamepad` or in `jstest`, check the following three common causes:

### 1. Dual-Mode Trap: Classic Bluetooth (BR/EDR) vs. BLE HOGP Link
- **The Issue**: Dual-mode Android devices (e.g. Galaxy Z Fold 5) present both Classic Bluetooth (BR/EDR) and Bluetooth Low Energy (BLE) transports. If your Linux host connects only to the phone's Classic Bluetooth profile, BlueZ binds it as an audio/media endpoint (`Gamepad - Fold 5 (AVRCP)` under `/proc/bus/input/devices`), but **not** as a joystick.
- **Symptom**: the app shows Connected, but no joystick appears on the other device.
- **Diagnosis**:
  ```bash
  # Check if an actual HID input node exists (Vendor 28de Product 11ff)
  cat /proc/bus/input/devices | grep -E "28de|11ff|uhid"
  ```
  If you only see `(AVRCP)` and no `uhid/0005:28DE:11FF` node, the BLE HOGP session is not connected.
- **Resolution**:
  - Connect specifically to the BLE HOGP advertisement:
    ```bash
    # Scan for LE devices
    bluetoothctl --timeout 5 scan le
    # Connect to the BLE advertisement address for the controller
    bluetoothctl connect <BLE_DEVICE_MAC>
    ```
  - Or tap the duck to make the controller reconnect to the saved host.
  - Once HOGP completes the GATT handshake, BlueZ's `uhid` driver registers `/dev/input/jsX` and `/dev/input/eventX`.

### 2. Pairing Times Out After ~30s ("Pairing not confirmed by <host>")
- **The Issue**: Pairing is Numeric Comparison. If either side does not accept its dialog within the SMP timeout (30s), Android drops the bond (`BOND_BONDING -> BOND_NONE`) and the app falls back to Pairing mode. On Linux, `bluetoothctl connect` from a non-interactive shell has **no agent** to answer the confirmation — BlueZ reports `br-connection-key-missing` and gives up silently.
- **Fix**: Pair from the desktop Bluetooth applet (KDE/GNOME register an agent and show the confirm dialog), or in an interactive `bluetoothctl` session (`agent on`, `default-agent`, then `pair`/`connect` and answer `yes`). Accept the matching dialog on the phone too.

### 3. Reconnect Never Happens After a PC Reboot (Linux, BlueZ ≤ 5.88)
- **The Issue**: The phone is bonded over both Classic and LE. For such dual-mode devices BlueZ never sets the kernel's *Address Resolution* device flag ([bluez/bluez#2356](https://github.com/bluez/bluez/issues/2356), closed as not planned), so the controller cannot resolve the phone's private LE address. Linux sees the advertisement but never connects; the app shows "Nothing is connecting". It works right after pairing and breaks after the next reboot or `bluetoothd` restart.
- **Fix**: set the flag every time Bluetooth starts (replace the address with your phone's):
  ```bash
  # /etc/systemd/system/bluetooth.service.d/phone-gamepad.conf
  [Service]
  ExecStartPost=/bin/sh -c 'sleep 2; /usr/bin/btmgmt set-flags -t 1 -f 4 CC:F8:26:F3:81:0F'
  ```
  Then `systemctl daemon-reload && systemctl restart bluetooth`.

### 4. Browser Gamepad API Activation Requirement
- **The Issue**: By HTML5 Gamepad specification, browsers (Google Chrome, Brave, Edge, Firefox) **will NOT expose any connected gamepad** to web pages (including `https://hardwaretester.com/gamepad`) or fire `gamepadconnected` until a physical button is pressed while the browser tab is focused and active.
- **Fix**:
  - Click on the `https://hardwaretester.com/gamepad` browser tab to focus the window.
  - Press any button on the controller (or `adb shell input tap` on a button).
  - The controller `Gamepad - Fold 5 (STANDARD GAMEPAD Vendor: 28de Product: 11ff)` will immediately appear on the tester with 17 buttons and 4 axes.
