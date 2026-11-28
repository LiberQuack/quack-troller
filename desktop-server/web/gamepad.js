/**
 * Quack-Troller Web Gamepad Client
 * Supports customizable layouts, all 5 widget types, live host persistence & sync.
 */

// Same bits as XboxButtons in GamepadReport.kt: bits 0-15 are report bytes 13-15, D-pad bits feed the hat
const BTN = {
    A: 1 << 0, B: 1 << 1, X: 1 << 3, Y: 1 << 4, LB: 1 << 6, RB: 1 << 7,
    VIEW: 1 << 10, MENU: 1 << 11, GUIDE: 1 << 12, LSB: 1 << 13, RSB: 1 << 14, SHARE: 1 << 15,
    DPAD_UP: 1 << 16, DPAD_DOWN: 1 << 17, DPAD_LEFT: 1 << 18, DPAD_RIGHT: 1 << 19,
};

const INPUT_DEFS = {
    A: { id: "A", shortLabel: "A", displayName: "A Button", mask: BTN.A, color: "#4CAF50" },
    B: { id: "B", shortLabel: "B", displayName: "B Button", mask: BTN.B, color: "#F44336" },
    X: { id: "X", shortLabel: "X", displayName: "X Button", mask: BTN.X, color: "#2196F3" },
    Y: { id: "Y", shortLabel: "Y", displayName: "Y Button", mask: BTN.Y, color: "#FFEB3B" },
    LB: { id: "LB", shortLabel: "LB", displayName: "Left Bumper (LB)", mask: BTN.LB, color: "#78909C" },
    RB: { id: "RB", shortLabel: "RB", displayName: "Right Bumper (RB)", mask: BTN.RB, color: "#78909C" },
    LT: { id: "LT", shortLabel: "LT", displayName: "Left Trigger (LT)", mask: 0, isLT: true, color: "#FF9800" },
    RT: { id: "RT", shortLabel: "RT", displayName: "Right Trigger (RT)", mask: 0, isRT: true, color: "#FF9800" },
    VIEW: { id: "VIEW", shortLabel: "VIEW", displayName: "View / Select", mask: BTN.VIEW, color: "#7E57C2" },
    MENU: { id: "MENU", shortLabel: "MENU", displayName: "Menu / Start", mask: BTN.MENU, color: "#7E57C2" },
    GUIDE: { id: "GUIDE", shortLabel: "GUIDE", displayName: "Guide / Home", mask: BTN.GUIDE, color: "#00E676" },
    SHARE: { id: "SHARE", shortLabel: "SHARE", displayName: "Share", mask: BTN.SHARE, color: "#7E57C2" },
    L3: { id: "L3", shortLabel: "L3", displayName: "Left Stick Click (L3)", mask: BTN.LSB, color: "#3949AB" },
    R3: { id: "R3", shortLabel: "R3", displayName: "Right Stick Click (R3)", mask: BTN.RSB, color: "#3949AB" },
    DPAD_UP: { id: "DPAD_UP", shortLabel: "▲", displayName: "D-Pad Up", mask: BTN.DPAD_UP, color: "#EEEEEE" },
    DPAD_DOWN: { id: "DPAD_DOWN", shortLabel: "▼", displayName: "D-Pad Down", mask: BTN.DPAD_DOWN, color: "#EEEEEE" },
    DPAD_LEFT: { id: "DPAD_LEFT", shortLabel: "◀", displayName: "D-Pad Left", mask: BTN.DPAD_LEFT, color: "#A0A0A0" },
    DPAD_RIGHT: { id: "DPAD_RIGHT", shortLabel: "▶", displayName: "D-Pad Right", mask: BTN.DPAD_RIGHT, color: "#A0A0A0" },
};

const INPUT_ORDER = ["A", "B", "X", "Y", "LB", "RB", "LT", "RT", "VIEW", "MENU", "GUIDE", "SHARE", "L3", "R3", "DPAD_UP", "DPAD_DOWN", "DPAD_LEFT", "DPAD_RIGHT"];

const WIDGET_META = [
    { type: "single_button", name: "1-Button", desc: "Circle, square, or rectangle button with centered label" },
    { type: "four_button", name: "4-Button Pad", desc: "Assign 1 to 4 buttons with Tap or Glide mode" },
    { type: "dpad", name: "D-Pad", desc: "Directional pad with max 2 adjacent presses & Tap/Glide" },
    { type: "analog_stick", name: "Analog Stick", desc: "Thumbstick + configurable 2-clicks-and-hold action" },
    { type: "shoulder_group", name: "Trigger / Bumper", desc: "LT/LB or RB/RT with analog floating pull in Glide mode" },
];

const $ = (id) => document.getElementById(id);
const el = (tag, cls, text) => {
    const node = document.createElement(tag);
    if (cls) node.className = cls;
    if (text !== undefined) node.textContent = text;
    return node;
};
const clamp = (v, lo, hi) => Math.min(hi, Math.max(lo, v));
const genId = (p = "id") => `${p}_${Math.random().toString(36).slice(2, 8)}`;
const normalizeInputId = (id) => (typeof id === "string" && INPUT_DEFS[id.toUpperCase()]) ? id.toUpperCase() : null;
const normalizeMode = (m, fb = "glide") => {
    const l = typeof m === "string" ? m.toLowerCase() : "";
    return (l === "tap" || l === "simple") ? "tap" : (l === "glide" || l === "drag" || l === "slide") ? "glide" : fb;
};
const keepsSquareAspect = (w) =>
    w.type === "four_button" || w.type === "dpad" || w.type === "analog_stick" ||
    (w.type === "single_button" && (w.shape === "circle" || w.shape === "square"));

const ZERO_CONTRIB = { buttons: 0, lx: 0, ly: 0, rx: 0, ry: 0, lt: 0, rt: 0 };
const state = { ...ZERO_CONTRIB };
const contributions = new Map();

let ws = null, wakeLock = null, isEditMode = false, selectedWidgetId = null;
let isDraggingInEditor = false, pendingRemoteDoc = null, lastReportKey = "", guideOverridePressed = false;
let layoutsDoc = createDefaultDocument();

function clampWidget(raw) {
    const type = WIDGET_META.some((m) => m.type === raw.type) ? raw.type : "single_button";
    const shape = ["circle", "square", "rectangle"].includes(raw.shape) ? raw.shape : "circle";
    const minH = type === "single_button" ? 0.08 : type === "shoulder_group" ? 0.14 : 0.25;
    const maxH = (type === "single_button" || type === "shoulder_group") ? 0.45 : 0.85;
    const w = {
        id: raw.id || genId("w"),
        type,
        x: clamp(Number.isFinite(raw.x) ? raw.x : 0.5, 0, 1),
        y: clamp(Number.isFinite(raw.y) ? raw.y : 0.5, 0, 1),
        widthRatio: Number.isFinite(raw.widthRatio) ? raw.widthRatio : 0.22,
        heightRatio: clamp(Number.isFinite(raw.heightRatio) ? raw.heightRatio : 0.22, minH, maxH),
        shape,
        mode: normalizeMode(raw.mode, type === "single_button" ? "tap" : "glide"),
        label: typeof raw.label === "string" ? raw.label : "",
        input: normalizeInputId(raw.input),
        slots: {
            top: normalizeInputId(raw.slots?.top),
            right: normalizeInputId(raw.slots?.right),
            bottom: normalizeInputId(raw.slots?.bottom),
            left: normalizeInputId(raw.slots?.left),
        },
        stickSide: raw.stickSide === "right" ? "right" : "left",
        doubleTapAction: normalizeInputId(raw.doubleTapAction),
        shoulderSide: raw.shoulderSide === "right" ? "right" : "left",
    };
    w.widthRatio = keepsSquareAspect(w) ? w.heightRatio : clamp(w.widthRatio, 0.10, 1.35);
    return w;
}

function createDefaultWidgets() {
    const top = (id, x, widthRatio, k) => ({ id, type: "single_button", x, y: 0.01, widthRatio, heightRatio: 0.095, shape: "rectangle", mode: "tap", label: k, input: k });
    return [
        top("w_view", 0.37, 0.16, "VIEW"),
        top("w_guide", 0.455, 0.15, "GUIDE"),
        top("w_share", 0.545, 0.16, "SHARE"),
        top("w_menu", 0.63, 0.16, "MENU"),
        { id: "w_l_shoulder", type: "shoulder_group", x: 0.02, y: 0.16, widthRatio: 0.72, heightRatio: 0.22, shape: "rectangle", mode: "glide", shoulderSide: "left" },
        { id: "w_r_shoulder", type: "shoulder_group", x: 0.98, y: 0.16, widthRatio: 0.72, heightRatio: 0.22, shape: "rectangle", mode: "glide", shoulderSide: "right" },
        { id: "w_dpad", type: "dpad", x: 0.02, y: 0.84, widthRatio: 0.53, heightRatio: 0.53, shape: "square", mode: "glide", slots: { top: "DPAD_UP", right: "DPAD_RIGHT", bottom: "DPAD_DOWN", left: "DPAD_LEFT" } },
        { id: "w_ls", type: "analog_stick", x: 0.33, y: 0.96, widthRatio: 0.53, heightRatio: 0.53, shape: "circle", mode: "glide", label: "LS", stickSide: "left", doubleTapAction: "L3" },
        { id: "w_rs", type: "analog_stick", x: 0.67, y: 0.96, widthRatio: 0.53, heightRatio: 0.53, shape: "circle", mode: "glide", label: "RS", stickSide: "right", doubleTapAction: "R3" },
        { id: "w_abxy", type: "four_button", x: 0.98, y: 0.84, widthRatio: 0.53, heightRatio: 0.53, shape: "square", mode: "glide", slots: { top: "Y", right: "B", bottom: "A", left: "X" } },
    ].map(clampWidget);
}

function createDefaultDocument() {
    return { version: 1, activeLayoutId: "default", updatedAt: Date.now(), layouts: [{ id: "default", name: "Default", widgets: createDefaultWidgets() }] };
}

function normalizeDocument(raw) {
    if (!raw || !Array.isArray(raw.layouts) || raw.layouts.length === 0) return createDefaultDocument();
    const layouts = raw.layouts.map((l) => ({
        id: l.id || genId("layout"),
        name: (l.name || "Layout").trim() || "Layout",
        widgets: Array.isArray(l.widgets) ? l.widgets.map(clampWidget) : [],
    }));
    const activeOk = layouts.some((l) => l.id === raw.activeLayoutId);
    return { version: raw.version || 1, activeLayoutId: activeOk ? raw.activeLayoutId : layouts[0].id, updatedAt: raw.updatedAt || Date.now(), layouts };
}

const getActiveLayout = () => layoutsDoc.layouts.find((l) => l.id === layoutsDoc.activeLayoutId) || layoutsDoc.layouts[0];

function createTemplateWidget(type) {
    const id = genId("w");
    const templates = {
        single_button: { id, type, x: 0.5, y: 0.45, widthRatio: 0.22, heightRatio: 0.22, shape: "circle", mode: "tap", label: "A", input: "A" },
        four_button: { id, type, x: 0.5, y: 0.5, widthRatio: 0.50, heightRatio: 0.50, shape: "square", mode: "tap", slots: { top: "Y", right: "B", bottom: "A", left: "X" } },
        dpad: { id, type, x: 0.5, y: 0.5, widthRatio: 0.50, heightRatio: 0.50, shape: "square", mode: "glide", slots: { top: "DPAD_UP", right: "DPAD_RIGHT", bottom: "DPAD_DOWN", left: "DPAD_LEFT" } },
        analog_stick: { id, type, x: 0.5, y: 0.5, widthRatio: 0.52, heightRatio: 0.52, shape: "circle", mode: "glide", label: "RS", stickSide: "right", doubleTapAction: "R3" },
        shoulder_group: { id, type, x: 0.5, y: 0.35, widthRatio: 0.70, heightRatio: 0.22, shape: "rectangle", mode: "glide", shoulderSide: "right" },
    };
    return clampWidget(templates[type] || templates.single_button);
}

function widgetDisplayLabel(w) {
    if (w.type === "single_button") return w.label?.trim() || INPUT_DEFS[w.input]?.shortLabel || "BTN";
    if (w.type === "analog_stick") return w.label?.trim() || (w.stickSide === "left" ? "LS" : "RS");
    if (w.type === "four_button") return w.label?.trim() || "4-BTN";
    if (w.type === "dpad") return w.label?.trim() || "D-PAD";
    if (w.type === "shoulder_group") return w.shoulderSide === "left" ? "LT / LB" : "RB / RT";
    return "Widget";
}

// ===================== Aggregator & Transport =====================

function setWidgetContribution(id, contrib) { contributions.set(id, contrib); recomputeAndSendState(); }
function clearAllContributions() { contributions.clear(); recomputeAndSendState(); }

function inputContrib(inputId, pressed, analog = 1.0) {
    const def = INPUT_DEFS[inputId];
    return (!def || !pressed) ? { ...ZERO_CONTRIB } : { buttons: def.mask || 0, lx: 0, ly: 0, rx: 0, ry: 0, lt: def.isLT ? analog : 0, rt: def.isRT ? analog : 0 };
}

function mergeContribs(a, b) {
    return {
        buttons: (a.buttons | b.buttons) >>> 0,
        lx: clamp((a.lx || 0) + (b.lx || 0), -1, 1), ly: clamp((a.ly || 0) + (b.ly || 0), -1, 1),
        rx: clamp((a.rx || 0) + (b.rx || 0), -1, 1), ry: clamp((a.ry || 0) + (b.ry || 0), -1, 1),
        lt: Math.max(a.lt || 0, b.lt || 0), rt: Math.max(a.rt || 0, b.rt || 0),
    };
}

function recomputeAndSendState() {
    let acc = { ...ZERO_CONTRIB, buttons: guideOverridePressed ? BTN.GUIDE : 0 };
    for (const c of contributions.values()) acc = mergeContribs(acc, c);
    Object.assign(state, acc);
    sendState();
}

// Hat values 1..8 clockwise from north, indexed by [up, right, down, left] bits
const HAT = { 1: 1, 3: 2, 2: 3, 6: 4, 4: 5, 12: 6, 8: 7, 9: 8 };

// 16-byte Xbox BLE HID input report, identical to GamepadState.buildReport on Android
function buildReport(s) {
    const r = new Uint8Array(16);
    const u16 = (off, v) => { r[off] = v & 0xFF; r[off + 1] = (v >> 8) & 0xFF; };
    const stick = (v) => clamp(Math.round(clamp(v, -1, 1) * 32767.5 + 32767.5), 0, 65535);
    const trigger = (v) => Math.round(clamp(v, 0, 1) * 1023);
    u16(0, stick(s.lx)); u16(2, stick(s.ly)); u16(4, stick(s.rx)); u16(6, stick(s.ry));
    u16(8, trigger(s.lt)); u16(10, trigger(s.rt));
    const b = s.buttons;
    const dirs = ((b & BTN.DPAD_UP) ? 1 : 0) | ((b & BTN.DPAD_RIGHT) ? 2 : 0) | ((b & BTN.DPAD_DOWN) ? 4 : 0) | ((b & BTN.DPAD_LEFT) ? 8 : 0);
    r[12] = HAT[dirs] || 0;
    r[13] = b & 0xDB; r[14] = (b >> 8) & 0x7C; r[15] = (b >> 15) & 0x01;
    return r;
}

function sendState() {
    if (!ws || ws.readyState !== WebSocket.OPEN) return;
    const report = buildReport(state);
    const key = report.join(",");
    if (key === lastReportKey) return;
    lastReportKey = key;
    ws.send(report);
}

const vibrate = (ms) => { if (navigator.vibrate) try { navigator.vibrate(ms); } catch (_) {} };
async function requestWakeLock() {
    try { if ("wakeLock" in navigator && !wakeLock) wakeLock = await navigator.wakeLock.request("screen"); } catch (_) {}
}

// ===================== Host Sync & Persistence =====================

function setSyncStatus(label, synced = false) {
    if ($("sync-status-label")) $("sync-status-label").textContent = label;
    $("sync-layout-btn")?.classList.toggle("synced", synced);
}

function applyIncomingDocument(doc) {
    const norm = normalizeDocument(doc);
    if (isDraggingInEditor) { pendingRemoteDoc = norm; return; }
    layoutsDoc = norm;
    clearAllContributions();
    updateHeaderUI();
    renderCanvas();
    setSyncStatus("Synced", true);
}

function commitLayoutsDocument(mutator, { reRender = true } = {}) {
    mutator(layoutsDoc);
    layoutsDoc.updatedAt = Date.now();
    layoutsDoc = normalizeDocument(layoutsDoc);
    updateHeaderUI();
    if (reRender) renderCanvas();
    pushLayoutsToHost();
}

function pushLayoutsToHost() {
    if (!ws || ws.readyState !== WebSocket.OPEN) { setSyncStatus("Offline", false); return; }
    ws.send(JSON.stringify({ type: "update_layouts", data: layoutsDoc }));
    setSyncStatus("Synced", true);
}

function fetchLayoutsFromHost() {
    if (!ws || ws.readyState !== WebSocket.OPEN) { setSyncStatus("Offline", false); return; }
    setSyncStatus("Syncing...", false);
    ws.send(JSON.stringify({ type: "request_layouts" }));
}

function connectWebSocket() {
    const proto = location.protocol === "https:" ? "wss:" : "ws:";
    const dot = $("status-dot"), txt = $("status-text"), duck = $("duck-guide-btn");
    dot.className = "status-dot connecting"; txt.textContent = "Connecting..."; duck.className = "connecting";

    ws = new WebSocket(`${proto}//${location.host}/ws`);
    ws.onopen = () => {
        dot.className = "status-dot connected"; txt.textContent = "Connected"; duck.className = "connected";
        lastReportKey = ""; sendState(); requestWakeLock();
    };
    ws.onmessage = (ev) => {
        if (typeof ev.data !== "string") return;
        try {
            const msg = JSON.parse(ev.data);
            if (msg?.type === "layouts_sync" && msg.data) applyIncomingDocument(msg.data);
            else if (msg?.type === "client_slot" && msg.slot) {
                if (msg.clientId && !document.cookie.includes("qt_client_id=")) {
                    document.cookie = `qt_client_id=${msg.clientId}; Path=/; Max-Age=2592000; SameSite=Lax`;
                }
                if ($("host-name")) $("host-name").textContent = `P${msg.slot} • ${msg.deviceName || "Desktop Pad"}`;
                if ($("status-subtext")) $("status-subtext").textContent = `Slot P${msg.slot}${msg.reclaimed ? " (Reconnected)" : ""}`;
            }
        } catch (_) {}
    };
    ws.onclose = () => {
        dot.className = "status-dot"; txt.textContent = "Disconnected"; duck.className = "";
        setTimeout(connectWebSocket, 1500);
    };
    ws.onerror = () => ws.close();
}

// ===================== Header & Pixel Duck =====================

function drawPixelDuck() {
    const canvas = $("duck-canvas");
    if (!canvas) return;
    const ctx = canvas.getContext("2d");
    const map = [
        "....YYYY....", "...YYYYYY...", "...YBBWYY...", "..YYYYYYOO..", "..YYYYYYOOOO", "...YYYYYYOO.", "....YYYY....",
        "..YYYYYYYY..", ".YYYYYYYYYY.", "YYYYYYYYYYYY", "YYYYYYYYYYYY", ".YYYYYYYYYY.", "..YYYYYYYY..", "...OO..OO...",
    ];
    const palette = { Y: "#FFD54F", O: "#FF9800", B: "#1E1E24", W: "#FFFFFF" };
    const cw = canvas.width / map[0].length, ch = canvas.height / map.length;
    ctx.clearRect(0, 0, canvas.width, canvas.height);
    map.forEach((row, r) => [...row].forEach((c, col) => {
        if (palette[c]) { ctx.fillStyle = palette[c]; ctx.fillRect(col * cw, r * ch, cw + 0.5, ch + 0.5); }
    }));
}

function updateHeaderUI() {
    const active = getActiveLayout();
    if ($("active-layout-name")) $("active-layout-name").textContent = active.name;
    $("edit-layout-btn")?.classList.toggle("active-edit", isEditMode);
    if ($("edit-layout-label")) $("edit-layout-label").textContent = isEditMode ? "Done" : "Edit";
    $("editor-toolbar")?.classList.toggle("hidden", !isEditMode);
    if ($("editor-toolbar-title")) $("editor-toolbar-title").textContent = `Editing: ${active.name}`;
}

function setEditMode(next) {
    if (isEditMode === next) return;
    isEditMode = next;
    selectedWidgetId = null;
    clearAllContributions();
    updateHeaderUI();
    renderCanvas();
}

// ===================== Canvas Layout & Editor =====================

function computeWidgetRect(w, canvasW, canvasH) {
    const refH = Math.max(1, Math.min(canvasH, canvasW / 2.25));
    const rawH = w.heightRatio * refH, rawW = w.widthRatio * refH;
    const sq = keepsSquareAspect(w);
    const wPx = sq ? Math.min(Math.min(rawW, rawH), canvasW) : Math.min(rawW, canvasW);
    const hPx = sq ? wPx : Math.min(rawH, canvasH);
    const availX = Math.max(0, canvasW - wPx), availY = Math.max(0, canvasH - hPx);
    return { wPx, hPx, availX, availY, posX: w.x * availX, posY: w.y * availY };
}

function renderCanvas() {
    const area = $("controls-area");
    if (!area) return;
    area.classList.toggle("edit-mode", isEditMode);
    area.innerHTML = "";

    const rect = area.getBoundingClientRect();
    const canvasW = Math.max(1, rect.width), canvasH = Math.max(1, rect.height);
    const layout = getActiveLayout();

    if (layout.widgets.length === 0) {
        const empty = el("div", "empty-canvas-hint");
        empty.innerHTML = isEditMode
            ? `<div>Layout "${escapeHtml(layout.name)}" has no widgets.</div><div>Use <strong>+ Add</strong> below to add buttons, pads, sticks, or triggers.</div>`
            : `<div>Layout "${escapeHtml(layout.name)}" is empty. Click <strong>Edit</strong> to add widgets.</div>`;
        area.appendChild(empty);
        return;
    }

    layout.widgets.forEach((widget) => {
        const box = computeWidgetRect(widget, canvasW, canvasH);
        const host = el("div", "widget-host" + (isEditMode ? " editing" : "") + (isEditMode && selectedWidgetId === widget.id ? " selected" : ""));
        host.dataset.widgetId = widget.id;
        Object.assign(host.style, { left: `${box.posX}px`, top: `${box.posY}px`, width: `${box.wPx}px`, height: `${box.hPx}px` });

        const inner = el("div", "widget-inner");
        host.appendChild(inner);
        mountWidgetContent(inner, widget, box.wPx, box.hPx, !isEditMode);
        if (isEditMode) attachEditControls(host, widget, box, canvasW, canvasH);
        area.appendChild(host);
    });
}

function bindPointerDrag(target, onMoveCb, onEndCb) {
    target.addEventListener("pointerdown", (e) => {
        if (target.classList.contains("widget-host") && e.target.closest(".widget-handle")) return;
        e.preventDefault(); e.stopPropagation();
        target.setPointerCapture(e.pointerId);
        const sx = e.clientX, sy = e.clientY;
        const cleanup = (ev) => {
            if (ev.pointerId !== e.pointerId) return;
            target.removeEventListener("pointermove", onMove);
            target.removeEventListener("pointerup", cleanup);
            target.removeEventListener("pointercancel", cleanup);
            onEndCb(ev);
        };
        const onMove = (ev) => {
            if (ev.pointerId === e.pointerId) onMoveCb(ev.clientX - sx, ev.clientY - sy);
        };
        target.addEventListener("pointermove", onMove);
        target.addEventListener("pointerup", cleanup);
        target.addEventListener("pointercancel", cleanup);
    });
}

function attachEditControls(host, widget, box, canvasW, canvasH) {
    host.appendChild(el("div", "widget-edit-badge", widgetDisplayLabel(widget)));

    let moved = false;
    const initX = widget.x, initY = widget.y;
    host.addEventListener("pointerdown", (e) => {
        if (e.target.closest(".widget-handle")) return;
        selectedWidgetId = widget.id;
        document.querySelectorAll(".widget-host").forEach((n) => n.classList.toggle("selected", n.dataset.widgetId === widget.id));
        isDraggingInEditor = true; moved = false;
    });
    bindPointerDrag(host, (dx, dy) => {
        if (Math.hypot(dx, dy) > 2) moved = true;
        widget.x = box.availX > 1 ? clamp((initX * box.availX + dx) / box.availX, 0, 1) : initX;
        widget.y = box.availY > 1 ? clamp((initY * box.availY + dy) / box.availY, 0, 1) : initY;
        host.style.left = `${widget.x * box.availX}px`;
        host.style.top = `${widget.y * box.availY}px`;
    }, () => {
        isDraggingInEditor = false;
        if (moved) commitLayoutsDocument(() => {}, { reRender: true }); else renderCanvas();
        if (pendingRemoteDoc) { const d = pendingRemoteDoc; pendingRemoteDoc = null; applyIncomingDocument(d); }
    });

    if (selectedWidgetId !== widget.id) return;

    const mkHandle = (cls, label, title, onClick) => {
        const b = el("button", `widget-handle ${cls}`, label);
        b.title = title;
        if (onClick) b.onclick = (e) => { e.stopPropagation(); onClick(); };
        host.appendChild(b);
        return b;
    };
    mkHandle("widget-handle-config", "⚙", "Configure Widget", () => openWidgetConfigModal(widget.id));
    mkHandle("widget-handle-delete", "✕", "Delete Widget", () => {
        contributions.delete(widget.id); recomputeAndSendState();
        commitLayoutsDocument((doc) => {
            const a = doc.layouts.find((l) => l.id === doc.activeLayoutId);
            if (a) a.widgets = a.widgets.filter((w) => w.id !== widget.id);
        });
        selectedWidgetId = null;
    });

    const res = mkHandle("widget-handle-resize", "⤢", "Drag to Resize", null);
    let origW = widget.widthRatio, origH = widget.heightRatio;
    res.addEventListener("pointerdown", () => { isDraggingInEditor = true; origW = widget.widthRatio; origH = widget.heightRatio; });
    bindPointerDrag(res, (dx, dy) => {
        const refH = Math.max(1, Math.min(canvasH, canvasW / 2.25));
        const dW = dx / refH, dH = dy / refH;
        const next = keepsSquareAspect(widget)
            ? clampWidget({ ...widget, widthRatio: origH + (dW + dH) * 0.5, heightRatio: origH + (dW + dH) * 0.5 })
            : clampWidget({ ...widget, widthRatio: origW + dW, heightRatio: origH + dH });
        Object.assign(widget, next);
        const nb = computeWidgetRect(widget, canvasW, canvasH);
        Object.assign(host.style, { left: `${nb.posX}px`, top: `${nb.posY}px`, width: `${nb.wPx}px`, height: `${nb.hPx}px` });
    }, () => { isDraggingInEditor = false; commitLayoutsDocument(() => {}, { reRender: true }); });
}

// ===================== 5 Custom Widget Renderers =====================

function canvasPt(canvas, e) {
    const r = canvas.getBoundingClientRect();
    return { x: (e.clientX - r.left) * (canvas.width / Math.max(1, r.width)), y: (e.clientY - r.top) * (canvas.height / Math.max(1, r.height)) };
}

function drawCanvasTrail(ctx, ox, oy, trail, color) {
    if (trail.length < 2) return;
    ctx.save();
    ctx.beginPath();
    ctx.moveTo(ox + trail[0].x, oy + trail[0].y);
    for (let i = 1; i < trail.length; i++) ctx.lineTo(ox + trail[i].x, oy + trail[i].y);
    ctx.strokeStyle = color; ctx.lineWidth = 2.8; ctx.lineCap = "round"; ctx.stroke();
    ctx.restore();
}

function mountWidgetContent(container, config, wPx, hPx, enabled) {
    if (config.type === "single_button") mountSingleButton(container, config, wPx, hPx, enabled);
    else if (config.type === "four_button") mountPad(container, config, wPx, hPx, enabled, false);
    else if (config.type === "dpad") mountPad(container, config, wPx, hPx, enabled, true);
    else if (config.type === "analog_stick") mountAnalogStick(container, config, wPx, enabled);
    else if (config.type === "shoulder_group") mountShoulderGroup(container, config, wPx, hPx, enabled);
}

function mountSingleButton(container, config, wPx, hPx, enabled) {
    const def = INPUT_DEFS[config.input] || { color: "#81D4FA", shortLabel: "BTN", mask: 0 };
    const lbl = config.label?.trim() || def.shortLabel || "BTN";
    const btn = el("button", `single-btn shape-${config.shape}`, lbl);
    btn.type = "button";
    btn.style.fontSize = `${clamp(Math.min(wPx, hPx) * (lbl.length > 3 ? 0.24 : 0.36), 10, 24)}px`;
    btn.style.borderColor = `${def.color}AA`;

    if (enabled && config.input) {
        const ptrs = new Set();
        const sync = () => {
            const p = ptrs.size > 0;
            btn.classList.toggle("pressed", p);
            btn.style.backgroundColor = p ? `${def.color}55` : "#242432";
            btn.style.borderColor = p ? def.color : `${def.color}AA`;
            btn.style.boxShadow = p ? `0 0 14px ${def.color}66` : "none";
            setWidgetContribution(config.id, inputContrib(config.input, p, 1.0));
        };
        btn.addEventListener("pointerdown", (e) => { e.preventDefault(); ptrs.add(e.pointerId); btn.setPointerCapture(e.pointerId); vibrate(12); sync(); });
        const rel = (e) => { if (ptrs.delete(e.pointerId)) sync(); };
        btn.addEventListener("pointerup", rel); btn.addEventListener("pointercancel", rel);
    }
    container.appendChild(btn);
}

const slotVec = (s) => ({ top: { x: 0, y: -1 }, right: { x: 1, y: 0 }, bottom: { x: 0, y: 1 }, left: { x: -1, y: 0 } }[s]);
const isOpp = (a, b) => (a === "top" && b === "bottom") || (a === "bottom" && b === "top") || (a === "left" && b === "right") || (a === "right" && b === "left");

function addDpadSlot(list, slot) {
    if (list.includes(slot)) return false;
    for (let i = list.length - 1; i >= 0; i--) if (isOpp(list[i], slot)) list.splice(i, 1);
    while (list.length >= 2) list.shift();
    list.push(slot);
    return true;
}

function mountPad(container, config, wPx, hPx, enabled, isDpad) {
    const entries = ["top", "right", "bottom", "left"].map((slot) => ({ slot, inputId: config.slots?.[slot] || null })).filter((e) => e.inputId && INPUT_DEFS[e.inputId]);
    const isGlide = config.mode !== "tap";
    const canvas = el("canvas", "pad-canvas");
    canvas.width = Math.max(60, Math.round(wPx)); canvas.height = Math.max(60, Math.round(hPx));
    const ctx = canvas.getContext("2d"), w = canvas.width, h = canvas.height, size = Math.min(w, h);
    const mid = { x: w / 2, y: h / 2 };
    let pivot = { ...mid }, isTouching = false, ptrId = null, activeSlots = new Set(), trail = [], downAt = 0, peak = new Set(), clearTmr = null;

    const nearest = (ox, oy, px, py, dz) => {
        const dx = px - ox, dy = py - oy, dist = Math.hypot(dx, dy);
        if (dist < dz || entries.length === 0) return null;
        if (entries.length === 1) return entries[0].slot;
        let best = null, bestDot = -Infinity;
        for (const { slot } of entries) {
            const v = slotVec(slot), dot = (dx * v.x + dy * v.y) / dist;
            if (dot > bestDot) { bestDot = dot; best = slot; }
        }
        return best;
    };

    const hit8 = (ox, oy, px, py) => {
        const dx = px - ox, dy = py - oy;
        if (Math.hypot(dx, dy) < size * 0.08) return [];
        const d = (Math.atan2(dy, dx) * 180) / Math.PI;
        const cand = d >= -22.5 && d < 22.5 ? ["right"] : d >= 22.5 && d < 67.5 ? ["right", "bottom"]
            : d >= 67.5 && d < 112.5 ? ["bottom"] : d >= 112.5 && d < 157.5 ? ["bottom", "left"]
            : d >= 157.5 || d < -157.5 ? ["left"] : d >= -157.5 && d < -112.5 ? ["left", "top"]
            : d >= -112.5 && d < -67.5 ? ["top"] : ["top", "right"];
        const avail = new Set(entries.map((e) => e.slot));
        return cand.filter((s) => avail.has(s));
    };

    const emit = (slotsSet) => {
        let m = { ...ZERO_CONTRIB };
        for (const e of entries) if (slotsSet.has(e.slot)) m = mergeContribs(m, inputContrib(e.inputId, true, 1.0));
        setWidgetContribution(config.id, m);
    };

    function draw() {
        ctx.clearRect(0, 0, w, h);
        const cx = isGlide && isTouching ? pivot.x : mid.x, cy = isGlide && isTouching ? pivot.y : mid.y;
        const hd = Math.max(w, h) * 1.6;
        for (const { slot, inputId } of entries) {
            if (!activeSlots.has(slot)) continue;
            ctx.beginPath(); ctx.moveTo(cx, cy);
            if (slot === "top") { ctx.lineTo(cx - hd, cy - hd); ctx.lineTo(cx + hd, cy - hd); }
            else if (slot === "right") { ctx.lineTo(cx + hd, cy - hd); ctx.lineTo(cx + hd, cy + hd); }
            else if (slot === "bottom") { ctx.lineTo(cx + hd, cy + hd); ctx.lineTo(cx - hd, cy + hd); }
            else { ctx.lineTo(cx - hd, cy + hd); ctx.lineTo(cx - hd, cy - hd); }
            ctx.closePath();
            ctx.fillStyle = isDpad ? "rgba(0, 230, 118, 0.35)" : `${INPUT_DEFS[inputId].color}55`;
            ctx.fill();
        }
        ctx.save(); ctx.strokeStyle = isTouching ? "#6C728A" : "#383A48"; ctx.lineWidth = 1.8; ctx.setLineDash([6, 5]);
        ctx.beginPath(); ctx.moveTo(cx - hd, cy - hd); ctx.lineTo(cx + hd, cy + hd); ctx.moveTo(cx - hd, cy + hd); ctx.lineTo(cx + hd, cy - hd); ctx.stroke();
        ctx.restore();
        if (isGlide) drawCanvasTrail(ctx, cx, cy, trail, isDpad ? "rgba(0, 230, 118, 0.75)" : "rgba(255, 255, 255, 0.85)");
        ctx.beginPath(); ctx.arc(cx, cy, 6, 0, Math.PI * 2);
        ctx.fillStyle = isTouching ? (isDpad ? "#00E676" : "#4A90E2") : "#44475A"; ctx.fill();

        const lr = size * 0.32, hr = Math.max(14, size * 0.11), fs = clamp(size * 0.105, 11, 22);
        ctx.font = `bold ${fs}px sans-serif`; ctx.textAlign = "center"; ctx.textBaseline = "middle";
        for (const { slot, inputId } of entries) {
            const def = INPUT_DEFS[inputId], v = slotVec(slot), lx = mid.x + v.x * lr, ly = mid.y + v.y * lr, act = activeSlots.has(slot);
            if (act) {
                const hc = isDpad ? "#00E676" : def.color;
                ctx.beginPath(); ctx.arc(lx, ly, hr, 0, Math.PI * 2);
                ctx.fillStyle = `${hc}38`; ctx.fill(); ctx.lineWidth = 2; ctx.strokeStyle = hc; ctx.stroke();
            }
            ctx.fillStyle = act ? "#FFFFFF" : (isDpad ? "#A5AAB8" : def.color);
            ctx.fillText(def.shortLabel, lx, ly);
        }
    }

    if (enabled) {
        if (isGlide) {
            canvas.addEventListener("pointerdown", (e) => {
                e.preventDefault(); if (clearTmr) clearTimeout(clearTmr);
                ptrId = e.pointerId; canvas.setPointerCapture(e.pointerId);
                pivot = canvasPt(canvas, e); isTouching = true; downAt = Date.now(); trail = [{ x: 0, y: 0 }];
                activeSlots = new Set(); peak = new Set(); emit(activeSlots); draw();
            });
            canvas.addEventListener("pointermove", (e) => {
                if (e.pointerId !== ptrId) return;
                e.preventDefault();
                const pt = canvasPt(canvas, e);
                trail.push({ x: pt.x - pivot.x, y: pt.y - pivot.y }); if (trail.length > 20) trail.shift();
                const next = isDpad ? (Math.hypot(pt.x - pivot.x, pt.y - pivot.y) < 6 ? new Set() : new Set(hit8(pivot.x, pivot.y, pt.x, pt.y))) : (() => { const s = nearest(pivot.x, pivot.y, pt.x, pt.y, 6); return s ? new Set([s]) : new Set(); })();
                next.forEach((s) => peak.add(s));
                if ([...activeSlots].sort().join() !== [...next].sort().join()) { activeSlots = next; if (next.size) vibrate(10); emit(next); }
                draw();
            });
            const rel = (e) => {
                if (e.pointerId !== ptrId) return;
                ptrId = null; isTouching = false;
                if (Date.now() - downAt < 150 && peak.size > 0) {
                    activeSlots = new Set(peak); emit(activeSlots); draw();
                    setTimeout(() => emit(new Set()), 50);
                    clearTmr = setTimeout(() => { activeSlots = new Set(); trail = []; draw(); }, 260);
                } else { activeSlots = new Set(); trail = []; emit(activeSlots); draw(); }
            };
            canvas.addEventListener("pointerup", rel); canvas.addEventListener("pointercancel", rel);
        } else {
            const ptrMap = new Map();
            const syncTap = () => {
                isTouching = ptrMap.size > 0;
                const comb = [];
                for (const list of ptrMap.values()) for (const s of list) if (isDpad) addDpadSlot(comb, s); else if (!comb.includes(s)) comb.push(s);
                const next = new Set(comb);
                if ([...activeSlots].sort().join() !== [...next].sort().join()) { activeSlots = next; if (next.size) vibrate(10); emit(next); }
                draw();
            };
            canvas.addEventListener("pointerdown", (e) => {
                e.preventDefault(); canvas.setPointerCapture(e.pointerId);
                const pt = canvasPt(canvas, e);
                ptrMap.set(e.pointerId, isDpad ? hit8(mid.x, mid.y, pt.x, pt.y) : [nearest(mid.x, mid.y, pt.x, pt.y, 2)].filter(Boolean));
                syncTap();
            });
            const relTap = (e) => { if (ptrMap.delete(e.pointerId)) syncTap(); };
            canvas.addEventListener("pointerup", relTap); canvas.addEventListener("pointercancel", relTap);
        }
    }
    draw(); container.appendChild(canvas);
}

function mountAnalogStick(container, config, wPx, enabled) {
    const stick = el("div", "analog-widget"), nubSize = Math.max(28, wPx * 0.41);
    const nub = el("div", "analog-nub", config.label?.trim() || (config.stickSide === "left" ? "LS" : "RS"));
    Object.assign(nub.style, { width: `${nubSize}px`, height: `${nubSize}px`, fontSize: `${clamp(nubSize * 0.28, 10, 18)}px` });
    stick.appendChild(nub);

    const dblDef = config.doubleTapAction ? INPUT_DEFS[config.doubleTapAction] : null;
    const badgeEl = dblDef ? el("div", "analog-double-badge", `2×${dblDef.shortLabel}`) : null;
    if (badgeEl) stick.appendChild(badgeEl);

    if (enabled) {
        let ptrId = null, lastDown = 0, dblOn = false, dblAt = 0, axis = { x: 0, y: 0 };
        const maxR = Math.max(10, (wPx - nubSize) / 2), dz = maxR * 0.10;
        const emit = () => {
            const c = { ...ZERO_CONTRIB, [config.stickSide === "left" ? "lx" : "rx"]: axis.x, [config.stickSide === "left" ? "ly" : "ry"]: axis.y };
            setWidgetContribution(config.id, dblDef && dblOn ? mergeContribs(c, inputContrib(dblDef.id, true, 1.0)) : c);
        };
        const setDbl = (v) => { dblOn = v; nub.classList.toggle("double-active", v); badgeEl?.classList.toggle("active", v); };
        const move = (cx, cy) => {
            const r = stick.getBoundingClientRect(), dx = cx - (r.left + r.width / 2), dy = cy - (r.top + r.height / 2), d = Math.hypot(dx, dy), cd = Math.min(d, maxR);
            nub.style.transform = d > 0 ? `translate(${(dx / d) * cd}px, ${(dy / d) * cd}px)` : "translate(0px, 0px)";
            axis = d >= dz ? { x: (dx / d) * (cd / maxR), y: (dy / d) * (cd / maxR) } : { x: 0, y: 0 };
            emit();
        };
        stick.addEventListener("pointerdown", (e) => {
            e.preventDefault(); ptrId = e.pointerId; stick.setPointerCapture(e.pointerId);
            const now = Date.now();
            if (dblDef && now - lastDown <= 320) { setDbl(true); dblAt = now; lastDown = 0; vibrate(14); } else lastDown = now;
            move(e.clientX, e.clientY);
        });
        stick.addEventListener("pointermove", (e) => { if (e.pointerId === ptrId) { e.preventDefault(); move(e.clientX, e.clientY); } });
        const rel = (e) => {
            if (e.pointerId !== ptrId) return;
            ptrId = null; nub.style.transform = "translate(0px, 0px)"; axis = { x: 0, y: 0 };
            if (dblOn) {
                const held = Date.now() - dblAt;
                if (held < 70) { emit(); setTimeout(() => { setDbl(false); emit(); }, 70 - held); return; }
                setDbl(false);
            }
            emit();
        };
        stick.addEventListener("pointerup", rel); stick.addEventListener("pointercancel", rel);
    }
    container.appendChild(stick);
}

function mountShoulderGroup(container, config, wPx, hPx, enabled) {
    const canvas = el("canvas", "shoulder-canvas");
    canvas.width = Math.max(80, Math.round(wPx)); canvas.height = Math.max(32, Math.round(hPx));
    const ctx = canvas.getContext("2d"), width = canvas.width, height = canvas.height;
    const isL = config.shoulderSide === "left", isGlide = config.mode !== "tap", bumpId = isL ? "LB" : "RB", trigId = isL ? "LT" : "RT";
    let pivot = { x: width / 2, y: height / 2 }, isTouching = false, bmp = false, trig = 0, trail = [], clearTmr = null;

    const emit = () => setWidgetContribution(config.id, { ...ZERO_CONTRIB, buttons: bmp ? INPUT_DEFS[bumpId].mask : 0, lt: isL ? trig : 0, rt: !isL ? trig : 0 });

    function draw() {
        ctx.clearRect(0, 0, width, height);
        const px = isGlide && isTouching ? pivot.x : width / 2;
        const lOn = isL ? trig > 0 : bmp, rOn = isL ? bmp : trig > 0;
        ctx.fillStyle = lOn ? (isL ? "rgba(255, 152, 0, 0.16)" : "rgba(238, 238, 238, 0.45)") : "rgba(238, 238, 238, 0.07)";
        ctx.fillRect(0, 0, px, height);
        ctx.fillStyle = rOn ? (!isL ? "rgba(255, 152, 0, 0.16)" : "rgba(160, 160, 160, 0.45)") : "rgba(160, 160, 160, 0.04)";
        ctx.fillRect(px, 0, width - px, height);
        if (trig > 0.005) {
            const zw = isL ? px : width - px, fw = zw * trig;
            ctx.fillStyle = `rgba(255, 152, 0, ${0.25 + trig * 0.55})`;
            ctx.fillRect(isL ? px - fw : px, 0, fw, height);
        }
        ctx.save(); ctx.strokeStyle = isTouching ? "#6C728A" : "#383A48"; ctx.lineWidth = 2; ctx.setLineDash([6, 5]);
        ctx.beginPath(); ctx.moveTo(px, 0); ctx.lineTo(px, height); ctx.stroke(); ctx.restore();
        if (isGlide) {
            drawCanvasTrail(ctx, pivot.x, pivot.y, trail, "rgba(255, 255, 255, 0.8)");
            ctx.beginPath(); ctx.arc(px, isTouching ? pivot.y : height / 2, 5, 0, Math.PI * 2);
            ctx.fillStyle = isTouching ? "#FF9800" : "#44475A"; ctx.fill();
        }
        ctx.font = `bold ${clamp(height * 0.28, 11, 18)}px sans-serif`; ctx.textAlign = "center"; ctx.textBaseline = "middle";
        const tLbl = isGlide && trig > 0.01 ? `${trigId} ${Math.round(trig * 100)}%` : trigId;
        ctx.fillStyle = lOn ? "#FFFFFF" : (isL ? "#FFB74D" : "#B0B5C4");
        ctx.fillText(isL ? tLbl : bumpId, px / 2, height / 2);
        ctx.fillStyle = rOn ? "#FFFFFF" : (!isL ? "#FFB74D" : "#B0B5C4");
        ctx.fillText(isL ? bumpId : tLbl, px + (width - px) / 2, height / 2);
    }

    if (enabled) {
        if (!isGlide) {
            const ptrs = new Map();
            const half = (e) => (e.clientX - canvas.getBoundingClientRect().left) < canvas.getBoundingClientRect().width / 2 ? "L" : "R";
            const sync = () => {
                let nb = false, nt = false;
                for (const h of ptrs.values()) if (isL) { if (h === "L") nt = true; else nb = true; } else { if (h === "L") nb = true; else nt = true; }
                bmp = nb; trig = nt ? 1.0 : 0.0; isTouching = ptrs.size > 0; emit(); draw();
            };
            canvas.addEventListener("pointerdown", (e) => { e.preventDefault(); canvas.setPointerCapture(e.pointerId); ptrs.set(e.pointerId, half(e)); vibrate(10); sync(); });
            canvas.addEventListener("pointermove", (e) => { if (ptrs.has(e.pointerId)) { e.preventDefault(); const h = half(e); if (ptrs.get(e.pointerId) !== h) { ptrs.set(e.pointerId, h); sync(); } } });
            const rel = (e) => { if (ptrs.delete(e.pointerId)) sync(); };
            canvas.addEventListener("pointerup", rel); canvas.addEventListener("pointercancel", rel);
        } else {
            let ptrId = null, downAt = 0, pB = false, pT = 0;
            const pullR = Math.max(width * 0.35, 24);
            canvas.addEventListener("pointerdown", (e) => {
                e.preventDefault(); if (clearTmr) clearTimeout(clearTmr);
                ptrId = e.pointerId; canvas.setPointerCapture(e.pointerId);
                pivot = canvasPt(canvas, e); isTouching = true; downAt = Date.now();
                bmp = false; trig = 0; pB = false; pT = 0; trail = [{ x: 0, y: 0 }]; emit(); draw();
            });
            canvas.addEventListener("pointermove", (e) => {
                if (e.pointerId !== ptrId) return;
                e.preventDefault();
                const pt = canvasPt(canvas, e), dx = pt.x - pivot.x;
                trail.push({ x: dx, y: pt.y - pivot.y }); if (trail.length > 20) trail.shift();
                const inw = isL ? dx > 5 : dx < -5, outw = isL ? dx < -5 : dx > 5;
                const nb = inw, nt = outw ? clamp((Math.abs(dx) - 5) / pullR, 0.05, 1.0) : 0;
                if (nb) pB = true; if (nt > pT) pT = nt;
                if (nb !== bmp || Math.abs(nt - trig) > 0.01) { if (nb && !bmp) vibrate(10); bmp = nb; trig = nt; emit(); }
                draw();
            });
            const rel = (e) => {
                if (e.pointerId !== ptrId) return;
                ptrId = null; isTouching = false;
                if (Date.now() - downAt < 150 && (pB || pT > 0)) {
                    bmp = pB; trig = pT > 0 ? Math.max(0.85, pT) : 0; emit(); draw();
                    setTimeout(() => setWidgetContribution(config.id, { ...ZERO_CONTRIB }), 50);
                    clearTmr = setTimeout(() => { bmp = false; trig = 0; trail = []; draw(); }, 300);
                } else { bmp = false; trig = 0; trail = []; emit(); draw(); }
            };
            canvas.addEventListener("pointerup", rel); canvas.addEventListener("pointercancel", rel);
        }
    }
    draw(); container.appendChild(canvas);
}

// ===================== Modals: Add / Configure / Layouts / Reset =====================

const escapeHtml = (s) => String(s).replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");

function openModal(renderFn) {
    const backdrop = $("modal-backdrop"), card = $("modal-card");
    if (!backdrop || !card) return;
    card.innerHTML = "";
    renderFn(card);
    backdrop.classList.remove("hidden");
}
const closeModal = () => $("modal-backdrop")?.classList.add("hidden");

function modalFrame(card, title, onClose = closeModal) {
    card.innerHTML = `<div class="modal-header"><div class="modal-title">${escapeHtml(title)}</div><button class="modal-close" id="m-close">✕</button></div>`;
    card.querySelector("#m-close").onclick = onClose;
    const body = el("div", "modal-section");
    body.style.gap = "12px";
    card.appendChild(body);
    return body;
}

function chipRow(options, selected, onPick) {
    const row = el("div", "chip-row");
    options.forEach(([val, lbl]) => {
        const c = el("button", `chip ${selected === val ? "selected" : ""}`, lbl);
        c.onclick = () => onPick(val);
        row.appendChild(c);
    });
    return row;
}

function addSection(parent, title, hint) {
    const sec = el("div", "modal-section");
    sec.appendChild(el("div", "modal-label", title));
    if (hint) sec.appendChild(el("div", "modal-hint", hint));
    parent.appendChild(sec);
    return sec;
}

function openAddWidgetModal() {
    openModal((card) => {
        const body = modalFrame(card, "Add Widget");
        const grid = el("div", "modal-grid-2");
        WIDGET_META.forEach((m) => {
            const b = el("button", "widget-type-card");
            b.innerHTML = `<strong>${m.name}</strong><span>${m.desc}</span>`;
            b.onclick = () => {
                const nw = createTemplateWidget(m.type);
                commitLayoutsDocument((doc) => doc.layouts.find((l) => l.id === doc.activeLayoutId)?.widgets.push(nw));
                selectedWidgetId = nw.id;
                renderCanvas();
                openWidgetConfigModal(nw.id);
            };
            grid.appendChild(b);
        });
        body.appendChild(grid);
    });
}

function buildInputGrid(selectedId, allowNone, onPick) {
    const grid = el("div", "input-picker-grid");
    if (allowNone) {
        const none = el("button", `chip ${selectedId === null ? "selected" : ""}`, "None");
        none.onclick = () => onPick(null);
        grid.appendChild(none);
    }
    INPUT_ORDER.forEach((id) => {
        const d = INPUT_DEFS[id], b = el("button", `chip ${selectedId === id ? "selected" : ""}`, d.shortLabel === id ? id : `${d.shortLabel} (${id})`);
        b.style.borderColor = selectedId === id ? "#82B1FF" : `${d.color}66`;
        b.onclick = () => onPick(id);
        grid.appendChild(b);
    });
    return grid;
}

function openWidgetConfigModal(widgetId) {
    const orig = getActiveLayout().widgets.find((w) => w.id === widgetId);
    if (!orig) return;
    const draft = JSON.parse(JSON.stringify(orig));

    function renderForm(card) {
        const typeName = WIDGET_META.find((m) => m.type === draft.type)?.name || draft.type;
        const body = modalFrame(card, `Configure ${typeName}`);

        if (draft.type === "single_button" || draft.type === "analog_stick") {
            const sec = addSection(body, "Label");
            const inp = el("input", "text-input");
            inp.type = "text"; inp.value = draft.label || "";
            inp.placeholder = draft.type === "single_button" ? (INPUT_DEFS[draft.input]?.shortLabel || "BTN") : (draft.stickSide === "left" ? "LS" : "RS");
            inp.oninput = () => { draft.label = inp.value; };
            sec.appendChild(inp);
        }

        if (draft.type === "single_button") {
            addSection(body, "Shape").appendChild(chipRow([["circle", "Circle"], ["square", "Square"], ["rectangle", "Rectangle"]], draft.shape, (val) => {
                draft.shape = val;
                if (val === "rectangle" && draft.widthRatio <= draft.heightRatio * 1.1) draft.widthRatio = Math.min(0.6, draft.heightRatio * 1.8);
                renderForm(card);
            }));
            addSection(body, "Assigned Input").appendChild(buildInputGrid(draft.input, false, (chosen) => {
                draft.input = chosen;
                if (!draft.label || Object.values(INPUT_DEFS).some((d) => d.shortLabel === draft.label)) draft.label = INPUT_DEFS[chosen]?.shortLabel || "";
                renderForm(card);
            }));
        }

        if (draft.type === "four_button" || draft.type === "dpad" || draft.type === "shoulder_group") {
            addSection(body, "Interaction Mode").appendChild(chipRow([
                ["tap", "Tap (Simple Press)"],
                ["glide", draft.type === "shoulder_group" ? "Glide (Analog Trigger 0..1)" : "Glide (Drag / Sweep)"],
            ], draft.mode, (v) => { draft.mode = v; renderForm(card); }));
        }

        if (draft.type === "four_button" || draft.type === "dpad") {
            const grid = el("div", "modal-grid-2");
            [["top", "Top"], ["right", "Right"], ["bottom", "Bottom"], ["left", "Left"]].forEach(([k, nm]) => {
                const cur = draft.slots[k], b = el("button", "widget-type-card");
                b.innerHTML = `<strong>${nm}: ${cur ? (INPUT_DEFS[cur]?.shortLabel || cur) : "Unassigned"}</strong><span>Tap to assign or clear</span>`;
                b.onclick = () => openModal((c2) => {
                    const b2 = modalFrame(c2, `Slot: ${nm}`, () => openModal(renderForm));
                    b2.appendChild(buildInputGrid(cur, true, (chosen) => { draft.slots[k] = chosen; openModal(renderForm); }));
                });
                grid.appendChild(b);
            });
            addSection(body, "Directional Slots (1 to 4 Buttons)").appendChild(grid);
        }

        if (draft.type === "analog_stick") {
            addSection(body, "Stick Side").appendChild(chipRow([["left", "Left Stick (LS)"], ["right", "Right Stick (RS)"]], draft.stickSide, (v) => {
                draft.stickSide = v;
                if (draft.label === "LS" || draft.label === "RS" || !draft.label) draft.label = v === "left" ? "LS" : "RS";
                renderForm(card);
            }));
            addSection(body, "2-Clicks & Hold Action", "Double-tap and hold while still moving the stick (e.g. RT to shoot while aiming, or L3/R3).")
                .appendChild(buildInputGrid(draft.doubleTapAction, true, (c) => { draft.doubleTapAction = c; renderForm(card); }));
        }

        if (draft.type === "shoulder_group") {
            addSection(body, "Shoulder Pair").appendChild(chipRow([["left", "Left (LT / LB)"], ["right", "Right (RB / RT)"]], draft.shoulderSide, (v) => { draft.shoulderSide = v; renderForm(card); }));
        }

        const footer = el("div", "modal-footer");
        footer.innerHTML = `<button class="toolbar-btn warn" id="cfg-del" style="margin-right:auto;">Delete</button><button class="toolbar-btn" id="cfg-can">Cancel</button><button class="toolbar-btn primary" id="cfg-sav">Save</button>`;
        card.appendChild(footer);
        footer.querySelector("#cfg-can").onclick = closeModal;
        footer.querySelector("#cfg-del").onclick = () => {
            contributions.delete(widgetId); recomputeAndSendState();
            commitLayoutsDocument((d) => { const a = d.layouts.find((l) => l.id === d.activeLayoutId); if (a) a.widgets = a.widgets.filter((w) => w.id !== widgetId); });
            selectedWidgetId = null; closeModal();
        };
        footer.querySelector("#cfg-sav").onclick = () => {
            const clamped = clampWidget(draft);
            commitLayoutsDocument((d) => { const a = d.layouts.find((l) => l.id === d.activeLayoutId); if (a) a.widgets = a.widgets.map((w) => (w.id === widgetId ? clamped : w)); });
            closeModal();
        };
    }
    openModal(renderForm);
}

function openLayoutsModal() {
    openModal((card) => {
        const body = modalFrame(card, "Layouts (Saved on Host)");
        const createSec = addSection(body, "Create New Layout");
        createSec.insertAdjacentHTML("beforeend", `<div style="display:flex;gap:6px;flex-wrap:wrap;"><input type="text" id="new-layout-name" class="text-input" placeholder="e.g. FPS Claw, Racing, Minimal" style="flex:1;min-width:160px;"><button class="toolbar-btn primary" id="btn-copy">+ Copy Current</button><button class="toolbar-btn" id="btn-blank">+ Blank</button></div>`);
        const list = el("div", "modal-section"); list.style.gap = "8px";
        addSection(body, "Saved Layouts").appendChild(list);

        const footer = el("div", "modal-footer");
        footer.innerHTML = `<button class="toolbar-btn" id="btn-pull" style="margin-right:auto;">🔄 Pull from Host</button><button class="toolbar-btn success" id="btn-done">Close</button>`;
        card.appendChild(footer);
        footer.querySelector("#btn-done").onclick = closeModal;
        footer.querySelector("#btn-pull").onclick = async () => { fetchLayoutsFromHost(); openLayoutsModal(); };

        const makeLayout = (blank) => {
            const nm = card.querySelector("#new-layout-name").value.trim() || `${blank ? "Blank" : "Layout"} ${layoutsDoc.layouts.length + 1}`;
            const nl = { id: genId("layout"), name: nm, widgets: blank ? [] : getActiveLayout().widgets.map((w) => ({ ...JSON.parse(JSON.stringify(w)), id: genId("w") })) };
            commitLayoutsDocument((doc) => { doc.layouts.push(nl); doc.activeLayoutId = nl.id; });
            openLayoutsModal();
        };
        card.querySelector("#btn-copy").onclick = () => makeLayout(false);
        card.querySelector("#btn-blank").onclick = () => makeLayout(true);

        layoutsDoc.layouts.forEach((l) => {
            const act = l.id === layoutsDoc.activeLayoutId;
            const row = el("div", `layout-row ${act ? "active" : ""}`);
            row.innerHTML = `<div class="layout-row-info"><div class="layout-row-title">${escapeHtml(l.name)} ${act ? "• ACTIVE" : ""}</div><div class="layout-row-sub">${l.widgets.length} widgets</div></div><div class="layout-row-actions"><button class="mini-btn" data-act="rename">Rename</button><button class="mini-btn" data-act="reset">Reset</button>${layoutsDoc.layouts.length > 1 ? `<button class="mini-btn danger" data-act="delete">Delete</button>` : ""}</div>`;
            row.querySelector(".layout-row-info").onclick = () => { clearAllContributions(); commitLayoutsDocument((d) => { d.activeLayoutId = l.id; }); openLayoutsModal(); };
            row.querySelector('[data-act="rename"]').onclick = () => openModal((c2) => {
                const b2 = modalFrame(c2, "Rename Layout", openLayoutsModal);
                b2.innerHTML = `<input type="text" id="ren-in" class="text-input" value="${escapeHtml(l.name)}">`;
                const f2 = el("div", "modal-footer"); f2.innerHTML = `<button class="toolbar-btn" id="r-c">Cancel</button><button class="toolbar-btn primary" id="r-s">Save</button>`;
                c2.appendChild(f2);
                f2.querySelector("#r-c").onclick = openLayoutsModal;
                f2.querySelector("#r-s").onclick = () => {
                    const nm = b2.querySelector("#ren-in").value.trim();
                    if (nm) commitLayoutsDocument((d) => { const t = d.layouts.find((x) => x.id === l.id); if (t) t.name = nm; });
                    openLayoutsModal();
                };
            });
            row.querySelector('[data-act="reset"]').onclick = () => {
                commitLayoutsDocument((d) => { const t = d.layouts.find((x) => x.id === l.id); if (t) t.widgets = createDefaultWidgets(); });
                openLayoutsModal();
            };
            row.querySelector('[data-act="delete"]')?.addEventListener("click", () => {
                commitLayoutsDocument((d) => {
                    d.layouts = d.layouts.filter((x) => x.id !== l.id);
                    if (d.activeLayoutId === l.id && d.layouts.length) d.activeLayoutId = d.layouts[0].id;
                });
                openLayoutsModal();
            });
            list.appendChild(row);
        });
    });
}

function openResetConfirmModal() {
    const active = getActiveLayout();
    openModal((card) => {
        const body = modalFrame(card, `Reset "${active.name}"?`);
        body.appendChild(el("div", "modal-hint", `This restores all widgets in "${active.name}" back to the default layout configuration.`));
        const footer = el("div", "modal-footer");
        footer.innerHTML = `<button class="toolbar-btn" id="r-cancel">Cancel</button><button class="toolbar-btn warn" id="r-confirm">Reset to Default</button>`;
        card.appendChild(footer);
        footer.querySelector("#r-cancel").onclick = closeModal;
        footer.querySelector("#r-confirm").onclick = () => {
            clearAllContributions();
            commitLayoutsDocument((d) => { const t = d.layouts.find((l) => l.id === d.activeLayoutId); if (t) t.widgets = createDefaultWidgets(); });
            selectedWidgetId = null; closeModal();
        };
    });
}

// ===================== Initialization =====================

window.addEventListener("DOMContentLoaded", () => {
    drawPixelDuck();
    $("layout-picker-btn")?.addEventListener("click", openLayoutsModal);
    $("edit-layout-btn")?.addEventListener("click", () => setEditMode(!isEditMode));
    $("sync-layout-btn")?.addEventListener("click", fetchLayoutsFromHost);
    $("btn-add-widget")?.addEventListener("click", openAddWidgetModal);
    $("btn-reset-layout")?.addEventListener("click", openResetConfirmModal);
    $("btn-open-layouts")?.addEventListener("click", openLayoutsModal);
    $("btn-done-edit")?.addEventListener("click", () => setEditMode(false));

    $("controls-area")?.addEventListener("pointerdown", (e) => {
        if (isEditMode && e.target.id === "controls-area") {
            selectedWidgetId = null;
            document.querySelectorAll(".widget-host.selected").forEach((n) => n.classList.remove("selected"));
        }
    });
    $("modal-backdrop")?.addEventListener("click", (e) => { if (e.target.id === "modal-backdrop") closeModal(); });

    const duckBtn = $("duck-guide-btn");
    if (duckBtn) {
        duckBtn.addEventListener("pointerdown", (e) => { e.preventDefault(); guideOverridePressed = true; recomputeAndSendState(); });
        const rel = () => { if (guideOverridePressed) { guideOverridePressed = false; recomputeAndSendState(); } };
        duckBtn.addEventListener("pointerup", rel); duckBtn.addEventListener("pointercancel", rel);
    }

    $("fullscreen-btn")?.addEventListener("click", () => {
        if (!document.fullscreenElement) document.documentElement.requestFullscreen().catch(() => {});
        else document.exitFullscreen().catch(() => {});
    });

    const area = $("controls-area");
    if (area && typeof ResizeObserver !== "undefined") new ResizeObserver(renderCanvas).observe(area);
    window.addEventListener("resize", renderCanvas);

    updateHeaderUI();
    renderCanvas();
    connectWebSocket();
});
