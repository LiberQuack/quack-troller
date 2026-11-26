use qrcode::render::unicode;
use qrcode::QrCode;

/// Renders a high-contrast Unicode QR code formatted for dark terminal displays
pub fn render_terminal_qr(url: &str) -> String {
    match QrCode::new(url.as_bytes()) {
        Ok(code) => {
            // Invert colors for standard dark-background Linux terminals:
            // The quiet zone and light spaces are rendered with White blocks (Light),
            // while QR modules remain dark (matching terminal background).
            code.render::<unicode::Dense1x2>()
                .dark_color(unicode::Dense1x2::Light)
                .light_color(unicode::Dense1x2::Dark)
                .quiet_zone(true)
                .build()
        }
        Err(e) => format!("Could not generate QR code: {}", e),
    }
}

/// Generates an RGBA ColorImage suitable for rendering inside the egui GUI window
pub fn generate_qr_color_image(url: &str, scale: usize) -> Option<egui::ColorImage> {
    let code = QrCode::new(url.as_bytes()).ok()?;
    let matrix_width = code.width();
    let quiet_zone = 3;
    let total_modules = matrix_width + quiet_zone * 2;
    let img_dim = total_modules * scale;

    let mut pixels = vec![255u8; img_dim * img_dim * 4]; // White background RGBA

    for my in 0..total_modules {
        for mx in 0..total_modules {
            let is_dark = if mx >= quiet_zone
                && mx < quiet_zone + matrix_width
                && my >= quiet_zone
                && my < quiet_zone + matrix_width
            {
                code[(mx - quiet_zone, my - quiet_zone)] == qrcode::Color::Dark
            } else {
                false
            };

            if is_dark {
                for py in 0..scale {
                    for px in 0..scale {
                        let y = my * scale + py;
                        let x = mx * scale + px;
                        let idx = (y * img_dim + x) * 4;
                        pixels[idx] = 22;      // R: #16161D
                        pixels[idx + 1] = 22;  // G
                        pixels[idx + 2] = 29;  // B
                        pixels[idx + 3] = 255; // A
                    }
                }
            }
        }
    }

    Some(egui::ColorImage::from_rgba_unmultiplied([img_dim, img_dim], &pixels))
}
