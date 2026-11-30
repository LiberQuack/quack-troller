use crate::ble::{BleHost, PAGE_URL};
use crate::hotspot::{HotspotCtl, HotspotView};
use crate::network::NetworkAdapter;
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
    step: usize,
    auto_advanced: bool,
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
            step: 1,
            auto_advanced: false,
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

    fn lan_url(&self) -> String {
        format!("http://{}:{}", self.selected_adapter.ip, self.server.port())
    }

    fn begin_hotspot(&mut self) {
        self.hotspot.clear_error();
        self.five_error = None;
        self.upstream_off = false;
        self.selected_network = 0;
        self.step = 1;
        self.auto_advanced = false;
        self.hotspot.check();
        self.pending = Pending::AfterCheck;
    }

    fn start(&mut self, args: Vec<String>) {
        self.popup = Popup::None;
        self.step = 1;
        self.auto_advanced = false;
        self.hotspot.start(args);
    }

    /// Advances the hotspot flow as background steps finish
    fn drive(&mut self, v: &HotspotView) {
        match self.pending {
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
        if v.up.is_some() && !v.clients.is_empty() && !self.auto_advanced {
            // First phone joined the Wi-Fi: show where to open the joystick
            self.step = 2;
            self.auto_advanced = true;
        }

        egui::CentralPanel::default().show(ui, |ui| {
            egui::ScrollArea::vertical().show(ui, |ui| {
                ui.vertical_centered(|ui| {
                    ui.add_space(6.0);
                    ui.heading(RichText::new("Quack-Troller").size(24.0).strong().color(YELLOW));
                    ui.label(RichText::new("Use your phone as a wireless gamepad").size(13.0).color(BLUE));
                    ui.add_space(8.0);
                    self.toggles(ui, &v);
                    ui.add_space(8.0);
                    if let Some(text) = status_line(&v, &self.pending) {
                        ui.horizontal(|ui| {
                            ui.spinner();
                            ui.label(text);
                        });
                        ui.add_space(6.0);
                    }
                    if !self.server.is_serving() {
                        self.server_off(ui);
                    }
                    if self.ble.status().on || self.ble.status().error.is_some() {
                        self.bluetooth_section(ui, &ctx);
                    }
                    if self.server.is_serving() && v.up.is_some() {
                        self.hotspot_steps(ui, &ctx, &v);
                    }
                    if self.server.is_serving() && v.up.is_none() && status_line(&v, &self.pending).is_none() {
                        self.same_network(ui, &ctx);
                    }
                    ui.add_space(10.0);
                    ui.separator();
                    self.players(ui);
                });
            });
        });

        self.popups(&ctx);
    }
}

impl DesktopGuiApp {
    fn toggles(&mut self, ui: &mut egui::Ui, v: &HotspotView) {
        ui.horizontal(|ui| {
            ui.add_space((ui.available_width() - 420.0).max(0.0) / 2.0);
            let mut serving = self.server.is_serving();
            if ui.toggle_value(&mut serving, RichText::new("Serve joystick").size(14.0)).changed() {
                if serving {
                    let _ = self.server.start();
                }
                if !serving {
                    self.server.stop();
                }
            }
            let busy = v.checking || v.installing || v.starting || v.stopping;
            let mut on = self.hotspot.is_active() || busy;
            let toggle = ui.add_enabled(!busy, egui::Button::selectable(on, RichText::new("Hotspot").size(14.0)));
            if toggle.clicked() {
                on = !on;
                if on {
                    self.begin_hotspot();
                }
                if !on {
                    self.hotspot.stop();
                }
            }
            toggle.on_hover_text("Create a Wi-Fi network from this PC that phones join directly");
            let bt = self.ble.status();
            let bt_toggle = ui.add_enabled(!bt.starting, egui::Button::selectable(bt.on || bt.starting, RichText::new("Bluetooth").size(14.0)));
            if bt_toggle.clicked() {
                if bt.on {
                    self.ble.stop();
                }
                if !bt.on {
                    self.ble.start();
                }
            }
            bt_toggle.on_hover_text("Phones connect over Bluetooth from the published joystick page (no Wi-Fi needed)");
        });
    }

    fn server_off(&mut self, ui: &mut egui::Ui) {
        ui.add_space(20.0);
        ui.label(RichText::new("The joystick server is off").size(16.0).color(GREY));
        ui.label("Turn on “Serve joystick” so phones can open the controller page.");
        if let Some(e) = self.server.error.lock().unwrap().clone() {
            ui.label(RichText::new(e).color(RED));
            ui.label("Another program (or another Quack-Troller) may be using this port. Close it or start with --port <other>.");
        }
    }

    fn qr_card(&mut self, ui: &mut egui::Ui, ctx: &egui::Context, text: &str) {
        let Some(tex) = self.qr(ctx, text) else { return };
        egui::Frame::canvas(ui.style())
            .fill(Color32::WHITE)
            .corner_radius(12.0)
            .inner_margin(egui::Margin::same(12))
            .show(ui, |ui| {
                ui.image(egui::load::SizedTexture::new(tex.id(), egui::vec2(220.0, 220.0)));
            });
    }

    fn url_box(&mut self, ui: &mut egui::Ui, ctx: &egui::Context, url: &str) {
        egui::Frame::group(ui.style())
            .fill(CARD)
            .corner_radius(8.0)
            .inner_margin(egui::Margin::symmetric(14, 8))
            .show(ui, |ui| {
                ui.label(RichText::new(url).size(17.0).monospace().strong().color(GREEN));
            });
        let copied = self.copied_at.is_some_and(|t| t.elapsed() < Duration::from_secs(2));
        let copy_label = match copied {
            true => "Copied!",
            false => "Copy Link",
        };
        ui.columns(2, |cols| {
            cols[0].with_layout(egui::Layout::right_to_left(egui::Align::Min), |ui| {
                if ui.button(copy_label).clicked() {
                    ctx.copy_text(url.to_string());
                    self.copied_at = Some(Instant::now());
                }
            });
            cols[1].with_layout(egui::Layout::left_to_right(egui::Align::Min), |ui| {
                if ui.button("Open in Browser").clicked() {
                    let _ = std::process::Command::new("xdg-open").arg(url).spawn();
                }
            });
        });
    }

    fn same_network(&mut self, ui: &mut egui::Ui, ctx: &egui::Context) {
        let url = self.lan_url();
        self.qr_card(ui, ctx, &url);
        ui.add_space(6.0);
        ui.label(RichText::new("Phones on the same Wi-Fi: scan with the camera or type").size(13.0).color(GREY));
        self.url_box(ui, ctx, &url);
        ui.horizontal(|ui| {
            ui.add_space((ui.available_width() - 330.0).max(0.0) / 2.0);
            ui.label(RichText::new("Page doesn't load on the phone?").size(12.0).color(GREY));
            self.learn_button(ui, "Phones on the same network", LEARN_SAME_NETWORK);
        });
        ui.add_space(6.0);
        ui.horizontal(|ui| {
            ui.add_space((ui.available_width() - 330.0).max(0.0) / 2.0);
            ui.label(RichText::new("Network adapter:").size(12.0).strong());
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

    fn hotspot_steps(&mut self, ui: &mut egui::Ui, ctx: &egui::Context, v: &HotspotView) {
        let up = v.up.clone().unwrap_or_default();
        ui.horizontal(|ui| {
            ui.add_space((ui.available_width() - 300.0).max(0.0) / 2.0);
            ui.selectable_value(&mut self.step, 1, RichText::new("1. Join the Wi-Fi").size(14.0));
            ui.selectable_value(&mut self.step, 2, RichText::new("2. Open the joystick").size(14.0));
        });
        ui.add_space(6.0);
        if self.step == 1 {
            let wifi = up["wifi_qr"].as_str().unwrap_or("").to_string();
            self.qr_card(ui, ctx, &wifi);
            ui.add_space(4.0);
            ui.label(RichText::new("Scan with the phone camera to join").size(13.0).color(GREY));
            ui.label(RichText::new(format!("Wi-Fi: {}", up["ssid"].as_str().unwrap_or(""))).size(15.0).strong());
            ui.label(RichText::new(format!("Password: {}", up["password"].as_str().unwrap_or(""))).size(15.0).monospace());
            let waiting = match v.clients.is_empty() {
                true => "Waiting for a phone to join...".to_string(),
                false => format!("{} phone(s) joined: go to step 2", v.clients.len()),
            };
            ui.label(RichText::new(waiting).color(BLUE));
        }
        if self.step == 2 {
            let url = format!("http://{}:{}", up["gateway"].as_str().unwrap_or(""), self.server.port());
            self.qr_card(ui, ctx, &url);
            ui.add_space(4.0);
            ui.label(RichText::new("On a phone connected to the hotspot, scan or type").size(13.0).color(GREY));
            self.url_box(ui, ctx, &url);
        }
        ui.add_space(6.0);
        ui.label(
            RichText::new(format!(
                "Channel {} · {} · {}",
                up["channel"],
                up["mode"].as_str().unwrap_or(""),
                up["backend"].as_str().unwrap_or("")
            ))
            .size(11.0)
            .color(GREY),
        );
        let learn = self.report.as_ref().map(|r| r["learn"].clone()).unwrap_or_default();
        if up["same_channel"].as_bool() == Some(false) {
            ui.horizontal(|ui| {
                ui.label(RichText::new("! The radio alternates between two channels: expect 100+ ms of lag").color(YELLOW));
                self.learn_button(ui, "Why is there lag?", learn["channel_hop"].as_str().unwrap_or(""));
            });
        }
        if let Some(w) = &v.upstream_warning {
            ui.label(RichText::new(format!("! {w}")).color(YELLOW));
        }
        let bluetooth = self.report.as_ref().and_then(|r| r["bluetooth"].as_array().cloned()).unwrap_or_default();
        if !bluetooth.is_empty() {
            ui.horizontal(|ui| {
                ui.label(RichText::new(format!("! {} Bluetooth device(s) connected: they add lag on 2.4 GHz", bluetooth.len())).color(YELLOW));
                self.learn_button(ui, "Bluetooth and the hotspot", learn["bluetooth"].as_str().unwrap_or(""));
            });
        }
        ui.label(RichText::new("Motion controls (gyro, shake) need the HTTPS page; everything else works here.").size(11.0).color(GREY));
    }

    fn bluetooth_section(&mut self, ui: &mut egui::Ui, ctx: &egui::Context) {
        let bt = self.ble.status();
        if let Some(e) = bt.error {
            ui.label(RichText::new(e).color(RED));
            ui.add_space(6.0);
            return;
        }
        ui.label(RichText::new("Bluetooth mode").size(16.0).strong().color(BLUE));
        self.qr_card(ui, ctx, PAGE_URL);
        ui.label(RichText::new(format!("1. Open {PAGE_URL}")).size(13.0));
        ui.label(RichText::new("2. Tap “Connect to PC”   3. Pick “Quack-Troller”").size(13.0));
        ui.horizontal(|ui| {
            ui.add_space((ui.available_width() - 330.0).max(0.0) / 2.0);
            ui.label(RichText::new("Chrome or Edge on Android").size(12.0).color(GREY));
            self.learn_button(ui, "Bluetooth mode", LEARN_BLUETOOTH_MODE);
        });
        ui.add_space(8.0);
        ui.separator();
    }

    fn players(&mut self, ui: &mut egui::Ui) {
        let players: Vec<(usize, Option<f32>, String)> = match self.state.slot_manager.try_lock() {
            Ok(mgr) => mgr.slots.iter().filter(|s| s.connected).map(|s| (s.slot, s.latency_ms, s.transport.clone())).collect(),
            Err(_) => return,
        };
        if players.is_empty() {
            ui.label(RichText::new("No players connected").size(12.0).color(GREY));
            return;
        }
        ui.horizontal_wrapped(|ui| {
            ui.add_space((ui.available_width() - 110.0 * players.len() as f32).max(0.0) / 2.0);
            for (slot, ms, transport) in &players {
                let text = format!("P{slot} · {} · {transport}", ms.map_or("–".into(), |m| format!("{m:.0} ms")));
                ui.label(RichText::new(text).size(13.0).strong().color(latency_color(*ms)));
            }
        });
        if players.iter().any(|(_, ms, _)| ms.is_some_and(|m| m >= 60.0)) {
            ui.label(RichText::new("Some players lag: Bluetooth devices, distance, or a hotspot alternating channels are the usual causes.").size(11.0).color(GREY));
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
            .with_inner_size([520.0, 900.0])
            .with_min_inner_size([420.0, 560.0])
            .with_title("Quack-Troller"),
        ..Default::default()
    };
    eframe::run_native(
        "Quack-Troller",
        native_options,
        Box::new(move |_cc| Ok(Box::new(DesktopGuiApp::new(state, server, hotspot, ble, primary_adapter, all_adapters)))),
    )
}
