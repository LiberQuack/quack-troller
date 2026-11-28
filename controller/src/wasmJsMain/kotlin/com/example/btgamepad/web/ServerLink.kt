package com.example.btgamepad.web

import androidx.compose.runtime.mutableStateOf
import kotlinx.browser.window
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.khronos.webgl.Int8Array
import org.khronos.webgl.set
import org.w3c.dom.WebSocket

enum class LinkStatus { CONNECTING, CONNECTED, DISCONNECTED }

// WebSocket to the desktop server: binary 16-byte reports out, layouts JSON both ways
class ServerLink(private val onLayouts: (JsonObject) -> Unit) {
    val status = mutableStateOf(LinkStatus.CONNECTING)
    val slotLabel = mutableStateOf("")
    private var socket: WebSocket? = null
    private var lastReport: ByteArray? = null

    fun connect() {
        status.value = LinkStatus.CONNECTING
        val proto = if (window.location.protocol == "https:") "wss:" else "ws:"
        val ws = WebSocket("$proto//${window.location.host}/ws")
        ws.onopen = {
            status.value = LinkStatus.CONNECTED
            lastReport?.let(::sendReport)
        }
        ws.onmessage = { event -> handleMessage(event.data.toString()) }
        ws.onclose = {
            status.value = LinkStatus.DISCONNECTED
            window.setTimeout({ connect(); null }, 1500)
        }
        socket = ws
    }

    fun sendReport(report: ByteArray) {
        lastReport = report
        val ws = socket ?: return
        if (ws.readyState != WebSocket.OPEN) {
            return
        }
        val bytes = Int8Array(report.size)
        report.forEachIndexed { i, b -> bytes[i] = b }
        ws.send(bytes)
    }

    fun sendLayouts(json: String) {
        val data = Json.parseToJsonElement(json)
        sendText(buildJsonObject { put("type", "update_layouts"); put("data", data) }.toString())
    }

    fun requestLayouts() {
        sendText(buildJsonObject { put("type", "request_layouts") }.toString())
    }

    private fun sendText(text: String) {
        val ws = socket ?: return
        if (ws.readyState != WebSocket.OPEN) {
            return
        }
        ws.send(text)
    }

    private fun handleMessage(text: String) {
        val msg = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return
        val type = (msg["type"] as? JsonPrimitive)?.content
        if (type == "layouts_sync") {
            (msg["data"] as? JsonObject)?.let(onLayouts)
            return
        }
        if (type == "client_slot") {
            val slot = (msg["slot"] as? JsonPrimitive)?.content ?: return
            slotLabel.value = "P$slot"
        }
    }
}
