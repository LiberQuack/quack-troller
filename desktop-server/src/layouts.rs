use serde::{Deserialize, Serialize};
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};
use tracing::{info, warn};

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct FourSlotConfig {
    #[serde(default)]
    pub top: Option<String>,
    #[serde(default)]
    pub right: Option<String>,
    #[serde(default)]
    pub bottom: Option<String>,
    #[serde(default)]
    pub left: Option<String>,
}

impl Default for FourSlotConfig {
    fn default() -> Self {
        Self::new("Y", "B", "A", "X")
    }
}

impl FourSlotConfig {
    fn new(top: &str, right: &str, bottom: &str, left: &str) -> Self {
        Self {
            top: Some(top.into()),
            right: Some(right.into()),
            bottom: Some(bottom.into()),
            left: Some(left.into()),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct WidgetConfig {
    pub id: String,
    #[serde(rename = "type")]
    pub widget_type: String,
    pub x: f32,
    pub y: f32,
    pub width_ratio: f32,
    pub height_ratio: f32,
    #[serde(default = "default_shape")]
    pub shape: String,
    #[serde(default = "default_mode")]
    pub mode: String,
    #[serde(default)]
    pub label: String,
    #[serde(default)]
    pub input: Option<String>,
    #[serde(default)]
    pub slots: FourSlotConfig,
    #[serde(default = "default_left")]
    pub stick_side: String,
    #[serde(default)]
    pub double_tap_action: Option<String>,
    #[serde(default = "default_left")]
    pub shoulder_side: String,
}

fn default_shape() -> String { "circle".into() }
fn default_mode() -> String { "glide".into() }
fn default_left() -> String { "left".into() }
fn default_version() -> u32 { 1 }

impl WidgetConfig {
    pub fn clamped(mut self) -> Self {
        self.x = self.x.clamp(0.0, 1.0);
        self.y = self.y.clamp(0.0, 1.0);
        let (min_h, max_h) = match self.widget_type.as_str() {
            "single_button" => (0.08, 0.45),
            "shoulder_group" => (0.14, 0.45),
            _ => (0.25, 0.85),
        };
        self.height_ratio = self.height_ratio.clamp(min_h, max_h);
        let square = matches!(self.widget_type.as_str(), "four_button" | "dpad" | "analog_stick")
            || (self.widget_type == "single_button" && (self.shape == "circle" || self.shape == "square"));
        self.width_ratio = if square { self.height_ratio } else { self.width_ratio.clamp(0.10, 1.35) };
        self
    }

    fn base(id: &str, widget_type: &str, x: f32, y: f32, w: f32, h: f32) -> Self {
        Self {
            id: id.into(), widget_type: widget_type.into(), x, y, width_ratio: w, height_ratio: h,
            shape: "circle".into(), mode: "glide".into(), label: String::new(), input: None,
            slots: FourSlotConfig::default(), stick_side: "left".into(),
            double_tap_action: None, shoulder_side: "left".into(),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct GamepadLayout {
    pub id: String,
    pub name: String,
    pub widgets: Vec<WidgetConfig>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct LayoutsDocument {
    #[serde(default = "default_version")]
    pub version: u32,
    pub active_layout_id: String,
    #[serde(default)]
    pub updated_at: u64,
    pub layouts: Vec<GamepadLayout>,
}

pub fn now_ms() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis() as u64).unwrap_or(0)
}

impl LayoutsDocument {
    pub fn normalized(mut self) -> Self {
        if self.layouts.is_empty() {
            self.layouts.push(default_layout());
        }
        for l in &mut self.layouts {
            l.widgets = l.widgets.drain(..).map(|w| w.clamped()).collect();
        }
        if !self.layouts.iter().any(|l| l.id == self.active_layout_id) {
            self.active_layout_id = self.layouts[0].id.clone();
        }
        if self.updated_at == 0 {
            self.updated_at = now_ms();
        }
        self
    }

    pub fn active_layout_name(&self) -> &str {
        self.layouts.iter().find(|l| l.id == self.active_layout_id)
            .or_else(|| self.layouts.first())
            .map(|l| l.name.as_str()).unwrap_or("Default")
    }
}

pub fn default_widgets() -> Vec<WidgetConfig> {
    let top = |id, x, w, key: &str| WidgetConfig {
        shape: "rectangle".into(), mode: "tap".into(), label: key.into(), input: Some(key.into()),
        ..WidgetConfig::base(id, "single_button", x, 0.01, w, 0.095)
    };
    let shoulder = |id, x, side: &str| WidgetConfig {
        shape: "rectangle".into(), shoulder_side: side.into(), stick_side: side.into(),
        ..WidgetConfig::base(id, "shoulder_group", x, 0.16, 0.72, 0.22)
    };
    let pad = |id, wtype, x, slots| WidgetConfig {
        shape: "square".into(), slots, ..WidgetConfig::base(id, wtype, x, 0.84, 0.53, 0.53)
    };
    let stick = |id, x, label: &str, side: &str, dbl: &str| WidgetConfig {
        label: label.into(), stick_side: side.into(), shoulder_side: side.into(),
        double_tap_action: Some(dbl.into()), ..WidgetConfig::base(id, "analog_stick", x, 0.96, 0.53, 0.53)
    };
    vec![
        top("w_view", 0.37, 0.16, "VIEW"),
        top("w_guide", 0.455, 0.15, "GUIDE"),
        top("w_share", 0.545, 0.16, "SHARE"),
        top("w_menu", 0.63, 0.16, "MENU"),
        shoulder("w_l_shoulder", 0.02, "left"),
        shoulder("w_r_shoulder", 0.98, "right"),
        pad("w_dpad", "dpad", 0.02, FourSlotConfig::new("DPAD_UP", "DPAD_RIGHT", "DPAD_DOWN", "DPAD_LEFT")),
        stick("w_ls", 0.33, "LS", "left", "L3"),
        stick("w_rs", 0.67, "RS", "right", "R3"),
        pad("w_abxy", "four_button", 0.98, FourSlotConfig::default()),
    ]
}

pub fn default_layout() -> GamepadLayout {
    GamepadLayout { id: "default".into(), name: "Default".into(), widgets: default_widgets() }
}

pub fn default_layouts_document() -> LayoutsDocument {
    LayoutsDocument { version: 1, active_layout_id: "default".into(), updated_at: now_ms(), layouts: vec![default_layout()] }
}

pub fn default_layouts_path() -> PathBuf {
    if let Ok(xdg) = std::env::var("XDG_CONFIG_HOME") {
        if !xdg.is_empty() { return PathBuf::from(xdg).join("quack-troller").join("layouts.json"); }
    }
    if let Ok(home) = std::env::var("HOME") {
        if !home.is_empty() { return PathBuf::from(home).join(".config").join("quack-troller").join("layouts.json"); }
    }
    PathBuf::from("./quack-troller-layouts.json")
}

pub fn load_or_create_layouts(path: &Path) -> LayoutsDocument {
    if let Ok(raw) = std::fs::read_to_string(path) {
        match serde_json::from_str::<LayoutsDocument>(&raw) {
            Ok(doc) => { info!("Loaded saved layouts from {}", path.display()); return doc.normalized(); }
            Err(e) => warn!("Failed to parse {}: {}. Using defaults.", path.display(), e),
        }
    }
    let doc = default_layouts_document();
    if let Err(e) = save_layouts_sync(path, &doc) { warn!("Could not write initial layouts file {}: {}", path.display(), e); }
    doc
}

pub fn save_layouts_sync(path: &Path, doc: &LayoutsDocument) -> std::io::Result<()> {
    if let Some(parent) = path.parent() {
        if !parent.as_os_str().is_empty() { std::fs::create_dir_all(parent)?; }
    }
    let json = serde_json::to_string_pretty(doc).map_err(|e| std::io::Error::new(std::io::ErrorKind::InvalidData, e))?;
    let tmp = path.with_extension("json.tmp");
    std::fs::write(&tmp, json)?;
    std::fs::rename(tmp, path)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn roundtrip_default_layouts_json() {
        let doc = default_layouts_document();
        let parsed: LayoutsDocument = serde_json::from_str(&serde_json::to_string(&doc).unwrap()).unwrap();
        assert_eq!(parsed.layouts.len(), 1);
        assert_eq!(parsed.layouts[0].widgets.len(), 10);
        assert_eq!(parsed.active_layout_id, "default");
    }

    #[test]
    fn save_and_load_layouts_file() {
        let dir = std::env::temp_dir().join("quack_troller_test_layouts");
        let _ = std::fs::remove_dir_all(&dir);
        let file = dir.join("layouts.json");
        let mut doc = default_layouts_document();
        doc.layouts[0].name = "FPS Custom".into();
        save_layouts_sync(&file, &doc).unwrap();
        assert_eq!(load_or_create_layouts(&file).layouts[0].name, "FPS Custom");
        let _ = std::fs::remove_dir_all(&dir);
    }
}
