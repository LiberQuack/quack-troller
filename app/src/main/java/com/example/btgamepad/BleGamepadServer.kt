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
import kotlin.math.roundToInt
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong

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
    var leftStickX: Byte = 128.toByte()
    var leftStickY: Byte = 128.toByte()
    var rightStickX: Byte = 128.toByte()
    var rightStickY: Byte = 128.toByte()
    var leftTrigger: Byte = 0.toByte()
    var rightTrigger: Byte = 0.toByte()

    fun buildReport(): ByteArray {
        val calculatedHat = if (dpadHat != 0.toByte()) {
            dpadHat
        } else {
            calculateHat(buttons)
        }
        val digitalButtons = buttons and 0xFFFF

        return byteArrayOf(
            (digitalButtons and 0xFF).toByte(),          // Byte 0: Buttons 1-8
            ((digitalButtons shr 8) and 0xFF).toByte(),  // Byte 1: Buttons 9-16
            calculatedHat,                               // Byte 2: D-Pad Hat Switch (1..8, 0=center)
            leftStickX,                                  // Byte 3: LS-X
            leftStickY,                                  // Byte 4: LS-Y
            rightStickX,                                 // Byte 5: RS-X
            rightStickY,                                 // Byte 6: RS-Y
            leftTrigger,                                 // Byte 7: LT (Brake)
            rightTrigger                                 // Byte 8: RT (Accelerator)
        )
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
    private var lastReportBytes = ByteArray(9) { 0 }

    private val _connectionStatus = MutableStateFlow("Idle")
    val connectionStatus: StateFlow<String> = _connectionStatus.asStateFlow()

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _controllerState = MutableStateFlow(ControllerState.OFF)
    val controllerState: StateFlow<ControllerState> = _controllerState.asStateFlow()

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

    private val prefs = context.getSharedPreferences("bt_gamepad_prefs", Context.MODE_PRIVATE)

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

    private val _currentBluetoothName = MutableStateFlow<String>("Unknown")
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

    companion object {
        const val TAG = "BleGamepadServer"

        // Device Information Service identity: Valve Steam Controller (VID 0x28DE, PID 0x11FF)
        // PnP ID: source=USB(0x02), VID LE, PID LE, version 1.0.0 LE
        val PNP_ID_BYTES = byteArrayOf(0x02, 0xDE.toByte(), 0x28, 0xFF.toByte(), 0x11, 0x00, 0x01)
        const val MANUFACTURER_NAME = "Valve Software"

        // Standard Bluetooth SIG UUIDs
        val UUID_SERVICE_GAP: UUID      = UUID.fromString("00001800-0000-1000-8000-00805F9B34FB")
        val UUID_CHAR_DEVICE_NAME: UUID = UUID.fromString("00002A00-0000-1000-8000-00805F9B34FB")
        val UUID_CHAR_APPEARANCE: UUID  = UUID.fromString("00002A01-0000-1000-8000-00805F9B34FB")

        val UUID_SERVICE_DEV_INFO: UUID = UUID.fromString("0000180A-0000-1000-8000-00805F9B34FB")
        val UUID_CHAR_PNP_ID: UUID     = UUID.fromString("00002A50-0000-1000-8000-00805F9B34FB")
        val UUID_CHAR_MFR_NAME: UUID   = UUID.fromString("00002A29-0000-1000-8000-00805F9B34FB")

        val UUID_SERVICE_BATTERY: UUID  = UUID.fromString("0000180F-0000-1000-8000-00805F9B34FB")
        val UUID_CHAR_BATTERY: UUID     = UUID.fromString("00002A19-0000-1000-8000-00805F9B34FB")

        val UUID_SERVICE_HOGP: UUID     = UUID.fromString("00001812-0000-1000-8000-00805F9B34FB")
        val UUID_CHAR_HID_INFO: UUID    = UUID.fromString("00002A4A-0000-1000-8000-00805F9B34FB")
        val UUID_CHAR_REPORT_MAP: UUID  = UUID.fromString("00002A4B-0000-1000-8000-00805F9B34FB")
        val UUID_CHAR_HID_CTRL: UUID    = UUID.fromString("00002A4C-0000-1000-8000-00805F9B34FB")
        val UUID_CHAR_REPORT: UUID      = UUID.fromString("00002A4D-0000-1000-8000-00805F9B34FB")
        val UUID_CHAR_PROTO_MODE: UUID  = UUID.fromString("00002A4E-0000-1000-8000-00805F9B34FB")

        val UUID_DESC_CCCD: UUID        = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB") // 0x2902
        val UUID_DESC_REPORT_REF: UUID  = UUID.fromString("00002908-0000-1000-8000-00805F9B34FB")

        // 9-byte HID Gamepad Report Descriptor (Usage Page Gamepad, 16 Buttons, 1 Hat Switch, 4 Axes, 2 Triggers)
        val GAMEPAD_REPORT_MAP = byteArrayOf(
            0x05.toByte(), 0x01.toByte(), // USAGE_PAGE (Generic Desktop)
            0x09.toByte(), 0x05.toByte(), // USAGE (Game Pad)
            0xa1.toByte(), 0x01.toByte(), // COLLECTION (Application)
            0x85.toByte(), 0x01.toByte(), //   REPORT_ID (1)
            // 16 Buttons
            0x05.toByte(), 0x09.toByte(), //   USAGE_PAGE (Button)
            0x19.toByte(), 0x01.toByte(), //   USAGE_MINIMUM (1)
            0x29.toByte(), 0x10.toByte(), //   USAGE_MAXIMUM (16)
            0x15.toByte(), 0x00.toByte(), //   LOGICAL_MINIMUM (0)
            0x25.toByte(), 0x01.toByte(), //   LOGICAL_MAXIMUM (1)
            0x75.toByte(), 0x01.toByte(), //   REPORT_SIZE (1)
            0x95.toByte(), 0x10.toByte(), //   REPORT_COUNT (16)
            0x81.toByte(), 0x02.toByte(), //   INPUT (Data,Var,Abs)
            // Hat switch (D-Pad)
            0x05.toByte(), 0x01.toByte(), //   USAGE_PAGE (Generic Desktop)
            0x09.toByte(), 0x39.toByte(), //   USAGE (Hat switch)
            0x15.toByte(), 0x01.toByte(), //   LOGICAL_MINIMUM (1)
            0x25.toByte(), 0x08.toByte(), //   LOGICAL_MAXIMUM (8)
            0x35.toByte(), 0x00.toByte(), //   PHYSICAL_MINIMUM (0)
            0x46.toByte(), 0x3b.toByte(), 0x01.toByte(), // PHYSICAL_MAXIMUM (315)
            0x65.toByte(), 0x14.toByte(), //   UNIT (Eng Rot: Angular Pos)
            0x75.toByte(), 0x04.toByte(), //   REPORT_SIZE (4)
            0x95.toByte(), 0x01.toByte(), //   REPORT_COUNT (1)
            0x81.toByte(), 0x42.toByte(), //   INPUT (Data,Var,Abs,Null)
            0x75.toByte(), 0x04.toByte(), //   REPORT_SIZE (4) - Padding
            0x95.toByte(), 0x01.toByte(), //   REPORT_COUNT (1)
            0x81.toByte(), 0x03.toByte(), //   INPUT (Const,Var,Abs)
            // Thumbsticks (X, Y, Z, Rz)
            0x05.toByte(), 0x01.toByte(), //   USAGE_PAGE (Generic Desktop)
            0x09.toByte(), 0x30.toByte(), //   USAGE (X)
            0x09.toByte(), 0x31.toByte(), //   USAGE (Y)
            0x09.toByte(), 0x32.toByte(), //   USAGE (Z)
            0x09.toByte(), 0x35.toByte(), //   USAGE (Rz)
            0x15.toByte(), 0x00.toByte(), //   LOGICAL_MINIMUM (0)
            0x26.toByte(), 0xff.toByte(), 0x00.toByte(), // LOGICAL_MAXIMUM (255)
            0x75.toByte(), 0x08.toByte(), //   REPORT_SIZE (8)
            0x95.toByte(), 0x04.toByte(), //   REPORT_COUNT (4)
            0x81.toByte(), 0x02.toByte(), //   INPUT (Data,Var,Abs)
            // Triggers (Brake, Accelerator)
            0x05.toByte(), 0x02.toByte(), //   USAGE_PAGE (Simulation)
            0x09.toByte(), 0xc5.toByte(), //   USAGE (Brake)
            0x09.toByte(), 0xc4.toByte(), //   USAGE (Accelerator)
            0x15.toByte(), 0x00.toByte(), //   LOGICAL_MINIMUM (0)
            0x26.toByte(), 0xff.toByte(), 0x00.toByte(), // LOGICAL_MAXIMUM (255)
            0x75.toByte(), 0x08.toByte(), //   REPORT_SIZE (8)
            0x95.toByte(), 0x02.toByte(), //   REPORT_COUNT (2)
            0x81.toByte(), 0x02.toByte(), //   INPUT (Data,Var,Abs)
            0xc0.toByte()                 // END_COLLECTION
        )

        // Xbox Wireless Controller (Model 1708/1914) Buttons Bitmask Mapping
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
                                DebugLogManager.i(TAG, "Bond completed for $devName -> transitioning to CONNECTED")
                                stateTimeoutJob?.cancel()
                                isPairingActive = false
                                connectedDevice = device
                                _isConnected.value = true
                                _controllerState.value = ControllerState.CONNECTED
                                _connectionStatus.value = "Connected: $devName"
                                updateLastConnected(device)
                                stateMachine.onSystemEvent(BleSystemEvent.ConnectionSuccess(device.address))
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

                    if (gattActive) {
                        DebugLogManager.i(TAG, "ACL dropped for $devName, but BLE GATT session is active. Preserving connection.")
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
                    // Numeric comparison: the user must accept the system dialog on the phone AND on the host.
                    // A stale bond on the host (phone forgot it) lands here too - BlueZ re-pairs after Key Missing.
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
                gattServer?.addService(nextService)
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
                    if (device?.bondState == BluetoothDevice.BOND_BONDED) {
                        isPairingActive = false
                        connectedDevice = device
                        _isConnected.value = true
                        _controllerState.value = ControllerState.CONNECTED
                        _connectionStatus.value = "Connected: $devInfo"
                        if (device != null) updateLastConnected(device) else updateLastConnectedName(devInfo)
                        device?.address?.let { addr ->
                            stateMachine.onSystemEvent(BleSystemEvent.ConnectionSuccess(addr))
                        }
                        DebugLogManager.i(TAG, "BLE GATT CONNECTED (Bonded): $devInfo")
                    } else {
                        // Incoming unbonded connection in Pairing mode: keep advertising active, await SMP bonding
                        connectedDevice = device
                        _connectionStatus.value = "Pairing: $devInfo"
                        DebugLogManager.i(TAG, "BLE GATT link open for unbonded $devInfo - awaiting SMP key exchange")
                    }
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    DebugLogManager.i(TAG, "BLE GATT DISCONNECTED: $devInfo")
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
                if (!isPairingActive || device.bondState == BluetoothDevice.BOND_BONDED) {
                    stateTimeoutJob?.cancel()
                    connectedDevice = device
                    _isConnected.value = true
                    _controllerState.value = ControllerState.CONNECTED
                    val name = device.name ?: device.address
                    _connectionStatus.value = "Connected: $name"
                    updateLastConnected(device)
                }
            }

            val rawBytes = when (uuid) {
                UUID_CHAR_PNP_ID -> PNP_ID_BYTES
                UUID_CHAR_MFR_NAME -> MANUFACTURER_NAME.toByteArray()
                UUID_CHAR_BATTERY -> byteArrayOf(0x64) // 100%
                UUID_CHAR_HID_INFO -> byteArrayOf(0x11, 0x01, 0x00, 0x02)
                UUID_CHAR_REPORT_MAP -> GAMEPAD_REPORT_MAP
                UUID_CHAR_PROTO_MODE -> byteArrayOf(0x01)
                UUID_CHAR_REPORT -> lastReportBytes
                UUID_CHAR_APPEARANCE -> byteArrayOf(0xC4.toByte(), 0x03.toByte())
                UUID_CHAR_DEVICE_NAME -> _currentBluetoothName.value.toByteArray()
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
                UUID_DESC_REPORT_REF -> byteArrayOf(0x01, 0x01) // Report ID 1, Input
                UUID_DESC_CCCD -> BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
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
        }
    }

    fun getFriendlyDeviceName(): String {
        val model = Build.MODEL ?: "Android"
        val candidates = mutableListOf<String>()

        try {
            android.provider.Settings.Global.getString(context.contentResolver, "default_device_name")?.let {
                if (it.isNotBlank()) candidates.add(it)
            }
        } catch (_: Exception) {}

        originalAdapterName?.let {
            if (it.isNotBlank()) candidates.add(it)
        }

        try {
            val adName = adapter?.name
            if (!adName.isNullOrBlank()) candidates.add(adName)
        } catch (_: Exception) {}

        try {
            val btName = android.provider.Settings.System.getString(context.contentResolver, "bluetooth_name")
            if (!btName.isNullOrBlank()) candidates.add(btName)
        } catch (_: Exception) {}

        try {
            val m = adapter?.javaClass?.getMethod("getOriginalName")
            (m?.invoke(adapter) as? String)?.let {
                if (it.isNotBlank()) candidates.add(it)
            }
        } catch (_: Exception) {}

        for (cand in candidates) {
            var s = cand.trim()
            s = s.replace(Regex("^.*?['']s\\s+", RegexOption.IGNORE_CASE), "").trim()
            s = s.replace(Regex("^Samsung\\s+", RegexOption.IGNORE_CASE), "").trim()
            s = s.replace(Regex("^Galaxy\\s+", RegexOption.IGNORE_CASE), "").trim()

            val foldMatch = Regex("^(?:[Zz]\\s+)?(Fold|Flip)\\s*(\\d+)$", RegexOption.IGNORE_CASE).find(s)
            if (foldMatch != null) {
                val family = foldMatch.groupValues[1].replaceFirstChar { it.uppercase() }
                val num = foldMatch.groupValues[2]
                return "$family $num"
            }

            s = s.replace(Regex("^[Zz]\\s+"), "").trim()
            if (s.length >= 2 && !s.equals("phone", ignoreCase = true) && !s.equals("android", ignoreCase = true)) {
                return s
            }
        }

        return when {
            model.startsWith("SM-F946") -> "Fold 5"
            model.startsWith("SM-F956") -> "Fold 6"
            model.startsWith("SM-F936") -> "Fold 4"
            model.startsWith("SM-F926") -> "Fold 3"
            model.startsWith("SM-F916") -> "Fold 2"
            model.startsWith("SM-F731") -> "Flip 5"
            model.startsWith("SM-F741") -> "Flip 6"
            model.startsWith("SM-F721") -> "Flip 4"
            model.startsWith("SM-F711") -> "Flip 3"
            model.startsWith("SM-S928") -> "S24 Ultra"
            model.startsWith("SM-S926") -> "S24+"
            model.startsWith("SM-S921") -> "S24"
            model.startsWith("SM-S918") -> "S23 Ultra"
            model.startsWith("SM-S916") -> "S23+"
            model.startsWith("SM-S911") -> "S23"
            else -> model
        }
    }

    fun start() {
        if (isStarted) return
        isStarted = true
        DebugLogManager.i(TAG, "Starting BleGamepadServer (Pure BLE HOGP)...")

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
            if (originalAdapterName == null || originalAdapterName?.contains("Xbox Wireless Controller") == true || originalAdapterName?.startsWith("Gamepad -") == true) {
                if (!liveName.contains("Xbox Wireless Controller") && !liveName.startsWith("Gamepad -")) {
                    originalAdapterName = liveName
                    DebugLogManager.i(TAG, "Saved original adapter name in prefs: '$originalAdapterName'")
                } else {
                    originalAdapterName = "Liber's Z Fold5"
                    DebugLogManager.i(TAG, "Initialized fallback original adapter name: '$originalAdapterName'")
                }
            }

            val friendlyName = getFriendlyDeviceName()
            val targetName = "Gamepad - $friendlyName"
            ad.name = targetName
            _currentBluetoothName.value = targetName
            DebugLogManager.i(TAG, "Set Bluetooth adapter name to: '$targetName'")
        } catch (e: Exception) {
            DebugLogManager.w(TAG, "Could not update adapter name on start: ${e.message}")
            _currentBluetoothName.value = ad.name ?: "Unknown"
        }

        advertiser = ad.bluetoothLeAdvertiser
        // App launch state remains DEACTIVATED (Ring OFF) per the architecture state machine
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
        stopDiscovery()
        stopAdvertising()

        val dev = connectedDevice
        if (dev != null) {
            try {
                gattServer?.cancelConnection(dev)
            } catch (_: Exception) {}
        }
        connectedDevice = null
        _isConnected.value = false
    }

    fun release() {
        stop()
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
    }

    private val pendingServicesQueue = ConcurrentLinkedQueue<BluetoothGattService>()

    private fun setupGattServer() {
        try {
            gattServer?.clearServices()
            gattServer?.close()
        } catch (_: Exception) {}

        gattServer = bluetoothManager.openGattServer(context, gattCallback) ?: run {
            DebugLogManager.e(TAG, "Failed to openGattServer!")
            return
        }

        pendingServicesQueue.clear()

        // 1. Device Information Service (PnP ID: VID 0x28DE Valve, PID 0x11FF Steam Controller)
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
            value = MANUFACTURER_NAME.toByteArray()
        }

        devInfoService.addCharacteristic(pnpChar)
        devInfoService.addCharacteristic(mfrChar)
        pendingServicesQueue.add(devInfoService)

        // 2. Battery Service (100% capacity)
        val batteryService = BluetoothGattService(UUID_SERVICE_BATTERY, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val batteryLevelChar = BluetoothGattCharacteristic(
            UUID_CHAR_BATTERY,
            BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ
        ).apply {
            value = byteArrayOf(0x64) // 100%
        }
        batteryService.addCharacteristic(batteryLevelChar)
        pendingServicesQueue.add(batteryService)

        // 3. Human Interface Device (HOGP) Service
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
            BluetoothGattCharacteristic.PERMISSION_READ
        ).apply {
            value = GAMEPAD_REPORT_MAP
        }

        val hidCtrlChar = BluetoothGattCharacteristic(
            UUID_CHAR_HID_CTRL,
            BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE
        )

        val protoModeChar = BluetoothGattCharacteristic(
            UUID_CHAR_PROTO_MODE,
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_READ or BluetoothGattCharacteristic.PERMISSION_WRITE
        ).apply {
            value = byteArrayOf(0x01)
        }

        val reportChar = BluetoothGattCharacteristic(
            UUID_CHAR_REPORT,
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED or BluetoothGattCharacteristic.PERMISSION_READ
        ).apply {
            value = ByteArray(8) { 0 }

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

        inputReportChar = reportChar

        hidService.addCharacteristic(hidInfoChar)
        hidService.addCharacteristic(reportMapChar)
        hidService.addCharacteristic(hidCtrlChar)
        hidService.addCharacteristic(protoModeChar)
        hidService.addCharacteristic(reportChar)
        pendingServicesQueue.add(hidService)

        val firstService = pendingServicesQueue.poll()
        if (firstService != null) {
            DebugLogManager.i(TAG, "Adding initial GATT service: ${firstService.uuid}")
            gattServer?.addService(firstService)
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

        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceUuid(ParcelUuid(UUID_SERVICE_HOGP))
            .addServiceData(ParcelUuid(UUID_SERVICE_GAP), byteArrayOf(0xC4.toByte(), 0x03.toByte()))
            .build()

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

        // Tear down GATT server so the HOGP service ceases to exist and link drops
        try {
            gattServer?.clearServices()
            gattServer?.close()
        } catch (e: Exception) {
            DebugLogManager.w(TAG, "gattServer close exception: ${e.message}")
        }
        gattServer = null
        inputReportChar = null

        // Reset inputs
        currentButtons = 0
        currentLx = 0f
        currentLy = 0f
        currentRx = 0f
        currentRy = 0f
        currentLt = 0f
        currentRt = 0f
        lastReportBytes = ByteArray(8) { 0 }
        lastSendSuccess = false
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

        ensureGattServer {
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
            this.leftStickX = toAxis(lx)
            this.leftStickY = toAxis(ly)
            this.rightStickX = toAxis(rx)
            this.rightStickY = toAxis(ry)
            this.leftTrigger = toTrigger(lt)
            this.rightTrigger = toTrigger(rt)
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

        val server = gattServer
        val char = inputReportChar
        if (server == null || char == null) {
            lastSendSuccess = false
            return false
        }

        // Send to connectedDevice if non-null, AND to all active connected GATT clients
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

        if (targetDevices.isEmpty()) {
            lastSendSuccess = false
            return false
        }

        var anySuccess = false
        for (dev in targetDevices) {
            val sentBle = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    server.notifyCharacteristicChanged(dev, char, false, report) == BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    char.value = report
                    @Suppress("DEPRECATION")
                    server.notifyCharacteristicChanged(dev, char, false)
                }
            } catch (e: Exception) {
                DebugLogManager.w(TAG, "BLE notifyCharacteristicChanged exception: ${e.message}")
                false
            }
            if (sentBle) anySuccess = true
        }

        reportsSentCount.incrementAndGet()
        lastSendSuccess = anySuccess
        lastSendTimeMs = System.currentTimeMillis()

        return anySuccess
    }
}
