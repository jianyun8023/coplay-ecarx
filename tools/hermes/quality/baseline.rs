use crate::{
    report::{Finding, Location, Report},
    Result,
};
use std::{collections::BTreeMap, fs, path::Path};

type Key = (String, String, Vec<String>);
type Entries = Vec<(Key, Vec<Location>)>;

fn entries(xml: &str, module: &Path) -> Result<(String, Entries)> {
    let document = roxmltree::Document::parse(xml)?;
    let root = document.root_element();
    if !root.has_tag_name("issues") {
        return Err("expected issues root".into());
    }
    let mut entries = Vec::new();
    for issue in root.children().filter(|n| n.has_tag_name("issue")) {
        let id = issue.attribute("id").ok_or("missing issue id")?;
        if matches!(id, "LintBaseline" | "LintBaselineFixed") {
            return Err("baseline-filtered XML cannot establish per-entry coverage; run quality:baseline-audit".into());
        }
        let message = issue.attribute("message").ok_or("missing issue message")?;
        let mut locations = Vec::new();
        for location in issue.children().filter(|n| n.has_tag_name("location")) {
            let path = Path::new(location.attribute("file").ok_or("missing location file")?);
            let path = path.strip_prefix(module).unwrap_or(path);
            locations.push(Location {
                file: path.to_string_lossy().replace('\\', "/"),
                line: location.attribute("line").map(str::parse).transpose()?,
                column: location.attribute("column").map(str::parse).transpose()?,
            });
        }
        let key = (
            id.into(),
            message.into(),
            locations.iter().map(|l| l.file.clone()).collect(),
        );
        entries.push((key, locations));
    }
    Ok((root.attribute("by").unwrap_or("unknown").into(), entries))
}

pub(crate) fn lint_baselines(root: &Path) -> Result<()> {
    let root = fs::canonicalize(root)?;
    let mut failures = Vec::new();
    for module in ["app", "shared"] {
        let previous_failures = failures.len();
        let directory = root.join(module);
        let mut report = Report::new(&format!("lint-baseline:{module}"), &root);
        let baseline = directory.join("lint-baseline.xml");
        let result = (|| -> Result<()> {
            let xml = fs::read_to_string(&baseline)?;
            report.input(&baseline, Some(xml.as_bytes()), "available");
            report
                .configuration
                .insert("baseline".into(), crate::report::hash(xml.as_bytes()));
            let (_, baseline_entries) = entries(&xml, &directory)?;
            for variant in ["debug", "release"] {
                let input = directory.join(format!("build/reports/lint-full-{variant}.xml"));
                let full = fs::read_to_string(&input);
                let parsed = full
                    .as_ref()
                    .map_err(|e| e.to_string())
                    .and_then(|xml| entries(xml, &directory).map_err(|e| e.to_string()));
                report.input(
                    &input,
                    full.as_ref().ok().map(|s| s.as_bytes()),
                    if parsed.is_ok() {
                        "available"
                    } else {
                        "unverified"
                    },
                );
                let mut counts = BTreeMap::<&Key, usize>::new();
                if let Ok((version, findings)) = &parsed {
                    report.tools.insert(variant.into(), version.clone());
                    for (key, _) in findings {
                        *counts.entry(key).or_default() += 1;
                    }
                } else {
                    report.status = "incomplete".into();
                    failures.push(format!(
                        "{}: {}",
                        input.display(),
                        parsed.as_ref().unwrap_err()
                    ));
                }
                for (key, locations) in &baseline_entries {
                    let observed = counts.get_mut(key).is_some_and(|count| {
                        if *count == 0 {
                            false
                        } else {
                            *count -= 1;
                            true
                        }
                    });
                    let status = if parsed.is_err() {
                        "unverified"
                    } else if observed {
                        "observed-exact"
                    } else {
                        "not-observed-exact"
                    };
                    let mut finding = Finding::new(&key.0, "Baseline", "P2", "Exact rule/message/path comparison against unfiltered variant scan; Lint may also use fuzzy matching. Absence is a review candidate, not proof of repair.", status, &key.1, locations.clone());
                    finding.variant = Some(variant.into());
                    finding.fingerprint = crate::report::hash(
                        format!("{variant}:{}", finding.fingerprint).as_bytes(),
                    );
                    report.findings.push(finding);
                }
            }
            Ok(())
        })();
        if let Err(error) = result {
            report.status = "failed".into();
            failures.push(format!("{}: {error}", baseline.display()));
        }
        report.errors = failures[previous_failures..].to_vec();
        report.write(&root.join(format!("build/reports/hermes/{module}-lint-baseline.json")))?;
    }
    if !failures.is_empty() {
        return Err(failures.join("\n").into());
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn matches_paths_without_treating_line_moves_as_repairs_and_rejects_filtered_scans() {
        let baseline = r#"<issues><issue id="X" message="same"><location file="src/X.kt" line="1"/></issue></issues>"#;
        let full = r#"<issues><issue id="X" message="same"><location file="/repo/app/src/X.kt" line="8"/></issue></issues>"#;
        let module = Path::new("/repo/app");
        assert_eq!(
            entries(baseline, module).unwrap().1[0].0,
            entries(full, module).unwrap().1[0].0
        );
        assert!(entries(
            r#"<issues><issue id="LintBaseline" message="filtered"/></issues>"#,
            module
        )
        .is_err());
    }
}
