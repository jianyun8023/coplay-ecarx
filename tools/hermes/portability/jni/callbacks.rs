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
    arguments: Option<[Expr; 3]>,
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
        let mut arguments = None;
        if input.peek(Token![,]) {
            input.parse::<Token![,]>()?;
            if !input.is_empty() {
                let lookup = input.parse::<Expr>()?;
                let expected = match (method, static_) {
                    (true, true) => "GetStaticMethodID",
                    (true, false) => "GetMethodID",
                    (false, true) => "GetStaticFieldID",
                    (false, false) => "GetFieldID",
                };
                let (_, table) = lookup_parts(lookup)
                    .filter(|(name, _)| *name == expected)
                    .ok_or_else(|| {
                        syn::Error::new(kind.span(), format!("JNI lookup kind requires {expected}"))
                    })?;
                input.parse::<Token![,]>()?;
                let env = input.parse::<Expr>()?;
                input.parse::<Token![,]>()?;
                arguments = Some([table, env, input.parse()?]);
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
            arguments,
        })
    }
}

fn is_lookup_field(name: &Ident) -> bool {
    [
        "GetMethodID",
        "GetStaticMethodID",
        "GetFieldID",
        "GetStaticFieldID",
    ]
    .iter()
    .any(|kind| name == *kind)
}

fn lookup_parts(lookup: Expr) -> Option<(Ident, Expr)> {
    let Expr::MethodCall(call) = lookup else {
        return None;
    };
    let Expr::Field(field) = *call.receiver else {
        return None;
    };
    let syn::Member::Named(name) = field.member else {
        return None;
    };
    if call.method == "unwrap" && call.args.is_empty() && is_lookup_field(&name) {
        return Some((name, *field.base));
    }
    None
}

struct PlatformLookup {
    owner: LitStr,
    lookup: Expr,
}

impl Parse for PlatformLookup {
    fn parse(input: ParseStream<'_>) -> syn::Result<Self> {
        let owner = input.parse()?;
        input.parse::<Token![,]>()?;
        let lookup = input.parse()?;
        if input.peek(Token![,]) {
            input.parse::<Token![,]>()?;
        }
        Ok(Self { owner, lookup })
    }
}

fn literal(lit: &Lit) -> Option<String> {
    match lit {
        Lit::Str(value) => Some(value.value()),
        Lit::CStr(value) => value.value().to_str().ok().map(str::to_owned),
        _ => None,
    }
}

fn sdk_owner(owner: &str) -> bool {
    ["android/", "org/json/", "java/", "javax/"]
        .iter()
        .any(|prefix| owner.starts_with(prefix))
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
            raw_dispatch: bool,
            class_dispatch: bool,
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

            fn dispatch(&mut self, name: &Ident, visit: impl FnOnce(&mut Self)) {
                let previous = self.raw_dispatch;
                let previous_class = self.class_dispatch;
                let local = self.path.strip_prefix("native/android/src/platform").ok();
                self.raw_dispatch = [
                    ("jvm.rs", "method"),
                    ("media/renderer.rs", "method"),
                    ("protocols/auth_setup.rs", "method"),
                    ("protocols/bplist.rs", "method"),
                    ("protocols/rtsp.rs", "method"),
                    ("session/playback.rs", "text_decoder"),
                    ("transport/lockdown.rs", "method"),
                ]
                .iter()
                .any(|(file, method)| name == *method && local == Some(Path::new(file)));
                self.class_dispatch = [
                    ("protocols/airplay.rs", "corner_mask"),
                    ("protocols/airplay.rs", "unsigned_decimal"),
                    ("protocols/auth_setup.rs", "throw"),
                    ("protocols/bplist.rs", "class"),
                    ("protocols/control_cipher.rs", "throw"),
                    ("protocols/crypto.rs", "fail"),
                    ("protocols/data_stream.rs", "throw"),
                    ("protocols/iap2_body.rs", "throw"),
                    ("protocols/rtsp.rs", "class"),
                    ("session/cluster_content.rs", "boxed"),
                    ("session/playback.rs", "snapshot"),
                    ("transport/lockdown.rs", "require_type"),
                    ("transport/lockdown.rs", "throw"),
                    ("transport/usbmux.rs", "throw"),
                ]
                .iter()
                .any(|(file, method)| name == *method && local == Some(Path::new(file)));
                visit(self);
                self.raw_dispatch = previous;
                self.class_dispatch = previous_class;
            }
        }
        impl<'ast> Visit<'ast> for Collector<'_> {
            fn visit_expr_lit(&mut self, expression: &'ast syn::ExprLit) {
                if let Some(value) = literal(&expression.lit) {
                    self.class_literals(&value, expression.lit.span().start().line);
                }
            }

            fn visit_item_fn(&mut self, function: &'ast syn::ItemFn) {
                self.dispatch(&function.sig.ident, |this| {
                    syn::visit::visit_item_fn(this, function)
                });
            }

            fn visit_impl_item_fn(&mut self, function: &'ast syn::ImplItemFn) {
                self.dispatch(&function.sig.ident, |this| {
                    syn::visit::visit_impl_item_fn(this, function)
                });
            }

            fn visit_expr_field(&mut self, field: &'ast syn::ExprField) {
                if let syn::Member::Named(name) = &field.member {
                    if !self.raw_dispatch && is_lookup_field(name) {
                        self.error.get_or_insert_with(|| syn::Error::new(
                            name.span(),
                            "dp-jni-raw-lookup: use jni_member! for JVM members or jni_platform_lookup! for standard platform classes",
                        ));
                    }
                }
                syn::visit::visit_expr_field(self, field);
            }

            fn visit_expr_call(&mut self, call: &'ast syn::ExprCall) {
                let mut callee = call.func.as_ref();
                while let Expr::Paren(paren) = callee {
                    callee = &paren.expr;
                }
                if !self.class_dispatch
                    && matches!(callee, Expr::MethodCall(unwrap) if unwrap.method == "unwrap"
                        && matches!(&*unwrap.receiver, Expr::Field(field)
                            if matches!(&field.member, syn::Member::Named(name) if name == "FindClass")))
                {
                    let static_name = call.args.iter().nth(1).is_some_and(|expression| {
                        let Expr::MethodCall(pointer) = expression else { return false };
                        if pointer.method != "as_ptr" || !pointer.args.is_empty() {
                            return false;
                        }
                        let c_string = |expr: &Expr| matches!(expr, Expr::Lit(lit) if matches!(lit.lit, Lit::CStr(_)));
                        let branch = |block: &syn::Block| matches!(block.stmts.as_slice(),
                            [syn::Stmt::Expr(expr, None)] if c_string(expr));
                        match pointer.receiver.as_ref() {
                            Expr::If(expr) => branch(&expr.then_branch)
                                && expr.else_branch.as_ref().is_some_and(|(_, other)| matches!(other.as_ref(), Expr::Block(other) if branch(&other.block))),
                            expr => c_string(expr),
                        }
                    });
                    if !static_name {
                        let span = call.paren_token.span.open();
                        self.error.get_or_insert_with(|| syn::Error::new(
                            span,
                            "dp-jni-dynamic-class: use literal class names so Hermes can verify their JVM and R8 identities",
                        ));
                    }
                }
                syn::visit::visit_expr_call(self, call);
            }

            fn visit_macro(&mut self, macro_: &'ast syn::Macro) {
                let span = macro_.path.segments[0].ident.span();
                let line = span.start().line;
                let exception = macro_.path.is_ident("jni_throw_class");
                let result = if macro_.path.is_ident("jni_member") {
                    macro_.parse_body::<Lookup>()
                } else if exception {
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
                                arguments: None,
                            })
                            .ok_or_else(|| {
                                syn::Error::new(
                                    owner.span(),
                                    "expected JNI exception class literal",
                                )
                            })
                    })
                } else if macro_.path.is_ident("jni_platform_lookup") {
                    match macro_.parse_body::<PlatformLookup>() {
                        Ok(PlatformLookup { owner, lookup }) => {
                            let owner = owner.value();
                            let lookup = lookup_parts(lookup).filter(|_| {
                                owner.starts_with("java/") || owner.starts_with("javax/")
                            });
                            if let Some((_, table)) = lookup {
                                self.visit_expr(&table);
                            } else {
                                self.error.get_or_insert_with(|| syn::Error::new(
                                    span, "jni_platform_lookup! requires a java/ or javax/ owner and a JNI lookup pointer",
                                ));
                            }
                        }
                        Err(error) => {
                            self.error.get_or_insert(error);
                        }
                    }
                    return;
                } else {
                    if let Ok(arguments) = macro_.parse_body_with(
                        syn::punctuated::Punctuated::<Expr, Token![,]>::parse_terminated,
                    ) {
                        for argument in &arguments {
                            self.visit_expr(argument);
                        }
                    }
                    return;
                };
                match result {
                    Ok(Lookup {
                        owner,
                        member,
                        virtual_,
                        arguments,
                    }) => {
                        if !owner.starts_with(PROJECT_PACKAGE) && !sdk_owner(&owner) {
                            self.error.get_or_insert_with(|| {
                                syn::Error::new(
                                    span,
                                    "expected an application or Android JNI owner",
                                )
                            });
                            return;
                        }
                        self.found = true;
                        if exception {
                            self.class_literals(&owner, line);
                        }
                        if let Some(arguments) = arguments {
                            for argument in &arguments {
                                self.visit_expr(argument);
                            }
                        }
                        self.class_literals(&member.descriptor, line);
                        let location = self.location(line);
                        self.contracts
                            .lookups
                            .entry((owner, member, virtual_))
                            .or_insert(location);
                    }
                    Err(error) => {
                        self.error.get_or_insert(error);
                    }
                }
            }
        }

        let mut collector = Collector {
            contracts: self,
            path,
            found: false,
            error: None,
            raw_dispatch: false,
            class_dispatch: false,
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
            .filter(|(owner, _, _)| sdk_owner(owner))
            .map(|(owner, _, _)| owner)
            .collect();
        let android = if android_owners.is_empty() {
            BTreeMap::new()
        } else {
            let android_jar = PathBuf::from(
                std::env::var_os("ANDROID_HOME")
                    .ok_or("ANDROID_HOME is required for JNI checks")?,
            )
            .join("platforms/android-28/android.jar");
            let bytes = fs::read(&android_jar)?;
            report.input(&android_jar, Some(&bytes), "available");
            let mut archive = zip::ZipArchive::new(std::io::Cursor::new(bytes))?;
            let temporary = tempfile::tempdir()?;
            let mut class_files = Vec::new();
            for (index, owner) in android_owners.into_iter().enumerate() {
                let entry = format!("{owner}.class");
                if let Some(archive_index) = archive.index_for_name(&entry) {
                    let mut class = archive.by_index(archive_index)?;
                    let class_path = temporary.path().join(format!("{index}.class"));
                    std::io::copy(&mut class, &mut fs::File::create(&class_path)?)?;
                    class_files.push(class_path);
                }
            }
            if class_files.is_empty() {
                BTreeMap::new()
            } else {
                let dump = Command::new("javap")
                    .args(["-p", "-s"])
                    .args(class_files)
                    .output()?;
                if !dump.status.success() {
                    return Err(format!(
                        "javap Android API 28: {}",
                        String::from_utf8_lossy(&dump.stderr)
                    )
                    .into());
                }
                javap_classes(&String::from_utf8(dump.stdout)?)?
            }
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
            let sdk = sdk_owner(owner);
            let classes = if sdk { &android } else { &classes };
            if !classes
                .get(owner)
                .is_some_and(|members| members.contains(member))
            {
                push(
                    report,
                    if sdk {
                        "dp-jni-api28"
                    } else {
                        "dp-jni-callback"
                    },
                    &format!(
                        "missing {} {}",
                        if sdk {
                            "on Android API 28:"
                        } else {
                            "compiled"
                        },
                        display(owner, member)
                    ),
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
            if sdk_owner(owner) {
                continue;
            }
            let actual = names.get(owner).map_or(owner.as_str(), String::as_str);
            if *virtual_ {
                let mut receivers = classes
                    .iter()
                    .filter(|(class, data)| !data.abstract_ && inherits(classes, class, actual))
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
                    if !has_virtual_method(classes, receiver, member) {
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
            } else if !member.static_
                && member.name != "<init>"
                && member.descriptor.starts_with('(')
                && classes.get(actual).is_some_and(|class| class.abstract_)
            {
                push(
                    report,
                    "dp-jni-r8",
                    &format!(
                        "use virtual_method for abstract or interface owner {}",
                        display(owner, member)
                    ),
                    location,
                );
            } else if !classes
                .get(actual)
                .is_some_and(|class| class.members.contains_key(member))
            {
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
    interfaces: Vec<String>,
    abstract_: bool,
    members: BTreeMap<Member, bool>,
}

fn dex_classes(dump: impl BufRead, classes: &mut BTreeMap<String, DexClass>) -> Result<()> {
    let mut class = String::new();
    let mut pending = DexClass::default();
    let mut name = String::new();
    let mut descriptor = String::new();
    let mut interfaces = false;
    for line in dump.lines() {
        let line = line?;
        if line.starts_with("  ") && !line.starts_with("    ") {
            interfaces = line.trim_start().starts_with("Interfaces ");
        }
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
            label if interfaces && label.starts_with('#') => {
                pending.interfaces.push(
                    class_descriptor()
                        .ok_or("invalid DEX interface descriptor")?
                        .to_owned(),
                );
            }
            "name" if line.starts_with("      name ") => {
                name = quoted().ok_or("invalid DEX member name")?.into();
                descriptor.clear();
            }
            "type" if !name.is_empty() => {
                descriptor = quoted().ok_or("invalid DEX member descriptor")?.into()
            }
            "access" if !name.is_empty() && !descriptor.is_empty() => {
                pending.members.insert(
                    Member {
                        name: std::mem::take(&mut name),
                        descriptor: std::mem::take(&mut descriptor),
                        static_: flags("STATIC"),
                    },
                    flags("ABSTRACT"),
                );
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

fn inherits(classes: &BTreeMap<String, DexClass>, class: &str, owner: &str) -> bool {
    let mut pending = vec![class];
    let mut seen = BTreeSet::new();
    while let Some(class) = pending.pop() {
        if class == owner {
            return true;
        }
        if !seen.insert(class) {
            continue;
        }
        if let Some(data) = classes.get(class) {
            pending.extend(data.parent.as_deref());
            pending.extend(data.interfaces.iter().map(String::as_str));
        }
    }
    false
}

fn has_virtual_method(
    classes: &BTreeMap<String, DexClass>,
    receiver: &str,
    member: &Member,
) -> bool {
    let mut class = Some(receiver);
    let mut interfaces = Vec::new();
    for _ in 0..classes.len() {
        let Some(data) = class.and_then(|name| classes.get(name)) else {
            break;
        };
        if let Some(abstract_) = data.members.get(member) {
            return !abstract_;
        }
        interfaces.extend(data.interfaces.iter());
        class = data.parent.as_deref();
    }
    let mut seen = BTreeSet::new();
    let mut declarations = Vec::new();
    while let Some(interface) = interfaces.pop() {
        if !seen.insert(interface) {
            continue;
        }
        if let Some(data) = classes.get(interface) {
            if let Some(abstract_) = data.members.get(member) {
                declarations.push((interface, *abstract_));
            }
            interfaces.extend(data.interfaces.iter());
        }
    }
    declarations.iter().any(|(interface, abstract_)| {
        !abstract_
            && !declarations
                .iter()
                .any(|(other, _)| other != interface && inherits(classes, other, interface))
    })
}

fn android_tool(directory: &str, version: &str, file: &str) -> Result<PathBuf> {
    Ok(PathBuf::from(
        std::env::var_os("ANDROID_HOME").ok_or("ANDROID_HOME is required for JNI checks")?,
    )
    .join(directory)
    .join(std::env::var(version)?)
    .join(file))
}

fn r8_map_id(dex: &[u8]) -> Result<String> {
    let prefix = b"~~R8";
    let marker = dex
        .windows(prefix.len() + 1)
        .position(|window| window == b"~~R8{")
        .ok_or("DEX contains no R8 marker")?;
    let json = dex[marker + prefix.len()..]
        .split(|&byte| byte == 0)
        .next()
        .ok_or("DEX R8 marker is empty")?;
    let marker: serde_json::Value = serde_json::from_slice(json)?;
    marker
        .get("pg-map-id")
        .and_then(|id| id.as_str())
        .filter(|id| !id.is_empty())
        .map(str::to_owned)
        .ok_or_else(|| "DEX R8 marker contains no mapping ID".into())
}

pub(crate) fn check_r8(reuse: bool, gradle_args: &[&str]) -> Result<()> {
    let output = Path::new(R8_REPORT);
    let mut report = Report::new("jni-r8", Path::new("."));
    report.status = "incomplete".into();
    report.write(output)?;
    let result = (|| -> Result<()> {
        if !reuse {
            let build = Command::new("./gradlew")
                .arg(":app:minifyReleaseWithR8")
                .args(gradle_args)
                .status()?;
            if !build.success() {
                return Err(
                    format!("Gradle could not produce Release R8 outputs ({build})").into(),
                );
            }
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
        let mapping = fs::read_to_string(MAPPING)
            .map_err(|error| format!("could not read Release R8 mapping {MAPPING}: {error}"))?;
        report.input(Path::new(MAPPING), Some(mapping.as_bytes()), "available");
        let map_id = mapping
            .lines()
            .find_map(|line| line.strip_prefix("# pg_map_id: "))
            .filter(|id| !id.is_empty())
            .ok_or("Release R8 mapping contains no mapping ID")?;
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
            return Err(format!("no Release R8 DEX files in {R8_DIR}").into());
        }
        paths.sort();
        let mut classes = BTreeMap::new();
        for path in paths {
            let bytes = fs::read(&path)?;
            report.input(&path, Some(&bytes), "available");
            let dex_id =
                r8_map_id(&bytes).map_err(|error| format!("{}: {error}", path.display()))?;
            if dex_id != map_id {
                return Err(format!(
                    "{} was built with R8 mapping {dex_id}, expected {map_id}",
                    path.display()
                )
                .into());
            }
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
                .filter(|(owner, _, _)| !sdk_owner(owner))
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
    fn finds_literal_jni_classes_and_rejects_runtime_assembly() {
        let path = Path::new("native/android/src/platform/media/example.rs");
        let mut contracts = Contracts::default();
        let literal = syn::parse_file(
            r#"fn find() { (f.FindClass.unwrap())(env, c"run/jianyun/coplay/Example".as_ptr()); }"#,
        )
        .unwrap();
        assert!(contracts.scan(path, &literal).unwrap());
        assert!(contracts.classes.contains_key("run/jianyun/coplay/Example"));
        let runtime = syn::parse_file(
            r#"fn find(name: &CStr) { (f.FindClass.unwrap())(env, name.as_ptr()); }"#,
        )
        .unwrap();
        assert!(contracts
            .scan(path, &runtime)
            .unwrap_err()
            .to_string()
            .contains("dp-jni-dynamic-class"));
    }

    #[test]
    fn dex_marker_identifies_its_mapping() {
        assert_eq!(
            r8_map_id(b"dex\0\x22~~R8{\"pg-map-id\":\"abc\",\"min-api\":28}\0\x19").unwrap(),
            "abc",
        );
        assert!(r8_map_id(b"dex\0~~D8{\"pg-map-id\":\"abc\"}\0").is_err());
        assert!(r8_map_id(b"dex\0~~R8{\"version\":\"9\"}\0").is_err());
    }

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

    #[test]
    fn release_requires_original_names_from_throw_and_lookup_arguments() {
        let source = syn::parse_file(
            r#"
            fn bindings() {
                let exception = jni_throw_class!(c"run/jianyun/coplay/UsbError$Protocol");
                jni_member!(method, "run/jianyun/coplay/Target", c"read", c"()V",
                    f.GetMethodID.unwrap(), env,
                    find_class(c"run/jianyun/coplay/Target"));
            }
        "#,
        )
        .unwrap();
        let mut contracts = Contracts::default();
        contracts.scan(Path::new("native.rs"), &source).unwrap();
        let names = BTreeMap::from([
            (
                "run/jianyun/coplay/UsbError$Protocol".into(),
                "a/Error".into(),
            ),
            ("run/jianyun/coplay/Target".into(), "a/Target".into()),
        ]);
        let dump = "Class descriptor  : 'La/Error;'\n      name          : '<init>'\n      type          : '(Ljava/lang/String;)V'\n      access        : 0x0001 (PUBLIC)\nClass descriptor  : 'La/Target;'\n      name          : 'read'\n      type          : '()V'\n      access        : 0x0001 (PUBLIC)\n";
        let mut classes = BTreeMap::new();
        dex_classes(dump.as_bytes(), &mut classes).unwrap();
        let mut report = Report::new("test", Path::new("."));
        contracts.check_release(&mut report, &classes, &names);
        assert_eq!(report.findings.len(), 2);
        assert!(report
            .findings
            .iter()
            .all(|finding| finding.message.contains("renamed named class")));
    }

    #[test]
    fn raw_lookup_gate_checks_aliases_and_macro_arguments() {
        let mut contracts = Contracts::default();
        let path = Path::new("native.rs");
        for expression in [
            "f.GetMethodID.unwrap()",
            "(f.GetStaticMethodID.unwrap())(env, class, name, sig)",
            "Some(f.GetFieldID)",
            "assert!(f.GetStaticFieldID.is_some())",
            r#"jni_member!(method, "run/jianyun/coplay/Target", c"read", c"()V",
                f.GetMethodID.unwrap(), env, nested(f.GetFieldID))"#,
        ] {
            let source = syn::parse_file(&format!("fn binding() {{ {expression}; }}")).unwrap();
            let error = contracts.scan(path, &source).unwrap_err();
            assert!(error.to_string().contains("dp-jni-raw-lookup"), "{error}");
        }
        let platform = syn::parse_file(
            r#"fn binding() {
            jni_platform_lookup!("java/lang/Long", f.GetStaticMethodID.unwrap());
        }"#,
        )
        .unwrap();
        assert!(!contracts.scan(path, &platform).unwrap());
        let wrong_owner = syn::parse_file(
            r#"fn binding() {
            jni_platform_lookup!("run/jianyun/coplay/Target", f.GetMethodID.unwrap());
        }"#,
        )
        .unwrap();
        assert!(contracts.scan(path, &wrong_owner).is_err());

        let dispatcher =
            syn::parse_file("impl Env { fn method(&self) { f.GetMethodID.unwrap(); } }").unwrap();
        assert!(!contracts
            .scan(Path::new("native/android/src/platform/jvm.rs"), &dispatcher)
            .unwrap());
        assert!(contracts.scan(path, &dispatcher).is_err());
    }

    #[test]
    fn release_follows_interface_inheritance_and_rejects_abstract_receivers() {
        let dump = "Class descriptor  : 'La/Callback;'
  Access flags      : 0x0601 (PUBLIC INTERFACE ABSTRACT)
  Superclass        : 'Ljava/lang/Object;'
  Interfaces        -
  Virtual methods   -
    #0              : (in La/Callback;)
      name          : 'onEvent'
      type          : '()V'
      access        : 0x0401 (PUBLIC ABSTRACT)
Class descriptor  : 'La/Child;'
  Access flags      : 0x0601 (PUBLIC INTERFACE ABSTRACT)
  Superclass        : 'Ljava/lang/Object;'
  Interfaces        -
    #0              : 'La/Callback;'
  Virtual methods   -
Class descriptor  : 'La/Receiver;'
  Access flags      : 0x0001 (PUBLIC)
  Superclass        : 'Ljava/lang/Object;'
  Interfaces        -
    #0              : 'La/Child;'
  Virtual methods   -
    #0              : (in La/Receiver;)
      name          : 'onEvent'
      type          : '()V'
      access        : 0x0001 (PUBLIC)
Class descriptor  : 'La/Subclass;'
  Access flags      : 0x0001 (PUBLIC)
  Superclass        : 'La/Receiver;'
  Interfaces        -
  Virtual methods   -
";
        let names = BTreeMap::from([("run/jianyun/coplay/Callback".into(), "a/Callback".into())]);
        let mut classes = BTreeMap::new();
        dex_classes(dump.as_bytes(), &mut classes).unwrap();
        let source = r#"fn bindings() {
            jni_member!(virtual_method, "run/jianyun/coplay/Callback", "onEvent", "()V");
        }"#;
        let mut contracts = Contracts::default();
        contracts
            .scan(Path::new("native.rs"), &syn::parse_file(source).unwrap())
            .unwrap();
        let mut report = Report::new("test", Path::new("."));
        contracts.check_release(&mut report, &classes, &names);
        assert!(report.findings.is_empty());

        classes.get_mut("a/Receiver").unwrap().members.clear();
        contracts.check_release(&mut report, &classes, &names);
        assert_eq!(report.findings.len(), 2);
        assert!(report
            .findings
            .iter()
            .all(|finding| finding.message.contains("on DEX receiver")));

        let source = syn::parse_file(&source.replace("virtual_method", "method")).unwrap();
        let mut contracts = Contracts::default();
        contracts.scan(Path::new("native.rs"), &source).unwrap();
        report.findings.clear();
        contracts.check_release(&mut report, &classes, &names);
        assert_eq!(report.findings.len(), 1);
        assert!(report.findings[0].message.contains("use virtual_method"));
    }
}
