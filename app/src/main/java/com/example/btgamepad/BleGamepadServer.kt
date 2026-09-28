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
import androidx.core.content.ContextCompat
import android.os.Build
import android.os.ParcelUuid
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

enum class ControllerState {
    OFF,
    RECONNECTING, // Slow blink ~1.0 Hz (targeting last device)
    PAIRING,      // Fast blink ~3.5 Hz (open discovery)
    CONNECTED     // Solid light
}

@SuppressLint("MissingPermission")
class BleGamepadServer(private val context: Context) {

    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    val adapter: BluetoothAdapter? = bluetoothManager.adapter
    private var advertiser: BluetoothLeAdvertiser? = null
    private var gattServer: BluetoothGattServer? = null
    var connectedDevice: BluetoothDevice? = null
        private set
    // Dual-Mode Support: Classic Bluetooth HID + BLE HOGP
    var hidDevice: BluetoothHidDevice? = null
        private set
    var classicConnectedDevice: BluetoothDevice? = null
        private set
    var gattConnectedDevice: BluetoothDevice? = null
        private set
    private val _isClassicRegistered = MutableStateFlow(false)
    val isClassicRegistered: StateFlow<Boolean> = _isClassicRegistered.asStateFlow()

    private var inputReportChar: BluetoothGattCharacteristic? = null
    private var lastReportBytes = ByteArray(8) { 0 }

    private val _connectionStatus = MutableStateFlow("Idle")
    val connectionStatus: StateFlow<String> = _connectionStatus.asStateFlow()

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _controllerState = MutableStateFlow(ControllerState.OFF)
    val controllerState: StateFlow<ControllerState> = _controllerState.asStateFlow()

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

    // Track original device name so it can be restored
    private var originalAdapterName: String?
        get() = prefs.getString("original_adapter_name", null)
        set(value) = prefs.edit().putString("original_adapter_name", value).apply()

    private val _lastConnectedName = MutableStateFlow<String>(prefs.getString("last_connected_name", "") ?: "")
    val lastConnectedName: StateFlow<String> = _lastConnectedName.asStateFlow()

    fun updateLastConnectedName(name: String) {
        if (name.isNotEmpty() && name != "Unknown") {
            _lastConnectedName.value = name
            prefs.edit().putString("last_connected_name", name).apply()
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
        const val CLASSIC_REPORT_ID = 1

        val GAMEPAD_CLASSIC_DESCRIPTOR = byteArrayOf(
            0x05.toByte(), 0x01.toByte(), // USAGE_PAGE (Generic Desktop)
            0x09.toByte(), 0x05.toByte(), // USAGE (Game Pad)
            0xa1.toByte(), 0x01.toByte(), // COLLECTION (Application)
            0x85.toByte(), CLASSIC_REPORT_ID.toByte(), // REPORT_ID (1)

            // 16 Digital Buttons
            0x05.toByte(), 0x09.toByte(),
            0x19.toByte(), 0x01.toByte(),
            0x29.toByte(), 0x10.toByte(),
            0x15.toByte(), 0x00.toByte(),
            0x25.toByte(), 0x01.toByte(),
            0x75.toByte(), 0x01.toByte(),
            0x95.toByte(), 0x10.toByte(),
            0x81.toByte(), 0x02.toByte(),

            // 4 Analog Axes (LS X/Y, RS X/Y)
            0x05.toByte(), 0x01.toByte(),
            0x09.toByte(), 0x30.toByte(),
            0x09.toByte(), 0x31.toByte(),
            0x09.toByte(), 0x32.toByte(),
            0x09.toByte(), 0x35.toByte(),
            0x15.toByte(), 0x00.toByte(),
            0x26.toByte(), 0xff.toByte(), 0x00.toByte(),
            0x75.toByte(), 0x08.toByte(),
            0x95.toByte(), 0x04.toByte(),
            0x81.toByte(), 0x02.toByte(),

            // 2 Analog Triggers (LT Brake, RT Accelerator)
            0x05.toByte(), 0x02.toByte(),
            0x09.toByte(), 0xc5.toByte(),
            0x09.toByte(), 0xc4.toByte(),
            0x15.toByte(), 0x00.toByte(),
            0x26.toByte(), 0xff.toByte(), 0x00.toByte(),
            0x75.toByte(), 0x08.toByte(),
            0x95.toByte(), 0x02.toByte(),
            0x81.toByte(), 0x02.toByte(),

            0xc0.toByte() // END_COLLECTION
        )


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

        // 8-byte HID Gamepad Report Descriptor (Usage Page Gamepad, 16 Buttons, 4 Axes, 2 Triggers)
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

        // Button Bitmasks (Standard Linux/Xbox mapping for 16-button gamepad)
        const val BTN_A = 1 shl 0          // BTN_SOUTH (304)
        const val BTN_B = 1 shl 1          // BTN_EAST (305)
        const val BTN_C = 1 shl 2          // BTN_C (306)
        const val BTN_X = 1 shl 3          // BTN_NORTH (307)
        const val BTN_Y = 1 shl 4          // BTN_WEST (308)
        const val BTN_Z = 1 shl 5          // BTN_Z (309)
        const val BTN_LB = 1 shl 6         // BTN_TL (310)
        const val BTN_RB = 1 shl 7         // BTN_TR (311)
        const val BTN_LT = 1 shl 8         // BTN_TL2 (312) - Digital LT
        const val BTN_RT = 1 shl 9         // BTN_TR2 (313) - Digital RT
        const val BTN_SELECT = 1 shl 10    // BTN_SELECT (314)
        const val BTN_START = 1 shl 11     // BTN_START (315)
        const val BTN_MODE = 1 shl 12      // BTN_MODE (316) / Home
        const val BTN_L3 = 1 shl 13        // BTN_THUMBL (317)
        const val BTN_R3 = 1 shl 14        // BTN_THUMBR (318)
        const val BTN_EXTRA = 1 shl 15     // BTN_16 (319)
    }

    // BroadcastReceiver for Bluetooth Classic / LE discovery & bonding events
    private val discoveryReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
            when (intent?.action) {
                BluetoothDevice.ACTION_FOUND -> {
                    val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                    if (device != null && !device.address.isNullOrEmpty()) {
                        discoveredMap[device.address] = device
                        _discoveredDevices.value = discoveredMap.values.toList()
                        DebugLogManager.d(TAG, "Discovered device: ${device.name ?: "Unknown"} [${device?.address}]")
                    }
                }
                BluetoothAdapter.ACTION_DISCOVERY_STARTED -> {
                    _isScanning.value = true
                    DebugLogManager.i(TAG, "Bluetooth discovery started")
                }
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                    _isScanning.value = false
                    DebugLogManager.i(TAG, "Bluetooth discovery finished. Discovered ${discoveredMap.size} devices")
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                    val bondState = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)
                    DebugLogManager.i(TAG, "Bond state changed for ${device?.name ?: device?.address}: $bondState")
                    if (bondState == BluetoothDevice.BOND_BONDED && device != null) {
                        stateTimeoutJob?.cancel()
                        connectedDevice = device
                        startAdvertising()
                        // Host will complete incoming HID negotiation naturally. If not connected within 1.5s, assist with fallback.
                        scope.launch {
                            delay(1500)
                            if (_controllerState.value != ControllerState.CONNECTED) {
                                DebugLogManager.i(TAG, "Bonded fallback: connecting to ${device.name ?: device.address}")
                                connectToDevice(device)
                            }
                        }
                    }
                }
                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                    DebugLogManager.i(TAG, "ACL Connected: ${device?.name ?: device?.address}")
                    if (device != null) {
                        stateTimeoutJob?.cancel()
                        connectedDevice = device
                        // Do NOT call hid.connect() immediately here!
                        // When a host (Linux/Windows) connects, it opens the L2CAP HID Control channel itself.
                        // Calling hid.connect() simultaneously creates an L2CAP collision ('Operation already in progress').
                        // We give the host 1.5s to finish its incoming L2CAP handshake. Only if it stalls do we assist.
                        scope.launch {
                            delay(1500)
                            if (_controllerState.value != ControllerState.CONNECTED && device.bondState == BluetoothDevice.BOND_BONDED) {
                                DebugLogManager.i(TAG, "Host incoming HID stalled, initiating assisted connect to: ${device.name ?: device.address}")
                                connectToDevice(device)
                            }
                        }
                    }
                }
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                    DebugLogManager.i(TAG, "ACL Disconnected: ${device?.name ?: device?.address}")
                    // On dual-mode (BR/EDR Classic + BLE GATT), Android fires ACL_DISCONNECTED when the BR/EDR
                    // transport drops or transitions, even if the BLE GATT link is still actively connected!
                    // Do NOT mark disconnected if GATT or Classic HID is still active.
                    if (device?.address == connectedDevice?.address) {
                        if (gattConnectedDevice != null && gattConnectedDevice?.address == device?.address) {
                            DebugLogManager.i(TAG, "ACL disconnected for ${device?.address}, but BLE GATT link is still active. Ignoring ACL disconnect.")
                        } else if (classicConnectedDevice != null && classicConnectedDevice?.address == device?.address) {
                            DebugLogManager.i(TAG, "ACL disconnected for ${device?.address}, but Classic HID is still active. Ignoring ACL disconnect.")
                        } else {
                            connectedDevice = null
                            _isConnected.value = false
                            _controllerState.value = ControllerState.OFF
                            _connectionStatus.value = "Disconnected"
                        }
                    }
                }
                BluetoothDevice.ACTION_PAIRING_REQUEST -> {
                    val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                    val variant = intent.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, -1)
                    DebugLogManager.i(TAG, "Pairing request from ${device?.name ?: device?.address}, variant=$variant")
                    try {
                        device?.setPairingConfirmation(true)
                    } catch (e: Exception) {
                        DebugLogManager.w(TAG, "Could not setPairingConfirmation: ${e.message}")
                    }
                }
            }
        }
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
                DebugLogManager.i(TAG, "All GATT services (DevInfo, Battery, HOGP) registered successfully. Starting advertising...")
                startAdvertising()
                _controllerState.value = ControllerState.PAIRING
                _connectionStatus.value = "Discoverable as Xbox Controller"
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice?, status: Int, newState: Int) {
            DebugLogManager.i(TAG, "GATT onConnectionStateChange: device=${device?.name ?: device?.address}, status=$status, newState=$newState")
            
            if (status != BluetoothGatt.GATT_SUCCESS) {
                DebugLogManager.w(TAG, "Connection failure status=$status for ${device?.address}")
                if (_isConnected.value && connectedDevice?.address == device?.address) {
                    device?.let { unpairDevice(it) }
                }

                stateTimeoutJob?.cancel()
                _controllerState.value = ControllerState.PAIRING
                _connectionStatus.value = "Pairing / Sync"
                startAdvertising()
                return
            }

            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    stateTimeoutJob?.cancel()
                    connectedDevice = device
                    gattConnectedDevice = device
                    _isConnected.value = true
                    _controllerState.value = ControllerState.CONNECTED
                    _connectionStatus.value = "Connected: ${device?.name ?: device?.address}"
                    DebugLogManager.i(TAG, "BLE GATT CONNECTED: ${device?.name ?: device?.address}")
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    DebugLogManager.i(TAG, "BLE GATT DISCONNECTED: ${device?.name ?: device?.address}")
                    if (gattConnectedDevice?.address == device?.address) {
                        gattConnectedDevice = null
                    }
                    if (classicConnectedDevice == null) {
                        connectedDevice = null
                        _isConnected.value = false
                        _controllerState.value = ControllerState.OFF
                        _connectionStatus.value = "Disconnected"
                    } else {
                        DebugLogManager.i(TAG, "BLE GATT disconnected, but Classic HID is still active.")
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
            if (device != null && _controllerState.value != ControllerState.CONNECTED) {
                stateTimeoutJob?.cancel()
                connectedDevice = device
                    gattConnectedDevice = device
                _isConnected.value = true
                _controllerState.value = ControllerState.CONNECTED
                _connectionStatus.value = "Connected: ${device.name ?: device.address}"
                DebugLogManager.i(TAG, "Host reading characteristic $uuid -> CONNECTED")
            }

            val rawBytes = when (uuid) {
                UUID_CHAR_PNP_ID -> byteArrayOf(0x02, 0x5E, 0x04, 0xFD.toByte(), 0x02, 0x00, 0x01)
                UUID_CHAR_MFR_NAME -> "Microsoft".toByteArray()
                UUID_CHAR_BATTERY -> byteArrayOf(0x64)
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
            DebugLogManager.d(TAG, "Responding read for $uuid: ${slice.size} bytes (offset $offset of ${rawBytes.size})")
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
                UUID_DESC_REPORT_REF -> byteArrayOf(0x01, 0x01)
                UUID_DESC_CCCD -> descriptor?.value ?: byteArrayOf(0x00, 0x00)
                else -> descriptor?.value ?: byteArrayOf(0x00, 0x00)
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
            if (device != null && (descriptor?.uuid == UUID_DESC_CCCD || descriptor?.uuid == UUID_DESC_REPORT_REF)) {
                stateTimeoutJob?.cancel()
                connectedDevice = device
                    gattConnectedDevice = device
                _isConnected.value = true
                _controllerState.value = ControllerState.CONNECTED
                _connectionStatus.value = "Connected: ${device.name ?: device.address}"
                DebugLogManager.i(TAG, "GATT descriptor armed by ${device.name ?: device.address} -> CONNECTED")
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

    /**
     * Derives a friendly, human-readable model name (e.g. "Fold 5", "Pixel 8", "S24 Ultra")
     */
    fun getFriendlyDeviceName(): String {
        val model = Build.MODEL ?: "Android"
        val candidates = mutableListOf<String>()

        try {
            android.provider.Settings.Global.getString(context.contentResolver, "default_device_name")?.let {
                if (it.isNotBlank()) candidates.add(it)
            }
        } catch (_: Exception) {}

        originalAdapterName?.let { if (it.isNotBlank() && !it.startsWith("Joystick -") && !it.contains("Xbox", ignoreCase = true)) candidates.add(it) }
        try {
            android.provider.Settings.Global.getString(context.contentResolver, "device_name")?.let {
                if (it.isNotBlank() && !it.startsWith("Joystick -") && !it.contains("Xbox", ignoreCase = true)) candidates.add(it)
            }
        } catch (_: Exception) {}

        for (cand in candidates) {
            var s = cand.trim()
            s = s.replace(Regex("^.*?['’]s\\s+", RegexOption.IGNORE_CASE), "").trim()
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


    private val hidServiceListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
            if (profile == BluetoothProfile.HID_DEVICE) {
                DebugLogManager.i(TAG, "Classic Bluetooth HID_DEVICE proxy connected")
                hidDevice = proxy as BluetoothHidDevice
                registerClassicSdpApp()
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile == BluetoothProfile.HID_DEVICE) {
                DebugLogManager.w(TAG, "Classic Bluetooth HID_DEVICE proxy disconnected")
                hidDevice = null
                _isClassicRegistered.value = false
            }
        }
    }

    private val hidCallback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            DebugLogManager.i(TAG, "Classic HID onAppStatusChanged: registered=$registered, device=${pluggedDevice?.name ?: pluggedDevice?.address}")
            _isClassicRegistered.value = registered
            if (registered && pluggedDevice != null) {
                // pluggedDevice only indicates the host remembered in SDP, not that it is currently connected!
                // Verify if pluggedDevice is actually connected before setting CONNECTED
                val isConn = try {
                    val m = pluggedDevice.javaClass.getMethod("isConnected")
                    (m.invoke(pluggedDevice) as? Boolean) == true
                } catch (_: Exception) { false }
                if (isConn) {
                    classicConnectedDevice = pluggedDevice
                    connectedDevice = pluggedDevice
                    _isConnected.value = true
                    _controllerState.value = ControllerState.CONNECTED
                    _connectionStatus.value = "Connected: ${pluggedDevice.name ?: pluggedDevice.address}"
                } else {
                    updateLastConnectedName(pluggedDevice.name ?: pluggedDevice.address)
                }
            }
        }

        override fun onConnectionStateChanged(device: BluetoothDevice?, state: Int) {
            val name = device?.name ?: device?.address ?: "Unknown"
            DebugLogManager.i(TAG, "Classic HID onConnectionStateChanged: state=$state, device=$name")
            when (state) {
                BluetoothProfile.STATE_CONNECTED -> {
                    stateTimeoutJob?.cancel()
                    classicConnectedDevice = device
                    connectedDevice = device
                    _isConnected.value = true
                    _controllerState.value = ControllerState.CONNECTED
                    _connectionStatus.value = "Connected: $name"
                    updateLastConnectedName(name)
                    DebugLogManager.i(TAG, "Classic HID Gamepad CONNECTED: $name")
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    DebugLogManager.i(TAG, "Classic HID Gamepad DISCONNECTED: $name")
                    if (classicConnectedDevice?.address == device?.address) {
                        classicConnectedDevice = null
                    }
                    if (gattConnectedDevice == null) {
                        connectedDevice = null
                        _isConnected.value = false
                        _controllerState.value = ControllerState.OFF
                        _connectionStatus.value = "Disconnected"
                    } else {
                        DebugLogManager.i(TAG, "Classic HID disconnected, but BLE GATT link is still active.")
                    }
                }
            }
        }

        override fun onGetReport(device: BluetoothDevice?, type: Byte, id: Byte, bufferSize: Int) {
            if (id.toInt() == CLASSIC_REPORT_ID) {
                hidDevice?.replyReport(device, type, id, lastReportBytes)
            }
        }

        override fun onSetReport(device: BluetoothDevice?, type: Byte, id: Byte, data: ByteArray?) {}
        override fun onSetProtocol(device: BluetoothDevice?, protocol: Byte) {}
        override fun onInterruptData(device: BluetoothDevice?, reportId: Byte, data: ByteArray?) {}
    }

    fun registerClassicSdpApp() {
        val hid = hidDevice ?: return
        try {
            val friendlyName = getFriendlyDeviceName()
            val sdp = BluetoothHidDeviceAppSdpSettings(
                "Gamepad - $friendlyName",
                "Android Bluetooth Game Controller",
                "DeepMind",
                BluetoothHidDevice.SUBCLASS2_GAMEPAD,
                GAMEPAD_CLASSIC_DESCRIPTOR
            )
            val ok = hid.registerApp(sdp, null, null, ContextCompat.getMainExecutor(context), hidCallback)
            DebugLogManager.i(TAG, "Classic HID registerApp initiated: $ok")
        } catch (e: Exception) {
            DebugLogManager.e(TAG, "Error registering Classic HID SDP app", e)
        }
    }

    fun start() {
        if (isStarted) return
        isStarted = true
        DebugLogManager.i(TAG, "Starting BleGamepadServer (HOGP)...")

        val ad = adapter
        if (ad == null || !ad.isEnabled) {
            _connectionStatus.value = "Bluetooth Disabled"
            return
        }

        // Register discovery BroadcastReceiver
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

        // Store original device name and set announced name to "Xbox Wireless Controller" (or friendly Joystick)
        try {
            val liveName = ad.name ?: ""
            if (originalAdapterName == null || originalAdapterName?.contains("Xbox Wireless Controller") == true || originalAdapterName?.startsWith("Joystick -") == true) {
                if (!liveName.contains("Xbox Wireless Controller") && !liveName.startsWith("Joystick -")) {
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
        setupGattServer()

        try {
            val ok = ad.getProfileProxy(context, hidServiceListener, BluetoothProfile.HID_DEVICE)
            DebugLogManager.i(TAG, "Classic Bluetooth getProfileProxy(HID_DEVICE) called: $ok")
        } catch (e: Exception) {
            DebugLogManager.w(TAG, "Could not acquire HID_DEVICE proxy: ${e.message}")
        }
    }

    fun stop() {
        isStarted = false
        DebugLogManager.i(TAG, "Stopping BleGamepadServer...")
        stateTimeoutJob?.cancel()
        _controllerState.value = ControllerState.OFF
        stopDiscovery()

        try {
            context.unregisterReceiver(discoveryReceiver)
        } catch (_: Exception) {}

        restoreOriginalDeviceName()

        try {
            advertiser?.stopAdvertising(advertiseCallback)
        } catch (_: Exception) {}
        _isAdvertising.value = false

        try {
            gattServer?.close()
        } catch (_: Exception) {}
        gattServer = null

        hidDevice?.let { dev ->
            try {
                dev.unregisterApp()
            } catch (_: Exception) {}
            adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, dev)
        }
        hidDevice = null
        classicConnectedDevice = null
        gattConnectedDevice = null
        connectedDevice = null
        _isConnected.value = false
        _connectionStatus.value = "Stopped"
    }

    private val pendingServicesQueue = java.util.concurrent.ConcurrentLinkedQueue<BluetoothGattService>()

    private fun setupGattServer() {
        gattServer?.close()
        gattServer = bluetoothManager.openGattServer(context, gattCallback) ?: run {
            DebugLogManager.e(TAG, "Failed to openGattServer!")
            return
        }

        pendingServicesQueue.clear()

        // 1. Device Information Service (PnP ID spoofing: VID 0x045E MSFT, PID 0x02FD Xbox Wireless)
        val devInfoService = BluetoothGattService(UUID_SERVICE_DEV_INFO, BluetoothGattService.SERVICE_TYPE_PRIMARY)

        val pnpChar = BluetoothGattCharacteristic(
            UUID_CHAR_PNP_ID,
            BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ
        ).apply {
            value = byteArrayOf(0x02, 0x5E, 0x04, 0xFD.toByte(), 0x02, 0x00, 0x01)
        }

        val mfrChar = BluetoothGattCharacteristic(
            UUID_CHAR_MFR_NAME,
            BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ
        ).apply {
            value = "Microsoft".toByteArray()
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
            BluetoothGattCharacteristic.PERMISSION_READ
        ).apply {
            value = ByteArray(8) { 0 }

            val reportRefDesc = BluetoothGattDescriptor(
                UUID_DESC_REPORT_REF,
                BluetoothGattDescriptor.PERMISSION_READ
            ).apply {
                value = byteArrayOf(0x01, 0x01)
            }
            addDescriptor(reportRefDesc)

            val cccd = BluetoothGattDescriptor(
                UUID_DESC_CCCD,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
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

        // Kick off sequential addition with first service
        val firstService = pendingServicesQueue.poll()
        if (firstService != null) {
            DebugLogManager.i(TAG, "Adding initial GATT service: ${firstService.uuid}")
            gattServer?.addService(firstService)
        }
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            _isAdvertising.value = true
            _connectionStatus.value = "Discoverable as Xbox Controller"
            DebugLogManager.i(TAG, "BLE Advertising started successfully (HOGP Appearance: Gamepad)")
        }

        override fun onStartFailure(errorCode: Int) {
            _isAdvertising.value = false
            _connectionStatus.value = "Adv Failed: $errorCode"
            DebugLogManager.e(TAG, "BLE Advertising failed with code: $errorCode")
        }
    }

    fun startAdvertising() {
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

        // Primary packet: Broadcast HID Service UUID and Gamepad Appearance 0x03C4
        // Appearance 0x03C4 = 964 (Category: HID, Subcategory: Gamepad)
        // Advertising packet: Service UUID 0x1812 (HOGP) + Gamepad Appearance (0x03C4) + Device Name
        // Appearance Service Data 0x1800 -> [0xC4, 0x03] gives BlueZ/Windows immediate Gamepad hint
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(true)
            .addServiceUuid(ParcelUuid(UUID_SERVICE_HOGP))
            .addServiceData(ParcelUuid(UUID_SERVICE_GAP), byteArrayOf(0xC4.toByte(), 0x03.toByte()))
            .build()

        try {
            adv.stopAdvertising(advertiseCallback)
        } catch (_: Exception) {}

        adv.startAdvertising(settings, data, null, advertiseCallback)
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
            DebugLogManager.w(TAG, "Failed to removeBond for ${device?.address}: ${e.message}")
        }
    }

    fun clearBondedDevices() {
        try {
            val bonded = adapter?.bondedDevices
            DebugLogManager.i(TAG, "Clearing ${bonded?.size ?: 0} bonded devices via reflection...")
            bonded?.forEach { dev ->
                unpairDevice(dev)
            }
        } catch (e: Exception) {
            DebugLogManager.w(TAG, "clearBondedDevices exception: ${e.message}")
        }
    }

    fun isConnectionActive(): Boolean {
        if (gattConnectedDevice != null) return true
        val cDev = classicConnectedDevice
        if (cDev != null) {
            val hid = hidDevice
            if (hid != null) {
                try {
                    if (hid.getConnectionState(cDev) == BluetoothProfile.STATE_CONNECTED) {
                        return true
                    }
                } catch (_: Exception) {}
            }
        }
        val dev = connectedDevice ?: return false
        return try {
            val isConnectedMethod = dev.javaClass.getMethod("isConnected")
            (isConnectedMethod.invoke(dev) as? Boolean) == true
        } catch (e: Exception) {
            _isConnected.value
        }
    }

    // Short press on Guide/Xbox button: Reconnect mode (slow pulse ~1.0 Hz)
    fun onGuideShortPress() {
        if (isConnectionActive()) {
            DebugLogManager.i(TAG, "Guide press: Previous connection is still active. Keeping connected.")
            _isConnected.value = true
            _controllerState.value = ControllerState.CONNECTED
            val name = connectedDevice?.name ?: lastConnectedName.value.ifEmpty { "Host" }
            _connectionStatus.value = "Connected: $name"
            return
        }
        stateTimeoutJob?.cancel()
        DebugLogManager.i(TAG, "Guide short press: Reconnecting to previous host...")

        val bonded = getBondedDevices()
        val target = bonded.find { it.address == connectedDevice?.address } ?: bonded.firstOrNull()

        if (target == null) {
            DebugLogManager.i(TAG, "No bonded host found. Switching to Pairing / Sync mode.")
            onGuideLongPress()
            return
        }

        _controllerState.value = ControllerState.RECONNECTING
        _connectionStatus.value = "Reconnecting..."
        startAdvertising()

        DebugLogManager.i(TAG, "Active reconnecting to: ${target.name ?: target.address}")
        scope.launch {
            connectToDevice(target)
            delay(1500L)
            if (_controllerState.value == ControllerState.RECONNECTING) {
                DebugLogManager.i(TAG, "Retry 1 reconnect to: ${target.name ?: target.address}")
                connectToDevice(target)
            }
            delay(2500L)
            if (_controllerState.value == ControllerState.RECONNECTING) {
                DebugLogManager.i(TAG, "Retry 2 reconnect to: ${target.name ?: target.address}")
                connectToDevice(target)
            }
        }

        // 15 seconds reconnect timeout -> Sleep/OFF mode
        stateTimeoutJob = scope.launch {
            delay(15_000L)
            if (_controllerState.value == ControllerState.RECONNECTING) {
                DebugLogManager.i(TAG, "Reconnecting timeout (15s). Powering down advertisement.")
                stopAdvertising()
                _controllerState.value = ControllerState.OFF
                _connectionStatus.value = "Idle (Sleeping)"
            }
        }
    }

    // Long press on Guide/Xbox button: Force Xbox Sync / New Pairing mode (fast flash ~3.5 Hz)
    fun onGuideLongPress() {
        if (isConnectionActive()) {
            DebugLogManager.i(TAG, "Guide long press: Connection is active. Preserving link.")
            _isConnected.value = true
            _controllerState.value = ControllerState.CONNECTED
            val name = connectedDevice?.name ?: lastConnectedName.value.ifEmpty { "Host" }
            _connectionStatus.value = "Connected: $name"
            return
        }
        stateTimeoutJob?.cancel()
        DebugLogManager.i(TAG, "Guide long press (Xbox Sync): Opening pairing & discovery (lazy bonds preserved)...")
        // Lazy bond retention: Do NOT wipe stored bonds so bonded hosts can reconnect seamlessly!

        _controllerState.value = ControllerState.PAIRING
        _connectionStatus.value = "Pairing Mode (Open Discovery)"
        startAdvertising()
        startDiscovery()

        // 2 minutes pairing timeout -> Sleep/OFF mode
        stateTimeoutJob = scope.launch {
            delay(300_000L)
            if (_controllerState.value == ControllerState.PAIRING) {
                DebugLogManager.i(TAG, "Pairing timeout (5m). Powering down advertisement.")
                stopAdvertising()
                stopDiscovery()
                _controllerState.value = ControllerState.OFF
                _connectionStatus.value = "Idle (Sleeping)"
            }
        }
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

    fun disconnectDevice() {
        stateTimeoutJob?.cancel()
        val dev = connectedDevice
        if (dev != null) {
            classicConnectedDevice?.let { hidDevice?.disconnect(it) }
            gattConnectedDevice?.let { gattServer?.cancelConnection(it) }
            if (gattServer != null) {
                try {
                    gattServer?.cancelConnection(dev)
                } catch (_: Exception) {}
            }
        }
        classicConnectedDevice = null
        gattConnectedDevice = null
        connectedDevice = null
        _isConnected.value = false
        _controllerState.value = ControllerState.OFF
        _connectionStatus.value = "Disconnected"
    }

    fun connectToDevice(targetDevice: BluetoothDevice): Boolean {
        stopDiscovery()
        connectedDevice = targetDevice
        var initiated = false

        // 1. Connect Classic Bluetooth HID
        val hid = hidDevice
        if (hid != null) {
            try {
                DebugLogManager.i(TAG, "Initiating Classic HID connection to: ${targetDevice.name ?: targetDevice.address}")
                val ok = hid.connect(targetDevice)
                DebugLogManager.i(TAG, "hid.connect returned: $ok")
                if (ok) initiated = true
            } catch (e: Exception) {
                DebugLogManager.e(TAG, "hid.connect failed", e)
            }
        }

        // 2. Connect BLE GATT
        val gatt = gattServer
        if (gatt != null) {
            try {
                DebugLogManager.i(TAG, "Initiating BLE GATT connection to: ${targetDevice.name ?: targetDevice.address}")
                val ok = gatt.connect(targetDevice, false)
                DebugLogManager.i(TAG, "gattServer.connect returned: $ok")
                if (ok) initiated = true
            } catch (e: Exception) {
                DebugLogManager.e(TAG, "gattServer.connect failed", e)
            }
        }

        return initiated
    }

    fun pairAndConnect(targetDevice: BluetoothDevice): Boolean {
        stopDiscovery()
        return targetDevice.createBond()
    }

    private fun toAxis(v: Float): Byte = ((v.coerceIn(-1f, 1f) * 127f) + 128f).toInt().toByte()
    private fun toTrigger(v: Float): Byte = (v.coerceIn(0f, 1f) * 255f).toInt().toByte()

    fun buildReportBytes(buttons: Int, lx: Float, ly: Float, rx: Float, ry: Float, lt: Float, rt: Float): ByteArray {
        return ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(buttons.toShort()) // 16 digital buttons
            put(toAxis(lx))            // Left Stick X
            put(toAxis(ly))            // Left Stick Y
            put(toAxis(rx))            // Right Stick X
            put(toAxis(ry))            // Right Stick Y
            put(toTrigger(lt))         // Left Trigger (Brake)
            put(toTrigger(rt))         // Right Trigger (Gas)
        }.array()
    }

    fun sendReport(buttons: Int, lx: Float, ly: Float, rx: Float, ry: Float, lt: Float, rt: Float): Boolean {
        currentButtons = buttons
        currentLx = lx
        currentLy = ly
        currentRx = rx
        currentRy = ry
        currentLt = lt
        currentRt = rt

        val report = buildReportBytes(buttons, lx, ly, rx, ry, lt, rt)
        lastReportBytes = report

        var sentClassic = false
        var sentBle = false

        // 1. Send via Classic Bluetooth HID if connected
        val hid = hidDevice
        val cDev = classicConnectedDevice ?: (if (connectedDevice != null && gattConnectedDevice == null) connectedDevice else null)
        if (hid != null && cDev != null) {
            try {
                sentClassic = hid.sendReport(cDev, CLASSIC_REPORT_ID, report)
            } catch (e: Exception) {
                DebugLogManager.w(TAG, "Classic HID sendReport exception: ${e.message}")
            }
        }

        // 2. Send via BLE HOGP if connected
        val server = gattServer
        val bDev = gattConnectedDevice ?: (if (connectedDevice != null && classicConnectedDevice == null) connectedDevice else null)
        val char = inputReportChar
        if (server != null && bDev != null && char != null) {
            try {
                char.value = report
                sentBle = server.notifyCharacteristicChanged(bDev, char, false)
            } catch (e: Exception) {
                DebugLogManager.w(TAG, "BLE notifyCharacteristicChanged exception: ${e.message}")
            }
        }

        val success = sentClassic || sentBle
        reportsSentCount.incrementAndGet()
        lastSendSuccess = success
        lastSendTimeMs = System.currentTimeMillis()

        return success
    }
}
