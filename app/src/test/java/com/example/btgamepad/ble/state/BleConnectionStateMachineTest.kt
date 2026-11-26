package com.example.btgamepad.ble.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class FakeBlePlatformActions : BlePlatformActions {
    var storedDevice: String? = null
    var activeReconnectionTarget: String? = null
    var isOpenPairingActive = false
    var isRadioStopped = false
    val unbondedDevices = mutableListOf<String>()

    override fun startDirectedReconnection(address: String) {
        activeReconnectionTarget = address
        isOpenPairingActive = false
        isRadioStopped = false
    }

    override fun startOpenPairing() {
        isOpenPairingActive = true
        activeReconnectionTarget = null
        isRadioStopped = false
    }

    override fun stopRadio() {
        isRadioStopped = true
        isOpenPairingActive = false
        activeReconnectionTarget = null
    }

    override fun removeHostBond(address: String) {
        unbondedDevices.add(address)
    }

    override fun readLastDevice(): String? = storedDevice
    override fun saveLastDevice(address: String) { storedDevice = address }
    override fun clearLastDevice() { storedDevice = null }
}

class BleConnectionStateMachineTest {

    private lateinit var actions: FakeBlePlatformActions
    private lateinit var stateMachine: BleConnectionStateMachine

    @Before
    fun setUp() {
        actions = FakeBlePlatformActions()
        stateMachine = BleConnectionStateMachine(actions)
    }

    @Test
    fun `initial state is Deactivated`() {
        assertEquals(BleState.Deactivated, stateMachine.currentState)
    }

    @Test
    fun `click with no last device transitions directly to Pairing`() {
        actions.storedDevice = null

        stateMachine.onUiEvent(BleUiEvent.Click)

        assertEquals(BleState.Pairing, stateMachine.currentState)
        assertTrue(actions.isOpenPairingActive)
    }

    @Test
    fun `click with last device starts Reconnecting to target`() {
        val targetMac = "CC:F8:26:F3:81:0F"
        actions.storedDevice = targetMac

        stateMachine.onUiEvent(BleUiEvent.Click)

        assertEquals(BleState.Reconnecting(targetMac, attempt = 1), stateMachine.currentState)
        assertEquals(targetMac, actions.activeReconnectionTarget)
    }

    @Test
    fun `connection success while Reconnecting transitions to Connected and saves address`() {
        val targetMac = "CC:F8:26:F3:81:0F"
        actions.storedDevice = targetMac
        stateMachine.onUiEvent(BleUiEvent.Click)

        stateMachine.onSystemEvent(BleSystemEvent.ConnectionSuccess(targetMac))

        assertEquals(BleState.Connected(targetMac), stateMachine.currentState)
        assertEquals(targetMac, actions.storedDevice)
    }

    @Test
    fun `first failure retries Reconnecting`() {
        val targetMac = "CC:F8:26:F3:81:0F"
        actions.storedDevice = targetMac
        stateMachine.onUiEvent(BleUiEvent.Click)

        stateMachine.onSystemEvent(BleSystemEvent.ConnectionFailed("Timeout"))

        assertEquals(BleState.Reconnecting(targetMac, attempt = 2), stateMachine.currentState)
        assertEquals(targetMac, actions.activeReconnectionTarget)
        assertTrue(actions.unbondedDevices.isEmpty())
    }

    @Test
    fun `second consecutive failure preserves bond and falls back to Pairing`() {
        val targetMac = "CC:F8:26:F3:81:0F"
        actions.storedDevice = targetMac
        stateMachine.onUiEvent(BleUiEvent.Click)

        // Attempt 1 fails
        stateMachine.onSystemEvent(BleSystemEvent.ConnectionFailed("Attempt 1 Failed"))
        // Attempt 2 fails
        stateMachine.onSystemEvent(BleSystemEvent.ConnectionFailed("Attempt 2 Failed"))

        assertEquals(BleState.Pairing, stateMachine.currentState)
        assertTrue(actions.isOpenPairingActive)
        assertEquals(targetMac, actions.storedDevice)
        assertTrue(actions.unbondedDevices.isEmpty())
    }

    @Test
    fun `auth error during reconnection forgets device, removes bond, and falls back to Pairing on second failure`() {
        val targetMac = "CC:F8:26:F3:81:0F"
        actions.storedDevice = targetMac
        stateMachine.onUiEvent(BleUiEvent.Click)

        stateMachine.onSystemEvent(BleSystemEvent.AuthenticationError(targetMac))
        assertEquals(BleState.Reconnecting(targetMac, attempt = 2), stateMachine.currentState)

        stateMachine.onSystemEvent(BleSystemEvent.AuthenticationError(targetMac))
        assertEquals(BleState.Pairing, stateMachine.currentState)
        assertTrue(actions.isOpenPairingActive)
        assertNull(actions.storedDevice)
        assertTrue(actions.unbondedDevices.contains(targetMac))
    }

    @Test
    fun `long click clears previous bond and enters Pairing immediately`() {
        val previousMac = "AA:BB:CC:DD:EE:FF"
        actions.storedDevice = previousMac

        stateMachine.onUiEvent(BleUiEvent.LongClick)

        assertEquals(BleState.Pairing, stateMachine.currentState)
        assertTrue(actions.isOpenPairingActive)
        assertNull(actions.storedDevice)
        assertTrue(actions.unbondedDevices.contains(previousMac))
    }

    @Test
    fun `click while Reconnecting deactivates and stops radio`() {
        actions.storedDevice = "CC:F8:26:F3:81:0F"
        stateMachine.onUiEvent(BleUiEvent.Click) // Now Reconnecting

        stateMachine.onUiEvent(BleUiEvent.Click) // Cancel

        assertEquals(BleState.Deactivated, stateMachine.currentState)
        assertTrue(actions.isRadioStopped)
    }

    @Test
    fun `click while Pairing deactivates and stops radio`() {
        actions.storedDevice = null
        stateMachine.onUiEvent(BleUiEvent.Click) // Now Pairing

        stateMachine.onUiEvent(BleUiEvent.Click) // Cancel

        assertEquals(BleState.Deactivated, stateMachine.currentState)
        assertTrue(actions.isRadioStopped)
    }

    @Test
    fun `click while Connected disconnects and deactivates`() {
        val mac = "CC:F8:26:F3:81:0F"
        actions.storedDevice = mac
        stateMachine.onUiEvent(BleUiEvent.Click)
        stateMachine.onSystemEvent(BleSystemEvent.ConnectionSuccess(mac)) // Now Connected

        stateMachine.onUiEvent(BleUiEvent.Click) // Disconnect

        assertEquals(BleState.Deactivated, stateMachine.currentState)
        assertTrue(actions.isRadioStopped)
    }

    @Test
    fun `adapter turning off while Pairing deactivates and stops radio`() {
        actions.storedDevice = null
        stateMachine.onUiEvent(BleUiEvent.Click) // Now Pairing

        stateMachine.onSystemEvent(BleSystemEvent.AdapterOff)

        assertEquals(BleState.Deactivated, stateMachine.currentState)
        assertTrue(actions.isRadioStopped)
    }
}
