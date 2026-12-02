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

/// Adds or replaces the item with the same id in the document's `key` list (layouts, macros); the rest stays
/// as it is. Devices commit one item at a time, so one device's commit never undoes another's.
fn upsert_item(doc: &Value, key: &str, item: Value) -> Value {
    let Some(id) = item["id"].as_str().map(str::to_string) else { return doc.clone() };
    let mut next = doc.clone();
    if !next.is_object() {
        next = serde_json::json!({});
    }
    if !next[key].is_array() {
        next[key] = serde_json::json!([]);
    }
    let items = next[key].as_array_mut().unwrap();
    match items.iter_mut().find(|i| i["id"] == id.as_str()) {
        Some(existing) => *existing = item,
        None => items.push(item),
    }
    next
}

fn delete_item(doc: &Value, key: &str, id: &str) -> Value {
    let mut next = doc.clone();
    if let Some(items) = next[key].as_array_mut() {
        items.retain(|i| i["id"] != id);
    }
    next
}

pub fn upsert_layout(doc: &Value, layout: Value) -> Value {
    let id = layout["id"].clone();
    let mut next = upsert_item(doc, "layouts", layout);
    if next.is_object() && next["activeLayoutId"].is_null() && id.is_string() {
        next["activeLayoutId"] = id;
    }
    next
}

pub fn delete_layout(doc: &Value, id: &str) -> Value {
    let mut next = delete_item(doc, "layouts", id);
    if next["activeLayoutId"] == id {
        next["activeLayoutId"] = next["layouts"].get(0).map(|l| l["id"].clone()).unwrap_or(Value::Null);
    }
    next
}

/// Macros are shared by every layout and device; each change replaces that macro on the PC
pub fn upsert_macro(doc: &Value, macro_: Value) -> Value {
    upsert_item(doc, "macros", macro_)
}

pub fn delete_macro(doc: &Value, id: &str) -> Value {
    delete_item(doc, "macros", id)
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
    fn commits_and_deletes_macros_beside_layouts() {
        let doc = upsert_layout(&Value::Null, serde_json::json!({ "id": "a", "name": "A" }));
        let doc = upsert_macro(&doc, serde_json::json!({ "id": "m1", "name": "Combo" }));
        let doc = upsert_macro(&doc, serde_json::json!({ "id": "m1", "name": "Combo 2" }));
        assert_eq!(doc["macros"].as_array().unwrap().len(), 1);
        assert_eq!(doc["macros"][0]["name"], "Combo 2");
        assert_eq!(doc["layouts"].as_array().unwrap().len(), 1);
        let doc = delete_macro(&doc, "m1");
        assert_eq!(doc["macros"].as_array().unwrap().len(), 0);
        assert_eq!(doc["activeLayoutId"], "a");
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
