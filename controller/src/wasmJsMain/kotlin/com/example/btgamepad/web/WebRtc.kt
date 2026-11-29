package com.example.btgamepad.web

import org.khronos.webgl.Int8Array

// Unordered, no-retransmit data channel to the desktop server: on a lossy link a dropped packet is
// replaced by the next full-state snapshot instead of stalling every later one like TCP does.
// Signaling (offer/answer) travels over the existing WebSocket.
class RtcLink(private val sendOffer: (String) -> Unit) {
    fun start() = rtcStart(sendOffer)

    fun onAnswer(json: String) = rtcAnswer(json)

    /** Sends a 16-byte report; false when the channel isn't open (caller falls back to the WebSocket) */
    fun send(report: Int8Array): Boolean = rtcSend(report)

    fun isOpen(): Boolean = rtcIsOpen()

    /** Smoothed round trip in ms, or a negative value before the first measurement */
    fun rttMs(): Double = rtcRtt()

    fun close() = rtcClose()
}

private fun rtcStart(onOffer: (String) -> Unit): Unit = js(
    """{
    const s = window.quackRtc = window.quackRtc || {};
    if (s.pc) { s.pc.close(); }
    if (s.ping) { clearInterval(s.ping); }
    s.seq = 0; s.rtt = -1; s.open = false;
    if (typeof RTCPeerConnection === 'undefined') { return; }
    const pc = new RTCPeerConnection({ iceServers: [] });
    const dc = pc.createDataChannel('joy', { ordered: false, maxRetransmits: 0 });
    dc.binaryType = 'arraybuffer';
    dc.onopen = () => { s.open = true; };
    dc.onclose = () => { s.open = false; s.rtt = -1; };
    dc.onmessage = (e) => {
        if (e.data.byteLength !== 9) { return; }
        const v = new DataView(e.data);
        if (v.getUint8(0) !== 255) { return; }
        const sample = performance.now() - v.getFloat64(1);
        s.rtt = s.rtt < 0 ? sample : s.rtt * 0.8 + sample * 0.2;
    };
    s.pc = pc; s.dc = dc;
    s.ping = setInterval(() => {
        if (!s.open) { return; }
        const b = new ArrayBuffer(9);
        const v = new DataView(b);
        v.setUint8(0, 255);
        v.setFloat64(1, performance.now());
        dc.send(b);
    }, 250);
    pc.createOffer()
        .then((o) => pc.setLocalDescription(o))
        .then(() => onOffer(JSON.stringify(pc.localDescription)));
}"""
)

private fun rtcAnswer(json: String): Unit = js(
    "{ const s = window.quackRtc; if (s && s.pc) { s.pc.setRemoteDescription(JSON.parse(json)); } }"
)

// Frame: [seq lo, seq hi] + report, so the server can drop a late older snapshot. Skips sending while
// the channel is backed up: queuing stale snapshots only adds lag.
private fun rtcSend(report: Int8Array): Boolean = js(
    """{
    const s = window.quackRtc;
    if (!s || !s.open) { return false; }
    if (s.dc.bufferedAmount > 512) { return true; }
    s.seq = (s.seq + 1) & 0xffff;
    const b = new Uint8Array(2 + report.length);
    b[0] = s.seq & 255;
    b[1] = s.seq >> 8;
    b.set(new Uint8Array(report.buffer, report.byteOffset, report.length), 2);
    try { s.dc.send(b); } catch (e) { return false; }
    return true;
}"""
)

private fun rtcIsOpen(): Boolean = js("!!(window.quackRtc && window.quackRtc.open)")

private fun rtcRtt(): Double = js("(window.quackRtc && window.quackRtc.open) ? window.quackRtc.rtt : -1")

private fun rtcClose(): Unit = js(
    "{ const s = window.quackRtc; if (s) { if (s.ping) { clearInterval(s.ping); } if (s.pc) { s.pc.close(); } s.pc = null; s.open = false; } }"
)
