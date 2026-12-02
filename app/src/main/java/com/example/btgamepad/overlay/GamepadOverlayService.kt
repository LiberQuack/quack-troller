package com.example.btgamepad.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import com.example.btgamepad.DebugLogManager
import com.example.btgamepad.IGamepadInputService
import com.example.btgamepad.IKeyListener
import com.example.btgamepad.OVERLAY_KEY_CODES
import com.example.btgamepad.MainActivity
import com.example.btgamepad.PixelDuckIcon
import com.example.btgamepad.R
import com.example.btgamepad.PressHaptics
import com.example.btgamepad.layout.*
import com.example.btgamepad.service.GamepadUserService
import com.example.btgamepad.ui.HapticScaleSlider
import com.example.btgamepad.widgets.LocalMacros
import com.example.btgamepad.widgets.RenderGamepadWidget
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import rikka.shizuku.Shizuku
import kotlin.math.roundToInt

class GamepadOverlayService : Service() {

    companion object {
        private val _isRunning = MutableStateFlow(false)
        val isRunning = _isRunning.asStateFlow()

        const val ACTION_STOP_OVERLAY = "com.example.btgamepad.ACTION_STOP_OVERLAY"
        const val NOTIFICATION_CHANNEL_ID = "gamepad_overlay_channel"
        const val NOTIFICATION_ID = 1001

        const val PREFS_NAME = "gamepad_overlay_prefs"
        const val KEY_OPACITY = "overlay_opacity"
    }

    private lateinit var windowManager: WindowManager
    private lateinit var prefs: SharedPreferences
    private lateinit var layoutRepository: LayoutRepository
    private val overlayHost = OverlayComposeHost()
    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private var virtualGamepadService: IGamepadInputService? = null
    private var isUserServiceBound = false

    private val isEditMode = mutableStateOf(false)
    private val overlayOpacity = mutableStateOf(0.70f)
    private val isShizukuConnected = mutableStateOf(false)

    private val pressHaptics by lazy { PressHaptics(this) }
    private val aggregator by lazy {
        GamepadInputAggregator(onPress = pressHaptics::tick) { state -> sendReport(state.toReport()) }.also { aggregator ->
            val player = MacroPlayer(serviceScope, { layoutRepository.document.value.macros }, aggregator::updateWidget)
            aggregator.onMacroPress = player::play
        }
    }
    private val engine by lazy { InputBindingsEngine(aggregator, serviceScope) }
    private val motion by lazy { AndroidMotionSource(this, engine::onMotion) }

    // Physical keys arrive from the Shizuku process on a binder thread
    private val keyListener = object : IKeyListener.Stub() {
        override fun onKey(code: Int, down: Boolean) {
            val key = OVERLAY_KEY_CODES.entries.firstOrNull { it.value == code }?.key ?: return
            serviceScope.launch { engine.onKey(key, down) }
        }
    }

    private data class WidgetIsland(
        val widgetId: String,
        val configState: MutableState<WidgetConfig>,
        val view: ComposeView,
        val params: WindowManager.LayoutParams
    )

    private var anchorIsland: Pair<ComposeView, WindowManager.LayoutParams>? = null
    private val widgetIslands = linkedMapOf<String, WidgetIsland>()
    private var currentLayoutId: String = ""
    // The active layout as arranged for this screen (saved positions for its shape, or auto-fitted)
    private var arrangedWidgets: List<WidgetConfig> = emptyList()
    private var isLocalDragCommit = false

    private val shizukuArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(packageName, GamepadUserService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("uinput_driver")
            .version(3)
    }

    private val shizukuConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            DebugLogManager.i("GamepadOverlayService", "Shizuku UserService connected!")
            virtualGamepadService = IGamepadInputService.Stub.asInterface(service)
            isUserServiceBound = true
            isShizukuConnected.value = true
            try {
                val ok = virtualGamepadService?.initVirtualGamepad(
                    "Xbox 360 Virtual Pad",
                    0x045E,
                    0x028E
                ) ?: false
                DebugLogManager.i("GamepadOverlayService", "initVirtualGamepad result: $ok")
            } catch (e: Exception) {
                DebugLogManager.e("GamepadOverlayService", "initVirtualGamepad failed", e)
            }
            grabBoundKeys(engine.bindings)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            DebugLogManager.w("GamepadOverlayService", "Shizuku UserService disconnected")
            virtualGamepadService = null
            isUserServiceBound = false
            isShizukuConnected.value = false
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> overlayHost.onScreenOff()
                Intent.ACTION_SCREEN_ON -> overlayHost.onScreenOn()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        DebugLogManager.i("GamepadOverlayService", "onCreate called")
        _isRunning.value = true
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        layoutRepository = LayoutRepository.getInstance(applicationContext)
        overlayOpacity.value = prefs.getFloat(KEY_OPACITY, 0.70f)

        startPlatformForeground()
        registerScreenReceiver()
        bindShizukuSubsystem()
        createAnchorIsland()

        serviceScope.launch {
            layoutRepository.document.collect { doc ->
                pressHaptics.scale = doc.hapticScale
                applyBindings(doc.activeLayout().bindings)
                if (isLocalDragCommit) {
                    isLocalDragCommit = false
                    return@collect
                }
                syncWidgetIslandsWithLayout(doc.activeLayout())
            }
        }
    }

    private fun applyBindings(bindings: InputBindings) {
        if (engine.bindings == bindings) {
            return
        }
        engine.bindings = bindings
        if (bindings.usesMotion) {
            motion.start()
        } else {
            motion.stop()
        }
        grabBoundKeys(bindings)
    }

    // Only keys bound in the layout are taken from Android; the rest keep their normal behaviour
    private fun grabBoundKeys(bindings: InputBindings) {
        val service = virtualGamepadService ?: return
        val codes = bindings.keys.mapNotNull { OVERLAY_KEY_CODES[it.key] }.toIntArray()
        try {
            if (codes.isEmpty()) {
                service.releaseKeys()
                return
            }
            service.grabKeys(codes, keyListener)
        } catch (e: Exception) {
            DebugLogManager.e("GamepadOverlayService", "Physical key grab failed", e)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_OVERLAY -> {
                DebugLogManager.i("GamepadOverlayService", "Stop overlay requested")
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        DebugLogManager.i("GamepadOverlayService", "Configuration changed, adjusting island bounds")
        syncWidgetIslandsWithLayout(layoutRepository.activeLayout())
        anchorIsland?.let { (view, params) ->
            val (screenW, screenH) = getScreenSize()
            params.x = params.x.coerceIn(-(screenW / 2), screenW / 2)
            params.y = params.y.coerceIn(0, (screenH - 60).coerceAtLeast(0))
            try {
                windowManager.updateViewLayout(view, params)
            } catch (_: Exception) {}
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        DebugLogManager.i("GamepadOverlayService", "onDestroy called")
        _isRunning.value = false
        serviceScope.cancel()
        motion.stop()
        aggregator.clearAll()

        try {
            unregisterReceiver(screenReceiver)
        } catch (_: Exception) {}

        overlayHost.destroy()

        widgetIslands.values.forEach { island ->
            try {
                windowManager.removeViewImmediate(island.view)
            } catch (_: Exception) {}
        }
        widgetIslands.clear()

        anchorIsland?.let { (view, _) ->
            try {
                windowManager.removeViewImmediate(view)
            } catch (_: Exception) {}
        }
        anchorIsland = null

        if (isUserServiceBound) {
            try {
                virtualGamepadService?.releaseKeys()
                virtualGamepadService?.releaseDevice()
                Shizuku.unbindUserService(shizukuArgs, shizukuConnection, true)
            } catch (e: Exception) {
                DebugLogManager.e("GamepadOverlayService", "Error unbinding Shizuku UserService", e)
            }
            isUserServiceBound = false
            virtualGamepadService = null
        }
    }

    private fun startPlatformForeground() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                "Gamepad Overlay Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Running virtual gamepad overlay"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }

        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openAppPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, GamepadOverlayService::class.java).apply {
            action = ACTION_STOP_OVERLAY
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification: Notification = NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setContentTitle("🎮 Quack-Troller Overlay Active")
            .setContentText("Non-root virtual gamepad running via Shizuku & uinput")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentIntent(openAppPendingIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            }
            startForeground(NOTIFICATION_ID, notification, fgsType)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun registerScreenReceiver() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        registerReceiver(screenReceiver, filter)
    }

    private fun bindShizukuSubsystem() {
        try {
            if (Shizuku.pingBinder()) {
                if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                    DebugLogManager.i("GamepadOverlayService", "Binding Shizuku UserService...")
                    Shizuku.bindUserService(shizukuArgs, shizukuConnection)
                } else {
                    DebugLogManager.w("GamepadOverlayService", "Shizuku permission not granted")
                }
            } else {
                DebugLogManager.w("GamepadOverlayService", "Shizuku binder not running")
            }
        } catch (e: Exception) {
            DebugLogManager.e("GamepadOverlayService", "Failed to bind Shizuku", e)
        }
    }

    private fun sendReport(report: ByteArray) {
        try {
            virtualGamepadService?.sendReport(report)
        } catch (e: Exception) {
            DebugLogManager.e("GamepadOverlayService", "Failed to dispatch input to uinput", e)
        }
    }

    private fun createBaseLayoutParams(widthPx: Int, heightPx: Int, gravity: Int): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            widthPx,
            heightPx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_SPLIT_TOUCH or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            this.gravity = gravity
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
    }

    private fun dpToPx(dp: Float): Int = (dp * resources.displayMetrics.density).roundToInt()

    private fun pxToDp(px: Int): Dp = (px / resources.displayMetrics.density).dp

    private fun getScreenSize(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            Pair(bounds.width(), bounds.height())
        } else {
            val dm = resources.displayMetrics
            Pair(dm.widthPixels, dm.heightPixels)
        }
    }

    // The screen below the anchor's strip, laid out like the in-app canvas (same sizes, auto-fit and screen shapes)
    private fun overlayMetrics(): CanvasMetrics {
        val (screenW, screenH) = getScreenSize()
        return CanvasMetrics(screenW.toFloat(), (screenH - dpToPx(48f)).toFloat())
    }

    private fun overlayShape(metrics: CanvasMetrics): ScreenShape = ScreenShape.of(metrics.width, metrics.height)

    private fun overlayCanvasDp(metrics: CanvasMetrics): DesignSize {
        val density = resources.displayMetrics.density
        return DesignSize(metrics.width / density, metrics.height / density)
    }

    private fun computeWidgetBoxPx(widget: WidgetConfig): Pair<Int, Int> {
        val rect = overlayMetrics().rectOf(widget)
        return Pair(rect.width.roundToInt(), rect.height.roundToInt())
    }

    private fun computeWidgetWindowBounds(widget: WidgetConfig): IntArray {
        val (screenW, screenH) = getScreenSize()
        val rect = overlayMetrics().rectOf(widget)
        val wPx = rect.width.roundToInt()
        val hPx = rect.height.roundToInt()
        val pad = dpToPx(12f)
        val winW = wPx + pad * 2
        val winH = hPx + pad * 2
        val topOffset = dpToPx(48f)
        val x = (rect.left - pad).roundToInt().coerceIn(0, (screenW - winW).coerceAtLeast(0))
        val y = (topOffset + rect.top - pad).roundToInt().coerceIn(0, (screenH - winH).coerceAtLeast(0))
        return intArrayOf(x, y, winW, winH, wPx, hPx)
    }

    private fun syncWidgetIslandsWithLayout(layout: GamepadLayout) {
        if (currentLayoutId != layout.id) {
            aggregator.clearAll()
            currentLayoutId = layout.id
        }

        arrangedWidgets = layout.widgetsFor(overlayMetrics(), resources.displayMetrics.density)
        val desiredIds = arrangedWidgets.map { it.id }.toSet()
        // Remove islands no longer in layout
        val toRemove = widgetIslands.keys.filterNot { it in desiredIds }
        for (id in toRemove) {
            widgetIslands.remove(id)?.let { island ->
                aggregator.removeWidget(id)
                try {
                    windowManager.removeViewImmediate(island.view)
                } catch (_: Exception) {}
            }
        }

        // Update existing or add new
        for (widget in arrangedWidgets) {
            val bounds = computeWidgetWindowBounds(widget)
            val existing = widgetIslands[widget.id]
            if (existing != null) {
                existing.configState.value = widget
                existing.params.x = bounds[0]
                existing.params.y = bounds[1]
                existing.params.width = bounds[2]
                existing.params.height = bounds[3]
                try {
                    windowManager.updateViewLayout(existing.view, existing.params)
                } catch (_: Exception) {}
            } else {
                addWidgetIsland(widget, bounds)
            }
        }

        // Ensure anchor stays on top
        anchorIsland?.let { (view, params) ->
            try {
                windowManager.removeViewImmediate(view)
                windowManager.addView(view, params)
            } catch (_: Exception) {}
        }
    }

    private fun addWidgetIsland(widget: WidgetConfig, bounds: IntArray) {
        val params = createBaseLayoutParams(bounds[2], bounds[3], Gravity.TOP or Gravity.START).apply {
            x = bounds[0]
            y = bounds[1]
        }
        val configState = mutableStateOf(widget)
        val view = ComposeView(this).apply {
            overlayHost.attach(this)
            setContent {
                val editMode by isEditMode
                val opacity by overlayOpacity
                val cfg by configState
                val activeState by aggregator.state.collectAsState()
                val (wPx, hPx) = computeWidgetBoxPx(cfg)
                val wDp = pxToDp(wPx)
                val hDp = pxToDp(hPx)

                IslandContainer(
                    name = cfg.effectiveLabel(),
                    isEditMode = editMode,
                    opacity = opacity,
                    onDrag = { dx, dy -> handleWidgetIslandDrag(cfg.id, dx, dy) },
                    onDragEnd = { commitIslandPosition(cfg.id) },
                    onResizeDrag = { dx, dy -> handleWidgetIslandResize(cfg.id, dx, dy) },
                    onResizeEnd = { commitIslandPosition(cfg.id) },
                    onDelete = {
                        aggregator.removeWidget(cfg.id)
                        layoutRepository.deleteWidget(currentLayoutId, cfg.id)
                    }
                ) {
                    val macros = layoutRepository.document.collectAsState().value.macros
                    CompositionLocalProvider(LocalMacros provides macros) {
                        RenderGamepadWidget(
                            config = cfg,
                            width = wDp,
                            height = hDp,
                            enabled = !editMode,
                            activeState = activeState,
                            onContribution = { contribution ->
                                aggregator.updateWidget(cfg.id, contribution)
                            }
                        )
                    }
                }
            }
        }
        val island = WidgetIsland(widget.id, configState, view, params)
        widgetIslands[widget.id] = island
        windowManager.addView(view, params)
    }

    private fun handleWidgetIslandDrag(widgetId: String, dx: Float, dy: Float) {
        val island = widgetIslands[widgetId] ?: return
        val (screenW, screenH) = getScreenSize()
        val maxX = (screenW - island.params.width).coerceAtLeast(0)
        val maxY = (screenH - island.params.height).coerceAtLeast(0)
        island.params.x = (island.params.x + dx.roundToInt()).coerceIn(0, maxX)
        island.params.y = (island.params.y + dy.roundToInt()).coerceIn(0, maxY)
        try {
            windowManager.updateViewLayout(island.view, island.params)
        } catch (_: Exception) {}
    }

    private fun handleWidgetIslandResize(widgetId: String, dx: Float, dy: Float) {
        val island = widgetIslands[widgetId] ?: return
        val refH = overlayMetrics().refH
        val cur = island.configState.value
        val dW = dx / refH
        val dH = dy / refH
        val updated = if (cur.keepsSquareAspect()) {
            val nextSide = cur.heightRatio + (dW + dH) * 0.5f
            cur.copy(widthRatio = nextSide, heightRatio = nextSide).clamped()
        } else {
            cur.copy(widthRatio = cur.widthRatio + dW, heightRatio = cur.heightRatio + dH).clamped()
        }
        island.configState.value = updated
        val bounds = computeWidgetWindowBounds(updated)
        island.params.width = bounds[2]
        island.params.height = bounds[3]
        try {
            windowManager.updateViewLayout(island.view, island.params)
        } catch (_: Exception) {}
    }

    private fun commitIslandPosition(widgetId: String) {
        val island = widgetIslands[widgetId] ?: return
        val metrics = overlayMetrics()
        val cfg = island.configState.value
        val rect = metrics.rectOf(cfg)
        val pad = dpToPx(12f)
        val topOffset = dpToPx(48f)
        val updated = metrics.place(cfg, rect.copy(left = (island.params.x + pad).toFloat(), top = (island.params.y + pad - topOffset).toFloat()))
        island.configState.value = updated
        isLocalDragCommit = true
        val edited = arrangedWidgets.map { if (it.id == updated.id) updated else it }
        layoutRepository.saveShapeEdits(currentLayoutId, overlayShape(metrics), edited, overlayCanvasDp(metrics))
    }

    private fun createAnchorIsland() {
        val anchorParams = createBaseLayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply {
            x = prefs.getInt("island_anchor_x", 0)
            y = prefs.getInt("island_anchor_y", dpToPx(8f))
        }
        val anchorView = ComposeView(this).apply {
            overlayHost.attach(this)
            setContent {
                val editMode by isEditMode
                val opacity by overlayOpacity
                val shizukuReady by isShizukuConnected
                val doc by layoutRepository.document.collectAsState()
                val activeLayout = doc.activeLayout()

                FloatingDuckAnchor(
                    isEditMode = editMode,
                    shizukuConnected = shizukuReady,
                    opacity = opacity,
                    hapticScale = doc.hapticScale,
                    activeLayoutId = activeLayout.id,
                    activeLayoutName = activeLayout.name,
                    layouts = doc.layouts,
                    onSelectLayout = { id -> layoutRepository.selectLayout(id) },
                    onToggleEditMode = {
                        isEditMode.value = !isEditMode.value
                        if (isEditMode.value) aggregator.clearAll()
                    },
                    onOpacityChange = { newOp ->
                        overlayOpacity.value = newOp
                        prefs.edit().putFloat(KEY_OPACITY, newOp).apply()
                    },
                    onHapticScaleChange = { scale ->
                        layoutRepository.setHapticScale(scale)
                    },
                    onResetPositions = {
                        aggregator.clearAll()
                        layoutRepository.resetLayoutToDefault(activeLayout.id)
                    },
                    onCloseOverlay = { stopSelf() },
                    onOpenApp = {
                        val launchIntent = Intent(this@GamepadOverlayService, MainActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                        }
                        startActivity(launchIntent)
                    },
                    onDragAnchor = { dx, dy ->
                        val (screenW, screenH) = getScreenSize()
                        anchorParams.x = (anchorParams.x + dx.roundToInt()).coerceIn(-(screenW / 2), screenW / 2)
                        anchorParams.y = (anchorParams.y + dy.roundToInt()).coerceIn(0, (screenH - 60).coerceAtLeast(0))
                        try {
                            windowManager.updateViewLayout(this, anchorParams)
                        } catch (_: Exception) {}
                        prefs.edit()
                            .putInt("island_anchor_x", anchorParams.x)
                            .putInt("island_anchor_y", anchorParams.y)
                            .apply()
                    }
                )
            }
        }
        anchorIsland = Pair(anchorView, anchorParams)
        windowManager.addView(anchorView, anchorParams)
    }
}

@Composable
fun IslandContainer(
    name: String,
    isEditMode: Boolean,
    opacity: Float,
    onDrag: (Float, Float) -> Unit,
    onDragEnd: () -> Unit,
    onResizeDrag: (Float, Float) -> Unit,
    onResizeEnd: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Box(
        modifier = modifier
            .padding(12.dp)
            .alpha(if (isEditMode) 1f else opacity)
            .then(
                if (isEditMode) {
                    Modifier
                        .border(2.dp, Color(0xFF00E5FF), RoundedCornerShape(12.dp))
                        .background(Color(0x2200E5FF), RoundedCornerShape(12.dp))
                        .pointerInput(Unit) {
                            detectDragGestures(
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    onDrag(dragAmount.x, dragAmount.y)
                                },
                                onDragEnd = onDragEnd,
                                onDragCancel = onDragEnd
                            )
                        }
                } else {
                    Modifier
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        content()
        if (isEditMode) {
            Surface(
                color = Color(0xDD00E5FF),
                shape = RoundedCornerShape(topStart = 8.dp, bottomEnd = 8.dp),
                modifier = Modifier.align(Alignment.TopStart)
            ) {
                Text(
                    text = "✥ $name",
                    color = Color.Black,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                )
            }

            // Delete widget badge
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 6.dp, y = (-6).dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFE53935))
                    .border(1.dp, Color.Black, CircleShape)
                    .clickable(onClick = onDelete),
                contentAlignment = Alignment.Center
            ) {
                Text("✕", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }

            // Resize handle
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 6.dp, y = 6.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFFFB300))
                    .border(1.dp, Color.Black, CircleShape)
                    .pointerInput(Unit) {
                        detectDragGestures(
                            onDrag = { change, dragAmount ->
                                change.consume()
                                onResizeDrag(dragAmount.x, dragAmount.y)
                            },
                            onDragEnd = onResizeEnd,
                            onDragCancel = onResizeEnd
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                Text("⤢", color = Color.Black, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
fun FloatingDuckAnchor(
    isEditMode: Boolean,
    shizukuConnected: Boolean,
    opacity: Float,
    hapticScale: Float,
    activeLayoutId: String,
    activeLayoutName: String,
    layouts: List<GamepadLayout>,
    onSelectLayout: (String) -> Unit,
    onToggleEditMode: () -> Unit,
    onOpacityChange: (Float) -> Unit,
    onHapticScaleChange: (Float) -> Unit,
    onResetPositions: () -> Unit,
    onCloseOverlay: () -> Unit,
    onOpenApp: () -> Unit,
    onDragAnchor: (Float, Float) -> Unit
) {
    var isExpanded by remember { mutableStateOf(false) }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.wrapContentSize()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xEE1E1E28))
                .border(
                    1.5.dp,
                    if (isEditMode) Color(0xFF00E5FF) else if (shizukuConnected) Color(0xFF00E676) else Color(0xFFFFB300),
                    RoundedCornerShape(24.dp)
                )
                .clickable { isExpanded = !isExpanded }
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        onDragAnchor(dragAmount.x, dragAmount.y)
                    }
                }
                .padding(horizontal = 10.dp, vertical = 5.dp)
        ) {
            PixelDuckIcon(size = 26.dp)
            Spacer(modifier = Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (shizukuConnected) Color(0xFF00E676) else Color(0xFFFF5252))
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = if (isEditMode) "EDIT" else activeLayoutName,
                color = if (isEditMode) Color(0xFF00E5FF) else Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 88.dp)
            )
        }

        AnimatedVisibility(
            visible = isExpanded,
            enter = expandVertically(),
            exit = shrinkVertically()
        ) {
            Surface(
                color = Color(0xF0181822),
                shape = RoundedCornerShape(16.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF333344)),
                modifier = Modifier
                    .padding(top = 8.dp)
                    .width(270.dp)
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Overlay Controls",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (shizukuConnected) "uinput: OK" else "uinput: WAIT",
                            color = if (shizukuConnected) Color(0xFF00E676) else Color(0xFFFF5252),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    // Quick Layout Switcher
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Layout", color = Color(0xFFB0B0C0), fontSize = 11.sp)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            layouts.take(4).forEach { layoutItem ->
                                val selected = layoutItem.id == activeLayoutId
                                Surface(
                                    color = if (selected) Color(0xFF00E5FF) else Color(0xFF2B2C3C),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.clickable { onSelectLayout(layoutItem.id) }
                                ) {
                                    Text(
                                        text = layoutItem.name,
                                        color = if (selected) Color.Black else Color.White,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }
                    }

                    Button(
                        onClick = onToggleEditMode,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isEditMode) Color(0xFF00E5FF) else Color(0xFF2E2E3E),
                            contentColor = if (isEditMode) Color.Black else Color.White
                        ),
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = if (isEditMode) "✓ Done Editing Islands" else "✏️ Move / Resize / Delete",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Opacity", color = Color(0xFFB0B0C0), fontSize = 11.sp)
                            Text("${(opacity * 100).toInt()}%", color = Color.White, fontSize = 11.sp)
                        }
                        Slider(
                            value = opacity,
                            onValueChange = onOpacityChange,
                            valueRange = 0.20f..1.0f,
                            modifier = Modifier.height(28.dp)
                        )
                    }

                    HapticScaleSlider(
                        scale = hapticScale,
                        onChange = onHapticScaleChange
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedButton(
                            onClick = onResetPositions,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(vertical = 4.dp)
                        ) {
                            Text("Reset", fontSize = 11.sp, color = Color(0xFFFFD54F))
                        }
                        OutlinedButton(
                            onClick = onOpenApp,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(vertical = 4.dp)
                        ) {
                            Text("App", fontSize = 11.sp, color = Color(0xFF00E5FF))
                        }
                        Button(
                            onClick = onCloseOverlay,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F)),
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(vertical = 4.dp)
                        ) {
                            Text("Exit", fontSize = 11.sp, color = Color.White)
                        }
                    }
                }
            }
        }
    }
}
