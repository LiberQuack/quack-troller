package com.example.btgamepad

import com.example.btgamepad.overlay.GamepadOverlayService

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

class DebugHttpServer(
    private val port: Int = 8080,
    private val bleServer: BleGamepadServer
) {
    private var serverSocket: ServerSocket? = null
    private val isRunning = AtomicBoolean(false)
    private val scope = CoroutineScope(Dispatchers.IO)

    companion object {
        const val TAG = "DebugHttpServer"
    }

    fun start() {
        if (isRunning.get()) return
        isRunning.set(true)
        scope.launch {
            try {
                serverSocket = ServerSocket(port).apply {
                    reuseAddress = true
                }
                DebugLogManager.i(TAG, "Debug HTTP Server listening on port $port")
                while (isRunning.get()) {
                    try {
                        val client = serverSocket?.accept() ?: break
                        scope.launch { handleClient(client) }
                    } catch (e: Exception) {
                        if (!isRunning.get()) break
                        DebugLogManager.e(TAG, "Error accepting client", e)
                    }
                }
            } catch (e: Exception) {
                DebugLogManager.e(TAG, "Could not start HTTP server on port $port", e)
            }
        }
    }

    fun stop() {
        isRunning.set(false)
        try {
            serverSocket?.close()
        } catch (_: Exception) {}
        serverSocket = null
        DebugLogManager.i(TAG, "Debug HTTP Server stopped")
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.use { s ->
                val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                val output = s.getOutputStream()

                val requestLine = reader.readLine() ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return

                val method = parts[0].uppercase()
                val fullPath = parts[1]
                val path = fullPath.substringBefore("?")
                val queryString = fullPath.substringAfter("?", "")

                var contentLength = 0
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    if (line.lowercase().startsWith("content-length:")) {
                        contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                    }
                }

                val body = if (contentLength > 0) {
                    val bodyChars = CharArray(contentLength)
                    var readTotal = 0
                    while (readTotal < contentLength) {
                        val r = reader.read(bodyChars, readTotal, contentLength - readTotal)
                        if (r == -1) break
                        readTotal += r
                    }
                    String(bodyChars, 0, readTotal)
                } else {
                    ""
                }

                if (method == "OPTIONS") {
                    sendCorsPreflight(output)
                    return
                }

                val responseJson = routeRequest(method, path, queryString, body)
                sendJsonResponse(output, 200, responseJson)
            }
        } catch (e: Exception) {
            DebugLogManager.e(TAG, "Error handling client request", e)
        }
    }

    private fun routeRequest(method: String, path: String, queryString: String, body: String): String {
        return when {
            path == "/help" || path == "/" -> handleHelp()
            path == "/status" && method == "GET" -> handleStatus()
            path == "/logs" && method == "GET" -> handleLogs(queryString)
            path == "/clear_logs" && method == "POST" -> handleClearLogs()
            path == "/send_report" && method == "POST" -> handleSendReport(body)
            path == "/button" && method == "POST" -> handleButton(body)
            path == "/stick" && method == "POST" -> handleStick(body)
            path == "/connect" && method == "POST" -> handleConnect(body)
            path == "/disconnect" && method == "POST" -> handleDisconnect()
            path == "/guide_button" && method == "POST" -> handleGuideButton(body)
            path == "/clear_bonds" && method == "POST" -> handleClearBonds()
            path == "/scan" && method == "POST" -> handleScan(body)
            path == "/discovered" && method == "GET" -> handleDiscovered()
            path == "/advertise" && method == "POST" -> handleAdvertise(body)
            path == "/refresh_sdp" && method == "POST" -> handleRefreshSdp()
            else -> {
                JSONObject().apply {
                    put("error", "Not Found")
                    put("path", path)
                    put("method", method)
                }.toString()
            }
        }
    }

    private fun handleHelp(): String {
        return JSONObject().apply {
            put("service", "Quack-Troller BLE HOGP Debug HTTP Server")
            put("version", "2.0")
            put("endpoints", JSONObject().apply {
                put("GET /status", "Fetch current BLE connection, advertising, device, and gamepad input state")
                put("GET /discovered", "Fetch list of nearby discovered Bluetooth devices")
                put("POST /scan", "Start/stop Bluetooth inquiry scan: {action:'start'|'stop'}")
                put("POST /advertise", "Start/stop BLE HOGP advertising: {action:'start'|'stop'}")
                put("GET /logs?limit=50", "Retrieve recent in-app debug logs")
                put("POST /send_report", "Dispatch raw HID report: {buttons:0, lx:0.0, ly:0.0, rx:0.0, ry:0.0, lt:0.0, rt:0.0}")
                put("POST /button", "Trigger button press/release/tap: {button:'A'|'B'|'X'|'Y'|'LB'|'RB'|'LT'|'RT'|'SELECT'|'START'|'MODE', pressed:true|false, tapMs:100}")
                put("POST /stick", "Set stick position: {stick:'left'|'right', x:0.5, y:-0.5}")
                put("POST /disconnect", "Disconnect from current BLE host")
                put("POST /clear_logs", "Clear in-memory log buffer")
            })
        }.toString(2)
    }

    @SuppressLint("MissingPermission")
    private fun handleRefreshSdp(): String {
        val dev = bleServer.getBondedDevices().firstOrNull() ?: bleServer.connectedDevice
        val res = if (dev != null) {
            val r = dev.fetchUuidsWithSdp()
            bleServer.disconnectAudioProfiles(dev)
            "fetchUuidsWithSdp: $r, disconnectAudioProfiles called"
        } else "no device"
        return org.json.JSONObject().apply { put("result", res) }.toString()
    }

    @SuppressLint("MissingPermission")
    private fun handleStatus(): String {
        return JSONObject().apply {
            put("connectionStatus", bleServer.connectionStatus.value)
            put("controllerState", bleServer.controllerState.value.name)
            put("isConnected", bleServer.isConnected.value)
            put("isAdvertising", bleServer.isAdvertising.value)
            put("isScanning", bleServer.isScanning.value)
            put("adapterName", bleServer.adapter?.name ?: "Unknown")

            val dev = bleServer.connectedDevice
            if (dev != null) {
                put("connectedDevice", JSONObject().apply {
                    put("name", dev.name ?: "Unknown")
                    put("address", dev.address)
                    put("bondState", dev.bondState)
                })
            } else {
                put("connectedDevice", JSONObject.NULL)
            }

            val bondedArray = JSONArray()
            bleServer.getBondedDevices().forEach { bDev ->
                bondedArray.put(JSONObject().apply {
                    put("name", bDev.name ?: "Unknown")
                    put("address", bDev.address)
                    put("bondState", bDev.bondState)
                })
            }
            put("bondedDevices", bondedArray)

            put("gamepadState", JSONObject().apply {
                put("buttons", bleServer.currentButtons)
                put("buttonsHex", "0x" + Integer.toHexString(bleServer.currentButtons))
                put("lx", bleServer.currentLx)
                put("ly", bleServer.currentLy)
                put("rx", bleServer.currentRx)
                put("ry", bleServer.currentRy)
                put("lt", bleServer.currentLt)
                put("rt", bleServer.currentRt)
            })

            put("stats", JSONObject().apply {
                put("reportsSentCount", bleServer.reportsSentCount.get())
                put("lastSendSuccess", bleServer.lastSendSuccess)
                put("lastSendTimeMs", bleServer.lastSendTimeMs)
            })
        }.toString(2)
    }

    private fun handleLogs(queryString: String): String {
        var limit = 100
        queryString.split("&").forEach { pair ->
            val kv = pair.split("=")
            if (kv.size == 2 && kv[0] == "limit") {
                limit = kv[1].toIntOrNull() ?: 100
            }
        }

        val entries = DebugLogManager.getLogs(limit)
        val array = JSONArray()
        entries.forEach { entry ->
            array.put(JSONObject().apply {
                put("timestamp", entry.timestamp)
                put("timeMs", entry.timeMs)
                put("level", entry.level)
                put("tag", entry.tag)
                put("message", entry.message)
            })
        }

        return JSONObject().apply {
            put("count", entries.size)
            put("logs", array)
        }.toString(2)
    }

    private fun handleClearLogs(): String {
        DebugLogManager.clear()
        return JSONObject().apply {
            put("success", true)
            put("message", "Logs cleared")
        }.toString()
    }

    private fun handleSendReport(body: String): String {
        return try {
            val json = JSONObject(body)
            val buttons = json.optInt("buttons", bleServer.currentButtons)
            val lx = json.optDouble("lx", bleServer.currentLx.toDouble()).toFloat()
            val ly = json.optDouble("ly", bleServer.currentLy.toDouble()).toFloat()
            val rx = json.optDouble("rx", bleServer.currentRx.toDouble()).toFloat()
            val ry = json.optDouble("ry", bleServer.currentRy.toDouble()).toFloat()
            val lt = json.optDouble("lt", bleServer.currentLt.toDouble()).toFloat()
            val rt = json.optDouble("rt", bleServer.currentRt.toDouble()).toFloat()
            val tapMs = json.optLong("tapMs", 0L)
            val dpadHat = json.optInt("dpadHat", 0).toByte()

            val overlay = GamepadOverlayService.instance

            if (tapMs > 0) {
                scope.launch {
                    val lxI = (lx * 32767).toInt()
                    val lyI = (ly * 32767).toInt()
                    val rxI = (rx * 32767).toInt()
                    val ryI = (ry * 32767).toInt()
                    val ltI = (lt * 1023).toInt()
                    val rtI = (rt * 1023).toInt()
                    overlay?.injectReport(buttons, lxI, lyI, rxI, ryI, ltI, rtI)
                    bleServer.sendReport(buttons, lx, ly, rx, ry, lt, rt, dpadHat)
                    delay(tapMs)
                    overlay?.injectReport(0, 0, 0, 0, 0, 0, 0)
                    bleServer.sendReport(0, 0f, 0f, 0f, 0f, 0f, 0f, 0)
                }
                return JSONObject().apply {
                    put("success", true)
                    put("action", "tap")
                    put("buttonsHex", "0x" + Integer.toHexString(buttons))
                    put("tapMs", tapMs)
                    put("uinputActive", overlay != null)
                }.toString()
            }

            var uinputDispatched = false
            if (overlay != null) {
                val lxI = (lx * 32767).toInt()
                val lyI = (ly * 32767).toInt()
                val rxI = (rx * 32767).toInt()
                val ryI = (ry * 32767).toInt()
                val ltI = (lt * 1023).toInt()
                val rtI = (rt * 1023).toInt()
                overlay.injectReport(buttons, lxI, lyI, rxI, ryI, ltI, rtI)
                uinputDispatched = true
            }

            val bleSuccess = bleServer.sendReport(buttons, lx, ly, rx, ry, lt, rt, dpadHat)
            JSONObject().apply {
                put("success", uinputDispatched || bleSuccess)
                put("uinputDispatched", uinputDispatched)
                put("bleSuccess", bleSuccess)
                put("buttonsHex", "0x" + Integer.toHexString(buttons))
                put("lx", lx)
                put("ly", ly)
                put("rx", rx)
                put("ry", ry)
                put("lt", lt)
                put("rt", rt)
            }.toString()
        } catch (e: Exception) {
            JSONObject().apply {
                put("success", false)
                put("error", e.message)
            }.toString()
        }
    }

    private fun handleButton(body: String): String {
        return try {
            val json = JSONObject(body)
            val btnName = json.getString("button").uppercase()
            val mask = when (btnName) {
                "A", "SOUTH", "BTN_A" -> BleGamepadServer.BTN_A
                "B", "EAST", "BTN_B" -> BleGamepadServer.BTN_B
                "X", "NORTH", "BTN_X" -> BleGamepadServer.BTN_X
                "Y", "WEST", "BTN_Y" -> BleGamepadServer.BTN_Y
                "LB", "L1", "LEFT_BUMPER" -> BleGamepadServer.BTN_LB
                "RB", "R1", "RIGHT_BUMPER" -> BleGamepadServer.BTN_RB
                "VIEW", "BACK", "SELECT", "BTN_VIEW" -> BleGamepadServer.BTN_VIEW
                "MENU", "START", "BTN_MENU" -> BleGamepadServer.BTN_MENU
                "GUIDE", "MODE", "HOME", "XBOX" -> BleGamepadServer.BTN_GUIDE
                "LSB", "L3", "THUMBL" -> BleGamepadServer.BTN_LSB
                "RSB", "R3", "THUMBR" -> BleGamepadServer.BTN_RSB
                "DPAD_UP", "UP" -> BleGamepadServer.BTN_DPAD_UP
                "DPAD_DOWN", "DOWN" -> BleGamepadServer.BTN_DPAD_DOWN
                "DPAD_LEFT", "LEFT" -> BleGamepadServer.BTN_DPAD_LEFT
                "DPAD_RIGHT", "RIGHT" -> BleGamepadServer.BTN_DPAD_RIGHT
                "SHARE" -> BleGamepadServer.BTN_SHARE
                "LT", "L2", "RT", "R2" -> 0
                else -> 0
            }

            val tapMs = json.optLong("tapMs", 0L)
            val pressed = json.optBoolean("pressed", true)

            val overlay = GamepadOverlayService.instance

            if (tapMs > 0) {
                scope.launch {
                    val pressedButtons = bleServer.currentButtons or mask
                    val lt = if (btnName == "LT" || btnName == "L2") 1.0f else bleServer.currentLt
                    val rt = if (btnName == "RT" || btnName == "R2") 1.0f else bleServer.currentRt
                    overlay?.injectReport(pressedButtons)
                    bleServer.sendReport(
                        pressedButtons,
                        bleServer.currentLx,
                        bleServer.currentLy,
                        bleServer.currentRx,
                        bleServer.currentRy,
                        lt,
                        rt
                    )
                    delay(tapMs)
                    val releasedButtons = bleServer.currentButtons and mask.inv()
                    val ltRel = if (btnName == "LT" || btnName == "L2") 0.0f else bleServer.currentLt
                    val rtRel = if (btnName == "RT" || btnName == "R2") 0.0f else bleServer.currentRt
                    overlay?.injectReport(releasedButtons)
                    bleServer.sendReport(
                        releasedButtons,
                        bleServer.currentLx,
                        bleServer.currentLy,
                        bleServer.currentRx,
                        bleServer.currentRy,
                        ltRel,
                        rtRel
                    )
                }
                return JSONObject().apply {
                    put("success", true)
                    put("action", "tap")
                    put("button", btnName)
                    put("tapMs", tapMs)
                    put("uinputActive", overlay != null)
                }.toString()
            }

            val newButtons = if (pressed) {
                bleServer.currentButtons or mask
            } else {
                bleServer.currentButtons and mask.inv()
            }
            val lt = if (btnName == "LT" || btnName == "L2") (if (pressed) 1.0f else 0.0f) else bleServer.currentLt
            val rt = if (btnName == "RT" || btnName == "R2") (if (pressed) 1.0f else 0.0f) else bleServer.currentRt

            var uinputDispatched = false
            if (overlay != null) {
                overlay.injectReport(newButtons)
                uinputDispatched = true
            }

            val bleSuccess = bleServer.sendReport(
                newButtons,
                bleServer.currentLx,
                bleServer.currentLy,
                bleServer.currentRx,
                bleServer.currentRy,
                lt,
                rt
            )

            JSONObject().apply {
                put("success", uinputDispatched || bleSuccess)
                put("uinputDispatched", uinputDispatched)
                put("bleSuccess", bleSuccess)
                put("button", btnName)
                put("pressed", pressed)
                put("buttonsHex", "0x" + Integer.toHexString(newButtons))
            }.toString()
        } catch (e: Exception) {
            JSONObject().apply {
                put("success", false)
                put("error", e.message)
            }.toString()
        }
    }

    private fun handleStick(body: String): String {
        return try {
            val json = JSONObject(body)
            val stick = json.optString("stick", "left").lowercase()
            val x = json.getDouble("x").toFloat()
            val y = json.getDouble("y").toFloat()

            val success = if (stick == "right") {
                bleServer.sendReport(
                    bleServer.currentButtons,
                    bleServer.currentLx,
                    bleServer.currentLy,
                    x,
                    y,
                    bleServer.currentLt,
                    bleServer.currentRt
                )
            } else {
                bleServer.sendReport(
                    bleServer.currentButtons,
                    x,
                    y,
                    bleServer.currentRx,
                    bleServer.currentRy,
                    bleServer.currentLt,
                    bleServer.currentRt
                )
            }

            JSONObject().apply {
                put("success", success)
                put("stick", stick)
                put("x", x)
                put("y", y)
            }.toString()
        } catch (e: Exception) {
            JSONObject().apply {
                put("success", false)
                put("error", e.message)
            }.toString()
        }
    }


    private fun handleGuideButton(body: String): String {
        val json = if (body.isNotEmpty()) JSONObject(body) else JSONObject()
        val action = json.optString("action", "short_press")
        if (action == "long_press" || action == "sync") {
            bleServer.onGuideLongPress()
            return JSONObject().apply {
                put("action", "long_press")
                put("status", "sync_pairing_mode")
                put("controllerState", bleServer.controllerState.value.name)
            }.toString()
        } else {
            bleServer.onGuideShortPress()
            return JSONObject().apply {
                put("action", "short_press")
                put("status", "reconnect_mode")
                put("controllerState", bleServer.controllerState.value.name)
            }.toString()
        }
    }

    private fun handleClearBonds(): String {
        bleServer.clearBondedDevices()
        return JSONObject().apply {
            put("success", true)
            put("message", "Cleared all bonded devices via reflection")
        }.toString()
    }

    @SuppressLint("MissingPermission")
    private fun handleConnect(body: String): String {
        val targetAddr = try {
            JSONObject(body).optString("address", "").trim()
        } catch (_: Exception) { "" }

        val targetDev = if (targetAddr.isNotEmpty()) {
            bleServer.adapter?.getRemoteDevice(targetAddr)
        } else {
            bleServer.getBondedDevices().firstOrNull()
        }

        if (targetDev == null) {
            return JSONObject().apply {
                put("success", false)
                put("error", "No device found for address: $targetAddr")
            }.toString()
        }

        val success = bleServer.connectToDevice(targetDev)
        return JSONObject().apply {
            put("success", success)
            put("device", JSONObject().apply {
                put("name", targetDev.name ?: "Unknown")
                put("address", targetDev.address)
            })
        }.toString()
    }

    private fun handleDisconnect(): String {
        bleServer.disconnectDevice()
        return JSONObject().apply {
            put("success", true)
            put("message", "BLE disconnection requested")
        }.toString()
    }

    private fun handleScan(body: String): String {
        return try {
            val json = if (body.isNotEmpty() && body.startsWith("{")) JSONObject(body) else JSONObject()
            val action = json.optString("action", "start").lowercase()
            if (action == "stop") {
                bleServer.stopDiscovery()
            } else {
                bleServer.startDiscovery()
            }
            JSONObject().apply {
                put("success", true)
                put("isScanning", bleServer.isScanning.value)
            }.toString()
        } catch (e: Exception) {
            JSONObject().apply {
                put("success", false)
                put("error", e.message)
            }.toString()
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleDiscovered(): String {
        val list = bleServer.discoveredDevices.value
        val array = JSONArray()
        list.forEach { dev ->
            array.put(JSONObject().apply {
                put("name", dev.name ?: "Unknown")
                put("address", dev.address)
                put("bondState", dev.bondState)
            })
        }
        return JSONObject().apply {
            put("count", list.size)
            put("isScanning", bleServer.isScanning.value)
            put("devices", array)
        }.toString(2)
    }

    private fun handleAdvertise(body: String): String {
        return try {
            val json = if (body.isNotEmpty() && body.startsWith("{")) JSONObject(body) else JSONObject()
            val action = json.optString("action", "start").lowercase()
            if (action == "stop") {
                bleServer.stopAdvertising()
            } else {
                bleServer.startAdvertising()
            }
            JSONObject().apply {
                put("success", true)
                put("isAdvertising", bleServer.isAdvertising.value)
            }.toString()
        } catch (e: Exception) {
            JSONObject().apply {
                put("success", false)
                put("error", e.message)
            }.toString()
        }
    }

    private fun sendJsonResponse(output: OutputStream, statusCode: Int, json: String) {
        val bytes = json.toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 $statusCode OK\r\n" +
                "Content-Type: application/json; charset=utf-8\r\n" +
                "Content-Length: ${bytes.size}\r\n" +
                "Access-Control-Allow-Origin: *\r\n" +
                "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n" +
                "Access-Control-Allow-Headers: Content-Type\r\n" +
                "Connection: close\r\n\r\n"
        output.write(header.toByteArray(Charsets.UTF_8))
        output.write(bytes)
        output.flush()
    }

    private fun sendCorsPreflight(output: OutputStream) {
        val header = "HTTP/1.1 204 No Content\r\n" +
                "Access-Control-Allow-Origin: *\r\n" +
                "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n" +
                "Access-Control-Allow-Headers: Content-Type\r\n" +
                "Access-Control-Max-Age: 86400\r\n" +
                "Connection: close\r\n\r\n"
        output.write(header.toByteArray(Charsets.UTF_8))
        output.flush()
    }
}
