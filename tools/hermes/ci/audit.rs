use crate::{report::Report, Result};
use serde::Serialize;
use std::{
    fs::{self, File},
    path::Path,
    process::{Command, Stdio},
    time::Instant,
};

const TASKS: &[&str] = &[
    "check:ci",
    "check:public",
    "check:licenses",
    "architecture",
    "portability",
    "detekt",
    "lint:rust",
    "check:android-deps",
    "quality:lint-report",
    "quality:detekt-typed",
    "check:detekt-typed",
    "quality:baseline-audit",
    "check:jni",
    "check:jni-r8",
    "test:pair-vectors",
];

#[derive(Serialize)]
struct Step<'a> {
    task: &'a str,
    status: &'static str,
    duration_ms: u128,
    exit_code: Option<i32>,
    log: Option<String>,
    error: Option<String>,
}

pub(crate) fn run(tasks: &[&str]) -> Result<()> {
    execute(tasks, "mise", Path::new("."))
}

fn execute(tasks: &[&str], mise: &str, root: &Path) -> Result<()> {
    let selected = if tasks.is_empty() { &TASKS[..7] } else { tasks };
    for task in selected {
        if !TASKS.contains(task) {
            return Err(format!(
                "unsupported audit task: {task}; choose from {}",
                TASKS.join(", ")
            )
            .into());
        }
    }
    let directory = root.join("build/reports/hermes/audit");
    fs::create_dir_all(&directory)?;
    let mut snapshot = Report::new("audit", root);
    snapshot.status = "running".into();
    let mut steps: Vec<_> = TASKS
        .iter()
        .map(|task| Step {
            task,
            status: if selected.contains(task) {
                "pending"
            } else {
                "skipped"
            },
            duration_ms: 0,
            exit_code: None,
            log: None,
            error: None,
        })
        .collect();
    let output = root.join("build/reports/hermes/audit.json");
    let write = |snapshot: &Report, steps: &[Step<'_>]| -> Result<()> {
        fs::write(
            &output,
            serde_json::to_vec_pretty(&serde_json::json!({"run":snapshot, "steps":steps}))?,
        )?;
        Ok(())
    };
    write(&snapshot, &steps)?;
    let mut failed = false;
    for index in 0..steps.len() {
        let step = &mut steps[index];
        if step.status != "pending" {
            continue;
        }
        let log = directory.join(format!("{}.log", step.task.replace(':', "-")));
        let file = File::create(&log)?;
        let started = Instant::now();
        println!("audit: {} → {}", step.task, log.display());
        let result = Command::new(mise)
            .args(["run", step.task])
            .current_dir(root)
            .stdin(Stdio::null())
            .stdout(file.try_clone()?)
            .stderr(file)
            .status();
        step.duration_ms = started.elapsed().as_millis();
        step.log = Some(log.to_string_lossy().into_owned());
        match result {
            Ok(status) => {
                step.exit_code = status.code();
                step.status = if status.success() { "passed" } else { "failed" };
            }
            Err(error) => {
                step.status = "unverified";
                step.error = Some(error.to_string());
            }
        }
        failed |= step.status != "passed";
        println!(
            "audit: {} {} ({} ms)",
            step.task, step.status, step.duration_ms
        );
        write(&snapshot, &steps)?;
    }
    snapshot.status = if failed { "failed" } else { "complete" }.into();
    snapshot.gate_status = if failed { "failed" } else { "passed" }.into();
    write(&snapshot, &steps)?;
    if failed {
        return Err(format!(
            "audit checks failed or could not run; see {}",
            output.display()
        )
        .into());
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::os::unix::fs::PermissionsExt;
    #[test]
    fn audit_continues_after_failure_and_records_skipped_tasks() {
        let root = tempfile::tempdir().unwrap();
        let mise = root.path().join("mise");
        fs::write(
            &mise,
            "#!/bin/sh\necho \"$2\"\n[ \"$2\" != check:public ]\n",
        )
        .unwrap();
        fs::set_permissions(&mise, fs::Permissions::from_mode(0o700)).unwrap();
        assert!(execute(
            &["check:public", "check:licenses"],
            mise.to_str().unwrap(),
            root.path()
        )
        .is_err());
        let report: serde_json::Value = serde_json::from_slice(
            &fs::read(root.path().join("build/reports/hermes/audit.json")).unwrap(),
        )
        .unwrap();
        assert_eq!(report["steps"][0]["status"], "skipped");
        assert_eq!(report["steps"][1]["status"], "failed");
        assert_eq!(report["steps"][2]["status"], "passed");
        assert_eq!(report["run"]["status"], "failed");
        assert!(execute(&["hermes:audit"], mise.to_str().unwrap(), root.path()).is_err());
    }
}
