use crate::Result;
use std::{collections::BTreeMap, fmt::Write, fs, path::Path};

fn summarize(xml: &str) -> Result<(Vec<String>, BTreeMap<String, usize>)> {
    let document = roxmltree::Document::parse(xml)?;
    let root = document.root_element();
    if root.tag_name().name() != "issues" {
        return Err("expected Android Lint XML with an issues root".into());
    }
    let mut baseline = Vec::new();
    let mut counts = BTreeMap::new();
    for issue in root.children().filter(|node| node.has_tag_name("issue")) {
        let id = issue.attribute("id").ok_or("Lint issue without id")?;
        if matches!(id, "LintBaseline" | "LintBaselineFixed") {
            baseline.push(
                issue
                    .attribute("message")
                    .ok_or("baseline hint without message")?
                    .to_owned(),
            );
        } else {
            *counts.entry(id.to_owned()).or_insert(0) += 1;
        }
    }
    Ok((baseline, counts))
}

pub(super) fn lint_report(debug: &Path, release: &Path, output: &Path) -> Result<()> {
    let (debug_baseline, debug_counts) = summarize(&fs::read_to_string(debug)?)?;
    let (release_baseline, release_counts) = summarize(&fs::read_to_string(release)?)?;
    let mut report = String::from("# Android Lint variant comparison\n");
    for (variant, messages) in [("Debug", debug_baseline), ("Release", release_baseline)] {
        writeln!(report, "\n## {variant} baseline\n")?;
        if messages.is_empty() {
            writeln!(report, "No baseline hints in the lint report.")?;
        }
        for message in messages {
            writeln!(report, "- {message}")?;
        }
    }
    writeln!(
        report,
        "\n## Remaining findings by rule\n\n| Rule | Debug | Release |\n| --- | ---: | ---: |"
    )?;
    let mut ids: Vec<_> = debug_counts.keys().chain(release_counts.keys()).collect();
    ids.sort_unstable();
    ids.dedup();
    for id in ids {
        writeln!(
            report,
            "| {id} | {} | {} |",
            debug_counts.get(id).unwrap_or(&0),
            release_counts.get(id).unwrap_or(&0)
        )?;
    }
    if let Some(parent) = output.parent().filter(|path| !path.as_os_str().is_empty()) {
        fs::create_dir_all(parent)?;
    }
    fs::write(output, report)?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn separates_baseline_hints_from_findings() {
        let (baseline, counts) = summarize(r#"<issues><issue id="LintBaselineFixed" message="1 entry unmatched"/><issue id="NewApi"/><issue id="NewApi"/></issues>"#).unwrap();
        assert_eq!(baseline, ["1 entry unmatched"]);
        assert_eq!(counts, BTreeMap::from([("NewApi".to_owned(), 2)]));
        assert!(summarize("<incorrect/>").is_err());
    }
}
