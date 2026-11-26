mod kotlin;
#[cfg(test)]
mod path_tests;
mod rust;

use crate::Result;
use std::{
    collections::{BTreeMap, BTreeSet},
    fs,
    path::{Path, PathBuf},
};

const BASELINE: &str = "tools/hermes/architecture/layer-baseline.tsv";

#[derive(Clone, Debug, Eq, Ord, PartialEq, PartialOrd)]
struct Edge {
    file: String,
    rule: String,
    target: String,
}

type Findings = BTreeMap<Edge, usize>;

fn files(directory: &Path, extension: &str, found: &mut Vec<PathBuf>) -> Result<()> {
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

fn baseline(source: &str) -> Result<BTreeSet<Edge>> {
    let mut entries = BTreeSet::new();
    for (index, line) in source.lines().enumerate() {
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        let fields: Vec<_> = line.split('\t').collect();
        let [rule, file, target] = fields.as_slice() else {
            return Err(format!(
                "{BASELINE}:{}: expected rule, file and dependency",
                index + 1
            )
            .into());
        };
        if !matches!(
            *rule,
            "dp-app-ui-token-layer"
                | "dp-app-overlay-home"
                | "dp-app-home-composition"
                | "dp-shared-network-orchestration"
                | "dp-rust-protocol-media"
        ) || file.is_empty()
            || target.is_empty()
            || !entries.insert(Edge {
                file: (*file).into(),
                rule: (*rule).into(),
                target: (*target).into(),
            })
        {
            return Err(format!("{BASELINE}:{}: invalid or duplicate entry", index + 1).into());
        }
    }
    Ok(entries)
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
        "dp-shared-network-orchestration" => "Keep Android network actions in network and pass facts or use a narrow contract with the orchestrator.",
        "dp-rust-protocol-media" => "Pass typed media capabilities into protocol code from its caller.",
        _ => unreachable!("unknown architecture rule {rule}"),
    }
}

pub(super) fn check() -> Result<()> {
    let mut report = crate::report::Report::new("architecture", Path::new("."));
    report.status = "incomplete".into();
    report.write(Path::new("build/reports/hermes/architecture.json"))?;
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
    let baseline_source = fs::read_to_string(BASELINE)?;
    report.configuration.insert(
        "baseline".into(),
        crate::report::hash(baseline_source.as_bytes()),
    );
    let mut known = baseline(&baseline_source)?;
    let mut violations = 0;
    let mut known_count = 0;
    for (edge, line) in findings {
        let Edge { file, rule, target } = &edge;
        let incomplete = rule == "dp-kotlin-parse-incomplete";
        let status = if incomplete {
            report.status = "incomplete".into();
            violations += 1;
            "analysis incomplete"
        } else if known.remove(&edge) {
            known_count += 1;
            "existing dependency"
        } else {
            violations += 1;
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
    for Edge { file, rule, target } in known {
        violations += 1;
        eprintln!("{BASELINE}: remove stale entry [{rule}] {file} → {target}");
        report.findings.push(crate::report::Finding::new(
            &rule,
            "Error",
            "P2",
            "Baseline drift; review the exact dependency before removing the entry.",
            "stale",
            &target,
            vec![crate::report::Location {
                file,
                line: None,
                column: None,
            }],
        ));
    }
    println!(
        "architecture: {kotlin_count} Kotlin files, {rust_count} Rust protocol files, {known_count} existing dependencies"
    );
    report.gate_status = if violations > 0 { "failed" } else { "passed" }.into();
    report.write(Path::new("build/reports/hermes/architecture.json"))?;
    if violations > 0 {
        return Err(format!("{violations} architecture violations").into());
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn baseline_requires_the_exact_file_rule_and_target() {
        let old = "dp-app-overlay-home\tapp/QuickControl.kt\trun.jianyun.coplay.ui.home.wrap";
        let mut entries = baseline(old).unwrap();
        let mut findings = Findings::new();
        record(
            &mut findings,
            Path::new("app/Other.kt"),
            "dp-app-overlay-home",
            "run.jianyun.coplay.ui.home.wrap",
            1,
        );
        record(
            &mut findings,
            Path::new("app/QuickControl.kt"),
            "dp-app-overlay-home",
            "run.jianyun.coplay.ui.home.newApi",
            2,
        );
        assert!(findings.keys().all(|edge| !entries.remove(edge)));
        assert_eq!(entries.len(), 1);
        assert!(baseline(&format!("{old}\n{old}")).is_err());
        assert!(baseline("dp-kotlin-package-path\tapp/Other.kt\tanything").is_err());
    }
}
