mod baseline;
pub(super) mod typed;
use crate::{
    report::{Finding, Location, Report},
    Result,
};
pub(super) use baseline::lint_baselines;
use std::{
    collections::{BTreeMap, BTreeSet},
    fmt::Write,
    fs,
    io::ErrorKind,
    path::{Path, PathBuf},
};

struct LintSummary {
    generator: String,
    baseline: Vec<String>,
    counts: BTreeMap<(String, String), usize>,
    findings: Vec<Finding>,
}

fn summarize(xml: &str) -> Result<LintSummary> {
    let document = roxmltree::Document::parse(xml)?;
    let root = document.root_element();
    if root.tag_name().name() != "issues" {
        return Err("expected Android Lint XML with an issues root".into());
    }
    let mut baseline = Vec::new();
    let mut counts = BTreeMap::new();
    let mut findings = Vec::new();
    for issue in root.children().filter(|node| node.has_tag_name("issue")) {
        let id = issue.attribute("id").ok_or("Lint issue without id")?;
        let severity = issue.attribute("severity").unwrap_or("Hint");
        let message = issue.attribute("message").unwrap_or("");
        let locations = issue
            .children()
            .filter(|n| n.has_tag_name("location"))
            .map(|location| {
                let raw = location.attribute("file").unwrap_or("");
                let file = std::env::current_dir()
                    .ok()
                    .and_then(|root| {
                        Path::new(raw)
                            .strip_prefix(root)
                            .ok()
                            .map(|p| p.to_string_lossy().into_owned())
                    })
                    .unwrap_or_else(|| raw.to_owned());
                Ok(Location {
                    file,
                    line: location.attribute("line").map(str::parse).transpose()?,
                    column: location.attribute("column").map(str::parse).transpose()?,
                })
            })
            .collect::<Result<Vec<_>>>()?;
        findings.push(Finding::new(id, severity, if id == "LintBaseline" { "Info" } else { "P2" }, if id == "LintBaselineFixed" { "Unmatched baseline hint; not proof of a fixed issue." } else { "Analyzer evidence awaiting impact review; original severity does not establish defect priority." }, "unreviewed", message, locations));
        if matches!(id, "LintBaseline" | "LintBaselineFixed") {
            baseline.push(
                issue
                    .attribute("message")
                    .ok_or("baseline hint without message")?
                    .to_owned(),
            );
        } else {
            let severity = issue
                .attribute("severity")
                .ok_or("Lint issue without severity")?;
            *counts
                .entry((id.to_owned(), severity.to_owned()))
                .or_insert(0) += 1;
        }
    }
    Ok(LintSummary {
        generator: root.attribute("by").unwrap_or("unknown").to_owned(),
        baseline,
        counts,
        findings,
    })
}

pub(super) fn lint_report(debug: &Path, release: &Path, output: &Path) -> Result<()> {
    write_report(
        &[("Debug", debug.to_owned()), ("Release", release.to_owned())],
        output,
        false,
    )
}

pub(super) fn lint_reports(root: &Path) -> Result<()> {
    let mut failures = Vec::new();
    for (module, directory, release) in [
        ("app", "app", true),
        ("shared", "shared", true),
        ("maphost", "samples/maphost", false),
    ] {
        let directory = root.join(directory).join("build/reports");
        let mut variants = vec![("Debug", directory.join("lint-results-debug.xml"))];
        if release {
            variants.push(("Release", directory.join("lint-results-release.xml")));
        }
        let output = root.join(format!("build/reports/hermes/{module}-android-lint.md"));
        if let Err(error) = write_report(&variants, &output, true) {
            failures.push(format!("{module}: {error}"));
        }
    }
    if !failures.is_empty() {
        return Err(failures.join("\n").into());
    }
    Ok(())
}

fn write_report(variants: &[(&str, PathBuf)], output: &Path, allow_missing: bool) -> Result<()> {
    let mut summaries = Vec::new();
    let mut failures = Vec::new();
    let mut structured = Report::new(
        &format!(
            "android-lint:{}",
            output.file_stem().unwrap_or_default().to_string_lossy()
        ),
        Path::new("."),
    );
    structured.configuration.insert(
        "summary".into(),
        crate::report::hash(include_bytes!("mod.rs")),
    );
    for (variant, path) in variants {
        let result = fs::read_to_string(path);
        let summary = match result {
            Ok(xml) => match summarize(&xml) {
                Ok(summary) => {
                    structured.input(path, Some(xml.as_bytes()), "available");
                    structured
                        .tools
                        .insert((*variant).into(), summary.generator.clone());
                    for finding in &summary.findings {
                        let mut finding = finding.clone();
                        finding.variant = Some((*variant).into());
                        finding.fingerprint = crate::report::hash(
                            format!("{variant}:{}", finding.fingerprint).as_bytes(),
                        );
                        structured.findings.push(finding);
                    }
                    Some(summary)
                }
                Err(error) => {
                    structured.input(path, Some(xml.as_bytes()), "invalid");
                    failures.push(format!("{}: {error}", path.display()));
                    None
                }
            },
            Err(error) => {
                structured.input(
                    path,
                    None,
                    if error.kind() == ErrorKind::NotFound {
                        "missing"
                    } else {
                        "unreadable"
                    },
                );
                if !allow_missing || error.kind() != ErrorKind::NotFound {
                    failures.push(format!("{}: {error}", path.display()));
                }
                None
            }
        };
        summaries.push((variant, path, summary));
    }
    structured.status = if !failures.is_empty() {
        "failed"
    } else if summaries.iter().any(|(_, _, s)| s.is_none()) {
        "incomplete"
    } else {
        "complete"
    }
    .into();
    structured.errors.clone_from(&failures);
    structured.write(&output.with_extension("json"))?;
    let mut report = String::from(
        "# Android Lint report\n\n\
         Unmatched baseline entries require code and analysis-scope review across analyzed variants; \
         they are not automatically fixed issues.\n\n\
         Unfiltered findings below are not a diff against a previous scan. \
         Lint severity is preserved and does not establish defect priority.\n",
    );
    writeln!(report, "\nStatus: **{}**. Generated: {}. Workspace commit: {} (dirty: {:?}).\n\nWorkspace metadata describes report generation, not the original Lint scan. Input hashes and modification times are recorded in the JSON companion.\n", structured.status, structured.generated_at, structured.workspace_commit.as_deref().unwrap_or("unknown"), structured.workspace_dirty)?;
    for failure in &failures {
        writeln!(report, "- Input failure: {failure}")?;
    }
    writeln!(
        report,
        "\n| Variant | Lint | Errors | Warnings | Other | XML |\n| --- | --- | ---: | ---: | ---: | --- |"
    )?;
    for (variant, path, summary) in &summaries {
        if let Some(summary) = summary {
            let mut totals = [0usize; 3];
            for ((_, severity), count) in &summary.counts {
                let index = match severity.as_str() {
                    "Fatal" | "Error" => 0,
                    "Warning" => 1,
                    _ => 2,
                };
                totals[index] += count;
            }
            writeln!(
                report,
                "| {variant} | {} | {} | {} | {} | `{}` |",
                summary.generator,
                totals[0],
                totals[1],
                totals[2],
                path.display()
            )?;
        } else {
            writeln!(
                report,
                "| {variant} | Missing report | — | — | — | `{}` |",
                path.display()
            )?;
        }
    }
    let generators: BTreeSet<_> = summaries
        .iter()
        .filter_map(|(_, _, summary)| summary.as_ref().map(|summary| &summary.generator))
        .collect();
    if generators.len() > 1 {
        writeln!(
            report,
            "\nLint versions differ; align the tools before interpreting variant differences."
        )?;
    }
    for (variant, _, summary) in &summaries {
        let Some(summary) = summary else {
            continue;
        };
        writeln!(report, "\n## {variant} baseline\n")?;
        if summary.baseline.is_empty() {
            writeln!(report, "No baseline hints in the lint report.")?;
        }
        for message in &summary.baseline {
            writeln!(report, "- {message}")?;
        }
    }
    let keys: BTreeSet<_> = summaries
        .iter()
        .filter_map(|(_, _, summary)| summary.as_ref())
        .flat_map(|summary| summary.counts.keys())
        .collect();
    writeln!(report, "\n## Unfiltered findings by rule and severity\n")?;
    if keys.is_empty() {
        if summaries.iter().all(|(_, _, summary)| summary.is_none()) {
            writeln!(report, "No reports available; results remain unverified.")?;
        } else {
            writeln!(report, "No unfiltered findings in the available reports.")?;
        }
    } else {
        write!(report, "| Rule | Severity |")?;
        for (variant, _, _) in &summaries {
            write!(report, " {variant} |")?;
        }
        write!(report, "\n| --- | --- |")?;
        for _ in &summaries {
            write!(report, " ---: |")?;
        }
        writeln!(report)?;
        for key in keys {
            let (id, severity) = key;
            write!(report, "| {id} | {severity} |")?;
            for (_, _, summary) in &summaries {
                match summary {
                    Some(summary) => {
                        write!(report, " {} |", summary.counts.get(key).unwrap_or(&0))?
                    }
                    None => write!(report, " — |")?,
                }
            }
            writeln!(report)?;
        }
    }
    if let Some(parent) = output.parent().filter(|path| !path.as_os_str().is_empty()) {
        fs::create_dir_all(parent)?;
    }
    fs::write(output, report)?;
    if !failures.is_empty() {
        return Err(failures.join("\n").into());
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn separates_baseline_hints_from_findings() {
        let summary = summarize(r#"<issues><issue id="LintBaselineFixed" message="1 entry unmatched"/><issue id="NewApi" severity="Error"/><issue id="NewApi" severity="Error"/><issue id="NewApi" severity="Warning"/></issues>"#).unwrap();
        assert_eq!(summary.baseline, ["1 entry unmatched"]);
        assert_eq!(
            summary.counts,
            BTreeMap::from([
                (("NewApi".to_owned(), "Error".to_owned()), 2),
                (("NewApi".to_owned(), "Warning".to_owned()), 1),
            ])
        );
        assert!(summarize("<incorrect/>").is_err());
        assert!(summarize(r#"<issues><issue id="NewApi"/></issues>"#).is_err());
        let empty = summarize("<issues/>").unwrap();
        assert!(empty.baseline.is_empty());
        assert!(empty.counts.is_empty());
    }

    #[test]
    fn report_preserves_variant_severity_and_absent_findings() {
        let temp = tempfile::tempdir().unwrap();
        let debug = temp.path().join("debug.xml");
        let release = temp.path().join("release.xml");
        let output = temp.path().join("reports/lint.md");
        fs::write(&debug, r#"<issues by="lint 9.3.0"><issue id="LintBaseline" message="2 errors filtered"/><issue id="NewApi" severity="Error"/><issue id="NewApi" severity="Error"/><issue id="UnusedResources" severity="Warning"/></issues>"#).unwrap();
        fs::write(&release, r#"<issues by="lint 9.3.0"><issue id="LintBaselineFixed" message="1 entry unmatched"/><issue id="NewApi" severity="Warning"/></issues>"#).unwrap();
        lint_report(&debug, &release, &output).unwrap();
        let report = fs::read_to_string(output).unwrap();
        assert!(report.contains("## Debug baseline\n\n- 2 errors filtered"));
        assert!(report.contains("## Release baseline\n\n- 1 entry unmatched"));
        assert!(report.contains("| NewApi | Error | 2 | 0 |"));
        assert!(report.contains("| NewApi | Warning | 0 | 1 |"));
        assert!(report.contains("| UnusedResources | Warning | 1 | 0 |"));
        assert!(!report.contains("| LintBaseline"));
        assert!(report.contains("| Debug | lint 9.3.0 | 2 | 1 | 0 |"));
        assert!(report.contains("| Release | lint 9.3.0 | 0 | 1 | 0 |"));
        assert!(report.contains(&debug.display().to_string()));
        assert!(report.contains(&release.display().to_string()));
        assert!(!report.contains("Lint versions differ"));
    }

    #[test]
    fn repository_reports_distinguish_missing_empty_and_unrequested_variants() {
        let temp = tempfile::tempdir().unwrap();
        let root = temp.path();
        for (path, xml) in [
            (
                "app/build/reports/lint-results-debug.xml",
                r#"<issues by="lint 9.3.0"><issue id="NewApi" severity="Error"/></issues>"#,
            ),
            (
                "shared/build/reports/lint-results-release.xml",
                r#"<issues by="lint 9.3.0"/>"#,
            ),
            (
                "samples/maphost/build/reports/lint-results-debug.xml",
                r#"<issues by="lint 9.3.0"><issue id="MissingApplicationIcon" severity="Warning"/></issues>"#,
            ),
        ] {
            let path = root.join(path);
            fs::create_dir_all(path.parent().unwrap()).unwrap();
            fs::write(path, xml).unwrap();
        }
        lint_reports(root).unwrap();
        let app =
            fs::read_to_string(root.join("build/reports/hermes/app-android-lint.md")).unwrap();
        assert!(app.contains("| Release | Missing report | — | — | — |"));
        assert!(app.contains("| NewApi | Error | 1 | — |"));
        assert!(!app.contains("## Release baseline"));
        let shared =
            fs::read_to_string(root.join("build/reports/hermes/shared-android-lint.md")).unwrap();
        assert!(shared.contains("| Debug | Missing report | — | — | — |"));
        assert!(shared.contains("| Release | lint 9.3.0 | 0 | 0 | 0 |"));
        assert!(shared.contains("No unfiltered findings in the available reports."));
        let maphost =
            fs::read_to_string(root.join("build/reports/hermes/maphost-android-lint.md")).unwrap();
        assert!(maphost.contains("| MissingApplicationIcon | Warning | 1 |"));
        assert!(!maphost.contains("Release"));
    }

    #[test]
    fn repository_reports_do_not_claim_success_without_inputs() {
        let temp = tempfile::tempdir().unwrap();
        lint_reports(temp.path()).unwrap();
        for module in ["app", "shared", "maphost"] {
            let report = fs::read_to_string(
                temp.path()
                    .join(format!("build/reports/hermes/{module}-android-lint.md")),
            )
            .unwrap();
            assert!(report.contains("Missing report"));
            assert!(report.contains("No reports available; results remain unverified."));
            assert!(!report.contains("| 0 |"));
        }
    }

    #[test]
    fn malformed_input_fails_with_its_path_without_hiding_other_modules() {
        let temp = tempfile::tempdir().unwrap();
        let input = temp.path().join("app/build/reports/lint-results-debug.xml");
        fs::create_dir_all(input.parent().unwrap()).unwrap();
        fs::write(&input, "<issues/>").unwrap();
        lint_reports(temp.path()).unwrap();
        let output = temp.path().join("build/reports/hermes/app-android-lint.md");
        let previous = fs::read_to_string(&output).unwrap();
        fs::write(&input, "<issues>").unwrap();
        let error = lint_reports(temp.path()).unwrap_err().to_string();
        assert!(error.contains("app:"));
        assert!(error.contains(&input.display().to_string()));
        let report = fs::read_to_string(&output).unwrap();
        assert_ne!(report, previous);
        assert!(report.contains("Status: **failed**"));
        let json: serde_json::Value =
            serde_json::from_slice(&fs::read(output.with_extension("json")).unwrap()).unwrap();
        assert_eq!(json["status"], "failed");
        assert_eq!(json["inputs"][0]["status"], "invalid");
        assert!(temp
            .path()
            .join("build/reports/hermes/shared-android-lint.md")
            .is_file());
        assert!(temp
            .path()
            .join("build/reports/hermes/maphost-android-lint.md")
            .is_file());
    }

    #[test]
    fn explicit_comparison_requires_both_inputs() {
        let temp = tempfile::tempdir().unwrap();
        let debug = temp.path().join("debug.xml");
        let release = temp.path().join("release.xml");
        fs::write(&debug, "<issues/>").unwrap();
        let output = temp.path().join("lint.md");
        let error = lint_report(&debug, &release, &output)
            .unwrap_err()
            .to_string();
        assert!(error.contains(&release.display().to_string()));
        assert!(fs::read_to_string(&output)
            .unwrap()
            .contains("Status: **failed**"));
    }

    #[test]
    fn report_counts_fatal_and_other_severities_and_flags_version_mismatch() {
        let temp = tempfile::tempdir().unwrap();
        let debug = temp.path().join("debug.xml");
        let release = temp.path().join("release.xml");
        fs::write(&debug, r#"<issues by="lint 9.3.0"><issue id="StopShip" severity="Fatal"/><issue id="Informational" severity="Information"/></issues>"#).unwrap();
        fs::write(&release, r#"<issues by="lint 9.4.0"/>"#).unwrap();
        let output = temp.path().join("lint.md");
        lint_report(&debug, &release, &output).unwrap();
        let report = fs::read_to_string(output).unwrap();
        assert!(report.contains("| Debug | lint 9.3.0 | 1 | 0 | 1 |"));
        assert!(report.contains("| Release | lint 9.4.0 | 0 | 0 | 0 |"));
        assert!(report.contains("| StopShip | Fatal | 1 | 0 |"));
        assert!(report.contains("| Informational | Information | 1 | 0 |"));
        assert!(report.contains("Lint versions differ"));
    }
}
