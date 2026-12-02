mod ble;
mod gui;
mod hotspot;
mod layouts;
mod network;
mod qr;
mod rtc;
mod server;
mod terminal;
mod uinput;

use axum::{
    extract::{
        ws::{Message, WebSocket, WebSocketUpgrade},
        ConnectInfo, Query, State,
    },
    http::{header, HeaderMap, HeaderValue, StatusCode},
    response::{IntoResponse, Response},
};
use clap::Parser;
use futures_util::{SinkExt, StreamExt};
use layouts::{default_layouts_path, delete_layout, delete_macro, load_layouts, save_layouts, upsert_layout, upsert_macro};
use serde::Deserialize;
use serde_json::Value;
use std::collections::HashMap;
use std::net::IpAddr;
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{SystemTime, UNIX_EPOCH};
use tracing::{error, info, warn};
use uinput::{VirtualGamepad, NEUTRAL_REPORT};
use tokio::sync::{broadcast, watch, RwLock};


const CLIENT_COOKIE_NAME: &str = "qt_client_id";
const MAX_RESERVED_SLOTS: usize = 16;

static NEXT_CLIENT_SEQ: AtomicU64 = AtomicU64::new(1);

#[derive(Parser, Debug)]
#[command(name = "quack-troller-server", author, version, about = "Desktop Web Server & Linux Virtual Gamepad for Quack-Troller")]
struct Cli {
    /// Port to listen on
    #[arg(short, long, default_value_t = 8080)]
    port: u16,

    /// Host IP address to bind to
    #[arg(short = 'H', long, default_value = "0.0.0.0")]
    host: String,

    /// Virtual gamepad device name prefix
    #[arg(long, default_value = "Quack-Troller Virtual Pad")]
    name: String,

    /// Built web client (./gradlew :controller:syncWebClient writes it here)
    #[arg(short, long, default_value = concat!(env!("CARGO_MANIFEST_DIR"), "/web"))]
    web_dir: PathBuf,

    /// Path to persisted layouts JSON file
    #[arg(long)]
    layouts_file: Option<PathBuf>,

    /// Manually specify the IP address to announce/show in QR code
    #[arg(long)]
    ip: Option<String>,

    /// Manually specify the network adapter interface name (e.g. wlan0, eth0)
    #[arg(long)]
    interface: Option<String>,

    /// Force terminal-only mode (do not open GUI window even if display is available)
    #[arg(long, aliases = ["no-gui", "headless"])]
    terminal_only: bool,

    /// Run without creating a virtual uinput device (dry-run mode)
    #[arg(long)]
    no_uinput: bool,
}

pub struct ControllerSlot {
    pub slot: usize,
    pub device_name: String,
    pub client_id: String,
    pub connected: bool,
    pub active_conn_id: Option<u64>,
    pub last_active_ms: u64,
    pub gamepad: Option<Arc<VirtualGamepad>>,
    /// Round trip the player's browser measured, and over which transport
    pub latency_ms: Option<f32>,
    pub transport: String,
}

pub struct SlotManager {
    pub base_name: String,
    pub uinput_enabled: bool,
    pub next_conn_id: u64,
    pub slots: Vec<ControllerSlot>,
}

impl SlotManager {
    pub fn new(base_name: String, uinput_enabled: bool) -> Self {
        Self {
            base_name,
            uinput_enabled,
            next_conn_id: 1,
            slots: Vec::new(),
        }
    }

    pub fn assign_slot(&mut self, client_id: &str) -> (usize, u64, String, Option<Arc<VirtualGamepad>>, bool) {
        let conn_id = self.next_conn_id;
        self.next_conn_id += 1;
        let now = now_ms();

        // 1. Reclaim existing slot matching the client cookie
        if let Some(existing) = self.slots.iter_mut().find(|s| s.client_id == client_id) {
            existing.connected = true;
            existing.active_conn_id = Some(conn_id);
            existing.last_active_ms = now;
            if self.uinput_enabled && existing.gamepad.is_none() {
                existing.gamepad = create_slot_gamepad(&existing.device_name);
            }
            return (existing.slot, conn_id, existing.device_name.clone(), existing.gamepad.clone(), true);
        }

        // 2. Recycle oldest disconnected slot only when above MAX_RESERVED_SLOTS
        if self.slots.len() >= MAX_RESERVED_SLOTS {
            if let Some((idx, _)) = self
                .slots
                .iter()
                .enumerate()
                .filter(|(_, s)| !s.connected)
                .min_by_key(|(_, s)| s.last_active_ms)
            {
                let slot_entry = &mut self.slots[idx];
                slot_entry.client_id = client_id.to_string();
                slot_entry.connected = true;
                slot_entry.active_conn_id = Some(conn_id);
                slot_entry.last_active_ms = now;
                if self.uinput_enabled && slot_entry.gamepad.is_none() {
                    slot_entry.gamepad = create_slot_gamepad(&slot_entry.device_name);
                }
                return (slot_entry.slot, conn_id, slot_entry.device_name.clone(), slot_entry.gamepad.clone(), false);
            }
        }

        // 3. Allocate a new dedicated slot + virtual joystick device
        let slot_num = self.slots.len() + 1;
        let device_name = format!("{} {}", self.base_name, slot_num);
        let gamepad = if self.uinput_enabled {
            create_slot_gamepad(&device_name)
        } else {
            None
        };

        self.slots.push(ControllerSlot {
            slot: slot_num,
            device_name: device_name.clone(),
            client_id: client_id.to_string(),
            connected: true,
            active_conn_id: Some(conn_id),
            last_active_ms: now,
            gamepad: gamepad.clone(),
            latency_ms: None,
            transport: String::new(),
        });

        (slot_num, conn_id, device_name, gamepad, false)
    }

    pub fn release_connection(&mut self, slot_num: usize, conn_id: u64) -> Option<Arc<VirtualGamepad>> {
        let entry = self.slots.iter_mut().find(|s| s.slot == slot_num)?;
        if entry.active_conn_id != Some(conn_id) {
            return None;
        }
        entry.connected = false;
        entry.active_conn_id = None;
        entry.latency_ms = None;
        entry.transport.clear();
        entry.last_active_ms = now_ms();
        entry.gamepad.clone()
    }
}

fn create_slot_gamepad(device_name: &str) -> Option<Arc<VirtualGamepad>> {
    match VirtualGamepad::new(device_name) {
        Ok(pad) => {
            info!("Initialized virtual Linux gamepad: '{}'", device_name);
            Some(Arc::new(pad))
        }
        Err(e) => {
            warn!("Could not create virtual uinput gamepad '{}': {}", device_name, e);
            None
        }
    }
}

fn is_valid_client_id(id: &str) -> bool {
    !id.is_empty()
        && id.len() <= 64
        && id.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
}

fn now_ms() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis() as u64).unwrap_or(0)
}

fn generate_client_id() -> String {
    let nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_nanos() as u64)
        .unwrap_or(0);
    let seq = NEXT_CLIENT_SEQ.fetch_add(1, Ordering::Relaxed);
    format!("qt_{:x}_{:x}", nanos, seq)
}

fn extract_cookie(headers: &HeaderMap, name: &str) -> Option<String> {
    let raw = headers.get(header::COOKIE)?.to_str().ok()?;
    for part in raw.split(';') {
        let trimmed = part.trim();
        if let Some((k, v)) = trimmed.split_once('=') {
            if k.trim() == name {
                let val = v.trim();
                if is_valid_client_id(val) {
                    return Some(val.to_string());
                }
            }
        }
    }
    None
}

pub struct AppState {
    pub uinput_enabled: bool,
    pub slot_manager: Mutex<SlotManager>,
    pub web_dir: PathBuf,
    pub active_clients: AtomicUsize,
    pub total_reports: AtomicU64,
    pub layouts: RwLock<Value>,
    pub layouts_path: PathBuf,
    pub layouts_tx: broadcast::Sender<String>,
    /// Whether the web server is on; player sockets close when it turns off
    pub serving: watch::Sender<bool>,
}

#[derive(Deserialize)]
struct WsControlMessage {
    #[serde(rename = "type")]
    msg_type: String,
    #[serde(default)]
    data: Value,
}

fn layouts_sync_msg(doc: &Value) -> String {
    serde_json::json!({ "type": "layouts_sync", "data": doc }).to_string()
}

fn main() -> Result<(), Box<dyn std::error::Error>> {
    tracing_subscriber::fmt()
        .with_env_filter(
            tracing_subscriber::EnvFilter::try_from_default_env()
                .unwrap_or_else(|_| "quack_troller_server=info,tower_http=info".into()),
        )
        .init();

    let cli = Cli::parse();
    rtc::install_crypto();

    let network_selection = network::select_network_adapter(
        cli.ip.as_deref(),
        cli.interface.as_deref(),
    );

    let uinput_enabled = if cli.no_uinput {
        info!("Running with --no-uinput (virtual gamepad disabled)");
        false
    } else if std::fs::OpenOptions::new().write(true).open("/dev/uinput").is_ok() {
        true
    } else {
        warn!("/dev/uinput is not writable; running in web-only mode");
        false
    };

    let has_display = std::env::var("WAYLAND_DISPLAY").is_ok() || std::env::var("DISPLAY").is_ok();
    let show_gui = !cli.terminal_only && has_display;

    let layouts_path = cli.layouts_file.unwrap_or_else(default_layouts_path);
    let initial_layouts = load_layouts(&layouts_path);
    let (layouts_tx, _) = broadcast::channel::<String>(32);

    let state = Arc::new(AppState {
        uinput_enabled,
        slot_manager: Mutex::new(SlotManager::new(cli.name.clone(), uinput_enabled)),
        web_dir: cli.web_dir,
        active_clients: AtomicUsize::new(0),
        total_reports: AtomicU64::new(0),
        layouts: RwLock::new(initial_layouts),
        layouts_path,
        layouts_tx,
        serving: watch::channel(false).0,
    });

    let rt = tokio::runtime::Builder::new_multi_thread()
        .enable_all()
        .build()?;

    let server = Arc::new(server::ServerControl::new(rt.handle().clone(), Arc::clone(&state), cli.host.clone(), cli.port));
    if let Err(e) = server.start() {
        error!("{e}");
    }
    println!();
    println!("  ===============================================================");
    println!("           Quack-Troller Desktop Web & Gamepad Server 🎮         ");
    println!("  ===============================================================");
    println!();
    let client_url = format!("http://{}:{}", network_selection.primary.ip, server.port());
    println!("{}", qr::render_terminal_qr(&client_url));
    println!();
    println!("  ┌─────────────────────────────────────────────────────────────┐");
    let box_line = |text: String| println!("  │ {:<59} │", text);
    box_line("Scan QR code above with your phone camera or web browser".into());
    println!("  ├─────────────────────────────────────────────────────────────┤");
    box_line(format!("URL: {}", client_url));
    box_line(format!("Selected Adapter: {} ({})", network_selection.primary.name, network_selection.primary.ip));
    let vpad_label = if uinput_enabled {
        "Per-client (/dev/uinput)"
    } else if cli.no_uinput {
        "Disabled (--no-uinput)"
    } else {
        "Unavailable (/dev/uinput)"
    };
    box_line(format!("Virtual Gamepad:  {}", vpad_label));
    println!("  └─────────────────────────────────────────────────────────────┘");
    println!();

    let hotspot = hotspot::HotspotCtl::new();
    let ble = ble::BleHost::new(rt.handle().clone(), Arc::clone(&state));

    if show_gui {
        info!("Display detected. Opening desktop QR code app window...");
        let gui = gui::run_desktop_gui(
            Arc::clone(&state),
            Arc::clone(&server),
            hotspot.clone(),
            Arc::clone(&ble),
            network_selection.primary.clone(),
            network_selection.all_candidates.clone(),
        );
        if let Err(e) = gui {
            warn!("GUI error: {}. Falling back to terminal mode.", e);
            terminal::run(Arc::clone(&state), Arc::clone(&server), hotspot.clone(), Arc::clone(&ble), network_selection.primary.clone());
        }
    }
    if !show_gui {
        terminal::run(Arc::clone(&state), Arc::clone(&server), hotspot.clone(), Arc::clone(&ble), network_selection.primary.clone());
    }
    // Restore the laptop's Wi-Fi before exiting
    hotspot.stop_and_wait();
    ble.stop();
    server.stop();

    Ok(())
}

/// commit_layout / delete_layout from a device: changes that one layout in the shared document, saves it and
/// pushes it to every device. Holds the lock throughout so simultaneous commits don't lose each other.
async fn apply_layout_message(state: &AppState, ctrl: &WsControlMessage) -> bool {
    if !matches!(ctrl.msg_type.as_str(), "commit_layout" | "delete_layout" | "commit_macro" | "delete_macro") {
        return false;
    }
    let mut doc = state.layouts.write().await;
    let id = ctrl.data["id"].as_str().unwrap_or("");
    let next = match ctrl.msg_type.as_str() {
        "commit_layout" => upsert_layout(&doc, ctrl.data.clone()),
        "delete_layout" => delete_layout(&doc, id),
        "commit_macro" => upsert_macro(&doc, ctrl.data.clone()),
        _ => delete_macro(&doc, id),
    };
    if let Err(e) = save_layouts(&state.layouts_path, &next) {
        warn!("Failed to save layouts to {}: {}", state.layouts_path.display(), e);
    }
    let _ = state.layouts_tx.send(layouts_sync_msg(&next));
    *doc = next;
    true
}

// The index sets the cookie that keeps a phone on the same controller slot across reconnects
pub async fn serve_index(headers: HeaderMap, State(state): State<Arc<AppState>>) -> Response {
    let Ok(body) = tokio::fs::read_to_string(state.web_dir.join("index.html")).await else {
        let msg = format!("Web client not found in {}. Build it with: ./gradlew :controller:syncWebClient", state.web_dir.display());
        return (StatusCode::SERVICE_UNAVAILABLE, msg).into_response();
    };
    let mut resp = (
        [(header::CONTENT_TYPE, "text/html; charset=utf-8"), (header::CACHE_CONTROL, "no-store")],
        body,
    )
        .into_response();
    if extract_cookie(&headers, CLIENT_COOKIE_NAME).is_some() {
        return resp;
    }
    let cookie = format!("{}={}; Path=/; Max-Age=2592000; SameSite=Lax", CLIENT_COOKIE_NAME, generate_client_id());
    if let Ok(value) = HeaderValue::from_str(&cookie) {
        resp.headers_mut().insert(header::SET_COOKIE, value);
    }
    resp
}

pub async fn ws_handler(
    ws: WebSocketUpgrade,
    headers: HeaderMap,
    Query(query): Query<HashMap<String, String>>,
    State(state): State<Arc<AppState>>,
    ConnectInfo(conn): ConnectInfo<ConnInfo>,
) -> impl IntoResponse {
    if query.get("role").is_some_and(|r| r == "manager") {
        return ws.on_upgrade(move |socket| handle_manager(socket, state));
    }
    let client_id = extract_cookie(&headers, CLIENT_COOKIE_NAME)
        .or_else(|| query.get("clientId").filter(|id| is_valid_client_id(id)).cloned())
        .unwrap_or_else(generate_client_id);
    let local_ip = conn.local.map(|a| a.ip());

    ws.on_upgrade(move |socket| handle_socket(socket, state, client_id, local_ip))
}

/// The layout editor (desktop "Manage layouts"): syncs and saves layouts like a player does, but takes
/// no player slot, so no virtual gamepad appears and the player list isn't affected
async fn handle_manager(socket: WebSocket, state: Arc<AppState>) {
    let (mut ws_sender, mut ws_receiver) = socket.split();
    let mut layouts_rx = state.layouts_tx.subscribe();
    let mut serving = state.serving.subscribe();
    let init = layouts_sync_msg(&*state.layouts.read().await);
    if ws_sender.send(Message::Text(init)).await.is_err() {
        return;
    }
    loop {
        tokio::select! {
            _ = serving.changed() => {
                if !*serving.borrow() {
                    break;
                }
            }
            sync = layouts_rx.recv() => {
                let msg = match sync {
                    Ok(msg) => msg,
                    Err(broadcast::error::RecvError::Lagged(_)) => layouts_sync_msg(&*state.layouts.read().await),
                    Err(broadcast::error::RecvError::Closed) => break,
                };
                if ws_sender.send(Message::Text(msg)).await.is_err() {
                    break;
                }
            }
            incoming = ws_receiver.next() => {
                let Some(Ok(msg)) = incoming else { break };
                let Message::Text(text) = msg else {
                    if matches!(msg, Message::Close(_)) {
                        break;
                    }
                    continue;
                };
                let Ok(ctrl) = serde_json::from_str::<WsControlMessage>(&text) else { continue };
                if apply_layout_message(&state, &ctrl).await {
                    continue;
                }
                if ctrl.msg_type == "request_layouts" {
                    let msg = layouts_sync_msg(&*state.layouts.read().await);
                    if ws_sender.send(Message::Text(msg)).await.is_err() {
                        break;
                    }
                }
            }
        }
    }
}

/// The local address a browser's TCP connection reached: the one interface its WebRTC probes can also reach
/// (a hostname like joy.home.arpa only resolves on the hotspot's DNS, not here)
#[derive(Clone)]
pub struct ConnInfo {
    local: Option<std::net::SocketAddr>,
}

impl axum::extract::connect_info::Connected<axum::serve::IncomingStream<'_>> for ConnInfo {
    fn connect_info(target: axum::serve::IncomingStream<'_>) -> Self {
        ConnInfo { local: target.local_addr().ok() }
    }
}

async fn handle_socket(socket: WebSocket, state: Arc<AppState>, client_id: String, local_ip: Option<IpAddr>) {
    let (slot, conn_id, device_name, vpad_opt, reclaimed) = state
        .slot_manager
        .lock()
        .unwrap()
        .assign_slot(&client_id);

    state.active_clients.fetch_add(1, Ordering::SeqCst);
    info!(
        "Web gamepad client connected: slot=P{} ('{}', clientId={}, reclaimed={}, total active={})",
        slot,
        device_name,
        client_id,
        reclaimed,
        state.active_clients.load(Ordering::Relaxed)
    );

    let (mut ws_sender, mut ws_receiver) = socket.split();
    let mut rtc_peer: Option<rtc::RtcPeer> = None;
    let mut serving = state.serving.subscribe();
    let mut layouts_rx = state.layouts_tx.subscribe();

    // Inform the client of its assigned controller slot and cookie identity, then push saved layouts
    let slot_msg = serde_json::json!({
        "type": "client_slot",
        "slot": slot,
        "deviceName": device_name,
        "clientId": client_id,
        "reclaimed": reclaimed,
    });
    let _ = ws_sender.send(Message::Text(slot_msg.to_string())).await;
    let init_msg = layouts_sync_msg(&*state.layouts.read().await);
    let _ = ws_sender.send(Message::Text(init_msg)).await;

    loop {
        tokio::select! {
            _ = serving.changed() => {
                if !*serving.borrow() {
                    break;
                }
            }
            sync_res = layouts_rx.recv() => {
                match sync_res {
                    Ok(msg) => {
                        if ws_sender.send(Message::Text(msg)).await.is_err() {
                            break;
                        }
                    }
                    Err(broadcast::error::RecvError::Lagged(_)) => {
                        let msg = layouts_sync_msg(&*state.layouts.read().await);
                        if ws_sender.send(Message::Text(msg)).await.is_err() {
                            break;
                        }
                    }
                    Err(broadcast::error::RecvError::Closed) => break,
                }
            }
            incoming = ws_receiver.next() => {
                let msg = match incoming {
                    Some(Ok(m)) => m,
                    Some(Err(e)) => {
                        warn!("WebSocket error on slot P{}: {}", slot, e);
                        break;
                    }
                    None => break,
                };

                match msg {
                    Message::Text(text) => {
                        let Ok(ctrl) = serde_json::from_str::<WsControlMessage>(&text) else {
                            continue;
                        };
                        if apply_layout_message(&state, &ctrl).await {
                            continue;
                        }
                        if ctrl.msg_type == "request_layouts" {
                            let msg = layouts_sync_msg(&*state.layouts.read().await);
                            let _ = ws_sender.send(Message::Text(msg)).await;
                            continue;
                        }
                        if ctrl.msg_type == "ping" {
                            let pong = serde_json::json!({ "type": "pong", "data": ctrl.data });
                            let _ = ws_sender.send(Message::Text(pong.to_string())).await;
                            continue;
                        }
                        if ctrl.msg_type == "latency" {
                            let ms = ctrl.data["ms"].as_f64().map(|v| v as f32);
                            let transport = ctrl.data["transport"].as_str().unwrap_or("").to_string();
                            if let Some(entry) = state.slot_manager.lock().unwrap().slots.iter_mut().find(|s| s.slot == slot) {
                                entry.latency_ms = ms;
                                entry.transport = transport;
                            }
                            continue;
                        }
                        if ctrl.msg_type == "rtc_offer" {
                            let Some(ip) = local_ip else { continue };
                            // A new offer (page reload, renegotiation) replaces the old link
                            rtc_peer = None;
                            let pad = vpad_opt.clone();
                            let report_state = Arc::clone(&state);
                            let on_report = move |report: &[u8]| {
                                report_state.total_reports.fetch_add(1, Ordering::Relaxed);
                                if let Some(ref pad) = pad {
                                    let _ = pad.send_report(report);
                                }
                            };
                            match rtc::answer(ctrl.data, ip, on_report) {
                                Ok((answer, peer)) => {
                                    rtc_peer = Some(peer);
                                    let msg = serde_json::json!({ "type": "rtc_answer", "data": answer });
                                    let _ = ws_sender.send(Message::Text(msg.to_string())).await;
                                }
                                Err(e) => warn!("WebRTC offer from slot P{} rejected: {}", slot, e),
                            }
                        }
                    }
                    Message::Binary(report) => {
                        state.total_reports.fetch_add(1, Ordering::Relaxed);
                        if let Some(ref vpad) = vpad_opt {
                            if let Err(e) = vpad.send_report(&report) {
                                error!("Error dispatching report on slot P{} to uinput: {}", slot, e);
                            }
                        }
                    }
                    Message::Close(_) => break,
                    _ => {}
                }
            }
        }
    }

    // Stop the WebRTC thread first so no report arrives after the pad is reset
    drop(rtc_peer);
    if let Some(pad_to_reset) = state.slot_manager.lock().unwrap().release_connection(slot, conn_id) {
        let _ = pad_to_reset.send_report(&NEUTRAL_REPORT);
    }

    state.active_clients.fetch_sub(1, Ordering::SeqCst);
    info!(
        "Web gamepad client disconnected from slot P{} (remaining active: {})",
        slot,
        state.active_clients.load(Ordering::Relaxed)
    );
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn slot_manager_assigns_distinct_slots_and_reclaims_by_cookie() {
        let mut mgr = SlotManager::new("QuackPad".into(), false);

        let (s1, c1, n1, _, r1) = mgr.assign_slot("client_alpha");
        let (s2, c2, n2, _, r2) = mgr.assign_slot("client_beta");
        assert_eq!((s1, n1.as_str(), r1), (1, "QuackPad 1", false));
        assert_eq!((s2, n2.as_str(), r2), (2, "QuackPad 2", false));

        // Client 1 disconnects; slot 1 stays reserved
        mgr.release_connection(s1, c1);
        assert!(!mgr.slots[0].connected);
        assert!(mgr.slots[1].connected);

        // New Client 3 connects while Client 1 is away -> must NOT steal Slot 1
        let (s3, _, _, _, r3) = mgr.assign_slot("client_gamma");
        assert_eq!((s3, r3), (3, false));

        // Client 1 reconnects with its cookie -> reclaims Slot 1
        let (s1_again, c1_new, _, _, r1_again) = mgr.assign_slot("client_alpha");
        assert_eq!((s1_again, r1_again), (1, true));

        // Stale disconnect from old conn_id does not clear the new connection
        mgr.release_connection(s1, c1);
        assert!(mgr.slots[0].connected);
        assert_eq!(mgr.slots[0].active_conn_id, Some(c1_new));

        mgr.release_connection(s2, c2);
        assert!(!mgr.slots[1].connected);
    }

    #[test]
    fn extract_cookie_reads_valid_client_id() {
        let mut headers = HeaderMap::new();
        headers.insert(header::COOKIE, HeaderValue::from_static("foo=1; qt_client_id=qt_abc_123; bar=2"));
        assert_eq!(extract_cookie(&headers, CLIENT_COOKIE_NAME).as_deref(), Some("qt_abc_123"));

        headers.insert(header::COOKIE, HeaderValue::from_static("qt_client_id=bad$value!"));
        assert_eq!(extract_cookie(&headers, CLIENT_COOKIE_NAME), None);
    }
}
