package com.example.btgamepad.web

import androidx.compose.runtime.mutableStateOf
import kotlinx.browser.window
import org.khronos.webgl.Int8Array
import org.khronos.webgl.set

private const val HEARTBEAT_MS = 20

// Bluetooth mode: the page (served over HTTPS, e.g. GitHub Pages) connects to the PC's Bluetooth LE
// service with Web Bluetooth. Same frames as the WebRTC channel: [seq lo, seq hi] + 16-byte report.
class BleLink : PadLink {
    override val status = mutableStateOf(LinkStatus.DISCONNECTED)
    override val slotLabel = mutableStateOf("")
    override val latency = mutableStateOf(Latency(null, "Bluetooth"))
    override val problem = mutableStateOf<String?>(null)
    // Web Bluetooth only opens its device picker from a tap
    override val connectLabel = "Connect to PC"
    private var lastReport: Int8Array? = null

    init {
        window.setInterval({ lastReport?.let { bleSend(it) }; null }, HEARTBEAT_MS)
        window.setInterval({ updateLatency(); null }, 1000)
    }

    override fun connect() {
        if (!bleSupported()) {
            problem.value = "This browser has no Web Bluetooth. Use Chrome or Edge on Android."
            return
        }
        problem.value = null
        status.value = LinkStatus.CONNECTING
        bleConnect { state, slot -> onState(state, slot) }
    }

    private fun onState(state: String, slot: Int) {
        if (state == "connected") {
            status.value = LinkStatus.CONNECTED
            slotLabel.value = "P$slot"
            lastReport?.let { bleSend(it) }
            return
        }
        if (state == "reconnecting") {
            status.value = LinkStatus.CONNECTING
            return
        }
        status.value = LinkStatus.DISCONNECTED
        if (state.startsWith("error:")) {
            problem.value = explainBleError(state.removePrefix("error:"))
        }
    }

    override fun sendReport(report: ByteArray) {
        val bytes = Int8Array(report.size)
        report.forEachIndexed { i, b -> bytes[i] = b }
        lastReport = bytes
        bleSend(bytes)
    }

    private fun updateLatency() {
        val rtt = bleRtt()
        latency.value = Latency(rtt.takeIf { it >= 0 && status.value == LinkStatus.CONNECTED }, "Bluetooth")
    }
}

private fun explainBleError(message: String): String? {
    if (message.contains("cancel", ignoreCase = true)) {
        return null
    }
    if (message.contains("globally disabled", ignoreCase = true) || message.contains("adapter not available", ignoreCase = true)) {
        return "Turn on Bluetooth on this phone, then tap Connect again."
    }
    if (message.contains("permission", ignoreCase = true)) {
        return "Allow Chrome to use Bluetooth and Nearby devices (Android settings), then tap Connect again."
    }
    // Android refuses a second GATT link to a PC the phone is already busy with (gamepad app, audio)
    if (message.contains("GATT", ignoreCase = true)) {
        return "Couldn't connect. If this phone is also linked to the PC another way (the Quack-Troller app as a Bluetooth gamepad, or audio), disconnect that link, then tap Connect again."
    }
    return "Couldn't connect: $message. Make sure Bluetooth mode is on in the PC app, then tap Connect again."
}

private fun bleSupported(): Boolean = js("!!(navigator.bluetooth && navigator.bluetooth.requestDevice)")

private fun bleConnect(onState: (String, Int) -> Unit): Unit = js(
    """{
    const SVC = '7b1c0001-5a1e-4c2e-9c1d-717561636b00';
    const s = window.quackBle = window.quackBle || {};
    s.seq = 0; s.rtt = -1; s.open = false; s.busy = false; s.next = null; s.wantPing = false;
    // One GATT operation at a time; the newest input snapshot always goes first, pings only when idle
    s.pump = () => {
        if (!s.open || s.busy) { return; }
        if (s.next) {
            const b = s.next; s.next = null; s.busy = true;
            s.input.writeValueWithoutResponse(b).catch(() => {}).finally(() => { s.busy = false; s.pump(); });
            return;
        }
        if (!s.wantPing) { return; }
        s.wantPing = false; s.busy = true;
        const t0 = performance.now();
        s.ping.writeValueWithResponse(new Float32Array([s.rtt]).buffer)
            .then(() => { const d = performance.now() - t0; s.rtt = s.rtt < 0 ? d : s.rtt * 0.8 + d * 0.2; })
            .catch(() => {})
            .finally(() => { s.busy = false; s.pump(); });
    };
    if (!s.pinger) { s.pinger = setInterval(() => { s.wantPing = true; s.pump(); }, 1000); }
    const setup = async (device) => {
        const server = await device.gatt.connect();
        const svc = await server.getPrimaryService(SVC);
        s.input = await svc.getCharacteristic('7b1c0002-5a1e-4c2e-9c1d-717561636b00');
        s.ping = await svc.getCharacteristic('7b1c0003-5a1e-4c2e-9c1d-717561636b00');
        const slot = (await (await svc.getCharacteristic('7b1c0004-5a1e-4c2e-9c1d-717561636b00')).readValue()).getUint8(0);
        s.open = true; s.busy = false; s.rtt = -1;
        onState('connected', slot);
    };
    const reconnect = (device, tries) => {
        setup(device).catch(() => {
            if (tries <= 0) { onState('disconnected', 0); return; }
            setTimeout(() => reconnect(device, tries - 1), 1000);
        });
    };
    navigator.bluetooth.requestDevice({ filters: [{ services: [SVC] }] })
        .then((device) => {
            device.addEventListener('gattserverdisconnected', () => {
                s.open = false;
                onState('reconnecting', 0);
                reconnect(device, 5);
            });
            return setup(device);
        })
        .catch((e) => onState('error:' + (e && e.message ? e.message : e), 0));
}"""
)

private fun bleSend(report: Int8Array): Boolean = js(
    """{
    const s = window.quackBle;
    if (!s || !s.open) { return false; }
    s.seq = (s.seq + 1) & 0xffff;
    const b = new Uint8Array(2 + report.length);
    b[0] = s.seq & 255;
    b[1] = s.seq >> 8;
    b.set(new Uint8Array(report.buffer, report.byteOffset, report.length), 2);
    s.next = b;
    s.pump();
    return true;
}"""
)

private fun bleRtt(): Double = js("(window.quackBle && window.quackBle.open) ? window.quackBle.rtt : -1")
