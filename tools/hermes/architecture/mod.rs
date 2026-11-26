mod kotlin;
#[cfg(test)]
mod path_tests;
mod rust;

use crate::Result;
use std::{
    collections::BTreeMap,
    fs,
    path::{Path, PathBuf},
};

#[derive(Clone, Debug, Eq, Ord, PartialEq, PartialOrd)]
struct Edge {
    file: String,
    rule: String,
    target: String,
}

type Findings = BTreeMap<Edge, usize>;

pub(crate) fn files(directory: &Path, extension: &str, found: &mut Vec<PathBuf>) -> Result<()> {
    for entry in fs::read_dir(directory)? {
        let entry = entry?;
        let kind = entry.file_type()?;
        if kind.is_dir() {
            files(&entry.path(), extension, found)?;
        } else if kind.is_file() && entry.path().extension().is_some_and(|ext| ext == extension) {
            found.push(entry.path());
        }
    }
    Ok(())
}

fn record(findings: &mut Findings, file: &Path, rule: &str, target: &str, line: usize) {
    let edge = Edge {
        file: file.to_string_lossy().into_owned(),
        rule: rule.into(),
        target: target.into(),
    };
    findings
        .entry(edge)
        .and_modify(|previous| *previous = (*previous).min(line))
        .or_insert(line);
}

fn repair(rule: &str) -> &str {
    match rule {
        "dp-kotlin-parse-incomplete" => "Review parser coverage and compile the file; dependency results are incomplete.",
        "dp-kotlin-package-path" => "Align the package declaration with the production source directory.",
        "dp-app-adapter-boundary" => "Select concrete adapters in app composition and pass a port to the caller.",
        "dp-app-port-adapter-boundary" => "Connect ports and adapters to screens and navigation in app composition.",
        "dp-app-shared-ui-boundary" => "Pass screen state and navigation actions into reusable UI.",
        "dp-app-ui-token-layer" => "Keep style values and density conversions in tokens so components can consume them.",
        "dp-app-overlay-home" => "Use shared UI or pass a host action into the overlay.",
        "dp-app-home-composition" => "Pass the required values, callbacks or ports from the host into Home.",
        "dp-app-settings-composition" => "Pass the required values, callbacks or ports from the host into Settings.",
        "dp-app-update-host" => "Pass an Android context or update callback from the host to the update coordinator.",
        "dp-shared-network-orchestration" => "Keep Android network actions in network and pass facts or use a narrow contract with the orchestrator.",
        "dp-shared-platform-orchestration" => "Pass platform facts or a narrow interface from orchestration to the adapter.",
        "dp-kotlin-shared-internal-fixture" => "Keep testCoreInternal in :shared tests. Use the shared testCore fixture for code that runs in :app.",
        "dp-rust-protocol-media" => "Pass typed media capabilities into protocol code from its caller.",
        "dp-rust-protocol-session" => "Pass protocol inputs from the session owner instead of reading session internals.",
        "dp-rust-transport-upper-layer" => "Keep transport independent and return frames or facts through portable values.",
        "dp-jni-helper-abort" => "Return the adapter's error result or a JVM exception instead of explicitly aborting the process.",
        _ => unreachable!("unknown architecture rule {rule}"),
    }
}

pub(super) fn check() -> Result<()> {
    let report_path = Path::new("build/reports/hermes/architecture.json");
    let mut report = crate::report::Report::new("architecture", Path::new("."));
    report.status = "incomplete".into();
    report.write(report_path)?;
    report.tools.insert(
        "hermes".into(),
        crate::report::hash(include_bytes!("../Cargo.lock")),
    );
    report.configuration.insert(
        "scanner".into(),
        crate::report::hash(
            concat!(
                include_str!("mod.rs"),
                include_str!("kotlin.rs"),
                include_str!("rust.rs")
            )
            .as_bytes(),
        ),
    );
    let mut findings = Findings::new();
    let kotlin_count = kotlin::scan(&mut findings)?;
    let rust_count = rust::scan(&mut findings)?;
    report.status = "complete".into();
    let violations = findings.len();
    for (edge, line) in findings {
        let Edge { file, rule, target } = &edge;
        let incomplete = rule == "dp-kotlin-parse-incomplete";
        let status = if incomplete {
            report.status = "incomplete".into();
            "analysis incomplete"
        } else {
            "error"
        };
        eprintln!(
            "{file}:{line}: [{rule}] {status}: {target}. {}",
            repair(rule)
        );
        report.findings.push(crate::report::Finding::new(
            rule,
            if incomplete { "Warning" } else { "Error" },
            if status == "error" { "P1" } else { "P2" },
            repair(rule),
            status,
            target,
            vec![crate::report::Location {
                file: file.clone(),
                line: Some(line),
                column: None,
            }],
        ));
    }
    println!(
        "architecture: {kotlin_count} Kotlin files, {rust_count} Rust protocol/transport files, {violations} violations"
    );
    report.gate_status = if violations > 0 { "failed" } else { "passed" }.into();
    report.write(report_path)?;
    if violations > 0 {
        return Err(format!("{violations} architecture violations").into());
    }
    Ok(())
}
