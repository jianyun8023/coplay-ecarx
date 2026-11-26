use crate::Result;
use proc_macro2::{Ident, Span};
use std::{fs, path::Path};
use syn::visit::{self, Visit};
use syn::{ItemExternCrate, ItemUse, UseTree};

#[derive(Default)]
struct PlatformReferences {
    findings: Vec<(Span, &'static str)>,
}

impl PlatformReferences {
    fn check_path(&mut self, segments: &[&Ident], import: bool) {
        let rule = match segments {
            [root, ..] if *root == "libc" && (import || segments.len() > 1) => "core-libc",
            [root, module, ..] if *root == "std" && *module == "os" => "core-os-api",
            [root, sync, condvar, ..]
                if *root == "std" && *sync == "sync" && *condvar == "Condvar" =>
            {
                "core-os-wait"
            }
            [root, rand, system_random, ..]
                if *root == "ring" && *rand == "rand" && *system_random == "SystemRandom" =>
            {
                "core-os-entropy"
            }
            [root, ..] if *root == "getrandom" && (import || segments.len() > 1) => {
                "core-os-entropy"
            }
            [root, env, constants, os]
                if *root == "std" && *env == "env" && *constants == "consts" && *os == "OS" =>
            {
                "core-os-api"
            }
            _ => return,
        };
        self.findings.push((segments[0].span(), rule));
    }

    fn check_import<'a>(&mut self, tree: &'a UseTree, prefix: &mut Vec<&'a Ident>) {
        match tree {
            UseTree::Path(path) => {
                prefix.push(&path.ident);
                self.check_import(&path.tree, prefix);
                prefix.pop();
            }
            UseTree::Group(group) => {
                for item in &group.items {
                    self.check_import(item, prefix);
                }
            }
            UseTree::Glob(_) => self.check_path(prefix, true),
            UseTree::Name(name) => {
                prefix.push(&name.ident);
                self.check_path(prefix, true);
                prefix.pop();
            }
            UseTree::Rename(rename) => {
                prefix.push(&rename.ident);
                self.check_path(prefix, true);
                prefix.pop();
            }
        }
    }
}

impl<'ast> Visit<'ast> for PlatformReferences {
    fn visit_path(&mut self, path: &'ast syn::Path) {
        let segments: Vec<_> = path.segments.iter().map(|segment| &segment.ident).collect();
        self.check_path(&segments, false);
        visit::visit_path(self, path);
    }

    fn visit_item_use(&mut self, item: &'ast ItemUse) {
        self.check_import(&item.tree, &mut Vec::new());
        visit::visit_item_use(self, item);
    }

    fn visit_item_extern_crate(&mut self, item: &'ast ItemExternCrate) {
        self.check_path(&[&item.ident], true);
        visit::visit_item_extern_crate(self, item);
    }
}

pub(super) fn scan(path: &Path) -> Result<bool> {
    let source = fs::read_to_string(path)?;
    let mut references = PlatformReferences::default();
    match syn::parse_file(&source) {
        Ok(file) => references.visit_file(&file),
        Err(error) => {
            let start = error.span().start();
            eprintln!(
                "{}:{}:{}: [core-parse-error] {error}",
                path.display(),
                start.line,
                start.column + 1,
            );
            return Ok(true);
        }
    }
    for (span, rule) in &references.findings {
        let start = span.start();
        eprintln!(
            "{}:{}:{}: [{rule}] Move platform APIs to the platform adapter and pass portable values to the core.",
            path.display(),
            start.line,
            start.column + 1,
        );
    }
    Ok(!references.findings.is_empty())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reports_platform_paths_and_all_import_forms() {
        for (source, rule) in [
            ("fn f() { ::libc::pause(); }", "core-libc"),
            ("fn f(_: libc::c_int) {}", "core-libc"),
            ("use libc;", "core-libc"),
            ("use libc::{c_int, close as close_fd};", "core-libc"),
            ("extern crate libc as os;", "core-libc"),
            (
                "use std::{os::{unix, windows}, env::consts::ARCH};",
                "core-os-api",
            ),
            ("use std::os::unix::fs::*;", "core-os-api"),
            ("use std::env::consts::OS as SYSTEM;", "core-os-api"),
            ("const S: &str = ::std::env::consts::OS;", "core-os-api"),
            ("use std::sync::{Condvar as Signal, Mutex};", "core-os-wait"),
            ("fn f() { std::sync::Condvar::new(); }", "core-os-wait"),
            (
                "use ring::{rand::{SystemRandom as Entropy, SecureRandom}};",
                "core-os-entropy",
            ),
            (
                "fn f() { ::ring::rand::SystemRandom::new(); }",
                "core-os-entropy",
            ),
            ("use getrandom::fill as entropy;", "core-os-entropy"),
        ] {
            let mut references = PlatformReferences::default();
            references.visit_file(&syn::parse_file(source).unwrap());
            assert!(!references.findings.is_empty(), "{source}");
            assert!(
                references.findings.iter().all(|(_, id)| *id == rule),
                "{source}"
            );
        }
    }

    #[test]
    fn allows_local_values_comments_and_portable_paths() {
        let source = r#"
            // libc::close and std::os::unix
            const NOTE: &str = "libc::close";
            fn f(libc: i32) -> i32 { let _ = libc; libc }
            fn g(path: std::path::PathBuf) -> usize { path.as_os_str().len() }
            use std::env::consts::{ARCH, DLL_EXTENSION};
            use std::sync::{Mutex, Arc};
            use ring::rand::SecureRandom;
            type SystemRandom = fn(&mut [u8]) -> bool;
        "#;
        let mut references = PlatformReferences::default();
        references.visit_file(&syn::parse_file(source).unwrap());
        assert!(references.findings.is_empty());
    }
}
