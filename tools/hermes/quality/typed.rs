use crate::{
    report::{Finding, Report},
    Result,
};
use serde::Deserialize;
use std::{fs, path::Path, process::Command};

const GATED_RULES: &[&str] = &[
    "DoubleMutabilityForCollection",
    "HasPlatformType",
    "IgnoredReturnValue",
    "ImplicitDefaultLocale",
    "InjectDispatcher",
    "UnnecessaryNotNullOperator",
    "UnnecessarySafeCall",
    "UnreachableCode",
];

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Inputs {
    module: String,
    variant: String,
    input: Vec<String>,
    classpath: Vec<String>,
    jvm_target: String,
}

pub(crate) fn run(enforce: bool, gradle_args: &[&str]) -> Result<()> {
    let directory = Path::new("build/reports/hermes/detekt-typed");
    fs::create_dir_all(directory)?;
    let mut report = Report::new("detekt-typed", Path::new("."));
    let output = Path::new("build/reports/hermes/detekt-typed.json");
    report.status = "incomplete".into();
    report.write(output)?;
    let compile = Command::new("./gradlew")
        .args([
            "-I",
            "tools/hermes/quality/typed-detekt.init.gradle",
            ":app:hermesDetektDebug",
            ":app:hermesDetektRelease",
            ":shared:hermesDetektDebug",
            ":shared:hermesDetektRelease",
            ":maphost:hermesDetektDebug",
            ":maphost:hermesDetektRelease",
        ])
        .args(gradle_args)
        .arg("--no-configuration-cache")
        .status()?;
    if !compile.success() {
        report.status = "failed".into();
        report
            .errors
            .push("Gradle could not prepare typed Detekt inputs".into());
        report.write(output)?;
        return Err("Gradle could not prepare typed Detekt inputs".into());
    }
    report.configuration.insert(
        "rules".into(),
        crate::report::hash(&fs::read("tools/hermes/quality/detekt.yml")?),
    );
    report.configuration.insert(
        "gate-rules".into(),
        crate::report::hash(GATED_RULES.join("\n").as_bytes()),
    );
    let version = Command::new("detekt-cli").arg("--version").output()?;
    if !version.status.success() {
        return Err("detekt-cli --version failed".into());
    }
    report.tools.insert(
        "detekt".into(),
        String::from_utf8_lossy(&version.stdout).trim().into(),
    );
    for config in [
        "mise.toml",
        "gradle/libs.versions.toml",
        "app/build.gradle.kts",
        "app/gradle.lockfile",
        "shared/build.gradle",
        "samples/maphost/build.gradle.kts",
    ] {
        report
            .configuration
            .insert(config.into(), crate::report::hash(&fs::read(config)?));
    }
    let mut failures = Vec::new();
    let mut violations = 0;
    for module in ["app", "shared", "samples/maphost"] {
        for variant in ["debug", "release"] {
            let input = format!("{module}/build/hermes/detekt-{variant}.json");
            let result = (|| -> Result<()> {
                let bytes = fs::read(&input)?;
                let inputs: Inputs = serde_json::from_slice(&bytes)?;
                let expected_module = if module == "samples/maphost" {
                    ":maphost".to_owned()
                } else {
                    format!(":{module}")
                };
                if inputs.input.is_empty()
                    || inputs.classpath.is_empty()
                    || inputs.module != expected_module
                    || inputs.variant != variant
                {
                    return Err(format!("{input}: empty or inconsistent Gradle inputs").into());
                }
                report.input(Path::new(&input), Some(&bytes), "available");
                let name = format!("{}-{variant}", inputs.module.trim_start_matches(':'));
                let xml = directory.join(format!("{name}.xml"));
                if xml.exists() {
                    fs::remove_file(&xml)?;
                }
                let result = Command::new("detekt-cli")
                    .args([
                        "--build-upon-default-config",
                        "--config",
                        "tools/hermes/quality/detekt.yml",
                        "--input",
                        &std::env::join_paths(&inputs.input)?.to_string_lossy(),
                        "--analysis-mode",
                        "full",
                        "--fail-on-severity",
                        "Never",
                        "--classpath",
                        &std::env::join_paths(&inputs.classpath)?.to_string_lossy(),
                        "--jvm-target",
                        &inputs.jvm_target,
                        "--report",
                        &format!("checkstyle:{}", xml.display()),
                        "--report",
                        &format!(
                            "sarif:{}",
                            directory.join(format!("{name}.sarif")).display()
                        ),
                    ])
                    .output()?;
                fs::write(
                    directory.join(format!("{name}.log")),
                    [&result.stdout[..], &result.stderr[..]].concat(),
                )?;
                if !result.status.success() {
                    return Err(
                        format!("{name}: Detekt execution failed ({})", result.status).into(),
                    );
                }
                let content = fs::read_to_string(&xml)?;
                let document = roxmltree::Document::parse(&content)?;
                if !document.root_element().has_tag_name("checkstyle") {
                    return Err(format!("{}: expected a Checkstyle report", xml.display()).into());
                }
                for file in document
                    .root_element()
                    .children()
                    .filter(|n| n.has_tag_name("file"))
                {
                    for issue in file.children().filter(|n| n.has_tag_name("error")) {
                        let rule = issue
                            .attribute("source")
                            .ok_or("Detekt issue has no rule ID")?;
                        let gated = rule
                            .strip_prefix("detekt.")
                            .is_some_and(|id| GATED_RULES.contains(&id));
                        let location = crate::report::Location {
                            file: file
                                .attribute("name")
                                .ok_or("Detekt issue has no file name")?
                                .into(),
                            line: issue.attribute("line").map(str::parse).transpose()?,
                            column: issue.attribute("column").map(str::parse).transpose()?,
                        };
                        let message = issue.attribute("message").unwrap_or("");
                        if gated {
                            violations += 1;
                            if enforce {
                                eprintln!(
                                    "{}:{} [{name}] {rule}: {message}",
                                    location.file,
                                    location.line.unwrap_or(0)
                                );
                            }
                        }
                        let mut finding = Finding::new(
                            rule,
                            issue.attribute("severity").unwrap_or("unknown"),
                            "P2",
                            if gated {
                                "Type-aware rule enforced in Android CI."
                            } else {
                                "Review the type-aware finding and its impact."
                            },
                            if gated { "violation" } else { "unreviewed" },
                            message,
                            vec![location],
                        );
                        finding.variant = Some(name.clone());
                        finding.fingerprint = crate::report::hash(
                            format!("{name}:{}", finding.fingerprint).as_bytes(),
                        );
                        report.findings.push(finding);
                    }
                }
                Ok(())
            })();
            if let Err(error) = result {
                failures.push(format!("{module}/{variant}: {error}"));
            }
        }
    }
    report.status = if failures.is_empty() {
        "complete"
    } else {
        "failed"
    }
    .into();
    report.gate_status = if failures.is_empty() && violations == 0 {
        "passed"
    } else {
        "failed"
    }
    .into();
    report.errors.clone_from(&failures);
    report.write(output)?;
    println!(
        "typed Detekt: {} findings, {violations} gated violations, {} execution failures",
        report.findings.len(),
        failures.len()
    );
    if !failures.is_empty() {
        return Err(failures.join("\n").into());
    }
    if enforce && violations > 0 {
        return Err(format!("{violations} typed Detekt gate violations").into());
    }
    Ok(())
}
