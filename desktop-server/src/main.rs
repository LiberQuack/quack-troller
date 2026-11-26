mod gui;
mod network;
mod qr;
mod uinput;

use axum::{
    extract::{
        ws::{Message, WebSocket, WebSocketUpgrade},
        State,
    },
    http::{header, StatusCode},
    response::{Html, IntoResponse, Response},
    routing::{get, post},
    Json, Router,
};
use clap::Parser;
use futures_util::StreamExt;
use serde::{Deserialize, Serialize};
use std::net::SocketAddr;
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, AtomicUsize, Ordering};
use std::sync::Arc;
use tracing::{error, info, warn};
use uinput::{buttons, GamepadReport, VirtualGamepad};

// Embedded static web fallback assets
const EMBEDDED_INDEX_HTML: &str = include_str!("../web/index.html");
const EMBEDDED_STYLE_CSS: &str = include_str!("../web/style.css");
const EMBEDDED_GAMEPAD_JS: &str = include_str!("../web/gamepad.js");

#[derive(Parser, Debug)]
#[command(name = "quack-troller-server", author, version, about = "Desktop Web Server & Linux Virtual Gamepad for Quack-Troller")]
struct Cli {
    /// Port to listen on
    #[arg(short, long, default_value_t = 8080)]
    port: u16,

    /// Host IP address to bind to
    #[arg(short = 'H', long, default_value = "0.0.0.0")]
    host: String,

    /// Virtual gamepad device name
    #[arg(long, default_value = "Quack-Troller Virtual Pad")]
    name: String,

    /// Path to custom web assets directory
    #[arg(short, long, default_value = "./web")]
    web_dir: PathBuf,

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

pub struct AppState {
    pub virtual_gamepad: Option<VirtualGamepad>,
    pub web_dir: PathBuf,
    pub active_clients: AtomicUsize,
    pub total_reports: AtomicU64,
}

#[derive(Serialize)]
struct StatusResponse {
    status: &'static str,
    virtual_gamepad_enabled: bool,
    active_clients: usize,
    total_reports_received: u64,
}

fn main() -> Result<(), Box<dyn std::error::Error>> {
    tracing_subscriber::fmt()
        .with_env_filter(
            tracing_subscriber::EnvFilter::try_from_default_env()
                .unwrap_or_else(|_| "quack_troller_server=info,tower_http=info".into()),
        )
        .init();

    let cli = Cli::parse();

    // Smart network adapter detection
    let network_selection = network::select_network_adapter(
        cli.ip.as_deref(),
        cli.interface.as_deref(),
    );

    let client_url = format!("http://{}:{}", network_selection.primary.ip, cli.port);

    // Render terminal QR Code
    let terminal_qr = qr::render_terminal_qr(&client_url);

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
    let vpad_label = match cli.no_uinput {
        true => "Disabled (--no-uinput)",
        false => "Active (/dev/uinput)",
    };
    box_line(format!("Virtual Gamepad:  {}", vpad_label));
    println!("  └─────────────────────────────────────────────────────────────┘");
    println!();

    // Check if graphical desktop is available
    let has_display = std::env::var("WAYLAND_DISPLAY").is_ok() || std::env::var("DISPLAY").is_ok();
    let show_gui = !cli.terminal_only && has_display;

    let vgamepad = if !cli.no_uinput {
        match VirtualGamepad::new(&cli.name) {
            Ok(pad) => {
                info!("Initialized virtual Linux gamepad: '{}'", cli.name);
                Some(pad)
            }
            Err(e) => {
                warn!("Could not create virtual uinput gamepad: {}. Running in web-only mode.", e);
                None
            }
        }
    } else {
        info!("Running with --no-uinput (virtual gamepad disabled)");
        None
    };

    let state = Arc::new(AppState {
        virtual_gamepad: vgamepad,
        web_dir: cli.web_dir,
        active_clients: AtomicUsize::new(0),
        total_reports: AtomicU64::new(0),
    });

    let rt = tokio::runtime::Builder::new_multi_thread()
        .enable_all()
        .build()?;

    let server_state = Arc::clone(&state);
    let host = cli.host.clone();
    let port = cli.port;

    // Start background Tokio Axum webserver
    rt.spawn(async move {
        let app = Router::new()
            .route("/", get(serve_index))
            .route("/index.html", get(serve_index))
            .route("/style.css", get(serve_style))
            .route("/gamepad.js", get(serve_js))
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
        // Block main thread until Ctrl+C
        rt.block_on(async {
            tokio::signal::ctrl_c()
                .await
                .expect("Failed to listen for Ctrl+C");
            info!("Received shutdown signal. Exiting...");
        });
    }

    Ok(())
}

async fn serve_index(State(state): State<Arc<AppState>>) -> impl IntoResponse {
    let local_file = state.web_dir.join("index.html");
    if local_file.exists() {
        if let Ok(content) = tokio::fs::read_to_string(local_file).await {
            return Html(content).into_response();
        }
    }
    Html(EMBEDDED_INDEX_HTML).into_response()
}

async fn serve_style(State(state): State<Arc<AppState>>) -> impl IntoResponse {
    let local_file = state.web_dir.join("style.css");
    let content = if local_file.exists() {
        tokio::fs::read_to_string(local_file).await.unwrap_or_else(|_| EMBEDDED_STYLE_CSS.to_string())
    } else {
        EMBEDDED_STYLE_CSS.to_string()
    };

    Response::builder()
        .header(header::CONTENT_TYPE, "text/css")
        .body(content)
        .unwrap()
        .into_response()
}

async fn serve_js(State(state): State<Arc<AppState>>) -> impl IntoResponse {
    let local_file = state.web_dir.join("gamepad.js");
    let content = if local_file.exists() {
        tokio::fs::read_to_string(local_file).await.unwrap_or_else(|_| EMBEDDED_GAMEPAD_JS.to_string())
    } else {
        EMBEDDED_GAMEPAD_JS.to_string()
    };

    Response::builder()
        .header(header::CONTENT_TYPE, "application/javascript")
        .body(content)
        .unwrap()
        .into_response()
}

async fn status_handler(State(state): State<Arc<AppState>>) -> Json<StatusResponse> {
    Json(StatusResponse {
        status: "RUNNING",
        virtual_gamepad_enabled: state.virtual_gamepad.is_some(),
        active_clients: state.active_clients.load(Ordering::Relaxed),
        total_reports_received: state.total_reports.load(Ordering::Relaxed),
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

    if let Some(ref vpad) = state.virtual_gamepad {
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
    State(state): State<Arc<AppState>>,
) -> impl IntoResponse {
    ws.on_upgrade(|socket| handle_socket(socket, state))
}

async fn handle_socket(mut socket: WebSocket, state: Arc<AppState>) {
    state.active_clients.fetch_add(1, Ordering::SeqCst);
    info!("New web gamepad client connected (total active: {})", state.active_clients.load(Ordering::Relaxed));

    while let Some(msg) = socket.next().await {
        let msg = match msg {
            Ok(m) => m,
            Err(e) => {
                warn!("WebSocket error: {}", e);
                break;
            }
        };

        match msg {
            Message::Text(text) => {
                if let Ok(report) = serde_json::from_str::<GamepadReport>(&text) {
                    state.total_reports.fetch_add(1, Ordering::Relaxed);
                    if let Some(ref vpad) = state.virtual_gamepad {
                        if let Err(e) = vpad.send_report(&report) {
                            error!("Error dispatching report to uinput: {}", e);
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

                    let report = GamepadReport {
                        buttons: btns,
                        lx,
                        ly,
                        rx,
                        ry,
                        lt,
                        rt,
                    };

                    state.total_reports.fetch_add(1, Ordering::Relaxed);
                    if let Some(ref vpad) = state.virtual_gamepad {
                        let _ = vpad.send_report(&report);
                    }
                }
            }
            Message::Close(_) => break,
            _ => {}
        }
    }

    state.active_clients.fetch_sub(1, Ordering::SeqCst);
    info!("Web gamepad client disconnected (remaining: {})", state.active_clients.load(Ordering::Relaxed));
}
