mod architecture;
mod artifacts;
mod ci;
mod diagnostics;
mod portability;
mod quality;
mod release;
mod source;

use std::{env, process::ExitCode};

type Result<T> = std::result::Result<T, Box<dyn std::error::Error>>;

const USAGE: &str = "Usage: hermes <command>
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
        ["licenses"] => source::check_licenses(),
        ["portability"] => portability::check(),
        ["architecture"] => architecture::check(),
        ["classify", event, base, head] => ci::classify(event, base, head),
        ["apk", profile, abi, path] => artifacts::check_apk(profile, abi, path.as_ref()),
        ["native-inputs", command, args @ ..] => artifacts::native_inputs::run(command, args),
        ["update-manifest", output] => release::write_manifest(output.as_ref()),
        ["lint-reports"] => quality::lint_reports(".".as_ref()),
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
