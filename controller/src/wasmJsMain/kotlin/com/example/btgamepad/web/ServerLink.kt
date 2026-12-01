package com.example.btgamepad.web

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import kotlinx.browser.window
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import org.khronos.webgl.Int8Array
import org.khronos.webgl.set
import org.w3c.dom.WebSocket

enum class LinkStatus { CONNECTING, CONNECTED, DISCONNECTED }

/** Round trip to the desktop and the transport carrying the inputs ("WebRTC", "WebSocket" or "Bluetooth") */
data class Latency(val ms: Double?, val transport: String)

/** How the page reaches the PC: the desktop server (Wi-Fi) or Bluetooth */
interface PadLink {
    val status: MutableState<LinkStatus>
    val slotLabel: MutableState<String>
    val latency: MutableState<Latency>
    /** Something the player has to fix, shown in the header */
    val problem: MutableState<String?>
    /** Label of the button that starts connecting, when that needs a tap; null when it connects by itself */
    val connectLabel: String?
    fun connect()
    fun sendReport(report: ByteArray)
}

private const val HEARTBEAT_MS = 20
private const val LATENCY_REPORT_MS = 1000

// WebSocket to the desktop server for layouts and signaling; inputs go over a WebRTC data channel
// when it opens, the WebSocket otherwise
/** [host] is "ip:port" of the desktop server: the page's own origin, or the PC named by the published page's ?server= */
/** [manager]: only edits layouts (the desktop's "Manage layouts"): no player slot, no inputs, no WebRTC */
class ServerLink(private val host: String, private val manager: Boolean, private val onLayouts: (JsonObject?) -> Unit) : PadLink {
    override val status = mutableStateOf(LinkStatus.CONNECTING)
    override val slotLabel = mutableStateOf("")
    override val latency = mutableStateOf(Latency(null, "WebSocket"))
    override val problem = mutableStateOf<String?>(null)
    override val connectLabel: String? = null
    private var socket: WebSocket? = null
    private var lastReport: Int8Array? = null
    private var wsRttMs: Double? = null
    private val rtc = RtcLink { offer -> sendText("""{"type":"rtc_offer","data":$offer}""") }

    init {
        // Full state at 50 Hz: a lost packet is replaced 20 ms later, and steady traffic keeps the
        // phone's Wi-Fi from dozing into power save (which adds ~100 ms wake-ups)
        window.setInterval({ lastReport?.let { rtc.send(it) }; null }, HEARTBEAT_MS)
        window.setInterval({ reportLatency(); null }, LATENCY_REPORT_MS)
    }

    override fun connect() {
        status.value = LinkStatus.CONNECTING
        // The desktop server speaks plain ws://; from the HTTPS published page Chrome allows that to a
        // local IP once the user grants "local network access"
        var proto = "ws:"
        if (window.location.protocol == "https:" && host == window.location.host) {
            proto = "wss:"
        }
        var role = ""
        if (manager) {
            role = "?role=manager"
        }
        val ws = WebSocket("$proto//$host/ws$role")
        var opened = false
        ws.onopen = {
            opened = true
            problem.value = null
            status.value = LinkStatus.CONNECTED
            if (!manager) {
                rtc.start()
                lastReport?.let(::sendBytes)
            }
        }
        ws.onmessage = { event -> handleMessage(event.data.toString()) }
        ws.onclose = {
            status.value = LinkStatus.DISCONNECTED
            rtc.close()
            if (!opened && host != window.location.host) {
                problem.value = "Can't reach the PC at $host. Check the phone is on the PC's network, the PC app is on, " +
                    "and Chrome may access the local network (lock icon > Site settings > Local network access)."
            }
            window.setTimeout({ connect(); null }, 1500)
        }
        socket = ws
    }

    override fun sendReport(report: ByteArray) {
        if (manager) {
            return
        }
        val bytes = Int8Array(report.size)
        report.forEachIndexed { i, b -> bytes[i] = b }
        lastReport = bytes
        sendBytes(bytes)
    }

    private fun sendBytes(bytes: Int8Array) {
        if (rtc.send(bytes)) {
            return
        }
        val ws = socket ?: return
        if (ws.readyState != WebSocket.OPEN) {
            return
        }
        ws.send(bytes)
    }

    /** Layout messages to the PC: request_layouts, commit_layout, delete_layout */
    fun send(type: String, data: JsonElement) {
        sendText(buildJsonObject { put("type", type); put("data", data) }.toString())
    }

    private fun sendText(text: String) {
        val ws = socket ?: return
        if (ws.readyState != WebSocket.OPEN) {
            return
        }
        ws.send(text)
    }

    // Shows the player their own lag and tells the desktop, which lists every player's
    private fun reportLatency() {
        if (manager || status.value != LinkStatus.CONNECTED) {
            return
        }
        val rtcRtt = rtc.rttMs()
        var current = Latency(wsRttMs, "WebSocket")
        if (rtc.isOpen()) {
            current = Latency(rtcRtt.takeIf { it >= 0 }, "WebRTC")
        }
        if (!rtc.isOpen()) {
            sendText(buildJsonObject { put("type", "ping"); put("data", now()) }.toString())
        }
        latency.value = current
        val ms = current.ms ?: return
        sendText(buildJsonObject {
            put("type", "latency")
            put("data", buildJsonObject { put("ms", ms); put("transport", current.transport) })
        }.toString())
    }

    private fun handleMessage(text: String) {
        val msg = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return
        val type = (msg["type"] as? JsonPrimitive)?.content
        if (type == "layouts_sync") {
            // null: the PC has no layouts yet
            onLayouts(msg["data"] as? JsonObject)
            return
        }
        if (type == "rtc_answer") {
            msg["data"]?.let { rtc.onAnswer(it.toString()) }
            return
        }
        if (type == "pong") {
            val sent = (msg["data"] as? JsonPrimitive)?.doubleOrNull ?: return
            val sample = now() - sent
            val previous = wsRttMs
            wsRttMs = sample
            if (previous != null) {
                wsRttMs = previous * 0.8 + sample * 0.2
            }
            return
        }
        if (type == "client_slot") {
            val slot = (msg["slot"] as? JsonPrimitive)?.content ?: return
            slotLabel.value = "P$slot"
        }
    }
}

private fun now(): Double = js("performance.now()")
