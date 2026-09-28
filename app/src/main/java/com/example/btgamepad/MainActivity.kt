package com.example.btgamepad

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt
import kotlin.math.sqrt

class MainActivity : ComponentActivity() {

    private lateinit var hidManager: HidGamepadManager
    private lateinit var httpServer: DebugHttpServer

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DebugLogManager.i("MainActivity", "onCreate started")
        hidManager = HidGamepadManager(applicationContext)
        httpServer = DebugHttpServer(8080, hidManager)
        httpServer.start()

        setContent {
            var hasPermissions by remember { mutableStateOf(checkPermissions()) }

            val permissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions()
            ) { perms ->
                hasPermissions = perms.values.all { it }
                DebugLogManager.i("MainActivity", "Permissions result: $perms, granted=$hasPermissions")
                if (hasPermissions) hidManager.start()
            }

            LaunchedEffect(Unit) {
                if (hasPermissions) {
                    DebugLogManager.i("MainActivity", "Permissions already granted, starting HID manager")
                    hidManager.start()
                } else {
                    DebugLogManager.i("MainActivity", "Requesting Bluetooth permissions")
                    permissionLauncher.launch(getRequiredPermissions())
                }
            }

            Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF16161D)) {
                if (hasPermissions) {
                    GamepadScreen(hidManager, this@MainActivity)
                } else {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Bluetooth permissions required.", color = Color.White)
                            Spacer(modifier = Modifier.height(16.dp))
                            Button(onClick = { permissionLauncher.launch(getRequiredPermissions()) }) {
                                Text("Grant Permissions")
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        DebugLogManager.i("MainActivity", "onDestroy")
        httpServer.stop()
        hidManager.stop()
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
fun GamepadScreen(hidManager: HidGamepadManager, context: Context) {
    val status by hidManager.connectionStatus.collectAsState()
    val isConnected by hidManager.isConnected.collectAsState()
    val isRegistered by hidManager.isRegistered.collectAsState()
    val currentBtName by hidManager.currentBluetoothName.collectAsState()

    var showConnectDialog by remember { mutableStateOf(false) }

    var buttons by remember { mutableIntStateOf(0) }
    var leftStick by remember { mutableStateOf(Offset.Zero) }
    var rightStick by remember { mutableStateOf(Offset.Zero) }
    var ltValue by remember { mutableFloatStateOf(0f) }
    var rtValue by remember { mutableFloatStateOf(0f) }

    val ipAddress = remember { getDeviceIp(context) }

    // Dispatch HID reports whenever any inputs change
    LaunchedEffect(buttons, leftStick, rightStick, ltValue, rtValue) {
        hidManager.sendReport(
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

    // Connect Device Selection Dialog
    if (showConnectDialog) {
        ConnectDeviceDialog(
            hidManager = hidManager,
            context = context,
            onDismiss = { showConnectDialog = false }
        )
    }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 8.dp)) {
        // Top status and Bluetooth connection action bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Status and IP Info
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // Connection indicator dot
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(if (isConnected) Color(0xFF00E676) else if (isRegistered) Color(0xFFFFB300) else Color(0xFFFF5252))
                )
                Column {
                    Text(
                        text = if (isConnected) "Connected: ${hidManager.connectedDevice?.name ?: "Host"}" else "Status: $status",
                        color = Color.White,
                        fontSize = 13.sp
                    )
                    Text(
                        text = "http://$ipAddress:8080",
                        color = Color(0xFF90CAF9),
                        fontSize = 11.sp
                    )
                }
            }

            // Connection action buttons
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                // Read-only announced Bluetooth name label pill
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xFF232332),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF3F3F56)),
                    modifier = Modifier.height(34.dp)
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "BT: $currentBtName",
                            fontSize = 11.sp,
                            color = Color(0xFF81D4FA)
                        )
                    }
                }

                if (isConnected) {
                    Button(
                        onClick = { hidManager.disconnectDevice() },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828)),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Text("Disconnect", fontSize = 12.sp, color = Color.White)
                    }
                } else {
                    Button(
                        onClick = { showConnectDialog = true },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2979FF)),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Text("Connect BT", fontSize = 12.sp, color = Color.White)
                    }
                }

                // Settings icon to open phone's Bluetooth settings
                IconButton(
                    onClick = {
                        try {
                            val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK
                            }
                            context.startActivity(intent)
                        } catch (e: Exception) {
                            DebugLogManager.e("MainActivity", "Failed to launch Bluetooth Settings", e)
                        }
                    },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Settings,
                        contentDescription = "Bluetooth Settings",
                        tint = Color.LightGray,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        // Shoulder row: Triggers (LT, RT) and Bumpers (LB, RB) + System buttons (SELECT, MODE, START)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Left Shoulders: LT Trigger & LB Bumper
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TriggerButton("LT") { pressed, value ->
                    ltValue = value
                    updateButton(HidGamepadManager.BTN_LT, pressed)
                }
                BumperButton("LB") { updateButton(HidGamepadManager.BTN_LB, it) }
            }

            // Center System Buttons: Select, Mode/Home, Start
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SystemButton("SELECT") { updateButton(HidGamepadManager.BTN_SELECT, it) }
                SystemButton("MODE", isHome = true) { updateButton(HidGamepadManager.BTN_MODE, it) }
                SystemButton("START") { updateButton(HidGamepadManager.BTN_START, it) }
            }

            // Right Shoulders: RB Bumper & RT Trigger
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                BumperButton("RB") { updateButton(HidGamepadManager.BTN_RB, it) }
                TriggerButton("RT") { pressed, value ->
                    rtValue = value
                    updateButton(HidGamepadManager.BTN_RT, pressed)
                }
            }
        }

        Spacer(modifier = Modifier.weight(1f))

        // Main Controls Row:
        // Left: D-Pad (Forward/Left/Right/Down) + Left Stick
        // Right: Right Stick + Action Face Buttons (Y, X, B, A)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom
        ) {
            // Left Group: Directional Pad (D-Pad) and Left Analog Thumbstick
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                DPad(
                    onDirectionChange = { normX, normY ->
                        // Send directional inputs to Left Stick
                        leftStick = Offset(normX, normY)
                    }
                )

                Thumbstick(
                    label = "LS",
                    modifier = Modifier.size(136.dp),
                    onValueChange = { nx, ny -> leftStick = Offset(nx, ny) },
                    onL3Change = { updateButton(HidGamepadManager.BTN_L3, it) }
                )
            }

            // Right Group: Right Analog Thumbstick and Action Face Buttons
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Thumbstick(
                    label = "RS",
                    modifier = Modifier.size(136.dp),
                    onValueChange = { nx, ny -> rightStick = Offset(nx, ny) },
                    onL3Change = { updateButton(HidGamepadManager.BTN_R3, it) }
                )

                FaceButtons(
                    onA = { updateButton(HidGamepadManager.BTN_A, it) },
                    onB = { updateButton(HidGamepadManager.BTN_B, it) },
                    onX = { updateButton(HidGamepadManager.BTN_X, it) },
                    onY = { updateButton(HidGamepadManager.BTN_Y, it) }
                )
            }
        }
    }
}

@SuppressLint("MissingPermission")
@Composable
fun ConnectDeviceDialog(
    hidManager: HidGamepadManager,
    context: Context,
    onDismiss: () -> Unit
) {
    val bondedDevices = remember { mutableStateListOf<BluetoothDevice>().apply { addAll(hidManager.getBondedDevices()) } }
    val discoveredDevices by hidManager.discoveredDevices.collectAsState()
    val isScanning by hidManager.isScanning.collectAsState()
    var selectedTab by remember { mutableStateOf(0) }

    DisposableEffect(Unit) {
        onDispose {
            hidManager.stopDiscovery()
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = Color(0xFF242430),
            modifier = Modifier.fillMaxWidth().padding(16.dp)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Bluetooth Devices", fontSize = 16.sp, color = Color.White)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = {
                            bondedDevices.clear()
                            bondedDevices.addAll(hidManager.getBondedDevices())
                            if (selectedTab == 1) {
                                hidManager.startDiscovery()
                            }
                        }) {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh", tint = Color.LightGray)
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.LightGray)
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                // Tabs: Paired Hosts vs Available Nearby
                TabRow(
                    selectedTabIndex = selectedTab,
                    containerColor = Color(0xFF1E1E28),
                    contentColor = Color.White,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp))
                ) {
                    Tab(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        text = { Text("Paired (" + bondedDevices.size + ")", fontSize = 12.sp) }
                    )
                    Tab(
                        selected = selectedTab == 1,
                        onClick = {
                            selectedTab = 1
                            if (!isScanning) {
                                hidManager.startDiscovery()
                            }
                        },
                        text = {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Available (" + discoveredDevices.size + ")", fontSize = 12.sp)
                                if (isScanning) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(10.dp),
                                        strokeWidth = 2.dp,
                                        color = Color(0xFF2979FF)
                                    )
                                }
                            }
                        }
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                if (selectedTab == 0) {
                    // Paired Devices List
                    if (bondedDevices.isEmpty()) {
                        Text(
                            "No paired devices found. Switch to Available or pair via Bluetooth Settings.",
                            fontSize = 13.sp,
                            color = Color.LightGray,
                            modifier = Modifier.padding(vertical = 12.dp)
                        )
                    } else {
                        LazyColumn(modifier = Modifier.heightIn(max = 200.dp)) {
                            items(bondedDevices) { dev ->
                                val isThisConnected = hidManager.connectedDevice?.address == dev.address
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            hidManager.connectToDevice(dev)
                                            onDismiss()
                                        }
                                        .padding(vertical = 10.dp, horizontal = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column {
                                        Text(dev.name ?: "Unknown Device", color = Color.White, fontSize = 14.sp)
                                        Text(dev.address, color = Color.Gray, fontSize = 11.sp)
                                    }
                                    if (isThisConnected) {
                                        Text("Connected", color = Color(0xFF00E676), fontSize = 12.sp)
                                    } else {
                                        Text("Connect", color = Color(0xFF64B5F6), fontSize = 12.sp)
                                    }
                                }
                                HorizontalDivider(color = Color(0xFF333342))
                            }
                        }
                    }
                } else {
                    // Discovered / Available Devices List
                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                if (isScanning) "Scanning for nearby hosts..." else "Scan idle",
                                fontSize = 12.sp,
                                color = Color.LightGray
                            )
                            Button(
                                onClick = {
                                    if (isScanning) hidManager.stopDiscovery() else hidManager.startDiscovery()
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isScanning) Color(0xFFC62828) else Color(0xFF2979FF)
                                ),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                modifier = Modifier.height(26.dp)
                            ) {
                                Text(if (isScanning) "Stop Scan" else "Scan Now", fontSize = 11.sp)
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))

                        val unbondedDiscovered = discoveredDevices.filter { it.bondState != BluetoothDevice.BOND_BONDED }
                        if (unbondedDiscovered.isEmpty()) {
                            Text(
                                if (isScanning) "Searching... Put your host PC into discoverable/pairing mode." else "No new devices found. Click Scan Now.",
                                fontSize = 13.sp,
                                color = Color.LightGray,
                                modifier = Modifier.padding(vertical = 12.dp)
                            )
                        } else {
                            LazyColumn(modifier = Modifier.heightIn(max = 180.dp)) {
                                items(unbondedDiscovered) { dev ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable {
                                                hidManager.pairAndConnect(dev)
                                                onDismiss()
                                            }
                                            .padding(vertical = 8.dp, horizontal = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column {
                                            Text(dev.name ?: "Unknown Device", color = Color.White, fontSize = 14.sp)
                                            Text(dev.address, color = Color.Gray, fontSize = 11.sp)
                                        }
                                        Text("Pair & Connect", color = Color(0xFFFFB300), fontSize = 12.sp)
                                    }
                                    HorizontalDivider(color = Color(0xFF333342))
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val intent = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
                                putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120)
                            }
                            context.startActivity(intent)
                        },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00897B)),
                        contentPadding = PaddingValues(vertical = 6.dp)
                    ) {
                        Text("Make Discoverable (2m)", fontSize = 11.sp)
                    }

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
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3949AB)),
                        contentPadding = PaddingValues(vertical = 6.dp)
                    ) {
                        Text("Bluetooth Settings", fontSize = 11.sp)
                    }
                }
            }
        }
    }
}

// Directional Pad (Forward / Backward / Left / Right)
@Composable
fun DPad(onDirectionChange: (Float, Float) -> Unit) {
    var up by remember { mutableStateOf(false) }
    var down by remember { mutableStateOf(false) }
    var left by remember { mutableStateOf(false) }
    var right by remember { mutableStateOf(false) }

    LaunchedEffect(up, down, left, right) {
        val dx = (if (right) 1.0f else 0f) + (if (left) -1.0f else 0f)
        val dy = (if (down) 1.0f else 0f) + (if (up) -1.0f else 0f)
        onDirectionChange(dx, dy)
    }

    Box(
        modifier = Modifier
            .size(136.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(Color(0xFF20202A)),
        contentAlignment = Alignment.Center
    ) {
        // UP / Forward Button
        DPadArrow("▲", Modifier.align(Alignment.TopCenter).padding(top = 4.dp)) { up = it }
        // DOWN / Backward Button
        DPadArrow("▼", Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp)) { down = it }
        // LEFT Button
        DPadArrow("◀", Modifier.align(Alignment.CenterStart).padding(start = 4.dp)) { left = it }
        // RIGHT Button
        DPadArrow("▶", Modifier.align(Alignment.CenterEnd).padding(end = 4.dp)) { right = it }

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

// Analog Thumbstick with L3/R3 click support
@Composable
fun Thumbstick(
    label: String,
    modifier: Modifier = Modifier,
    onValueChange: (Float, Float) -> Unit,
    onL3Change: (Boolean) -> Unit = {}
) {
    val maxRadius = 140f
    var offset by remember { mutableStateOf(Offset.Zero) }

    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(Color(0xFF22222E))
            .border(2.dp, Color(0xFF333344), CircleShape)
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragEnd = {
                        offset = Offset.Zero
                        onValueChange(0f, 0f)
                    },
                    onDragCancel = {
                        offset = Offset.Zero
                        onValueChange(0f, 0f)
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        val newOffset = offset + dragAmount
                        val distance = sqrt(newOffset.x * newOffset.x + newOffset.y * newOffset.y)

                        offset = if (distance <= maxRadius) {
                            newOffset
                        } else {
                            Offset((newOffset.x / distance) * maxRadius, (newOffset.y / distance) * maxRadius)
                        }

                        val normX = (offset.x / maxRadius).let { if (kotlin.math.abs(it) < 0.05f) 0f else it }
                        val normY = (offset.y / maxRadius).let { if (kotlin.math.abs(it) < 0.05f) 0f else it }
                        onValueChange(normX, normY)
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        // Stick Handle (clickable for L3 / R3 thumb click)
        var isClicked by remember { mutableStateOf(false) }

        Box(
            modifier = Modifier
                .offset { IntOffset(offset.x.roundToInt(), offset.y.roundToInt()) }
                .size(56.dp)
                .clip(CircleShape)
                .background(if (isClicked) Color(0xFF1E88E5) else Color(0xFF3949AB))
                .border(2.dp, Color(0xFF5C6BC0), CircleShape)
                .pointerInput(Unit) {
                    detectTapGestures(
                        onPress = {
                            isClicked = true
                            onL3Change(true)
                            tryAwaitRelease()
                            isClicked = false
                            onL3Change(false)
                        }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            Text(label, color = Color.White, fontSize = 12.sp)
        }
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
            .size(width = if (isHome) 48.dp else 64.dp, height = 30.dp)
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
