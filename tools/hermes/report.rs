use crate::Result;
use chrono::Utc;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::{collections::BTreeMap, fs, path::Path, process::Command};

#[derive(Clone, Debug, Deserialize, Serialize)]
pub(crate) struct Location {
    pub file: String,
    pub line: Option<usize>,
    pub column: Option<usize>,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
pub(crate) struct Finding {
    pub fingerprint: String,
    pub variant: Option<String>,
    pub rule: String,
    pub severity: String,
    pub priority: String,
    pub basis: String,
    pub status: String,
    pub message: String,
    pub locations: Vec<Location>,
}

impl Finding {
    pub fn new(
        rule: &str,
        severity: &str,
        priority: &str,
        basis: &str,
        status: &str,
        message: &str,
        locations: Vec<Location>,
    ) -> Self {
        let identity = serde_json::to_vec(&(
            rule,
            message,
            locations
                .iter()
                .map(|location| &location.file)
                .collect::<Vec<_>>(),
        ))
        .unwrap();
        Self {
            variant: None,
            fingerprint: hash(&identity),
            rule: rule.into(),
            severity: severity.into(),
            priority: priority.into(),
            basis: basis.into(),
            status: status.into(),
            message: message.into(),
            locations,
        }
    }
}

#[derive(Debug, Deserialize, Serialize)]
pub(crate) struct Report {
    pub schema: u8,
    pub scope: String,
    pub generated_at: String,
    pub workspace_commit: Option<String>,
    pub workspace_dirty: Option<bool>,
    pub status: String,
    pub tools: BTreeMap<String, String>,
    pub gate_status: String,
    pub configuration: BTreeMap<String, String>,
    pub inputs: Vec<Input>,
    pub findings: Vec<Finding>,
    pub errors: Vec<String>,
}

#[derive(Debug, Deserialize, Serialize)]
pub(crate) struct Input {
    pub path: String,
    pub sha256: Option<String>,
    pub modified_at: Option<String>,
    pub status: String,
}

pub(crate) fn hash(bytes: &[u8]) -> String {
    format!("{:x}", Sha256::digest(bytes))
}

impl Report {
    pub fn new(scope: &str, root: &Path) -> Self {
        let git = |args: &[&str]| {
            Command::new("git")
                .args(args)
                .current_dir(root)
                .output()
                .ok()
                .filter(|o| o.status.success())
                .map(|o| String::from_utf8_lossy(&o.stdout).trim().to_owned())
        };
        Self {
            schema: 1,
            scope: scope.into(),
            generated_at: Utc::now().to_rfc3339(),
            workspace_commit: git(&["rev-parse", "HEAD"]),
            workspace_dirty: git(&["status", "--porcelain"]).map(|s| !s.is_empty()),
            status: "complete".into(),
            gate_status: "not-evaluated".into(),
            tools: BTreeMap::new(),
            configuration: BTreeMap::new(),
            inputs: Vec::new(),
            findings: Vec::new(),
            errors: Vec::new(),
        }
    }

    pub fn input(&mut self, path: &Path, bytes: Option<&[u8]>, status: &str) {
        self.inputs.push(Input {
            path: path.to_string_lossy().into_owned(),
            sha256: bytes.map(hash),
            status: status.into(),
            modified_at: fs::metadata(path)
                .and_then(|m| m.modified())
                .ok()
                .map(|t| chrono::DateTime::<Utc>::from(t).to_rfc3339()),
        });
    }

    pub fn write(&self, path: &Path) -> Result<()> {
        if let Some(parent) = path.parent().filter(|p| !p.as_os_str().is_empty()) {
            fs::create_dir_all(parent)?;
        }
        fs::write(path, serde_json::to_vec_pretty(self)?)?;
        Ok(())
    }
}

pub(crate) fn diff(before: &Path, after: &Path, output: &Path) -> Result<()> {
    let old: Report = serde_json::from_slice(&fs::read(before)?)?;
    let new: Report = serde_json::from_slice(&fs::read(after)?)?;
    let comparable = old.schema == 1
        && new.schema == 1
        && old.scope == new.scope
        && old.tools == new.tools
        && !old.tools.is_empty()
        && !old.tools.values().any(|v| v == "unknown")
        && old.configuration == new.configuration
        && old.status == "complete"
        && new.status == "complete";
    let counts = |report: &Report| {
        let mut counts = BTreeMap::<String, usize>::new();
        for finding in &report.findings {
            *counts.entry(finding.fingerprint.clone()).or_default() += 1;
        }
        counts
    };
    let mut old_counts = counts(&old);
    let changes: Vec<_> = new
        .findings
        .iter()
        .map(|finding| {
            let count = old_counts.entry(finding.fingerprint.clone()).or_default();
            let status = if !comparable {
                "unverified"
            } else if *count > 0 {
                *count -= 1;
                "existing"
            } else {
                "new-in-report"
            };
            serde_json::json!({"status": status, "finding": finding})
        })
        .collect();
    let absent: Vec<_> = old_counts
        .into_iter()
        .filter(|(_, count)| *count > 0)
        .map(|(id, count)| serde_json::json!({"fingerprint": id, "count": count}))
        .collect();
    let value = serde_json::json!({"schema":1, "comparable": comparable, "before":before, "after":after, "findings":changes, "absent_from_report": if comparable { absent } else { Vec::new() }, "note":"Report differences are not proof of introduced or fixed defects. Workspace commit is captured at report generation, not at the original analyzer run."});
    if let Some(parent) = output.parent().filter(|p| !p.as_os_str().is_empty()) {
        fs::create_dir_all(parent)?;
    }
    fs::write(output, serde_json::to_vec_pretty(&value)?)?;
    if !comparable {
        return Err("reports have incomplete or different scope, tool versions or configuration; comparison is unverified".into());
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn differences_require_complete_comparable_runs_and_preserve_multiplicity() {
        let root = tempfile::tempdir().unwrap();
        let before = root.path().join("before.json");
        let after = root.path().join("after.json");
        let output = root.path().join("diff.json");
        let mut report = Report::new("test", root.path());
        report.tools.insert("test".into(), "1".into());
        let finding = Finding::new(
            "X",
            "Warning",
            "P2",
            "review",
            "unreviewed",
            "same",
            vec![Location {
                file: "X.kt".into(),
                line: Some(1),
                column: None,
            }],
        );
        report.findings.push(finding.clone());
        report.write(&before).unwrap();
        report.findings.push(finding);
        report.findings[0].locations[0].line = Some(9);
        report.write(&after).unwrap();
        diff(&before, &after, &output).unwrap();
        let value: serde_json::Value = serde_json::from_slice(&fs::read(&output).unwrap()).unwrap();
        assert_eq!(value["findings"][0]["status"], "existing");
        assert_eq!(value["findings"][1]["status"], "new-in-report");
        for status in ["incomplete", "failed"] {
            report.status = status.into();
            report.write(&after).unwrap();
            assert!(diff(&before, &after, &output).is_err());
            let value: serde_json::Value =
                serde_json::from_slice(&fs::read(&output).unwrap()).unwrap();
            assert_eq!(value["comparable"], false);
            assert_eq!(value["findings"][0]["status"], "unverified");
        }
        report.status = "complete".into();
        report.tools.insert("test".into(), "2".into());
        report.write(&after).unwrap();
        assert!(diff(&before, &after, &output).is_err());
    }
}
