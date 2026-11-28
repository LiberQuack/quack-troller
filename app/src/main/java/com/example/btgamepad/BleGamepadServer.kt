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
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.example.btgamepad.ble.AndroidBlePlatformDriver
import com.example.btgamepad.ble.state.BleConnectionStateMachine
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
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

enum class ControllerState {
    OFF,          // Disconnected, sleep mode, advertising stopped, GATT server closed
    RECONNECTING, // Slow pulse ~1.0 Hz (actively targeting/reconnecting to host)
    PAIRING,      // Fast blink ~3.5 Hz (open discovery, accept all connections)
    CONNECTED     // Solid light (actively linked and streaming reports)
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

    private var lastReportBytes = GamepadState().buildReport()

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
                updateConnectionAttemptWatch(state)
            }
        }
    }

    @Volatile
    private var isPairingActive = false

    private var stateTimeoutJob: Job? = null

    private val _isAdvertising = MutableStateFlow(false)
    val isAdvertising: StateFlow<Boolean> = _isAdvertising.asStateFlow()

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

    @Volatile
    private var isStarted = false
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    // Hosts that enabled notifications on the HID Input Report, keyed by address. Other GATT
    // clients of the phone (smart glasses, watches...) never subscribe to it and must be ignored.
    private val hidHosts = ConcurrentHashMap<String, BluetoothDevice>()
    @Volatile
    private var candidateHostAddress: String? = null
    @Volatile
    private var servicesReady = false

    private fun isKnownOrPairingHost(device: BluetoothDevice?): Boolean {
        if (device == null) return false
        if (hidHosts.containsKey(device.address)) return true
        if (device.address.equals(candidateHostAddress, ignoreCase = true)) return true
        if (device.address.equals(lastConnectedAddress, ignoreCase = true)) return true
        return device.bondState != BluetoothDevice.BOND_BONDED &&
            (isPairingActive || stateMachine.currentState is BleState.Pairing || stateMachine.currentState is BleState.PairingBonding)
    }

    private fun promoteToCandidateHost(device: BluetoothDevice) {
        if (hidHosts.isNotEmpty() && !hidHosts.containsKey(device.address)) return
        val changed = !device.address.equals(candidateHostAddress, ignoreCase = true)
        candidateHostAddress = device.address
        connectedDevice = device
        stateTimeoutJob?.cancel()
        if (changed) {
            DebugLogManager.i(TAG, "HID activity from ${device.name ?: device.address} -> promoted to candidate host")
            try { gattServer?.connect(device, false) } catch (_: Exception) {}
        }
        if (clientGatt == null && device.bondState == BluetoothDevice.BOND_BONDED) {
            try {
                DebugLogManager.i(TAG, "Initiating client loopback connectGatt to ${device.address} to request HIGH priority")
                clientGatt = device.connectGatt(context, false, clientGattCallback, BluetoothDevice.TRANSPORT_LE)
            } catch (e: Exception) {
                DebugLogManager.w(TAG, "client loopback connectGatt failed: ${e.message}")
            }
        }
    }

    // Stale-key reconnect loop detection, keyed by host address
    private val unbondedLinkOpenedAt = ConcurrentHashMap<String, Long>()
    private val staleKeyDrops = ConcurrentHashMap<String, Int>()

    // Host caught in that loop; the UI asks the user to remove this phone on it
    private val _staleKeyHost = MutableStateFlow<String?>(null)
    val staleKeyHost: StateFlow<String?> = _staleKeyHost.asStateFlow()

    fun dismissStaleKeyHost() {
        _staleKeyHost.value = null
    }

    private fun trackStaleKeyDrop(device: BluetoothDevice) {
        val openedAt = unbondedLinkOpenedAt.remove(device.address) ?: return
        val droppedQuickly = SystemClock.elapsedRealtime() - openedAt <= STALE_KEY_DROP_WINDOW_MS
        if (!droppedQuickly || device.bondState != BluetoothDevice.BOND_NONE) {
            staleKeyDrops.remove(device.address)
            return
        }
        val drops = (staleKeyDrops[device.address] ?: 0) + 1
        staleKeyDrops[device.address] = drops
        // Alert once per loop; the count only resets when the host bonds or connects again
        if (drops != STALE_KEY_DROPS_BEFORE_ALERT) {
            return
        }
        val name = device.name ?: device.address
        DebugLogManager.w(TAG, "$name dropped $drops unbonded links in a row: it still holds keys this phone forgot")
        _staleKeyHost.value = name
    }

    // Raised when no device tries to connect while the controller advertises
    private var connectionAttemptWatch: Job? = null
    private val _nobodyConnecting = MutableStateFlow(false)
    val nobodyConnecting: StateFlow<Boolean> = _nobodyConnecting.asStateFlow()

    fun dismissNobodyConnecting() {
        _nobodyConnecting.value = false
    }

    private fun updateConnectionAttemptWatch(state: BleState) {
        if (state is BleState.Connected) {
            _nobodyConnecting.value = false
            _staleKeyHost.value = null
        }
        val isAdvertisingState = state is BleState.Reconnecting || state is BleState.Pairing
        if (!isAdvertisingState) {
            connectionAttemptWatch?.cancel()
            return
        }
        // Reconnecting falls back to Pairing on its own; keep measuring from the first press
        if (connectionAttemptWatch?.isActive == true) {
            return
        }
        connectionAttemptWatch = scope.launch {
            delay(NO_CONNECTION_ALERT_MS)
            DebugLogManager.w(TAG, "No device tried to connect within ${NO_CONNECTION_ALERT_MS / 1000}s of advertising")
            _nobodyConnecting.value = true
        }
    }

    // Other accessories bonded to the phone (glasses, watches) connect all the time;
    // only a new device or the saved host counts as someone trying to reach the controller
    private fun onConnectionAttempt(device: BluetoothDevice) {
        val isLastHost = device.address.equals(lastConnectedAddress, ignoreCase = true)
        if (device.bondState == BluetoothDevice.BOND_BONDED && !isLastHost) {
            return
        }
        connectionAttemptWatch?.cancel()
    }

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

    // Classic HID dropped: pure BLE HOGP exclusively

    private var clientGatt: android.bluetooth.BluetoothGatt? = null

    // Symmetric GATT client loopback connection for requesting low-latency CONNECTION_PRIORITY_HIGH
    private val clientGattCallback = object : android.bluetooth.BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: android.bluetooth.BluetoothGatt?, status: Int, newState: Int) {
            val dev = gatt?.device
            val devInfo = dev?.name ?: dev?.address ?: "Unknown"
            DebugLogManager.i(TAG, "clientGatt onConnectionStateChange: $devInfo, status=$status, newState=$newState")
            if (newState == android.bluetooth.BluetoothProfile.STATE_CONNECTED) {
                DebugLogManager.i(TAG, "LE link actively established to $devInfo via clientGatt")
                // Allow 800ms for SMP bonding/encryption before demanding low latency
                CoroutineScope(Dispatchers.IO).launch {
                    kotlinx.coroutines.delay(800)
                    val prioritySuccess = gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                    DebugLogManager.i(TAG, "Delayed CONNECTION_PRIORITY_HIGH request result: $prioritySuccess")
                }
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

        // A host that still holds keys this phone forgot connects, fails encryption ("key missing")
        // and drops the link about half a second later, every couple of seconds
        const val STALE_KEY_DROP_WINDOW_MS = 3_000L
        const val STALE_KEY_DROPS_BEFORE_ALERT = 3

        const val NO_CONNECTION_ALERT_MS = 10_000L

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
            0x05.toByte(), 0x01.toByte(), 0x09.toByte(), 0x05.toByte(), 0xa1.toByte(), 0x01.toByte(), 0x85.toByte(), 0x01.toByte(),
            0x09.toByte(), 0x01.toByte(), 0xa1.toByte(), 0x00.toByte(), 0x09.toByte(), 0x30.toByte(), 0x09.toByte(), 0x31.toByte(),
            0x15.toByte(), 0x00.toByte(), 0x27.toByte(), 0xff.toByte(), 0xff.toByte(), 0x00.toByte(), 0x00.toByte(), 0x95.toByte(),
            0x02.toByte(), 0x75.toByte(), 0x10.toByte(), 0x81.toByte(), 0x02.toByte(), 0xc0.toByte(), 0x09.toByte(), 0x01.toByte(),
            0xa1.toByte(), 0x00.toByte(), 0x09.toByte(), 0x32.toByte(), 0x09.toByte(), 0x35.toByte(), 0x15.toByte(), 0x00.toByte(),
            0x27.toByte(), 0xff.toByte(), 0xff.toByte(), 0x00.toByte(), 0x00.toByte(), 0x95.toByte(), 0x02.toByte(), 0x75.toByte(),
            0x10.toByte(), 0x81.toByte(), 0x02.toByte(), 0xc0.toByte(), 0x05.toByte(), 0x02.toByte(), 0x09.toByte(), 0xc5.toByte(),
            0x15.toByte(), 0x00.toByte(), 0x26.toByte(), 0xff.toByte(), 0x03.toByte(), 0x95.toByte(), 0x01.toByte(), 0x75.toByte(),
            0x0a.toByte(), 0x81.toByte(), 0x02.toByte(), 0x15.toByte(), 0x00.toByte(), 0x25.toByte(), 0x00.toByte(), 0x75.toByte(),
            0x06.toByte(), 0x95.toByte(), 0x01.toByte(), 0x81.toByte(), 0x03.toByte(), 0x05.toByte(), 0x02.toByte(), 0x09.toByte(),
            0xc4.toByte(), 0x15.toByte(), 0x00.toByte(), 0x26.toByte(), 0xff.toByte(), 0x03.toByte(), 0x95.toByte(), 0x01.toByte(),
            0x75.toByte(), 0x0a.toByte(), 0x81.toByte(), 0x02.toByte(), 0x15.toByte(), 0x00.toByte(), 0x25.toByte(), 0x00.toByte(),
            0x75.toByte(), 0x06.toByte(), 0x95.toByte(), 0x01.toByte(), 0x81.toByte(), 0x03.toByte(), 0x05.toByte(), 0x01.toByte(),
            0x09.toByte(), 0x39.toByte(), 0x15.toByte(), 0x01.toByte(), 0x25.toByte(), 0x08.toByte(), 0x35.toByte(), 0x00.toByte(),
            0x46.toByte(), 0x3b.toByte(), 0x01.toByte(), 0x66.toByte(), 0x14.toByte(), 0x00.toByte(), 0x75.toByte(), 0x04.toByte(),
            0x95.toByte(), 0x01.toByte(), 0x81.toByte(), 0x42.toByte(), 0x75.toByte(), 0x04.toByte(), 0x95.toByte(), 0x01.toByte(),
            0x15.toByte(), 0x00.toByte(), 0x25.toByte(), 0x00.toByte(), 0x35.toByte(), 0x00.toByte(), 0x45.toByte(), 0x00.toByte(),
            0x65.toByte(), 0x00.toByte(), 0x81.toByte(), 0x03.toByte(), 0x05.toByte(), 0x09.toByte(), 0x19.toByte(), 0x01.toByte(),
            0x29.toByte(), 0x0f.toByte(), 0x15.toByte(), 0x00.toByte(), 0x25.toByte(), 0x01.toByte(), 0x75.toByte(), 0x01.toByte(),
            0x95.toByte(), 0x0f.toByte(), 0x81.toByte(), 0x02.toByte(), 0x15.toByte(), 0x00.toByte(), 0x25.toByte(), 0x00.toByte(),
            0x75.toByte(), 0x01.toByte(), 0x95.toByte(), 0x01.toByte(), 0x81.toByte(), 0x03.toByte(), 0x05.toByte(), 0x0c.toByte(),
            0x0a.toByte(), 0xb2.toByte(), 0x00.toByte(), 0x15.toByte(), 0x00.toByte(), 0x25.toByte(), 0x01.toByte(), 0x95.toByte(),
            0x01.toByte(), 0x75.toByte(), 0x01.toByte(), 0x81.toByte(), 0x02.toByte(), 0x15.toByte(), 0x00.toByte(), 0x25.toByte(),
            0x00.toByte(), 0x75.toByte(), 0x07.toByte(), 0x95.toByte(), 0x01.toByte(), 0x81.toByte(), 0x03.toByte(), 0x05.toByte(),
            0x0f.toByte(), 0x09.toByte(), 0x21.toByte(), 0x85.toByte(), 0x03.toByte(), 0xa1.toByte(), 0x02.toByte(), 0x09.toByte(),
            0x97.toByte(), 0x15.toByte(), 0x00.toByte(), 0x25.toByte(), 0x01.toByte(), 0x75.toByte(), 0x04.toByte(), 0x95.toByte(),
            0x01.toByte(), 0x91.toByte(), 0x02.toByte(), 0x15.toByte(), 0x00.toByte(), 0x25.toByte(), 0x00.toByte(), 0x75.toByte(),
            0x04.toByte(), 0x95.toByte(), 0x01.toByte(), 0x91.toByte(), 0x03.toByte(), 0x09.toByte(), 0x70.toByte(), 0x15.toByte(),
            0x00.toByte(), 0x25.toByte(), 0x64.toByte(), 0x75.toByte(), 0x08.toByte(), 0x95.toByte(), 0x04.toByte(), 0x91.toByte(),
            0x02.toByte(), 0x09.toByte(), 0x50.toByte(), 0x66.toByte(), 0x01.toByte(), 0x10.toByte(), 0x55.toByte(), 0x0e.toByte(),
            0x15.toByte(), 0x00.toByte(), 0x26.toByte(), 0xff.toByte(), 0x00.toByte(), 0x75.toByte(), 0x08.toByte(), 0x95.toByte(),
            0x01.toByte(), 0x91.toByte(), 0x02.toByte(), 0x09.toByte(), 0xa7.toByte(), 0x15.toByte(), 0x00.toByte(), 0x26.toByte(),
            0xff.toByte(), 0x00.toByte(), 0x75.toByte(), 0x08.toByte(), 0x95.toByte(), 0x01.toByte(), 0x91.toByte(), 0x02.toByte(),
            0x65.toByte(), 0x00.toByte(), 0x55.toByte(), 0x00.toByte(), 0x09.toByte(), 0x7c.toByte(), 0x15.toByte(), 0x00.toByte(),
            0x26.toByte(), 0xff.toByte(), 0x00.toByte(), 0x75.toByte(), 0x08.toByte(), 0x95.toByte(), 0x01.toByte(), 0x91.toByte(),
            0x02.toByte(), 0xc0.toByte(), 0xc0.toByte()
        )

    }

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val adapterState = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                    if (adapterState != BluetoothAdapter.STATE_TURNING_OFF) {
                        return
                    }
                    DebugLogManager.i(TAG, "Bluetooth turning off -> deactivating controller and closing GATT server")
                    stateMachine.onSystemEvent(BleSystemEvent.AdapterOff)
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                    val bondState = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)
                    val prevBondState = intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.BOND_NONE)
                    val devName = device?.name ?: device?.address ?: "Unknown"
                    DebugLogManager.i(TAG, "Bond state changed for $devName: $bondState (prev: $prevBondState)")
                    // This broadcast fires for every device the phone bonds with (earbuds, watches...);
                    // only a bond made while pairing, or by the host that already subscribed, is ours.
                    // The host can arm the input report a moment before its bond completes.
                    val isPairingState = stateMachine.currentState is BleState.Pairing ||
                        stateMachine.currentState is BleState.PairingBonding
                    val isHidHost = device != null && hidHosts.containsKey(device.address)
                    if (bondState != BluetoothDevice.BOND_NONE && !isPairingState && !isHidHost) {
                        DebugLogManager.i(TAG, "Ignoring bond of $devName: controller is not in pairing mode")
                        return
                    }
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
                    if (!isKnownOrPairingHost(device)) {
                        DebugLogManager.d(TAG, "Ignoring ACL disconnect from non-HID device $devName")
                        return
                    }

                    // In pure BLE mode, Android sends ACL_DISCONNECTED when the Classic BR/EDR
                    // transport drops or transitions, even while the BLE GATT server link remains active!
                    val gattActive = try {
                        val gattDevices = bluetoothManager.getConnectedDevices(BluetoothProfile.GATT_SERVER)
                        gattDevices.any { it.address.equals(device?.address, ignoreCase = true) }
                    } catch (_: Exception) { false }

                    if (gattActive) {
                        DebugLogManager.i(TAG, "ACL dropped for $devName, but GATT session is active. Preserving connection.")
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
        if (gattServer != null && inputReportChar != null && servicesReady) {
            onReady?.invoke()
            return
        }
        onGattReadyAction = onReady
        if (gattServer == null) {
            setupGattServer()
        }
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
                servicesReady = true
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
                if (!isKnownOrPairingHost(device)) {
                    DebugLogManager.d(TAG, "Ignoring GATT status=$status from non-HID device $devInfo")
                    return
                }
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

                    if (hidHosts.isNotEmpty() && device != null && !hidHosts.containsKey(device.address)) {
                        DebugLogManager.i(TAG, "GATT link from $devInfo ignored: a HID host is already connected")
                        return
                    }
                    if (!isKnownOrPairingHost(device)) {
                        DebugLogManager.d(TAG, "Ignoring passive GATT link from bonded non-HID device $devInfo")
                        return
                    }

                    candidateHostAddress = device?.address
                    device?.let { onConnectionAttempt(it) }
                    stateTimeoutJob?.cancel()
                    connectedDevice = device
                    if (device?.bondState == BluetoothDevice.BOND_BONDED) {
                        _connectionStatus.value = "Connecting: $devInfo"
                        DebugLogManager.i(TAG, "BLE GATT link open for bonded $devInfo - awaiting HID service discovery & CCCD configuration")
                    } else {
                        _connectionStatus.value = "Pairing: $devInfo"
                        DebugLogManager.i(TAG, "BLE GATT link open for unbonded $devInfo - awaiting SMP key exchange")
                        device?.let { unbondedLinkOpenedAt[it.address] = SystemClock.elapsedRealtime() }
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
                    device?.let { trackStaleKeyDrop(it) }
                    val wasHost = device != null && hidHosts.remove(device.address) != null
                    val wasCandidate = device != null && device.address.equals(candidateHostAddress, ignoreCase = true)
                    if (!wasHost && !wasCandidate) {
                        DebugLogManager.d(TAG, "Ignoring GATT disconnect from non-HID device $devInfo")
                        return
                    }
                    if (wasCandidate) candidateHostAddress = null
                    DebugLogManager.i(TAG, "BLE GATT DISCONNECTED: $devInfo")
                    val gattToDisconnect = clientGatt
                    if (gattToDisconnect != null) {
                        try {
                            gattToDisconnect.disconnect()
                        } catch (_: Exception) {}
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

            if (device != null && _controllerState.value != ControllerState.OFF && hidHosts.isEmpty() &&
                (uuid == UUID_CHAR_REPORT_MAP || uuid == UUID_CHAR_HID_INFO || uuid == UUID_CHAR_REPORT || uuid == UUID_CHAR_PROTO_MODE)
            ) {
                promoteToCandidateHost(device)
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

            val isInputReportCccd = descriptor?.uuid == UUID_DESC_CCCD && descriptor.characteristic == inputReportChar
            if (device != null && isInputReportCccd) {
                val notificationsEnabled = ((value?.firstOrNull()?.toInt() ?: 0) and 0x01) != 0
                if (!notificationsEnabled) {
                    hidHosts.remove(device.address)
                    DebugLogManager.i(TAG, "${device.name ?: device.address} unsubscribed from the input report")
                    return
                }
                promoteToCandidateHost(device)
                hidHosts[device.address] = device
                staleKeyDrops.remove(device.address)
                stateTimeoutJob?.cancel()
                isPairingActive = false
                connectedDevice = device
                _isConnected.value = true
                _controllerState.value = ControllerState.CONNECTED
                val name = device.name ?: device.address
                _connectionStatus.value = "Connected: $name"
                updateLastConnected(device)
                stopAdvertising()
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
        DebugLogManager.i(TAG, "Starting BleGamepadServer (Xbox Wireless Controller BLE HOGP)...")

        val ad = adapter
        // Stay un-started while Bluetooth is off so start() can be retried once the user enables it
        if (ad == null || !ad.isEnabled) {
            _connectionStatus.value = "Bluetooth Disabled"
            return
        }
        isStarted = true

        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothDevice.ACTION_PAIRING_REQUEST)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        context.registerReceiver(bluetoothReceiver, filter)
        validateLastConnected()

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

        // 1. Immediately halt advertising
        stopAdvertising()

        val dev = connectedDevice

        // 2. Disconnect and close client loopback
        try {
            clientGatt?.disconnect()
            clientGatt?.close()
        } catch (_: Exception) {}
        clientGatt = null

        // 3. FORCE ACL DISCONNECT: Cancel connection AND close the GATT server instance.
        // Calling close() removes all server registrations in Android's Bluetooth daemon,
        // which forces the radio to send LL_TERMINATE_IND to Linux.
        if (dev != null) {
            try {
                gattServer?.cancelConnection(dev)
            } catch (_: Exception) {}
        }
        try {
            gattServer?.clearServices()
            gattServer?.close()
        } catch (_: Exception) {}
        gattServer = null
        inputReportChar = null
        outputReportChar = null

        servicesReady = false
        candidateHostAddress = null
        connectedDevice = null
        hidHosts.clear()
        _isConnected.value = false
    }

    fun release() {
        stop()
        try {
            context.unregisterReceiver(bluetoothReceiver)
        } catch (_: Exception) {}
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
        servicesReady = false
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
            _connectionStatus.value = "Advertising for: $directTarget"
            DebugLogManager.i(TAG, "Reconnection advertising active targeting host: $directTarget")

            stateTimeoutJob?.cancel()
            stateTimeoutJob = scope.launch {
                delay(15_000L)
                if (stateMachine.currentState is BleState.Reconnecting && !_isConnected.value) {
                    DebugLogManager.w(TAG, "Reconnection advertising timeout (15s) for $directTarget")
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

    private fun getBondedDevices(): List<BluetoothDevice> {
        return adapter?.bondedDevices?.toList() ?: emptyList()
    }

    fun disconnectDeviceInternal() {
        DebugLogManager.i(TAG, "disconnectDeviceInternal() called - explicitly disconnecting")
        stateTimeoutJob?.cancel()
        isPairingActive = false

        _controllerState.value = ControllerState.OFF
        _isConnected.value = false
        _connectionStatus.value = "Disconnected"

        stopAdvertising()

        val dev = connectedDevice
        val hostClients = (hidHosts.values + listOfNotNull(dev)).distinctBy { it.address }
        connectedDevice = null
        candidateHostAddress = null
        servicesReady = false
        hidHosts.clear()

        try {
            clientGatt?.disconnect()
            clientGatt?.close()
        } catch (_: Exception) {}
        clientGatt = null

        for (client in hostClients) {
            try {
                gattServer?.cancelConnection(client)
            } catch (e: Exception) {
                DebugLogManager.w(TAG, "cancelConnection exception: ${e.message}")
            }
            disconnectAudioProfiles(client)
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

        lastReportBytes = GamepadState().buildReport()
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

    private fun connectToDevice(targetDevice: BluetoothDevice) {
        candidateHostAddress = targetDevice.address
        _controllerState.value = ControllerState.RECONNECTING
        _connectionStatus.value = "Advertising for: ${targetDevice.name ?: targetDevice.address}"

        ensureGattServer {
            startAdvertising(directTarget = targetDevice.address)
        }
    }

    fun sendReport(report: ByteArray): Boolean {
        if (!_isConnected.value || _controllerState.value == ControllerState.OFF) {
            return false
        }
        lastReportBytes = report

        // Atomic slot: a newer report overwrites a stale one that hasn't been sent yet
        pendingReport.set(report)

        val now = System.currentTimeMillis()
        // Watchdog: reset latch only if a previous notification hung over 300ms
        if (isNotificationInFlight.get() && (now - lastNotificationDispatchTimeMs > 300L)) {
            isNotificationInFlight.set(false)
        }

        // 3. Dispatch to radio if not currently awaiting an ACK
        if (isNotificationInFlight.compareAndSet(false, true)) {
            flushPendingReport()
        }

        return _isConnected.value && inputReportChar != null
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

        var notifiedAny = false
        for (dev in hidHosts.values) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val code = server.notifyCharacteristicChanged(dev, char, false, report)
                    if (code == android.bluetooth.BluetoothStatusCodes.SUCCESS) {
                        notifiedAny = true
                    }
                } else {
                    @Suppress("DEPRECATION")
                    char.value = report
                    @Suppress("DEPRECATION")
                    val ok = server.notifyCharacteristicChanged(dev, char, false)
                    if (ok) {
                        notifiedAny = true
                    }
                }
            } catch (e: Exception) {
                DebugLogManager.w(TAG, "BLE notifyCharacteristicChanged exception: ${e.message}")
            }
        }
        if (!notifiedAny) {
            isNotificationInFlight.set(false)
        }
    }
}
