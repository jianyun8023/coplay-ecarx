use super::{files, record, Findings};
use crate::Result;
use proc_macro2::{Delimiter, Group, Span, TokenStream, TokenTree};
use std::{fs, path::Path};
use syn::{
    ext::IdentExt,
    visit::{self, Visit},
    Attribute, ItemMod, ItemUse, Meta, Token, UseTree,
};

const CORE: &str = "native/core/src";
const ANDROID: &str = "native/android/src";

struct References<'a> {
    domain: &'a str,
    module_depth: usize,
    blocked: Vec<(&'static str, String, Span)>,
}

impl References<'_> {
    fn check_path(&mut self, segments: &[String], span: Span) {
        let mut rest = segments;
        let mut depth = self.module_depth;
        match rest.first().map(String::as_str) {
            Some("crate") => {
                depth = 0;
                rest = &rest[1..];
            }
            Some("super") => {
                while rest.first().is_some_and(|name| name == "super") && depth > 0 {
                    depth -= 1;
                    rest = &rest[1..];
                }
            }
            _ => return,
        }
        if depth == 0 {
            let rule = match (self.domain, rest.first().map(String::as_str)) {
                ("protocols", Some("media")) => "dp-rust-protocol-media",
                ("protocols", Some("session")) => "dp-rust-protocol-session",
                ("transport", Some("media" | "session")) => "dp-rust-transport-upper-layer",
                _ => return,
            };
            self.blocked.push((rule, rest.join("::"), span));
        }
    }

    fn check_import(&mut self, tree: &UseTree, prefix: &mut Vec<String>, span: Span) {
        match tree {
            UseTree::Path(path) => {
                prefix.push(path.ident.unraw().to_string());
                self.check_import(&path.tree, prefix, span);
                prefix.pop();
            }
            UseTree::Group(group) => {
                for item in &group.items {
                    self.check_import(item, prefix, span);
                }
            }
            UseTree::Glob(_) => {
                prefix.push("*".into());
                self.check_path(prefix, span);
                prefix.pop();
            }
            UseTree::Name(name) if name.ident == "self" => self.check_path(prefix, span),
            UseTree::Rename(rename) if rename.ident == "self" => self.check_path(prefix, span),
            UseTree::Name(name) => {
                prefix.push(name.ident.unraw().to_string());
                self.check_path(prefix, span);
                prefix.pop();
            }
            UseTree::Rename(rename) => {
                prefix.push(rename.ident.unraw().to_string());
                self.check_path(prefix, span);
                prefix.pop();
            }
        }
    }
}

impl<'ast> Visit<'ast> for References<'_> {
    fn visit_path(&mut self, path: &'ast syn::Path) {
        if let Some(first) = path.segments.first() {
            let segments: Vec<_> = path
                .segments
                .iter()
                .map(|segment| segment.ident.unraw().to_string())
                .collect();
            self.check_path(&segments, first.ident.span());
        }
        visit::visit_path(self, path);
    }

    fn visit_item_use(&mut self, item: &'ast ItemUse) {
        self.check_import(&item.tree, &mut Vec::new(), item.use_token.span);
    }

    fn visit_item_mod(&mut self, item: &'ast ItemMod) {
        self.module_depth += 1;
        visit::visit_item_mod(self, item);
        self.module_depth -= 1;
    }

    fn visit_macro(&mut self, mac: &'ast syn::Macro) {
        visit::visit_macro(self, mac);
        // Expressions inside vec! and other expression-list macros are opaque to syn's file visitor.
        let group = Group::new(Delimiter::Bracket, mac.tokens.clone());
        let tokens = TokenStream::from(TokenTree::Group(group));
        if let Ok(expressions) = syn::parse2::<syn::Expr>(tokens) {
            self.visit_expr(&expressions);
        }
    }
}

fn dependencies(file: &Path, source: &str, findings: &mut Findings) -> Result<()> {
    let relative = file.strip_prefix(CORE)?.with_extension("");
    let module_depth = relative.components().count() - usize::from(relative.ends_with("mod"));
    let parsed = syn::parse_file(source).map_err(|error| {
        format!(
            "{}:{}: [dp-rust-parse] {error}",
            file.display(),
            error.span().start().line
        )
    })?;
    let mut references = References {
        domain: relative
            .components()
            .next()
            .and_then(|part| part.as_os_str().to_str())
            .ok_or("expected a core domain")?,
        module_depth,
        blocked: Vec::new(),
    };
    references.visit_file(&parsed);
    for (rule, dependency, span) in references.blocked {
        record(findings, file, rule, &dependency, span.start().line);
    }
    Ok(())
}

fn test_attribute(attribute: &Attribute) -> bool {
    if attribute.path().is_ident("test") {
        return true;
    }
    let Ok(cfg) = attribute.parse_args::<Meta>() else {
        return false;
    };
    attribute.path().is_ident("cfg")
        && (cfg.path().is_ident("test")
            || matches!(cfg, Meta::List(list) if list.path.is_ident("all")
                && list.parse_args_with(syn::punctuated::Punctuated::<Meta, Token![,]>::parse_terminated)
                    .is_ok_and(|conditions| conditions.iter().any(|condition| condition.path().is_ident("test")))))
}

fn jni_abort_helpers(file: &Path, source: &str, findings: &mut Findings) -> Result<()> {
    struct Panics<'a> {
        file: &'a Path,
        findings: &'a mut Findings,
    }

    impl<'ast> Visit<'ast> for Panics<'_> {
        fn visit_item_mod(&mut self, item: &'ast ItemMod) {
            if !item.attrs.iter().any(test_attribute) {
                visit::visit_item_mod(self, item);
            }
        }

        fn visit_item_fn(&mut self, item: &'ast syn::ItemFn) {
            if !item.attrs.iter().any(test_attribute) {
                visit::visit_item_fn(self, item);
            }
        }

        fn visit_impl_item_fn(&mut self, item: &'ast syn::ImplItemFn) {
            if !item.attrs.iter().any(test_attribute) {
                visit::visit_impl_item_fn(self, item);
            }
        }

        fn visit_macro(&mut self, mac: &'ast syn::Macro) {
            let Some(name) = mac.path.segments.last().map(|item| &item.ident) else {
                return;
            };
            if [
                "panic",
                "todo",
                "unimplemented",
                "unreachable",
                "assert",
                "assert_eq",
                "assert_ne",
            ]
            .iter()
            .any(|trap| name == *trap)
            {
                record(
                    self.findings,
                    self.file,
                    "dp-jni-helper-abort",
                    &format!("{name}!"),
                    name.span().start().line,
                );
            }
            if let Ok(expressions) = mac.parse_body_with(
                syn::punctuated::Punctuated::<syn::Expr, Token![,]>::parse_terminated,
            ) {
                for expression in &expressions {
                    self.visit_expr(expression);
                }
            }
        }
    }

    let parsed = syn::parse_file(source).map_err(|error| format!("{}: {error}", file.display()))?;
    Panics { file, findings }.visit_file(&parsed);
    Ok(())
}

pub(super) fn scan(findings: &mut Findings) -> Result<usize> {
    let mut paths = Vec::new();
    for domain in ["protocols", "transport"] {
        files(&Path::new(CORE).join(domain), "rs", &mut paths)?;
    }
    for file in &paths {
        dependencies(file, &fs::read_to_string(file)?, findings)?;
    }
    let mut android = Vec::new();
    files(Path::new(ANDROID), "rs", &mut android)?;
    for file in android {
        if !file.ends_with("ncm_host_test.rs") {
            jni_abort_helpers(&file, &fs::read_to_string(&file)?, findings)?;
        }
    }
    Ok(paths.len())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn catches_explicit_aborts_in_helpers_and_leaves_test_fixtures() {
        let mut findings = Findings::new();
        jni_abort_helpers(
            Path::new("native/android/src/platform/helpers.rs"),
            r#"
                fn helper(input: u32) {
                    assert!(input != 0);
                    return_to_jvm(format!("{}", std::panic!("invalid")));
                }
                #[cfg(all(test, target_os = "android"))]
                mod tests { fn test_helper() { assert_eq!(1, 1); } }
                #[test]
                fn allowed() { unreachable!(); }
                fn parse() -> Option<u32> { "4".parse().ok() }
            "#,
            &mut findings,
        )
        .unwrap();
        assert_eq!(findings.len(), 2, "{findings:?}");
        assert!(findings
            .keys()
            .all(|edge| edge.rule == "dp-jni-helper-abort"));
    }
    #[test]
    fn transport_cannot_depend_on_session_or_media() {
        let mut findings = Findings::new();
        dependencies(
            Path::new("native/core/src/transport/usb/mod.rs"),
            "use crate::{session::Controller, media::Frame}; use crate::protocols::Value;",
            &mut findings,
        )
        .unwrap();
        assert_eq!(findings.len(), 2, "{findings:?}");
        assert!(findings
            .keys()
            .all(|edge| edge.rule == "dp-rust-transport-upper-layer"));
    }
    #[test]
    fn protocol_media_edges_include_grouped_imports_relative_paths_and_qualified_types() {
        let mut findings = Findings::new();
        dependencies(
            Path::new("native/core/src/protocols/airplay/setup.rs"),
            r#"
                use crate::{media::audio::{self as audio, packetizer::{microphone_frame_millis, opus_bitrate as rate}}, protocols::bplist::Value};
                fn allowed(_: super::types::State) {}
                fn blocked(_: super::super::super::media::Frame) -> crate::media::audio::Plan { todo!() }
                mod nested { use super::super::super::super::media::video::*; }
                fn reply() { let _ = vec![("size", crate::media::audio::BUFFER_BYTES)]; }
                const NOTE: &str = "crate::media::audio::buffered";
            "#,
            &mut findings,
        ).unwrap();
        let targets: Vec<_> = findings.keys().map(|edge| edge.target.as_str()).collect();
        assert_eq!(
            targets,
            [
                "media::Frame",
                "media::audio",
                "media::audio::BUFFER_BYTES",
                "media::audio::Plan",
                "media::audio::packetizer::microphone_frame_millis",
                "media::audio::packetizer::opus_bitrate",
                "media::video::*",
            ]
        );
    }
}
