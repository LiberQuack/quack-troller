package com.example.btgamepad.ble.state

sealed interface BleState {
    data object Deactivated : BleState
    data class Reconnecting(val targetAddress: String, val attempt: Int) : BleState
    data object Pairing : BleState
    data class PairingBonding(val address: String) : BleState // Handshake in progress
    data class Connected(val deviceAddress: String) : BleState
}

sealed interface BleUiEvent {
    data object Click : BleUiEvent
    data object LongClick : BleUiEvent
}

sealed interface BleSystemEvent {
    data class ConnectionSuccess(val address: String) : BleSystemEvent
    data class ConnectionFailed(val reason: String) : BleSystemEvent
    data class Bonding(val address: String) : BleSystemEvent
    data class AuthenticationError(val address: String) : BleSystemEvent
    data object AdapterOff : BleSystemEvent
}

interface BlePlatformActions {
    fun startDirectedReconnection(address: String)
    fun startOpenPairing()
    fun stopRadio()
    fun removeHostBond(address: String)
    fun readLastDevice(): String?
    fun saveLastDevice(address: String)
    fun clearLastDevice()
}
