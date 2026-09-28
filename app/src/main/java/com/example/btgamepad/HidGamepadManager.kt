package com.example.btgamepad

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
                    // Auto recover if unregistered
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

    fun start() {
        if (isStarted) return
        isStarted = true
        DebugLogManager.i(TAG, "Starting HidGamepadManager...")
        if (adapter == null) {
            DebugLogManager.e(TAG, "BluetoothAdapter is null on this device!")
            _connectionStatus.value = "Bluetooth Not Supported"
            return
        }
        val success = adapter.getProfileProxy(context, serviceListener, BluetoothProfile.HID_DEVICE)
        DebugLogManager.i(TAG, "getProfileProxy(HID_DEVICE) initiated: result=$success")
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        isStarted = false
        DebugLogManager.i(TAG, "Stopping HidGamepadManager...")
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

    @SuppressLint("MissingPermission")
    fun registerSdpApp() {
        DebugLogManager.i(TAG, "Registering Bluetooth HID SDP App...")
        val sdpSettings = BluetoothHidDeviceAppSdpSettings(
            "Android Virtual Gamepad",
            "Virtual Controller",
            "Android",
            BluetoothHidDevice.SUBCLASS1_COMBO,
            GAMEPAD_DESCRIPTOR
        )
        val registered = hidDevice?.registerApp(
            sdpSettings,
            null,
            null,
            ContextCompat.getMainExecutor(context),
            hidCallback
        ) ?: false
        DebugLogManager.i(TAG, "registerApp call returned: $registered")
    }

    @SuppressLint("MissingPermission")
    fun connectToDevice(targetDevice: BluetoothDevice): Boolean {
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
