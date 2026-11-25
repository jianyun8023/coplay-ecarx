use std::{fs, path::Path, process::Command};

use serde::Deserialize;

#[derive(Deserialize)]
struct Finding {
    file: String,
    #[serde(rename = "ruleId")]
    rule: String,
}

fn scan(cases: &[(&str, &str, Option<&str>)]) {
    let project = Path::new(env!("CARGO_MANIFEST_DIR")).join("../..");
    let fixture = tempfile::tempdir().unwrap();
    let root = fixture.path();
    fs::copy(project.join("sgconfig.yml"), root.join("sgconfig.yml")).unwrap();
    let rules = "tools/hermes/architecture/rules";
    fs::create_dir_all(root.join(rules)).unwrap();
    for rule in fs::read_dir(project.join(rules)).unwrap() {
        let rule = rule.unwrap();
        fs::copy(rule.path(), root.join(rules).join(rule.file_name())).unwrap();
    }
    for directory in ["native", "shared", "app", "samples"] {
        fs::create_dir(root.join(directory)).unwrap();
    }
    let mut expected = Vec::new();
    for (file, source, rule) in cases {
        let path = root.join(file);
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        fs::write(path, format!("{source}\n")).unwrap();
        if let Some(rule) = rule {
            expected.push(((*file).to_owned(), (*rule).to_owned()));
        }
    }
    expected.sort();
    let output = Command::new("ast-grep")
        .args([
            "scan",
            "--json=compact",
            "native",
            "shared",
            "app",
            "samples",
        ])
        .current_dir(root)
        .output()
        .unwrap();
    assert_eq!(
        output.status.code(),
        Some(i32::from(!expected.is_empty())),
        "{}",
        String::from_utf8_lossy(&output.stderr)
    );
    let mut actual: Vec<_> = serde_json::from_slice::<Vec<Finding>>(&output.stdout)
        .unwrap()
        .into_iter()
        .map(|finding| (finding.file, finding.rule))
        .collect();
    actual.sort();
    assert_eq!(actual, expected);
}

#[test]
fn architecture_rules_apply_at_their_production_source_paths() {
    scan(&[
        ("app/src/main/kotlin/Binding.kt", "external fun read(): Long", Some("dp-host-jni")),
        ("samples/maphost/src/release/kotlin/Map.kt", "external fun read(): Long", Some("dp-host-jni")),
        ("shared/src/main/kotlin/Owner.kt", "external fun read(): Long", None),
        ("app/src/debug/kotlin/Host.kt", "fun load() = System.loadLibrary(\"carplay_media\")", Some("dp-core-loader")),
        ("shared/src/main/kotlin/run/jianyun/coplay/airplay/NativeMedia.kt", "fun load() = System.loadLibrary(\"carplay_media\")", None),
        ("app/src/main/kotlin/Host.kt", "val hasCore = NativeMedia.available", Some("dp-core-fallback")),
        ("app/src/main/kotlin/Guard.kt", "fun begin() { check(NativeMedia.available) }", Some("dp-core-fallback")),
        ("shared/src/main/kotlin/Codec.kt", "import org.concentus.OpusDecoder", Some("dp-test-oracle")),
        ("shared/src/testCore/kotlin/Codec.kt", "import org.concentus.OpusDecoder", None),
        ("app/src/test/kotlin/Host.kt", "external fun read(): Long", None),
        ("native/core/src/lib.rs", "pub use media::audio;", Some("dp-rust-crate-root")),
        ("native/core/src/vehicle/mod.rs", "#[path = \"../old.rs\"] mod compat;", Some("dp-rust-module-path")),
        ("native/core/tests/contract.rs", "#[path = \"../old.rs\"] mod compat;", Some("dp-rust-module-path")),
        ("native/android/src/platform/vehicle/mod.rs", "#[path = \"../old.rs\"] mod compat;", Some("dp-rust-module-path")),
        ("native/android/tests/contract.rs", "#[path = \"../old.rs\"] mod compat;", Some("dp-rust-module-path")),
        ("native/platform-smoke/src/lib.rs", "#[path = \"../old.rs\"] mod compat;", Some("dp-rust-module-path")),
        ("native/platform-smoke/tests/contract.rs", "#[path = \"../old.rs\"] mod compat;", Some("dp-rust-module-path")),
        ("native/core/src/protocols/rtsp/mod.rs", "unsafe fn read(p: *const u8) -> u8 { *p }", Some("dp-rust-protocol-unsafe")),
        ("native/core/src/protocols/rtsp/jni.rs", "unsafe fn read(p: *const u8) -> u8 { *p }", Some("dp-rust-protocol-unsafe")),
        ("native/core/src/protocols/bplist/mod.rs", "unsafe fn read(p: *const u8) -> u8 { *p }", Some("dp-rust-protocol-unsafe")),
        ("native/core/src/protocols/bplist/jni.rs", "unsafe fn read(p: *const u8) -> u8 { *p }", Some("dp-rust-protocol-unsafe")),
        ("native/core/src/protocols/bplist/jni/convert.rs", "unsafe fn read(p: *const u8) -> u8 { *p }", Some("dp-rust-protocol-unsafe")),
        ("native/android/src/platform/protocols/bplist.rs", "unsafe fn read(p: *const u8) -> u8 { *p }", None),
        ("native/core/src/protocols/iap2_body.rs", "unsafe fn read(p: *const u8) -> u8 { *p }", Some("dp-rust-protocol-unsafe")),
        ("native/android/src/platform/protocols/iap2_body.rs", "unsafe fn read(p: *const u8) -> u8 { *p }", None),
        ("native/core/src/protocols/iap2_csm.rs", "unsafe fn read(p: *const u8) -> u8 { *p }", Some("dp-rust-protocol-unsafe")),
        ("native/android/src/platform/protocols/iap2_csm.rs", "unsafe fn read(p: *const u8) -> u8 { *p }", None),
        ("native/core/src/protocols/iap2_wire.rs", "unsafe fn read(p: *const u8) -> u8 { *p }", Some("dp-rust-protocol-unsafe")),
        ("native/android/src/platform/protocols/iap2_wire.rs", "unsafe fn read(p: *const u8) -> u8 { *p }", None),
        ("native/core/src/protocols/mqtt/jni.rs", "extern \"system\" fn Java_example() { panic!(); }", Some("dp-jni-panic")),
        ("native/core/src/transport/lockdown/jni.rs", "extern \"system\" fn Java_example(v: Vec<i64>) -> i32 { let w: [i64; 5] = v.try_into().unwrap(); 0 }", Some("dp-jni-panic")),
        ("native/android/src/platform/protocols/mqtt.rs", "extern \"system\" fn Java_example() { panic!(); }", Some("dp-jni-panic")),
        ("native/android/src/platform/transport/lockdown.rs", "extern \"system\" fn Java_example(v: Vec<i64>) -> i32 { let w: [i64; 5] = v.try_into().unwrap(); 0 }", Some("dp-jni-panic")),
        ("native/android/src/platform/protocols/rtsp.rs", "extern \"system\" fn Java_example() -> i32 { input().unwrap_or(-1) }", None),
        ("native/android/src/platform/transport/usbmux.rs", "unsafe extern \"system\" fn Java_example(env: Env) { (env.GetArrayLength.unwrap())(env, a); }", None),
        ("native/android/src/platform/jvm.rs", "extern \"C\" fn JNI_OnLoad() -> i32 { load().expect(\"library\") }", Some("dp-jni-panic")),
        ("native/core/src/session/controller/mod.rs", "fn retry() { std::thread::sleep(delay); }", Some("dp-session-thread")),
        ("native/android/src/platform/session/controller.rs", "fn retry() { std::thread::sleep(delay); }", None),
        ("native/core/src/media/audio/receiver.rs", "fn read(fd: i32) { unsafe { libc::close(fd); } }", Some("dp-receiver-close")),
        ("native/core/src/media/audio/buffered.rs", "fn read(fd: i32) { unsafe { libc::close(fd); } }", Some("dp-receiver-close")),
        ("native/core/src/media/video/receiver.rs", "fn read(fd: i32) { unsafe { libc::close(fd); } }", Some("dp-receiver-close")),
        ("native/android/src/platform/stream.rs", "fn read(fd: i32) { unsafe { libc::close(fd); } }", None),
        ("native/android/src/platform/media/receiver.rs", "fn read(fd: i32) { unsafe { libc::close(fd); } }", None),
        ("native/android/src/platform/media/buffered.rs", "fn read(fd: i32) { unsafe { libc::close(fd); } }", None),
    ]);
}

#[test]
fn crate_roots_allow_their_own_namespace_declarations() {
    scan(&[
        ("native/core/src/lib.rs", "//! Core\n#![allow(dead_code)]\npub mod media; pub mod protocols; pub mod session; pub mod transport; pub mod vehicle;", None),
        ("native/android/src/lib.rs", "//! Android\n#![allow(dead_code)]\n/* adapters */\n#[allow(unused)]\npub mod platform;", None),
    ]);
}

#[test]
fn core_root_rejects_the_platform_namespace() {
    scan(&[(
        "native/core/src/lib.rs",
        "pub mod platform;",
        Some("dp-rust-crate-root"),
    )]);
}

#[test]
fn android_root_rejects_other_core_namespaces_and_aliases() {
    for owner in ["media", "protocols", "session", "transport", "vehicle"] {
        for source in [
            format!("pub mod {owner};"),
            format!("pub use carplay_core::{owner};"),
        ] {
            scan(&[(
                "native/android/src/lib.rs",
                &source,
                Some("dp-rust-platform-crate-root"),
            )]);
        }
    }
}
