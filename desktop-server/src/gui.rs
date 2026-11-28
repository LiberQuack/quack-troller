use crate::network::NetworkAdapter;
use crate::qr::generate_qr_color_image;
use crate::AppState;
use eframe::egui;
use std::sync::Arc;
use std::time::{Duration, Instant};

pub struct DesktopGuiApp {
    state: Arc<AppState>,
    port: u16,
    selected_adapter: NetworkAdapter,
    all_adapters: Vec<NetworkAdapter>,
    current_url: String,
    qr_texture: Option<egui::TextureHandle>,
    copied_at: Option<Instant>,
}

impl DesktopGuiApp {
    pub fn new(
        state: Arc<AppState>,
        port: u16,
        primary_adapter: NetworkAdapter,
        all_adapters: Vec<NetworkAdapter>,
    ) -> Self {
        let current_url = format!("http://{}:{}", primary_adapter.ip, port);
        Self {
            state,
            port,
            selected_adapter: primary_adapter,
            all_adapters,
            current_url,
            qr_texture: None,
            copied_at: None,
        }
    }

    fn update_url(&mut self, ctx: &egui::Context) {
        self.current_url = format!("http://{}:{}", self.selected_adapter.ip, self.port);
        if let Some(img) = generate_qr_color_image(&self.current_url, 6) {
            self.qr_texture = Some(ctx.load_texture("qr_code", img, egui::TextureOptions::NEAREST));
        }
    }
}

impl eframe::App for DesktopGuiApp {
    fn ui(&mut self, ui: &mut egui::Ui, _frame: &mut eframe::Frame) {
        let ctx = ui.ctx().clone();

        // Request repaint every 500ms to update live stats
        ctx.request_repaint_after(Duration::from_millis(500));

        if self.qr_texture.is_none() {
            self.update_url(&ctx);
        }

        // Custom dark theme styling
        let mut visuals = egui::Visuals::dark();
        visuals.override_text_color = Some(egui::Color32::from_rgb(255, 255, 255));
        visuals.panel_fill = egui::Color32::from_rgb(22, 22, 29); // #16161D
        ctx.set_visuals(visuals);

        egui::CentralPanel::default().show(ui, |ui| {
            ui.vertical_centered(|ui| {
                ui.add_space(10.0);

                // Title
                ui.heading(
                    egui::RichText::new("Quack-Troller")
                        .size(24.0)
                        .strong()
                        .color(egui::Color32::from_rgb(255, 213, 79)), // Duck Yellow
                );

                ui.label(
                    egui::RichText::new("Connect your mobile device as a wireless gamepad")
                        .size(13.0)
                        .color(egui::Color32::from_rgb(129, 212, 250)),
                );

                ui.add_space(14.0);

                // QR Code Container
                if let Some(ref texture) = self.qr_texture {
                    egui::Frame::canvas(ui.style())
                        .fill(egui::Color32::WHITE)
                        .corner_radius(12.0)
                        .inner_margin(egui::Margin::same(12))
                        .show(ui, |ui| {
                            ui.image(egui::load::SizedTexture::new(texture.id(), egui::vec2(220.0, 220.0)));
                        });
                }

                ui.add_space(12.0);

                ui.label(
                    egui::RichText::new("Scan with phone camera or type URL:")
                        .size(13.0)
                        .color(egui::Color32::from_rgb(170, 170, 170)),
                );

                ui.add_space(4.0);

                // Plain Text URL Box
                egui::Frame::group(ui.style())
                    .fill(egui::Color32::from_rgb(34, 34, 46)) // #22222E
                    .corner_radius(8.0)
                    .inner_margin(egui::Margin::symmetric(14, 8))
                    .show(ui, |ui| {
                        ui.label(
                            egui::RichText::new(&self.current_url)
                                .size(17.0)
                                .monospace()
                                .strong()
                                .color(egui::Color32::from_rgb(0, 230, 118)), // Green
                        );
                    });

                ui.add_space(10.0);

                // Action Buttons: Copy Link & Open in Browser
                let is_copied = self
                    .copied_at
                    .is_some_and(|t| t.elapsed() < Duration::from_secs(2));
                let copy_label = match is_copied {
                    true => "Copied!",
                    false => "Copy Link",
                };

                // Two columns aligned toward the middle keep the button pair centered
                ui.columns(2, |cols| {
                    cols[0].with_layout(egui::Layout::right_to_left(egui::Align::Min), |ui| {
                        if ui.button(egui::RichText::new(copy_label).size(13.0)).clicked() {
                            ctx.copy_text(self.current_url.clone());
                            self.copied_at = Some(Instant::now());
                        }
                    });
                    cols[1].with_layout(egui::Layout::left_to_right(egui::Align::Min), |ui| {
                        if ui.button(egui::RichText::new("Open in Browser").size(13.0)).clicked() {
                            let _ = std::process::Command::new("xdg-open")
                                .arg(&self.current_url)
                                .spawn();
                        }
                    });
                });

                ui.add_space(16.0);
                ui.separator();
                ui.add_space(8.0);

                // Network Adapter Selection
                ui.horizontal(|ui| {
                    ui.label(egui::RichText::new("Network Adapter:").size(12.0).strong());

                    let current_label = format!("{} ({})", self.selected_adapter.name, self.selected_adapter.ip);
                    let mut changed = false;

                    egui::ComboBox::from_id_salt("adapter_selector")
                        .selected_text(current_label)
                        .show_ui(ui, |ui| {
                            for adapter in &self.all_adapters {
                                let label = format!(
                                    "{} ({}){}",
                                    adapter.name,
                                    adapter.ip,
                                    if adapter.is_default_route { " [Default Route]" } else { "" }
                                );
                                if ui
                                    .selectable_value(&mut self.selected_adapter.name, adapter.name.clone(), label)
                                    .clicked()
                                {
                                    self.selected_adapter = adapter.clone();
                                    changed = true;
                                }
                            }
                        });

                    if changed {
                        self.update_url(&ctx);
                    }
                });

                ui.add_space(10.0);

                // Footer Status Info
                let active_clients = self.state.active_clients.load(std::sync::atomic::Ordering::Relaxed);
                let total_reports = self.state.total_reports.load(std::sync::atomic::Ordering::Relaxed);
                let vpad_status = if self.state.uinput_enabled {
                    "Virtual Pads: Per-Client (/dev/uinput)"
                } else {
                    "Virtual Pads: Disabled (Web Only)"
                };
                let slots_text = match self.state.slot_manager.try_lock() {
                    Ok(mgr) => {
                        let active_labels: Vec<String> = mgr
                            .slots
                            .iter()
                            .filter(|s| s.connected)
                            .map(|s| format!("P{}", s.slot))
                            .collect();
                        if active_labels.is_empty() {
                            "0 active".to_string()
                        } else {
                            format!("{} ({})", active_labels.len(), active_labels.join(", "))
                        }
                    }
                    Err(_) => format!("{}", active_clients),
                };
                let layout_info = match self.state.layouts.try_read() {
                    Ok(doc) => format!("Layout: {} ({} saved)", doc.active_layout_name(), doc.layouts.len()),
                    Err(_) => "Layout: ...".to_string(),
                };

                ui.label(
                    egui::RichText::new(format!(
                        "{} | Clients: {} | Reports: {}\n{}",
                        vpad_status, slots_text, total_reports, layout_info
                    ))
                    .size(11.0)
                    .color(egui::Color32::from_rgb(130, 130, 150)),
                );
            });
        });
    }
}

pub fn run_desktop_gui(
    state: Arc<AppState>,
    port: u16,
    primary_adapter: NetworkAdapter,
    all_adapters: Vec<NetworkAdapter>,
) -> Result<(), eframe::Error> {
    let native_options = eframe::NativeOptions {
        viewport: egui::ViewportBuilder::default()
            .with_inner_size([440.0, 560.0])
            .with_min_inner_size([380.0, 480.0])
            .with_title("Quack-Troller 🎮 QR Code"),
        ..Default::default()
    };

    eframe::run_native(
        "Quack-Troller QR Code",
        native_options,
        Box::new(move |_cc| {
            Ok(Box::new(DesktopGuiApp::new(
                state,
                port,
                primary_adapter,
                all_adapters,
            )))
        }),
    )
}
