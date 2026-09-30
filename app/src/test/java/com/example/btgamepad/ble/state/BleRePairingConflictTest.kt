package com.example.btgamepad.ble.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BleRePairingConflictTest {

    private lateinit var actions: FakeBlePlatformActions
    private lateinit var stateMachine: BleConnectionStateMachine

    @Before
    fun setUp() {
        actions = FakeBlePlatformActions()
        stateMachine = BleConnectionStateMachine(actions)
    }

    @Test
    fun `when in pairing mode, incoming stale connection triggering re-bond transitions to Connected`() {
        // Setup: Android has NO saved device and is in Pairing mode
        actions.clearLastDevice()
        stateMachine.onUiEvent(BleUiEvent.Click)
        assertEquals(BleState.Pairing, stateMachine.currentState)

        val pcAddress = "E4:5F:01:8A:22:9C"

        // 1. Host (PC) connects with old keys; Android triggers repair/bonding phase
        stateMachine.onSystemEvent(BleSystemEvent.Bonding(pcAddress))
        assertEquals(BleState.PairingBonding(pcAddress), stateMachine.currentState)

        // 2. Fresh key exchange finishes successfully
        stateMachine.onSystemEvent(BleSystemEvent.ConnectionSuccess(pcAddress))

        // Assert: System successfully connected and stored the new keys/device
        assertEquals(BleState.Connected(pcAddress), stateMachine.currentState)
        assertEquals(pcAddress, actions.storedDevice)
    }

    @Test
    fun `when in pairing mode, stale connection with fatal auth error purges rogue bond and stays in Pairing`() {
        actions.clearLastDevice()
        stateMachine.onUiEvent(BleUiEvent.Click)
        assertEquals(BleState.Pairing, stateMachine.currentState)

        val stalePcAddress = "E4:5F:01:8A:22:9C"

        // Host attempts connection with expired LTK -> triggers Authentication Error (HCI 0x06 / Key Missing)
        stateMachine.onSystemEvent(BleSystemEvent.AuthenticationError(stalePcAddress))

        // Assert: Ghost bond is wiped via reflection, radio remains in Pairing mode
        assertTrue("Residual bond must be purged", actions.unbondedDevices.contains(stalePcAddress))
        assertEquals(BleState.Pairing, stateMachine.currentState)
        assertTrue("Pairing advertising must remain active", actions.isOpenPairingActive)
        assertNull(actions.storedDevice)
    }

    @Test
    fun `mid-handshake bonding failure resets cleanly back to Pairing`() {
        actions.clearLastDevice()
        stateMachine.onUiEvent(BleUiEvent.Click)

        val pcAddress = "E4:5F:01:8A:22:9C"
        stateMachine.onSystemEvent(BleSystemEvent.Bonding(pcAddress))
        assertEquals(BleState.PairingBonding(pcAddress), stateMachine.currentState)

        // PC suddenly drops connection during key exchange (e.g., user clicked cancel on Windows)
        stateMachine.onSystemEvent(BleSystemEvent.ConnectionFailed("GATT 133 / Connection terminated"))

        // Assert: Reverts to open pairing ready for next attempt
        assertEquals(BleState.Pairing, stateMachine.currentState)
        assertTrue(actions.isOpenPairingActive)
    }

    @Test
    fun `auth error while reconnecting increments failure count towards auto-forget`() {
        val savedPc = "AA:BB:CC:DD:EE:FF"
        actions.storedDevice = savedPc

        // 1. Android attempts reconnecting to saved device
        stateMachine.onUiEvent(BleUiEvent.Click)
        assertEquals(BleState.Reconnecting(savedPc, attempt = 1), stateMachine.currentState)

        // 2. PC has forgotten Android, rejects connection with auth error (Attempt 1)
        stateMachine.onSystemEvent(BleSystemEvent.AuthenticationError(savedPc))
        assertEquals(BleState.Reconnecting(savedPc, attempt = 2), stateMachine.currentState)

        // 3. Second rejection (Attempt 2)
        stateMachine.onSystemEvent(BleSystemEvent.AuthenticationError(savedPc))

        // Assert: Automatically forgets the conflicting host and switches to open Pairing
        assertEquals(BleState.Pairing, stateMachine.currentState)
        assertNull(actions.storedDevice)
        assertTrue(actions.unbondedDevices.contains(savedPc))
    }
}
