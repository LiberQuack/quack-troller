use crate::ble::{BleHost, PAGE_URL};
use crate::hotspot::{HotspotCtl, HotspotView};
use crate::network;
use crate::network::{HotspotLink, LinkInfo, NetworkAdapter};
use crate::qr::generate_qr_color_image;
use crate::server::ServerControl;
use crate::terminal::{LEARN_BLUETOOTH_MODE, LEARN_SAME_NETWORK};
use crate::AppState;
use eframe::egui::{self, Color32, RichText};
use serde_json::Value;
use std::collections::HashMap;
use std::sync::Arc;
use std::time::{Duration, Instant};

const YELLOW: Color32 = Color32::from_rgb(255, 213, 79);
const BLUE: Color32 = Color32::from_rgb(129, 212, 250);
const GREEN: Color32 = Color32::from_rgb(0, 230, 118);
const RED: Color32 = Color32::from_rgb(255, 82, 82);
const GREY: Color32 = Color32::from_rgb(170, 170, 170);
const CARD: Color32 = Color32::from_rgb(34, 34, 46);

/// What to do once the helper finishes its current background step
#[derive(PartialEq)]
enum Pending {
    None,
    /// Decide the hotspot flow from a fresh check
    AfterCheck,
    /// Refresh the report behind an open popup (after disconnecting Bluetooth, rechecking)
    Refresh,
    /// A 5 GHz attempt: success shows the QR, failure opens the options
    Trying5,
    /// A start chosen from the options: failure shows the error
    Starting,
    /// Hotspot stopping to start again with these arguments (applying a latency improvement)
    Restart(Vec<String>),
}

enum Popup {
    None,
    Install,
    Options,
    Error(Value),
}

pub struct DesktopGuiApp {
    state: Arc<AppState>,
    server: Arc<ServerControl>,
    hotspot: HotspotCtl,
    ble: Arc<BleHost>,
    selected_adapter: NetworkAdapter,
    all_adapters: Vec<NetworkAdapter>,
    qr_cache: HashMap<String, egui::TextureHandle>,
    copied_at: Option<Instant>,
    pending: Pending,
    popup: Popup,
    learn: Option<(String, String)>,
    report: Option<Value>,
    /// Why 5 GHz didn't work, shown on top of the options
    five_error: Option<Value>,
    selected_network: usize,
    upstream_off: bool,
    /// Joystick QR points at the published HTTPS page instead of this PC's own page
    published: bool,
    page: Page,
    adapters_read: Instant,
    /// This PC's link on the selected adapter (band, signal, speed...)
    link: Option<LinkInfo>,
    /// The running hotspot's radio and joined phones
    hotspot_link: Option<HotspotLink>,
}

impl DesktopGuiApp {
    pub fn new(
        state: Arc<AppState>,
        server: Arc<ServerControl>,
        hotspot: HotspotCtl,
        ble: Arc<BleHost>,
        primary_adapter: NetworkAdapter,
        all_adapters: Vec<NetworkAdapter>,
    ) -> Self {
        Self {
            state,
            server,
            hotspot,
            ble,
            selected_adapter: primary_adapter,
            all_adapters,
            qr_cache: HashMap::new(),
            copied_at: None,
            pending: Pending::None,
            popup: Popup::None,
            learn: None,
            report: None,
            five_error: None,
            selected_network: 0,
            upstream_off: false,
            published: true,
            page: Page::Network,
            adapters_read: Instant::now(),
            link: None,
            hotspot_link: None,
        }
    }

    fn qr(&mut self, ctx: &egui::Context, text: &str) -> Option<egui::TextureHandle> {
        if let Some(t) = self.qr_cache.get(text) {
            return Some(t.clone());
        }
        let img = generate_qr_color_image(text, 6)?;
        let tex = ctx.load_texture(format!("qr-{}", self.qr_cache.len()), img, egui::TextureOptions::NEAREST);
        self.qr_cache.insert(text.to_string(), tex.clone());
        Some(tex)
    }


    fn begin_hotspot(&mut self) {
        // The hotspot is for opening the joystick page, which this server serves
        if !self.server.is_serving() {
            let _ = self.server.start();
        }
        self.page = Page::Hotspot;
        self.hotspot.clear_error();
        self.five_error = None;
        self.upstream_off = false;
        self.selected_network = 0;
        self.hotspot.check();
        self.pending = Pending::AfterCheck;
    }

    fn start(&mut self, args: Vec<String>) {
        self.popup = Popup::None;
        self.hotspot.start(args);
    }

    /// Advances the hotspot flow as background steps finish
    fn drive(&mut self, v: &HotspotView) {
        match &self.pending {
            Pending::AfterCheck if !v.checking && !v.installing => {
                self.pending = Pending::None;
                self.after_check(v);
            }
            Pending::Refresh if !v.checking => {
                self.pending = Pending::None;
                if v.check.is_some() {
                    self.report = v.check.clone();
                }
            }
            Pending::Trying5 if v.up.is_some() => self.pending = Pending::None,
            Pending::Trying5 if v.error.is_some() && !self.hotspot.is_active() => {
                self.pending = Pending::None;
                self.five_error = v.error.clone();
                self.hotspot.clear_error();
                self.popup = Popup::Options;
            }
            Pending::Starting if v.up.is_some() => self.pending = Pending::None,
            Pending::Starting if v.error.is_some() && !self.hotspot.is_active() => {
                self.pending = Pending::None;
                self.popup = Popup::Error(v.error.clone().unwrap());
                self.hotspot.clear_error();
            }
            Pending::Restart(args) if !self.hotspot.is_active() => {
                let args = args.clone();
                self.start(args);
                self.pending = Pending::Starting;
            }
            _ => {}
        }
    }

    fn after_check(&mut self, v: &HotspotView) {
        if let Some(e) = &v.error {
            self.popup = Popup::Error(e.clone());
            self.hotspot.clear_error();
            return;
        }
        let Some(report) = v.check.clone() else { return };
        self.report = Some(report.clone());
        if report["installed"].as_bool() != Some(true) {
            self.popup = Popup::Install;
            return;
        }
        let blocking = report["issues"]
            .as_array()
            .into_iter()
            .flatten()
            .find(|i| i["level"] == "error" && i["id"] != "not_installed")
            .cloned();
        if let Some(issue) = blocking {
            self.popup = Popup::Error(serde_json::json!({
                "message": format!("{}. {} {}", issue["title"].as_str().unwrap_or(""), issue["message"].as_str().unwrap_or(""), issue["fix"].as_str().unwrap_or("")),
                "learn_more": issue["learn_more"],
            }));
            return;
        }
        if report["five_ghz"]["ok"].as_bool() == Some(true) {
            self.start(vec!["--band".into(), "5".into()]);
            self.pending = Pending::Trying5;
            return;
        }
        self.five_error = Some(report["five_ghz"].clone());
        self.popup = Popup::Options;
    }

    fn learn_button(&mut self, ui: &mut egui::Ui, title: &str, text: &str) {
        if text.is_empty() {
            return;
        }
        if ui.small_button("Learn more").clicked() {
            self.learn = Some((title.to_string(), text.to_string()));
        }
    }
}

fn status_line(v: &HotspotView, pending: &Pending) -> Option<String> {
    if v.installing {
        return Some("Installing the hotspot helper (approve the password prompt)...".into());
    }
    if v.checking {
        return Some("Checking what this PC's Wi-Fi can do...".into());
    }
    if v.stopping {
        return Some("Stopping the hotspot and restoring the laptop's Wi-Fi...".into());
    }
    if v.starting && *pending == Pending::Trying5 {
        return Some("Trying a 5 GHz hotspot...".into());
    }
    if v.starting {
        return Some("Starting the hotspot (switching Wi-Fi can take a few seconds)...".into());
    }
    None
}

fn latency_color(ms: Option<f32>) -> Color32 {
    let Some(ms) = ms else { return GREY };
    if ms < 30.0 {
        return GREEN;
    }
    if ms < 60.0 {
        return YELLOW;
    }
    RED
}

fn signal_rating(dbm: i32) -> (&'static str, Color32) {
    if dbm >= -55 {
        return ("excellent", GREEN);
    }
    if dbm >= -67 {
        return ("good", GREEN);
    }
    if dbm >= -75 {
        return ("fair", YELLOW);
    }
    ("weak", RED)
}

fn link_grid(ui: &mut egui::Ui, link: &LinkInfo) {
    egui::Grid::new("link_info").num_columns(2).spacing([18.0, 5.0]).show(ui, |ui| {
        let row = |ui: &mut egui::Ui, key: &str, value: RichText| {
            ui.label(RichText::new(key).color(GREY));
            ui.label(value);
            ui.end_row();
        };
        if !link.wireless {
            let speed = link.wired_mbps.map_or("unknown speed".to_string(), |s| format!("{s} Mbit/s"));
            row(ui, "Connection", RichText::new(format!("Wired · {speed}")));
            return;
        }
        row(ui, "Network", RichText::new(&link.ssid).strong());
        let mut band = format!("{} · channel {} · {} MHz wide", link.band(), link.channel, link.width_mhz);
        if link.dfs() {
            band.push_str(" · radar (DFS) channel");
        }
        row(ui, "Band", RichText::new(band));
        row(ui, "Standard", RichText::new(&link.standard));
        if let Some(dbm) = link.signal_dbm {
            let (rating, color) = signal_rating(dbm);
            row(ui, "Signal", RichText::new(format!("{dbm} dBm ({rating})")).color(color));
        }
        // The receive rate is that of the last frame heard, which falls to beacon speed when idle: show the best
        let best = link.rx_mbps.into_iter().chain(link.tx_mbps).fold(0f32, f32::max);
        let mbps = |v: Option<f32>| v.map_or("–".to_string(), |v| format!("{v:.0}"));
        ui.label(RichText::new("Link speed").color(GREY));
        ui.label(format!("up to {best:.0} Mbit/s")).on_hover_text(format!(
            "Sending at {} Mbit/s, last received at {} Mbit/s (drops when idle)",
            mbps(link.tx_mbps),
            mbps(link.rx_mbps)
        ));
        ui.end_row();
        let (power, color) = match link.power_save {
            true => ("On (adds latency)", YELLOW),
            false => ("Off", GREEN),
        };
        row(ui, "Power saving", RichText::new(power).color(color));
    });
}

/// Plain advice for whatever on this PC's link costs latency
fn lag_hints(link: &LinkInfo, hotspot_on: bool) -> Vec<&'static str> {
    let mut hints = Vec::new();
    if !link.wireless {
        return hints;
    }
    if link.signal_dbm.is_some_and(|d| d < -70) {
        hints.push("Weak signal: phones reach this PC through the router, so move them closer or connect the PC by cable.");
    }
    // While the hotspot runs, 2.4 GHz is chosen on purpose (it shares the laptop's channel)
    if link.band() == "2.4 GHz" && !hotspot_on {
        hints.push("2.4 GHz is crowded and shared with Bluetooth: if the router also has 5 GHz, put this PC and the phones there.");
    }
    if link.dfs() {
        hints.push("Radar (DFS) channel: the router may suddenly switch channel and freeze everyone for up to a minute. Channels 36-48 or 149-161 avoid it.");
    }
    if link.power_save {
        hints.push("Wi-Fi power saving delays packets to and from this PC (the hotspot turns it off while it runs).");
    }
    hints
}

pub const LEARN_PUBLISHED: &str = "The online page is the same joystick, published on GitHub over HTTPS. HTTPS lets phones \
use motion controls (gyro, shake). The page then connects straight to this PC over the local network: Chrome asks once to \
allow local network access (tap Allow). Loading it needs internet the first time; the hotspot shares this PC's internet \
unless its Wi-Fi is disconnected. Best in Chrome on Android.";

const LEARN_HOTSPOT: &str = "The hotspot is a Wi-Fi network created by this PC's Wi-Fi card. Phones join it directly, no \
router needed, and still get internet from this PC. When you turn it on the app checks what this card can do and guides you: \
a 5 GHz hotspot if the card allows it, otherwise the lowest-lag 2.4 GHz setup. Turning it off restores the PC's own Wi-Fi.";

#[derive(Clone, Copy, PartialEq)]
enum Page {
    Network,
    Hotspot,
    Bluetooth,
    Layouts,
}

/// An on/off switch (pill with a sliding knob, green when on) painted in `rect`, so it can't be mistaken for a tab
fn paint_switch(ui: &egui::Ui, rect: egui::Rect, on: bool, id: egui::Id) {
    let how_on = ui.ctx().animate_bool_responsive(id, on);
    let mut fill = Color32::from_rgb(70, 70, 90);
    if on {
        fill = Color32::from_rgb(0, 160, 90);
    }
    let radius = rect.height() / 2.0;
    ui.painter().rect(rect, radius, fill, egui::Stroke::NONE, egui::StrokeKind::Inside);
    let x = egui::lerp((rect.left() + radius)..=(rect.right() - radius), how_on);
    ui.painter().circle_filled(egui::pos2(x, rect.center().y), radius - 3.0, Color32::WHITE);
}

/// A sidebar entry: clicking the row opens `target`; `switch` (on, enabled) adds an on/off switch inside it.
/// Returns true when that switch was clicked.
fn nav_item(ui: &mut egui::Ui, page: &mut Page, target: Page, title: &str, state: (&str, Color32), switch: Option<(bool, bool)>, hint: &str) -> bool {
    let (rect, row) = ui.allocate_exact_size(egui::vec2(ui.available_width(), 56.0), egui::Sense::click());
    let row = row.on_hover_text(hint);
    let selected = *page == target;
    let mut fill = Color32::TRANSPARENT;
    if row.hovered() {
        fill = Color32::from_rgb(30, 31, 44);
    }
    if selected {
        fill = Color32::from_rgb(40, 42, 64);
    }
    let painter = ui.painter();
    painter.rect_filled(rect, 8.0, fill);
    if selected {
        painter.rect_filled(egui::Rect::from_min_size(rect.min, egui::vec2(3.0, rect.height())), 2.0, YELLOW);
    }
    let wrap = rect.width() - 14.0 - 64.0;
    let title_galley = painter.layout(title.to_string(), egui::FontId::proportional(15.0), Color32::WHITE, wrap);
    let state_galley = painter.layout(state.0.to_string(), egui::FontId::proportional(11.5), state.1, wrap);
    let top = rect.center().y - (title_galley.size().y + 2.0 + state_galley.size().y) / 2.0;
    let state_top = top + title_galley.size().y + 2.0;
    painter.galley(egui::pos2(rect.left() + 14.0, top), title_galley, Color32::WHITE);
    painter.galley(egui::pos2(rect.left() + 14.0, state_top), state_galley, state.1);

    // Painted over the row rather than laid out, so the next row starts right below this one
    let mut toggled = false;
    if let Some((on, enabled)) = switch {
        let switch_rect = egui::Rect::from_center_size(egui::pos2(rect.right() - 34.0, rect.center().y), egui::vec2(42.0, 24.0));
        let sense = match enabled {
            true => egui::Sense::click(),
            false => egui::Sense::hover(),
        };
        let response = ui.interact(switch_rect, row.id.with("switch"), sense);
        paint_switch(ui, switch_rect, on, response.id);
        toggled = response.clicked();
    }
    if row.clicked() || toggled {
        *page = target;
    }
    ui.add_space(4.0);
    toggled
}

fn page_title(ui: &mut egui::Ui, title: &str, subtitle: &str) {
    ui.label(RichText::new(title).size(20.0).strong());
    ui.label(RichText::new(subtitle).size(12.5).color(GREY));
    ui.add_space(14.0);
}

fn busy_row(ui: &mut egui::Ui, text: &str) {
    ui.horizontal(|ui| {
        ui.add_space((ui.available_width() - 360.0).max(0.0) / 2.0);
        ui.spinner();
        ui.label(text);
    });
}

/// What an inactive page shows: what it is and one button to turn it on. Returns true when clicked.
fn off_state(ui: &mut egui::Ui, headline: &str, text: &str, button: &str) -> bool {
    ui.add_space(16.0);
    ui.label(RichText::new(headline).size(16.0).color(GREY));
    ui.label(text);
    ui.add_space(10.0);
    let clicked = ui.button(RichText::new(button).strong()).clicked();
    ui.add_space(4.0);
    clicked
}

impl eframe::App for DesktopGuiApp {
    fn ui(&mut self, ui: &mut egui::Ui, _frame: &mut eframe::Frame) {
        let ctx = ui.ctx().clone();
        ctx.request_repaint_after(Duration::from_millis(300));
        let mut visuals = egui::Visuals::dark();
        visuals.override_text_color = Some(Color32::WHITE);
        visuals.panel_fill = Color32::from_rgb(22, 22, 29);
        ctx.set_visuals(visuals);

        let v = self.hotspot.view();
        self.drive(&v);
        self.refresh_adapters(v.up.as_ref().and_then(|up| up["iface"].as_str()));

        egui::Panel::left("sidebar").exact_size(280.0).resizable(false).show(ui, |ui| {
            self.sidebar(ui, &v);
        });

        egui::CentralPanel::default().show(ui, |ui| {
            egui::ScrollArea::vertical().show(ui, |ui| {
                ui.vertical_centered(|ui| {
                    ui.add_space(12.0);
                    match self.page {
                        Page::Network => self.page_network(ui, &ctx, &v),
                        Page::Hotspot => self.page_hotspot(ui, &ctx, &v),
                        Page::Bluetooth => self.page_bluetooth(ui, &ctx),
                        Page::Layouts => self.page_layouts(ui, &ctx, &v),
                    }
                });
            });
        });

        self.popups(&ctx);
    }
}

impl DesktopGuiApp {
    /// IP addresses change when the laptop moves to another Wi-Fi network (the hotspot can do that), so
    /// the list behind the same-network QR is re-read every few seconds
    fn refresh_adapters(&mut self, hotspot_iface: Option<&str>) {
        if self.adapters_read.elapsed() < Duration::from_secs(3) {
            return;
        }
        self.adapters_read = Instant::now();
        let fresh = network::select_network_adapter(None, None);
        self.all_adapters = fresh.all_candidates.into_iter().filter(|a| a.name != "qh0").collect();
        let same = self.all_adapters.iter().find(|a| a.name == self.selected_adapter.name).cloned();
        self.selected_adapter = same.unwrap_or(fresh.primary);
        self.link = network::link_info(&self.selected_adapter.name);
        self.hotspot_link = hotspot_iface.and_then(network::hotspot_link);
    }

    fn sidebar(&mut self, ui: &mut egui::Ui, v: &HotspotView) {
        ui.add_space(10.0);
        ui.heading(RichText::new("Quack-Troller").size(22.0).strong().color(YELLOW));
        ui.label(RichText::new("Use your phone as a wireless gamepad").size(12.0).color(BLUE));
        ui.add_space(16.0);
        ui.label(RichText::new("CONNECTIONS").size(11.0).color(GREY));
        ui.add_space(6.0);

        let serving = self.server.is_serving();
        let mut state = ("Off".to_string(), GREY);
        if serving {
            state = (format!("On · {}:{}", self.selected_adapter.ip, self.server.port()), GREEN);
        }
        if let Some(e) = self.server.error.lock().unwrap().clone().filter(|_| !serving) {
            state = (e, RED);
        }
        let hint = "The joystick server: phones on this PC's network open the controller page (the hotspot uses it too)";
        if nav_item(ui, &mut self.page, Page::Network, "Same Wi-Fi network", (&state.0, state.1), Some((serving, true)), hint) {
            self.toggle_server();
        }

        let busy = v.checking || v.installing || v.starting || v.stopping;
        let mut state = ("Off".to_string(), GREY);
        if busy {
            state = ("Starting...".to_string(), BLUE);
        }
        if v.stopping {
            state = ("Stopping...".to_string(), BLUE);
        }
        if let Some(up) = &v.up {
            state = (format!("On · {}", up["ssid"].as_str().unwrap_or("")), GREEN);
        }
        let on = self.hotspot.is_active() || busy;
        let hint = "A Wi-Fi network from this PC that phones join directly";
        if nav_item(ui, &mut self.page, Page::Hotspot, "Wi-Fi hotspot", (&state.0, state.1), Some((on, !busy)), hint) {
            match on {
                true => self.hotspot.stop(),
                false => self.begin_hotspot(),
            }
        }

        let bt = self.ble.status();
        let mut state = ("Off", GREY);
        if bt.starting {
            state = ("Starting...", BLUE);
        }
        if bt.on {
            state = ("On", GREEN);
        }
        if bt.error.is_some() {
            state = ("Couldn't start", RED);
        }
        let hint = "Phones connect over Bluetooth from the online page (no Wi-Fi needed)";
        if nav_item(ui, &mut self.page, Page::Bluetooth, "Bluetooth", state, Some((bt.on || bt.starting, !bt.starting)), hint) {
            match bt.on {
                true => self.ble.stop(),
                false => self.ble.start(),
            }
        }

        ui.add_space(6.0);
        ui.separator();
        ui.add_space(6.0);
        let layout = self.active_layout_name();
        let hint = "Edit the controller layouts, in this PC's browser or on a phone";
        nav_item(ui, &mut self.page, Page::Layouts, "Layouts", (&format!("Active: {layout}"), GREY), None, hint);

        ui.add_space(6.0);
        ui.separator();
        ui.add_space(6.0);
        ui.label(RichText::new("PLAYERS").size(11.0).color(GREY));
        ui.add_space(4.0);
        self.players(ui);
    }

    fn active_layout_name(&self) -> String {
        let Ok(doc) = self.state.layouts.try_read() else { return String::new() };
        let active = doc["activeLayoutId"].as_str().unwrap_or("");
        let layouts = doc["layouts"].as_array().cloned().unwrap_or_default();
        let found = layouts.iter().find(|l| l["id"].as_str() == Some(active)).or(layouts.first());
        found.and_then(|l| l["name"].as_str()).unwrap_or("Default").to_string()
    }

    fn toggle_server(&mut self) {
        if self.server.is_serving() {
            self.server.stop();
            return;
        }
        let _ = self.server.start();
    }

    fn page_network(&mut self, ui: &mut egui::Ui, ctx: &egui::Context, v: &HotspotView) {
        page_title(ui, "Same Wi-Fi network", "Phones connected to the same Wi-Fi as this PC");
        if !self.server.is_serving() {
            self.server_off(ui);
            return;
        }
        self.same_network(ui, ctx);
        self.connection_quality(ui, v.up.is_some());
        if v.up.is_some() {
            ui.add_space(12.0);
            ui.label(RichText::new("The hotspot is on: its own codes are on the Wi-Fi hotspot page.").size(12.0).color(GREY));
        }
    }

    fn page_hotspot(&mut self, ui: &mut egui::Ui, ctx: &egui::Context, v: &HotspotView) {
        page_title(ui, "Wi-Fi hotspot", "A Wi-Fi network from this PC that phones join directly");
        if let Some(text) = status_line(v, &self.pending) {
            busy_row(ui, &text);
            return;
        }
        if v.up.is_none() {
            let text = "Phones join it directly: no router needed, and they still get internet from this PC.";
            if off_state(ui, "The hotspot is off", text, "Turn on the hotspot") {
                self.begin_hotspot();
            }
            self.learn_button(ui, "How the hotspot works", LEARN_HOTSPOT);
            return;
        }
        if !self.server.is_serving() {
            ui.label(RichText::new("! The joystick server is off: phones can join the Wi-Fi but not open the page.").color(YELLOW));
            if ui.button("Turn on the joystick server").clicked() {
                self.toggle_server();
            }
            ui.add_space(8.0);
        }
        self.hotspot_cards(ui, ctx, v);
    }

    fn page_bluetooth(&mut self, ui: &mut egui::Ui, ctx: &egui::Context) {
        page_title(ui, "Bluetooth", "Phones connect over Bluetooth, no Wi-Fi needed");
        let bt = self.ble.status();
        if bt.starting {
            busy_row(ui, "Starting Bluetooth...");
            return;
        }
        if let Some(e) = &bt.error {
            ui.label(RichText::new(e).color(RED));
        }
        if !bt.on {
            let text = "Phones open the online joystick page and connect to this PC over Bluetooth.";
            if off_state(ui, "Bluetooth is off", text, "Turn on Bluetooth") {
                self.ble.start();
            }
            self.learn_button(ui, "Bluetooth mode", LEARN_BLUETOOTH_MODE);
            return;
        }
        self.qr_card(ui, ctx, PAGE_URL);
        ui.label(RichText::new(format!("1. Open {PAGE_URL}")).size(13.0));
        ui.label(RichText::new("2. Tap “Connect to PC”   3. Pick this PC").size(13.0));
        ui.add_space(4.0);
        ui.label(RichText::new("Chrome or Edge on Android").size(12.0).color(GREY));
        self.learn_button(ui, "Bluetooth mode", LEARN_BLUETOOTH_MODE);
    }

    /// The layout editor is the joystick web page in manager mode (no player slot): here in the browser,
    /// or on a phone through each Wi-Fi way the page is reachable right now
    fn page_layouts(&mut self, ui: &mut egui::Ui, ctx: &egui::Context, v: &HotspotView) {
        page_title(ui, "Layouts", "Edit the controller layouts. Changes reach connected phones right away.");
        if !self.server.is_serving() {
            self.server_off(ui);
            return;
        }
        let port = self.server.port();
        if ui.button(RichText::new("Open in this PC's browser").size(15.0).strong()).clicked() {
            let _ = std::process::Command::new("xdg-open").arg(format!("http://127.0.0.1:{port}/?manage=1&autocommit=1")).spawn();
        }
        ui.add_space(18.0);
        ui.label(RichText::new("Or edit on a phone").size(16.0).strong());
        ui.add_space(8.0);
        let mut ways = vec![("Phones on the same Wi-Fi", format!("http://{}:{port}/?manage=1&autocommit=1", self.selected_adapter.ip))];
        if let Some(gateway) = v.up.as_ref().and_then(|up| up["gateway"].as_str()) {
            ways.push(("Phones on the hotspot", format!("http://{gateway}:{port}/?manage=1&autocommit=1")));
        }
        ui.columns(ways.len(), |cols| {
            for (col, (title, url)) in cols.iter_mut().zip(&ways) {
                col.vertical_centered(|ui| {
                    ui.label(RichText::new(*title).size(14.0));
                    ui.add_space(6.0);
                    self.qr_card(ui, ctx, url);
                    ui.label(RichText::new(url).size(12.0).monospace().color(GREEN));
                });
            }
        });
        if self.ble.status().on {
            ui.add_space(12.0);
            let note = "Bluetooth players keep their layouts on their phone: they edit them from the page's Layout button.";
            ui.label(RichText::new(note).size(12.0).color(GREY));
        }
    }

    /// Band, signal and speed of this PC's link, with what to do about anything that adds lag
    fn connection_quality(&mut self, ui: &mut egui::Ui, hotspot_on: bool) {
        let Some(link) = self.link.clone() else { return };
        ui.add_space(16.0);
        ui.separator();
        ui.add_space(8.0);
        ui.label(RichText::new("This PC's connection").size(16.0).strong());
        ui.add_space(6.0);
        ui.horizontal(|ui| {
            ui.add_space((ui.available_width() - 560.0).max(0.0) / 2.0);
            ui.vertical(|ui| {
                ui.set_max_width(560.0);
                link_grid(ui, &link);
                ui.add_space(8.0);
                let hints = lag_hints(&link, hotspot_on);
                if hints.is_empty() {
                    ui.label(RichText::new("Nothing on this connection is adding lag.").color(GREEN));
                }
                for hint in hints {
                    ui.label(RichText::new(format!("! {hint}")).color(YELLOW));
                }
            });
        });
    }

    fn server_off(&mut self, ui: &mut egui::Ui) {
        if off_state(ui, "The joystick server is off", "Phones can't open the controller page until it's on.", "Turn on the joystick server") {
            self.toggle_server();
        }
        if let Some(e) = self.server.error.lock().unwrap().clone() {
            ui.add_space(8.0);
            ui.label(RichText::new(e).color(RED));
            ui.label("Another program is using these ports. Close it, or start with --port <other>.");
        }
    }

    fn qr_card(&mut self, ui: &mut egui::Ui, ctx: &egui::Context, text: &str) {
        let Some(tex) = self.qr(ctx, text) else { return };
        // A fixed white square around the code (a Frame would stretch across the whole page)
        let (rect, _) = ui.allocate_exact_size(egui::vec2(232.0, 232.0), egui::Sense::hover());
        ui.painter().rect_filled(rect, 12.0, Color32::WHITE);
        let uv = egui::Rect::from_min_max(egui::pos2(0.0, 0.0), egui::pos2(1.0, 1.0));
        ui.painter().image(tex.id(), rect.shrink(11.0), uv, Color32::WHITE);
        ui.add_space(6.0);
    }

    fn url_box(&mut self, ui: &mut egui::Ui, ctx: &egui::Context, url: &str) {
        ui.label(RichText::new(url).size(14.0).monospace().strong().color(GREEN));
        let copied = self.copied_at.is_some_and(|t| t.elapsed() < Duration::from_secs(2));
        let copy_label = match copied {
            true => "Copied!",
            false => "Copy link",
        };
        ui.horizontal(|ui| {
            ui.add_space((ui.available_width() - 200.0).max(0.0) / 2.0);
            if ui.button(copy_label).clicked() {
                ctx.copy_text(url.to_string());
                self.copied_at = Some(Instant::now());
            }
            if ui.button("Open in browser").clicked() {
                let _ = std::process::Command::new("xdg-open").arg(url).spawn();
            }
        });
    }

    /// Joystick address on `host`: this PC's own page, or the published HTTPS page pointed at this PC
    fn joystick_url(&self, host: &str) -> String {
        let port = self.server.port();
        match self.published {
            true => format!("{PAGE_URL}?server={host}:{port}"),
            false => format!("http://{host}:{port}"),
        }
    }

    fn page_choice(&mut self, ui: &mut egui::Ui) {
        ui.horizontal(|ui| {
            ui.add_space((ui.available_width() - 470.0).max(0.0) / 2.0);
            ui.label(RichText::new("Link opens:").color(GREY));
            ui.radio_value(&mut self.published, true, "online page (adds gyro & shake)");
            ui.radio_value(&mut self.published, false, "this PC's page (works offline)");
            self.learn_button(ui, "The online page", LEARN_PUBLISHED);
        });
        ui.add_space(8.0);
    }

    fn same_network(&mut self, ui: &mut egui::Ui, ctx: &egui::Context) {
        self.page_choice(ui);
        let url = self.joystick_url(&self.selected_adapter.ip.to_string());
        self.qr_card(ui, ctx, &url);
        ui.add_space(4.0);
        self.url_box(ui, ctx, &url);
        ui.add_space(4.0);
        ui.horizontal(|ui| {
            ui.add_space((ui.available_width() - 330.0).max(0.0) / 2.0);
            ui.label(RichText::new("Page doesn't load on the phone?").size(12.0).color(GREY));
            self.learn_button(ui, "Phones on the same network", LEARN_SAME_NETWORK);
        });
        ui.horizontal(|ui| {
            ui.add_space((ui.available_width() - 330.0).max(0.0) / 2.0);
            ui.label(RichText::new("Network:").size(12.0).color(GREY));
            let current = format!("{} ({})", self.selected_adapter.name, self.selected_adapter.ip);
            egui::ComboBox::from_id_salt("adapter_selector").selected_text(current).show_ui(ui, |ui| {
                for adapter in self.all_adapters.clone() {
                    let mut label = format!("{} ({})", adapter.name, adapter.ip);
                    if adapter.is_default_route {
                        label.push_str(" [Default Route]");
                    }
                    if ui.selectable_label(adapter.name == self.selected_adapter.name, label).clicked() {
                        self.selected_adapter = adapter;
                    }
                }
            });
        });
    }

    /// Both steps at once: phones can scan the Wi-Fi code and then the joystick code without waiting
    fn hotspot_cards(&mut self, ui: &mut egui::Ui, ctx: &egui::Context, v: &HotspotView) {
        let up = v.up.clone().unwrap_or_default();
        let wifi = up["wifi_qr"].as_str().unwrap_or("").to_string();
        let url = self.joystick_url(up["gateway"].as_str().unwrap_or(""));
        self.page_choice(ui);
        ui.add_space(6.0);
        ui.columns(2, |cols| {
            cols[0].vertical_centered(|ui| {
                ui.label(RichText::new("1. Join the Wi-Fi").size(17.0).strong());
                ui.add_space(6.0);
                self.qr_card(ui, ctx, &wifi);
                ui.label(RichText::new(format!("Wi-Fi: {}", up["ssid"].as_str().unwrap_or(""))).size(14.0).strong());
                ui.label(RichText::new(format!("Password: {}", up["password"].as_str().unwrap_or(""))).size(14.0).monospace());
                let joined = match v.clients.len() {
                    0 => ("Waiting for a phone to join...".to_string(), BLUE),
                    n => (format!("{n} phone(s) joined"), GREEN),
                };
                ui.label(RichText::new(joined.0).color(joined.1));
            });
            cols[1].vertical_centered(|ui| {
                ui.label(RichText::new("2. Open the joystick").size(17.0).strong());
                ui.add_space(6.0);
                self.qr_card(ui, ctx, &url);
                self.url_box(ui, ctx, &url);
            });
        });
        ui.add_space(8.0);
        if let Some(w) = &v.upstream_warning {
            ui.label(RichText::new(format!("! {w}")).color(YELLOW));
        }
        if self.published && up["upstream_freq"].is_null() {
            let note = "This hotspot has no internet: phones that never opened the online page need this PC's page.";
            ui.label(RichText::new(note).size(11.5).color(YELLOW));
        }
        self.hotspot_status(ui, v);
        self.lower_lag(ui, v);
    }

    /// What the hotspot is running on and how each phone is connected
    fn hotspot_status(&mut self, ui: &mut egui::Ui, v: &HotspotView) {
        let up = v.up.clone().unwrap_or_default();
        let Some(hs) = self.hotspot_link.clone() else { return };
        let bluetooth = self.report.as_ref().and_then(|r| r["bluetooth"].as_array().map(Vec::len)).unwrap_or(0);
        let laptop_ssid = self.link.as_ref().map(|l| l.ssid.clone()).unwrap_or_default();
        ui.add_space(16.0);
        ui.separator();
        ui.add_space(8.0);
        ui.label(RichText::new("Hotspot status").size(16.0).strong());
        ui.add_space(6.0);
        ui.horizontal(|ui| {
            ui.add_space((ui.available_width() - 560.0).max(0.0) / 2.0);
            ui.vertical(|ui| {
                ui.set_max_width(560.0);
                egui::Grid::new("hotspot_status").num_columns(2).spacing([18.0, 5.0]).show(ui, |ui| {
                    let row = |ui: &mut egui::Ui, key: &str, value: RichText| {
                        ui.label(RichText::new(key).color(GREY));
                        ui.label(value);
                        ui.end_row();
                    };
                    row(ui, "Network", RichText::new(up["ssid"].as_str().unwrap_or("")).strong());
                    let mut band = format!("{} · channel {} · {} MHz wide", network::band_of(hs.freq_mhz), hs.channel, hs.width_mhz);
                    let five_blocked = self.report.as_ref().is_some_and(|r| r["five_ghz"]["ok"].as_bool() == Some(false));
                    if hs.freq_mhz < 3000 && five_blocked {
                        band.push_str(" (5 GHz not available on this card)");
                    }
                    row(ui, "Band", RichText::new(band));
                    let kind = match up["mode"].as_str() {
                        Some("p2p-go") => "Wi-Fi Direct group (how this card runs a second channel)",
                        _ => "Access point",
                    };
                    row(ui, "Type", RichText::new(kind));

                    let upstream = up["upstream_freq"].as_u64().map(|f| f as u32);
                    let laptop = match upstream {
                        None => ("Off · phones get no internet".to_string(), YELLOW),
                        Some(f) if f == hs.freq_mhz => (format!("{laptop_ssid} · same channel"), GREEN),
                        Some(f) => (
                            format!("{laptop_ssid} · {} channel {} · radio alternates", network::band_of(f), network::channel_of(f)),
                            YELLOW,
                        ),
                    };
                    row(ui, "Laptop's Wi-Fi", RichText::new(laptop.0).color(laptop.1));
                    let internet = match up["share"].as_bool() == Some(true) && upstream.is_some() {
                        true => ("Shared from this PC", GREEN),
                        false => ("Not shared", GREY),
                    };
                    row(ui, "Internet", RichText::new(internet.0).color(internet.1));
                    let bt = match bluetooth {
                        0 => ("None connected".to_string(), GREEN),
                        n => (format!("{n} device(s) connected"), YELLOW),
                    };
                    row(ui, "Bluetooth", RichText::new(bt.0).color(bt.1));

                    if hs.stations.is_empty() {
                        row(ui, "Phones", RichText::new("None yet").color(GREY));
                    }
                    for (i, st) in hs.stations.iter().enumerate() {
                        let key = match i {
                            0 => "Phones",
                            _ => "",
                        };
                        let name = hs.names.get(&st.mac).cloned().unwrap_or_else(|| st.mac.clone());
                        let speed = st.rx_mbps.into_iter().chain(st.tx_mbps).fold(0f32, f32::max);
                        let (text, color) = match st.signal_dbm {
                            Some(dbm) => {
                                let (rating, color) = signal_rating(dbm);
                                (format!("{name} · {dbm} dBm ({rating}) · {speed:.0} Mbit/s · {}", st.standard), color)
                            }
                            None => (format!("{name} · {speed:.0} Mbit/s · {}", st.standard), Color32::WHITE),
                        };
                        row(ui, key, RichText::new(text).color(color));
                    }
                });
            });
        });
    }

    /// Improvements that still apply to the running hotspot, each one click away. Network changes restart the
    /// hotspot; phones rejoin by themselves because its name and password stay the same.
    fn lower_lag(&mut self, ui: &mut egui::Ui, v: &HotspotView) {
        let up = v.up.clone().unwrap_or_default();
        let report = self.report.clone().unwrap_or_default();
        let learn = report["learn"].clone();
        let networks = report["networks_2g"].as_array().cloned().unwrap_or_default();
        let bluetooth = report["bluetooth"].as_array().cloned().unwrap_or_default();
        let hopping = up["same_channel"].as_bool() == Some(false);
        ui.add_space(16.0);
        ui.separator();
        ui.add_space(8.0);
        ui.label(RichText::new("Lower the lag").size(16.0).strong());
        ui.add_space(6.0);
        if !hopping && bluetooth.is_empty() {
            // On 2.4 GHz "nothing left to fix" is only true for this card: 5 GHz would still be faster
            let five = &report["five_ghz"];
            if network::band_of(up["freq"].as_u64().unwrap_or(0) as u32) == "2.4 GHz" && five["ok"].as_bool() == Some(false) {
                ui.label(RichText::new("Best this PC can do: same channel as the laptop, no Bluetooth in the way.").color(GREEN));
                ui.horizontal_wrapped(|ui| {
                    let text = format!(
                        "It's 2.4 GHz because this Wi-Fi card can't host on 5 GHz ({}). A USB Wi-Fi adapter that can would cut the lag further.",
                        five["message"].as_str().unwrap_or("not allowed here")
                    );
                    ui.label(RichText::new(text).size(12.0).color(GREY));
                    self.learn_button(ui, "Why not 5 GHz?", five["learn_more"].as_str().unwrap_or(""));
                });
                return;
            }
            ui.label(RichText::new("Already at its best: the hotspot shares the laptop's channel and no Bluetooth device is connected.").color(GREEN));
            return;
        }
        // The rows read as one left-aligned block, centered like the rest of the page
        ui.horizontal(|ui| {
            ui.add_space((ui.available_width() - 640.0).max(0.0) / 2.0);
            ui.vertical(|ui| {
                ui.set_max_width(640.0);
                self.lag_fixes(ui, hopping, &networks, &bluetooth, &learn);
            });
        });
    }

    fn lag_fixes(&mut self, ui: &mut egui::Ui, hopping: bool, networks: &[Value], bluetooth: &[Value], learn: &Value) {
        if hopping {
            ui.horizontal_wrapped(|ui| {
                ui.label(RichText::new("! The radio alternates between two channels: 100+ ms of lag.").color(YELLOW));
                self.learn_button(ui, "Why is there lag?", learn["channel_hop"].as_str().unwrap_or(""));
            });
            for n in networks {
                let name = n["name"].as_str().unwrap_or("");
                let uuid = n["uuid"].as_str().unwrap_or("").to_string();
                ui.horizontal(|ui| {
                    ui.label(format!("Move the laptop to “{name}” (2.4 GHz, signal {}%): about 15 ms", n["signal"]));
                    if ui.button("Switch").clicked() {
                        self.restart_hotspot(vec!["--switch-to".into(), uuid]);
                    }
                });
            }
            ui.horizontal(|ui| {
                ui.label("Or turn the laptop's Wi-Fi off while playing (no internet)");
                if ui.button("Turn off").clicked() {
                    self.restart_hotspot(vec!["--upstream-off".into()]);
                }
                self.learn_button(ui, "Turning the laptop's Wi-Fi off", learn["upstream_off"].as_str().unwrap_or(""));
            });
            ui.label(RichText::new("The hotspot restarts; phones rejoin by themselves.").size(11.5).color(GREY));
            ui.add_space(6.0);
        }
        for d in bluetooth {
            let mac = d["mac"].as_str().unwrap_or("").to_string();
            ui.horizontal(|ui| {
                ui.label(RichText::new(format!("! Bluetooth “{}” adds lag spikes on 2.4 GHz", d["name"].as_str().unwrap_or(""))).color(YELLOW));
                if ui.button("Disconnect").clicked() {
                    let _ = std::process::Command::new("bluetoothctl").args(["disconnect", &mac]).output();
                    self.hotspot.check();
                    self.pending = Pending::Refresh;
                }
                self.learn_button(ui, "Bluetooth and the hotspot", learn["bluetooth"].as_str().unwrap_or(""));
            });
        }
    }

    fn restart_hotspot(&mut self, args: Vec<String>) {
        self.hotspot.stop();
        self.pending = Pending::Restart(args);
    }

    fn players(&mut self, ui: &mut egui::Ui) {
        let players: Vec<(usize, Option<f32>, String)> = match self.state.slot_manager.try_lock() {
            Ok(mgr) => mgr.slots.iter().filter(|s| s.connected).map(|s| (s.slot, s.latency_ms, s.transport.clone())).collect(),
            Err(_) => return,
        };
        if players.is_empty() {
            ui.label(RichText::new("No players yet").size(13.0).color(GREY));
            return;
        }
        for (slot, ms, transport) in &players {
            let text = format!("P{slot} · {} · {transport}", ms.map_or("–".into(), |m| format!("{m:.0} ms")));
            ui.label(RichText::new(text).size(14.0).strong().color(latency_color(*ms)));
        }
        if players.iter().any(|(_, ms, _)| ms.is_some_and(|m| m >= 60.0)) {
            ui.add_space(4.0);
            ui.label(RichText::new("Lagging? Bluetooth devices, distance, or a hotspot alternating channels are the usual causes.").size(11.0).color(GREY));
        }
    }

    fn popups(&mut self, ctx: &egui::Context) {
        let popup = std::mem::replace(&mut self.popup, Popup::None);
        self.popup = match popup {
            Popup::Install => self.install_popup(ctx),
            Popup::Options => self.options_popup(ctx),
            Popup::Error(e) => self.error_popup(ctx, e),
            Popup::None => Popup::None,
        };
        if let Some((title, text)) = self.learn.clone() {
            let mut open = true;
            egui::Window::new(title)
                .collapsible(false)
                .resizable(false)
                .default_width(380.0)
                .anchor(egui::Align2::CENTER_CENTER, [0.0, 0.0])
                .open(&mut open)
                .show(ctx, |ui| {
                    ui.label(text);
                    ui.add_space(6.0);
                    if ui.button("Got it").clicked() {
                        self.learn = None;
                    }
                });
            if !open {
                self.learn = None;
            }
        }
    }

    fn install_popup(&mut self, ctx: &egui::Context) -> Popup {
        let mut next = Popup::Install;
        let learn = self.report.as_ref().and_then(|r| {
            r["issues"].as_array()?.iter().find(|i| i["id"] == "not_installed").map(|i| i["learn_more"].as_str().unwrap_or("").to_string())
        });
        egui::Window::new("Install the hotspot helper")
            .collapsible(false)
            .resizable(false)
            .anchor(egui::Align2::CENTER_CENTER, [0.0, 0.0])
            .show(ctx, |ui| {
                ui.label("Starting a hotspot needs a small system helper with permission to manage Wi-Fi. It's installed once and asks for your password once.");
                ui.add_space(6.0);
                ui.horizontal(|ui| {
                    if ui.button(RichText::new("Install").strong()).clicked() {
                        self.hotspot.install();
                        self.pending = Pending::AfterCheck;
                        next = Popup::None;
                    }
                    if ui.button("Cancel").clicked() {
                        next = Popup::None;
                    }
                    self.learn_button(ui, "The hotspot helper", learn.as_deref().unwrap_or(""));
                });
            });
        next
    }

    fn error_popup(&mut self, ctx: &egui::Context, e: Value) -> Popup {
        let mut next = Popup::Error(e.clone());
        egui::Window::new("The hotspot couldn't start")
            .collapsible(false)
            .resizable(false)
            .default_width(380.0)
            .anchor(egui::Align2::CENTER_CENTER, [0.0, 0.0])
            .show(ctx, |ui| {
                ui.label(RichText::new(e["message"].as_str().unwrap_or("Something went wrong")).color(RED));
                let learn = e["learn_more"].as_str().unwrap_or("");
                if !learn.is_empty() {
                    ui.add_space(4.0);
                    ui.label(RichText::new(learn).size(12.0).color(GREY));
                }
                ui.add_space(6.0);
                ui.horizontal(|ui| {
                    if self.report.is_some() && ui.button("Back to options").clicked() {
                        next = Popup::Options;
                    }
                    if ui.button("Close").clicked() {
                        next = Popup::None;
                    }
                });
            });
        next
    }

    fn options_popup(&mut self, ctx: &egui::Context) -> Popup {
        let mut next = Popup::Options;
        let report = self.report.clone().unwrap_or_default();
        let two = report["two_ghz"].clone();
        let learn = report["learn"].clone();
        let networks = report["networks_2g"].as_array().cloned().unwrap_or_default();
        let bluetooth = report["bluetooth"].as_array().cloned().unwrap_or_default();
        let same_channel = two["same_channel"].as_bool() == Some(true) && two["ok"].as_bool() == Some(true);
        let mut start: Option<Vec<String>> = None;
        egui::Window::new("Choose how to connect phones")
            .collapsible(false)
            .resizable(false)
            .default_width(460.0)
            .anchor(egui::Align2::CENTER_CENTER, [0.0, 0.0])
            .show(ctx, |ui| {
                egui::ScrollArea::vertical().min_scrolled_height(ctx.content_rect().height() - 100.0).show(ui, |ui| {
                    if let Some(five) = self.five_error.clone() {
                        ui.label(RichText::new("A 5 GHz hotspot isn't available on this PC").strong().color(YELLOW));
                        ui.horizontal_wrapped(|ui| {
                            ui.label(RichText::new(five["message"].as_str().unwrap_or("")).size(12.0).color(GREY));
                            self.learn_button(ui, "Why not 5 GHz?", five["learn_more"].as_str().unwrap_or(""));
                        });
                        ui.add_space(8.0);
                    }

                    // A: same channel, by moving the laptop to 2.4 GHz if needed
                    egui::Frame::group(ui.style()).fill(CARD).show(ui, |ui| {
                        ui.set_width(ui.available_width());
                        if same_channel {
                            ui.label(RichText::new("2.4 GHz hotspot on your Wi-Fi's channel  (recommended)").strong());
                            ui.label("Your laptop is already on 2.4 GHz, so the hotspot shares its channel: low lag, internet stays on.");
                            if ui.button(RichText::new("Start hotspot").strong()).clicked() {
                                start = Some(vec![]);
                            }
                            return;
                        }
                        ui.label(RichText::new("Switch the laptop to 2.4 GHz Wi-Fi  (recommended)").strong());
                        ui.label("Lowest lag (about 15 ms). Internet stays on. Your current Wi-Fi comes back when you stop the hotspot.");
                        if networks.is_empty() {
                            ui.label(RichText::new("No saved 2.4 GHz network is in range. Connect the laptop to one once in your Wi-Fi settings, then recheck.").color(GREY));
                            if ui.button("Recheck").clicked() {
                                self.hotspot.check();
                                self.pending = Pending::Refresh;
                            }
                        }
                        for (i, n) in networks.iter().enumerate() {
                            let label = format!(
                                "{}   channel {} · signal {}%",
                                n["name"].as_str().unwrap_or(""),
                                n["channel"],
                                n["signal"]
                            );
                            ui.radio_value(&mut self.selected_network, i, label);
                        }
                        ui.horizontal(|ui| {
                            let chosen = networks.get(self.selected_network).and_then(|n| n["uuid"].as_str()).map(str::to_string);
                            if ui.add_enabled(chosen.is_some(), egui::Button::new(RichText::new("Switch & start").strong())).clicked() {
                                start = Some(vec!["--switch-to".into(), chosen.unwrap_or_default()]);
                            }
                            self.learn_button(ui, "Switching to 2.4 GHz", learn["switch"].as_str().unwrap_or(""));
                        });
                    });
                    ui.add_space(6.0);

                    // B: 2.4 GHz without moving the laptop
                    egui::Frame::group(ui.style()).fill(CARD).show(ui, |ui| {
                        ui.set_width(ui.available_width());
                        ui.label(RichText::new("2.4 GHz hotspot anyway").strong());
                        let hop = two["ok"].as_bool() == Some(true) && !same_channel;
                        // Always one line here, so ticking the checkbox below doesn't move the Start button
                        if hop && !self.upstream_off {
                            ui.horizontal_wrapped(|ui| {
                                ui.label(RichText::new("! Radio alternates two channels: 100+ ms of lag.").color(YELLOW));
                                self.learn_button(ui, "Why is there lag?", learn["channel_hop"].as_str().unwrap_or(""));
                            });
                        }
                        if hop && self.upstream_off {
                            ui.horizontal_wrapped(|ui| {
                                ui.label(RichText::new("Low lag: laptop Wi-Fi off while playing (no internet).").color(GREEN));
                                self.learn_button(ui, "Disconnecting the laptop's Wi-Fi", learn["upstream_off"].as_str().unwrap_or(""));
                            });
                        }
                        let must_disconnect = two["ok"].as_bool() != Some(true);
                        if must_disconnect {
                            ui.label(RichText::new(two["message"].as_str().unwrap_or("")).color(GREY));
                            self.upstream_off = true;
                        }
                        ui.label(RichText::new("Always on: low-latency radio settings, joystick traffic first, phones kept awake (50 Hz)").size(12.0).color(GREY));
                        ui.horizontal(|ui| {
                            ui.add_enabled(!must_disconnect, egui::Checkbox::new(&mut self.upstream_off, "Disconnect the laptop's Wi-Fi while playing (lowest lag, no internet)"));
                            self.learn_button(ui, "Disconnecting the laptop's Wi-Fi", learn["upstream_off"].as_str().unwrap_or(""));
                        });
                        for d in &bluetooth {
                            ui.horizontal(|ui| {
                                ui.label(RichText::new(format!("! Bluetooth: {}", d["name"].as_str().unwrap_or(""))).color(YELLOW));
                                if ui.small_button("Disconnect").clicked() {
                                    let mac = d["mac"].as_str().unwrap_or("").to_string();
                                    let _ = std::process::Command::new("bluetoothctl").args(["disconnect", &mac]).output();
                                    self.hotspot.check();
                                    self.pending = Pending::Refresh;
                                }
                                self.learn_button(ui, "Bluetooth and the hotspot", learn["bluetooth"].as_str().unwrap_or(""));
                            });
                        }
                        if ui.button(RichText::new("Start 2.4 GHz hotspot").strong()).clicked() {
                            let mut args = vec![];
                            if self.upstream_off {
                                args.push("--upstream-off".to_string());
                            }
                            start = Some(args);
                        }
                    });
                    ui.add_space(6.0);

                    // C: Bluetooth
                    egui::Frame::group(ui.style()).fill(CARD).show(ui, |ui| {
                        ui.set_width(ui.available_width());
                        ui.label(RichText::new("Bluetooth instead (no hotspot)").strong());
                        ui.label("Phones connect over Bluetooth from the published joystick page. Chrome or Edge on Android only.");
                        ui.horizontal(|ui| {
                            if ui.button("Use Bluetooth").clicked() {
                                self.ble.start();
                                next = Popup::None;
                            }
                            self.learn_button(ui, "Bluetooth mode", LEARN_BLUETOOTH_MODE);
                        });
                    });
                    ui.add_space(6.0);

                    // D: no hotspot
                    egui::Frame::group(ui.style()).fill(CARD).show(ui, |ui| {
                        ui.set_width(ui.available_width());
                        ui.label(RichText::new("Use the same Wi-Fi network (no hotspot)").strong());
                        ui.label("Phones on this PC's network open the joystick directly.");
                        ui.horizontal(|ui| {
                            if ui.button("Use same network").clicked() {
                                next = Popup::None;
                            }
                            self.learn_button(ui, "Phones on the same network", LEARN_SAME_NETWORK);
                        });
                    });
                    ui.add_space(6.0);
                    if ui.button("Cancel").clicked() {
                        next = Popup::None;
                    }
                });
            });
        if let Some(args) = start {
            self.start(args);
            self.pending = Pending::Starting;
            return Popup::None;
        }
        next
    }
}

pub fn run_desktop_gui(
    state: Arc<AppState>,
    server: Arc<ServerControl>,
    hotspot: HotspotCtl,
    ble: Arc<BleHost>,
    primary_adapter: NetworkAdapter,
    all_adapters: Vec<NetworkAdapter>,
) -> Result<(), eframe::Error> {
    let native_options = eframe::NativeOptions {
        viewport: egui::ViewportBuilder::default()
            .with_inner_size([1000.0, 780.0])
            .with_min_inner_size([780.0, 560.0])
            .with_title("Quack-Troller"),
        ..Default::default()
    };
    eframe::run_native(
        "Quack-Troller",
        native_options,
        Box::new(move |_cc| Ok(Box::new(DesktopGuiApp::new(state, server, hotspot, ble, primary_adapter, all_adapters)))),
    )
}
