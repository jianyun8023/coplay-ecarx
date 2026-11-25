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

fn run(args: &[String]) -> Result<()> {
    let args: Vec<_> = args.iter().map(String::as_str).collect();
    match args.as_slice() {
        ["source"] => source::check(),
        ["licenses"] => source::check_licenses(),
        ["portability"] => portability::check(),
        ["architecture"] => architecture::check(),
        ["classify", event, base, head] => ci::classify(event, base, head),
        ["apk", profile, abi, path] => artifacts::check_apk(profile, abi, path.as_ref()),
        ["native-inputs", command, args @ ..] => artifacts::native_inputs::run(command, args),
        ["update-manifest", output] => release::write_manifest(output.as_ref()),
        ["lint-report", debug, release, output] => quality::lint_report(debug.as_ref(), release.as_ref(), output.as_ref()),
        _ => Err("usage: hermes source | licenses | architecture | portability | classify <event> <base> <head> | apk <debug|public> <abi> <path> | native-inputs <fingerprint|stamp|verify|stage> | update-manifest <output> | collect-logcat <options> | test-watchdog <gradle arguments> | lint-report <debug.xml> <release.xml> <report.md>".into()),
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
