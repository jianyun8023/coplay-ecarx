mod architecture;
mod artifacts;
mod ci;
mod diagnostics;
mod portability;
mod quality;
mod release;
mod report;
mod source;

use std::{env, process::ExitCode};

type Result<T> = std::result::Result<T, Box<dyn std::error::Error>>;

const USAGE: &str = "Usage: hermes <command>
  audit [task ...]                            Collect checks, statuses, timings and logs
  report-diff <before.json> <after.json> <out> Compare compatible report snapshots
  jni-contracts                              Compile and check Debug/Release JNI signatures
  jni-contract <classes.jar> [report.json]    Check compiled JVM/Rust JNI signatures
  jni-r8 [--existing | Gradle options...]    Check native callbacks in the optimized Release DEX
  detekt-typed                                Analyze Gradle-exported compiler inputs (report-only)
  detekt-typed-gate                           Reject selected type-aware Detekt findings
  lint-baselines                              Audit baselines against unfiltered variant XML
  release-preflight <tag> <directory>          Verify prepared release artifacts and hashes
  release-apk <abi> <apk>                      Verify signature, package identity and public assets
  source                                      Check tracked source for credentials and artifacts
  licenses                                    Check commercial scope and SPDX headers
  architecture                                Check Kotlin/Rust dependencies and architecture baseline
  portability                                 Check core syntax, platform APIs and Cargo dependencies
  classify <event> <base> <head>                Classify CI changes
  apk <debug|public> <abi> <path>               Verify APK ABI, credentials and license assets
  native-inputs <fingerprint|stamp|verify|stage> Check or stage Rust Android build inputs
  update-manifest <output>                     Generate release JSON from UPDATE_TAG, DEFAULT_ABI, ABIS, RELEASE_NOTES
  lint-reports                                Summarize app, shared and maphost Android Lint reports
  lint-report <debug.xml> <release.xml> <out>   Compare two Android Lint reports
  collect-logcat --help                        Show reconnecting logcat collector options
  test-watchdog --help                         Show Gradle watchdog options

Task entry points and independent pairing fixtures: tools/hermes/README.md";

fn run(args: &[String]) -> Result<()> {
    let args: Vec<_> = args.iter().map(String::as_str).collect();
    match args.as_slice() {
        ["--help" | "-h" | "help"] => {
            println!("{USAGE}");
            Ok(())
        }
        ["source"] => source::check(),
        ["audit", tasks @ ..] => ci::audit::run(tasks),
        ["licenses"] => source::check_licenses(),
        ["portability"] => portability::check(),
        ["jni-contracts", options @ ..] => portability::jni::check_variants(options),
        ["jni-r8", "--existing"] => portability::jni::check_r8(true, &[]),
        ["jni-r8", options @ ..] => portability::jni::check_r8(false, options),
        ["jni-contract", jar] => portability::jni::check(
            jar.as_ref(),
            "build/reports/hermes/jni-contract.json".as_ref(),
        ),
        ["jni-contract", jar, output] => portability::jni::check(jar.as_ref(), output.as_ref()),
        ["architecture"] => architecture::check(),
        ["classify", event, base, head] => ci::classify(event, base, head),
        ["apk", profile, abi, path] => artifacts::check_apk(profile, abi, path.as_ref()),
        ["native-inputs", command, args @ ..] => artifacts::native_inputs::run(command, args),
        ["update-manifest", output] => release::write_manifest(output.as_ref()),
        ["release-apk", abi, path] => {
            release::preflight::apk(abi, path.as_ref()).map(|tag| println!("{tag}"))
        }
        ["release-preflight", tag, directory] => {
            release::preflight::verify(tag, directory.as_ref())
        }
        ["lint-reports"] => quality::lint_reports(".".as_ref()),
        ["lint-baselines"] => quality::lint_baselines(".".as_ref()),
        ["detekt-typed", options @ ..] => quality::typed::run(false, options),
        ["detekt-typed-gate", options @ ..] => quality::typed::run(true, options),
        ["report-diff", before, after, output] => {
            report::diff(before.as_ref(), after.as_ref(), output.as_ref())
        }
        ["lint-report", debug, release, output] => {
            quality::lint_report(debug.as_ref(), release.as_ref(), output.as_ref())
        }
        _ => Err(USAGE.into()),
    }
}

fn main() -> ExitCode {
    let args: Vec<_> = env::args().skip(1).collect();
    let result = match args.first().map(String::as_str) {
        Some("test-watchdog") => diagnostics::watchdog(&args[1..]),
        Some("collect-logcat") => diagnostics::logcat(&args[1..]).map(|()| 0),
        _ => run(&args).map(|()| 0),
    };
    match result {
        Ok(code) => ExitCode::from(code),
        Err(error) => {
            eprintln!("hermes: {error}");
            ExitCode::FAILURE
        }
    }
}
