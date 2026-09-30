package com.example.btgamepad

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.ParcelUuid
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.example.btgamepad.ble.AndroidBlePlatformDriver
import com.example.btgamepad.ble.state.BleConnectionStateMachine
import com.example.btgamepad.ble.state.BlePlatformActions
import com.example.btgamepad.ble.state.BleState
import com.example.btgamepad.ble.state.BleSystemEvent
import com.example.btgamepad.ble.state.BleUiEvent
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

enum class ControllerState {
    OFF,          // Disconnected, sleep mode, advertising stopped, GATT server closed
    RECONNECTING, // Slow pulse ~1.0 Hz (actively targeting/reconnecting to host)
    PAIRING,      // Fast blink ~3.5 Hz (open discovery, accept all connections)
    CONNECTED     // Solid light (actively linked and streaming reports)
}

object XboxButtons {
    // Linux evdev & Chromium Standard Gamepad mapping
    const val A          = 1 shl 0  // input.buttons[0]  (BTN_A / 304)       -> Standard Gamepad B0 (A)
    const val B          = 1 shl 1  // input.buttons[1]  (BTN_B / 305)       -> Standard Gamepad B1 (B)
    const val C          = 1 shl 2  // input.buttons[2]  (BTN_C / 306)
    const val X          = 1 shl 3  // input.buttons[3]  (BTN_X / 307)       -> Standard Gamepad B2 (X)
    const val Y          = 1 shl 4  // input.buttons[4]  (BTN_Y / 308)       -> Standard Gamepad B3 (Y)
    const val Z          = 1 shl 5  // input.buttons[5]  (BTN_Z / 309)
    const val LB         = 1 shl 6  // input.buttons[6]  (BTN_TL / 310)      -> Standard Gamepad B4 (LB)
    const val RB         = 1 shl 7  // input.buttons[7]  (BTN_TR / 311)      -> Standard Gamepad B5 (RB)
    const val LT_DIGITAL = 1 shl 8  // input.buttons[8]  (BTN_TL2 / 312)
    const val RT_DIGITAL = 1 shl 9  // input.buttons[9]  (BTN_TR2 / 313)
    const val VIEW       = 1 shl 10 // input.buttons[10] (BTN_SELECT / 314)  -> Standard Gamepad B8 (View)
    const val MENU       = 1 shl 11 // input.buttons[11] (BTN_START / 315)   -> Standard Gamepad B9 (Menu)
    const val GUIDE      = 1 shl 12 // input.buttons[12] (BTN_MODE / 316)    -> Standard Gamepad B16 (Xbox)
    const val LSB        = 1 shl 13 // input.buttons[13] (BTN_THUMBL / 317)  -> Standard Gamepad B10 (L3)
    const val RSB        = 1 shl 14 // input.buttons[14] (BTN_THUMBR / 318)  -> Standard Gamepad B11 (R3)
    const val SHARE      = 1 shl 15 // input.buttons[15] (BTN_EXTRA / 319)   -> Standard Gamepad B17 (Share)

    // Virtual D-Pad flags for internal Hat switch calculation
    const val DPAD_UP    = 1 shl 16
    const val DPAD_DOWN  = 1 shl 17
    const val DPAD_LEFT  = 1 shl 18
    const val DPAD_RIGHT = 1 shl 19
}

class GamepadState {
    var buttons: Int = 0
    var dpadHat: Byte = 0
    var leftStickX: Int = 32768
    var leftStickY: Int = 32768
    var rightStickX: Int = 32768
    var rightStickY: Int = 32768
    var leftTrigger: Int = 0
    var rightTrigger: Int = 0

    fun buildReport(): ByteArray {
        val report = ByteArray(16)

        // Bytes 0-1: Left Thumbstick X (16-bit uint LE, centered at 32768 = 0x8000)
        val lx = leftStickX.coerceIn(0, 65535)
        report[0] = (lx and 0xFF).toByte()
        report[1] = ((lx shr 8) and 0xFF).toByte()

        // Bytes 2-3: Left Thumbstick Y (16-bit uint LE, centered at 32768 = 0x8000)
        val ly = leftStickY.coerceIn(0, 65535)
        report[2] = (ly and 0xFF).toByte()
        report[3] = ((ly shr 8) and 0xFF).toByte()

        // Bytes 4-5: Right Thumbstick X (16-bit uint LE, centered at 32768 = 0x8000)
        val rx = rightStickX.coerceIn(0, 65535)
        report[4] = (rx and 0xFF).toByte()
        report[5] = ((rx shr 8) and 0xFF).toByte()

        // Bytes 6-7: Right Thumbstick Y (16-bit uint LE, centered at 32768 = 0x8000)
        val ry = rightStickY.coerceIn(0, 65535)
        report[6] = (ry and 0xFF).toByte()
        report[7] = ((ry shr 8) and 0xFF).toByte()

        // Byte 8: LT Lower 8 bits (of 10-bit Left Brake, 0..1023)
        val lt = leftTrigger.coerceIn(0, 1023)
        val rt = rightTrigger.coerceIn(0, 1023)
        report[8] = (lt and 0xFF).toByte()

        // Byte 9: Packed LT/RT boundary: Bits 0-1: LT Upper (8-9); Bits 2-7: RT Lower (0-5)
        val ltUpper = (lt shr 8) and 0x03
        val rtLower = (rt and 0x3F) shl 2
        report[9] = (ltUpper or rtLower).toByte()

        // Byte 10: RT Upper & D-Pad: Bits 0-3: RT Upper (6-9); Bits 4-7: Hat Switch
        val rtUpper = (rt shr 6) and 0x0F
        val hat = if (dpadHat != 0.toByte()) {
            dpadHat.toInt() and 0x0F
        } else {
            calculateHat(buttons).toInt() and 0x0F
        }
        report[10] = (rtUpper or (hat shl 4)).toByte()

        // Byte 11: Buttons Bank 1:
        // Bit 0: A, Bit 1: B, Bit 2: gap(0), Bit 3: X, Bit 4: Y, Bit 5: gap(0), Bit 6: LB, Bit 7: RB
        var bank1 = 0
        if ((buttons and BleGamepadServer.BTN_A) != 0) bank1 = bank1 or (1 shl 0)
        if ((buttons and BleGamepadServer.BTN_B) != 0) bank1 = bank1 or (1 shl 1)
        if ((buttons and BleGamepadServer.BTN_X) != 0) bank1 = bank1 or (1 shl 3)
        if ((buttons and BleGamepadServer.BTN_Y) != 0) bank1 = bank1 or (1 shl 4)
        if ((buttons and BleGamepadServer.BTN_LB) != 0) bank1 = bank1 or (1 shl 6)
        if ((buttons and BleGamepadServer.BTN_RB) != 0) bank1 = bank1 or (1 shl 7)
        report[11] = bank1.toByte()

        // Byte 12: Buttons Bank 2:
        // Bits 0-1: (0), Bit 2: Select/View, Bit 3: Start/Menu, Bit 4: Guide, Bit 5: LSB (L3), Bit 6: RSB (R3), Bit 7: (0)
        var bank2 = 0
        if ((buttons and BleGamepadServer.BTN_VIEW) != 0) bank2 = bank2 or (1 shl 2)
        if ((buttons and BleGamepadServer.BTN_MENU) != 0) bank2 = bank2 or (1 shl 3)
        if ((buttons and BleGamepadServer.BTN_GUIDE) != 0) bank2 = bank2 or (1 shl 4)
        if ((buttons and BleGamepadServer.BTN_LSB) != 0) bank2 = bank2 or (1 shl 5)
        if ((buttons and BleGamepadServer.BTN_RSB) != 0) bank2 = bank2 or (1 shl 6)
        report[12] = bank2.toByte()

        // Byte 13: Buttons Bank 3:
        // Bit 0: Share, Bits 1-7: (0)
        var bank3 = 0
        if ((buttons and BleGamepadServer.BTN_SHARE) != 0) bank3 = bank3 or (1 shl 0)
        report[13] = bank3.toByte()

        // Bytes 14-15: System Telemetry (reserved padding)
        report[14] = 0x00
        report[15] = 0x00

        return report
    }

    companion object {
        fun calculateHat(buttons: Int): Byte {
            val up = (buttons and XboxButtons.DPAD_UP) != 0
            val down = (buttons and XboxButtons.DPAD_DOWN) != 0
            val left = (buttons and XboxButtons.DPAD_LEFT) != 0
            val right = (buttons and XboxButtons.DPAD_RIGHT) != 0

            return when {
                up && right -> 2.toByte()
                down && right -> 4.toByte()
                down && left -> 6.toByte()
                up && left -> 8.toByte()
                up -> 1.toByte()
                right -> 3.toByte()
                down -> 5.toByte()
                left -> 7.toByte()
                else -> 0.toByte()
            }
        }
    }
}

@SuppressLint("MissingPermission")
class BleGamepadServer(private val context: Context) {

    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    val adapter: BluetoothAdapter? = bluetoothManager.adapter
    private var advertiser: BluetoothLeAdvertiser? = null
    private var gattServer: BluetoothGattServer? = null

    var connectedDevice: BluetoothDevice? = null
        private set

    private var inputReportChar: BluetoothGattCharacteristic? = null
    private var outputReportChar: BluetoothGattCharacteristic? = null

    // Neutral 16-byte initial state (Sticks at 32768 = 0x8000 -> LE [0x00, 0x80])
    private var lastReportBytes = ByteArray(16).apply {
        this[0] = 0x00
        this[1] = 0x80.toByte()
        this[2] = 0x00
        this[3] = 0x80.toByte()
        this[4] = 0x00
        this[5] = 0x80.toByte()
        this[6] = 0x00
        this[7] = 0x80.toByte()
    }

    private val _connectionStatus = MutableStateFlow("Idle")
    val connectionStatus: StateFlow<String> = _connectionStatus.asStateFlow()

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _controllerState = MutableStateFlow(ControllerState.OFF)
    val controllerState: StateFlow<ControllerState> = _controllerState.asStateFlow()

    private val prefs = context.getSharedPreferences("bt_gamepad_prefs", Context.MODE_PRIVATE)

    val driver: AndroidBlePlatformDriver by lazy {
        AndroidBlePlatformDriver(context, adapter, this, prefs)
    }

    private val _bleState = MutableStateFlow<BleState>(BleState.Deactivated)
    val bleState: StateFlow<BleState> = _bleState.asStateFlow()

    val stateMachine: BleConnectionStateMachine by lazy {
        BleConnectionStateMachine(driver).apply {
            onStateChanged = { state ->
                _bleState.value = state
                when (state) {
                    is BleState.Deactivated -> {
                        _controllerState.value = ControllerState.OFF
                        _connectionStatus.value = "Disconnected"
                    }
                    is BleState.Reconnecting -> {
                        _controllerState.value = ControllerState.RECONNECTING
                        _connectionStatus.value = "Reconnecting (attempt ${state.attempt})..."
                    }
                    is BleState.Pairing -> {
                        _controllerState.value = ControllerState.PAIRING
                        _connectionStatus.value = "Pairing / Sync"
                    }
                    is BleState.PairingBonding -> {
                        _controllerState.value = ControllerState.PAIRING
                        _connectionStatus.value = "Bonding: ${state.address}..."
                    }
                    is BleState.Connected -> {
                        _controllerState.value = ControllerState.CONNECTED
                        _connectionStatus.value = "Connected: ${connectedDevice?.name ?: state.deviceAddress}"
                    }
                }
            }
        }
    }

    @Volatile
    private var isPairingActive = false

    private var stateTimeoutJob: Job? = null

    private val _isAdvertising = MutableStateFlow(false)
    val isAdvertising: StateFlow<Boolean> = _isAdvertising.asStateFlow()

    // Discovery / Scan state
    private val _discoveredDevices = MutableStateFlow<List<BluetoothDevice>>(emptyList())
    val discoveredDevices: StateFlow<List<BluetoothDevice>> = _discoveredDevices.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val discoveredMap = ConcurrentHashMap<String, BluetoothDevice>()

    // Track original device name so it can be restored on exit
    private var originalAdapterName: String?
        get() = prefs.getString("original_adapter_name", null)
        set(value) = prefs.edit().putString("original_adapter_name", value).apply()

    private val _lastConnectedName = MutableStateFlow<String>(prefs.getString("last_connected_name", "") ?: "")
    val lastConnectedName: StateFlow<String> = _lastConnectedName.asStateFlow()

    private var lastConnectedAddress: String?
        get() = prefs.getString(AndroidBlePlatformDriver.KEY_LAST_DEVICE, null)
            ?: prefs.getString("last_connected_address", null)
        set(value) {
            if (value != null) {
                prefs.edit()
                    .putString("last_connected_address", value)
                    .putString(AndroidBlePlatformDriver.KEY_LAST_DEVICE, value)
                    .apply()
            } else {
                prefs.edit()
                    .remove("last_connected_address")
                    .remove(AndroidBlePlatformDriver.KEY_LAST_DEVICE)
                    .apply()
            }
        }

    fun updateLastConnected(device: BluetoothDevice) {
        val name = device.name ?: device.address
        if (name.isNotEmpty() && name != "Unknown") {
            _lastConnectedName.value = name
            lastConnectedAddress = device.address
            prefs.edit()
                .putString("last_connected_name", name)
                .putString("last_connected_address", device.address)
                .putString(AndroidBlePlatformDriver.KEY_LAST_DEVICE, device.address)
                .apply()
            DebugLogManager.d(TAG, "Updated last connected: $name (${device.address})")
        }
    }

    fun updateLastConnectedName(name: String, address: String? = null) {
        if (name.isNotEmpty() && name != "Unknown") {
            _lastConnectedName.value = name
            val editor = prefs.edit().putString("last_connected_name", name)
            if (address != null) {
                lastConnectedAddress = address
                editor.putString("last_connected_address", address)
            }
            editor.apply()
        }
    }

    fun clearLastConnected() {
        DebugLogManager.i(TAG, "Clearing Last Connected state")
        _lastConnectedName.value = ""
        lastConnectedAddress = null
        prefs.edit()
            .remove("last_connected_name")
            .remove("last_connected_address")
            .remove(AndroidBlePlatformDriver.KEY_LAST_DEVICE)
            .apply()
    }

    fun onDeviceUnbonded(device: BluetoothDevice) {
        val currentLast = _lastConnectedName.value
        val lastAddr = lastConnectedAddress
        val matchesName = currentLast.isNotEmpty() && (device.name == currentLast || device.address == currentLast)
        val matchesAddr = !lastAddr.isNullOrEmpty() && device.address.equals(lastAddr, ignoreCase = true)
        if (matchesName || matchesAddr) {
            DebugLogManager.i(TAG, "Last connected device (${device.name ?: device.address}) unbonded/forgotten. Clearing Last Connected.")
            clearLastConnected()
        }
        validateLastConnected()
    }

    fun validateLastConnected() {
        val currentLast = _lastConnectedName.value
        val lastAddr = lastConnectedAddress
        if (currentLast.isEmpty() && lastAddr.isNullOrEmpty()) return

        val bonded = getBondedDevices()
        if (bonded.isEmpty()) {
            DebugLogManager.i(TAG, "No bonded devices remaining. Clearing Last Connected.")
            clearLastConnected()
            return
        }

        val exists = bonded.any { dev ->
            (!lastAddr.isNullOrEmpty() && dev.address.equals(lastAddr, ignoreCase = true)) ||
            (currentLast.isNotEmpty() && (dev.name == currentLast || dev.address == currentLast))
        }
        if (!exists) {
            DebugLogManager.i(TAG, "Last connected device ($currentLast / $lastAddr) is no longer in bonded devices list. Clearing.")
            clearLastConnected()
        }
    }

    private val _currentBluetoothName = MutableStateFlow<String>(CONTROLLER_NAME)
    val currentBluetoothName: StateFlow<String> = _currentBluetoothName.asStateFlow()

    @Volatile
    private var isStarted = false
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    // Realtime gamepad input states
    var currentButtons: Int = 0
        private set
    var currentLx: Float = 0f
        private set
    var currentLy: Float = 0f
        private set
    var currentRx: Float = 0f
        private set
    var currentRy: Float = 0f
        private set
    var currentLt: Float = 0f
        private set
    var currentRt: Float = 0f
        private set

    val reportsSentCount = AtomicLong(0)
    var lastSendSuccess: Boolean = false
        private set
    var lastSendTimeMs: Long = 0L
        private set

    // State coalescing buffer for high-frequency input streaming
    private val pendingReport = AtomicReference<ByteArray?>(null)
    private val isNotificationInFlight = AtomicBoolean(false)
    @Volatile
    private var lastNotificationDispatchTimeMs: Long = 0L

    // Vibrator for Haptic Force Feedback
    private val vibrator: Vibrator? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    val classicHidServer = com.example.btgamepad.classic.ClassicHidServer(
        context = context,
        adapter = adapter,
        reportMap = GAMEPAD_REPORT_MAP,
        onConnectionChange = { device, state ->
            val devInfo = device?.name ?: device?.address ?: "Unknown"
            DebugLogManager.i(TAG, "Classic HID onConnectionChange: dev=$devInfo, state=$state")
            if (state == android.bluetooth.BluetoothProfile.STATE_CONNECTED && device != null) {
                stateTimeoutJob?.cancel()
                isPairingActive = false
                connectedDevice = device
                _isConnected.value = true
                _controllerState.value = ControllerState.CONNECTED
                _connectionStatus.value = "Connected: $devInfo"
                updateLastConnected(device)
                stateMachine.onSystemEvent(com.example.btgamepad.ble.state.BleSystemEvent.ConnectionSuccess(device.address))
            } else if (state == android.bluetooth.BluetoothProfile.STATE_DISCONNECTED) {
                val gattActive = try {
                    val gattDevices = bluetoothManager.getConnectedDevices(android.bluetooth.BluetoothProfile.GATT_SERVER)
                    gattDevices.any { it.address.equals(device?.address, ignoreCase = true) }
                } catch (_: Exception) { false }
                if (!gattActive) {
                    _isConnected.value = false
                    if (stateMachine.currentState is com.example.btgamepad.ble.state.BleState.Connected) {
                        _controllerState.value = ControllerState.OFF
                        _connectionStatus.value = "Disconnected"
                        stateMachine.onSystemEvent(com.example.btgamepad.ble.state.BleSystemEvent.ConnectionFailed("Classic HID Disconnected"))
                    }
                }
            }
        }
    )

    private var clientGatt: android.bluetooth.BluetoothGatt? = null

    // Symmetric GATT client loopback connection for requesting low-latency CONNECTION_PRIORITY_HIGH
    private val clientGattCallback = object : android.bluetooth.BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: android.bluetooth.BluetoothGatt?, status: Int, newState: Int) {
            val dev = gatt?.device
            val devInfo = dev?.name ?: dev?.address ?: "Unknown"
            DebugLogManager.i(TAG, "clientGatt onConnectionStateChange: $devInfo, status=$status, newState=$newState")
            if (newState == android.bluetooth.BluetoothProfile.STATE_CONNECTED) {
                DebugLogManager.i(TAG, "LE link actively established to $devInfo via clientGatt -> Requesting CONNECTION_PRIORITY_HIGH")
                val prioritySuccess = gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                DebugLogManager.i(TAG, "requestConnectionPriority(CONNECTION_PRIORITY_HIGH) result: $prioritySuccess")
                gatt?.discoverServices()
            } else if (newState == android.bluetooth.BluetoothProfile.STATE_DISCONNECTED) {
                DebugLogManager.i(TAG, "clientGatt confirmed disconnected over the air from $devInfo. Closing handle.")
                try { gatt?.close() } catch (_: Exception) {}
                if (clientGatt == gatt) clientGatt = null
            }
        }
    }

    companion object {
        const val TAG = "BleGamepadServer"
        const val CONTROLLER_NAME = "Xbox Wireless Controller"

        // Authentic Microsoft Xbox Wireless Controller Series X|S (Model 1914) Identity
        // Source = USB (0x02), VID = 0x045E (Microsoft Corporation), PID = 0x0B13 (Xbox Series X), Rev = 0x0505 (v5.5 BLE)
        val PNP_ID_BYTES = byteArrayOf(0x02, 0x5E, 0x04, 0x13, 0x0B, 0x05, 0x05)
        const val MANUFACTURER_NAME = "Microsoft Corporation"
        const val MODEL_NUMBER = "Model 1914"
        const val SERIAL_NUMBER = "000000000001"
        const val FIRMWARE_REVISION = "5.15.3168.0"

        // Standard Bluetooth SIG UUIDs
        val UUID_SERVICE_GAP: UUID      = UUID.fromString("00001800-0000-1000-8000-00805F9B34FB")
        val UUID_CHAR_DEVICE_NAME: UUID = UUID.fromString("00002A00-0000-1000-8000-00805F9B34FB")
        val UUID_CHAR_APPEARANCE: UUID  = UUID.fromString("00002A01-0000-1000-8000-00805F9B34FB")
        val UUID_CHAR_PPCP: UUID        = UUID.fromString("00002A04-0000-1000-8000-00805F9B34FB")

        val UUID_SERVICE_DEV_INFO: UUID = UUID.fromString("0000180A-0000-1000-8000-00805F9B34FB")
        val UUID_CHAR_PNP_ID: UUID     = UUID.fromString("00002A50-0000-1000-8000-00805F9B34FB")
        val UUID_CHAR_MFR_NAME: UUID   = UUID.fromString("00002A29-0000-1000-8000-00805F9B34FB")
        val UUID_CHAR_MODEL_NUM: UUID  = UUID.fromString("00002A24-0000-1000-8000-00805F9B34FB")
        val UUID_CHAR_SERIAL_NUM: UUID = UUID.fromString("00002A25-0000-1000-8000-00805F9B34FB")
        val UUID_CHAR_FW_REV: UUID     = UUID.fromString("00002A26-0000-1000-8000-00805F9B34FB")

        val UUID_SERVICE_BATTERY: UUID  = UUID.fromString("0000180F-0000-1000-8000-00805F9B34FB")
        val UUID_CHAR_BATTERY: UUID     = UUID.fromString("00002A19-0000-1000-8000-00805F9B34FB")

        val UUID_SERVICE_HOGP: UUID     = UUID.fromString("00001812-0000-1000-8000-00805F9B34FB")
        val UUID_CHAR_HID_INFO: UUID    = UUID.fromString("00002A4A-0000-1000-8000-00805F9B34FB")
        val UUID_CHAR_REPORT_MAP: UUID  = UUID.fromString("00002A4B-0000-1000-8000-00805F9B34FB")
        val UUID_CHAR_HID_CTRL: UUID    = UUID.fromString("00002A4C-0000-1000-8000-00805F9B34FB")
        val UUID_CHAR_REPORT: UUID      = UUID.fromString("00002A4D-0000-1000-8000-00805F9B34FB")
        val UUID_CHAR_PROTO_MODE: UUID  = UUID.fromString("00002A4E-0000-1000-8000-00805F9B34FB")

        val UUID_DESC_CCCD: UUID        = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB") // 0x2902
        val UUID_DESC_REPORT_REF: UUID  = UUID.fromString("00002908-0000-1000-8000-00805F9B34FB") // 0x2908

        // Authentic 283-byte Xbox Wireless Controller (Model 1914) BLE HID Report Map
        // Defines Report ID 1 (16 bytes input payload) and Report ID 3 (8 bytes haptic feedback output)
        val XBOX_REPORT_MAP = byteArrayOf(
            0x05.toByte(), 0x01.toByte(), // USAGE_PAGE (Generic Desktop)
            0x09.toByte(), 0x05.toByte(), // USAGE (Game Pad)
            0xa1.toByte(), 0x01.toByte(), // COLLECTION (Application)
            0x85.toByte(), 0x01.toByte(), //   REPORT_ID (1)

            // Left Stick (X, Y) - 16-bit unsigned (0..65535, center 32768)
            0x09.toByte(), 0x01.toByte(), //   USAGE (Pointer)
            0xa1.toByte(), 0x00.toByte(), //   COLLECTION (Physical)
            0x09.toByte(), 0x30.toByte(), //     USAGE (X)
            0x09.toByte(), 0x31.toByte(), //     USAGE (Y)
            0x15.toByte(), 0x00.toByte(), //     LOGICAL_MINIMUM (0)
            0x27.toByte(), 0xff.toByte(), 0xff.toByte(), 0x00.toByte(), 0x00.toByte(), // LOGICAL_MAXIMUM (65535)
            0x95.toByte(), 0x02.toByte(), //     REPORT_COUNT (2)
            0x75.toByte(), 0x10.toByte(), //     REPORT_SIZE (16)
            0x81.toByte(), 0x02.toByte(), //     INPUT (Data,Var,Abs)
            0xc0.toByte(),                 //   END_COLLECTION

            // Right Stick (Rx, Ry) - 16-bit unsigned (0..65535, center 32768)
            0x09.toByte(), 0x01.toByte(), //   USAGE (Pointer)
            0xa1.toByte(), 0x00.toByte(), //   COLLECTION (Physical)
            0x09.toByte(), 0x33.toByte(), //     USAGE (Rx)
            0x09.toByte(), 0x34.toByte(), //     USAGE (Ry)
            0x15.toByte(), 0x00.toByte(), //     LOGICAL_MINIMUM (0)
            0x27.toByte(), 0xff.toByte(), 0xff.toByte(), 0x00.toByte(), 0x00.toByte(), // LOGICAL_MAXIMUM (65535)
            0x95.toByte(), 0x02.toByte(), //     REPORT_COUNT (2)
            0x75.toByte(), 0x10.toByte(), //     REPORT_SIZE (16)
            0x81.toByte(), 0x02.toByte(), //     INPUT (Data,Var,Abs)
            0xc0.toByte(),                 //   END_COLLECTION

            // Left Trigger (Brake / Z) - 10-bit (0..1023)
            0x05.toByte(), 0x01.toByte(), //   USAGE_PAGE (Generic Desktop)
            0x09.toByte(), 0x32.toByte(), //   USAGE (Z)
            0x15.toByte(), 0x00.toByte(), //   LOGICAL_MINIMUM (0)
            0x26.toByte(), 0xff.toByte(), 0x03.toByte(), // LOGICAL_MAXIMUM (1023)
            0x95.toByte(), 0x01.toByte(), //   REPORT_COUNT (1)
            0x75.toByte(), 0x0a.toByte(), //   REPORT_SIZE (10)
            0x81.toByte(), 0x02.toByte(), //   INPUT (Data,Var,Abs)

            // Right Trigger (Accelerator / Rz) - 10-bit (0..1023)
            0x09.toByte(), 0x35.toByte(), //   USAGE (Rz)
            0x15.toByte(), 0x00.toByte(), //   LOGICAL_MINIMUM (0)
            0x26.toByte(), 0xff.toByte(), 0x03.toByte(), // LOGICAL_MAXIMUM (1023)
            0x95.toByte(), 0x01.toByte(), //   REPORT_COUNT (1)
            0x75.toByte(), 0x0a.toByte(), //   REPORT_SIZE (10)
            0x81.toByte(), 0x02.toByte(), //   INPUT (Data,Var,Abs)

            // Hat Switch (D-Pad) - 4-bit (1..8, 0=neutral)
            0x09.toByte(), 0x39.toByte(), //   USAGE (Hat switch)
            0x15.toByte(), 0x01.toByte(), //   LOGICAL_MINIMUM (1)
            0x25.toByte(), 0x08.toByte(), //   LOGICAL_MAXIMUM (8)
            0x35.toByte(), 0x00.toByte(), //   PHYSICAL_MINIMUM (0)
            0x46.toByte(), 0x3b.toByte(), 0x01.toByte(), // PHYSICAL_MAXIMUM (315)
            0x66.toByte(), 0x14.toByte(), 0x00.toByte(), // UNIT (Eng Rot: Degree)
            0x75.toByte(), 0x04.toByte(), //   REPORT_SIZE (4)
            0x95.toByte(), 0x01.toByte(), //   REPORT_COUNT (1)
            0x81.toByte(), 0x42.toByte(), //   INPUT (Data,Var,Abs,Null)

            // Buttons Bank 1 (Byte 11):
            // Bit 0: A (Button 1), Bit 1: B (Button 2)
            0x05.toByte(), 0x09.toByte(), //   USAGE_PAGE (Button)
            0x19.toByte(), 0x01.toByte(), //   USAGE_MINIMUM (1)
            0x29.toByte(), 0x02.toByte(), //   USAGE_MAXIMUM (2)
            0x15.toByte(), 0x00.toByte(), //   LOGICAL_MINIMUM (0)
            0x25.toByte(), 0x01.toByte(), //   LOGICAL_MAXIMUM (1)
            0x75.toByte(), 0x01.toByte(), //   REPORT_SIZE (1)
            0x95.toByte(), 0x02.toByte(), //   REPORT_COUNT (2)
            0x81.toByte(), 0x02.toByte(), //   INPUT (Data,Var,Abs)
            // Bit 2: gap
            0x75.toByte(), 0x01.toByte(), //   REPORT_SIZE (1)
            0x95.toByte(), 0x01.toByte(), //   REPORT_COUNT (1)
            0x81.toByte(), 0x03.toByte(), //   INPUT (Const,Var,Abs)
            // Bit 3: X (Button 4), Bit 4: Y (Button 5)
            0x19.toByte(), 0x04.toByte(), //   USAGE_MINIMUM (4)
            0x29.toByte(), 0x05.toByte(), //   USAGE_MAXIMUM (5)
            0x75.toByte(), 0x01.toByte(), //   REPORT_SIZE (1)
            0x95.toByte(), 0x02.toByte(), //   REPORT_COUNT (2)
            0x81.toByte(), 0x02.toByte(), //   INPUT (Data,Var,Abs)
            // Bit 5: gap
            0x75.toByte(), 0x01.toByte(), //   REPORT_SIZE (1)
            0x95.toByte(), 0x01.toByte(), //   REPORT_COUNT (1)
            0x81.toByte(), 0x03.toByte(), //   INPUT (Const,Var,Abs)
            // Bit 6: LB (Button 7), Bit 7: RB (Button 8)
            0x19.toByte(), 0x07.toByte(), //   USAGE_MINIMUM (7)
            0x29.toByte(), 0x08.toByte(), //   USAGE_MAXIMUM (8)
            0x75.toByte(), 0x01.toByte(), //   REPORT_SIZE (1)
            0x95.toByte(), 0x02.toByte(), //   REPORT_COUNT (2)
            0x81.toByte(), 0x02.toByte(), //   INPUT (Data,Var,Abs)

            // Buttons Bank 2 (Byte 12):
            // Bits 0, 1: gap
            0x75.toByte(), 0x01.toByte(), //   REPORT_SIZE (1)
            0x95.toByte(), 0x02.toByte(), //   REPORT_COUNT (2)
            0x81.toByte(), 0x03.toByte(), //   INPUT (Const,Var,Abs)
            // Bit 2: Select/View (Button 10), Bit 3: Start/Menu (Button 11)
            0x19.toByte(), 0x0a.toByte(), //   USAGE_MINIMUM (10)
            0x29.toByte(), 0x0b.toByte(), //   USAGE_MAXIMUM (11)
            0x75.toByte(), 0x01.toByte(), //   REPORT_SIZE (1)
            0x95.toByte(), 0x02.toByte(), //   REPORT_COUNT (2)
            0x81.toByte(), 0x02.toByte(), //   INPUT (Data,Var,Abs)
            // Bit 4: Guide (AC Home)
            0x05.toByte(), 0x0c.toByte(), //   USAGE_PAGE (Consumer)
            0x0a.toByte(), 0x24.toByte(), 0x02.toByte(), // USAGE (AC Home)
            0x75.toByte(), 0x01.toByte(), //   REPORT_SIZE (1)
            0x95.toByte(), 0x01.toByte(), //   REPORT_COUNT (1)
            0x81.toByte(), 0x02.toByte(), //   INPUT (Data,Var,Abs)
            // Bit 5: LSB (Button 14), Bit 6: RSB (Button 15)
            0x05.toByte(), 0x09.toByte(), //   USAGE_PAGE (Button)
            0x19.toByte(), 0x0e.toByte(), //   USAGE_MINIMUM (14)
            0x29.toByte(), 0x0f.toByte(), //   USAGE_MAXIMUM (15)
            0x75.toByte(), 0x01.toByte(), //   REPORT_SIZE (1)
            0x95.toByte(), 0x02.toByte(), //   REPORT_COUNT (2)
            0x81.toByte(), 0x02.toByte(), //   INPUT (Data,Var,Abs)
            // Bit 7: gap
            0x75.toByte(), 0x01.toByte(), //   REPORT_SIZE (1)
            0x95.toByte(), 0x01.toByte(), //   REPORT_COUNT (1)
            0x81.toByte(), 0x03.toByte(), //   INPUT (Const,Var,Abs)

            // Buttons Bank 3 (Byte 13):
            // Bit 0: Share (Record)
            0x05.toByte(), 0x0c.toByte(), //   USAGE_PAGE (Consumer)
            0x0a.toByte(), 0xb2.toByte(), 0x00.toByte(), // USAGE (Record)
            0x75.toByte(), 0x01.toByte(), //   REPORT_SIZE (1)
            0x95.toByte(), 0x01.toByte(), //   REPORT_COUNT (1)
            0x81.toByte(), 0x02.toByte(), //   INPUT (Data,Var,Abs)
            // Bits 1-7: gap
            0x75.toByte(), 0x07.toByte(), //   REPORT_SIZE (7)
            0x95.toByte(), 0x01.toByte(), //   REPORT_COUNT (1)
            0x81.toByte(), 0x03.toByte(), //   INPUT (Const,Var,Abs)

            // Bytes 14-15: System Telemetry / Padding (16 bits)
            0x05.toByte(), 0x01.toByte(), //   USAGE_PAGE (Generic Desktop)
            0x75.toByte(), 0x08.toByte(), //   REPORT_SIZE (8)
            0x95.toByte(), 0x02.toByte(), //   REPORT_COUNT (2)
            0x81.toByte(), 0x03.toByte(), //   INPUT (Const,Var,Abs)

            // Output Report (Report ID 3 - Haptic Feedback / Force Feedback)
            0x05.toByte(), 0x0f.toByte(), //   USAGE_PAGE (Physical Interface)
            0x09.toByte(), 0x21.toByte(), //   USAGE (Set Effect Report)
            0x85.toByte(), 0x03.toByte(), //   REPORT_ID (3)
            0xa1.toByte(), 0x02.toByte(), //   COLLECTION (Logical)
            // Actuators Mask (4 bits) + 4 bits padding -> Byte 0
            0x09.toByte(), 0x97.toByte(), //     USAGE (DC Enable Actuators)
            0x15.toByte(), 0x00.toByte(), //     LOGICAL_MINIMUM (0)
            0x25.toByte(), 0x01.toByte(), //     LOGICAL_MAXIMUM (1)
            0x75.toByte(), 0x04.toByte(), //     REPORT_SIZE (4)
            0x95.toByte(), 0x01.toByte(), //     REPORT_COUNT (1)
            0x91.toByte(), 0x02.toByte(), //     OUTPUT (Data,Var,Abs)
            0x75.toByte(), 0x04.toByte(), //     REPORT_SIZE (4)
            0x95.toByte(), 0x01.toByte(), //     REPORT_COUNT (1)
            0x91.toByte(), 0x03.toByte(), //     OUTPUT (Const,Var,Abs)
            // Magnitudes: 4 motors (LT, RT, Left Grip, Right Grip) -> Bytes 1..4
            0x09.toByte(), 0x70.toByte(), //     USAGE (Magnitude)
            0x15.toByte(), 0x00.toByte(), //     LOGICAL_MINIMUM (0)
            0x25.toByte(), 0x64.toByte(), //     LOGICAL_MAXIMUM (100)
            0x75.toByte(), 0x08.toByte(), //     REPORT_SIZE (8)
            0x95.toByte(), 0x04.toByte(), //     REPORT_COUNT (4)
            0x91.toByte(), 0x02.toByte(), //     OUTPUT (Data,Var,Abs)
            // Duration: 10ms units -> Byte 5
            0x09.toByte(), 0x50.toByte(), //     USAGE (Duration)
            0x66.toByte(), 0x01.toByte(), 0x10.toByte(), // UNIT (Seconds)
            0x55.toByte(), 0x0e.toByte(), //     UNIT_EXPONENT (-2)
            0x15.toByte(), 0x00.toByte(), //     LOGICAL_MINIMUM (0)
            0x26.toByte(), 0xff.toByte(), 0x00.toByte(), // LOGICAL_MAXIMUM (255)
            0x75.toByte(), 0x08.toByte(), //     REPORT_SIZE (8)
            0x95.toByte(), 0x01.toByte(), //     REPORT_COUNT (1)
            0x91.toByte(), 0x02.toByte(), //     OUTPUT (Data,Var,Abs)
            // Start Delay / Off Duration: 10ms units -> Byte 6
            0x09.toByte(), 0xa7.toByte(), //     USAGE (Start Delay)
            0x15.toByte(), 0x00.toByte(), //     LOGICAL_MINIMUM (0)
            0x26.toByte(), 0xff.toByte(), 0x00.toByte(), // LOGICAL_MAXIMUM (255)
            0x75.toByte(), 0x08.toByte(), //     REPORT_SIZE (8)
            0x95.toByte(), 0x01.toByte(), //     REPORT_COUNT (1)
            0x91.toByte(), 0x02.toByte(), //     OUTPUT (Data,Var,Abs)
            // Loop Count -> Byte 7
            0x65.toByte(), 0x00.toByte(), //     UNIT (None)
            0x55.toByte(), 0x00.toByte(), //     UNIT_EXPONENT (0)
            0x09.toByte(), 0x7c.toByte(), //     USAGE (Loop Count)
            0x15.toByte(), 0x00.toByte(), //     LOGICAL_MINIMUM (0)
            0x26.toByte(), 0xff.toByte(), 0x00.toByte(), // LOGICAL_MAXIMUM (255)
            0x75.toByte(), 0x08.toByte(), //     REPORT_SIZE (8)
            0x95.toByte(), 0x01.toByte(), //     REPORT_COUNT (1)
            0x91.toByte(), 0x02.toByte(), //     OUTPUT (Data,Var,Abs)
            0xc0.toByte(),                 //   END_COLLECTION
            0xc0.toByte()                  // END_COLLECTION
        )

        val GAMEPAD_REPORT_MAP = XBOX_REPORT_MAP

        // Xbox Wireless Controller Buttons Bitmask Mapping
        const val BTN_A          = XboxButtons.A
        const val BTN_B          = XboxButtons.B
        const val BTN_X          = XboxButtons.X
        const val BTN_Y          = XboxButtons.Y
        const val BTN_LB         = XboxButtons.LB
        const val BTN_RB         = XboxButtons.RB
        const val BTN_VIEW       = XboxButtons.VIEW
        const val BTN_SELECT     = XboxButtons.VIEW
        const val BTN_MENU       = XboxButtons.MENU
        const val BTN_START      = XboxButtons.MENU
        const val BTN_GUIDE      = XboxButtons.GUIDE
        const val BTN_MODE       = XboxButtons.GUIDE
        const val BTN_LSB        = XboxButtons.LSB
        const val BTN_L3         = XboxButtons.LSB
        const val BTN_RSB        = XboxButtons.RSB
        const val BTN_R3         = XboxButtons.RSB
        const val BTN_DPAD_UP    = XboxButtons.DPAD_UP
        const val BTN_DPAD_DOWN  = XboxButtons.DPAD_DOWN
        const val BTN_DPAD_LEFT  = XboxButtons.DPAD_LEFT
        const val BTN_DPAD_RIGHT = XboxButtons.DPAD_RIGHT
        const val BTN_SHARE      = XboxButtons.SHARE

        // Deprecated aliases / fallbacks
        const val BTN_LT         = 0
        const val BTN_RT         = 0
        const val BTN_C          = 0
        const val BTN_Z          = 0
        const val BTN_EXTRA      = XboxButtons.SHARE
    }

    private val discoveryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                BluetoothDevice.ACTION_FOUND -> {
                    val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                    if (device != null) {
                        val addr = device.address
                        discoveredMap[addr] = device
                        _discoveredDevices.value = discoveredMap.values.toList()
                        DebugLogManager.d(TAG, "Discovered device: ${device.name ?: "Unknown"} ($addr)")
                    }
                }
                BluetoothAdapter.ACTION_DISCOVERY_STARTED -> {
                    _isScanning.value = true
                    DebugLogManager.i(TAG, "Bluetooth inquiry discovery started")
                }
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                    _isScanning.value = false
                    DebugLogManager.i(TAG, "Bluetooth inquiry discovery finished")
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                    val bondState = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)
                    val prevBondState = intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.BOND_NONE)
                    val devName = device?.name ?: device?.address ?: "Unknown"
                    DebugLogManager.i(TAG, "Bond state changed for $devName: $bondState (prev: $prevBondState)")
                    if (device != null) {
                        when (bondState) {
                            BluetoothDevice.BOND_BONDING -> {
                                DebugLogManager.i(TAG, "Bonding started for $devName")
                                stateMachine.onSystemEvent(BleSystemEvent.Bonding(device.address))
                            }
                            BluetoothDevice.BOND_BONDED -> {
                                DebugLogManager.i(TAG, "Bond completed for $devName -> disconnecting audio and initiating HID connection")
                                updateLastConnected(device)
                                disconnectAudioProfiles(device)
                                if (clientGatt == null) {
                                    try {
                                        DebugLogManager.i(TAG, "Initiating client loopback connectGatt to ${device.address} to request HIGH priority")
                                        clientGatt = device.connectGatt(context, false, clientGattCallback, BluetoothDevice.TRANSPORT_LE)
                                    } catch (e: Exception) {
                                        DebugLogManager.w(TAG, "client loopback connectGatt failed: ${e.message}")
                                    }
                                }
                                scope.launch {
                                    kotlinx.coroutines.delay(600)
                                    connectToDevice(device)
                                }
                            }
                            BluetoothDevice.BOND_NONE -> {
                                onDeviceUnbonded(device)
                                if (prevBondState == BluetoothDevice.BOND_BONDING) {
                                    DebugLogManager.w(TAG, "Bonding failed/rejected for $devName (not confirmed on host/phone, or keys rejected) -> AuthenticationError")
                                    stateMachine.onSystemEvent(BleSystemEvent.AuthenticationError(device.address))
                                    if (stateMachine.currentState is BleState.Pairing) {
                                        _connectionStatus.value = "Pairing not confirmed by $devName - retry"
                                    }
                                }
                            }
                        }
                    }
                }
                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                    val devName = device?.name ?: device?.address ?: "Unknown"
                    DebugLogManager.i(TAG, "ACL Connected: $devName")
                }
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                    val devName = device?.name ?: device?.address ?: "Unknown"
                    DebugLogManager.i(TAG, "ACL Disconnected broadcast received for: $devName")

                    if (_controllerState.value == ControllerState.OFF) {
                        return
                    }

                    // In pure BLE mode, Android sends ACL_DISCONNECTED when the Classic BR/EDR
                    // transport drops or transitions, even while the BLE GATT server link remains active!
                    val gattActive = try {
                        val gattDevices = bluetoothManager.getConnectedDevices(BluetoothProfile.GATT_SERVER)
                        gattDevices.any { it.address.equals(device?.address, ignoreCase = true) }
                    } catch (_: Exception) { false }

                    val classicActive = classicHidServer.connectedDevice?.address.equals(device?.address, ignoreCase = true)
                    if (gattActive || classicActive) {
                        DebugLogManager.i(TAG, "ACL dropped for $devName, but HID session is active (gatt=$gattActive, classic=$classicActive). Preserving connection.")
                        return
                    }

                    _isConnected.value = false
                    connectedDevice = null
                    if (stateMachine.currentState is BleState.Reconnecting) {
                        stateMachine.onSystemEvent(BleSystemEvent.ConnectionFailed("ACL Disconnected"))
                    } else if (stateMachine.currentState is BleState.Connected) {
                        stateMachine.onSystemEvent(BleSystemEvent.ConnectionFailed("ACL Disconnected"))
                        _controllerState.value = ControllerState.OFF
                        _connectionStatus.value = "Disconnected"
                        stopAdvertising()
                    } else if (isPairingActive) {
                        _controllerState.value = ControllerState.PAIRING
                        _connectionStatus.value = "Pairing / Sync"
                        if (!_isAdvertising.value) {
                            startAdvertising()
                        }
                    } else {
                        _controllerState.value = ControllerState.OFF
                        _connectionStatus.value = "Disconnected"
                        stopAdvertising()
                    }
                }
                BluetoothDevice.ACTION_PAIRING_REQUEST -> {
                    val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                    val variant = intent.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, -1)
                    val devName = device?.name ?: device?.address ?: "host"
                    DebugLogManager.i(TAG, "Pairing request from $devName, variant=$variant")
                    if (variant == BluetoothDevice.PAIRING_VARIANT_PASSKEY_CONFIRMATION) {
                        _connectionStatus.value = "Confirm pairing on phone and on $devName"
                        DebugLogManager.i(TAG, "Waiting for pairing confirmation on both sides (30s SMP timeout)")
                    }
                }
            }
        }
    }

    private var onGattReadyAction: (() -> Unit)? = null

    private fun ensureGattServer(onReady: (() -> Unit)? = null) {
        if (gattServer != null && inputReportChar != null) {
            onReady?.invoke()
            return
        }
        onGattReadyAction = onReady
        setupGattServer()
    }

    private val gattCallback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService?) {
            super.onServiceAdded(status, service)
            DebugLogManager.i(TAG, "onServiceAdded: status=$status, service=${service?.uuid}")
            val nextService = pendingServicesQueue.poll()
            if (nextService != null) {
                DebugLogManager.i(TAG, "Adding next queued GATT service: ${nextService.uuid}")
                val ok = gattServer?.addService(nextService)
                if (ok != true) {
                    DebugLogManager.w(TAG, "gattServer.addService returned false for ${nextService.uuid}")
                }
            } else {
                DebugLogManager.i(TAG, "All BLE GATT services registered successfully.")
                val cb = onGattReadyAction
                onGattReadyAction = null
                if (cb != null) {
                    cb.invoke()
                } else if (isPairingActive) {
                    _connectionStatus.value = "Discoverable as Xbox Controller"
                    startAdvertising()
                }
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice?, status: Int, newState: Int) {
            val devInfo = device?.name ?: device?.address ?: "Unknown"
            DebugLogManager.i(TAG, "GATT onConnectionStateChange: device=$devInfo, status=$status, newState=$newState")

            if (status != BluetoothGatt.GATT_SUCCESS) {
                DebugLogManager.w(TAG, "GATT connection failure status=$status for $devInfo")
                val addr = device?.address
                if (addr != null && (status == 133 || status == 19 || status == 5 || status == 8)) {
                    if (stateMachine.currentState is BleState.Pairing || stateMachine.currentState is BleState.PairingBonding) {
                        DebugLogManager.w(TAG, "Stale-key GATT error $status for $devInfo -> AuthenticationError")
                        stateMachine.onSystemEvent(BleSystemEvent.AuthenticationError(addr))
                        return
                    }
                }
                if (stateMachine.currentState is BleState.Reconnecting) {
                    stateMachine.onSystemEvent(BleSystemEvent.ConnectionFailed("GATT Status $status"))
                } else if (isPairingActive) {
                    _connectionStatus.value = "Pairing / Sync"
                    startAdvertising()
                }
                return
            }

            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    // Reject unbonded central if controller is deactivated and not pairing
                    if (device?.bondState != BluetoothDevice.BOND_BONDED && !isPairingActive && stateMachine.currentState is BleState.Deactivated) {
                        DebugLogManager.i(TAG, "Rejecting connection from unbonded $devInfo: Controller is in OFF/Deactivated state")
                        try {
                            gattServer?.cancelConnection(device)
                        } catch (_: Exception) {}
                        return
                    }

                    stateTimeoutJob?.cancel()
                    connectedDevice = device
                    if (device?.bondState == BluetoothDevice.BOND_BONDED) {
                        _connectionStatus.value = "Connecting: $devInfo"
                        DebugLogManager.i(TAG, "BLE GATT link open for bonded $devInfo - awaiting HID service discovery & CCCD configuration")
                    } else {
                        _connectionStatus.value = "Pairing: $devInfo"
                        DebugLogManager.i(TAG, "BLE GATT link open for unbonded $devInfo - awaiting SMP key exchange")
                    }

                    // Tells Android GATT server to register ownership of this link so cancelConnection() works
                    if (device != null) {
                        try {
                            gattServer?.connect(device, false)
                        } catch (e: Exception) {
                            DebugLogManager.e(TAG, "Failed to register server connection: ${e.message}")
                        }
                    }

                    // Symmetric GATT client loopback connection to request CONNECTION_PRIORITY_HIGH (only once bonded)
                    if (device != null && clientGatt == null && device.bondState == BluetoothDevice.BOND_BONDED) {
                        try {
                            DebugLogManager.i(TAG, "Initiating client loopback connectGatt to ${device.address} to request HIGH priority")
                            clientGatt = device.connectGatt(context, false, clientGattCallback, BluetoothDevice.TRANSPORT_LE)
                        } catch (e: Exception) {
                            DebugLogManager.w(TAG, "client loopback connectGatt failed: ${e.message}")
                        }
                    }
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    DebugLogManager.i(TAG, "BLE GATT DISCONNECTED: $devInfo")
                    val gattToDisconnect = clientGatt
                    if (gattToDisconnect != null) {
                        try {
                            gattToDisconnect.disconnect()
                        } catch (_: Exception) {}
                    }

                    val classicActive = classicHidServer.connectedDevice?.address.equals(device?.address, ignoreCase = true)
                    if (classicActive) {
                        DebugLogManager.i(TAG, "BLE GATT disconnected for $devInfo, but Classic HID is active. Preserving connection.")
                        return
                    }
                    _isConnected.value = false
                    connectedDevice = null
                    if (stateMachine.currentState is BleState.Reconnecting) {
                        stateMachine.onSystemEvent(BleSystemEvent.ConnectionFailed("GATT Disconnected"))
                    } else if (stateMachine.currentState is BleState.Connected) {
                        stateMachine.onSystemEvent(BleSystemEvent.ConnectionFailed("GATT Disconnected"))
                        _controllerState.value = ControllerState.OFF
                        _connectionStatus.value = "Disconnected"
                        stopAdvertising()
                    } else if (isPairingActive) {
                        _controllerState.value = ControllerState.PAIRING
                        _connectionStatus.value = "Pairing / Sync"
                        if (!_isAdvertising.value) {
                            startAdvertising()
                        }
                    } else {
                        _controllerState.value = ControllerState.OFF
                        _connectionStatus.value = "Disconnected"
                        stopAdvertising()
                    }
                }
            }
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice?,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic?
        ) {
            val uuid = characteristic?.uuid
            DebugLogManager.d(TAG, "onCharacteristicReadRequest: uuid=$uuid, offset=$offset")

            if (device != null && _controllerState.value != ControllerState.OFF) {
                connectedDevice = device
                if (device.bondState == BluetoothDevice.BOND_BONDED && _controllerState.value != ControllerState.CONNECTED) {
                    val name = device.name ?: device.address
                    _connectionStatus.value = "Connecting: $name"
                }
            }

            val rawBytes = when (uuid) {
                UUID_CHAR_PNP_ID -> PNP_ID_BYTES
                UUID_CHAR_MFR_NAME -> MANUFACTURER_NAME.toByteArray(Charsets.UTF_8)
                UUID_CHAR_MODEL_NUM -> MODEL_NUMBER.toByteArray(Charsets.UTF_8)
                UUID_CHAR_SERIAL_NUM -> SERIAL_NUMBER.toByteArray(Charsets.UTF_8)
                UUID_CHAR_FW_REV -> FIRMWARE_REVISION.toByteArray(Charsets.UTF_8)
                UUID_CHAR_BATTERY -> byteArrayOf(0x64) // 100% capacity
                UUID_CHAR_HID_INFO -> byteArrayOf(0x11, 0x01, 0x00, 0x02) // bcdHID 1.11, bCountryCode 0, Flags 0x02
                UUID_CHAR_REPORT_MAP -> XBOX_REPORT_MAP
                UUID_CHAR_PROTO_MODE -> byteArrayOf(0x01)
                UUID_CHAR_REPORT -> {
                    if (characteristic == outputReportChar) {
                        outputReportChar?.value ?: ByteArray(8)
                    } else {
                        lastReportBytes
                    }
                }
                UUID_CHAR_APPEARANCE -> byteArrayOf(0xC4.toByte(), 0x03.toByte()) // 0x03C4: Gamepad
                UUID_CHAR_DEVICE_NAME -> CONTROLLER_NAME.toByteArray(Charsets.UTF_8)
                UUID_CHAR_PPCP -> byteArrayOf(0x06, 0x00, 0x09, 0x00, 0x00, 0x00, 0x32, 0x00)
                else -> characteristic?.value
            }

            if (rawBytes == null) {
                DebugLogManager.w(TAG, "Characteristic read failed: unknown uuid $uuid")
                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, 0, null)
                return
            }

            if (offset >= rawBytes.size) {
                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, byteArrayOf())
                return
            }

            val slice = rawBytes.copyOfRange(offset, rawBytes.size)
            gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, slice)
        }

        override fun onDescriptorReadRequest(
            device: BluetoothDevice?,
            requestId: Int,
            offset: Int,
            descriptor: BluetoothGattDescriptor?
        ) {
            val uuid = descriptor?.uuid
            DebugLogManager.d(TAG, "onDescriptorReadRequest: uuid=$uuid, offset=$offset")

            val rawBytes = when (uuid) {
                UUID_DESC_REPORT_REF -> {
                    if (descriptor?.characteristic == outputReportChar) {
                        byteArrayOf(0x03, 0x02) // Report ID 3, Output
                    } else {
                        byteArrayOf(0x01, 0x01) // Report ID 1, Input
                    }
                }
                UUID_DESC_CCCD -> descriptor?.value ?: BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                else -> descriptor?.value
            }

            if (rawBytes == null) {
                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, 0, null)
                return
            }

            if (offset >= rawBytes.size) {
                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, byteArrayOf())
                return
            }

            val slice = rawBytes.copyOfRange(offset, rawBytes.size)
            gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, slice)
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice?,
            requestId: Int,
            descriptor: BluetoothGattDescriptor?,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?
        ) {
            descriptor?.value = value
            if (responseNeeded) {
                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
            }

            if (device != null &&
                (descriptor?.uuid == UUID_DESC_CCCD || descriptor?.uuid == UUID_DESC_REPORT_REF)) {
                stateTimeoutJob?.cancel()
                isPairingActive = false
                connectedDevice = device
                _isConnected.value = true
                _controllerState.value = ControllerState.CONNECTED
                val name = device.name ?: device.address
                _connectionStatus.value = "Connected: $name"
                updateLastConnected(device)
                stateMachine.onSystemEvent(BleSystemEvent.ConnectionSuccess(device.address))
                DebugLogManager.i(TAG, "GATT descriptor armed by $name -> handshake complete, CONNECTED")
            }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice?,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic?,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?
        ) {
            characteristic?.value = value
            if (responseNeeded) {
                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
            }

            // Output Report Characteristic write: Haptic Force Feedback
            if ((characteristic == outputReportChar || characteristic?.uuid == UUID_CHAR_REPORT) && value != null) {
                handleHapticFeedback(value)
            }
        }

        override fun onNotificationSent(device: BluetoothDevice?, status: Int) {
            super.onNotificationSent(device, status)
            isNotificationInFlight.set(false)
            flushPendingReport()
        }
    }

    private fun handleHapticFeedback(data: ByteArray) {
        if (data.size < 5) return
        val motorMask = data[0].toInt() and 0xFF
        val ltMag = data[1].toInt() and 0xFF
        val rtMag = data[2].toInt() and 0xFF
        val leftGrip = data[3].toInt() and 0xFF
        val rightGrip = data[4].toInt() and 0xFF
        val duration10ms = if (data.size >= 6) (data[5].toInt() and 0xFF) else 5
        val durationMs = if (duration10ms > 0) duration10ms * 10L else 50L

        DebugLogManager.d(TAG, "Haptic Output Report: mask=0x${Integer.toHexString(motorMask)}, LT=$ltMag, RT=$rtMag, LG=$leftGrip, RG=$rightGrip, dur=${durationMs}ms")

        scope.launch(Dispatchers.Default) {
            triggerHapticVibration(motorMask, ltMag, rtMag, leftGrip, rightGrip, durationMs)
        }
    }

    private fun triggerHapticVibration(
        motorMask: Int,
        ltMag: Int,
        rtMag: Int,
        leftGrip: Int,
        rightGrip: Int,
        durationMs: Long
    ) {
        try {
            val maxIntensity = maxOf(ltMag, rtMag, leftGrip, rightGrip)
            if (maxIntensity <= 0 && motorMask == 0) {
                vibrator?.cancel()
                return
            }

            val vib = vibrator ?: return
            if (!vib.hasVibrator()) return

            val amplitude = ((maxIntensity / 100f) * 255).roundToInt().coerceIn(1, 255)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val effect = if (vib.hasAmplitudeControl()) {
                    VibrationEffect.createOneShot(durationMs.coerceIn(10L, 5000L), amplitude)
                } else {
                    VibrationEffect.createOneShot(durationMs.coerceIn(10L, 5000L), VibrationEffect.DEFAULT_AMPLITUDE)
                }
                vib.vibrate(effect)
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(durationMs.coerceIn(10L, 5000L))
            }
        } catch (e: Exception) {
            DebugLogManager.w(TAG, "Haptic vibration error: ${e.message}")
        }
    }

    fun start() {
        if (isStarted) return
        isStarted = true
        DebugLogManager.i(TAG, "Starting BleGamepadServer (Xbox Wireless Controller BLE HOGP)...")

        val ad = adapter
        if (ad == null || !ad.isEnabled) {
            _connectionStatus.value = "Bluetooth Disabled"
            return
        }

        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_STARTED)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothDevice.ACTION_PAIRING_REQUEST)
        }
        context.registerReceiver(discoveryReceiver, filter)
        validateLastConnected()

        try {
            val liveName = ad.name ?: ""
            if (originalAdapterName == null) {
                if (!liveName.contains("Xbox Wireless Controller")) {
                    originalAdapterName = liveName
                    DebugLogManager.i(TAG, "Saved original adapter name in prefs: '$originalAdapterName'")
                } else {
                    originalAdapterName = "Android Device"
                    DebugLogManager.i(TAG, "Initialized fallback original adapter name: '$originalAdapterName'")
                }
            }

            _currentBluetoothName.value = CONTROLLER_NAME
            DebugLogManager.i(TAG, "BLE GAP Device Name configured as: '$CONTROLLER_NAME'")
        } catch (e: Exception) {
            DebugLogManager.w(TAG, "Could not check adapter name on start: ${e.message}")
            _currentBluetoothName.value = CONTROLLER_NAME
        }

        classicHidServer.start()
        advertiser = ad.bluetoothLeAdvertiser
        _controllerState.value = ControllerState.OFF
        _connectionStatus.value = "Disconnected"
        ensureGattServer()
    }

    fun stop() {
        isStarted = false
        DebugLogManager.i(TAG, "Stopping BleGamepadServer (Radio Deactivated)...")
        stateTimeoutJob?.cancel()
        isPairingActive = false
        _controllerState.value = ControllerState.OFF
        _connectionStatus.value = "Disconnected"

        // 1. Immediately halt advertising so Linux doesn't auto-reconnect
        stopDiscovery()
        stopAdvertising()
        classicHidServer.stop()

        val dev = connectedDevice

        // 2. Instruct GATT Server to cancel connection
        if (dev != null) {
            try {
                gattServer?.cancelConnection(dev)
            } catch (_: Exception) {}
        }

        // 3. Initiate over-the-air disconnect via clientGatt without destroying it prematurely
        val gattToDisconnect = clientGatt
        if (gattToDisconnect != null) {
            try {
                gattToDisconnect.disconnect()

                // Safety fallback: if onConnectionStateChange is delayed or dropped,
                // force-close after 600ms to prevent resource leaks
                CoroutineScope(Dispatchers.IO).launch {
                    kotlinx.coroutines.delay(600)
                    try {
                        gattToDisconnect.close()
                    } catch (_: Exception) {}
                    if (clientGatt == gattToDisconnect) {
                        clientGatt = null
                    }
                }
            } catch (_: Exception) {
                try {
                    gattToDisconnect.close()
                } catch (_: Exception) {}
                clientGatt = null
            }
        }

        connectedDevice = null
        _isConnected.value = false
    }

    fun release() {
        stop()
        classicHidServer.stop()
        try {
            context.unregisterReceiver(discoveryReceiver)
        } catch (_: Exception) {}
        restoreOriginalDeviceName()
        try {
            gattServer?.clearServices()
            gattServer?.close()
        } catch (_: Exception) {}
        gattServer = null
        inputReportChar = null
        outputReportChar = null
    }

    private val pendingServicesQueue = ConcurrentLinkedQueue<BluetoothGattService>()

    private fun setupGattServer() {
        try {
            gattServer?.clearServices()
            gattServer?.close()
        } catch (_: Exception) {}

        gattServer = try {
            val method = bluetoothManager.javaClass.getMethod(
                "openGattServer",
                Context::class.java,
                BluetoothGattServerCallback::class.java,
                Int::class.javaPrimitiveType
            )
            method.invoke(bluetoothManager, context, gattCallback, BluetoothDevice.TRANSPORT_LE) as? BluetoothGattServer
        } catch (_: Exception) {
            null
        } ?: bluetoothManager.openGattServer(context, gattCallback) ?: run {
            DebugLogManager.e(TAG, "Failed to openGattServer!")
            return
        }

        pendingServicesQueue.clear()

        // Note: Android Bluetooth stack manages GAP (0x1800) internally. User-level GATT services start with DIS (0x180A).
        // 1. Device Information Service (DIS 0x180A): Microsoft Xbox Wireless Controller Model 1914
        val devInfoService = BluetoothGattService(UUID_SERVICE_DEV_INFO, BluetoothGattService.SERVICE_TYPE_PRIMARY)

        val pnpChar = BluetoothGattCharacteristic(
            UUID_CHAR_PNP_ID,
            BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ
        ).apply {
            value = PNP_ID_BYTES
        }

        val mfrChar = BluetoothGattCharacteristic(
            UUID_CHAR_MFR_NAME,
            BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ
        ).apply {
            value = MANUFACTURER_NAME.toByteArray(Charsets.UTF_8)
        }

        val modelChar = BluetoothGattCharacteristic(
            UUID_CHAR_MODEL_NUM,
            BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ
        ).apply {
            value = MODEL_NUMBER.toByteArray(Charsets.UTF_8)
        }

        val serialChar = BluetoothGattCharacteristic(
            UUID_CHAR_SERIAL_NUM,
            BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ
        ).apply {
            value = SERIAL_NUMBER.toByteArray(Charsets.UTF_8)
        }

        val fwRevChar = BluetoothGattCharacteristic(
            UUID_CHAR_FW_REV,
            BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ
        ).apply {
            value = FIRMWARE_REVISION.toByteArray(Charsets.UTF_8)
        }

        devInfoService.addCharacteristic(pnpChar)
        devInfoService.addCharacteristic(mfrChar)
        devInfoService.addCharacteristic(modelChar)
        devInfoService.addCharacteristic(serialChar)
        devInfoService.addCharacteristic(fwRevChar)
        pendingServicesQueue.add(devInfoService)

        // 3. Battery Service (0x180F) - 100% capacity
        val batteryService = BluetoothGattService(UUID_SERVICE_BATTERY, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val batteryLevelChar = BluetoothGattCharacteristic(
            UUID_CHAR_BATTERY,
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED or BluetoothGattCharacteristic.PERMISSION_READ
        ).apply {
            value = byteArrayOf(0x64) // 100%
            val cccd = BluetoothGattDescriptor(
                UUID_DESC_CCCD,
                BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED or
                BluetoothGattDescriptor.PERMISSION_WRITE_ENCRYPTED or
                BluetoothGattDescriptor.PERMISSION_READ or
                BluetoothGattDescriptor.PERMISSION_WRITE
            ).apply {
                value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            }
            addDescriptor(cccd)
        }
        batteryService.addCharacteristic(batteryLevelChar)
        pendingServicesQueue.add(batteryService)

        // 4. Human Interface Device Service (HOGP 0x1812)
        val hidService = BluetoothGattService(UUID_SERVICE_HOGP, BluetoothGattService.SERVICE_TYPE_PRIMARY)

        val hidInfoChar = BluetoothGattCharacteristic(
            UUID_CHAR_HID_INFO,
            BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ
        ).apply {
            value = byteArrayOf(0x11, 0x01, 0x00, 0x02)
        }

        val reportMapChar = BluetoothGattCharacteristic(
            UUID_CHAR_REPORT_MAP,
            BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED or BluetoothGattCharacteristic.PERMISSION_READ
        ).apply {
            value = XBOX_REPORT_MAP
        }

        val hidCtrlChar = BluetoothGattCharacteristic(
            UUID_CHAR_HID_CTRL,
            BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED or BluetoothGattCharacteristic.PERMISSION_WRITE
        )

        val protoModeChar = BluetoothGattCharacteristic(
            UUID_CHAR_PROTO_MODE,
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED or
            BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED or
            BluetoothGattCharacteristic.PERMISSION_READ or
            BluetoothGattCharacteristic.PERMISSION_WRITE
        ).apply {
            value = byteArrayOf(0x01)
        }

        // Input Report Characteristic (Report ID 1 - 16 bytes payload)
        val inReportChar = BluetoothGattCharacteristic(
            UUID_CHAR_REPORT,
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED or BluetoothGattCharacteristic.PERMISSION_READ
        ).apply {
            value = lastReportBytes

            val reportRefDesc = BluetoothGattDescriptor(
                UUID_DESC_REPORT_REF,
                BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED or BluetoothGattDescriptor.PERMISSION_READ
            ).apply {
                value = byteArrayOf(0x01, 0x01) // Report ID 1, Input
            }
            addDescriptor(reportRefDesc)

            val cccd = BluetoothGattDescriptor(
                UUID_DESC_CCCD,
                BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED or
                BluetoothGattDescriptor.PERMISSION_WRITE_ENCRYPTED or
                BluetoothGattDescriptor.PERMISSION_READ or
                BluetoothGattDescriptor.PERMISSION_WRITE
            ).apply {
                value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            }
            addDescriptor(cccd)
        }

        // Output Report Characteristic (Report ID 3 - 8 bytes haptic feedback)
        val outReportChar = BluetoothGattCharacteristic(
            UUID_CHAR_REPORT,
            BluetoothGattCharacteristic.PROPERTY_READ or
            BluetoothGattCharacteristic.PROPERTY_WRITE or
            BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED or
            BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED or
            BluetoothGattCharacteristic.PERMISSION_READ or
            BluetoothGattCharacteristic.PERMISSION_WRITE
        ).apply {
            value = ByteArray(8) { 0 }

            val reportRefDesc = BluetoothGattDescriptor(
                UUID_DESC_REPORT_REF,
                BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED or BluetoothGattDescriptor.PERMISSION_READ
            ).apply {
                value = byteArrayOf(0x03, 0x02) // Report ID 3, Output
            }
            addDescriptor(reportRefDesc)
        }

        inputReportChar = inReportChar
        outputReportChar = outReportChar

        hidService.addCharacteristic(hidInfoChar)
        hidService.addCharacteristic(reportMapChar)
        hidService.addCharacteristic(hidCtrlChar)
        hidService.addCharacteristic(protoModeChar)
        hidService.addCharacteristic(inReportChar)
        hidService.addCharacteristic(outReportChar)
        pendingServicesQueue.add(hidService)

        val firstService = pendingServicesQueue.poll()
        if (firstService != null) {
            DebugLogManager.i(TAG, "Adding initial GATT service: ${firstService.uuid}")
            val ok = gattServer?.addService(firstService)
            if (ok != true) {
                DebugLogManager.w(TAG, "gattServer.addService returned false for initial ${firstService.uuid}")
            }
        }
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            _isAdvertising.value = true
            _connectionStatus.value = if (isPairingActive) {
                "Discoverable as Xbox Controller"
            } else if (_controllerState.value == ControllerState.RECONNECTING) {
                "Reconnecting..."
            } else {
                "Advertising BLE HOGP"
            }
            DebugLogManager.i(TAG, "BLE Advertising started successfully (HOGP Appearance: Gamepad)")
        }

        override fun onStartFailure(errorCode: Int) {
            _isAdvertising.value = false
            _connectionStatus.value = "Adv Failed: $errorCode"
            DebugLogManager.e(TAG, "BLE Advertising failed with code: $errorCode")
        }
    }

    fun startAdvertising(directTarget: String? = null) {
        if (!isStarted) {
            start()
        }
        ensureGattServer {
            doStartAdvertising(directTarget)
        }
    }

    private fun doStartAdvertising(directTarget: String?) {
        val adv = advertiser ?: adapter?.bluetoothLeAdvertiser
        if (adv == null) {
            DebugLogManager.w(TAG, "BluetoothLeAdvertiser not available")
            return
        }
        advertiser = adv

        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(true)
            .setTimeout(0)
            .build()

        // Primary advertising payload fits within 31 bytes legacy PDU limit
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceUuid(ParcelUuid(UUID_SERVICE_HOGP))
            .addServiceData(ParcelUuid(UUID_SERVICE_GAP), byteArrayOf(0xC4.toByte(), 0x03.toByte())) // Appearance 0x03C4
            .build()

        // Scan response carries the complete advertised name
        val scanResponse = AdvertiseData.Builder()
            .setIncludeDeviceName(true)
            .build()

        try {
            adv.stopAdvertising(advertiseCallback)
        } catch (_: Exception) {}

        adv.startAdvertising(settings, data, scanResponse, advertiseCallback)

        if (directTarget != null) {
            isPairingActive = false
            _controllerState.value = ControllerState.RECONNECTING
            _connectionStatus.value = "Reconnecting..."
            try {
                val targetDevice = adapter?.getRemoteDevice(directTarget)
                if (targetDevice != null) {
                    DebugLogManager.i(TAG, "Directed reconnection targeting: $directTarget")
                    scope.launch {
                        connectToDevice(targetDevice)
                    }
                }
            } catch (e: Exception) {
                DebugLogManager.e(TAG, "Failed to getRemoteDevice for directed reconnection: $directTarget", e)
            }

            stateTimeoutJob?.cancel()
            stateTimeoutJob = scope.launch {
                delay(10_000L)
                if (stateMachine.currentState is BleState.Reconnecting && !_isConnected.value) {
                    DebugLogManager.w(TAG, "Reconnection timeout (10s) to $directTarget")
                    stateMachine.onSystemEvent(BleSystemEvent.ConnectionFailed("Reconnection timeout"))
                }
            }
        } else {
            isPairingActive = true
            _controllerState.value = ControllerState.PAIRING
            _connectionStatus.value = "Pairing / Sync"
            stateTimeoutJob?.cancel()
            stateTimeoutJob = scope.launch {
                delay(300_000L) // 5 minutes pairing timeout
                if (stateMachine.currentState is BleState.Pairing && !_isConnected.value) {
                    DebugLogManager.i(TAG, "Pairing timeout (5m). Deactivating.")
                    stateMachine.onUiEvent(BleUiEvent.Click)
                }
            }
        }
    }

    fun stopAdvertising() {
        try {
            advertiser?.stopAdvertising(advertiseCallback)
        } catch (_: Exception) {}
        _isAdvertising.value = false
    }

    fun startDiscovery() {
        val ad = adapter ?: return
        if (ad.isDiscovering) {
            ad.cancelDiscovery()
        }
        discoveredMap.clear()
        _discoveredDevices.value = emptyList()
        val started = ad.startDiscovery()
        DebugLogManager.i(TAG, "startDiscovery initiated: $started")
    }

    fun stopDiscovery() {
        val ad = adapter ?: return
        if (ad.isDiscovering) {
            ad.cancelDiscovery()
            DebugLogManager.i(TAG, "cancelDiscovery called")
        }
        _isScanning.value = false
    }

    fun unpairDevice(device: BluetoothDevice) {
        try {
            val removeBondMethod = device.javaClass.getMethod("removeBond")
            val res = removeBondMethod.invoke(device)
            DebugLogManager.i(TAG, "removeBond for ${device.name ?: device.address} returned: $res")
        } catch (e: Exception) {
            DebugLogManager.w(TAG, "Failed to removeBond for ${device.address}: ${e.message}")
        }
        onDeviceUnbonded(device)
    }

    fun clearBondedDevices() {
        try {
            val bonded = adapter?.bondedDevices
            DebugLogManager.i(TAG, "Clearing ${bonded?.size ?: 0} bonded devices via reflection...")
            bonded?.forEach { dev ->
                disconnectAudioProfiles(dev)
                unpairDevice(dev)
            }
            clearLastConnected()
        } catch (e: Exception) {
            DebugLogManager.w(TAG, "clearBondedDevices exception: ${e.message}")
        }
    }

    fun isConnectionActive(): Boolean {
        val dev = connectedDevice ?: return false
        if (!_isConnected.value || _controllerState.value != ControllerState.CONNECTED) return false
        return try {
            val isConnectedMethod = dev.javaClass.getMethod("isConnected")
            (isConnectedMethod.invoke(dev) as? Boolean) == true
        } catch (_: Exception) {
            _isConnected.value
        }
    }

    fun onGuideShortPress() {
        DebugLogManager.i(TAG, "onGuideShortPress -> forwarding to BleConnectionStateMachine Click")
        stateMachine.onUiEvent(BleUiEvent.Click)
    }

    fun onGuideLongPress() {
        DebugLogManager.i(TAG, "onGuideLongPress -> forwarding to BleConnectionStateMachine LongClick")
        stateMachine.onUiEvent(BleUiEvent.LongClick)
    }

    fun disconnectDevice() {
        DebugLogManager.i(TAG, "disconnectDevice -> forwarding to BleConnectionStateMachine Click")
        stateMachine.onUiEvent(BleUiEvent.Click)
    }

    fun getBondedDevices(): List<BluetoothDevice> {
        return adapter?.bondedDevices?.toList() ?: emptyList()
    }

    fun restoreOriginalDeviceName(): Boolean {
        val original = originalAdapterName ?: return false
        return try {
            DebugLogManager.i(TAG, "Restoring Bluetooth adapter name to '$original'")
            val ok = adapter?.setName(original) ?: false
            if (ok) {
                _currentBluetoothName.value = original
                prefs.edit().remove("original_adapter_name").apply()
            }
            ok
        } catch (e: Exception) {
            DebugLogManager.e(TAG, "Failed to restore Bluetooth name", e)
            false
        }
    }

    fun disconnectDeviceInternal() {
        DebugLogManager.i(TAG, "disconnectDeviceInternal() called - explicitly disconnecting")
        stateTimeoutJob?.cancel()
        isPairingActive = false

        _controllerState.value = ControllerState.OFF
        _isConnected.value = false
        _connectionStatus.value = "Disconnected"

        stopAdvertising()
        stopDiscovery()

        val dev = connectedDevice
        connectedDevice = null

        val allClients = mutableSetOf<BluetoothDevice>()
        if (dev != null) allClients.add(dev)
        try {
            allClients.addAll(bluetoothManager.getConnectedDevices(BluetoothProfile.GATT_SERVER))
        } catch (_: Exception) {}
        try {
            allClients.addAll(bluetoothManager.getConnectedDevices(BluetoothProfile.GATT))
        } catch (_: Exception) {}

        for (client in allClients) {
            try {
                gattServer?.cancelConnection(client)
            } catch (e: Exception) {
                DebugLogManager.w(TAG, "cancelConnection exception: ${e.message}")
            }
            disconnectAudioProfiles(client)
        }
        if (dev != null) {
            disconnectAudioProfiles(dev)
        }
        getBondedDevices().forEach { bDev ->
            disconnectAudioProfiles(bDev)
        }

        try {
            gattServer?.clearServices()
            gattServer?.close()
        } catch (e: Exception) {
            DebugLogManager.w(TAG, "gattServer close exception: ${e.message}")
        }
        gattServer = null
        inputReportChar = null
        outputReportChar = null

        // Reset inputs
        currentButtons = 0
        currentLx = 0f
        currentLy = 0f
        currentRx = 0f
        currentRy = 0f
        currentLt = 0f
        currentRt = 0f
        lastReportBytes = ByteArray(16).apply {
            this[0] = 0x00
            this[1] = 0x80.toByte()
            this[2] = 0x00
            this[3] = 0x80.toByte()
            this[4] = 0x00
            this[5] = 0x80.toByte()
            this[6] = 0x00
            this[7] = 0x80.toByte()
        }
        lastSendSuccess = false
        pendingReport.set(null)
        isNotificationInFlight.set(false)
    }

    fun disconnectAudioProfiles(device: BluetoothDevice) {
        val ad = adapter ?: return
        val profiles = intArrayOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET)
        for (p in profiles) {
            ad.getProfileProxy(context, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
                    if (proxy != null) {
                        try {
                            val method = proxy.javaClass.getMethod("disconnect", BluetoothDevice::class.java)
                            val res = method.invoke(proxy, device)
                            DebugLogManager.i(TAG, "Profile $profile proxy disconnect for ${device.name ?: device.address} returned: $res")
                        } catch (e: Exception) {
                            DebugLogManager.w(TAG, "Profile $profile proxy disconnect failed: ${e.message}")
                        } finally {
                            try { ad.closeProfileProxy(profile, proxy) } catch (_: Exception) {}
                        }
                    }
                }
                override fun onServiceDisconnected(profile: Int) {}
            }, p)
        }
    }

    fun connectToDevice(targetDevice: BluetoothDevice): Boolean {
        stopDiscovery()
        connectedDevice = targetDevice
        _controllerState.value = ControllerState.RECONNECTING
        _connectionStatus.value = "Connecting: ${targetDevice.name ?: targetDevice.address}"

        classicHidServer.connect(targetDevice)

        ensureGattServer {
            startAdvertising()
            val gatt = gattServer
            if (gatt != null) {
                try {
                    DebugLogManager.i(TAG, "Initiating BLE GATT connection to: ${targetDevice.name ?: targetDevice.address}")
                    gatt.connect(targetDevice, false)
                } catch (e: Exception) {
                    DebugLogManager.e(TAG, "gattServer.connect failed", e)
                }
            }
        }
        return true
    }

    fun pairAndConnect(targetDevice: BluetoothDevice): Boolean {
        stopDiscovery()
        isPairingActive = true
        _controllerState.value = ControllerState.PAIRING
        startAdvertising()
        return if (targetDevice.bondState == BluetoothDevice.BOND_BONDED) {
            connectToDevice(targetDevice)
        } else {
            targetDevice.createBond()
        }
    }

    // 16-bit Thumbstick mapping: [-1.0f .. +1.0f] -> [0 .. 65535], neutral center = 32768 (0x8000)
    fun toStick16(v: Float): Int =
        ((v.coerceIn(-1f, 1f) * 32767.5f) + 32767.5f).roundToInt().coerceIn(0, 65535)

    // 10-bit Trigger mapping: [0.0f .. 1.0f] -> [0 .. 1023]
    fun toTrigger10(v: Float): Int =
        (v.coerceIn(0f, 1f) * 1023f).roundToInt().coerceIn(0, 1023)

    // Backward compatibility aliases
    fun toAxis(v: Float): Byte =
        ((v.coerceIn(-1f, 1f) * 127.5f) + 127.5f).roundToInt().coerceIn(0, 255).toByte()

    fun toTrigger(v: Float): Byte =
        (v.coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255).toByte()

    fun buildReportBytes(
        buttons: Int,
        lx: Float,
        ly: Float,
        rx: Float,
        ry: Float,
        lt: Float,
        rt: Float,
        dpadHat: Byte = 0
    ): ByteArray {
        val state = GamepadState().apply {
            this.buttons = buttons
            this.dpadHat = dpadHat
            this.leftStickX = toStick16(lx)
            this.leftStickY = toStick16(ly)
            this.rightStickX = toStick16(rx)
            this.rightStickY = toStick16(ry)
            this.leftTrigger = toTrigger10(lt)
            this.rightTrigger = toTrigger10(rt)
        }
        return state.buildReport()
    }

    fun sendReport(
        buttons: Int,
        lx: Float,
        ly: Float,
        rx: Float,
        ry: Float,
        lt: Float,
        rt: Float,
        dpadHat: Byte = 0
    ): Boolean {
        currentButtons = buttons
        currentLx = lx
        currentLy = ly
        currentRx = rx
        currentRy = ry
        currentLt = lt
        currentRt = rt

        if (!_isConnected.value || _controllerState.value == ControllerState.OFF) {
            lastSendSuccess = false
            return false
        }

        val report = buildReportBytes(buttons, lx, ly, rx, ry, lt, rt, dpadHat)
        lastReportBytes = report

        // Send via Classic HID if connected
        val classicDev = classicHidServer.connectedDevice ?: connectedDevice
        val sentClassic = if (classicDev != null) {
            classicHidServer.sendReport(classicDev, 1, report)
        } else false

        // State-coalescing dispatch for BLE notifications
        pendingReport.set(report)
        val now = System.currentTimeMillis()
        // If no notification in flight or in flight timed out (>30ms), flush immediately
        if (isNotificationInFlight.compareAndSet(false, true) || (now - lastNotificationDispatchTimeMs > 30L)) {
            isNotificationInFlight.set(true)
            flushPendingReport()
        }

        val anySuccess = sentClassic || (_isConnected.value && inputReportChar != null)
        reportsSentCount.incrementAndGet()
        lastSendSuccess = anySuccess
        lastSendTimeMs = now

        return anySuccess
    }

    private fun flushPendingReport() {
        val report = pendingReport.getAndSet(null)
        if (report == null) {
            isNotificationInFlight.set(false)
            return
        }

        val server = gattServer
        val char = inputReportChar
        if (server == null || char == null) {
            isNotificationInFlight.set(false)
            return
        }

        lastNotificationDispatchTimeMs = System.currentTimeMillis()

        val targetDevices = mutableListOf<BluetoothDevice>()
        connectedDevice?.let { targetDevices.add(it) }
        try {
            val gattDevices = bluetoothManager.getConnectedDevices(BluetoothProfile.GATT_SERVER)
            for (d in gattDevices) {
                if (targetDevices.none { it.address == d.address }) {
                    targetDevices.add(d)
                }
            }
        } catch (_: Exception) {}

        for (dev in targetDevices) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    server.notifyCharacteristicChanged(dev, char, false, report)
                } else {
                    @Suppress("DEPRECATION")
                    char.value = report
                    @Suppress("DEPRECATION")
                    server.notifyCharacteristicChanged(dev, char, false)
                }
            } catch (e: Exception) {
                DebugLogManager.w(TAG, "BLE notifyCharacteristicChanged exception: ${e.message}")
            }
        }
    }
}
