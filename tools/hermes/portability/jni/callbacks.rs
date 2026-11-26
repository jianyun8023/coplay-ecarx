use crate::{
    report::{self, Finding, Location, Report},
    Result,
};
use regex::Regex;
use std::{
    collections::{BTreeMap, BTreeSet},
    fs,
    io::{BufRead, BufReader},
    path::{Path, PathBuf},
    process::{Command, Stdio},
};
use syn::{
    parse::{Parse, ParseStream},
    visit::Visit,
    Expr, Ident, Lit, LitStr, Token,
};

const PROJECT_PACKAGE: &str = "run/jianyun/coplay/";
const R8_DIR: &str = "app/build/intermediates/dex/release/minifyReleaseWithR8";
const MAPPING: &str = "app/build/outputs/mapping/release/mapping.txt";
const R8_REPORT: &str = "build/reports/hermes/jni-r8.json";

#[derive(Clone, Debug, Eq, Ord, PartialEq, PartialOrd)]
struct Member {
    name: String,
    descriptor: String,
    static_: bool,
}

struct Lookup {
    owner: String,
    member: Member,
    virtual_: bool,
}

impl Parse for Lookup {
    fn parse(input: ParseStream<'_>) -> syn::Result<Self> {
        let kind: Ident = input.parse()?;
        input.parse::<Token![,]>()?;
        let owner = input.parse::<LitStr>()?.value();
        input.parse::<Token![,]>()?;
        let name = input.parse::<Lit>()?;
        input.parse::<Token![,]>()?;
        let descriptor = input.parse::<Lit>()?;
        let (static_, virtual_, method) = match kind.to_string().as_str() {
            "method" => (false, false, true),
            "virtual_method" => (false, true, true),
            "static_method" => (true, false, true),
            "field" => (false, false, false),
            "static_field" => (true, false, false),
            _ => return Err(syn::Error::new(kind.span(), "unknown JNI lookup kind")),
        };
        let name = literal(&name)
            .ok_or_else(|| syn::Error::new(name.span(), "expected a JNI name literal"))?;
        let signature = literal(&descriptor).ok_or_else(|| {
            syn::Error::new(descriptor.span(), "expected a JNI descriptor literal")
        })?;
        if method {
            super::descriptors(&signature).map_err(|e| syn::Error::new(descriptor.span(), e))?;
        } else {
            if !super::descriptors(&format!("(){signature}"))
                .is_ok_and(|parts| parts.len() == 1 && parts[0] != "V")
            {
                return Err(syn::Error::new(
                    descriptor.span(),
                    "invalid JNI field descriptor",
                ));
            }
        }
        if input.peek(Token![,]) {
            input.parse::<Token![,]>()?;
            if !input.is_empty() {
                let lookup = input.parse::<Expr>()?;
                let member = match &lookup {
                    Expr::MethodCall(call) if call.method == "unwrap" => match &*call.receiver {
                        Expr::Field(field) => match &field.member {
                            syn::Member::Named(name) => name.to_string(),
                            _ => String::new(),
                        },
                        _ => String::new(),
                    },
                    _ => String::new(),
                };
                let expected = match (method, static_) {
                    (true, true) => "GetStaticMethodID",
                    (true, false) => "GetMethodID",
                    (false, true) => "GetStaticFieldID",
                    (false, false) => "GetFieldID",
                };
                if member != expected {
                    return Err(syn::Error::new(
                        kind.span(),
                        format!("JNI lookup kind requires {expected}"),
                    ));
                }
                input.parse::<Token![,]>()?;
                input.parse::<Expr>()?;
                input.parse::<Token![,]>()?;
                input.parse::<Expr>()?;
                if input.peek(Token![,]) {
                    input.parse::<Token![,]>()?;
                }
            }
        }
        Ok(Self {
            owner,
            member: Member {
                name,
                descriptor: signature,
                static_,
            },
            virtual_,
        })
    }
}

fn literal(lit: &Lit) -> Option<String> {
    match lit {
        Lit::Str(value) => Some(value.value()),
        Lit::CStr(value) => value.value().to_str().ok().map(str::to_owned),
        _ => None,
    }
}

#[derive(Default)]
pub(super) struct Contracts {
    classes: BTreeMap<String, Location>,
    lookups: BTreeMap<(String, Member, bool), Location>,
}

impl Contracts {
    pub(super) fn scan(&mut self, path: &Path, source: &syn::File) -> Result<bool> {
        struct Collector<'a> {
            contracts: &'a mut Contracts,
            path: &'a Path,
            found: bool,
            error: Option<syn::Error>,
        }
        impl Collector<'_> {
            fn location(&self, line: usize) -> Location {
                Location {
                    file: self.path.display().to_string(),
                    line: Some(line),
                    column: None,
                }
            }

            fn class_literals(&mut self, value: &str, line: usize) {
                for (suffix, _) in value.match_indices(PROJECT_PACKAGE) {
                    let name: String = value[suffix..]
                        .chars()
                        .take_while(|ch| {
                            ch.is_ascii_alphanumeric() || matches!(ch, '/' | '_' | '$')
                        })
                        .collect();
                    if name.len() > PROJECT_PACKAGE.len() {
                        self.found = true;
                        let location = self.location(line);
                        self.contracts.classes.entry(name).or_insert(location);
                    }
                }
            }
        }
        impl<'ast> Visit<'ast> for Collector<'_> {
            fn visit_expr_lit(&mut self, expression: &'ast syn::ExprLit) {
                if let Some(value) = literal(&expression.lit) {
                    self.class_literals(&value, expression.lit.span().start().line);
                }
            }

            fn visit_macro(&mut self, macro_: &'ast syn::Macro) {
                let span = macro_.path.segments[0].ident.span();
                let line = span.start().line;
                let result = if macro_.path.is_ident("jni_member") {
                    macro_.parse_body::<Lookup>()
                } else if macro_.path.is_ident("jni_throw_class") {
                    macro_.parse_body::<Lit>().and_then(|owner| {
                        literal(&owner)
                            .map(|owner| Lookup {
                                owner,
                                member: Member {
                                    name: "<init>".into(),
                                    descriptor: "(Ljava/lang/String;)V".into(),
                                    static_: false,
                                },
                                virtual_: false,
                            })
                            .ok_or_else(|| {
                                syn::Error::new(
                                    owner.span(),
                                    "expected JNI exception class literal",
                                )
                            })
                    })
                } else {
                    return;
                };
                match result {
                    Ok(Lookup {
                        owner,
                        member,
                        virtual_,
                    }) => {
                        if !owner.starts_with(PROJECT_PACKAGE) && !owner.starts_with("android/") {
                            self.error = Some(syn::Error::new(
                                span,
                                "expected an application or Android JNI owner",
                            ));
                            return;
                        }
                        self.found = true;
                        self.class_literals(&member.descriptor, line);
                        let location = self.location(line);
                        self.contracts
                            .lookups
                            .entry((owner, member, virtual_))
                            .or_insert(location);
                    }
                    Err(error) => {
                        self.error = Some(error);
                    }
                }
            }
        }

        let mut collector = Collector {
            contracts: self,
            path,
            found: false,
            error: None,
        };
        collector.visit_file(source);
        if let Some(error) = collector.error {
            return Err(
                format!("{}:{}: {error}", path.display(), error.span().start().line).into(),
            );
        }
        Ok(collector.found)
    }

    pub(super) fn check_compiled(&self, dump: &str, report: &mut Report) -> Result<usize> {
        let before = report.findings.len();
        let classes = javap_classes(dump)?;
        let android_owners: BTreeSet<_> = self
            .lookups
            .keys()
            .filter(|(owner, _, _)| owner.starts_with("android/"))
            .map(|(owner, _, _)| owner.replace('/', "."))
            .collect();
        let android = if android_owners.is_empty() {
            BTreeMap::new()
        } else {
            let android_jar = android_tool("platforms", "COPLAY_ANDROID_PLATFORM", "android.jar")?;
            report.input(&android_jar, Some(&fs::read(&android_jar)?), "available");
            let dump = Command::new("javap")
                .args(["-p", "-s", "-classpath"])
                .arg(android_jar)
                .args(android_owners)
                .output()?;
            if !dump.status.success() {
                return Err(format!(
                    "javap Android platform: {}",
                    String::from_utf8_lossy(&dump.stderr)
                )
                .into());
            }
            javap_classes(&String::from_utf8(dump.stdout)?)?
        };
        for (class, location) in &self.classes {
            if !classes.contains_key(class) {
                push(
                    report,
                    "dp-jni-callback",
                    &format!("missing compiled class {class}"),
                    location,
                );
            }
        }
        for ((owner, member, _), location) in &self.lookups {
            let classes = if owner.starts_with("android/") {
                &android
            } else {
                &classes
            };
            if !classes
                .get(owner)
                .is_some_and(|members| members.contains(member))
            {
                push(
                    report,
                    "dp-jni-callback",
                    &format!("missing compiled {}", display(owner, member)),
                    location,
                );
            }
        }
        Ok(report.findings.len() - before)
    }

    pub(super) fn check_release(
        &self,
        report: &mut Report,
        classes: &BTreeMap<String, DexClass>,
        names: &BTreeMap<String, String>,
    ) {
        for (class, location) in &self.classes {
            if !classes.contains_key(class) {
                push(
                    report,
                    "dp-jni-r8",
                    &format!("R8 removed or renamed named class {class}"),
                    location,
                );
            }
        }
        for ((owner, member, virtual_), location) in &self.lookups {
            if owner.starts_with("android/") {
                continue;
            }
            let actual = names.get(owner).map_or(owner.as_str(), String::as_str);
            if *virtual_ {
                let mut receivers = classes
                    .iter()
                    .filter(|(class, data)| !data.abstract_ && extends(classes, class, actual))
                    .peekable();
                if receivers.peek().is_none() {
                    push(
                        report,
                        "dp-jni-r8",
                        &format!("no concrete DEX receiver of {}", display(owner, member)),
                        location,
                    );
                }
                for (receiver, _) in receivers {
                    if !has_member(classes, receiver, member, true) {
                        push(
                            report,
                            "dp-jni-r8",
                            &format!(
                                "R8 removed or renamed {} on DEX receiver {receiver}",
                                display(owner, member)
                            ),
                            location,
                        );
                    }
                }
            } else if !has_member(classes, actual, member, false) {
                push(
                    report,
                    "dp-jni-r8",
                    &format!("R8 removed or renamed {}", display(owner, member)),
                    location,
                );
            }
        }
    }
}

fn display(owner: &str, member: &Member) -> String {
    format!(
        "{}{} {} {}",
        if member.static_ { "static " } else { "" },
        owner,
        member.name,
        member.descriptor
    )
}

fn push(report: &mut Report, rule: &str, message: &str, location: &Location) {
    report.findings.push(Finding::new(
        rule,
        "Error",
        "P1",
        "Native code resolves this JVM symbol at runtime.",
        "current",
        message,
        vec![location.clone()],
    ));
}

fn javap_classes(dump: &str) -> Result<BTreeMap<String, BTreeSet<Member>>> {
    let declaration = Regex::new(r"\b(?:class|interface) ([\w.$]+)")?;
    let mut classes = BTreeMap::<String, BTreeSet<Member>>::new();
    let mut class = String::new();
    let mut member = None;
    for line in dump.lines() {
        if !line.starts_with(' ') && line.ends_with('{') {
            if let Some(captures) = declaration.captures(line) {
                class = captures[1].to_owned();
                classes.entry(class.replace('.', "/")).or_default();
                member = None;
            }
        } else if line.starts_with("  ") && !line.starts_with("   ") && line.ends_with(';') {
            let declaration = line.trim().trim_end_matches(';');
            let name = declaration
                .split('(')
                .next()
                .and_then(|text| text.split_whitespace().last());
            member = name.map(|name| {
                (
                    if name == class {
                        "<init>".to_owned()
                    } else {
                        name.to_owned()
                    },
                    declaration.split_whitespace().any(|part| part == "static"),
                )
            });
        } else if let Some(descriptor) = line.trim().strip_prefix("descriptor: ") {
            if let Some((name, static_)) = member.take() {
                classes
                    .entry(class.replace('.', "/"))
                    .or_default()
                    .insert(Member {
                        name,
                        descriptor: descriptor.into(),
                        static_,
                    });
            }
        }
    }
    if classes.is_empty() {
        return Err("javap reported no classes for JNI callback verification".into());
    }
    Ok(classes)
}

#[derive(Default)]
pub(super) struct DexClass {
    parent: Option<String>,
    abstract_: bool,
    members: BTreeSet<Member>,
}

fn dex_classes(dump: impl BufRead, classes: &mut BTreeMap<String, DexClass>) -> Result<()> {
    let mut class = String::new();
    let mut pending = DexClass::default();
    let mut name = String::new();
    let mut descriptor = String::new();
    for line in dump.lines() {
        let line = line?;
        let Some((label, value)) = line.trim().split_once(':') else {
            continue;
        };
        let value = value.trim();
        let quoted = || value.strip_prefix('\'').and_then(|v| v.strip_suffix('\''));
        let class_descriptor = || {
            quoted()
                .and_then(|v| v.strip_prefix('L'))
                .and_then(|v| v.strip_suffix(';'))
        };
        let flags = |flag| {
            value
                .split(|ch: char| ch.is_ascii_whitespace() || ch == '(' || ch == ')')
                .any(|word| word == flag)
        };
        match label.trim_end() {
            "Class descriptor" => {
                if !class.is_empty()
                    && classes
                        .insert(class.clone(), std::mem::take(&mut pending))
                        .is_some()
                {
                    return Err(format!("duplicate DEX class {class}").into());
                }
                class = class_descriptor()
                    .ok_or("invalid DEX class descriptor")?
                    .to_owned();
                name.clear();
                descriptor.clear();
            }
            "Access flags" => pending.abstract_ = flags("ABSTRACT") || flags("INTERFACE"),
            "Superclass" => pending.parent = class_descriptor().map(str::to_owned),
            "name" if line.starts_with("      name ") => {
                name = quoted().ok_or("invalid DEX member name")?.into();
                descriptor.clear();
            }
            "type" if !name.is_empty() => {
                descriptor = quoted().ok_or("invalid DEX member descriptor")?.into()
            }
            "access" if !name.is_empty() && !descriptor.is_empty() => {
                pending.members.insert(Member {
                    name: std::mem::take(&mut name),
                    descriptor: std::mem::take(&mut descriptor),
                    static_: flags("STATIC"),
                });
            }
            _ => {}
        }
    }
    if class.is_empty() {
        return Err("dexdump reported no classes".into());
    }
    if classes.insert(class.clone(), pending).is_some() {
        return Err(format!("duplicate DEX class {class}").into());
    }
    Ok(())
}

fn extends<'a>(classes: &'a BTreeMap<String, DexClass>, mut class: &'a str, owner: &str) -> bool {
    for _ in 0..classes.len() {
        if class == owner {
            return true;
        }
        let Some(parent) = classes.get(class).and_then(|class| class.parent.as_deref()) else {
            return false;
        };
        class = parent;
    }
    false
}

fn has_member<'a>(
    classes: &'a BTreeMap<String, DexClass>,
    mut owner: &'a str,
    member: &Member,
    inherit: bool,
) -> bool {
    for _ in 0..classes.len() {
        let Some(class) = classes.get(owner) else {
            return false;
        };
        if class.members.contains(member) {
            return true;
        }
        let Some(parent) = class.parent.as_deref().filter(|_| inherit) else {
            return false;
        };
        owner = parent;
    }
    false
}

fn android_tool(directory: &str, version: &str, file: &str) -> Result<PathBuf> {
    Ok(PathBuf::from(
        std::env::var_os("ANDROID_HOME").ok_or("ANDROID_HOME is required for JNI checks")?,
    )
    .join(directory)
    .join(std::env::var(version)?)
    .join(file))
}

pub(crate) fn check_r8() -> Result<()> {
    let output = Path::new(R8_REPORT);
    let mut report = Report::new("jni-r8", Path::new("."));
    report.status = "incomplete".into();
    report.write(output)?;
    let result = (|| -> Result<()> {
        let build = Command::new("./gradlew")
            .arg(":app:minifyReleaseWithR8")
            .status()?;
        if !build.success() {
            return Err(format!("Gradle could not produce Release R8 outputs ({build})").into());
        }
        let dexdump = android_tool("build-tools", "COPLAY_BUILD_TOOLS_VERSION", "dexdump")?;
        report.tools.insert(
            "build-tools".into(),
            std::env::var("COPLAY_BUILD_TOOLS_VERSION")?,
        );
        report.configuration.insert(
            "matcher".into(),
            report::hash(include_bytes!("callbacks.rs")),
        );
        let mapping = fs::read_to_string(MAPPING)?;
        report.input(Path::new(MAPPING), Some(mapping.as_bytes()), "available");
        let names: BTreeMap<_, _> = mapping
            .lines()
            .filter(|line| !line.starts_with(char::is_whitespace) && !line.starts_with('#'))
            .filter_map(|line| line.strip_suffix(':')?.split_once(" -> "))
            .map(|(from, to)| (from.replace('.', "/"), to.replace('.', "/")))
            .collect();
        if names.is_empty() {
            return Err("R8 mapping contains no class mappings".into());
        }
        let mut paths = Vec::new();
        crate::architecture::files(Path::new(R8_DIR), "dex", &mut paths)?;
        if paths.is_empty() {
            return Err("R8 produced no DEX files".into());
        }
        paths.sort();
        let mut classes = BTreeMap::new();
        for path in paths {
            let bytes = fs::read(&path)?;
            report.input(&path, Some(&bytes), "available");
            let mut child = Command::new(&dexdump)
                .arg(&path)
                .stdout(Stdio::piped())
                .spawn()?;
            let parsed = dex_classes(
                BufReader::new(child.stdout.take().expect("piped DEX output")),
                &mut classes,
            );
            if !child.wait()?.success() {
                return Err(format!("dexdump failed for {}", path.display()).into());
            }
            parsed?;
        }
        let mut contracts = Contracts::default();
        for path in super::rust_sources()? {
            let source = fs::read_to_string(&path)?;
            if contracts.scan(&path, &syn::parse_file(&source)?)? {
                report.input(&path, Some(source.as_bytes()), "available");
            }
        }
        if contracts.lookups.is_empty() {
            return Err("no Rust-to-JVM lookup contracts found".into());
        }
        contracts.check_release(&mut report, &classes, &names);
        report.status = "complete".into();
        println!(
            "JNI R8: {} application lookups, {} named classes, {} mismatches",
            contracts
                .lookups
                .keys()
                .filter(|(owner, _, _)| !owner.starts_with("android/"))
                .count(),
            contracts.classes.len(),
            report.findings.len()
        );
        for finding in &report.findings {
            eprintln!(
                "{}:{} [{}] {}",
                finding.locations[0].file,
                finding.locations[0].line.unwrap_or(0),
                finding.rule,
                finding.message
            );
        }
        if !report.findings.is_empty() {
            return Err("Release JNI callbacks differ from the R8 DEX output".into());
        }
        Ok(())
    })();
    report.gate_status = if result.is_ok() { "passed" } else { "failed" }.into();
    if let Err(error) = &result {
        report.errors.push(error.to_string());
    }
    report.write(output)?;
    result
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn checks_exact_compiled_constructor_static_method_and_field() {
        let source = syn::parse_file(r#"
            fn bindings() {
                let class = c"run/jianyun/coplay/Target";
                let init = jni_member!(method, "run/jianyun/coplay/Target", c"<init>", c"([B)V");
                let field = jni_member!(static_field, "run/jianyun/coplay/Target", c"flags", c"I", f.GetStaticFieldID.unwrap(), env, class);
                let method = jni_member!(static_method, "run/jianyun/coplay/Target", c"read", c"()J");
            }
        "#).unwrap();
        let mut contracts = Contracts::default();
        assert!(contracts.scan(Path::new("native.rs"), &source).unwrap());
        let mut report = Report::new("test", Path::new("."));
        let matching = "public class run.jianyun.coplay.Target {\n  public run.jianyun.coplay.Target(byte[]);\n    descriptor: ([B)V\n  public static int flags;\n    descriptor: I\n  public static long read();\n    descriptor: ()J\n}";
        assert_eq!(contracts.check_compiled(matching, &mut report).unwrap(), 0);

        let changed = matching
            .replace("descriptor: ([B)V", "descriptor: ([I)V")
            .replace("public static int flags", "public int flags")
            .replace("descriptor: ()J", "descriptor: ()I");
        assert_eq!(contracts.check_compiled(&changed, &mut report).unwrap(), 3);

        let wrong_lookup = syn::parse_file(r#"
            fn binding() {
                jni_member!(static_field, "run/jianyun/coplay/Target", c"flags", c"I", f.GetFieldID.unwrap(), env, class);
            }
        "#).unwrap();
        assert!(contracts
            .scan(Path::new("native.rs"), &wrong_lookup)
            .is_err());
    }

    #[test]
    fn release_uses_exact_dex_member_and_checks_concrete_callback_receivers() {
        let source = syn::parse_file(
            r#"
            fn bindings() {
                jni_member!(virtual_method, "run/jianyun/coplay/Callback", "onEvent", "()V");
            }
        "#,
        )
        .unwrap();
        let dump = "Class descriptor  : 'La/Callback;'\n  Access flags      : 0x0401 (PUBLIC ABSTRACT)\n  Superclass        : 'Ljava/lang/Object;'\nClass descriptor  : 'La/Receiver;'\n  Access flags      : 0x0011 (PUBLIC FINAL)\n  Superclass        : 'La/Callback;'\n      name          : 'onEvent'\n      type          : '()V'\n      access        : 0x0001 (PUBLIC)\n";
        let mut contracts = Contracts::default();
        contracts.scan(Path::new("native.rs"), &source).unwrap();
        let names = BTreeMap::from([("run/jianyun/coplay/Callback".into(), "a/Callback".into())]);
        let mut report = Report::new("test", Path::new("."));
        let mut classes = BTreeMap::new();
        dex_classes(dump.as_bytes(), &mut classes).unwrap();
        contracts.check_release(&mut report, &classes, &names);
        assert!(report.findings.is_empty());

        classes.clear();
        dex_classes(dump.replace("'onEvent'", "'a'").as_bytes(), &mut classes).unwrap();
        contracts.check_release(&mut report, &classes, &names);
        assert_eq!(report.findings.len(), 1);
        assert!(report.findings[0]
            .message
            .contains("DEX receiver a/Receiver"));
    }
}
