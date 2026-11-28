mod gui;
mod layouts;
mod network;
mod qr;
mod uinput;

use axum::{
    extract::{
        ws::{Message, WebSocket, WebSocketUpgrade},
        Query, State,
    },
    http::{header, HeaderMap, HeaderValue, StatusCode},
    response::{Html, IntoResponse, Response},
    routing::{get, post},
    Json, Router,
};
use clap::Parser;
use futures_util::{SinkExt, StreamExt};
use layouts::{default_layouts_path, load_or_create_layouts, now_ms, save_layouts_sync, LayoutsDocument};
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::net::SocketAddr;
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{SystemTime, UNIX_EPOCH};
use tracing::{error, info, warn};
use uinput::{buttons, GamepadReport, VirtualGamepad};
use tokio::sync::{broadcast, RwLock};

// Embedded static web fallback assets
const EMBEDDED_INDEX_HTML: &str = include_str!("../web/index.html");
const EMBEDDED_STYLE_CSS: &str = include_str!("../web/style.css");
const EMBEDDED_GAMEPAD_JS: &str = include_str!("../web/gamepad.js");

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

    /// Path to custom web assets directory
    #[arg(short, long, default_value = "./web")]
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
        entry.last_active_ms = now_ms();
        entry.gamepad.clone()
    }

    pub fn summaries(&self) -> Vec<SlotStatus> {
        self.slots
            .iter()
            .map(|s| SlotStatus {
                slot: s.slot,
                device_name: s.device_name.clone(),
                connected: s.connected,
                has_virtual_device: s.gamepad.is_some(),
            })
            .collect()
    }

    pub fn primary_or_create_synthetic_gamepad(&mut self) -> Option<Arc<VirtualGamepad>> {
        if let Some(pad) = self.slots.iter().find_map(|s| s.gamepad.clone()) {
            return Some(pad);
        }
        if !self.uinput_enabled {
            return None;
        }
        let (_, _, _, pad, _) = self.assign_slot("synthetic-http");
        pad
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
    pub layouts: RwLock<LayoutsDocument>,
    pub layouts_path: PathBuf,
    pub layouts_tx: broadcast::Sender<String>,
}

#[derive(Serialize, Clone)]
pub struct SlotStatus {
    pub slot: usize,
    pub device_name: String,
    pub connected: bool,
    pub has_virtual_device: bool,
}

#[derive(Serialize)]
struct StatusResponse {
    status: &'static str,
    virtual_gamepad_enabled: bool,
    active_clients: usize,
    total_reports_received: u64,
    active_layout: String,
    layout_count: usize,
    slots: Vec<SlotStatus>,
}

#[derive(Serialize)]
struct WsLayoutsSyncMsg<'a> {
    #[serde(rename = "type")]
    msg_type: &'static str,
    data: &'a LayoutsDocument,
}

#[derive(Serialize)]
struct WsClientSlotMsg<'a> {
    #[serde(rename = "type")]
    msg_type: &'static str,
    slot: usize,
    #[serde(rename = "deviceName")]
    device_name: &'a str,
    #[serde(rename = "clientId")]
    client_id: &'a str,
    reclaimed: bool,
}

#[derive(Deserialize)]
struct WsControlMessage {
    #[serde(rename = "type")]
    msg_type: String,
    #[serde(default)]
    data: Option<LayoutsDocument>,
}

fn main() -> Result<(), Box<dyn std::error::Error>> {
    tracing_subscriber::fmt()
        .with_env_filter(
            tracing_subscriber::EnvFilter::try_from_default_env()
                .unwrap_or_else(|_| "quack_troller_server=info,tower_http=info".into()),
        )
        .init();

    let cli = Cli::parse();

    let network_selection = network::select_network_adapter(
        cli.ip.as_deref(),
        cli.interface.as_deref(),
    );

    let client_url = format!("http://{}:{}", network_selection.primary.ip, cli.port);
    let terminal_qr = qr::render_terminal_qr(&client_url);

    let uinput_enabled = if cli.no_uinput {
        info!("Running with --no-uinput (virtual gamepad disabled)");
        false
    } else if std::fs::OpenOptions::new().write(true).open("/dev/uinput").is_ok() {
        true
    } else {
        warn!("/dev/uinput is not writable; running in web-only mode");
        false
    };

    println!();
    println!("  ===============================================================");
    println!("           Quack-Troller Desktop Web & Gamepad Server 🎮         ");
    println!("  ===============================================================");
    println!();
    println!("{}", terminal_qr);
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

    let has_display = std::env::var("WAYLAND_DISPLAY").is_ok() || std::env::var("DISPLAY").is_ok();
    let show_gui = !cli.terminal_only && has_display;

    let layouts_path = cli.layouts_file.unwrap_or_else(default_layouts_path);
    let initial_layouts = load_or_create_layouts(&layouts_path);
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
    });

    let rt = tokio::runtime::Builder::new_multi_thread()
        .enable_all()
        .build()?;

    let server_state = Arc::clone(&state);
    let host = cli.host.clone();
    let port = cli.port;

    rt.spawn(async move {
        let app = Router::new()
            .route("/", get(serve_index))
            .route("/index.html", get(serve_index))
            .route("/style.css", get(serve_style))
            .route("/gamepad.js", get(serve_js))
            .route("/layouts", get(get_layouts_handler).put(put_layouts_handler).post(put_layouts_handler))
            .route("/ws", get(ws_handler))
            .route("/status", get(status_handler))
            .route("/button", post(synthetic_button_handler))
            .layer(tower_http::cors::CorsLayer::permissive())
            .with_state(server_state);

        let bind_addr: SocketAddr = format!("{}:{}", host, port)
            .parse()
            .expect("Invalid bind address");

        let listener = tokio::net::TcpListener::bind(bind_addr)
            .await
            .expect("Failed to bind TCP listener");

        info!("Web server listening on http://{}:{}", host, port);
        if let Err(e) = axum::serve(listener, app.into_make_service_with_connect_info::<SocketAddr>()).await {
            error!("Server error: {}", e);
        }
    });

    if show_gui {
        info!("Display detected. Opening desktop QR code app window...");
        let gui_state = Arc::clone(&state);
        let primary_adapter = network_selection.primary.clone();
        let all_adapters = network_selection.all_candidates.clone();

        if let Err(e) = gui::run_desktop_gui(gui_state, cli.port, primary_adapter, all_adapters) {
            warn!("GUI error: {}. Falling back to terminal mode.", e);
        }
    } else {
        if !has_display {
            info!("No display detected (WAYLAND_DISPLAY and DISPLAY unset). Running in terminal mode.");
        } else {
            info!("Running in terminal-only mode (--terminal-only specified).");
        }
        rt.block_on(async {
            tokio::signal::ctrl_c()
                .await
                .expect("Failed to listen for Ctrl+C");
            info!("Received shutdown signal. Exiting...");
        });
    }

    Ok(())
}

async fn update_and_broadcast_layouts(state: &AppState, incoming: LayoutsDocument) -> LayoutsDocument {
    let mut normalized = incoming.normalized();
    normalized.updated_at = now_ms();

    {
        let mut guard = state.layouts.write().await;
        *guard = normalized.clone();
    }

    if let Err(e) = save_layouts_sync(&state.layouts_path, &normalized) {
        warn!("Failed to save layouts to {}: {}", state.layouts_path.display(), e);
    }

    if let Ok(msg) = serde_json::to_string(&WsLayoutsSyncMsg {
        msg_type: "layouts_sync",
        data: &normalized,
    }) {
        let _ = state.layouts_tx.send(msg);
    }

    normalized
}

async fn get_layouts_handler(State(state): State<Arc<AppState>>) -> Json<LayoutsDocument> {
    let doc = state.layouts.read().await.clone();
    Json(doc)
}

async fn put_layouts_handler(
    State(state): State<Arc<AppState>>,
    Json(payload): Json<LayoutsDocument>,
) -> Json<LayoutsDocument> {
    let saved = update_and_broadcast_layouts(&state, payload).await;
    Json(saved)
}

async fn serve_index(headers: HeaderMap, State(state): State<Arc<AppState>>) -> Response {
    let local_file = state.web_dir.join("index.html");
    let html = if local_file.exists() {
        tokio::fs::read_to_string(local_file).await.unwrap_or_else(|_| EMBEDDED_INDEX_HTML.to_string())
    } else {
        EMBEDDED_INDEX_HTML.to_string()
    };

    let mut resp = Html(html).into_response();
    resp.headers_mut().insert(header::CACHE_CONTROL, HeaderValue::from_static("no-store"));

    if extract_cookie(&headers, CLIENT_COOKIE_NAME).is_none() {
        let new_id = generate_client_id();
        if let Ok(cookie_val) = HeaderValue::from_str(&format!(
            "{}={}; Path=/; Max-Age=2592000; SameSite=Lax",
            CLIENT_COOKIE_NAME, new_id
        )) {
            resp.headers_mut().insert(header::SET_COOKIE, cookie_val);
        }
    }
    resp
}

async fn serve_style(State(state): State<Arc<AppState>>) -> Response {
    let local_file = state.web_dir.join("style.css");
    let content = if local_file.exists() {
        tokio::fs::read_to_string(local_file).await.unwrap_or_else(|_| EMBEDDED_STYLE_CSS.to_string())
    } else {
        EMBEDDED_STYLE_CSS.to_string()
    };

    Response::builder()
        .header(header::CONTENT_TYPE, "text/css")
        .header(header::CACHE_CONTROL, "no-store")
        .body(content)
        .unwrap()
        .into_response()
}

async fn serve_js(State(state): State<Arc<AppState>>) -> Response {
    let local_file = state.web_dir.join("gamepad.js");
    let content = if local_file.exists() {
        tokio::fs::read_to_string(local_file).await.unwrap_or_else(|_| EMBEDDED_GAMEPAD_JS.to_string())
    } else {
        EMBEDDED_GAMEPAD_JS.to_string()
    };

    Response::builder()
        .header(header::CONTENT_TYPE, "application/javascript")
        .header(header::CACHE_CONTROL, "no-store")
        .body(content)
        .unwrap()
        .into_response()
}

async fn status_handler(State(state): State<Arc<AppState>>) -> Json<StatusResponse> {
    let layouts_guard = state.layouts.read().await;
    let slots = state.slot_manager.lock().unwrap().summaries();
    Json(StatusResponse {
        status: "RUNNING",
        virtual_gamepad_enabled: state.uinput_enabled,
        active_clients: state.active_clients.load(Ordering::Relaxed),
        total_reports_received: state.total_reports.load(Ordering::Relaxed),
        active_layout: layouts_guard.active_layout_name().to_string(),
        layout_count: layouts_guard.layouts.len(),
        slots,
    })
}

#[derive(Deserialize)]
struct SyntheticButtonPayload {
    button: String,
    #[serde(default)]
    pressed: bool,
    #[serde(default)]
    tap_ms: Option<u64>,
}

async fn synthetic_button_handler(
    State(state): State<Arc<AppState>>,
    Json(payload): Json<SyntheticButtonPayload>,
) -> StatusCode {
    let mask = match payload.button.to_uppercase().as_str() {
        "A" => buttons::A,
        "B" => buttons::B,
        "X" => buttons::X,
        "Y" => buttons::Y,
        "LB" => buttons::LB,
        "RB" => buttons::RB,
        "VIEW" | "SELECT" => buttons::VIEW,
        "MENU" | "START" => buttons::MENU,
        "GUIDE" | "HOME" => buttons::GUIDE,
        "LSB" | "L3" => buttons::LSB,
        "RSB" | "R3" => buttons::RSB,
        "SHARE" => buttons::SHARE,
        "UP" | "DPAD_UP" => buttons::DPAD_UP,
        "DOWN" | "DPAD_DOWN" => buttons::DPAD_DOWN,
        "LEFT" | "DPAD_LEFT" => buttons::DPAD_LEFT,
        "RIGHT" | "DPAD_RIGHT" => buttons::DPAD_RIGHT,
        _ => return StatusCode::BAD_REQUEST,
    };

    let vpad_opt = state.slot_manager.lock().unwrap().primary_or_create_synthetic_gamepad();
    if let Some(vpad) = vpad_opt {
        if let Some(ms) = payload.tap_ms {
            let _ = vpad.send_report(&GamepadReport { buttons: mask, ..Default::default() });
            tokio::time::sleep(tokio::time::Duration::from_millis(ms)).await;
            let _ = vpad.send_report(&GamepadReport { buttons: 0, ..Default::default() });
        } else {
            let btns = if payload.pressed { mask } else { 0 };
            let _ = vpad.send_report(&GamepadReport { buttons: btns, ..Default::default() });
        }
        StatusCode::OK
    } else {
        StatusCode::SERVICE_UNAVAILABLE
    }
}

async fn ws_handler(
    ws: WebSocketUpgrade,
    headers: HeaderMap,
    Query(query): Query<HashMap<String, String>>,
    State(state): State<Arc<AppState>>,
) -> impl IntoResponse {
    let client_id = extract_cookie(&headers, CLIENT_COOKIE_NAME)
        .or_else(|| query.get("clientId").filter(|id| is_valid_client_id(id)).cloned())
        .unwrap_or_else(generate_client_id);

    ws.on_upgrade(move |socket| handle_socket(socket, state, client_id))
}

async fn handle_socket(socket: WebSocket, state: Arc<AppState>, client_id: String) {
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
    let mut layouts_rx = state.layouts_tx.subscribe();

    // Inform the client of its assigned controller slot and cookie identity
    if let Ok(slot_msg) = serde_json::to_string(&WsClientSlotMsg {
        msg_type: "client_slot",
        slot,
        device_name: &device_name,
        client_id: &client_id,
        reclaimed,
    }) {
        let _ = ws_sender.send(Message::Text(slot_msg)).await;
    }

    // Push current saved layouts immediately on connect
    {
        let doc = state.layouts.read().await.clone();
        if let Ok(init_msg) = serde_json::to_string(&WsLayoutsSyncMsg {
            msg_type: "layouts_sync",
            data: &doc,
        }) {
            let _ = ws_sender.send(Message::Text(init_msg)).await;
        }
    }

    loop {
        tokio::select! {
            sync_res = layouts_rx.recv() => {
                match sync_res {
                    Ok(msg) => {
                        if ws_sender.send(Message::Text(msg)).await.is_err() {
                            break;
                        }
                    }
                    Err(broadcast::error::RecvError::Lagged(_)) => {
                        let doc = state.layouts.read().await.clone();
                        if let Ok(msg) = serde_json::to_string(&WsLayoutsSyncMsg {
                            msg_type: "layouts_sync",
                            data: &doc,
                        }) {
                            if ws_sender.send(Message::Text(msg)).await.is_err() {
                                break;
                            }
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
                        if let Ok(ctrl) = serde_json::from_str::<WsControlMessage>(&text) {
                            match ctrl.msg_type.as_str() {
                                "update_layouts" => {
                                    if let Some(doc) = ctrl.data {
                                        update_and_broadcast_layouts(&state, doc).await;
                                    }
                                    continue;
                                }
                                "request_layouts" => {
                                    let doc = state.layouts.read().await.clone();
                                    if let Ok(sync_msg) = serde_json::to_string(&WsLayoutsSyncMsg {
                                        msg_type: "layouts_sync",
                                        data: &doc,
                                    }) {
                                        let _ = ws_sender.send(Message::Text(sync_msg)).await;
                                    }
                                    continue;
                                }
                                _ => {}
                            }
                        }

                        if let Ok(report) = serde_json::from_str::<GamepadReport>(&text) {
                            state.total_reports.fetch_add(1, Ordering::Relaxed);
                            if let Some(ref vpad) = vpad_opt {
                                if let Err(e) = vpad.send_report(&report) {
                                    error!("Error dispatching report on slot P{} to uinput: {}", slot, e);
                                }
                            }
                        }
                    }
                    Message::Binary(bin) => {
                        if bin.len() >= 16 {
                            let lx = (bin[0] as u16 | ((bin[1] as u16) << 8)) as f32 / 32768.0 - 1.0;
                            let ly = (bin[2] as u16 | ((bin[3] as u16) << 8)) as f32 / 32768.0 - 1.0;
                            let rx = (bin[4] as u16 | ((bin[5] as u16) << 8)) as f32 / 32768.0 - 1.0;
                            let ry = (bin[6] as u16 | ((bin[7] as u16) << 8)) as f32 / 32768.0 - 1.0;
                            let lt = (bin[8] as u16 | ((bin[9] as u16) << 8)) as f32 / 1023.0;
                            let rt = (bin[10] as u16 | ((bin[11] as u16) << 8)) as f32 / 1023.0;

                            let mut btns = 0u32;
                            let b13 = bin[13] as u32;
                            if (b13 & (1 << 0)) != 0 { btns |= buttons::A; }
                            if (b13 & (1 << 1)) != 0 { btns |= buttons::B; }
                            if (b13 & (1 << 3)) != 0 { btns |= buttons::X; }
                            if (b13 & (1 << 4)) != 0 { btns |= buttons::Y; }
                            if (b13 & (1 << 6)) != 0 { btns |= buttons::LB; }
                            if (b13 & (1 << 7)) != 0 { btns |= buttons::RB; }

                            let b14 = bin[14] as u32;
                            if (b14 & (1 << 2)) != 0 { btns |= buttons::VIEW; }
                            if (b14 & (1 << 3)) != 0 { btns |= buttons::MENU; }
                            if (b14 & (1 << 4)) != 0 { btns |= buttons::GUIDE; }
                            if (b14 & (1 << 5)) != 0 { btns |= buttons::LSB; }
                            if (b14 & (1 << 6)) != 0 { btns |= buttons::RSB; }

                            let b15 = bin[15] as u32;
                            if (b15 & (1 << 0)) != 0 { btns |= buttons::SHARE; }

                            let report = GamepadReport { buttons: btns, lx, ly, rx, ry, lt, rt };
                            state.total_reports.fetch_add(1, Ordering::Relaxed);
                            if let Some(ref vpad) = vpad_opt {
                                let _ = vpad.send_report(&report);
                            }
                        }
                    }
                    Message::Close(_) => break,
                    _ => {}
                }
            }
        }
    }

    if let Some(pad_to_reset) = state.slot_manager.lock().unwrap().release_connection(slot, conn_id) {
        let _ = pad_to_reset.send_report(&GamepadReport::default());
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
