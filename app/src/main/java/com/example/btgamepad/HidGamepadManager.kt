package com.example.btgamepad

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

class HidGamepadManager(private val context: Context) {

    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    val adapter: BluetoothAdapter? = bluetoothManager.adapter

    var hidDevice: BluetoothHidDevice? = null
        private set
    var connectedDevice: BluetoothDevice? = null
        private set

    private val _connectionStatus = MutableStateFlow("Disconnected")
    val connectionStatus: StateFlow<String> = _connectionStatus.asStateFlow()

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _isRegistered = MutableStateFlow(false)
    val isRegistered: StateFlow<Boolean> = _isRegistered.asStateFlow()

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

    private val _currentBluetoothName = MutableStateFlow<String>("Unknown")
    val currentBluetoothName: StateFlow<String> = _currentBluetoothName.asStateFlow()

    @Volatile
    private var isStarted = false
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    // BroadcastReceiver for Bluetooth Classic discovery & bonding events
    private val discoveryReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(c: Context?, intent: Intent?) {
            when (intent?.action) {
                BluetoothDevice.ACTION_FOUND -> {
                    val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                    if (device != null && !device.address.isNullOrEmpty()) {
                        discoveredMap[device.address] = device
                        _discoveredDevices.value = discoveredMap.values.toList()
                        DebugLogManager.d(TAG, "Discovered device: ${device.name ?: "Unknown"} [${device.address}]")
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
                        // Automatically connect to newly bonded device
                        scope.launch {
                            delay(500)
                            connectToDevice(device)
                        }
                    }
                }
            }
        }
    }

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
        const val TAG = "HidGamepadManager"
        const val REPORT_ID = 1

        // Standard 8-byte HID Gamepad Descriptor
        // - 16 Digital Buttons
        // - 4 Thumbstick Axes (Left X/Y, Right X/Y) 0..255
        // - 2 Trigger Axes (Brake, Accelerator) 0..255
        val GAMEPAD_DESCRIPTOR = byteArrayOf(
            0x05.toByte(), 0x01.toByte(), // USAGE_PAGE (Generic Desktop)
            0x09.toByte(), 0x05.toByte(), // USAGE (Game Pad)
            0xa1.toByte(), 0x01.toByte(), // COLLECTION (Application)
            0x85.toByte(), REPORT_ID.toByte(), //   REPORT_ID (1)

            // 16 Digital Buttons
            0x05.toByte(), 0x09.toByte(), //   USAGE_PAGE (Button)
            0x19.toByte(), 0x01.toByte(), //   USAGE_MINIMUM (Button 1)
            0x29.toByte(), 0x10.toByte(), //   USAGE_MAXIMUM (Button 16)
            0x15.toByte(), 0x00.toByte(), //   LOGICAL_MINIMUM (0)
            0x25.toByte(), 0x01.toByte(), //   LOGICAL_MAXIMUM (1)
            0x75.toByte(), 0x01.toByte(), //   REPORT_SIZE (1)
            0x95.toByte(), 0x10.toByte(), //   REPORT_COUNT (16)
            0x81.toByte(), 0x02.toByte(), //   INPUT (Data,Var,Abs)

            // Left Stick (X, Y) and Right Stick (Z, Rz)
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

            // Triggers (Brake = Left, Accelerator = Right)
            0x05.toByte(), 0x02.toByte(), //   USAGE_PAGE (Simulation Controls)
            0x09.toByte(), 0xc5.toByte(), //   USAGE (Brake)
            0x09.toByte(), 0xc4.toByte(), //   USAGE (Accelerator)
            0x15.toByte(), 0x00.toByte(), //   LOGICAL_MINIMUM (0)
            0x26.toByte(), 0xff.toByte(), 0x00.toByte(), // LOGICAL_MAXIMUM (255)
            0x75.toByte(), 0x08.toByte(), //   REPORT_SIZE (8)
            0x95.toByte(), 0x02.toByte(), //   REPORT_COUNT (2)
            0x81.toByte(), 0x02.toByte(), //   INPUT (Data,Var,Abs)

            0xc0.toByte()                 // END_COLLECTION
        )

        // Button Bitmasks (Standard Linux evdev mapping for 16-button gamepad)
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

    private val serviceListener = object : BluetoothProfile.ServiceListener {
        @SuppressLint("MissingPermission")
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            DebugLogManager.i(TAG, "ServiceListener onServiceConnected: profile=$profile")
            if (profile == BluetoothProfile.HID_DEVICE) {
                hidDevice = proxy as BluetoothHidDevice
                DebugLogManager.i(TAG, "HID Device proxy acquired, registering SDP App...")
                registerSdpApp()
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            DebugLogManager.w(TAG, "ServiceListener onServiceDisconnected: profile=$profile")
            if (profile == BluetoothProfile.HID_DEVICE) {
                hidDevice = null
                _isRegistered.value = false
                _isConnected.value = false
                _connectionStatus.value = "Profile Disconnected"
            }
        }
    }

    private val hidCallback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            DebugLogManager.i(TAG, "hidCallback onAppStatusChanged: registered=$registered, pluggedDevice=${pluggedDevice?.name} (${pluggedDevice?.address})")
            _isRegistered.value = registered
            _connectionStatus.value = if (registered) "Ready for host connection" else "Registration failed"
            if (registered && pluggedDevice != null) {
                connectedDevice = pluggedDevice
                _isConnected.value = true
                _connectionStatus.value = "Connected: ${pluggedDevice.name ?: pluggedDevice.address}"
            } else if (!registered) {
                _isConnected.value = false
                if (isStarted) {
                    scope.launch {
                        delay(1000)
                        if (isStarted && !_isRegistered.value) {
                            DebugLogManager.i(TAG, "Attempting auto-recovery registration...")
                            registerSdpApp()
                        }
                    }
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onConnectionStateChanged(device: BluetoothDevice?, state: Int) {
            val devInfo = "${device?.name ?: "Unknown"} [${device?.address}]"
            DebugLogManager.i(TAG, "hidCallback onConnectionStateChanged: state=$state, device=$devInfo")
            when (state) {
                BluetoothProfile.STATE_CONNECTED -> {
                    connectedDevice = device
                    _isConnected.value = true
                    _connectionStatus.value = "Connected: ${device?.name ?: device?.address}"
                    DebugLogManager.i(TAG, "Game Controller CONNECTED to host: $devInfo")
                }
                BluetoothProfile.STATE_CONNECTING -> {
                    _connectionStatus.value = "Connecting: ${device?.name ?: device?.address}"
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    if (connectedDevice?.address == device?.address) {
                        connectedDevice = null
                    }
                    _isConnected.value = false
                    _connectionStatus.value = if (_isRegistered.value) "Ready for host connection" else "Disconnected"
                    DebugLogManager.i(TAG, "Game Controller disconnected from host: $devInfo")
                }
                BluetoothProfile.STATE_DISCONNECTING -> {
                    _connectionStatus.value = "Disconnecting..."
                }
            }
        }

        override fun onGetReport(device: BluetoothDevice?, type: Byte, id: Byte, bufferSize: Int) {
            DebugLogManager.d(TAG, "hidCallback onGetReport: type=$type, id=$id, bufferSize=$bufferSize")
            if (id.toInt() == REPORT_ID) {
                val report = buildReportBytes(
                    currentButtons,
                    currentLx,
                    currentLy,
                    currentRx,
                    currentRy,
                    currentLt,
                    currentRt
                )
                hidDevice?.replyReport(device, type, id, report)
            }
        }

        override fun onSetReport(device: BluetoothDevice?, type: Byte, id: Byte, data: ByteArray?) {
            DebugLogManager.d(TAG, "hidCallback onSetReport: type=$type, id=$id, dataLen=${data?.size}")
        }

        override fun onSetProtocol(device: BluetoothDevice?, protocol: Byte) {
            DebugLogManager.d(TAG, "hidCallback onSetProtocol: protocol=$protocol")
        }

        override fun onInterruptData(device: BluetoothDevice?, reportId: Byte, data: ByteArray?) {
            DebugLogManager.d(TAG, "hidCallback onInterruptData: reportId=$reportId, len=${data?.size}")
        }
    }

    @SuppressLint("MissingPermission")
    /**
     * Derives a friendly, human-readable model name (e.g. "Fold 5", "Pixel 8", "S24 Ultra")
     * from system settings, original Bluetooth device name, and hardware model fallbacks.
     */
    fun getFriendlyDeviceName(): String {
        val model = android.os.Build.MODEL ?: "Android"
        val candidates = mutableListOf<String>()

        // 1. Settings.Global default_device_name (e.g. "Galaxy Z Fold5")
        try {
            android.provider.Settings.Global.getString(context.contentResolver, "default_device_name")?.let {
                if (it.isNotBlank()) candidates.add(it)
            }
        } catch (_: Exception) {}

        // 2. Original Bluetooth name or device_name (e.g. "Liber's Z Fold5")
        originalAdapterName?.let { if (it.isNotBlank() && !it.startsWith("Joystick -")) candidates.add(it) }
        try {
            android.provider.Settings.Global.getString(context.contentResolver, "device_name")?.let {
                if (it.isNotBlank() && !it.startsWith("Joystick -")) candidates.add(it)
            }
        } catch (_: Exception) {}

        for (cand in candidates) {
            var s = cand.trim()
            // Strip possessive prefix: "Liber's ", "John's "
            s = s.replace(Regex("^.*?['’]s\\s+", RegexOption.IGNORE_CASE), "").trim()
            // Strip brand prefix: "Samsung ", "Galaxy "
            s = s.replace(Regex("^Samsung\\s+", RegexOption.IGNORE_CASE), "").trim()
            s = s.replace(Regex("^Galaxy\\s+", RegexOption.IGNORE_CASE), "").trim()

            // Match "Z Fold5" or "Fold5" -> "Fold 5"
            val foldMatch = Regex("^(?:[Zz]\\s+)?(Fold|Flip)\\s*(\\d+)$", RegexOption.IGNORE_CASE).find(s)
            if (foldMatch != null) {
                val family = foldMatch.groupValues[1].replaceFirstChar { it.uppercase() }
                val num = foldMatch.groupValues[2]
                return "$family $num"
            }

            // Strip standalone "Z " prefix
            s = s.replace(Regex("^[Zz]\\s+"), "").trim()
            if (s.length >= 2 && !s.equals("phone", ignoreCase = true) && !s.equals("android", ignoreCase = true)) {
                return s
            }
        }

        // 3. Fallback known Samsung SM-F / SM-S model prefix mappings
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
        DebugLogManager.i(TAG, "Starting HidGamepadManager...")
        if (adapter == null) {
            DebugLogManager.e(TAG, "BluetoothAdapter is null on this device!")
            _connectionStatus.value = "Bluetooth Not Supported"
            return
        }

        // Register discovery BroadcastReceiver
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_STARTED)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        }
        context.registerReceiver(discoveryReceiver, filter)

        // Store original device name and automatically set announced name to "Joystick - <Friendly Name>"
        try {
            val liveName = adapter.name ?: ""

            // Save original name only if it isn't already a Joystick name
            if (originalAdapterName == null || originalAdapterName?.startsWith("Joystick -") == true) {
                if (!liveName.startsWith("Joystick -")) {
                    originalAdapterName = liveName
                    DebugLogManager.i(TAG, "Saved original adapter name in prefs: '$originalAdapterName'")
                } else {
                    // Fallback if app was killed while renamed
                    originalAdapterName = "Liber's Z Fold5"
                    DebugLogManager.i(TAG, "Initialized default fallback original adapter name: '$originalAdapterName'")
                }
            }

            val friendlyName = getFriendlyDeviceName()
            val autoName = "Joystick - $friendlyName"

            if (liveName != autoName) {
                val renamed = adapter.setName(autoName)
                _currentBluetoothName.value = autoName
                DebugLogManager.i(TAG, "Automatically set Bluetooth adapter name to: '$autoName' (result=$renamed)")
            } else {
                _currentBluetoothName.value = autoName
            }
        } catch (e: Exception) {
            DebugLogManager.w(TAG, "Could not update adapter name on start: ${e.message}")
            _currentBluetoothName.value = adapter.name ?: "Unknown"
        }

        val success = adapter.getProfileProxy(context, serviceListener, BluetoothProfile.HID_DEVICE)
        DebugLogManager.i(TAG, "getProfileProxy(HID_DEVICE) initiated: result=$success")
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        isStarted = false
        DebugLogManager.i(TAG, "Stopping HidGamepadManager...")
        stopDiscovery()

        // Unregister discovery receiver
        try {
            context.unregisterReceiver(discoveryReceiver)
        } catch (_: Exception) {}

        // Restore original Bluetooth adapter name if modified
        restoreOriginalDeviceName()

        hidDevice?.let { dev ->
            try {
                dev.unregisterApp()
            } catch (e: Exception) {
                DebugLogManager.e(TAG, "Error unregistering SDP app", e)
            }
            adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, dev)
        }
        hidDevice = null
        connectedDevice = null
        _isConnected.value = false
        _isRegistered.value = false
        _connectionStatus.value = "Stopped"
    }

    /**
     * Set temporary announced Bluetooth name
     */
    @SuppressLint("MissingPermission")
    fun setAnnouncedName(newName: String): Boolean {
        return try {
            val current = adapter?.name
            if (originalAdapterName == null) {
                originalAdapterName = current
            }
            DebugLogManager.i(TAG, "Setting Bluetooth adapter name from '$current' to '$newName'")
            val ok = adapter?.setName(newName) ?: false
            if (ok) {
                _currentBluetoothName.value = newName
            }
            DebugLogManager.i(TAG, "adapter.setName returned: $ok")
            ok
        } catch (e: Exception) {
            DebugLogManager.e(TAG, "Failed to set Bluetooth name", e)
            false
        }
    }

    /**
     * Restore original Bluetooth adapter name
     */
    @SuppressLint("MissingPermission")
    fun restoreOriginalDeviceName(): Boolean {
        val original = originalAdapterName ?: return false
        return try {
            DebugLogManager.i(TAG, "Restoring Bluetooth adapter name to '$original'")
            val ok = adapter?.setName(original) ?: false
            if (ok) {
                _currentBluetoothName.value = original
                prefs.edit().remove("original_adapter_name").apply()
            }
            DebugLogManager.i(TAG, "restoreOriginalDeviceName returned: $ok")
            ok
        } catch (e: Exception) {
            DebugLogManager.e(TAG, "Failed to restore Bluetooth name", e)
            false
        }
    }

    @SuppressLint("MissingPermission")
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

    @SuppressLint("MissingPermission")
    fun stopDiscovery() {
        val ad = adapter ?: return
        if (ad.isDiscovering) {
            ad.cancelDiscovery()
            DebugLogManager.i(TAG, "cancelDiscovery called")
        }
        _isScanning.value = false
    }

    /**
     * Registers the SDP application with SUBCLASS2_JOYSTICK (or GAMEPAD)
     * and optimized low-latency L2CAP QoS settings (GUARANTEED / low delay).
     */
    @SuppressLint("MissingPermission")
    fun registerSdpApp() {
        DebugLogManager.i(TAG, "Registering Bluetooth HID SDP App with Joystick subclass & low-latency QoS...")

        // Subclass: Major Peripheral (0x00) + Minor Joystick (0x01) or Gamepad (0x02)
        // Android BluetoothHidDevice.SUBCLASS2_JOYSTICK = 1
        val subclass = BluetoothHidDevice.SUBCLASS2_JOYSTICK

        val sdpSettings = BluetoothHidDeviceAppSdpSettings(
            "Android Joystick",
            "Virtual Gamepad & Joystick",
            "Android",
            subclass,
            GAMEPAD_DESCRIPTOR
        )

        // Low-latency Quality of Service (QoS) Settings:
        // Guaranteed service, high token rate, low maximum latency (10ms = 10000us)
        val inQos = BluetoothHidDeviceAppQosSettings(
            BluetoothHidDeviceAppQosSettings.SERVICE_GUARANTEED,
            800,   // tokenRate: bytes/sec
            9,     // tokenBucketSize
            800,   // peakBandwidth
            10000, // latency (microseconds) -> 10ms target
            BluetoothHidDeviceAppQosSettings.MAX // delayVariation
        )
        val outQos = BluetoothHidDeviceAppQosSettings(
            BluetoothHidDeviceAppQosSettings.SERVICE_GUARANTEED,
            800,
            9,
            800,
            10000,
            BluetoothHidDeviceAppQosSettings.MAX
        )

        val registered = hidDevice?.registerApp(
            sdpSettings,
            inQos,
            outQos,
            ContextCompat.getMainExecutor(context),
            hidCallback
        ) ?: false
        DebugLogManager.i(TAG, "registerApp (with QoS & Joystick subclass) returned: $registered")
    }

    @SuppressLint("MissingPermission")
    fun connectToDevice(targetDevice: BluetoothDevice): Boolean {
        stopDiscovery()
        DebugLogManager.i(TAG, "Initiating HID connection to ${targetDevice.name} (${targetDevice.address})")
        val dev = hidDevice ?: return false
        return dev.connect(targetDevice)
    }

    @SuppressLint("MissingPermission")
    fun disconnectDevice(): Boolean {
        val dev = hidDevice ?: return false
        val target = connectedDevice ?: return false
        DebugLogManager.i(TAG, "Disconnecting HID from ${target.name} (${target.address})")
        return dev.disconnect(target)
    }

    @SuppressLint("MissingPermission")
    fun getBondedDevices(): List<BluetoothDevice> {
        return adapter?.bondedDevices?.toList() ?: emptyList()
    }

    @SuppressLint("MissingPermission")
    fun pairAndConnect(targetDevice: BluetoothDevice): Boolean {
        stopDiscovery()
        if (targetDevice.bondState == BluetoothDevice.BOND_BONDED) {
            return connectToDevice(targetDevice)
        }
        DebugLogManager.i(TAG, "Device not bonded, initiating pairing with ${targetDevice.name ?: targetDevice.address}...")
        return targetDevice.createBond()
    }

    @SuppressLint("MissingPermission")
    fun removeBond(targetAddress: String): Boolean {
        val dev = adapter?.getRemoteDevice(targetAddress) ?: return false
        return try {
            DebugLogManager.i(TAG, "Calling removeBond on ${dev.name} ($targetAddress)...")
            val method = dev.javaClass.getMethod("removeBond")
            (method.invoke(dev) as? Boolean) ?: false
        } catch (e: Exception) {
            DebugLogManager.e(TAG, "removeBond failed", e)
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun createBond(targetAddress: String): Boolean {
        val dev = adapter?.getRemoteDevice(targetAddress) ?: return false
        return try {
            DebugLogManager.i(TAG, "Calling createBond on ${dev.name} ($targetAddress)...")
            dev.createBond()
        } catch (e: Exception) {
            DebugLogManager.e(TAG, "createBond failed", e)
            false
        }
    }

    private fun toAxis(v: Float): Byte = ((v.coerceIn(-1f, 1f) * 127f) + 128f).toInt().toByte()
    private fun toTrigger(v: Float): Byte = (v.coerceIn(0f, 1f) * 255f).toInt().toByte()

    fun buildReportBytes(buttons: Int, lx: Float, ly: Float, rx: Float, ry: Float, lt: Float, rt: Float): ByteArray {
        return byteArrayOf(
            (buttons and 0xFF).toByte(),
            ((buttons shr 8) and 0xFF).toByte(),
            toAxis(lx),
            toAxis(ly),
            toAxis(rx),
            toAxis(ry),
            toTrigger(lt),
            toTrigger(rt)
        )
    }

    @SuppressLint("MissingPermission")
    fun sendReport(buttons: Int, lx: Float, ly: Float, rx: Float, ry: Float, lt: Float, rt: Float): Boolean {
        currentButtons = buttons
        currentLx = lx
        currentLy = ly
        currentRx = rx
        currentRy = ry
        currentLt = lt
        currentRt = rt

        val device = connectedDevice
        val dev = hidDevice
        if (device == null || dev == null) {
            lastSendSuccess = false
            return false
        }

        val report = buildReportBytes(buttons, lx, ly, rx, ry, lt, rt)
        val success = dev.sendReport(device, REPORT_ID, report)

        reportsSentCount.incrementAndGet()
        lastSendSuccess = success
        lastSendTimeMs = System.currentTimeMillis()

        DebugLogManager.d(
            TAG,
            "sendReport: success=$success, btn=0x${Integer.toHexString(buttons)}, lx=$lx, ly=$ly, rx=$rx, ry=$ry, lt=$lt, rt=$rt"
        )
        return success
    }
}
