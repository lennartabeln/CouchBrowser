//! JNI bridge to Brave's `adblock-rust` engine.
//!
//! Filter lists are parsed into an engine on the Kotlin side's background
//! thread. The compiled engine is serialized to a cache file so subsequent
//! launches only have to load the flatbuffer. Resources (scriptlets and
//! redirects) are kept in a separate JSON file and attached to each engine.

use std::collections::{HashMap, HashSet};
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};

use adblock::lists::{FilterFormat, FilterSet, ParseOptions};
use adblock::request::Request;
use adblock::resources::Resource;
use adblock::Engine;
use jni::objects::{JClass, JObjectArray, JString};
use jni::sys::{jlong, jstring};
use jni::JNIEnv;
use serde_json::{json, Value};

const REGEX_CLEANUP_SECONDS: u64 = 60;
const REGEX_UNUSED_SECONDS: u64 = 20 * 60;

type EngineHandle = Arc<Engine>;

fn engines() -> &'static Mutex<HashMap<jlong, EngineHandle>> {
    static ENGINES: OnceLock<Mutex<HashMap<jlong, EngineHandle>>> = OnceLock::new();
    ENGINES.get_or_init(|| Mutex::new(HashMap::new()))
}

fn next_id() -> i64 {
    static NEXT_ID: AtomicI64 = AtomicI64::new(1);
    NEXT_ID.fetch_add(1, Ordering::Relaxed)
}

fn register(engine: Engine) -> jlong {
    let id = next_id();
    match engines().lock() {
        Ok(mut map) => {
            map.insert(id, Arc::new(engine));
            id
        }
        Err(_) => 0,
    }
}

fn lookup(handle: jlong) -> Option<EngineHandle> {
    if handle == 0 {
        return None;
    }
    engines().lock().ok()?.get(&handle).cloned()
}

fn jstr(env: &mut JNIEnv, value: &JString) -> String {
    env.get_string(value).map(|s| s.into()).unwrap_or_default()
}

fn read_strings(env: &mut JNIEnv, items: &JObjectArray) -> Vec<String> {
    let len = env.get_array_length(items).unwrap_or(0).max(0);
    let mut out = Vec::with_capacity(len as usize);
    for i in 0..len {
        if let Ok(obj) = env.get_object_array_element(items, i) {
            let text = JString::from(obj);
            out.push(jstr(env, &text));
        }
    }
    out
}

fn read_text(path: &str) -> Option<String> {
    let bytes = std::fs::read(path).ok()?;
    Some(match String::from_utf8(bytes) {
        Ok(text) => text,
        Err(err) => String::from_utf8_lossy(err.as_bytes()).into_owned(),
    })
}

fn load_resources(path: &str) -> Vec<Resource> {
    if path.is_empty() {
        return Vec::new();
    }
    let Some(text) = read_text(path) else {
        return Vec::new();
    };
    serde_json::from_str::<Vec<Resource>>(&text).unwrap_or_default()
}

fn configure_engine(engine: &Engine) {
    engine.set_regex_discard_policy(adblock::engine::RegexDiscardPolicy {
        cleanup_interval: std::time::Duration::from_secs(REGEX_CLEANUP_SECONDS),
        discard_unused_time: std::time::Duration::from_secs(REGEX_UNUSED_SECONDS),
    });
}

fn attach_resources(engine: &mut Engine, resources_path: &str) {
    let resources = load_resources(resources_path);
    if !resources.is_empty() {
        engine.use_resources(resources);
    }
}

fn build_engine(list_paths: &[String], resources_path: &str) -> Option<Engine> {
    let mut set = FilterSet::new(false);
    let mut added = 0usize;
    for path in list_paths {
        let Some(text) = read_text(path) else {
            continue;
        };
        let format = if path.ends_with(".hosts") {
            FilterFormat::Hosts
        } else {
            FilterFormat::Standard
        };
        let options = ParseOptions {
            format,
            ..Default::default()
        };
        if !text.trim().is_empty() {
            set.add_filter_list(text, options);
            added += 1;
        }
    }
    if added == 0 {
        return None;
    }
    let mut engine = Engine::new_with_filter_set(set);
    configure_engine(&engine);
    attach_resources(&mut engine, resources_path);
    Some(engine)
}

fn write_atomic(path: &str, bytes: &[u8]) -> bool {
    use std::io::Write;
    let tmp = format!("{path}.tmp");
    let written = std::fs::File::create(&tmp)
        .and_then(|mut file| {
            file.write_all(bytes)?;
            file.sync_all()
        })
        .is_ok();
    if !written || std::fs::rename(&tmp, path).is_err() {
        let _ = std::fs::remove_file(&tmp);
        return false;
    }
    true
}

fn new_string(env: &mut JNIEnv, value: String) -> jstring {
    match env.new_string(value) {
        Ok(text) => text.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

fn match_result_to_string(result: &adblock::blocker::BlockerResult) -> String {
    if !result.should_block() {
        return String::new();
    }
    match &result.redirect {
        Some(redirect) if !redirect.is_empty() => format!("R{redirect}"),
        _ => "B".to_string(),
    }
}

#[no_mangle]
pub extern "system" fn Java_de_couchbrowser_tv_AdblockNative_nativeBuild(
    mut env: JNIEnv,
    _class: JClass,
    list_paths: JObjectArray,
    resources_path: JString,
    cache_path: JString,
) -> jlong {
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let paths = read_strings(&mut env, &list_paths);
        let resources = jstr(&mut env, &resources_path);
        let cache = jstr(&mut env, &cache_path);
        let Some(engine) = build_engine(&paths, &resources) else {
            return 0;
        };
        if !cache.is_empty() && !write_atomic(&cache, &engine.serialize()) {
            return 0;
        }
        register(engine)
    }));
    result.unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_de_couchbrowser_tv_AdblockNative_nativeLoad(
    mut env: JNIEnv,
    _class: JClass,
    cache_path: JString,
    resources_path: JString,
) -> jlong {
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let cache = jstr(&mut env, &cache_path);
        if cache.is_empty() {
            return 0;
        }
        let bytes = match std::fs::read(&cache) {
            Ok(data) if !data.is_empty() => data,
            _ => return 0,
        };
        let resources = jstr(&mut env, &resources_path);
        let mut engine = Engine::default();
        if engine.deserialize(&bytes).is_err() {
            return 0;
        }
        configure_engine(&engine);
        attach_resources(&mut engine, &resources);
        register(engine)
    }));
    result.unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_de_couchbrowser_tv_AdblockNative_nativeFree(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        if handle != 0 {
            if let Ok(mut map) = engines().lock() {
                map.remove(&handle);
            }
        }
    }));
    let _ = result;
}

#[no_mangle]
pub extern "system" fn Java_de_couchbrowser_tv_AdblockNative_nativeCheck(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    url: JString,
    source_url: JString,
    request_type: JString,
    method: JString,
) -> jstring {
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let Some(engine) = lookup(handle) else {
            return String::new();
        };
        let url = jstr(&mut env, &url);
        let source = jstr(&mut env, &source_url);
        let request_type = jstr(&mut env, &request_type);
        let method = jstr(&mut env, &method);
        let request = Request::new(&url, &source, &request_type, &method)
            .or_else(|_| Request::new(&url, &url, &request_type, &method));
        let Ok(request) = request else {
            return String::new();
        };
        let matched = engine.check_network_request(&request);
        match_result_to_string(&matched)
    }));
    let text = result.unwrap_or_default();
    new_string(&mut env, text)
}

#[no_mangle]
pub extern "system" fn Java_de_couchbrowser_tv_AdblockNative_nativeCosmetic(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    url: JString,
) -> jstring {
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let Some(engine) = lookup(handle) else {
            return String::new();
        };
        let url = jstr(&mut env, &url);
        let resources = engine.url_cosmetic_resources(&url);
        let mut hide: Vec<String> = resources.hide_selectors.into_iter().collect();
        hide.sort();
        let mut exceptions: Vec<String> = resources.exceptions.into_iter().collect();
        exceptions.sort();
        let mut procedural: Vec<Value> = resources
            .procedural_actions
            .into_iter()
            .filter_map(|raw| serde_json::from_str::<Value>(&raw).ok())
            .collect();
        procedural.sort_by(|a, b| a.to_string().cmp(&b.to_string()));
        let payload = json!({
            "hide_selectors": hide,
            "exceptions": exceptions,
            "procedural": procedural,
            "injected_script": resources.injected_script,
            "generichide": resources.generichide,
        });
        payload.to_string()
    }));
    let text = result.unwrap_or_default();
    new_string(&mut env, text)
}

#[no_mangle]
pub extern "system" fn Java_de_couchbrowser_tv_AdblockNative_nativeHiddenSelectors(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    classes: JObjectArray,
    ids: JObjectArray,
    exceptions: JObjectArray,
) -> jstring {
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let Some(engine) = lookup(handle) else {
            return "[]".to_string();
        };
        let classes = read_strings(&mut env, &classes);
        let ids = read_strings(&mut env, &ids);
        let exceptions: HashSet<String> = read_strings(&mut env, &exceptions).into_iter().collect();
        let selectors =
            engine.hidden_class_id_selectors(classes.iter(), ids.iter(), &exceptions);
        serde_json::to_string(&selectors).unwrap_or_else(|_| "[]".to_string())
    }));
    let text = result.unwrap_or_else(|_| "[]".to_string());
    new_string(&mut env, text)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::{Path, PathBuf};
    use std::time::{SystemTime, UNIX_EPOCH};

    const STANDARD_FILTERS: &str = r#"
! test standard list
||ads.example.com^
||redirect.example.com/widget.js$script,redirect=noopjs
@@||example.com/allowed.js$script
example.com##.ad-banner
example.com##.sponsored:style(display: none !important)
example.com##.overlay:remove()
example.com##.feed > .item:has-text(Sponsored):upward(1)
example.com##+js(set-constant, foo, bar)
##.generic-ad
"#;

    const HOSTS_FILTERS: &str = r#"
# test hosts list
0.0.0.0 ads.example.org
127.0.0.1 tracker.example.org
"#;

    const RESOURCES_JSON: &str = r#"[
      {
        "name": "noopjs",
        "aliases": ["noopjs.js"],
        "kind": {"mime": "application/javascript"},
        "content": "Lyogbm9vcCAqLw=="
      },
      {
        "name": "set-constant.js",
        "aliases": ["set-constant"],
        "kind": {"mime": "application/javascript"},
        "content": "ZnVuY3Rpb24gc2V0Q29uc3RhbnQoYSwgYikgeyB3aW5kb3dbYV0gPSBiOyB9"
      }
    ]"#;

    struct TempDir(PathBuf);

    impl TempDir {
        fn new(label: &str) -> Self {
            let nanos = SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .map(|d| d.as_nanos())
                .unwrap_or(0);
            let path = std::env::temp_dir().join(format!(
                "adblock-jni-test-{label}-{}-{nanos}",
                std::process::id()
            ));
            std::fs::create_dir_all(&path).unwrap();
            Self(path)
        }

        fn file(&self, name: &str, contents: &str) -> String {
            let path = self.0.join(name);
            std::fs::write(&path, contents).unwrap();
            path.to_string_lossy().into_owned()
        }

        fn path(&self) -> &Path {
            &self.0
        }
    }

    impl Drop for TempDir {
        fn drop(&mut self) {
            let _ = std::fs::remove_dir_all(&self.0);
        }
    }

    fn build_test_engine(dir: &TempDir) -> Engine {
        let standard = dir.file("test.txt", STANDARD_FILTERS);
        let hosts = dir.file("test.hosts", HOSTS_FILTERS);
        let resources = dir.file("resources.json", RESOURCES_JSON);
        build_engine(&[standard, hosts], &resources).expect("engine builds")
    }

    #[test]
    fn blocks_network_requests_and_redirects() {
        let dir = TempDir::new("network");
        let engine = build_test_engine(&dir);

        let blocked = Request::new(
            "https://ads.example.com/banner.js",
            "https://example.com/",
            "script",
            "GET",
        )
        .unwrap();
        let result = engine.check_network_request(&blocked);
        assert!(result.should_block());
        assert_eq!(match_result_to_string(&result), "B");

        let allowed = Request::new(
            "https://example.com/allowed.js",
            "https://example.com/",
            "script",
            "GET",
        )
        .unwrap();
        assert!(!engine.check_network_request(&allowed).should_block());

        let hosts_blocked = Request::new(
            "https://ads.example.org/asset",
            "https://example.com/",
            "image",
            "GET",
        )
        .unwrap();
        assert!(engine.check_network_request(&hosts_blocked).should_block());

        let redirect = Request::new(
            "https://redirect.example.com/widget.js",
            "https://example.com/",
            "script",
            "GET",
        )
        .unwrap();
        let result = engine.check_network_request(&redirect);
        assert!(result.should_block());
        let encoded = match_result_to_string(&result);
        assert!(encoded.starts_with("Rdata:"));
        assert!(encoded.contains("application/javascript"));
    }

    #[test]
    fn returns_cosmetic_selectors_procedural_actions_and_scriptlets() {
        let dir = TempDir::new("cosmetic");
        let engine = build_test_engine(&dir);
        let resources = engine.url_cosmetic_resources("https://example.com/page");

        assert!(resources.hide_selectors.contains(".ad-banner"));
        assert!(!resources.generichide);
        let procedural: Vec<String> = resources
            .procedural_actions
            .iter()
            .cloned()
            .collect();
        assert!(procedural.iter().any(|rule| rule.contains("remove")));
        assert!(procedural.iter().any(|rule| rule.contains("style")));
        assert!(procedural.iter().any(|rule| rule.contains("upward")));
        assert!(resources.injected_script.contains("setConstant"));
        assert!(resources.injected_script.contains("foo"));
        assert!(resources.injected_script.contains("bar"));

        let exceptions = HashSet::new();
        let generic = engine.hidden_class_id_selectors(
            ["generic-ad"],
            std::iter::empty::<&str>(),
            &exceptions,
        );
        assert_eq!(generic, vec![".generic-ad".to_string()]);
    }

    #[test]
    fn serialized_engine_round_trips_and_resources_reattach() {
        let dir = TempDir::new("serialize");
        let engine = build_test_engine(&dir);
        let serialized = engine.serialize();
        assert!(!serialized.is_empty());

        let mut restored = Engine::default();
        restored.deserialize(&serialized).expect("cache loads");
        let resources = dir.file("resources.json", RESOURCES_JSON);
        attach_resources(&mut restored, &resources);

        let request = Request::new(
            "https://tracker.example.org/pixel",
            "https://example.com/",
            "image",
            "GET",
        )
        .unwrap();
        assert!(restored.check_network_request(&request).should_block());

        let cosmetic = restored.url_cosmetic_resources("https://example.com/page");
        assert!(cosmetic.injected_script.contains("setConstant"));
        assert!(cosmetic.hide_selectors.contains(".ad-banner"));

        let cache = dir.path().join("engine.dat");
        assert!(write_atomic(&cache.to_string_lossy(), &serialized));
        assert_eq!(std::fs::read(&cache).unwrap(), serialized);
        assert!(!dir.path().join("engine.dat.tmp").exists());
    }

    #[test]
    fn invalid_inputs_fail_gracefully() {
        assert!(build_engine(&[], "").is_none());
        assert!(load_resources("").is_empty());
        assert!(load_resources("/definitely/missing/resources.json").is_empty());
    }
}
