package com.example.btgamepad.web

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.ComposeViewport
import com.example.btgamepad.layout.GamepadInputAggregator
import com.example.btgamepad.layout.LayoutRepository
import com.example.btgamepad.layout.LayoutStore
import com.example.btgamepad.layout.LayoutsDocument
import com.example.btgamepad.ui.GamepadLayoutCanvas
import com.example.btgamepad.ui.LayoutManagerDialog
import com.example.btgamepad.resources.Res
import com.example.btgamepad.resources.symbols
import com.example.btgamepad.layout.InputBindingsEngine
import com.example.btgamepad.layout.InputEnvironment
import com.example.btgamepad.layout.LocalInputEnvironment
import androidx.compose.runtime.CompositionLocalProvider
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.serialization.json.JsonObject
import kotlinx.coroutines.MainScope
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.preloadFont
import kotlin.math.roundToInt

private fun vibrateMs(ms: Int): Unit = js("{ if (navigator.vibrate) { navigator.vibrate(ms); } }")

private fun toggleFullscreen(): Unit =
    js("{ if (document.fullscreenElement) { document.exitFullscreen(); } else { document.documentElement.requestFullscreen(); } }")

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    lateinit var repository: LayoutRepository
    val (link, store) = createLink { data -> repository.replaceDocument(LayoutsDocument.fromJson(data)) }
    repository = LayoutRepository(store)
    val aggregator = GamepadInputAggregator(onPress = {
        val scale = repository.document.value.hapticScale
        if (scale > 0f) {
            vibrateMs((10f * scale).roundToInt().coerceAtLeast(1))
        }
    }) { state -> link.sendReport(state.toReport()) }
    val engine = InputBindingsEngine(aggregator, MainScope())
    val motionUnavailable = webMotionUnavailableReason()
    if (motionUnavailable == null) {
        listenWebMotion(engine::onMotion)
    }
    // Repeats of a held key only need to know whether to suppress the browser's default action
    listenWebKeys { key, down, repeat -> if (repeat) engine.isBound(key) else engine.onKey(key, down) }
    val environment = InputEnvironment(
        engine = engine,
        motionUnavailableReason = motionUnavailable,
        keysNote = "Keyboard keys work while this page has focus. Browsers can't read the phone's volume keys."
    )
    if (link.connectLabel == null) {
        link.connect()
    }

    ComposeViewport(document.body!!) {
        WithSymbolFont {
            CompositionLocalProvider(LocalInputEnvironment provides environment) {
                WebGamepadApp(repository, aggregator, link)
            }
        }
    }
}

// From the desktop server (http) the page talks to it directly and layouts live there. Served over HTTPS
// (GitHub Pages) it's Bluetooth mode: Web Bluetooth needs a secure page, and layouts stay in this browser.
private fun createLink(onLayouts: (JsonObject) -> Unit): Pair<PadLink, LayoutStore> {
    if (window.location.protocol == "https:") {
        val store = object : LayoutStore {
            override fun load(): String? = window.localStorage.getItem(LAYOUTS_KEY)
            override fun save(json: String) = window.localStorage.setItem(LAYOUTS_KEY, json)
        }
        return BleLink() to store
    }
    val link = ServerLink(onLayouts)
    val store = object : LayoutStore {
        override fun load(): String? = null
        override fun save(json: String) = link.sendLayouts(json)
    }
    return link to store
}

private const val LAYOUTS_KEY = "quack-troller-layouts"

// The browser build has no font with the arrow/check symbols the widgets use; register a bundled one as fallback
@OptIn(ExperimentalResourceApi::class)
@Composable
private fun WithSymbolFont(content: @Composable () -> Unit) {
    val resolver = LocalFontFamilyResolver.current
    val symbols by preloadFont(Res.font.symbols)
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(symbols) {
        val font = symbols ?: return@LaunchedEffect
        resolver.preload(FontFamily(font))
        ready = true
    }
    if (ready) {
        content()
    }
}

@Composable
private fun WebGamepadApp(repository: LayoutRepository, aggregator: GamepadInputAggregator, link: PadLink) {
    val doc by repository.document.collectAsState()
    val engine = LocalInputEnvironment.current?.engine
    LaunchedEffect(doc.activeLayout().bindings) { engine?.bindings = doc.activeLayout().bindings }
    val status by link.status
    val slot by link.slotLabel
    val latency by link.latency
    val problem by link.problem
    var isEditMode by remember { mutableStateOf(false) }
    var showLayouts by remember { mutableStateOf(false) }
    var showLatencyHelp by remember { mutableStateOf(false) }

    if (showLayouts) {
        LayoutManagerDialog(
            repository = repository,
            onDismiss = { showLayouts = false },
            onEnterEditMode = { isEditMode = true }
        )
    }

    Column(Modifier.fillMaxSize().background(Color(0xFF16161D)).padding(horizontal = 12.dp, vertical = 6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().height(36.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val (dotColor, statusText) = when (status) {
                LinkStatus.CONNECTED -> Color(0xFF00E676) to "Connected $slot"
                LinkStatus.CONNECTING -> Color(0xFF2979FF) to "Connecting..."
                LinkStatus.DISCONNECTED -> Color(0xFF757588) to "Disconnected"
            }
            Box(Modifier.size(8.dp).clip(CircleShape).background(dotColor))
            Text(statusText, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            if (status == LinkStatus.CONNECTED) {
                LatencyChip(latency) { showLatencyHelp = true }
            }
            val connectLabel = link.connectLabel
            if (connectLabel != null && status == LinkStatus.DISCONNECTED) {
                HeaderButton(connectLabel, highlighted = true) { link.connect() }
            }
            problem?.let { Text(it, color = Color(0xFFFF5252), fontSize = 12.sp, maxLines = 2) }
            Box(Modifier.weight(1f))
            HeaderButton("Layout: ${doc.activeLayout().name}") { showLayouts = true }
            HeaderButton("Fullscreen") { toggleFullscreen() }
        }

        if (showLatencyHelp) {
            LatencyHelp(latency) { showLatencyHelp = false }
            return@Column
        }

        GamepadLayoutCanvas(
            layout = doc.activeLayout(),
            isEditMode = isEditMode,
            aggregator = aggregator,
            repository = repository,
            onExitEditMode = { isEditMode = false },
            onOpenLayoutManager = { showLayouts = true },
            modifier = Modifier.fillMaxWidth().weight(1f)
        )
    }
}

private fun latencyColor(ms: Double?): Color {
    if (ms == null) {
        return Color(0xFF757588)
    }
    if (ms < 30) {
        return Color(0xFF00E676)
    }
    if (ms < 60) {
        return Color(0xFFFFD54F)
    }
    return Color(0xFFFF5252)
}

@Composable
private fun LatencyChip(latency: Latency, onClick: () -> Unit) {
    val color = latencyColor(latency.ms)
    val ms = latency.ms?.let { "${it.roundToInt()} ms" } ?: "– ms"
    Box(
        modifier = Modifier
            .height(24.dp)
            .clip(RoundedCornerShape(12.dp))
            .border(1.dp, color, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text("$ms · ${latency.transport}", color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

// Players can't see the desktop app, so the page itself explains what the number means and what helps
@Composable
private fun LatencyHelp(latency: Latency, onClose: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("Input delay", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Text(
            "Round trip between this phone and the PC. Under 30 ms feels instant, 30-60 ms is playable, above 60 ms you'll notice lag.",
            color = Color.White, fontSize = 13.sp
        )
        Text("If it's high:", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        for (tip in listOf(
            "Move closer to the PC (or the router, on a home network).",
            "Bluetooth headsets or controllers on the PC slow down its 2.4 GHz hotspot: ask the host to disconnect them.",
            "If the PC runs a hotspot while it stays on 5 GHz Wi-Fi, lag is high: the desktop app can switch it to a 2.4 GHz network.",
            "Pause big downloads or video on this phone while playing."
        )) {
            Text("• $tip", color = Color(0xFFCCCCDD), fontSize = 13.sp)
        }
        if (latency.transport == "WebSocket") {
            Text(
                "This browser is using the slower WebSocket link (no WebRTC). Chrome on Android gets the fast link.",
                color = Color(0xFFFFD54F), fontSize = 13.sp
            )
        }
        HeaderButton("Close", onClick = onClose)
    }
}

@Composable
private fun HeaderButton(label: String, highlighted: Boolean = false, onClick: () -> Unit) {
    var background = Color(0xFF242535)
    var border = Color(0xFF3E4058)
    var textColor = Color.White
    if (highlighted) {
        background = Color(0xFF00E5FF)
        border = Color(0xFF00E5FF)
        textColor = Color.Black
    }
    Box(
        modifier = Modifier
            .height(32.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(background)
            .border(1.dp, border, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = textColor, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}
