use std::{
    fs,
    path::Path,
    process::{Command, Output},
};

fn hermes(root: &Path, args: &[&str]) -> Output {
    Command::new(env!("CARGO_BIN_EXE_hermes"))
        .current_dir(root)
        .args(args)
        .output()
        .unwrap()
}

fn git(root: &Path, args: &[&str]) -> String {
    let output = Command::new("git")
        .current_dir(root)
        .args([
            "-c",
            "user.name=Hermes tests",
            "-c",
            "user.email=hermes@example.invalid",
            "-c",
            "commit.gpgsign=false",
        ])
        .args(args)
        .output()
        .unwrap();
    assert!(
        output.status.success(),
        "{args:?}: {}",
        String::from_utf8_lossy(&output.stderr)
    );
    String::from_utf8(output.stdout).unwrap().trim().to_owned()
}

fn write(root: &Path, path: &str, content: &str) {
    let path = root.join(path);
    fs::create_dir_all(path.parent().unwrap()).unwrap();
    fs::write(path, content).unwrap();
}

#[test]
fn help_and_invalid_commands_have_distinct_exit_statuses() {
    let root = tempfile::tempdir().unwrap();
    for args in [
        &["--help"][..],
        &["collect-logcat", "--help"],
        &["test-watchdog", "--help"],
    ] {
        let output = hermes(root.path(), args);
        assert!(output.status.success(), "{output:?}");
        assert!(String::from_utf8_lossy(&output.stdout).contains("Usage:"));
    }
    for args in [&[][..], &["unsupported"], &["apk", "public"]] {
        assert!(!hermes(root.path(), args).status.success());
    }
}

#[test]
fn public_source_checks_the_git_index_and_reports_paths_without_secret_contents() {
    let root = tempfile::tempdir().unwrap();
    let root = root.path();
    git(root, &["init", "--quiet"]);
    write(root, "source.rs", "fn main() {}\n");
    write(root, "local.key", "untracked development input");
    git(root, &["add", "source.rs"]);
    assert!(hermes(root, &["source"]).status.success());
    let payload = "A".repeat(80);
    for path in [
        "assets/key.PEM",
        "output/release.APK",
        ".private/seed.bin",
        "src/data.txt",
    ] {
        write(
            root,
            path,
            &format!("-----BEGIN PRIVATE KEY-----\n{payload}\n"),
        );
        git(root, &["add", "--", path]);
        let result = hermes(root, &["source"]);
        assert!(!result.status.success());
        let error = String::from_utf8_lossy(&result.stderr);
        assert!(error.contains(path), "{error}");
        assert!(!error.contains(&payload));
        fs::remove_file(root.join(path)).unwrap();
        git(root, &["add", "-u"]);
        assert!(hermes(root, &["source"]).status.success());
    }
}

#[test]
fn license_gate_checks_declared_headers_new_scope_and_stale_exceptions() {
    let root = tempfile::tempdir().unwrap();
    let root = root.path();
    git(root, &["init", "--quiet"]);
    let header = "// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial\n";
    let declared = "app/src/main/kotlin/run/jianyun/coplay/Declared.kt";
    write(
        root,
        "docs/licenses/CoPlay-Commercial.txt",
        "Covered source paths\nDeclared.kt\nSource history and scope:\n",
    );
    write(root, declared, header);
    let exceptions: Vec<_> = include_str!("../source/commercial-header-exceptions.txt")
        .lines()
        .filter(|line| !line.is_empty() && !line.starts_with('#'))
        .collect();
    for path in &exceptions {
        write(root, path, header);
    }
    git(root, &["add", "."]);
    let clean = hermes(root, &["licenses"]);
    assert!(clean.status.success(), "{clean:?}");
    write(
        root,
        declared,
        "// SPDX-License-Identifier: LicenseRef-CoPlay-Commercial\n",
    );
    let invalid = hermes(root, &["licenses"]);
    assert!(!invalid.status.success());
    assert!(String::from_utf8_lossy(&invalid.stderr).contains("explicit GPL or AGPL alternative"));
    write(root, declared, header);
    write(root, "extra.rs", header);
    git(root, &["add", "extra.rs"]);
    let extra = hermes(root, &["licenses"]);
    assert!(!extra.status.success());
    assert!(String::from_utf8_lossy(&extra.stderr).contains("extra.rs"));
    fs::remove_file(root.join("extra.rs")).unwrap();
    git(root, &["add", "-u"]);
    if let Some(path) = exceptions.first() {
        write(root, path, "// SPDX-License-Identifier: GPL-3.0-only\n");
        let stale = hermes(root, &["licenses"]);
        assert!(!stale.status.success());
        assert!(String::from_utf8_lossy(&stale.stderr).contains("Stale exceptions:"));
    }
}

#[test]
fn ci_uses_the_pr_merge_base_and_builds_packaged_markdown() {
    let root = tempfile::tempdir().unwrap();
    let root = root.path();
    git(root, &["init", "--quiet"]);
    write(root, "README.md", "initial");
    git(root, &["add", "."]);
    git(root, &["commit", "--quiet", "-m", "base"]);
    let base = git(root, &["rev-parse", "HEAD"]);
    write(root, "native/core/src/lib.rs", "fn library() {}");
    git(root, &["add", "."]);
    git(root, &["commit", "--quiet", "-m", "target code"]);
    let target = git(root, &["rev-parse", "HEAD"]);
    git(root, &["checkout", "--quiet", "-b", "topic", &base]);
    write(root, "README.md", "documentation");
    git(root, &["add", "."]);
    git(root, &["commit", "--quiet", "-m", "topic docs"]);
    let docs = git(root, &["rev-parse", "HEAD"]);
    write(root, "shared/src/main/jniLibs/NOTICE.md", "packaged notice");
    git(root, &["add", "."]);
    git(root, &["commit", "--quiet", "-m", "topic notice"]);
    let notice = git(root, &["rev-parse", "HEAD"]);
    for (event, base, head, expected) in [
        ("pull_request", target.as_str(), docs.as_str(), "false"),
        ("push", target.as_str(), docs.as_str(), "true"),
        ("pull_request", target.as_str(), notice.as_str(), "true"),
        ("push", docs.as_str(), docs.as_str(), "false"),
        (
            "push",
            "0000000000000000000000000000000000000000",
            notice.as_str(),
            "true",
        ),
        (
            "push",
            "1111111111111111111111111111111111111111",
            notice.as_str(),
            "true",
        ),
        ("workflow_dispatch", "", "", "true"),
    ] {
        let result = hermes(root, &["classify", event, base, head]);
        assert!(result.status.success(), "{result:?}");
        assert_eq!(String::from_utf8(result.stdout).unwrap().trim(), expected);
    }
    assert!(!hermes(root, &["classify", "push", "invalid", &notice])
        .status
        .success());
}

#[test]
fn release_command_writes_the_update_contract_and_rejects_a_missing_default_abi() {
    let root = tempfile::tempdir().unwrap();
    let output = root.path().join("update.json");
    for default in ["arm64-v8a", "armeabi-v7a"] {
        let result = Command::new(env!("CARGO_BIN_EXE_hermes"))
            .args(["update-manifest"])
            .arg(&output)
            .env("UPDATE_TAG", "v155")
            .env("DEFAULT_ABI", default)
            .env("ABIS", "arm64-v8a x86_64")
            .env("RELEASE_NOTES", "# 更新\n- **说明**")
            .output()
            .unwrap();
        assert_eq!(
            result.status.success(),
            default == "arm64-v8a",
            "{result:?}"
        );
        if result.status.success() {
            let value: serde_json::Value =
                serde_json::from_slice(&fs::read(&output).unwrap()).unwrap();
            assert_eq!(value["tag"], "v155");
            assert_eq!(value["apk"], "CoPlay-v155-arm64-v8a-release.apk");
            assert_eq!(value["notes"], "更新\n• 说明");
            fs::remove_file(&output).unwrap();
        } else {
            assert!(!output.exists());
        }
    }
}
