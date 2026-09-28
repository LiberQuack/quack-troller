package com.example.btgamepad

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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

            Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF1E1E24)) {
                if (hasPermissions) {
                    GamepadScreen(hidManager, applicationContext)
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
                Manifest.permission.BLUETOOTH_ADVERTISE
            )
        } else {
            arrayOf(
                Manifest.permission.BLUETOOTH,
                Manifest.permission.BLUETOOTH_ADMIN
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

@Composable
fun GamepadScreen(hidManager: HidGamepadManager, context: Context) {
    val status by hidManager.connectionStatus.collectAsState()
    val isRegistered by hidManager.isRegistered.collectAsState()

    var buttons by remember { mutableIntStateOf(0) }
    var leftStick by remember { mutableStateOf(Offset.Zero) }
    val ipAddress = remember { getDeviceIp(context) }

    // Dispatches updated reports whenever sticks or buttons change
    LaunchedEffect(buttons, leftStick) {
        hidManager.sendReport(
            buttons = buttons,
            lx = leftStick.x,
            ly = leftStick.y,
            rx = 0f,
            ry = 0f,
            lt = 0f,
            rt = 0f
        )
    }

    fun updateButton(mask: Int, pressed: Boolean) {
        buttons = if (pressed) buttons or mask else buttons and mask.inv()
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        // Top status indicators
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(text = "Status: $status", color = Color.LightGray, fontSize = 14.sp)
                Text(
                    text = "HTTP API: http://$ipAddress:8080",
                    color = Color(0xFF64B5F6),
                    fontSize = 12.sp
                )
            }
            Text(
                text = if (isRegistered) "SDP: Ready" else "SDP: Registering...",
                color = if (isRegistered) Color(0xFF4CAF50) else Color(0xFFFF9800),
                fontSize = 14.sp
            )
        }

        // Shoulder buttons row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            GamepadButton("LB", modifier = Modifier.size(width = 80.dp, height = 40.dp)) {
                updateButton(HidGamepadManager.BTN_LB, it)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                GamepadButton("SELECT", modifier = Modifier.size(width = 70.dp, height = 36.dp)) {
                    updateButton(HidGamepadManager.BTN_SELECT, it)
                }
                GamepadButton("START", modifier = Modifier.size(width = 70.dp, height = 36.dp)) {
                    updateButton(HidGamepadManager.BTN_START, it)
                }
            }
            GamepadButton("RB", modifier = Modifier.size(width = 80.dp, height = 40.dp)) {
                updateButton(HidGamepadManager.BTN_RB, it)
            }
        }

        Spacer(modifier = Modifier.weight(1f))

        // Gamepad inputs row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom
        ) {
            // Left Thumbstick
            Thumbstick(
                modifier = Modifier.size(150.dp),
                onValueChange = { normX, normY ->
                    leftStick = Offset(normX, normY)
                }
            )

            // Right Face Buttons
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                GamepadButton("Y", modifier = Modifier.size(54.dp)) { updateButton(HidGamepadManager.BTN_Y, it) }
                Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                    GamepadButton("X", modifier = Modifier.size(54.dp)) { updateButton(HidGamepadManager.BTN_X, it) }
                    GamepadButton("B", modifier = Modifier.size(54.dp)) { updateButton(HidGamepadManager.BTN_B, it) }
                }
                GamepadButton("A", modifier = Modifier.size(54.dp)) { updateButton(HidGamepadManager.BTN_A, it) }
            }
        }
    }
}

@Composable
fun Thumbstick(modifier: Modifier = Modifier, onValueChange: (Float, Float) -> Unit) {
    val maxRadius = 150f
    var offset by remember { mutableStateOf(Offset.Zero) }

    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(Color(0xFF2B2B36))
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

                        // Normalized -1.0 to 1.0 with a small deadzone
                        val normX = (offset.x / maxRadius).let { if (kotlin.math.abs(it) < 0.05f) 0f else it }
                        val normY = (offset.y / maxRadius).let { if (kotlin.math.abs(it) < 0.05f) 0f else it }
                        onValueChange(normX, normY)
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        // Centered Stick Handle
        Box(
            modifier = Modifier
                .offset { IntOffset(offset.x.roundToInt(), offset.y.roundToInt()) }
                .size(60.dp)
                .clip(CircleShape)
                .background(Color(0xFF4A90E2))
        )
    }
}

@Composable
fun GamepadButton(label: String, modifier: Modifier = Modifier, onStateChange: (Boolean) -> Unit) {
    var isPressed by remember { mutableStateOf(false) }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(if (isPressed) Color(0xFF5E6072) else Color(0xFF383844))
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
        Text(text = label, color = Color.White, fontSize = 16.sp)
    }
}
