package com.example.btgamepad.web

import com.example.btgamepad.layout.MotionSample
import com.example.btgamepad.layout.Vec3

// Browsers only deliver motion sensors to secure (https) pages
fun webMotionUnavailableReason(): String? {
    if (!isSecureContext()) {
        return "Needs the HTTPS page (motion sensors are blocked on http://)"
    }
    if (!hasDeviceMotion()) {
        return "This browser has no motion sensors"
    }
    return null
}

private fun isSecureContext(): Boolean = js("window.isSecureContext === true")

private fun hasDeviceMotion(): Boolean = js("typeof DeviceMotionEvent !== 'undefined'")

fun listenWebMotion(onSample: (MotionSample) -> Unit) {
    addMotionListener { gx, gy, gz, rx, ry, rz, lx, ly, lz ->
        onSample(
            MotionSample(
                Vec3(gx.toFloat(), gy.toFloat(), gz.toFloat()),
                Vec3(rx.toFloat(), ry.toFloat(), rz.toFloat()),
                Vec3(lx.toFloat(), ly.toFloat(), lz.toFloat())
            )
        )
    }
}

// Same screen coordinates as Android: x right, y up, z out of the screen; rotation in deg/s around x, y, z
private fun addMotionListener(
    cb: (Double, Double, Double, Double, Double, Double, Double, Double, Double) -> Unit
): Unit = js(
    """{
    const toScreen = (x, y, z) => {
        const a = (screen.orientation && screen.orientation.angle) || 0;
        if (a === 90) { return [y, -x, z]; }
        if (a === 180) { return [-x, -y, z]; }
        if (a === 270) { return [-y, x, z]; }
        return [x, y, z];
    };
    // iOS asks for permission, and only from a user gesture
    const askPermission = () => {
        if (typeof DeviceMotionEvent.requestPermission === 'function') {
            DeviceMotionEvent.requestPermission().catch(() => {});
        }
    };
    window.addEventListener('pointerdown', askPermission, { once: true });
    window.addEventListener('devicemotion', (e) => {
        const withGravity = e.accelerationIncludingGravity;
        if (!withGravity || withGravity.x == null) { return; }
        const a = e.acceleration;
        const lin = (a && a.x != null) ? [a.x, a.y, a.z] : [0, 0, 0];
        const g = toScreen(withGravity.x - lin[0], withGravity.y - lin[1], withGravity.z - lin[2]);
        const l = toScreen(lin[0], lin[1], lin[2]);
        const r = e.rotationRate;
        const rr = r ? toScreen(r.beta || 0, r.gamma || 0, r.alpha || 0) : [0, 0, 0];
        cb(g[0], g[1], g[2], rr[0], rr[1], rr[2], l[0], l[1], l[2]);
    });
}"""
)

// onKey(name, down, repeat) returns true when the key is bound, so the browser's default action is skipped
fun listenWebKeys(onKey: (String, Boolean, Boolean) -> Boolean): Unit = js(
    """{
    const special = { AudioVolumeUp: 'VOLUME_UP', AudioVolumeDown: 'VOLUME_DOWN', AudioVolumeMute: 'VOLUME_MUTE',
        ArrowUp: 'DPAD_UP', ArrowDown: 'DPAD_DOWN', ArrowLeft: 'DPAD_LEFT', ArrowRight: 'DPAD_RIGHT' };
    // Same names Android uses for key codes: KeyA -> A, Digit1 -> 1, ShiftLeft -> SHIFT_LEFT
    const keyName = (code) => {
        if (special[code]) { return special[code]; }
        if (code.startsWith('Key')) { return code.slice(3); }
        if (code.startsWith('Digit')) { return code.slice(5); }
        return code.replace(/([a-z0-9])([A-Z])/g, '$1_$2').toUpperCase();
    };
    const handle = (e, down) => {
        if (!e.code) { return; }
        if (onKey(keyName(e.code), down, e.repeat)) { e.preventDefault(); }
    };
    window.addEventListener('keydown', (e) => handle(e, true));
    window.addEventListener('keyup', (e) => handle(e, false));
}"""
)
