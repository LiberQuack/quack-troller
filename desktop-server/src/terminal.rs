use crate::ble::{BleHost, PAGE_URL};
use crate::hotspot::{HotspotCtl, HotspotView};
use crate::network::NetworkAdapter;
use crate::qr::render_terminal_qr;
use crate::server::ServerControl;
use crate::AppState;
use serde_json::Value;
use std::sync::mpsc::{Receiver, RecvTimeoutError};
use std::sync::Arc;
use std::time::{Duration, Instant};

pub const LEARN_SAME_NETWORK: &str = "Phones on the same Wi-Fi as this PC can open the joystick directly. Some routers \
isolate Wi-Fi clients from each other (common on guest, hotel and mesh networks): the page then never loads. Use the \
hotspot in that case.";

fn help() {
    println!("\n  Commands: [h] hotspot on/off   [b] Bluetooth on/off   [s] serving on/off   [p] players   [q] quit\n");
}

pub fn run(state: Arc<AppState>, server: Arc<ServerControl>, hotspot: HotspotCtl, ble: Arc<BleHost>, lan: NetworkAdapter) {
    let lines = stdin_lines();
    help();
    let mut shown = Shown::default();
    loop {
        let line = match lines.recv_timeout(Duration::from_millis(300)) {
            Ok(l) => l,
            Err(RecvTimeoutError::Timeout) => {
                follow_hotspot(&hotspot, &server, &mut shown);
                continue;
            }
            Err(RecvTimeoutError::Disconnected) => return,
        };
        match line.trim() {
            "q" => return,
            "s" => toggle_serving(&server, &lan),
            "p" => print_players(&state),
            "b" => toggle_bluetooth(&ble),
            "h" if hotspot.is_active() => {
                println!("  Stopping the hotspot and restoring the laptop's Wi-Fi...");
                hotspot.stop();
                wait(&hotspot, |v| v.up.is_none() && !v.stopping, 60);
                println!("  Hotspot off. Phones on {} can use http://{}:{}", lan.name, lan.ip, server.port());
            }
            "h" => {
                shown = Shown::default();
                hotspot_flow(&hotspot, &server, &ble, &lines);
            }
            "" => {}
            _ => help(),
        }
    }
}

fn stdin_lines() -> Receiver<String> {
    let (tx, rx) = std::sync::mpsc::channel();
    std::thread::spawn(move || {
        for line in std::io::stdin().lines().map_while(Result::ok) {
            if tx.send(line).is_err() {
                return;
            }
        }
    });
    rx
}

fn ask(lines: &Receiver<String>, prompt: &str) -> String {
    println!("{prompt}");
    lines.recv().unwrap_or_default().trim().to_string()
}

fn wait(hotspot: &HotspotCtl, done: impl Fn(&HotspotView) -> bool, secs: u64) -> HotspotView {
    let deadline = Instant::now() + Duration::from_secs(secs);
    loop {
        let v = hotspot.view();
        if done(&v) || Instant::now() > deadline {
            return v;
        }
        std::thread::sleep(Duration::from_millis(150));
    }
}

pub const LEARN_BLUETOOTH_MODE: &str = "No Wi-Fi needed: each phone connects to this PC over Bluetooth from the \
joystick page published online (it needs HTTPS for Web Bluetooth, and once loaded works without internet). Works in \
Chrome or Edge on Android; iPhone browsers and Firefox don't support Web Bluetooth. Expect a 50-60 ms round trip \
shown on the phone (Android's Bluetooth timing): playable, but Wi-Fi on the same channel is faster.";

fn toggle_bluetooth(ble: &Arc<BleHost>) {
    if ble.status().on {
        ble.stop();
        println!("  Bluetooth mode off (Bluetooth players disconnected).");
        return;
    }
    ble.start();
    let deadline = Instant::now() + Duration::from_secs(15);
    while ble.status().starting && Instant::now() < deadline {
        std::thread::sleep(Duration::from_millis(100));
    }
    if let Some(e) = ble.status().error {
        println!("  ! {e}");
        return;
    }
    println!("\n  Bluetooth mode on. On each phone (Chrome on Android):\n");
    println!("{}", render_terminal_qr(PAGE_URL));
    println!("  1. Open {PAGE_URL}\n  2. Tap “Connect to PC”\n  3. Pick “Quack-Troller”");
    print_learn(LEARN_BLUETOOTH_MODE);
}

fn toggle_serving(server: &ServerControl, lan: &NetworkAdapter) {
    if server.is_serving() {
        server.stop();
        println!("  Joystick server stopped (players disconnected).");
        return;
    }
    match server.start() {
        Ok(()) => println!("  Serving the joystick at http://{}:{}", lan.ip, server.port()),
        Err(e) => println!("  ! {e}"),
    }
}

fn print_players(state: &AppState) {
    let mgr = state.slot_manager.lock().unwrap();
    let players: Vec<_> = mgr.slots.iter().filter(|s| s.connected).collect();
    if players.is_empty() {
        println!("  No players connected.");
        return;
    }
    for s in players {
        let ms = s.latency_ms.map_or("–".into(), |m| format!("{m:.0} ms"));
        println!("  P{}: {ms} over {}", s.slot, s.transport);
    }
}

fn print_learn(text: &str) {
    if !text.is_empty() {
        println!("    Why: {text}");
    }
}

fn print_error(e: &Value) {
    println!("  ! {}", e["message"].as_str().unwrap_or("Something went wrong"));
    print_learn(e["learn_more"].as_str().unwrap_or(""));
}

/// What the background follower already printed, so each notice appears once
#[derive(Default)]
struct Shown {
    joystick: bool,
    warning: Option<String>,
}

/// Prints the joystick QR once the first phone joined the hotspot Wi-Fi, and mid-session warnings
fn follow_hotspot(hotspot: &HotspotCtl, server: &ServerControl, shown: &mut Shown) {
    let v = hotspot.view();
    let Some(up) = v.up else { return };
    if v.upstream_warning != shown.warning {
        shown.warning = v.upstream_warning.clone();
        if let Some(w) = &v.upstream_warning {
            println!("  ! {w}");
        }
    }
    if shown.joystick || v.clients.is_empty() {
        return;
    }
    shown.joystick = true;
    let url = format!("http://{}:{}", up["gateway"].as_str().unwrap_or(""), server.port());
    println!("\n  A phone joined the hotspot. Step 2: open the joystick\n");
    println!("{}", render_terminal_qr(&url));
    println!("  {url}  (or http://joy.home.arpa:{})", server.port());
}

fn hotspot_flow(hotspot: &HotspotCtl, server: &ServerControl, ble: &Arc<BleHost>, lines: &Receiver<String>) {
    println!("  Checking what this PC's Wi-Fi can do...");
    hotspot.clear_error();
    hotspot.check();
    let v = wait(hotspot, |v| !v.checking, 30);
    if let Some(e) = v.error {
        print_error(&e);
        return;
    }
    let Some(mut report) = v.check else { return };

    if report["installed"].as_bool() != Some(true) {
        println!("  The hotspot needs a small system helper, installed once.");
        print_learn(issue_learn(&report, "not_installed"));
        if ask(lines, "  Install it now? It asks for your password once. [Y/n]").eq_ignore_ascii_case("n") {
            return;
        }
        hotspot.install();
        let v = wait(hotspot, |v| !v.installing && !v.checking, 120);
        if let Some(e) = v.error {
            print_error(&e);
            return;
        }
        let Some(r) = v.check else { return };
        report = r;
    }

    for issue in report["issues"].as_array().into_iter().flatten() {
        let level = issue["level"].as_str().unwrap_or("");
        if level == "info" || issue["id"] == "not_installed" {
            continue;
        }
        println!("  {} {}", if_error(level), issue["title"].as_str().unwrap_or(""));
        println!("    {}", issue["message"].as_str().unwrap_or(""));
        if let Some(fix) = issue["fix"].as_str().filter(|f| !f.is_empty()) {
            println!("    Fix: {fix}");
        }
        if level == "error" {
            print_learn(issue["learn_more"].as_str().unwrap_or(""));
        }
    }
    if report["issues"].as_array().into_iter().flatten().any(|i| i["level"] == "error" && i["id"] != "not_installed") {
        return;
    }

    let five = &report["five_ghz"];
    if five["ok"].as_bool() == Some(true) {
        println!("  Starting a 5 GHz hotspot on channel {}...", five["channel"]);
        if start(hotspot, server, vec!["--band".into(), "5".into()]) {
            return;
        }
    }
    if five["ok"].as_bool() != Some(true) {
        println!("  A 5 GHz hotspot isn't possible: {}", five["message"].as_str().unwrap_or(""));
        print_learn(five["learn_more"].as_str().unwrap_or(""));
    }
    options_menu(hotspot, server, ble, lines, &report);
}

fn if_error(level: &str) -> &'static str {
    match level {
        "error" => "✖",
        _ => "!",
    }
}

fn issue_learn<'a>(report: &'a Value, id: &str) -> &'a str {
    report["issues"]
        .as_array()
        .into_iter()
        .flatten()
        .find(|i| i["id"] == id)
        .and_then(|i| i["learn_more"].as_str())
        .unwrap_or("")
}

/// The fallback choices when 5 GHz can't be used; mirrors the GUI's popup
fn options_menu(hotspot: &HotspotCtl, server: &ServerControl, ble: &Arc<BleHost>, lines: &Receiver<String>, report: &Value) {
    let two = &report["two_ghz"];
    let same_channel = two["same_channel"].as_bool() == Some(true);
    let mut choices: Vec<(String, Vec<String>)> = Vec::new();
    if same_channel && two["ok"].as_bool() == Some(true) {
        choices.push(("Start a 2.4 GHz hotspot on your Wi-Fi's channel (low lag)".into(), vec![]));
    }
    if !same_channel {
        for n in report["networks_2g"].as_array().into_iter().flatten() {
            let label = format!(
                "Switch the laptop to “{}” (2.4 GHz, channel {}, signal {}%) and start: lowest lag, internet kept",
                n["name"].as_str().unwrap_or(""),
                n["channel"],
                n["signal"]
            );
            choices.push((label, vec!["--switch-to".into(), n["uuid"].as_str().unwrap_or("").to_string()]));
        }
        if two["ok"].as_bool() == Some(true) {
            choices.push(("2.4 GHz hotspot keeping the current Wi-Fi (100+ ms lag)".into(), vec![]));
        }
    }
    choices.push(("2.4 GHz hotspot, disconnect the laptop's Wi-Fi meanwhile (low lag, no internet)".into(), vec!["--upstream-off".into()]));
    loop {
        println!("\n  How do you want to continue?");
        for (i, (label, _)) in choices.iter().enumerate() {
            println!("   {}) {label}", i + 1);
        }
        println!("   {}) Use the same Wi-Fi network instead (no hotspot)", choices.len() + 1);
        println!("   b) Use Bluetooth instead (no Wi-Fi; Chrome on Android)\n   ?) Explain the options      Enter) cancel");
        let answer = ask(lines, "  Choice:");
        if answer == "b" {
            toggle_bluetooth(ble);
            return;
        }
        if answer == "?" {
            let learn = &report["learn"];
            for key in ["switch", "channel_hop", "upstream_off", "bluetooth"] {
                println!("\n  {}", learn[key].as_str().unwrap_or(""));
            }
            println!("\n  {LEARN_SAME_NETWORK}");
            continue;
        }
        let Ok(n) = answer.parse::<usize>() else { return };
        if n == choices.len() + 1 {
            println!("  OK: phones on this PC's Wi-Fi network can scan the QR printed at startup.");
            print_learn(LEARN_SAME_NETWORK);
            return;
        }
        let Some((_, args)) = choices.get(n.wrapping_sub(1)) else { continue };
        if args.first().is_some_and(|a| a == "--switch-to") {
            println!("  Switching the laptop's Wi-Fi (a few seconds without internet)...");
        }
        if start(hotspot, server, args.clone()) {
            return;
        }
    }
}

/// Starts the helper and waits for the outcome; prints the Wi-Fi QR on success
fn start(hotspot: &HotspotCtl, server: &ServerControl, args: Vec<String>) -> bool {
    hotspot.start(args);
    let v = wait(hotspot, |v| v.up.is_some() || v.error.is_some() || (!v.starting && !hotspot.is_active()), 90);
    if let Some(e) = v.error {
        print_error(&e);
        return false;
    }
    let Some(up) = v.up else {
        println!("  ! The hotspot didn't start.");
        return false;
    };
    let ssid = up["ssid"].as_str().unwrap_or("");
    println!("\n  Hotspot on. Step 1: join the Wi-Fi\n");
    println!("{}", render_terminal_qr(up["wifi_qr"].as_str().unwrap_or("")));
    println!("  Wi-Fi: {ssid}   Password: {}", up["password"].as_str().unwrap_or(""));
    println!("  Channel {} ({}), joystick at http://{}:{}", up["channel"], up["mode"].as_str().unwrap_or(""), up["gateway"].as_str().unwrap_or(""), server.port());
    if up["same_channel"].as_bool() == Some(false) {
        println!("  ! The radio alternates between two channels: expect 100+ ms of lag.");
    }
    if !server.is_serving() {
        println!("  ! The joystick server is off: press s to serve it.");
    }
    println!("  Waiting for a phone to join...  (h stops the hotspot)");
    true
}
