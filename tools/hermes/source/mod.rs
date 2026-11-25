use crate::Result;
use regex::bytes::Regex;
use std::{collections::BTreeSet, fs, path::Path, process::Command};

const SPDX_HEADER: &str =
    r"^[[:blank:]]*(//|#|/\*|<!--|\*)?[[:blank:]]*SPDX-License-Identifier:[[:blank:]]*";
const COMMERCIAL_LICENSE: &str = "LicenseRef-CoPlay-Commercial";

fn credential_suffix(path: &Path) -> bool {
    path.extension()
        .and_then(|suffix| suffix.to_str())
        .is_some_and(|suffix| {
            matches!(
                suffix.to_ascii_lowercase().as_str(),
                "pk8" | "p7b" | "pem" | "key" | "p12" | "pfx" | "jks" | "keystore"
            )
        })
}

pub(super) fn packaged_credential(path: &Path) -> bool {
    path.iter().any(|part| part == "offline-mfi") || credential_suffix(path)
}

pub(super) fn check() -> Result<()> {
    let files = Command::new("git")
        .args(["ls-files", "-z", "--cached"])
        .output()?;
    if !files.status.success() {
        return Err(format!(
            "git ls-files failed: {}",
            String::from_utf8_lossy(&files.stderr)
        )
        .into());
    }
    let private_block =
        Regex::new(r"(?-u:-----BEGIN (?:[A-Z0-9 ]+ )?PRIVATE KEY-----\s+[A-Za-z0-9+/=\r\n]{40,})")?;
    let mut failures = BTreeSet::new();
    for name in String::from_utf8(files.stdout)?.split_terminator('\0') {
        let path = Path::new(name);
        if !path.is_file() {
            continue;
        }
        if path.iter().any(|part| part == ".private")
            || credential_suffix(path)
            || path
                .extension()
                .and_then(|suffix| suffix.to_str())
                .is_some_and(|suffix| {
                    suffix.eq_ignore_ascii_case("apk") || suffix.eq_ignore_ascii_case("aab")
                })
            || private_block.is_match(&fs::read(path)?)
        {
            failures.insert(name.to_owned());
        }
    }
    if !failures.is_empty() {
        return Err(format!(
            "credential or distribution files are forbidden in public source:\n{}",
            failures.into_iter().collect::<Vec<_>>().join("\n")
        )
        .into());
    }
    println!("public source: no tracked credential containers or private-key blocks");
    Ok(())
}

fn declared_license_paths(text: &str) -> BTreeSet<String> {
    let mut paths = BTreeSet::new();
    let mut prefix = "app/src/main/kotlin/run/jianyun/coplay/";
    for line in text
        .lines()
        .skip_while(|line| !line.starts_with("Covered source paths"))
    {
        if line.starts_with("Source history and scope:") {
            break;
        }
        if line.starts_with("Additional covered source paths") {
            prefix = "";
        }
        if matches!(
            Path::new(line)
                .extension()
                .and_then(|extension| extension.to_str()),
            Some("kt" | "rs" | "html" | "xml" | "c" | "h" | "mk")
        ) && !line.contains(char::is_whitespace)
        {
            paths.insert(format!("{prefix}{line}"));
        }
    }
    paths
}

pub(super) fn check_licenses() -> Result<()> {
    let declared =
        declared_license_paths(&fs::read_to_string("docs/licenses/CoPlay-Commercial.txt")?);
    if declared.is_empty() {
        return Err("no covered paths found in CoPlay-Commercial.txt".into());
    }
    let result = Command::new("git")
        .args([
            "grep",
            "-l",
            "-z",
            "-E",
            &format!("{SPDX_HEADER}.*{COMMERCIAL_LICENSE}"),
            "--",
            "*.kt",
            "*.rs",
            "*.html",
            "*.xml",
            "*.c",
            "*.h",
            "*.mk",
        ])
        .output()?;
    if !matches!(result.status.code(), Some(0 | 1)) {
        return Err(format!(
            "git grep failed: {}",
            String::from_utf8_lossy(&result.stderr)
        )
        .into());
    }
    let tracked = String::from_utf8(result.stdout)?;
    let headers: BTreeSet<_> = tracked.split_terminator('\0').map(str::to_owned).collect();
    let known: BTreeSet<_> = include_str!("commercial-header-exceptions.txt")
        .lines()
        .filter(|line| !line.is_empty() && !line.starts_with('#'))
        .map(str::to_owned)
        .collect();
    let dual_license = Regex::new(&format!(
        r"(?m){SPDX_HEADER}(?:A?GPL-3\.0-only) OR {COMMERCIAL_LICENSE}\b"
    ))?;
    for path in &headers {
        if !dual_license.is_match(&fs::read(path)?) {
            return Err(format!("{path}: expected an explicit GPL or AGPL alternative on the commercial SPDX header").into());
        }
    }
    let unlisted: BTreeSet<_> = headers.difference(&declared).cloned().collect();
    if declared.difference(&headers).next().is_some() || unlisted != known {
        return Err(format!(
            "commercial path list and tracked SPDX headers differ\nMissing headers or paths: {:?}\nUnlisted headers: {:?}\nStale exceptions: {:?}",
            declared.difference(&headers).collect::<Vec<_>>(),
            unlisted.difference(&known).collect::<Vec<_>>(),
            known.difference(&unlisted).collect::<Vec<_>>(),
        ).into());
    }
    for path in known {
        eprintln!("source license review: existing unlisted commercial SPDX header at {path}");
    }
    println!(
        "source licenses: {} declared paths match tracked SPDX headers",
        declared.len()
    );
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn separates_packaged_credentials_from_other_assets() {
        for (path, expected) in [
            ("assets/offline-mfi/f.txt", true),
            ("assets/test.PK8", true),
            ("assets/offline-mfi-help.txt", false),
            ("assets/licenses/LICENSE.txt", false),
        ] {
            assert_eq!(packaged_credential(Path::new(path)), expected);
        }
    }

    #[test]
    fn reads_scope_paths_without_treating_history_as_scope() {
        let paths = declared_license_paths("Covered source paths\n\nMain.kt\n\nAdditional covered source paths\n\nnative/core/src/x.rs\n\nSource history and scope:\nother.rs");
        assert_eq!(
            paths,
            BTreeSet::from([
                "app/src/main/kotlin/run/jianyun/coplay/Main.kt".to_owned(),
                "native/core/src/x.rs".to_owned(),
            ])
        );
    }

    #[test]
    fn discovers_spdx_headers_without_matching_source_string_literals() {
        let discovery = Regex::new(&format!("(?m){SPDX_HEADER}.*{COMMERCIAL_LICENSE}")).unwrap();
        for header in [
            "  SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial",
            "// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial",
            "# SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial",
            "/* SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial */",
            "<!-- SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial -->",
        ] {
            assert!(discovery.is_match(header.as_bytes()), "{header}");
        }
        assert!(!discovery.is_match(include_bytes!("mod.rs")));
    }
}
