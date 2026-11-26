package com.example.btgamepad.ble.state

class BleConnectionStateMachine(
    private val actions: BlePlatformActions
) {
    var currentState: BleState = BleState.Deactivated
        private set

    private var consecutiveFailures = 0

    var onStateChanged: ((BleState) -> Unit)? = null

    fun onUiEvent(event: BleUiEvent) {
        when (event) {
            is BleUiEvent.Click -> handleClick()
            is BleUiEvent.LongClick -> handleLongClick()
        }
    }

    fun onSystemEvent(event: BleSystemEvent) {
        when (event) {
            is BleSystemEvent.ConnectionSuccess -> handleSuccess(event.address)
            is BleSystemEvent.ConnectionFailed -> handleFailure()
            is BleSystemEvent.Bonding -> handleBonding(event.address)
            is BleSystemEvent.AuthenticationError -> handleAuthError(event.address)
            // Android tears down the GATT server when Bluetooth goes off; deactivating
            // closes our handle so the next start rebuilds the HID services from scratch
            is BleSystemEvent.AdapterOff -> deactivate()
        }
    }

    private fun handleClick() {
        when (currentState) {
            is BleState.Deactivated -> {
                val lastDevice = actions.readLastDevice()
                if (lastDevice != null) {
                    consecutiveFailures = 0
                    transitionTo(BleState.Reconnecting(lastDevice, attempt = 1))
                    actions.startDirectedReconnection(lastDevice)
                } else {
                    enterPairing()
                }
            }
            is BleState.Reconnecting,
            is BleState.Pairing,
            is BleState.PairingBonding,
            is BleState.Connected -> {
                deactivate()
            }
        }
    }

    private fun handleLongClick() {
        val lastDevice = actions.readLastDevice()
        if (lastDevice != null) {
            actions.removeHostBond(lastDevice)
            actions.clearLastDevice()
        }
        enterPairing()
    }

    private fun handleSuccess(address: String) {
        consecutiveFailures = 0
        actions.saveLastDevice(address)
        transitionTo(BleState.Connected(address))
    }

    private fun handleBonding(address: String) {
        // Host accepted re-pairing negotiation and started creating a fresh bond
        if (currentState is BleState.Pairing || currentState is BleState.PairingBonding) {
            transitionTo(BleState.PairingBonding(address))
        }
    }

    private fun handleAuthError(address: String) {
        when (val state = currentState) {
            is BleState.Pairing, is BleState.PairingBonding -> {
                // Host sent stale keys and failed. Purge ghost bond and keep pairing alive.
                actions.removeHostBond(address)
                enterPairing()
            }
            is BleState.Reconnecting -> {
                consecutiveFailures++
                if (consecutiveFailures >= 2) {
                    actions.removeHostBond(address)
                    actions.clearLastDevice()
                    enterPairing()
                } else {
                    transitionTo(BleState.Reconnecting(state.targetAddress, attempt = 2))
                    actions.startDirectedReconnection(state.targetAddress)
                }
            }
            else -> Unit
        }
    }

    private fun handleFailure() {
        when (val state = currentState) {
            is BleState.Reconnecting -> {
                consecutiveFailures++
                if (consecutiveFailures >= 2) {
                    // Generic connection failure / timeout: keep bond intact, switch to open pairing
                    enterPairing()
                } else {
                    transitionTo(BleState.Reconnecting(state.targetAddress, attempt = 2))
                    actions.startDirectedReconnection(state.targetAddress)
                }
            }
            is BleState.PairingBonding -> {
                // Negotiation aborted mid-handshake; fallback to open pairing
                enterPairing()
            }
            is BleState.Pairing -> {
                // Open pairing continues listening
            }
            is BleState.Connected -> {
                transitionTo(BleState.Deactivated)
            }
            else -> Unit
        }
    }

    private fun enterPairing() {
        consecutiveFailures = 0
        transitionTo(BleState.Pairing)
        actions.startOpenPairing()
    }

    private fun deactivate() {
        consecutiveFailures = 0
        transitionTo(BleState.Deactivated)
        actions.stopRadio()
    }

    private fun transitionTo(newState: BleState) {
        currentState = newState
        onStateChanged?.invoke(newState)
    }
}
