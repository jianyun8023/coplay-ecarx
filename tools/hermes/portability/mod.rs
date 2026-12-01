mod dependencies;
mod rust_ast;

use crate::Result;
use std::{
    fs,
    path::{Path, PathBuf},
    process::Command,
};

fn collect_sources(directory: &Path, sources: &mut Vec<PathBuf>) -> Result<()> {
    for entry in fs::read_dir(directory)? {
        let entry = entry?;
        let kind = entry.file_type()?;
        if kind.is_dir() {
            collect_sources(&entry.path(), sources)?;
        } else if entry.path().extension().is_some_and(|ext| ext == "rs") && entry.path().is_file()
        {
            sources.push(entry.path());
        }
    }
    Ok(())
}

fn check_syntax(sources: &[PathBuf]) -> Result<()> {
    let status = Command::new("ast-grep")
        .args(["scan", "--inline-rules", include_str!("rules.yml")])
        .args(sources)
        .status()?;
    if !status.success() {
        return Err(format!("Rust core syntax rules failed ({status})").into());
    }
    Ok(())
}

pub(super) fn check() -> Result<()> {
    let roots = [
        Path::new("native/core/src"),
        Path::new("native/core/tests"),
        Path::new("native/lane-vision/src"),
        Path::new("native/lane-vision/tests"),
    ];
    for root in roots {
        if !root.is_dir() {
            return Err(format!("missing core source root {}", root.display()).into());
        }
    }
    if !roots[0].join("lib.rs").is_file() {
        return Err("missing core entry native/core/src/lib.rs".into());
    }
    let mut sources = Vec::new();
    for root in roots {
        let previous_count = sources.len();
        collect_sources(root, &mut sources)?;
        if sources.len() == previous_count {
            return Err(format!("no Rust sources in {}", root.display()).into());
        }
    }
    sources.sort();
    let allowlist = "tools/hermes/portability/core-portability-allowlist.txt";
    if !fs::read_to_string(allowlist)?.trim().is_empty() {
        return Err(format!("{allowlist} must remain empty").into());
    }
    check_syntax(&sources)?;
    let mut rejected = false;
    for source in &sources {
        rejected |= rust_ast::scan(source)?;
    }
    if rejected {
        return Err("Rust core contains platform API references".into());
    }
    dependencies::check()?;
    println!("portability: scanned {} Rust sources", sources.len());
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn syntax_preserves_rejection_and_legitimate_near_misses() {
        let dir = tempfile::tempdir().unwrap();
        let file = dir.path().join("fixture.rs");
        for (source, expected) in [
            ("use jni_sys::JNIEnv;", Some("core-jni")),
            ("use crate::platform::stream;", Some("core-platform")),
            (
                "#[cfg_attr(any(test,\n target_os = \"android\"), allow(dead_code))] fn f() {}",
                Some("core-target-os"),
            ),
            ("macro_rules! m { () => {} }", Some("core-macro-definition")),
            ("pub macro m { () => {} }", Some("core-parse-error")),
            (
                "fn f() { let target_os = \"android\"; let platform = \"JNIEnv\"; }",
                None,
            ),
        ] {
            fs::write(&file, source).unwrap();
            let output = Command::new("ast-grep")
                .args([
                    "scan",
                    "--json=compact",
                    "--inline-rules",
                    include_str!("rules.yml"),
                ])
                .arg(&file)
                .output()
                .unwrap();
            let findings = String::from_utf8(output.stdout).unwrap();
            assert_eq!(
                output.status.code(),
                Some(i32::from(expected.is_some())),
                "{source}: {findings}"
            );
            if let Some(rule) = expected {
                assert!(findings.contains(rule), "{source}: {findings}");
            }
        }
    }
}
pub(super) mod jni;
