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

const BASELINE: &str = "tools/hermes/architecture/layer-baseline.tsv";
const VPN_ATTACHMENT_EDGE: [&str; 3] = [
    "dp-shared-network-orchestration",
    "shared/src/main/kotlin/run/jianyun/coplay/network/CarPlayVpnService.kt",
    "run.jianyun.coplay.orchestration.VpnAttachmentCore",
];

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

fn baseline(source: &str) -> Result<Option<Edge>> {
    let mut entry = None;
    for (index, line) in source.lines().enumerate() {
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        if !line.split('\t').eq(VPN_ATTACHMENT_EDGE) {
            return Err(format!(
                "{BASELINE}:{}: only the existing CarPlayVpnService → VpnAttachmentCore dependency can be listed",
                index + 1
            )
            .into());
        }
        if entry.is_some() {
            return Err(format!("{BASELINE}:{}: duplicate baseline entry", index + 1).into());
        }
        let [rule, file, target] = VPN_ATTACHMENT_EDGE;
        entry = Some(Edge {
            file: file.into(),
            rule: rule.into(),
            target: target.into(),
        });
    }
    Ok(entry)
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
    let baseline_result = fs::read_to_string(BASELINE)
        .map_err(|error| format!("{BASELINE}: {error}").into())
        .and_then(|source| {
            report
                .configuration
                .insert("baseline".into(), crate::report::hash(source.as_bytes()));
            baseline(&source)
        });
    let mut known = match baseline_result {
        Ok(known) => known,
        Err(error) => {
            report.gate_status = "failed".into();
            report.errors.push(error.to_string());
            report.write(report_path)?;
            return Err(error);
        }
    };
    let mut findings = Findings::new();
    let kotlin_count = kotlin::scan(&mut findings)?;
    let rust_count = rust::scan(&mut findings)?;
    report.status = "complete".into();
    let mut violations = 0;
    let mut known_count = 0;
    for (edge, line) in findings {
        let Edge { file, rule, target } = &edge;
        let incomplete = rule == "dp-kotlin-parse-incomplete";
        let status = if incomplete {
            report.status = "incomplete".into();
            violations += 1;
            "analysis incomplete"
        } else if known.as_ref() == Some(&edge) {
            known = None;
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
    if let Some(Edge { file, rule, target }) = known {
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
    report.write(report_path)?;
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
        let [rule, file, target] = VPN_ATTACHMENT_EDGE;
        let vpn = VPN_ATTACHMENT_EDGE.join("\t");
        assert_eq!(baseline("# No remaining dependencies\n\n").unwrap(), None);
        assert_eq!(
            baseline(&format!("# Existing dependency\n\n{vpn}\n")).unwrap(),
            Some(Edge {
                file: file.into(),
                rule: rule.into(),
                target: target.into(),
            })
        );
        assert!(baseline(&format!("{vpn}\n{vpn}")).is_err());
        assert!(baseline(&format!("{rule}\tshared/OtherVpnService.kt\t{target}")).is_err());
        assert!(baseline(&format!(
            "{rule}\t{file}\trun.jianyun.coplay.orchestration.CarPlayController"
        ))
        .is_err());
        assert!(baseline(&format!("{vpn}\textra field")).is_err());
        for other_rule in [
            "dp-app-ui-token-layer",
            "dp-app-overlay-home",
            "dp-app-home-composition",
            "dp-rust-protocol-media",
            "dp-kotlin-package-path",
        ] {
            assert!(
                baseline(&format!("{other_rule}\t{file}\t{target}")).is_err(),
                "{other_rule}"
            );
        }
    }
}
