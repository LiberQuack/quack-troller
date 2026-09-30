package com.example.btgamepad.classic

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.example.btgamepad.DebugLogManager
import java.util.concurrent.Executors

@SuppressLint("MissingPermission")
class ClassicHidServer(
    private val context: Context,
    private val adapter: BluetoothAdapter?,
    private val reportMap: ByteArray,
    private val onConnectionChange: (BluetoothDevice?, Int) -> Unit
) {
    companion object {
        const val TAG = "ClassicHidServer"
    }

    private var hidDevice: BluetoothHidDevice? = null
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    var connectedDevice: BluetoothDevice? = null
        private set
    var isRegistered = false
        private set

    private val callback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            isRegistered = registered
            DebugLogManager.i(TAG, "onAppStatusChanged: registered=$registered, pluggedDevice=${pluggedDevice?.name ?: pluggedDevice?.address}")
            if (registered && pluggedDevice != null) {
                connectedDevice = pluggedDevice
                onConnectionChange(pluggedDevice, BluetoothProfile.STATE_CONNECTED)
            }
        }

        override fun onConnectionStateChanged(device: BluetoothDevice?, state: Int) {
            val devInfo = device?.name ?: device?.address ?: "Unknown"
            DebugLogManager.i(TAG, "Classic HID onConnectionStateChanged: $devInfo, state=$state")
            when (state) {
                BluetoothProfile.STATE_CONNECTED -> {
                    connectedDevice = device
                    onConnectionChange(device, BluetoothProfile.STATE_CONNECTED)
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    if (connectedDevice?.address == device?.address) {
                        connectedDevice = null
                    }
                    onConnectionChange(device, BluetoothProfile.STATE_DISCONNECTED)
                }
            }
        }

        override fun onGetReport(device: BluetoothDevice?, type: Byte, id: Byte, bufferSize: Int) {
            DebugLogManager.d(TAG, "onGetReport: type=$type, id=$id, bufferSize=$bufferSize")
            hidDevice?.replyReport(device, type, id, ByteArray(bufferSize.coerceAtMost(16)))
        }

        override fun onSetReport(device: BluetoothDevice?, type: Byte, id: Byte, data: ByteArray?) {
            DebugLogManager.d(TAG, "onSetReport: type=$type, id=$id")
            hidDevice?.reportError(device, BluetoothHidDevice.ERROR_RSP_SUCCESS)
        }

        override fun onSetProtocol(device: BluetoothDevice?, protocol: Byte) {
            DebugLogManager.d(TAG, "onSetProtocol: protocol=$protocol")
        }

        override fun onInterruptData(device: BluetoothDevice?, reportId: Byte, data: ByteArray?) {
            DebugLogManager.d(TAG, "onInterruptData: reportId=$reportId")
        }
    }

    private val serviceListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
            if (profile == BluetoothProfile.HID_DEVICE) {
                DebugLogManager.i(TAG, "BluetoothProfile.HID_DEVICE proxy connected successfully")
                hidDevice = proxy as? BluetoothHidDevice
                registerApp()
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile == BluetoothProfile.HID_DEVICE) {
                DebugLogManager.i(TAG, "BluetoothProfile.HID_DEVICE proxy disconnected")
                hidDevice = null
                isRegistered = false
            }
        }
    }

    fun start() {
        val ad = adapter ?: return
        try {
            val success = ad.getProfileProxy(context, serviceListener, BluetoothProfile.HID_DEVICE)
            DebugLogManager.i(TAG, "getProfileProxy(HID_DEVICE) returned: $success")
        } catch (e: Exception) {
            DebugLogManager.e(TAG, "Failed to getProfileProxy for HID_DEVICE", e)
        }
    }

    fun stop() {
        try {
            val dev = connectedDevice
            if (dev != null) {
                hidDevice?.disconnect(dev)
            }
            if (isRegistered) {
                hidDevice?.unregisterApp()
            }
            adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, hidDevice)
        } catch (e: Exception) {
            DebugLogManager.w(TAG, "Error stopping Classic HID server: ${e.message}")
        }
        hidDevice = null
        connectedDevice = null
        isRegistered = false
    }

    private fun registerApp() {
        val hid = hidDevice ?: return
        try {
            val sdp = BluetoothHidDeviceAppSdpSettings(
                "Xbox Wireless Controller",
                "Xbox Wireless Controller",
                "Microsoft Corporation",
                0x08.toByte(), // Subclass: Gamepad
                reportMap
            )
            val registered = hid.registerApp(sdp, null, null, executor, callback)
            DebugLogManager.i(TAG, "hidDevice.registerApp called, returned: $registered")
        } catch (e: Exception) {
            DebugLogManager.e(TAG, "hidDevice.registerApp failed", e)
        }
    }

    fun connect(device: BluetoothDevice, retryCount: Int = 3): Boolean {
        val hid = hidDevice ?: return false
        return try {
            val result = hid.connect(device)
            DebugLogManager.i(TAG, "hidDevice.connect(${device.name ?: device.address}) returned: $result (remaining retries: $retryCount)")
            if (!result && retryCount > 0) {
                mainHandler.postDelayed({
                    if (connectedDevice == null && device.bondState == BluetoothDevice.BOND_BONDED) {
                        DebugLogManager.i(TAG, "Retrying hidDevice.connect for ${device.name ?: device.address}...")
                        connect(device, retryCount - 1)
                    }
                }, 800)
            }
            result
        } catch (e: Exception) {
            DebugLogManager.e(TAG, "hid.connect failed for ${device.address}", e)
            false
        }
    }

    fun disconnect(device: BluetoothDevice): Boolean {
        val hid = hidDevice ?: return false
        return try {
            val result = hid.disconnect(device)
            DebugLogManager.i(TAG, "hidDevice.disconnect(${device.name ?: device.address}) returned: $result")
            result
        } catch (e: Exception) {
            DebugLogManager.e(TAG, "hid.disconnect failed", e)
            false
        }
    }

    fun sendReport(device: BluetoothDevice, reportId: Int, reportData: ByteArray): Boolean {
        val hid = hidDevice ?: return false
        return try {
            hid.sendReport(device, reportId, reportData)
        } catch (e: Exception) {
            DebugLogManager.w(TAG, "Classic HID sendReport exception: ${e.message}")
            false
        }
    }
}
