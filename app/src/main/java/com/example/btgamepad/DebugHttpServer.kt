package com.example.btgamepad

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors

class DebugHttpServer(
    private val port: Int = 8080,
    private val hidManager: HidGamepadManager
) {
    companion object {
        const val TAG = "DebugHttpServer"
    }

    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var isRunning = false

    fun start() {
        if (isRunning) return
        isRunning = true
        scope.launch {
            try {
                serverSocket = ServerSocket(port)
                DebugLogManager.i(TAG, "Debug HTTP Server started on port $port")
                while (isRunning && !serverSocket!!.isClosed) {
                    val clientSocket = serverSocket!!.accept()
                    executor.submit { handleClient(clientSocket) }
                }
            } catch (e: Exception) {
                if (isRunning) {
                    DebugLogManager.e(TAG, "Server socket exception", e)
                }
            }
        }
    }

    fun stop() {
        isRunning = false
        try {
            serverSocket?.close()
        } catch (_: Exception) {}
        serverSocket = null
        scope.cancel()
        executor.shutdownNow()
        DebugLogManager.i(TAG, "Debug HTTP Server stopped")
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.use { s ->
                val reader = BufferedReader(InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8))
                val output = s.getOutputStream()

                val requestLine = reader.readLine() ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return

                val method = parts[0].uppercase()
                val fullPath = parts[1]
                val path = fullPath.substringBefore("?")
                val queryString = if (fullPath.contains("?")) fullPath.substringAfter("?") else ""

                // Read headers
                val headers = mutableMapOf<String, String>()
                var contentLength = 0
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    val headerParts = line.split(":", limit = 2)
                    if (headerParts.size == 2) {
                        val key = headerParts[0].trim().lowercase()
                        val value = headerParts[1].trim()
                        headers[key] = value
                        if (key == "content-length") {
                            contentLength = value.toIntOrNull() ?: 0
                        }
                    }
                }

                // Read body if any
                val body = if (contentLength > 0) {
                    val bodyChars = CharArray(contentLength)
                    var readTotal = 0
                    while (readTotal < contentLength) {
                        val count = reader.read(bodyChars, readTotal, contentLength - readTotal)
                        if (count == -1) break
                        readTotal += count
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

    @SuppressLint("MissingPermission")
    private fun routeRequest(method: String, path: String, queryString: String, body: String): String {
        return when {
            path == "/" || path == "/help" || path == "/info" -> handleHelp()
            path == "/status" && method == "GET" -> handleStatus()
            path == "/logs" && method == "GET" -> handleLogs(queryString)
            path == "/clear_logs" && method == "POST" -> handleClearLogs()
            path == "/send_report" && method == "POST" -> handleSendReport(body)
            path == "/button" && method == "POST" -> handleButton(body)
            path == "/stick" && method == "POST" -> handleStick(body)
            path == "/connect" && method == "POST" -> handleConnect(body)
            path == "/disconnect" && method == "POST" -> handleDisconnect()
            path == "/unbond" && method == "POST" -> handleUnbond(body)
            path == "/pair" && method == "POST" -> handlePair(body)
            path == "/register" && method == "POST" -> handleRegister()
            else -> {
                JSONObject().apply {
                    put("error", "Not Found")
                    put("status", 404)
                    put("path", path)
                    put("method", method)
                }.toString()
            }
        }
    }

    private fun handleHelp(): String {
        return JSONObject().apply {
            put("service", "Quack-Troller Debug HTTP Server")
            put("version", "1.0")
            put("endpoints", JSONObject().apply {
                put("GET /status", "Fetch current connection, SDP, device, and gamepad input state")
                put("GET /logs?limit=50", "Retrieve recent in-app debug logs")
                put("POST /send_report", "Dispatch raw HID report: {buttons:0, lx:0.0, ly:0.0, rx:0.0, ry:0.0, lt:0.0, rt:0.0}")
                put("POST /button", "Trigger button press/release/tap: {button:'A'|'B'|'X'|'Y'|'LB'|'RB', pressed:true|false, tapMs:100}")
                put("POST /stick", "Set stick position: {stick:'left'|'right', x:0.5, y:-0.5}")
                put("POST /connect", "Connect to host device: {address:'XX:XX:XX:XX:XX:XX'} (optional)")
                put("POST /disconnect", "Disconnect from current host")
                put("POST /unbond", "Unpair/remove bond for device: {address:'XX:XX:XX:XX:XX:XX'}")
                put("POST /pair", "Initiate bonding with host: {address:'XX:XX:XX:XX:XX:XX'}")
                put("POST /register", "Re-register HID SDP app")
                put("POST /clear_logs", "Clear in-memory log buffer")
            })
        }.toString(2)
    }

    @SuppressLint("MissingPermission")
    private fun handleStatus(): String {
        return JSONObject().apply {
            put("connectionStatus", hidManager.connectionStatus.value)
            put("isConnected", hidManager.isConnected.value)
            put("isRegistered", hidManager.isRegistered.value)

            val connected = hidManager.connectedDevice
            put("connectedDevice", if (connected != null) {
                JSONObject().apply {
                    put("name", connected.name ?: "Unknown")
                    put("address", connected.address)
                    put("bondState", connected.bondState)
                }
            } else {
                JSONObject.NULL
            })

            val bondedArray = JSONArray()
            hidManager.adapter?.bondedDevices?.forEach { dev ->
                bondedArray.put(JSONObject().apply {
                    put("name", dev.name ?: "Unknown")
                    put("address", dev.address)
                    put("bondState", dev.bondState)
                })
            }
            put("bondedDevices", bondedArray)

            put("gamepadState", JSONObject().apply {
                put("buttons", hidManager.currentButtons)
                put("buttonsHex", "0x" + Integer.toHexString(hidManager.currentButtons))
                put("lx", hidManager.currentLx)
                put("ly", hidManager.currentLy)
                put("rx", hidManager.currentRx)
                put("ry", hidManager.currentRy)
                put("lt", hidManager.currentLt)
                put("rt", hidManager.currentRt)
            })

            put("stats", JSONObject().apply {
                put("reportsSentCount", hidManager.reportsSentCount.get())
                put("lastSendSuccess", hidManager.lastSendSuccess)
                put("lastSendTimeMs", hidManager.lastSendTimeMs)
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
            val buttons = json.optInt("buttons", hidManager.currentButtons)
            val lx = json.optDouble("lx", hidManager.currentLx.toDouble()).toFloat()
            val ly = json.optDouble("ly", hidManager.currentLy.toDouble()).toFloat()
            val rx = json.optDouble("rx", hidManager.currentRx.toDouble()).toFloat()
            val ry = json.optDouble("ry", hidManager.currentRy.toDouble()).toFloat()
            val lt = json.optDouble("lt", hidManager.currentLt.toDouble()).toFloat()
            val rt = json.optDouble("rt", hidManager.currentRt.toDouble()).toFloat()

            val success = hidManager.sendReport(buttons, lx, ly, rx, ry, lt, rt)
            JSONObject().apply {
                put("success", success)
                put("buttons", buttons)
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
                "A" -> HidGamepadManager.BTN_A
                "B" -> HidGamepadManager.BTN_B
                "C" -> HidGamepadManager.BTN_C
                "X" -> HidGamepadManager.BTN_X
                "Y" -> HidGamepadManager.BTN_Y
                "Z" -> HidGamepadManager.BTN_Z
                "LB" -> HidGamepadManager.BTN_LB
                "RB" -> HidGamepadManager.BTN_RB
                "LT" -> HidGamepadManager.BTN_LT
                "RT" -> HidGamepadManager.BTN_RT
                "SELECT" -> HidGamepadManager.BTN_SELECT
                "START" -> HidGamepadManager.BTN_START
                "MODE" -> HidGamepadManager.BTN_MODE
                "L3" -> HidGamepadManager.BTN_L3
                "R3" -> HidGamepadManager.BTN_R3
                else -> 0
            }

            if (mask == 0) {
                return JSONObject().apply {
                    put("success", false)
                    put("error", "Unknown button name: $btnName")
                }.toString()
            }

            val tapMs = json.optLong("tapMs", 0L)
            if (tapMs > 0) {
                scope.launch {
                    val pressedButtons = hidManager.currentButtons or mask
                    hidManager.sendReport(
                        pressedButtons,
                        hidManager.currentLx,
                        hidManager.currentLy,
                        hidManager.currentRx,
                        hidManager.currentRy,
                        hidManager.currentLt,
                        hidManager.currentRt
                    )
                    delay(tapMs)
                    val releasedButtons = hidManager.currentButtons and mask.inv()
                    hidManager.sendReport(
                        releasedButtons,
                        hidManager.currentLx,
                        hidManager.currentLy,
                        hidManager.currentRx,
                        hidManager.currentRy,
                        hidManager.currentLt,
                        hidManager.currentRt
                    )
                }
                return JSONObject().apply {
                    put("success", true)
                    put("button", btnName)
                    put("action", "tapped")
                    put("tapMs", tapMs)
                }.toString()
            }

            val pressed = json.optBoolean("pressed", true)
            val newButtons = if (pressed) {
                hidManager.currentButtons or mask
            } else {
                hidManager.currentButtons and mask.inv()
            }

            val success = hidManager.sendReport(
                newButtons,
                hidManager.currentLx,
                hidManager.currentLy,
                hidManager.currentRx,
                hidManager.currentRy,
                hidManager.currentLt,
                hidManager.currentRt
            )

            JSONObject().apply {
                put("success", success)
                put("button", btnName)
                put("pressed", pressed)
                put("currentButtonsHex", "0x" + Integer.toHexString(newButtons))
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

            val lx = if (stick == "left") x else hidManager.currentLx
            val ly = if (stick == "left") y else hidManager.currentLy
            val rx = if (stick == "right") x else hidManager.currentRx
            val ry = if (stick == "right") y else hidManager.currentRy

            val success = hidManager.sendReport(
                hidManager.currentButtons,
                lx,
                ly,
                rx,
                ry,
                hidManager.currentLt,
                hidManager.currentRt
            )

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

    @SuppressLint("MissingPermission")
    private fun handleConnect(body: String): String {
        return try {
            val targetAddress = if (body.isNotEmpty() && body.startsWith("{")) {
                val json = JSONObject(body)
                json.optString("address", "")
            } else ""

            val targetDevice: BluetoothDevice? = if (targetAddress.isNotEmpty()) {
                hidManager.adapter?.getRemoteDevice(targetAddress)
            } else {
                hidManager.adapter?.bondedDevices?.firstOrNull()
            }

            if (targetDevice == null) {
                return JSONObject().apply {
                    put("success", false)
                    put("error", "No target device found or bonded")
                }.toString()
            }

            val success = hidManager.connectToDevice(targetDevice)
            JSONObject().apply {
                put("success", success)
                put("targetDevice", targetDevice.name ?: targetDevice.address)
                put("targetAddress", targetDevice.address)
            }.toString()
        } catch (e: Exception) {
            JSONObject().apply {
                put("success", false)
                put("error", e.message)
            }.toString()
        }
    }

    private fun handleDisconnect(): String {
        val success = hidManager.disconnectDevice()
        return JSONObject().apply {
            put("success", success)
        }.toString()
    }

    private fun handleUnbond(body: String): String {
        return try {
            val json = JSONObject(body)
            val address = json.getString("address")
            val success = hidManager.removeBond(address)
            JSONObject().apply {
                put("success", success)
                put("address", address)
            }.toString()
        } catch (e: Exception) {
            JSONObject().apply {
                put("success", false)
                put("error", e.message)
            }.toString()
        }
    }

    private fun handlePair(body: String): String {
        return try {
            val json = JSONObject(body)
            val address = json.getString("address")
            val success = hidManager.createBond(address)
            JSONObject().apply {
                put("success", success)
                put("address", address)
            }.toString()
        } catch (e: Exception) {
            JSONObject().apply {
                put("success", false)
                put("error", e.message)
            }.toString()
        }
    }

    private fun handleRegister(): String {
        hidManager.registerSdpApp()
        return JSONObject().apply {
            put("success", true)
            put("message", "registerSdpApp requested")
        }.toString()
    }

    private fun sendJsonResponse(out: OutputStream, statusCode: Int, json: String) {
        val bytes = json.toByteArray(StandardCharsets.UTF_8)
        val header = "HTTP/1.1 $statusCode OK\r\n" +
                "Content-Type: application/json; charset=utf-8\r\n" +
                "Content-Length: ${bytes.size}\r\n" +
                "Access-Control-Allow-Origin: *\r\n" +
                "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n" +
                "Access-Control-Allow-Headers: Content-Type\r\n" +
                "Connection: close\r\n\r\n"
        out.write(header.toByteArray(StandardCharsets.UTF_8))
        out.write(bytes)
        out.flush()
    }

    private fun sendCorsPreflight(out: OutputStream) {
        val header = "HTTP/1.1 204 No Content\r\n" +
                "Access-Control-Allow-Origin: *\r\n" +
                "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n" +
                "Access-Control-Allow-Headers: Content-Type\r\n" +
                "Connection: close\r\n\r\n"
        out.write(header.toByteArray(StandardCharsets.UTF_8))
        out.flush()
    }
}
