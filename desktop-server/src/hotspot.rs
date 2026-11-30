//! Drives the standalone `quack-hotspot` helper: diagnostics without root, then `pkexec ... up --json`
//! whose stdout is one JSON event per line. Closing its stdin stops the hotspot and restores Wi-Fi.
use serde_json::{json, Value};
use std::collections::BTreeSet;
use std::io::{BufRead, BufReader};
use std::path::PathBuf;
use std::process::{Child, ChildStdin, Command, Stdio};
use std::sync::{Arc, Mutex};

const INSTALL_PATH: &str = "/usr/local/bin/quack-hotspot";

#[derive(Clone, Default)]
pub struct HotspotView {
    /// Latest `quack-hotspot check --json` report
    pub check: Option<Value>,
    pub checking: bool,
    pub installing: bool,
    pub starting: bool,
    /// The helper's "up" event while the hotspot runs
    pub up: Option<Value>,
    pub stopping: bool,
    /// Phones that joined and got an address (MACs)
    pub clients: BTreeSet<String>,
    /// {"code","message","learn_more"} from a failed check, install or start
    pub error: Option<Value>,
    /// Set when the laptop's own Wi-Fi moved off the hotspot channel mid-session
    pub upstream_warning: Option<String>,
}

#[derive(Clone)]
pub struct HotspotCtl {
    view: Arc<Mutex<HotspotView>>,
    stdin: Arc<Mutex<Option<ChildStdin>>>,
    child: Arc<Mutex<Option<Child>>>,
}

/// The installed helper, else one on PATH, else the sibling dev build next to this repo
fn helper() -> Option<PathBuf> {
    let installed = PathBuf::from(INSTALL_PATH);
    if installed.exists() {
        return Some(installed);
    }
    if let Some(found) = std::env::var_os("PATH")
        .into_iter()
        .flat_map(|p| std::env::split_paths(&p).collect::<Vec<_>>())
        .map(|dir| dir.join("quack-hotspot"))
        .find(|p| p.exists())
    {
        return Some(found);
    }
    let dev = PathBuf::from(concat!(env!("CARGO_MANIFEST_DIR"), "/../../quack-hotspot/target/release/quack-hotspot"));
    dev.exists().then_some(dev)
}

fn missing_helper() -> Value {
    json!({
        "code": "helper_missing",
        "message": "The quack-hotspot helper isn't installed or built.",
        "learn_more": "Hotspot mode uses the separate quack-hotspot tool. Build it (cargo build --release in the quack-hotspot \
project), then use Install here, or install it yourself with: pkexec ./target/release/quack-hotspot install"
    })
}

impl HotspotCtl {
    pub fn new() -> Self {
        HotspotCtl {
            view: Arc::new(Mutex::new(HotspotView::default())),
            stdin: Arc::new(Mutex::new(None)),
            child: Arc::new(Mutex::new(None)),
        }
    }

    pub fn view(&self) -> HotspotView {
        self.view.lock().unwrap().clone()
    }

    pub fn clear_error(&self) {
        self.view.lock().unwrap().error = None;
    }

    /// Runs diagnostics in the background (no root needed); results land in `view().check`
    pub fn check(&self) {
        let view = Arc::clone(&self.view);
        view.lock().unwrap().checking = true;
        std::thread::spawn(move || {
            // The helper reads NetworkManager's cached scan, which can miss nearby 2.4 GHz networks; refresh it
            let _ = Command::new("nmcli").args(["-t", "device", "wifi", "list", "--rescan", "yes"]).output();
            let report = helper().map(|bin| {
                Command::new(bin)
                    .args(["check", "--json"])
                    .output()
                    .ok()
                    .and_then(|o| serde_json::from_slice::<Value>(&o.stdout).ok())
            });
            let mut v = view.lock().unwrap();
            v.checking = false;
            match report {
                Some(Some(report)) => v.check = Some(report),
                Some(None) => v.error = Some(json!({ "code": "check_failed", "message": "The hotspot diagnostics failed to run.", "learn_more": "" })),
                None => v.error = Some(missing_helper()),
            }
        });
    }

    /// One-time install of the helper with its polkit rule; asks for the password once
    pub fn install(&self) {
        let view = Arc::clone(&self.view);
        let this = self.clone();
        view.lock().unwrap().installing = true;
        std::thread::spawn(move || {
            let Some(bin) = helper() else {
                let mut v = view.lock().unwrap();
                v.installing = false;
                v.error = Some(missing_helper());
                return;
            };
            let ok = Command::new("pkexec").arg(bin).arg("install").status().is_ok_and(|s| s.success());
            {
                let mut v = view.lock().unwrap();
                v.installing = false;
                if !ok {
                    v.error = Some(json!({
                        "code": "install_failed",
                        "message": "The helper wasn't installed (password prompt cancelled or denied).",
                        "learn_more": ""
                    }));
                }
            }
            this.check();
        });
    }

    /// Starts `up --json` with extra args (`--band 5`, `--switch-to <uuid>`, `--upstream-off`)
    pub fn start(&self, args: Vec<String>) {
        if self.child.lock().unwrap().is_some() {
            return;
        }
        {
            let mut v = self.view.lock().unwrap();
            v.starting = true;
            v.error = None;
            v.up = None;
            v.clients.clear();
            v.upstream_warning = None;
        }
        let spawned = Command::new("pkexec")
            .arg(INSTALL_PATH)
            .args(["up", "--json"])
            .args(&args)
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::null())
            .spawn();
        let mut child = match spawned {
            Ok(c) => c,
            Err(e) => {
                let mut v = self.view.lock().unwrap();
                v.starting = false;
                v.error = Some(json!({ "code": "spawn_failed", "message": format!("Couldn't run pkexec: {e}"), "learn_more": "" }));
                return;
            }
        };
        *self.stdin.lock().unwrap() = child.stdin.take();
        let stdout = child.stdout.take().unwrap();
        *self.child.lock().unwrap() = Some(child);
        let this = self.clone();
        std::thread::spawn(move || {
            for line in BufReader::new(stdout).lines().map_while(Result::ok) {
                let Ok(event) = serde_json::from_str::<Value>(&line) else { continue };
                this.on_event(event);
            }
            this.on_exit();
        });
    }

    fn on_event(&self, event: Value) {
        let mut v = self.view.lock().unwrap();
        match event["event"].as_str().unwrap_or("") {
            "up" => {
                v.starting = false;
                v.up = Some(event);
            }
            "error" => {
                v.starting = false;
                v.error = Some(event);
            }
            "client" => {
                let mac = event["mac"].as_str().unwrap_or("").to_string();
                // Only count a client once it has an address, i.e. it can open the joystick page
                if event["connected"].as_bool() == Some(true) && !event["ip"].is_null() {
                    v.clients.insert(mac);
                    return;
                }
                if event["connected"].as_bool() == Some(false) {
                    v.clients.remove(&mac);
                }
            }
            "upstream" => {
                v.upstream_warning = None;
                if event["same_channel"].as_bool() == Some(false) {
                    v.upstream_warning = Some("The laptop's Wi-Fi moved to another channel: the radio now alternates channels and lag goes up. Stop and start the hotspot to follow it.".into());
                }
            }
            _ => {}
        }
    }

    fn on_exit(&self) {
        if let Some(mut child) = self.child.lock().unwrap().take() {
            let status = child.wait();
            let mut v = self.view.lock().unwrap();
            // pkexec exits 126/127 when the user cancels or isn't authorized
            let denied = status.is_ok_and(|s| matches!(s.code(), Some(126) | Some(127)));
            if denied && v.error.is_none() && v.up.is_none() {
                v.error = Some(json!({
                    "code": "not_authorized",
                    "message": "Starting the hotspot wasn't authorized.",
                    "learn_more": "The helper's polkit rule lets an active local session start it without a password. If you're asked for one and cancel, or run this over SSH, the start is refused. Reinstalling the helper restores the rule."
                }));
            }
        }
        *self.stdin.lock().unwrap() = None;
        let mut v = self.view.lock().unwrap();
        v.starting = false;
        v.stopping = false;
        v.up = None;
        v.clients.clear();
    }

    /// Closing stdin makes the helper tear down and restore the laptop's Wi-Fi; `view().up` clears once done
    pub fn stop(&self) {
        if self.stdin.lock().unwrap().take().is_some() {
            self.view.lock().unwrap().stopping = true;
        }
    }

    pub fn is_active(&self) -> bool {
        self.child.lock().unwrap().is_some()
    }

    /// Blocks until the helper exited (for app shutdown, so Wi-Fi is restored before we quit)
    pub fn stop_and_wait(&self) {
        self.stop();
        for _ in 0..600 {
            if !self.is_active() {
                return;
            }
            std::thread::sleep(std::time::Duration::from_millis(100));
        }
    }
}
