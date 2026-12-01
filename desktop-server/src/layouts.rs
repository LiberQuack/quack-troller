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

/// Adds or replaces the layout with the same id; the rest of the shared document stays as it is.
/// Devices commit one layout at a time, so one device's commit never undoes another's.
pub fn upsert_layout(doc: &Value, layout: Value) -> Value {
    let Some(id) = layout["id"].as_str().map(str::to_string) else { return doc.clone() };
    let mut next = doc.clone();
    if !next.is_object() {
        next = serde_json::json!({ "activeLayoutId": id });
    }
    if !next["layouts"].is_array() {
        next["layouts"] = serde_json::json!([]);
    }
    let layouts = next["layouts"].as_array_mut().unwrap();
    match layouts.iter_mut().find(|l| l["id"] == id.as_str()) {
        Some(existing) => *existing = layout,
        None => layouts.push(layout),
    }
    next
}

pub fn delete_layout(doc: &Value, id: &str) -> Value {
    let mut next = doc.clone();
    let Some(layouts) = next["layouts"].as_array_mut() else { return next };
    layouts.retain(|l| l["id"] != id);
    let first = layouts.first().map(|l| l["id"].clone()).unwrap_or(Value::Null);
    if next["activeLayoutId"] == id {
        next["activeLayoutId"] = first;
    }
    next
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn commits_and_deletes_one_layout_at_a_time() {
        let doc = upsert_layout(&Value::Null, serde_json::json!({ "id": "a", "name": "A" }));
        assert_eq!(doc["activeLayoutId"], "a");
        let doc = upsert_layout(&doc, serde_json::json!({ "id": "b", "name": "B" }));
        let doc = upsert_layout(&doc, serde_json::json!({ "id": "a", "name": "A2" }));
        assert_eq!(doc["layouts"].as_array().unwrap().len(), 2);
        assert_eq!(doc["layouts"][0]["name"], "A2");
        assert_eq!(upsert_layout(&doc, serde_json::json!({ "name": "no id" })), doc);
        let doc = delete_layout(&doc, "a");
        assert_eq!(doc["layouts"].as_array().unwrap().len(), 1);
        assert_eq!(doc["activeLayoutId"], "b");
    }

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
