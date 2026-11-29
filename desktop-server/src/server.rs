use crate::{serve_index, ws_handler, AppState, ConnInfo};
use axum::routing::get;
use axum::Router;
use std::sync::{Arc, Mutex};
use tokio::runtime::Handle;
use tower_http::compression::CompressionLayer;
use tower_http::services::ServeDir;
use tracing::{error, info};

/// Serving on/off for the GUI toggle and the terminal. Stopping also closes connected players
/// (their sockets watch `AppState::serving`).
pub struct ServerControl {
    rt: Handle,
    state: Arc<AppState>,
    host: String,
    pub port: u16,
    pub error: Mutex<Option<String>>,
}

impl ServerControl {
    pub fn new(rt: Handle, state: Arc<AppState>, host: String, port: u16) -> Self {
        ServerControl { rt, state, host, port, error: Mutex::new(None) }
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
            .with_state(Arc::clone(&self.state));
        info!("Web server listening on http://{}:{}", self.host, self.port);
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

    fn bind(&self) -> Result<tokio::net::TcpListener, String> {
        let addr = format!("{}:{}", self.host, self.port);
        let std_listener = std::net::TcpListener::bind(&addr).map_err(|e| format!("Can't listen on {addr}: {e}"))?;
        std_listener.set_nonblocking(true).map_err(|e| e.to_string())?;
        let _guard = self.rt.enter();
        tokio::net::TcpListener::from_std(std_listener).map_err(|e| e.to_string())
    }

    pub fn stop(&self) {
        self.state.serving.send_replace(false);
    }
}
