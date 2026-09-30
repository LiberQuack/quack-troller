package com.example.btgamepad.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.content.SharedPreferences
import com.example.btgamepad.BleGamepadServer
import com.example.btgamepad.ble.state.BlePlatformActions

@SuppressLint("MissingPermission")
class AndroidBlePlatformDriver(
    private val context: Context,
    private val adapter: BluetoothAdapter?,
    private val bleServer: BleGamepadServer,
    private val prefs: SharedPreferences
) : BlePlatformActions {

    override fun startDirectedReconnection(address: String) {
        bleServer.startAdvertising(directTarget = address)
    }

    override fun startOpenPairing() {
        bleServer.startAdvertising(directTarget = null)
    }

    override fun stopRadio() {
        bleServer.stop()
    }

    override fun removeHostBond(address: String) {
        val device = adapter?.getRemoteDevice(address) ?: return
        try {
            val removeBondMethod = BluetoothDevice::class.java.getMethod("removeBond")
            removeBondMethod.invoke(device)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    override fun readLastDevice(): String? {
        return prefs.getString(KEY_LAST_DEVICE, null)
    }

    override fun saveLastDevice(address: String) {
        prefs.edit().putString(KEY_LAST_DEVICE, address).apply()
    }

    override fun clearLastDevice() {
        prefs.edit().remove(KEY_LAST_DEVICE).apply()
    }

    companion object {
        const val KEY_LAST_DEVICE = "ble_last_connected_device"
    }
}
