use crate::Result;
use proc_macro2::{Ident, Span};
use std::{fs, path::Path};
use syn::visit::{self, Visit};
use syn::{ItemExternCrate, ItemUse, UseTree, Visibility};

#[derive(Default)]
struct PlatformReferences {
    findings: Vec<(Span, &'static str)>,
}

struct PublicTypes<'a>(&'a mut Vec<(Span, &'static str)>);

impl<'ast> Visit<'ast> for PublicTypes<'_> {
    fn visit_type_ptr(&mut self, ty: &'ast syn::TypePtr) {
        self.0.push((ty.star_token.span, "core-public-raw-pointer"));
    }

    fn visit_type_array(&mut self, ty: &'ast syn::TypeArray) {
        if matches!(ty.elem.as_ref(), syn::Type::Path(path) if path.path.is_ident("i64")) {
            self.0
                .push((ty.bracket_token.span.open(), "core-public-i64-layout"));
        }
        visit::visit_type_array(self, ty);
    }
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
    fn visit_item_fn(&mut self, item: &'ast syn::ItemFn) {
        if matches!(item.vis, Visibility::Public(_)) {
            PublicTypes(&mut self.findings).visit_signature(&item.sig);
        }
        visit::visit_item_fn(self, item);
    }

    fn visit_impl_item_fn(&mut self, item: &'ast syn::ImplItemFn) {
        if matches!(item.vis, Visibility::Public(_)) {
            PublicTypes(&mut self.findings).visit_signature(&item.sig);
        }
        visit::visit_impl_item_fn(self, item);
    }

    fn visit_item_trait(&mut self, item: &'ast syn::ItemTrait) {
        if matches!(item.vis, Visibility::Public(_)) {
            let mut types = PublicTypes(&mut self.findings);
            for member in &item.items {
                match member {
                    syn::TraitItem::Fn(method) => types.visit_signature(&method.sig),
                    syn::TraitItem::Const(constant) => types.visit_type(&constant.ty),
                    syn::TraitItem::Type(associated) => {
                        if let Some((_, default)) = &associated.default {
                            types.visit_type(default);
                        }
                    }
                    _ => {}
                }
            }
        }
        visit::visit_item_trait(self, item);
    }

    fn visit_field(&mut self, field: &'ast syn::Field) {
        if matches!(field.vis, Visibility::Public(_)) {
            PublicTypes(&mut self.findings).visit_type(&field.ty);
        }
        visit::visit_field(self, field);
    }

    fn visit_item_enum(&mut self, item: &'ast syn::ItemEnum) {
        if matches!(item.vis, Visibility::Public(_)) {
            let mut types = PublicTypes(&mut self.findings);
            for variant in &item.variants {
                for field in &variant.fields {
                    types.visit_type(&field.ty);
                }
            }
        }
        visit::visit_item_enum(self, item);
    }

    fn visit_item_const(&mut self, item: &'ast syn::ItemConst) {
        if matches!(item.vis, Visibility::Public(_)) {
            PublicTypes(&mut self.findings).visit_type(&item.ty);
        }
        visit::visit_item_const(self, item);
    }

    fn visit_impl_item_const(&mut self, item: &'ast syn::ImplItemConst) {
        if matches!(item.vis, Visibility::Public(_)) {
            PublicTypes(&mut self.findings).visit_type(&item.ty);
        }
        visit::visit_impl_item_const(self, item);
    }

    fn visit_item_static(&mut self, item: &'ast syn::ItemStatic) {
        if matches!(item.vis, Visibility::Public(_)) {
            PublicTypes(&mut self.findings).visit_type(&item.ty);
        }
        visit::visit_item_static(self, item);
    }

    fn visit_item_type(&mut self, item: &'ast syn::ItemType) {
        if matches!(item.vis, Visibility::Public(_)) {
            PublicTypes(&mut self.findings).visit_type(&item.ty);
        }
        visit::visit_item_type(self, item);
    }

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
        let detail = match *rule {
            "core-public-raw-pointer" => "Expose a bounded slice or a typed handle and convert it to a raw pointer in the platform adapter.",
            "core-public-i64-layout" => "Expose a named value and pack the fixed i64 layout at the serialization or JNI boundary.",
            _ => "Move platform APIs to the platform adapter and pass portable values to the core.",
        };
        eprintln!(
            "{}:{}:{}: [{rule}] {detail}",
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
    fn keeps_platform_layouts_out_of_public_contracts() {
        let parsed = syn::parse_file(
            r#"
            pub fn buffer() -> Option<*mut u8> { None }
            pub type Wire = [i64; 5];
            pub struct State { pub words: [i64; 3], local: *const u8 }
            pub trait Codec { fn read(&self, pointer: *const u8); }
            impl State { pub fn packet(&self) -> &[u8] { &[] } }
            pub enum Event { Raw(*mut u8), Words { values: [i64; 4] }, Text(String), End }
            pub const WORDS: [i64; 3] = [0; 3];
            pub static mut POINTER: *const u8 = core::ptr::null();
            impl State { pub const DATA: [i64; 2] = [0; 2]; }
            pub(crate) enum Local { Raw(*mut u8), Words([i64; 4]) }
            const LOCAL_WORDS: [i64; 3] = [0; 3];
            static mut LOCAL_POINTER: *const u8 = core::ptr::null();
            impl State { pub(crate) const LOCAL_DATA: [i64; 2] = [0; 2]; }
            pub(crate) fn encode(_: [i64; 2]) {}
        "#,
        )
        .unwrap();
        let mut references = PlatformReferences::default();
        references.visit_file(&parsed);
        assert_eq!(
            references
                .findings
                .iter()
                .map(|(_, rule)| *rule)
                .collect::<Vec<_>>(),
            [
                "core-public-raw-pointer",
                "core-public-i64-layout",
                "core-public-i64-layout",
                "core-public-raw-pointer",
                "core-public-raw-pointer",
                "core-public-i64-layout",
                "core-public-i64-layout",
                "core-public-raw-pointer",
                "core-public-i64-layout",
            ]
        );
    }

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
