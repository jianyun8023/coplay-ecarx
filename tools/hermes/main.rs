mod architecture;
mod artifacts;
mod ci;
mod portability;
mod quality;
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
        ["lint-report", debug, release, output] => quality::lint_report(debug.as_ref(), release.as_ref(), output.as_ref()),
        _ => Err("usage: hermes source | licenses | architecture | portability | classify <event> <base> <head> | apk <debug|public> <abi> <path> | lint-report <debug.xml> <release.xml> <report.md>".into()),
    }
}

fn main() -> ExitCode {
    match run(&env::args().skip(1).collect::<Vec<_>>()) {
        Ok(()) => ExitCode::SUCCESS,
        Err(error) => {
            eprintln!("hermes: {error}");
            ExitCode::FAILURE
        }
    }
}
