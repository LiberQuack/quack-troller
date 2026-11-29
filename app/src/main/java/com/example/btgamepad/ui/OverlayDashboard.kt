package com.example.btgamepad.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.btgamepad.PixelDuckIcon
import com.example.btgamepad.layout.LayoutRepository
import com.example.btgamepad.layout.getInstance
import com.example.btgamepad.overlay.GamepadOverlayService
import rikka.shizuku.Shizuku

enum class AppMode {
    BLUETOOTH,
    OVERLAY
}

@Composable
fun ModeToggleSwitch(
    currentMode: AppMode,
    onModeChange: (AppMode) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0xFF222230))
            .border(1.dp, Color(0xFF38384C), RoundedCornerShape(20.dp))
            .padding(3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Bluetooth Mode Tab
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(16.dp))
                .background(if (currentMode == AppMode.BLUETOOTH) Color(0xFF2979FF) else Color.Transparent)
                .clickable { onModeChange(AppMode.BLUETOOTH) }
                .padding(horizontal = 12.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text("📶", fontSize = 12.sp)
                Text(
                    text = "Bluetooth",
                    color = if (currentMode == AppMode.BLUETOOTH) Color.White else Color(0xFFB0B0C0),
                    fontSize = 12.sp,
                    fontWeight = if (currentMode == AppMode.BLUETOOTH) FontWeight.Bold else FontWeight.Medium
                )
            }
        }

        // Overlay Mode Tab
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(16.dp))
                .background(if (currentMode == AppMode.OVERLAY) Color(0xFF00E5FF) else Color.Transparent)
                .clickable { onModeChange(AppMode.OVERLAY) }
                .padding(horizontal = 12.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text("🎮", fontSize = 12.sp)
                Text(
                    text = "Overlay",
                    color = if (currentMode == AppMode.OVERLAY) Color.Black else Color(0xFFB0B0C0),
                    fontSize = 12.sp,
                    fontWeight = if (currentMode == AppMode.OVERLAY) FontWeight.Bold else FontWeight.Medium
                )
            }
        }
    }
}

@Composable
fun OverlayDashboard(
    context: Context,
    currentMode: AppMode,
    onModeChange: (AppMode) -> Unit,
    onRequestShizuku: () -> Unit,
    onEnterEditMode: () -> Unit = { onModeChange(AppMode.BLUETOOTH) }
) {
    val prefs = remember {
        context.getSharedPreferences(GamepadOverlayService.PREFS_NAME, Context.MODE_PRIVATE)
    }
    val layoutRepo = remember { LayoutRepository.getInstance(context) }
    val layoutsDoc by layoutRepo.document.collectAsState()
    val activeLayout = layoutsDoc.activeLayout()

    val isRunning by GamepadOverlayService.isRunning.collectAsState()

    var canDrawOverlays by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var isShizukuRunning by remember { mutableStateOf(false) }
    var hasShizukuPermission by remember { mutableStateOf(false) }
    var isBatteryOptIgnored by remember {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        mutableStateOf(pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false)
    }

    var overlayOpacity by remember {
        mutableFloatStateOf(prefs.getFloat(GamepadOverlayService.KEY_OPACITY, 0.70f))
    }
    var showLayoutManager by remember { mutableStateOf(false) }

    fun refreshStates() {
        canDrawOverlays = Settings.canDrawOverlays(context)
        isShizukuRunning = try { Shizuku.pingBinder() } catch (_: Exception) { false }
        hasShizukuPermission = try {
            isShizukuRunning && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Exception) { false }
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        isBatteryOptIgnored = pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshStates()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        refreshStates()
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (showLayoutManager) {
        LayoutManagerDialog(
            repository = layoutRepo,
            onDismiss = { showLayoutManager = false },
            onEnterEditMode = onEnterEditMode
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        // Top Bar: Mode Switcher on Left, Title in Center, Status Indicator on Right
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            Box(modifier = Modifier.align(Alignment.CenterStart)) {
                ModeToggleSwitch(currentMode = currentMode, onModeChange = onModeChange)
            }

            Row(
                modifier = Modifier.align(Alignment.Center),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PixelDuckIcon(size = 32.dp)
                Text(
                    text = "Virtual Gamepad Overlay (Shizuku + uinput)",
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Row(
                modifier = Modifier.align(Alignment.CenterEnd),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(if (isRunning) Color(0xFF00E676) else Color(0xFF757588))
                )
                Text(
                    text = if (isRunning) "Active" else "Inactive",
                    color = if (isRunning) Color(0xFF00E676) else Color(0xFFB0B0C0),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        // Two-Column Landscape Layout
        Row(
            modifier = Modifier
                .fillMaxSize()
                .weight(1f),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Left Column: Pre-Flight Permissions & Subsystem Checks
            Surface(
                color = Color(0xFF1E1E2A),
                shape = RoundedCornerShape(12.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF333348)),
                modifier = Modifier
                    .weight(1.1f)
                    .fillMaxHeight()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(12.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "System Requirements",
                        color = Color(0xFF00E5FF),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )

                    StatusCard(
                        title = "1. Shizuku Subsystem (/dev/uinput)",
                        status = when {
                            hasShizukuPermission -> StatusType.OK
                            isShizukuRunning -> StatusType.WARNING
                            else -> StatusType.ERROR
                        },
                        statusText = when {
                            hasShizukuPermission -> "Authorized (UID 2000 Shell Active)"
                            isShizukuRunning -> "Shizuku running, permission needed"
                            else -> "Shizuku service not detected"
                        },
                        actionLabel = when {
                            !hasShizukuPermission && isShizukuRunning -> "Grant Permission"
                            !isShizukuRunning -> "Open Shizuku"
                            else -> null
                        },
                        onAction = {
                            if (isShizukuRunning && !hasShizukuPermission) {
                                onRequestShizuku()
                            } else {
                                val pkg = "moe.shizuku.privileged.api"
                                val launchIntent = context.packageManager.getLaunchIntentForPackage(pkg)
                                if (launchIntent != null) {
                                    context.startActivity(launchIntent)
                                } else {
                                    Toast.makeText(
                                        context,
                                        "Please install Shizuku to use non-root uinput virtualization",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        }
                    )

                    StatusCard(
                        title = "2. Floating Overlay Window",
                        status = if (canDrawOverlays) StatusType.OK else StatusType.WARNING,
                        statusText = if (canDrawOverlays) "Granted (SYSTEM_ALERT_WINDOW)" else "Required to display discrete island controls",
                        actionLabel = if (!canDrawOverlays) "Grant Permission" else null,
                        onAction = {
                            val intent = Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}")
                            )
                            context.startActivity(intent)
                        }
                    )

                    StatusCard(
                        title = "3. Background Execution",
                        status = if (isBatteryOptIgnored) StatusType.OK else StatusType.INFO,
                        statusText = if (isBatteryOptIgnored) "Exempt from battery saver" else "Recommended to prevent OEM kill during gaming",
                        actionLabel = if (!isBatteryOptIgnored) "Optimize" else null,
                        onAction = {
                            try {
                                val intent = Intent(
                                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                    Uri.parse("package:${context.packageName}")
                                )
                                context.startActivity(intent)
                            } catch (_: Exception) {
                                Toast.makeText(context, "Battery saver settings opened", Toast.LENGTH_SHORT).show()
                            }
                        }
                    )

                    Text(
                        text = "• Discrete floating islands mirror your active customizable layout and pass unhandled touches through to the game.",
                        fontSize = 11.sp,
                        color = Color(0xFF9090A0)
                    )
                }
            }

            // Right Column: Layout Selection, Opacity & Launch
            Surface(
                color = Color(0xFF1E1E2A),
                shape = RoundedCornerShape(12.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF333348)),
                modifier = Modifier
                    .weight(0.9f)
                    .fillMaxHeight()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(12.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "Overlay Configuration",
                            color = Color(0xFF00E5FF),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )

                        // Opacity Setting
                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("Default Island Opacity", color = Color.White, fontSize = 12.sp)
                                Text("${(overlayOpacity * 100).toInt()}%", color = Color(0xFF00E5FF), fontSize = 12.sp)
                            }
                            Slider(
                                value = overlayOpacity,
                                onValueChange = {
                                    overlayOpacity = it
                                    prefs.edit().putFloat(GamepadOverlayService.KEY_OPACITY, it).apply()
                                },
                                valueRange = 0.20f..1.0f,
                                modifier = Modifier.height(28.dp)
                            )
                        }

                        // Active Layout Card
                        Surface(
                            color = Color(0xFF262636),
                            shape = RoundedCornerShape(10.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF38384C)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("Active Layout", color = Color(0xFFB0B0C0), fontSize = 10.sp)
                                        Text(
                                            text = "${activeLayout.name} (${activeLayout.widgets.size} widgets)",
                                            color = Color.White,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        OutlinedButton(
                                            onClick = { showLayoutManager = true },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                            modifier = Modifier.height(30.dp)
                                        ) {
                                            Text("Manage", fontSize = 11.sp, color = Color(0xFF00E5FF))
                                        }
                                    }
                                }

                                // Quick layout switcher chips
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    layoutsDoc.layouts.take(4).forEach { layoutItem ->
                                        val selected = layoutItem.id == activeLayout.id
                                        Surface(
                                            color = if (selected) Color(0xFF00E5FF) else Color(0xFF32344A),
                                            shape = RoundedCornerShape(8.dp),
                                            modifier = Modifier.clickable { layoutRepo.selectLayout(layoutItem.id) }
                                        ) {
                                            Text(
                                                text = layoutItem.name,
                                                color = if (selected) Color.Black else Color.White,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Main Action Buttons
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (isRunning) {
                            Button(
                                onClick = {
                                    val stopIntent = Intent(context, GamepadOverlayService::class.java).apply {
                                        action = GamepadOverlayService.ACTION_STOP_OVERLAY
                                    }
                                    context.startService(stopIntent)
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(44.dp),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text("🔴 Stop Floating Overlay", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White)
                            }

                            OutlinedButton(
                                onClick = {
                                    (context as? Activity)?.moveTaskToBack(true)
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(38.dp),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text("🚀 Minimize to Game", fontSize = 12.sp, color = Color(0xFF00E5FF))
                            }
                        } else {
                            Button(
                                onClick = {
                                    if (!canDrawOverlays) {
                                        Toast.makeText(context, "Please grant Overlay permission first", Toast.LENGTH_SHORT).show()
                                        val intent = Intent(
                                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                            Uri.parse("package:${context.packageName}")
                                        )
                                        context.startActivity(intent)
                                        return@Button
                                    }

                                    if (!hasShizukuPermission) {
                                        if (isShizukuRunning) {
                                            onRequestShizuku()
                                        } else {
                                            Toast.makeText(context, "Shizuku is required for /dev/uinput access", Toast.LENGTH_LONG).show()
                                        }
                                        return@Button
                                    }

                                    val intent = Intent(context, GamepadOverlayService::class.java)
                                    ContextCompat.startForegroundService(context, intent)

                                    (context as? Activity)?.moveTaskToBack(true)
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00C853)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text("▶ Launch Overlay Gamepad", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.White)
                            }
                        }
                    }
                }
            }
        }
    }
}

enum class StatusType {
    OK,
    WARNING,
    ERROR,
    INFO
}

@Composable
fun StatusCard(
    title: String,
    status: StatusType,
    statusText: String,
    actionLabel: String? = null,
    onAction: () -> Unit = {}
) {
    val statusColor = when (status) {
        StatusType.OK -> Color(0xFF00E676)
        StatusType.WARNING -> Color(0xFFFFB300)
        StatusType.ERROR -> Color(0xFFFF5252)
        StatusType.INFO -> Color(0xFF81D4FA)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF262636))
            .border(1.dp, Color(0xFF38384C), RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.weight(1f)
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(statusColor)
            )
            Column {
                Text(text = title, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Text(text = statusText, color = Color(0xFFB0B0C0), fontSize = 10.sp)
            }
        }

        if (actionLabel != null) {
            Button(
                onClick = onAction,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3A3A52)),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.height(28.dp)
            ) {
                Text(actionLabel, fontSize = 10.sp, color = Color.White)
            }
        }
    }
}
