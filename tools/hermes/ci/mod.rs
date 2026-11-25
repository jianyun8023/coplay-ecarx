use crate::Result;
use std::process::Command;

fn needs_build(path: &str) -> bool {
    if matches!(
        path,
        "LICENSE" | "NOTICE.md" | "docs/THIRD_PARTY_NOTICES.md"
    ) || path.starts_with("docs/licenses/")
        || ["app/", "shared/", "samples/", "native/"]
            .iter()
            .any(|prefix| path.starts_with(prefix))
    {
        return true;
    }

    !path.ends_with(".md")
        && !["docs/", "reports/", "artifacts/", "analysis/"]
            .iter()
            .any(|prefix| path.starts_with(prefix))
}

pub(super) fn classify(event: &str, base: &str, head: &str) -> Result<()> {
    if event == "workflow_dispatch" {
        println!("true");
        return Ok(());
    }
    for commit in [base, head] {
        if commit.len() != 40 || !commit.bytes().all(|byte| byte.is_ascii_hexdigit()) {
            return Err(format!("invalid Git commit for change classification: {commit}").into());
        }
    }
    if base == "0000000000000000000000000000000000000000" {
        println!("true");
        return Ok(());
    }
    let range = match event {
        "pull_request" => format!("{base}...{head}"),
        "push" => format!("{base}..{head}"),
        _ => return Err(format!("unsupported GitHub event: {event}").into()),
    };
    let output = Command::new("git")
        .args(["diff", "--name-only", "--no-renames", "-z", &range, "--"])
        .output()?;
    if !output.status.success() {
        eprintln!(
            "cannot classify {range}: {}",
            String::from_utf8_lossy(&output.stderr)
        );
        println!("true");
        return Ok(());
    }
    let paths = String::from_utf8(output.stdout)?;
    println!("{}", paths.split_terminator('\0').any(needs_build));
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn classifies_docs_code_mixed_and_packaged_metadata() {
        for (paths, expected) in [
            (
                &["README.md", "docs/TESTING.md", "reports/results.xml"][..],
                false,
            ),
            (&["native/core/src/lib.rs"][..], true),
            (&["docs/TESTING.md", "app/build.gradle.kts"][..], true),
            (&["docs/licenses/SOURCE.txt"][..], true),
            (&["NOTICE.md"][..], true),
            (&["shared/src/main/jniLibs/NOTICE.md"][..], true),
            (&["app/src/test/resources/update/release-v143.md"][..], true),
            (&["app/src/main/assets/help.md"][..], true),
            (&["tools/hermes/README.md"][..], false),
            (&[".github/workflows/android.yml"][..], true),
        ] {
            assert_eq!(
                paths.iter().copied().any(needs_build),
                expected,
                "{paths:?}"
            );
        }
    }
}
pub(super) mod audit;
