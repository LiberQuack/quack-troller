use crate::{serve_index, ws_handler, AppState, ConnInfo};
use axum::http::header::CACHE_CONTROL;
use axum::http::HeaderValue;
use axum::routing::get;
use axum::Router;
use std::sync::atomic::{AtomicU16, Ordering};
use std::sync::{Arc, Mutex};
use tokio::runtime::Handle;
use tower_http::compression::CompressionLayer;
use tower_http::services::ServeDir;
use tower_http::set_header::SetResponseHeaderLayer;
use tracing::{error, info};

/// Serving on/off for the GUI toggle and the terminal. Stopping also closes connected players
/// (their sockets watch `AppState::serving`).
pub struct ServerControl {
    rt: Handle,
    state: Arc<AppState>,
    host: String,
    port: AtomicU16,
    pub error: Mutex<Option<String>>,
}

impl ServerControl {
    pub fn new(rt: Handle, state: Arc<AppState>, host: String, port: u16) -> Self {
        ServerControl { rt, state, host, port: AtomicU16::new(port), error: Mutex::new(None) }
    }

    /// The port actually listened on (the requested one may have been taken)
    pub fn port(&self) -> u16 {
        self.port.load(Ordering::Relaxed)
    }

    pub fn is_serving(&self) -> bool {
        *self.state.serving.borrow()
    }

    pub fn start(&self) -> Result<(), String> {
        if self.is_serving() {
            return Ok(());
        }
        // Bind synchronously so a taken port is reported to the caller right away
        let result = self.bind();
        *self.error.lock().unwrap() = result.as_ref().err().cloned();
        let listener = result?;
        self.state.serving.send_replace(true);
        let mut serving = self.state.serving.subscribe();
        let app = Router::new()
            .route("/", get(serve_index))
            .route("/index.html", get(serve_index))
            .route("/ws", get(ws_handler))
            .fallback_service(ServeDir::new(&self.state.web_dir))
            .layer(CompressionLayer::new())
            // Revalidate the web client on every load so an updated app never runs a stale one
            .layer(SetResponseHeaderLayer::if_not_present(CACHE_CONTROL, HeaderValue::from_static("no-cache")))
            .with_state(Arc::clone(&self.state));
        info!("Web server listening on http://{}:{}", self.host, self.port());
        self.rt.spawn(async move {
            let stopped = async move {
                let _ = serving.wait_for(|on| !*on).await;
            };
            let served = axum::serve(listener, app.into_make_service_with_connect_info::<ConnInfo>())
                .with_graceful_shutdown(stopped)
                .await;
            if let Err(e) = served {
                error!("Server error: {}", e);
            }
            info!("Web server stopped");
        });
        Ok(())
    }

    /// Binds the requested port, or the next free one: common ports like 8080 are often taken (e.g. by Steam)
    fn bind(&self) -> Result<tokio::net::TcpListener, String> {
        let requested = self.port();
        let mut first_error = String::new();
        for port in requested..requested.saturating_add(20) {
            let addr = format!("{}:{}", self.host, port);
            let std_listener = match std::net::TcpListener::bind(&addr) {
                Ok(l) => l,
                Err(e) => {
                    if first_error.is_empty() {
                        first_error = format!("Can't listen on {addr}: {e}");
                    }
                    continue;
                }
            };
            std_listener.set_nonblocking(true).map_err(|e| e.to_string())?;
            self.port.store(port, Ordering::Relaxed);
            let _guard = self.rt.enter();
            return tokio::net::TcpListener::from_std(std_listener).map_err(|e| e.to_string());
        }
        Err(first_error)
    }

    pub fn stop(&self) {
        self.state.serving.send_replace(false);
    }
}
