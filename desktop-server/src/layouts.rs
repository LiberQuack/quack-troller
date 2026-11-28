use serde_json::Value;
use std::path::{Path, PathBuf};
use tracing::warn;

// Layouts are stored as the web client sends them; the client owns the schema, defaults and validation.
pub fn default_layouts_path() -> PathBuf {
    if let Ok(xdg) = std::env::var("XDG_CONFIG_HOME") {
        if !xdg.is_empty() {
            return PathBuf::from(xdg).join("quack-troller").join("layouts.json");
        }
    }
    if let Ok(home) = std::env::var("HOME") {
        if !home.is_empty() {
            return PathBuf::from(home).join(".config").join("quack-troller").join("layouts.json");
        }
    }
    PathBuf::from("./quack-troller-layouts.json")
}

/// Null when nothing was saved yet; the client then keeps its built-in default layout
pub fn load_layouts(path: &Path) -> Value {
    let Ok(raw) = std::fs::read_to_string(path) else {
        return Value::Null;
    };
    serde_json::from_str(&raw).unwrap_or_else(|e| {
        warn!("Failed to parse {}: {}. Using client defaults.", path.display(), e);
        Value::Null
    })
}

pub fn save_layouts(path: &Path, doc: &Value) -> std::io::Result<()> {
    if let Some(parent) = path.parent() {
        std::fs::create_dir_all(parent)?;
    }
    let tmp = path.with_extension("json.tmp");
    std::fs::write(&tmp, serde_json::to_string_pretty(doc)?)?;
    std::fs::rename(tmp, path)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn save_and_load_layouts_file() {
        let dir = std::env::temp_dir().join("quack_troller_test_layouts");
        let _ = std::fs::remove_dir_all(&dir);
        let file = dir.join("layouts.json");
        assert_eq!(load_layouts(&file), Value::Null);

        let doc = serde_json::json!({ "activeLayoutId": "a", "layouts": [{ "id": "a", "name": "FPS Custom" }] });
        save_layouts(&file, &doc).unwrap();
        assert_eq!(load_layouts(&file), doc);
        let _ = std::fs::remove_dir_all(&dir);
    }
}
