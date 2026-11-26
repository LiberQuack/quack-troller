package com.example.btgamepad

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import com.example.btgamepad.ble.state.BleState
import com.example.btgamepad.ble.state.BleUiEvent
import com.example.btgamepad.ui.AppMode
import com.example.btgamepad.ui.DuckConnectionButton
import com.example.btgamepad.ui.ModeToggleSwitch
import com.example.btgamepad.ui.OverlayDashboard
import kotlinx.coroutines.delay
import rikka.shizuku.Shizuku

class MainActivity : ComponentActivity() {

    private lateinit var bleServer: BleGamepadServer
    private lateinit var httpServer: DebugHttpServer

    private val SHIZUKU_PERMISSION_CODE = 5001

    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == SHIZUKU_PERMISSION_CODE) {
            DebugLogManager.i("MainActivity", "Shizuku permission result: $grantResult")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DebugLogManager.i("MainActivity", "onCreate started")
        bleServer = BleGamepadServer(applicationContext)
        httpServer = DebugHttpServer(8080, bleServer)
        httpServer.start()

        try {
            Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        } catch (_: Exception) {}

        setContent {
            var hasPermissions by remember { mutableStateOf(checkPermissions()) }
            var appMode by rememberSaveable { mutableStateOf(AppMode.BLUETOOTH) }

            val permissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions()
            ) { perms ->
                hasPermissions = perms.values.all { it }
                DebugLogManager.i("MainActivity", "Permissions result: $perms, granted=$hasPermissions")
                if (hasPermissions && appMode == AppMode.BLUETOOTH) bleServer.start()
            }

            LaunchedEffect(Unit) {
                if (hasPermissions) {
                    DebugLogManager.i("MainActivity", "Permissions already granted, starting BLE server")
                    bleServer.start()
                } else {
                    DebugLogManager.i("MainActivity", "Requesting Bluetooth permissions")
                    permissionLauncher.launch(getRequiredPermissions())
                }
            }

            Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF16161D)) {
                when (appMode) {
                    AppMode.BLUETOOTH -> {
                        if (hasPermissions) {
                            GamepadScreen(
                                bleServer = bleServer,
                                context = this@MainActivity,
                                currentMode = appMode,
                                onModeChange = { appMode = it }
                            )
                        } else {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    ModeToggleSwitch(
                                        currentMode = appMode,
                                        onModeChange = { appMode = it }
                                    )
                                    Spacer(modifier = Modifier.height(20.dp))
                                    Text("Bluetooth permissions required for Gamepad HID mode.", color = Color.White)
                                    Spacer(modifier = Modifier.height(16.dp))
                                    Button(onClick = { permissionLauncher.launch(getRequiredPermissions()) }) {
                                        Text("Grant Permissions")
                                    }
                                }
                            }
                        }
                    }
                    AppMode.OVERLAY -> {
                        OverlayDashboard(
                            context = this@MainActivity,
                            currentMode = appMode,
                            onModeChange = { appMode = it },
                            onRequestShizuku = { requestShizukuPermission() }
                        )
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        DebugLogManager.i("MainActivity", "onDestroy")
        try {
            Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        } catch (_: Exception) {}
        httpServer.stop()
        bleServer.release()
    }

    private fun requestShizukuPermission() {
        try {
            if (Shizuku.pingBinder()) {
                if (Shizuku.getVersion() < 11) {
                    Toast.makeText(this, "Shizuku v11+ required", Toast.LENGTH_SHORT).show()
                } else {
                    Shizuku.requestPermission(SHIZUKU_PERMISSION_CODE)
                }
            } else {
                Toast.makeText(this, "Shizuku service is not running. Please start Shizuku first.", Toast.LENGTH_LONG).show()
            }
        } catch (e: Exception) {
            DebugLogManager.e("MainActivity", "Failed to request Shizuku permission", e)
        }
    }

    private fun checkPermissions(): Boolean {
        return getRequiredPermissions().all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun getRequiredPermissions(): Array<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_ADVERTISE,
                Manifest.permission.BLUETOOTH_SCAN
            )
        } else {
            arrayOf(
                Manifest.permission.BLUETOOTH,
                Manifest.permission.BLUETOOTH_ADMIN,
                Manifest.permission.ACCESS_FINE_LOCATION
            )
        }
    }
}

fun getDeviceIp(context: Context): String {
    return try {
        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val ip = wifiManager?.connectionInfo?.ipAddress ?: 0
        if (ip != 0) {
            String.format(
                "%d.%d.%d.%d",
                ip and 0xff,
                ip shr 8 and 0xff,
                ip shr 16 and 0xff,
                ip shr 24 and 0xff
            )
        } else {
            "0.0.0.0"
        }
    } catch (_: Exception) {
        "0.0.0.0"
    }
}

@SuppressLint("MissingPermission")
@Composable
fun GamepadScreen(
    bleServer: BleGamepadServer,
    context: Context,
    currentMode: AppMode,
    onModeChange: (AppMode) -> Unit
) {
    val isConnected by bleServer.isConnected.collectAsState()
    val bleState by bleServer.bleState.collectAsState()
    val currentBtName by bleServer.currentBluetoothName.collectAsState()
    val lastConnectedName by bleServer.lastConnectedName.collectAsState()

    var showConnectDialog by remember { mutableStateOf(false) }

    fun dispatchDuckEvent(event: BleUiEvent) {
        if (event is BleUiEvent.LongClick) {
            Toast.makeText(context, "Cleared paired hosts • Pairing / Sync", Toast.LENGTH_SHORT).show()
        }
        bleServer.stateMachine.onUiEvent(event)
    }

    // Duck press held back while the system "Turn on Bluetooth?" dialog is showing
    var pendingDuckEvent by remember { mutableStateOf<BleUiEvent?>(null) }
    val enableBluetoothLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val event = pendingDuckEvent
        pendingDuckEvent = null
        if (result.resultCode != Activity.RESULT_OK) {
            Toast.makeText(context, "Bluetooth is required to connect", Toast.LENGTH_SHORT).show()
            return@rememberLauncherForActivityResult
        }
        bleServer.start()
        event?.let { dispatchDuckEvent(it) }
    }

    var buttons by remember { mutableIntStateOf(0) }
    var leftStick by remember { mutableStateOf(Offset.Zero) }
    var rightStick by remember { mutableStateOf(Offset.Zero) }
    var ltValue by remember { mutableFloatStateOf(0f) }
    var rtValue by remember { mutableFloatStateOf(0f) }

    // Stream report updates whenever inputs change
    LaunchedEffect(buttons, leftStick, rightStick, ltValue, rtValue) {
        bleServer.sendReport(
            buttons = buttons,
            lx = leftStick.x,
            ly = leftStick.y,
            rx = rightStick.x,
            ry = rightStick.y,
            lt = ltValue,
            rt = rtValue
        )
    }

    fun updateButton(mask: Int, pressed: Boolean) {
        buttons = if (pressed) buttons or mask else buttons and mask.inv()
    }

    val faceButtonsMask = BleGamepadServer.BTN_A or BleGamepadServer.BTN_B or BleGamepadServer.BTN_X or BleGamepadServer.BTN_Y
    fun updateFaceButtons(activeMask: Int) {
        buttons = (buttons and faceButtonsMask.inv()) or (activeMask and faceButtonsMask)
    }

    val dpadMask = BleGamepadServer.BTN_DPAD_UP or BleGamepadServer.BTN_DPAD_DOWN or BleGamepadServer.BTN_DPAD_LEFT or BleGamepadServer.BTN_DPAD_RIGHT
    fun updateDpadButtons(activeMask: Int) {
        buttons = (buttons and dpadMask.inv()) or (activeMask and dpadMask)
    }

    // Connect Device Selection Dialog
    if (showConnectDialog) {
        ConnectDeviceDialog(
            bleServer = bleServer,
            context = context,
            onDismiss = { showConnectDialog = false }
        )
    }

    val phoneName = bleServer.adapter?.name ?: "this phone"

    // A host keeps reconnecting with a pairing this phone forgot; hosts don't re-pair on their own
    val staleKeyHost by bleServer.staleKeyHost.collectAsState()
    staleKeyHost?.let { hostName ->
        InstructionsDialog(
            title = "Forget this phone on $hostName",
            intro = "$hostName keeps trying to connect with an old pairing that this phone no longer has.",
            sections = listOf(
                InstructionSection(
                    "Fix it",
                    listOf(
                        "On the other device ($hostName), open the Bluetooth settings.",
                        "Forget \"$phoneName\".",
                        "On this phone, long-press the duck to start pairing.",
                        "On the other device, add \"$phoneName\" again and confirm the code on both screens."
                    )
                )
            ),
            note = "If it pairs but doesn't reconnect later, restart the other device.",
            onDismiss = { bleServer.dismissStaleKeyHost() }
        )
    }

    val nobodyConnecting by bleServer.nobodyConnecting.collectAsState()
    if (nobodyConnecting) {
        InstructionsDialog(
            title = "Nothing is connecting",
            intro = "\"$phoneName\" has been visible for 10 seconds, but no device tried to connect.",
            sections = listOf(
                InstructionSection(
                    "Connecting for the first time",
                    listOf(
                        "On the other device, open the Bluetooth settings.",
                        "Add \"$phoneName\".",
                        "Confirm the code on both screens."
                    )
                ),
                InstructionSection(
                    "Paired before",
                    listOf(
                        "On the other device, forget \"$phoneName\".",
                        "Add it again."
                    )
                ),
                InstructionSection(
                    "Still not connecting",
                    listOf(
                        "On this phone, open the Bluetooth settings and forget the other device.",
                        "Long-press the duck and pair again."
                    )
                )
            ),
            onDismiss = { bleServer.dismissNobodyConnecting() }
        )
    }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 8.dp)) {
        // Top status and Bluetooth connection action bar:
        // Left: Mode Switcher (Bluetooth / Overlay)
        // Center: [Status Label] - [Duck Guide Button] - [BT Name Label]
        // Right: [Disconnect] [Advanced]
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            // Mode Switcher on Left
            Box(modifier = Modifier.align(Alignment.CenterStart)) {
                ModeToggleSwitch(currentMode = currentMode, onModeChange = onModeChange)
            }

            // Group of 3 centered together: [Status Label] - [Duck Guide Button] - [BT Name Label]
            Row(
                modifier = Modifier.align(Alignment.Center),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Left Label: Connection status with indicator dot & Last Connected sub-label
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(
                                    when (bleState) {
                                        is BleState.Connected -> Color(0xFF00E676)
                                        is BleState.Pairing -> Color(0xFF00E5FF)
                                        is BleState.PairingBonding -> Color(0xFFFFB300)
                                        is BleState.Reconnecting -> Color(0xFF2979FF)
                                        is BleState.Deactivated -> Color(0xFF757588)
                                    }
                                )
                        )
                        Text(
                            text = when (val st = bleState) {
                                is BleState.Connected -> "Connected: ${bleServer.connectedDevice?.name ?: lastConnectedName.ifEmpty { "Host" }}"
                                is BleState.Pairing -> "Pairing / Sync"
                                is BleState.PairingBonding -> "Bonding: ${st.address}..."
                                is BleState.Reconnecting -> "Reconnecting (attempt ${st.attempt})..."
                                is BleState.Deactivated -> "Disconnected"
                            },
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Medium
                        )
                    }
                    if (bleState !is BleState.Connected && lastConnectedName.isNotEmpty()) {
                        Text(
                            text = "Last Connected: $lastConnectedName",
                            fontSize = 10.sp,
                            color = Color(0xFFAAAAAA),
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Normal
                        )
                    }
                }

                // Center Duck Connection Button with dynamic animated LED ring
                DuckConnectionButton(
                    state = bleState,
                    onUiEvent = { event ->
                        if (bleServer.adapter?.isEnabled == true) {
                            dispatchDuckEvent(event)
                            return@DuckConnectionButton
                        }
                        pendingDuckEvent = event
                        enableBluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                    },
                    size = 54.dp,
                    usePixelDuck = true
                )

                // Right Label: Read-only announced Bluetooth name
                Text(
                    text = "BT: $currentBtName",
                    fontSize = 12.sp,
                    color = Color(0xFF81D4FA),
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Normal
                )
            }

            // Right Corner Action Buttons: Disconnect (if connected) & Advanced Button
            Row(
                modifier = Modifier.align(Alignment.CenterEnd),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isConnected) {
                    Button(
                        onClick = { bleServer.disconnectDevice() },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828)),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Text("Disconnect", fontSize = 12.sp, color = Color.White)
                    }
                }

                Button(
                    onClick = { showConnectDialog = true },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E2E3E)),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF45455D)),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.height(34.dp)
                ) {
                    Text("Advanced", fontSize = 12.sp, color = Color.White)
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        // Center System Buttons: View, Guide, Share, Menu
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SystemButton("VIEW") { updateButton(BleGamepadServer.BTN_VIEW, it) }
                SystemButton("GUIDE", isHome = true) { updateButton(BleGamepadServer.BTN_GUIDE, it) }
                SystemButton("SHARE") { updateButton(BleGamepadServer.BTN_SHARE, it) }
                SystemButton("MENU") { updateButton(BleGamepadServer.BTN_MENU, it) }
            }
        }

        Spacer(modifier = Modifier.weight(1f))

        // Main Controls Row:
        // Left Column: Shoulder Touchpad (LT/LB) above Directional Touchpad & Left Thumbstick
        // Right Column: Shoulder Touchpad (RB/RT) above Right Thumbstick & Action Touchpad (ABXY)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom
        ) {
            // Left Column
            Column(
                horizontalAlignment = Alignment.Start,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                ShoulderTouchpad(
                    side = ShoulderSide.LEFT,
                    width = 262.5.dp,
                    height = 75.dp,
                    onBumperChange = { updateButton(BleGamepadServer.BTN_LB, it) },
                    onTriggerChange = { pressed, value ->
                        ltValue = if (pressed) value else 0f
                    }
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    DirectionalTouchpad(
                        modifier = Modifier.padding(bottom = 52.dp),
                        size = 210.dp,
                        onButtonsUpdated = { newMask ->
                            updateDpadButtons(newMask)
                        }
                    )

                    Thumbstick(
                        label = "LS",
                        size = 204.dp,
                        onValueChange = { nx, ny -> leftStick = Offset(nx, ny) },
                        onL3Change = { updateButton(BleGamepadServer.BTN_LSB, it) }
                    )
                }
            }

            // Right Column
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                ShoulderTouchpad(
                    side = ShoulderSide.RIGHT,
                    width = 262.5.dp,
                    height = 75.dp,
                    onBumperChange = { updateButton(BleGamepadServer.BTN_RB, it) },
                    onTriggerChange = { pressed, value ->
                        rtValue = if (pressed) value else 0f
                    }
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    Thumbstick(
                        label = "RS",
                        size = 204.dp,
                        onValueChange = { nx, ny -> rightStick = Offset(nx, ny) },
                        onL3Change = { updateButton(BleGamepadServer.BTN_RSB, it) }
                    )

                    XboxTouchpad(
                        modifier = Modifier.padding(bottom = 52.dp),
                        size = 210.dp,
                        onButtonsUpdated = { newMask ->
                            updateFaceButtons(newMask)
                        }
                    )
                }
            }
        }
    }
}

data class InstructionSection(val heading: String, val steps: List<String>)

@Composable
fun InstructionsDialog(
    title: String,
    intro: String,
    sections: List<InstructionSection>,
    onDismiss: () -> Unit,
    note: String? = null
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF22222E),
        title = { Text(title, color = Color.White) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text(intro, color = Color(0xFFDDDDDD), fontSize = 15.sp)
                sections.forEach { section ->
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            section.heading,
                            color = Color(0xFF81D4FA),
                            fontSize = 15.sp,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
                        )
                        section.steps.forEachIndexed { index, step ->
                            Row {
                                Text("${index + 1}.", color = Color(0xFFAAAAAA), modifier = Modifier.width(24.dp))
                                Text(step, color = Color(0xFFDDDDDD))
                            }
                        }
                    }
                }
                note?.let { Text(it, color = Color(0xFFAAAAAA), fontSize = 12.sp) }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Got it") }
        }
    )
}

@SuppressLint("MissingPermission")
@Composable
fun ConnectDeviceDialog(
    bleServer: BleGamepadServer,
    context: Context,
    onDismiss: () -> Unit
) {
    val bondedDevices = remember { mutableStateListOf<BluetoothDevice>().apply { addAll(bleServer.getBondedDevices()) } }
    val discoveredDevices by bleServer.discoveredDevices.collectAsState()
    val isScanning by bleServer.isScanning.collectAsState()
    val isConnected by bleServer.isConnected.collectAsState()

    // Auto-close dialog after 1.5s when connected
    LaunchedEffect(isConnected) {
        if (isConnected) {
            delay(1500)
            onDismiss()
        }
    }

    DisposableEffect(Unit) {
        // Automatically start discovery when popup opens
        bleServer.startDiscovery()
        onDispose {
            bleServer.stopDiscovery()
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = Color(0xFF22222E),
            border = androidx.compose.foundation.BorderStroke(
                width = if (isConnected) 2.5.dp else 1.dp,
                color = if (isConnected) Color(0xFF00E676) else Color(0xFF3B3B4F)
            ),
            modifier = Modifier.fillMaxWidth().padding(12.dp)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Top Action Bar with Refresh, Title, Clear Paired Hosts, Close
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = {
                        bondedDevices.clear()
                        bondedDevices.addAll(bleServer.getBondedDevices())
                        bleServer.startAdvertising()
                        bleServer.startDiscovery()
                    }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh", tint = Color.LightGray)
                    }

                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "Bluetooth Gamepad Hosts",
                            fontSize = 14.sp,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                            color = Color.White
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        Button(
                            onClick = {
                                bleServer.clearBondedDevices()
                                bondedDevices.clear()
                                bondedDevices.addAll(bleServer.getBondedDevices())
                                Toast.makeText(context, "Cleared paired hosts", Toast.LENGTH_SHORT).show()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828)),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier.height(26.dp)
                        ) {
                            Text("Clear Paired Hosts", fontSize = 10.sp, color = Color.White)
                        }
                    }

                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.LightGray)
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Unified merged list: Paired hosts on top, Available nearby hosts at the end
                val bondedAddresses = bondedDevices.map { it.address }.toSet()
                val unbondedDiscovered = discoveredDevices.filter { !bondedAddresses.contains(it.address) }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 240.dp)
                ) {
                    if (bondedDevices.isNotEmpty()) {
                        item {
                            Text(
                                text = "PAIRED HOSTS",
                                fontSize = 11.sp,
                                color = Color(0xFF90CAF9),
                                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                                modifier = Modifier.padding(top = 4.dp, bottom = 4.dp, start = 4.dp)
                            )
                        }

                        items(bondedDevices) { dev ->
                            val isThisConnected = bleServer.connectedDevice?.address == dev.address
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        bleServer.pairAndConnect(dev)
                                    }
                                    .padding(vertical = 8.dp, horizontal = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(dev.name ?: "Host PC", color = Color.White, fontSize = 13.sp)
                                    Text(dev.address, color = Color.Gray, fontSize = 10.sp)
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    if (isThisConnected) {
                                        Text("Connected", color = Color(0xFF00E676), fontSize = 12.sp)
                                    } else {
                                        Text("Pair / Connect", color = Color(0xFF64B5F6), fontSize = 11.sp)
                                    }
                                    IconButton(
                                        onClick = {
                                            bleServer.unpairDevice(dev)
                                            bondedDevices.remove(dev)
                                            Toast.makeText(context, "Unpaired ${dev.name ?: dev.address}", Toast.LENGTH_SHORT).show()
                                        },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(Icons.Default.Delete, contentDescription = "Unpair", tint = Color(0xFFEF5350), modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                            HorizontalDivider(color = Color(0xFF333342))
                        }
                    }

                    // Available nearby devices section
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 10.dp, bottom = 4.dp, start = 4.dp, end = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "AVAILABLE NEARBY (${unbondedDiscovered.size})",
                                fontSize = 11.sp,
                                color = Color(0xFFFFB300),
                                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
                            )
                            if (isScanning) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(10.dp),
                                        strokeWidth = 2.dp,
                                        color = Color(0xFFFFB300)
                                    )
                                    Text("Scanning...", fontSize = 10.sp, color = Color.LightGray)
                                }
                            }
                        }
                    }

                    if (unbondedDiscovered.isEmpty()) {
                        item {
                            Text(
                                text = if (isScanning) "Searching for nearby hosts... Make PC discoverable." else "No other devices found. Tap Refresh to scan.",
                                fontSize = 12.sp,
                                color = Color.Gray,
                                modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp)
                            )
                        }
                    } else {
                        items(unbondedDiscovered) { dev ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        bleServer.pairAndConnect(dev)
                                    }
                                    .padding(vertical = 8.dp, horizontal = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column {
                                    Text(dev.name ?: "Unknown Device", color = Color.White, fontSize = 13.sp)
                                    Text(dev.address, color = Color.Gray, fontSize = 10.sp)
                                }
                                Text("Pair & Connect", color = Color(0xFFFFB300), fontSize = 11.sp)
                            }
                            HorizontalDivider(color = Color(0xFF333342))
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Button(
                    onClick = {
                        try {
                            val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK
                            }
                            context.startActivity(intent)
                        } catch (e: Exception) {
                            DebugLogManager.e("MainActivity", "Failed to launch Settings", e)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3949AB)),
                    contentPadding = PaddingValues(vertical = 6.dp)
                ) {
                    Text("Bluetooth Settings", fontSize = 11.sp)
                }
            }
        }
    }
}

// Xbox Guide Button with authentic LED blinking frequencies and 8-bit Duck icon
@Composable
fun QuackGuideButton(
    controllerState: ControllerState,
    onShortPress: () -> Unit,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bleState = when (controllerState) {
        ControllerState.OFF -> BleState.Deactivated
        ControllerState.RECONNECTING -> BleState.Reconnecting("", 1)
        ControllerState.PAIRING -> BleState.Pairing
        ControllerState.CONNECTED -> BleState.Connected("")
    }
    DuckConnectionButton(
        state = bleState,
        onUiEvent = { event ->
            when (event) {
                is BleUiEvent.Click -> onShortPress()
                is BleUiEvent.LongClick -> onLongPress()
            }
        },
        modifier = modifier,
        size = 54.dp,
        usePixelDuck = true
    )
}

// Directional Pad (D-Pad Up / Down / Left / Right)
@Composable
fun DPad(onButtonChange: (Int, Boolean) -> Unit) {
    Box(
        modifier = Modifier
            .size(136.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(Color(0xFF20202A)),
        contentAlignment = Alignment.Center
    ) {
        // UP Button (Button 12)
        DPadArrow("▲", Modifier.align(Alignment.TopCenter).padding(top = 4.dp)) {
            onButtonChange(BleGamepadServer.BTN_DPAD_UP, it)
        }
        // DOWN Button (Button 13)
        DPadArrow("▼", Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp)) {
            onButtonChange(BleGamepadServer.BTN_DPAD_DOWN, it)
        }
        // LEFT Button (Button 14)
        DPadArrow("◀", Modifier.align(Alignment.CenterStart).padding(start = 4.dp)) {
            onButtonChange(BleGamepadServer.BTN_DPAD_LEFT, it)
        }
        // RIGHT Button (Button 15)
        DPadArrow("▶", Modifier.align(Alignment.CenterEnd).padding(end = 4.dp)) {
            onButtonChange(BleGamepadServer.BTN_DPAD_RIGHT, it)
        }

        // Center visual core
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(Color(0xFF282836))
        )
    }
}

@Composable
fun DPadArrow(symbol: String, modifier: Modifier = Modifier, onStateChange: (Boolean) -> Unit) {
    var isPressed by remember { mutableStateOf(false) }

    Box(
        modifier = modifier
            .size(42.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (isPressed) Color(0xFF4A90E2) else Color(0xFF2D2D3C))
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        isPressed = true
                        onStateChange(true)
                        tryAwaitRelease()
                        isPressed = false
                        onStateChange(false)
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Text(symbol, color = if (isPressed) Color.White else Color(0xFFB0B0C0), fontSize = 16.sp)
    }
}

// Face Buttons Cluster (A, B, X, Y)
@Composable
fun FaceButtons(
    onA: (Boolean) -> Unit,
    onB: (Boolean) -> Unit,
    onX: (Boolean) -> Unit,
    onY: (Boolean) -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        ActionButton("Y", Color(0xFFFBC02D), onStateChange = onY)
        Row(horizontalArrangement = Arrangement.spacedBy(26.dp)) {
            ActionButton("X", Color(0xFF039BE5), onStateChange = onX)
            ActionButton("B", Color(0xFFE53935), onStateChange = onB)
        }
        ActionButton("A", Color(0xFF43A047), onStateChange = onA)
    }
}

@Composable
fun ActionButton(label: String, activeColor: Color, onStateChange: (Boolean) -> Unit) {
    var isPressed by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(if (isPressed) activeColor else Color(0xFF2B2B3A))
            .border(2.dp, if (isPressed) activeColor else Color(0xFF3F3F54), CircleShape)
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        isPressed = true
                        onStateChange(true)
                        tryAwaitRelease()
                        isPressed = false
                        onStateChange(false)
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (isPressed) Color.White else activeColor,
            fontSize = 18.sp
        )
    }
}

// Bumper Button (LB, RB)
@Composable
fun BumperButton(label: String, onStateChange: (Boolean) -> Unit) {
    var isPressed by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .size(width = 76.dp, height = 36.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (isPressed) Color(0xFF5E6072) else Color(0xFF2E2E3C))
            .border(1.dp, Color(0xFF424256), RoundedCornerShape(10.dp))
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        isPressed = true
                        onStateChange(true)
                        tryAwaitRelease()
                        isPressed = false
                        onStateChange(false)
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Text(text = label, color = Color.White, fontSize = 13.sp)
    }
}

// Trigger Button (LT, RT) supporting full analog pull + digital click
@Composable
fun TriggerButton(label: String, onTriggerChange: (Boolean, Float) -> Unit) {
    var isPressed by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .size(width = 76.dp, height = 36.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (isPressed) Color(0xFFEF6C00) else Color(0xFF372E26))
            .border(1.dp, if (isPressed) Color(0xFFFF9800) else Color(0xFF5D4037), RoundedCornerShape(10.dp))
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        isPressed = true
                        onTriggerChange(true, 1.0f)
                        tryAwaitRelease()
                        isPressed = false
                        onTriggerChange(false, 0.0f)
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (isPressed) Color.White else Color(0xFFFFB74D),
            fontSize = 13.sp
        )
    }
}

// System buttons (Select, Start, Mode)
@Composable
fun SystemButton(label: String, isHome: Boolean = false, onStateChange: (Boolean) -> Unit) {
    var isPressed by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .size(width = if (isHome) 46.dp else 50.dp, height = 30.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (isPressed) Color(0xFF7E57C2) else Color(0xFF2B2836))
            .border(1.dp, Color(0xFF453F57), RoundedCornerShape(8.dp))
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        isPressed = true
                        onStateChange(true)
                        tryAwaitRelease()
                        isPressed = false
                        onStateChange(false)
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = Color.LightGray,
            fontSize = 10.sp
        )
    }
}
