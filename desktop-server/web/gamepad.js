/**
 * Quack-Troller Web Gamepad Client 🎮
 * Replicates the authentic Jetpack Compose Quack-Troller UI and touch physics.
 */

// Bitmask constants matching BleGamepadServer.kt and virtual uinput driver
const BTN = {
    A: 1 << 0,
    B: 1 << 1,
    C: 1 << 2,
    X: 1 << 3,
    Y: 1 << 4,
    Z: 1 << 5,
    LB: 1 << 6,
    RB: 1 << 7,
    LT_DIGITAL: 1 << 8,
    RT_DIGITAL: 1 << 9,
    VIEW: 1 << 10,
    MENU: 1 << 11,
    GUIDE: 1 << 12,
    LSB: 1 << 13,
    RSB: 1 << 14,
    SHARE: 1 << 15,
    DPAD_UP: 1 << 16,
    DPAD_DOWN: 1 << 17,
    DPAD_LEFT: 1 << 18,
    DPAD_RIGHT: 1 << 19,
};

// Global state
const state = {
    buttons: 0,
    lx: 0.0,
    ly: 0.0,
    rx: 0.0,
    ry: 0.0,
    lt: 0.0,
    rt: 0.0,
};

let ws = null;
let isConnected = false;
let wakeLock = null;

// Render Pixel Duck on top Guide button
function drawPixelDuck() {
    const canvas = document.getElementById("duck-canvas");
    if (!canvas) return;
    const ctx = canvas.getContext("2d");
    const pixelMap = [
        "....YYYY....",
        "...YYYYYY...",
        "...YBBWYY...",
        "..YYYYYYOO..",
        "..YYYYYYOOOO",
        "...YYYYYYOO.",
        "....YYYY....",
        "..YYYYYYYY..",
        ".YYYYYYYYYY.",
        "YYYYYYYYYYYY",
        "YYYYYYYYYYYY",
        ".YYYYYYYYYY.",
        "..YYYYYYYY..",
        "...OO..OO..."
    ];

    const rows = pixelMap.length;
    const cols = pixelMap[0].length;
    const cellW = canvas.width / cols;
    const cellH = canvas.height / rows;

    ctx.clearRect(0, 0, canvas.width, canvas.height);

    for (let r = 0; r < rows; r++) {
        const line = pixelMap[r];
        for (let c = 0; c < cols; c++) {
            const ch = line[c];
            let color = null;
            if (ch === 'Y') color = "#FFD54F";
            else if (ch === 'O') color = "#FF9800";
            else if (ch === 'B') color = "#1E1E24";
            else if (ch === 'W') color = "#FFFFFF";

            if (color) {
                ctx.fillStyle = color;
                ctx.fillRect(c * cellW, r * cellH, cellW + 0.5, cellH + 0.5);
            }
        }
    }
}

// Low-latency WebSocket streaming
function connectWebSocket() {
    const protocol = location.protocol === "https:" ? "wss:" : "ws:";
    const wsUrl = `${protocol}//${location.host}/ws`;

    const statusDot = document.getElementById("status-dot");
    const statusText = document.getElementById("status-text");
    const duckBtn = document.getElementById("duck-guide-btn");

    statusDot.className = "status-dot connecting";
    statusText.textContent = "Connecting...";
    duckBtn.className = "connecting";

    ws = new WebSocket(wsUrl);

    ws.onopen = () => {
        isConnected = true;
        statusDot.className = "status-dot connected";
        statusText.textContent = "Connected";
        duckBtn.className = "connected";
        sendState();
        requestWakeLock();
    };

    ws.onclose = () => {
        isConnected = false;
        statusDot.className = "status-dot";
        statusText.textContent = "Disconnected";
        duckBtn.className = "";
        setTimeout(connectWebSocket, 1500);
    };

    ws.onerror = () => {
        ws.close();
    };
}

let lastReportJson = "";
function sendState() {
    if (!ws || ws.readyState !== WebSocket.OPEN) return;
    const json = JSON.stringify(state);
    if (json === lastReportJson) return;
    lastReportJson = json;
    ws.send(json);
}

function updateButton(bitmask, isPressed) {
    if (isPressed) {
        state.buttons |= bitmask;
        vibrate(12);
    } else {
        state.buttons &= ~bitmask;
    }
    sendState();
}

function vibrate(ms) {
    if (navigator.vibrate) {
        try { navigator.vibrate(ms); } catch (_) {}
    }
}

async function requestWakeLock() {
    try {
        if ('wakeLock' in navigator && !wakeLock) {
            wakeLock = await navigator.wakeLock.request('screen');
        }
    } catch (_) {}
}

// Setup System Buttons (VIEW, GUIDE, SHARE, MENU)
function setupSystemButtons() {
    const buttons = [
        { id: "btn-view", bit: BTN.VIEW },
        { id: "btn-guide", bit: BTN.GUIDE },
        { id: "btn-share", bit: BTN.SHARE },
        { id: "btn-menu", bit: BTN.MENU },
    ];

    buttons.forEach(({ id, bit }) => {
        const el = document.getElementById(id);
        if (!el) return;

        el.addEventListener("pointerdown", (e) => {
            e.preventDefault();
            el.classList.add("active");
            updateButton(bit, true);
        });

        const release = (e) => {
            e.preventDefault();
            el.classList.remove("active");
            updateButton(bit, false);
        };

        el.addEventListener("pointerup", release);
        el.addEventListener("pointercancel", release);
        el.addEventListener("pointerleave", release);
    });

    // Main Duck Guide Button also triggers GUIDE / MODE button
    const duckBtn = document.getElementById("duck-guide-btn");
    if (duckBtn) {
        duckBtn.addEventListener("pointerdown", (e) => {
            e.preventDefault();
            updateButton(BTN.GUIDE, true);
        });
        const release = (e) => {
            e.preventDefault();
            updateButton(BTN.GUIDE, false);
        };
        duckBtn.addEventListener("pointerup", release);
        duckBtn.addEventListener("pointercancel", release);
    }
}

// Setup Analog Thumbsticks with L3/R3 and Radial Deadzone
function setupThumbstick(containerId, nubId, onMove, onClickChange) {
    const container = document.getElementById(containerId);
    const nub = document.getElementById(nubId);
    if (!container || !nub) return;

    let activePointerId = null;
    let touchDownTime = 0;
    let hasDragged = false;

    const size = 204;
    const nubSize = 84;
    const maxRadius = (size - nubSize) / 2;
    const deadzonePercent = 0.10;
    const deadzonePx = maxRadius * deadzonePercent;

    function handlePointer(clientX, clientY) {
        const rect = container.getBoundingClientRect();
        const centerX = rect.left + rect.width / 2;
        const centerY = rect.top + rect.height / 2;

        const dx = clientX - centerX;
        const dy = clientY - centerY;
        const distance = Math.hypot(dx, dy);

        if (distance > 10) hasDragged = true;

        const clampedDist = Math.min(distance, maxRadius);
        let normX = 0;
        let normY = 0;

        if (distance > 0) {
            const offsetX = (dx / distance) * clampedDist;
            const offsetY = (dy / distance) * clampedDist;
            nub.style.transform = `translate(${offsetX}px, ${offsetY}px)`;

            if (distance >= deadzonePx) {
                normX = (dx / distance) * (clampedDist / maxRadius);
                normY = (dy / distance) * (clampedDist / maxRadius);
            }
        } else {
            nub.style.transform = `translate(0px, 0px)`;
        }

        onMove(normX, normY);
    }

    container.addEventListener("pointerdown", (e) => {
        e.preventDefault();
        activePointerId = e.pointerId;
        container.setPointerCapture(e.pointerId);
        touchDownTime = Date.now();
        hasDragged = false;
        handlePointer(e.clientX, e.clientY);
    });

    container.addEventListener("pointermove", (e) => {
        if (e.pointerId !== activePointerId) return;
        e.preventDefault();
        handlePointer(e.clientX, e.clientY);
    });

    function resetStick(e) {
        if (e.pointerId !== activePointerId) return;
        activePointerId = null;
        nub.style.transform = `translate(0px, 0px)`;
        onMove(0, 0);

        const duration = Date.now() - touchDownTime;
        if (!hasDragged && duration < 250) {
            nub.classList.add("clicked");
            onClickChange(true);
            setTimeout(() => {
                nub.classList.remove("clicked");
                onClickChange(false);
            }, 120);
        }
    }

    container.addEventListener("pointerup", resetStick);
    container.addEventListener("pointercancel", resetStick);
}

// Setup Directional Touchpad (D-Pad) with angle sweep & trail
function setupDpadTouchpad(canvasId) {
    const canvas = document.getElementById(canvasId);
    if (!canvas) return;
    const ctx = canvas.getContext("2d");
    const size = canvas.width;
    const center = { x: size / 2, y: size / 2 };

    let activePointerId = null;
    let activeDirection = null;
    let relativeTrail = [];

    const DPAD_SECTORS = [
        { label: "▲", dir: "UP", mask: BTN.DPAD_UP, angleCenter: -Math.PI / 2, baseColor: "#EEEEEE" },
        { label: "▶", dir: "RIGHT", mask: BTN.DPAD_RIGHT, angleCenter: 0, baseColor: "#A0A0A0" },
        { label: "▼", dir: "DOWN", mask: BTN.DPAD_DOWN, angleCenter: Math.PI / 2, baseColor: "#EEEEEE" },
        { label: "◀", dir: "LEFT", mask: BTN.DPAD_LEFT, angleCenter: Math.PI, baseColor: "#A0A0A0" },
    ];

    function draw() {
        ctx.clearRect(0, 0, size, size);

        // 1. Sector background fills
        const halfDiag = (size * 1.5);
        DPAD_SECTORS.forEach((sec) => {
            const isActive = activeDirection === sec.dir;
            ctx.beginPath();
            ctx.moveTo(center.x, center.y);

            if (sec.dir === "UP") {
                ctx.lineTo(center.x - halfDiag, center.y - halfDiag);
                ctx.lineTo(center.x + halfDiag, center.y - halfDiag);
            } else if (sec.dir === "RIGHT") {
                ctx.lineTo(center.x + halfDiag, center.y - halfDiag);
                ctx.lineTo(center.x + halfDiag, center.y + halfDiag);
            } else if (sec.dir === "DOWN") {
                ctx.lineTo(center.x + halfDiag, center.y + halfDiag);
                ctx.lineTo(center.x - halfDiag, center.y + halfDiag);
            } else if (sec.dir === "LEFT") {
                ctx.lineTo(center.x - halfDiag, center.y + halfDiag);
                ctx.lineTo(center.x - halfDiag, center.y - halfDiag);
            }
            ctx.closePath();

            ctx.fillStyle = isActive ? "rgba(0, 230, 118, 0.45)" : (sec.dir === "UP" || sec.dir === "DOWN" ? "rgba(238, 238, 238, 0.08)" : "rgba(160, 160, 160, 0.05)");
            ctx.fill();
        });

        // 2. Dashed diagonals (rotated cross)
        ctx.save();
        ctx.strokeStyle = activePointerId !== null ? "#6C728A" : "#383A48";
        ctx.lineWidth = 2;
        ctx.setLineDash([8, 6]);

        ctx.beginPath();
        ctx.moveTo(0, 0);
        ctx.lineTo(size, size);
        ctx.stroke();

        ctx.beginPath();
        ctx.moveTo(0, size);
        ctx.lineTo(size, 0);
        ctx.stroke();
        ctx.restore();

        // 3. Trail
        if (relativeTrail.length >= 2) {
            ctx.save();
            ctx.beginPath();
            ctx.moveTo(center.x + relativeTrail[0].x, center.y + relativeTrail[0].y);
            for (let i = 1; i < relativeTrail.length; i++) {
                ctx.lineTo(center.x + relativeTrail[i].x, center.y + relativeTrail[i].y);
            }
            ctx.strokeStyle = "rgba(0, 230, 118, 0.7)";
            ctx.lineWidth = 3;
            ctx.lineCap = "round";
            ctx.stroke();
            ctx.restore();
        }

        // 4. Center deadzone circle
        ctx.beginPath();
        ctx.arc(center.x, center.y, 7, 0, Math.PI * 2);
        ctx.fillStyle = activePointerId !== null ? "#00E676" : "#44475A";
        ctx.fill();

        // 5. Quadrant labels
        const labelRadius = 68;
        const positions = [
            { sec: DPAD_SECTORS[0], x: center.x, y: center.y - labelRadius },
            { sec: DPAD_SECTORS[1], x: center.x + labelRadius, y: center.y },
            { sec: DPAD_SECTORS[2], x: center.x, y: center.y + labelRadius },
            { sec: DPAD_SECTORS[3], x: center.x - labelRadius, y: center.y },
        ];

        ctx.font = "bold 22px sans-serif";
        ctx.textAlign = "center";
        ctx.textBaseline = "middle";

        positions.forEach(({ sec, x, y }) => {
            const isActive = activeDirection === sec.dir;
            ctx.fillStyle = isActive ? "#00E676" : "#9E9EA8";
            ctx.fillText(sec.label, x, y);
        });
    }

    function resolveDirection(px, py) {
        const dx = px - center.x;
        const dy = py - center.y;
        const dist = Math.hypot(dx, dy);

        if (dist < 18) return null; // Deadzone

        let angle = Math.atan2(dy, dx); // [-PI, PI]
        // -PI/4 to PI/4 = RIGHT
        // PI/4 to 3PI/4 = DOWN
        // -3PI/4 to -PI/4 = UP
        // rest = LEFT
        if (angle >= -Math.PI / 4 && angle < Math.PI / 4) return "RIGHT";
        if (angle >= Math.PI / 4 && angle < (3 * Math.PI) / 4) return "DOWN";
        if (angle >= (-3 * Math.PI) / 4 && angle < -Math.PI / 4) return "UP";
        return "LEFT";
    }

    function updateDpad(dir) {
        if (dir === activeDirection) return;

        // Clear previous dpad masks
        state.buttons &= ~(BTN.DPAD_UP | BTN.DPAD_DOWN | BTN.DPAD_LEFT | BTN.DPAD_RIGHT);

        activeDirection = dir;
        if (dir === "UP") state.buttons |= BTN.DPAD_UP;
        else if (dir === "DOWN") state.buttons |= BTN.DPAD_DOWN;
        else if (dir === "LEFT") state.buttons |= BTN.DPAD_LEFT;
        else if (dir === "RIGHT") state.buttons |= BTN.DPAD_RIGHT;

        if (dir) vibrate(10);
        sendState();
        draw();
    }

    canvas.addEventListener("pointerdown", (e) => {
        e.preventDefault();
        activePointerId = e.pointerId;
        canvas.setPointerCapture(e.pointerId);
        const rect = canvas.getBoundingClientRect();
        const px = e.clientX - rect.left;
        const py = e.clientY - rect.top;
        relativeTrail = [{ x: px - center.x, y: py - center.y }];
        updateDpad(resolveDirection(px, py));
    });

    canvas.addEventListener("pointermove", (e) => {
        if (e.pointerId !== activePointerId) return;
        e.preventDefault();
        const rect = canvas.getBoundingClientRect();
        const px = e.clientX - rect.left;
        const py = e.clientY - rect.top;
        relativeTrail.push({ x: px - center.x, y: py - center.y });
        if (relativeTrail.length > 20) relativeTrail.shift();
        updateDpad(resolveDirection(px, py));
    });

    function release(e) {
        if (e.pointerId !== activePointerId) return;
        activePointerId = null;
        relativeTrail = [];
        updateDpad(null);
    }

    canvas.addEventListener("pointerup", release);
    canvas.addEventListener("pointercancel", release);

    draw();
}

// Setup Action Touchpad (ABXY) with sector colors & halo rings
function setupActionTouchpad(canvasId) {
    const canvas = document.getElementById(canvasId);
    if (!canvas) return;
    const ctx = canvas.getContext("2d");
    const size = canvas.width;
    const center = { x: size / 2, y: size / 2 };

    let activePointerId = null;
    let activeBtn = null;
    let relativeTrail = [];

    const BUTTONS = [
        { label: "Y", dir: "Y", mask: BTN.Y, color: "#FFEB3B" },
        { label: "B", dir: "B", mask: BTN.B, color: "#F44336" },
        { label: "A", dir: "A", mask: BTN.A, color: "#4CAF50" },
        { label: "X", dir: "X", mask: BTN.X, color: "#2196F3" },
    ];

    function draw() {
        ctx.clearRect(0, 0, size, size);
        const halfDiag = (size * 1.5);

        // 1. Sector fills
        BUTTONS.forEach((btn) => {
            const isActive = activeBtn === btn.dir;
            ctx.beginPath();
            ctx.moveTo(center.x, center.y);

            if (btn.dir === "Y") {
                ctx.lineTo(center.x - halfDiag, center.y - halfDiag);
                ctx.lineTo(center.x + halfDiag, center.y - halfDiag);
            } else if (btn.dir === "B") {
                ctx.lineTo(center.x + halfDiag, center.y - halfDiag);
                ctx.lineTo(center.x + halfDiag, center.y + halfDiag);
            } else if (btn.dir === "A") {
                ctx.lineTo(center.x + halfDiag, center.y + halfDiag);
                ctx.lineTo(center.x - halfDiag, center.y + halfDiag);
            } else if (btn.dir === "X") {
                ctx.lineTo(center.x - halfDiag, center.y + halfDiag);
                ctx.lineTo(center.x - halfDiag, center.y - halfDiag);
            }
            ctx.closePath();

            ctx.fillStyle = isActive ? `${btn.color}77` : "transparent";
            ctx.fill();
        });

        // 2. Dashed diagonals
        ctx.save();
        ctx.strokeStyle = activePointerId !== null ? "#6C728A" : "#383A48";
        ctx.lineWidth = 2;
        ctx.setLineDash([8, 6]);

        ctx.beginPath();
        ctx.moveTo(0, 0);
        ctx.lineTo(size, size);
        ctx.stroke();

        ctx.beginPath();
        ctx.moveTo(0, size);
        ctx.lineTo(size, 0);
        ctx.stroke();
        ctx.restore();

        // 3. Trail
        if (relativeTrail.length >= 2) {
            ctx.save();
            ctx.beginPath();
            ctx.moveTo(center.x + relativeTrail[0].x, center.y + relativeTrail[0].y);
            for (let i = 1; i < relativeTrail.length; i++) {
                ctx.lineTo(center.x + relativeTrail[i].x, center.y + relativeTrail[i].y);
            }
            ctx.strokeStyle = "rgba(255, 255, 255, 0.85)";
            ctx.lineWidth = 3;
            ctx.lineCap = "round";
            ctx.stroke();
            ctx.restore();
        }

        // 4. Center deadzone
        ctx.beginPath();
        ctx.arc(center.x, center.y, 7, 0, Math.PI * 2);
        ctx.fillStyle = activePointerId !== null ? "#4A90E2" : "#44475A";
        ctx.fill();

        // 5. ABXY Markers & Halos
        const buttonRadius = 70;
        const positions = [
            { btn: BUTTONS[0], x: center.x, y: center.y - buttonRadius },
            { btn: BUTTONS[1], x: center.x + buttonRadius, y: center.y },
            { btn: BUTTONS[2], x: center.x, y: center.y + buttonRadius },
            { btn: BUTTONS[3], x: center.x - buttonRadius, y: center.y },
        ];

        positions.forEach(({ btn, x, y }) => {
            const isActive = activeBtn === btn.dir;

            if (isActive) {
                // Halo circle
                ctx.beginPath();
                ctx.arc(x, y, 24, 0, Math.PI * 2);
                ctx.fillStyle = `${btn.color}40`;
                ctx.fill();
                ctx.lineWidth = 2.5;
                ctx.strokeStyle = btn.color;
                ctx.stroke();
            }

            ctx.font = "bold 20px sans-serif";
            ctx.textAlign = "center";
            ctx.textBaseline = "middle";
            ctx.fillStyle = isActive ? "#FFFFFF" : btn.color;
            ctx.fillText(btn.label, x, y);
        });
    }

    function resolveBtn(px, py) {
        const dx = px - center.x;
        const dy = py - center.y;
        const dist = Math.hypot(dx, dy);

        if (dist < 18) return null;

        const angle = Math.atan2(dy, dx);
        if (angle >= -Math.PI / 4 && angle < Math.PI / 4) return "B";
        if (angle >= Math.PI / 4 && angle < (3 * Math.PI) / 4) return "A";
        if (angle >= (-3 * Math.PI) / 4 && angle < -Math.PI / 4) return "Y";
        return "X";
    }

    function updateAction(btn) {
        if (btn === activeBtn) return;

        state.buttons &= ~(BTN.A | BTN.B | BTN.X | BTN.Y);
        activeBtn = btn;

        if (btn === "A") state.buttons |= BTN.A;
        else if (btn === "B") state.buttons |= BTN.B;
        else if (btn === "X") state.buttons |= BTN.X;
        else if (btn === "Y") state.buttons |= BTN.Y;

        if (btn) vibrate(12);
        sendState();
        draw();
    }

    canvas.addEventListener("pointerdown", (e) => {
        e.preventDefault();
        activePointerId = e.pointerId;
        canvas.setPointerCapture(e.pointerId);
        const rect = canvas.getBoundingClientRect();
        const px = e.clientX - rect.left;
        const py = e.clientY - rect.top;
        relativeTrail = [{ x: px - center.x, y: py - center.y }];
        updateAction(resolveBtn(px, py));
    });

    canvas.addEventListener("pointermove", (e) => {
        if (e.pointerId !== activePointerId) return;
        e.preventDefault();
        const rect = canvas.getBoundingClientRect();
        const px = e.clientX - rect.left;
        const py = e.clientY - rect.top;
        relativeTrail.push({ x: px - center.x, y: py - center.y });
        if (relativeTrail.length > 20) relativeTrail.shift();
        updateAction(resolveBtn(px, py));
    });

    function release(e) {
        if (e.pointerId !== activePointerId) return;
        activePointerId = null;
        relativeTrail = [];
        updateAction(null);
    }

    canvas.addEventListener("pointerup", release);
    canvas.addEventListener("pointercancel", release);

    draw();
}

// Setup Shoulder Touchpads (LT/LB and RB/RT)
function setupShoulderTouchpad(canvasId, isLeft) {
    const canvas = document.getElementById(canvasId);
    if (!canvas) return;
    const ctx = canvas.getContext("2d");
    const width = canvas.width;
    const height = canvas.height;
    const pivotX = width / 2;

    let activePointerId = null;
    let isBumperActive = false;
    let isTriggerActive = false;

    const bumperLabel = isLeft ? "LB" : "RB";
    const triggerLabel = isLeft ? "LT" : "RT";
    const bumperMask = isLeft ? BTN.LB : BTN.RB;

    function draw() {
        ctx.clearRect(0, 0, width, height);

        // Zone fills
        // Left zone: on Left widget is LT, on Right widget is RB
        const leftActive = isLeft ? isTriggerActive : isBumperActive;
        const rightActive = isLeft ? isBumperActive : isTriggerActive;

        ctx.fillStyle = leftActive ? "rgba(238, 238, 238, 0.45)" : "rgba(238, 238, 238, 0.08)";
        ctx.fillRect(0, 0, pivotX, height);

        ctx.fillStyle = rightActive ? "rgba(160, 160, 160, 0.45)" : "rgba(160, 160, 160, 0.05)";
        ctx.fillRect(pivotX, 0, width - pivotX, height);

        // Vertical divider
        ctx.save();
        ctx.strokeStyle = activePointerId !== null ? "#6C728A" : "#383A48";
        ctx.lineWidth = 2;
        ctx.setLineDash([8, 6]);
        ctx.beginPath();
        ctx.moveTo(pivotX, 0);
        ctx.lineTo(pivotX, height);
        ctx.stroke();
        ctx.restore();

        // Labels
        ctx.font = "bold 18px sans-serif";
        ctx.textAlign = "center";
        ctx.textBaseline = "middle";

        const leftText = isLeft ? triggerLabel : bumperLabel;
        const rightText = isLeft ? bumperLabel : triggerLabel;

        ctx.fillStyle = leftActive ? "#FFFFFF" : "#B0B0C0";
        ctx.fillText(leftText, pivotX / 2, height / 2);

        ctx.fillStyle = rightActive ? "#FFFFFF" : "#B0B0C0";
        ctx.fillText(rightText, pivotX + (width - pivotX) / 2, height / 2);
    }

    function handlePointer(px) {
        // Left widget: left half [0..pivotX] is LT, right half [pivotX..width] is LB
        // Right widget: left half [0..pivotX] is RB, right half [pivotX..width] is RT
        const isLeftHalf = px < pivotX;

        if (isLeft) {
            isTriggerActive = isLeftHalf;
            isBumperActive = !isLeftHalf;
            state.lt = isTriggerActive ? 1.0 : 0.0;
        } else {
            isBumperActive = isLeftHalf;
            isTriggerActive = !isLeftHalf;
            state.rt = isTriggerActive ? 1.0 : 0.0;
        }

        if (isBumperActive) {
            state.buttons |= bumperMask;
        } else {
            state.buttons &= ~bumperMask;
        }

        sendState();
        draw();
    }

    canvas.addEventListener("pointerdown", (e) => {
        e.preventDefault();
        activePointerId = e.pointerId;
        canvas.setPointerCapture(e.pointerId);
        const rect = canvas.getBoundingClientRect();
        handlePointer(e.clientX - rect.left);
        vibrate(10);
    });

    canvas.addEventListener("pointermove", (e) => {
        if (e.pointerId !== activePointerId) return;
        e.preventDefault();
        const rect = canvas.getBoundingClientRect();
        handlePointer(e.clientX - rect.left);
    });

    function release(e) {
        if (e.pointerId !== activePointerId) return;
        activePointerId = null;
        isBumperActive = false;
        isTriggerActive = false;
        state.buttons &= ~bumperMask;
        if (isLeft) state.lt = 0.0;
        else state.rt = 0.0;
        sendState();
        draw();
    }

    canvas.addEventListener("pointerup", release);
    canvas.addEventListener("pointercancel", release);

    draw();
}

// Fullscreen toggle handler
function setupFullscreen() {
    const btn = document.getElementById("fullscreen-btn");
    if (!btn) return;

    btn.addEventListener("click", () => {
        if (!document.fullscreenElement) {
            document.documentElement.requestFullscreen().catch(() => {});
        } else {
            document.exitFullscreen().catch(() => {});
        }
    });
}

// Initialization on DOMContentLoaded
window.addEventListener("DOMContentLoaded", () => {
    drawPixelDuck();
    setupSystemButtons();

    // Left Thumbstick
    setupThumbstick(
        "left-stick",
        "left-stick-nub",
        (nx, ny) => {
            state.lx = nx;
            state.ly = ny;
            sendState();
        },
        (isClicked) => {
            updateButton(BTN.LSB, isClicked);
        }
    );

    // Right Thumbstick
    setupThumbstick(
        "right-stick",
        "right-stick-nub",
        (nx, ny) => {
            state.rx = nx;
            state.ry = ny;
            sendState();
        },
        (isClicked) => {
            updateButton(BTN.RSB, isClicked);
        }
    );

    // D-Pad and ABXY Touchpads
    setupDpadTouchpad("dpad-touchpad");
    setupActionTouchpad("action-touchpad");

    // Shoulders
    setupShoulderTouchpad("shoulder-left", true);
    setupShoulderTouchpad("shoulder-right", false);

    setupFullscreen();
    connectWebSocket();

    // Auto wake lock on first user touch
    document.addEventListener("pointerdown", () => {
        requestWakeLock();
    }, { once: true });
});
