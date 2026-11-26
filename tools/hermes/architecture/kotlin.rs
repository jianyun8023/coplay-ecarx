use super::{files, record, Findings};
use crate::Result;
use std::{
    collections::{BTreeMap, BTreeSet},
    fs,
    path::{Path, PathBuf},
};
use tree_sitter::{Node, Parser};

const PACKAGE: &str = "run.jianyun.coplay.";
const MODULES: [&str; 3] = ["app", "shared", "samples/maphost"];
const SOURCE_SETS: [&str; 3] = ["main", "debug", "release"];
const TEST_SOURCES: [&str; 5] = [
    "test",
    "androidTest",
    "testCore",
    "testCoreInternal",
    "testCoreShadows",
];

#[derive(Clone, Debug)]
struct Reference {
    name: String,
    line: usize,
}

struct TypeAlias {
    name: String,
    types: Vec<Reference>,
}

struct KotlinFile {
    path: PathBuf,
    module: &'static str,
    source_set: &'static str,
    package: String,
    imports: BTreeMap<String, Reference>,
    stars: Vec<Reference>,
    references: Vec<Reference>,
    classifiers: Vec<String>,
    aliases: Vec<TypeAlias>,
}

fn named_children(node: Node<'_>) -> impl Iterator<Item = Node<'_>> {
    let mut cursor = node.walk();
    node.named_children(&mut cursor)
        .filter(|child| !child.is_extra())
        .collect::<Vec<_>>()
        .into_iter()
}

fn identifier<'a>(node: Node<'_>, source: &'a str) -> &'a str {
    source[node.byte_range()].trim_matches('`')
}

fn dotted_name(node: Node<'_>, source: &str) -> String {
    named_children(node)
        .filter(|child| child.kind() == "identifier")
        .map(|child| identifier(child, source))
        .collect::<Vec<_>>()
        .join(".")
}

fn navigation_name(node: Node<'_>, source: &str) -> Option<String> {
    if node.kind() == "identifier" {
        return Some(identifier(node, source).into());
    }
    if node.kind() != "navigation_expression" {
        return None;
    }
    let mut cursor = node.walk();
    let children: Vec<_> = node
        .children(&mut cursor)
        .filter(|child| !child.is_extra())
        .collect();
    let [receiver, operator, member] = children.as_slice() else {
        return None;
    };
    if !matches!(operator.kind(), "." | "::") || member.kind() != "identifier" {
        return None;
    }
    Some(format!(
        "{}.{}",
        navigation_name(*receiver, source)?,
        identifier(*member, source)
    ))
}

fn visit<'source>(
    node: Node<'_>,
    source: &'source str,
    references: &mut Vec<Reference>,
    type_parameters: &mut Vec<&'source str>,
) {
    let outer_parameters = type_parameters.len();
    if matches!(
        node.kind(),
        "type_alias" | "class_declaration" | "function_declaration"
    ) {
        if let Some(parameters) =
            named_children(node).find(|child| child.kind() == "type_parameters")
        {
            for parameter in named_children(parameters) {
                if let Some(name) =
                    named_children(parameter).find(|child| child.kind() == "identifier")
                {
                    type_parameters.push(identifier(name, source));
                }
            }
        }
    }
    let name = match node.kind() {
        "user_type" => {
            let name = dotted_name(node, source);
            (!type_parameters.contains(&name.as_str())).then_some(name)
        }
        "navigation_expression" => navigation_name(node, source),
        "callable_reference" => named_children(node)
            .find(|child| child.kind() == "identifier")
            .map(|name| identifier(name, source).to_owned()),
        "call_expression" => {
            let mut children = named_children(node);
            let callee = children.next();
            if callee
                .and_then(|callee| navigation_name(callee, source))
                .is_some_and(|name| {
                    matches!(name.as_str(), "Class.forName" | "java.lang.Class.forName")
                        || name.ends_with(".loadClass")
                })
            {
                children
                    .find(|child| child.kind() == "value_arguments")
                    .and_then(|arguments| named_children(arguments).next())
                    .and_then(|argument| {
                        named_children(argument).find(|value| value.kind() == "string_literal")
                    })
                    .and_then(|literal| {
                        source[literal.byte_range()]
                            .strip_prefix('"')?
                            .strip_suffix('"')
                    })
                    .map(|value| value.replace("\\$", "."))
                    .filter(|value| {
                        value.starts_with(PACKAGE)
                            && value
                                .chars()
                                .all(|ch| ch.is_ascii_alphanumeric() || matches!(ch, '.' | '_'))
                    })
            } else {
                callee
                    .filter(|callee| callee.kind() == "identifier")
                    .map(|callee| identifier(callee, source).to_owned())
            }
        }
        _ => None,
    };
    let has_name = name.as_ref().is_some_and(|name| !name.is_empty());
    if let Some(name) = name.filter(|name| !name.is_empty()) {
        references.push(Reference {
            name,
            line: node.start_position().row + 1,
        });
    }
    for child in named_children(node) {
        // Record a complete qualified expression once, leaving argument and receiver types visitable.
        if node.kind() == "navigation_expression" && has_name {
            break;
        }
        visit(child, source, references, type_parameters);
    }
    type_parameters.truncate(outer_parameters);
}

fn parse(
    parser: &mut Parser,
    path: PathBuf,
    module: &'static str,
    source_set: &'static str,
    source_root: &Path,
    source: &str,
    findings: &mut Findings,
) -> Result<KotlinFile> {
    let tree = parser
        .parse(source, None)
        .ok_or("Kotlin parser returned no tree")?;
    if tree.root_node().has_error() {
        let mut pending = vec![tree.root_node()];
        while let Some(node) = pending.pop() {
            if source_set == "testCoreInternal"
                && matches!(
                    node.kind(),
                    "class_body" | "enum_class_body" | "function_body"
                )
            {
                continue;
            }
            if node.is_error() || node.is_missing() {
                record(
                    findings,
                    &path,
                    "dp-kotlin-parse-incomplete",
                    "Kotlin analysis incomplete",
                    node.start_position().row + 1,
                );
            } else if node.has_error() {
                pending.extend(node.children(&mut node.walk()));
            }
        }
    }
    let mut file = KotlinFile {
        path,
        module,
        source_set,
        package: String::new(),
        imports: BTreeMap::new(),
        stars: Vec::new(),
        references: Vec::new(),
        classifiers: Vec::new(),
        aliases: Vec::new(),
    };
    let mut package_line = 1;
    for node in named_children(tree.root_node()) {
        let line = node.start_position().row + 1;
        match node.kind() {
            "package_header" => {
                package_line = line;
                if let Some(name) = named_children(node).next() {
                    file.package = dotted_name(name, source);
                }
            }
            "import" => {
                let mut children = named_children(node);
                let Some(path) = children.next() else {
                    continue;
                };
                let name = dotted_name(path, source);
                if node
                    .children(&mut node.walk())
                    .any(|child| child.kind() == "*")
                {
                    file.stars.push(Reference { name, line });
                } else if !name.is_empty() {
                    let simple_name = children
                        .next()
                        .map(|alias| identifier(alias, source))
                        .unwrap_or_else(|| name.rsplit('.').next().unwrap());
                    file.imports
                        .insert(simple_name.into(), Reference { name, line });
                }
            }
            "type_alias" => {
                if let Some(name) = node.child_by_field_name("type") {
                    let name = identifier(name, source).to_owned();
                    let mut types = Vec::new();
                    visit(node, source, &mut types, &mut Vec::new());
                    file.references.extend(types.iter().cloned());
                    file.classifiers.push(name.clone());
                    file.aliases.push(TypeAlias { name, types });
                }
            }
            "class_declaration" | "object_declaration" => {
                if let Some(name) = node.child_by_field_name("name") {
                    file.classifiers.push(identifier(name, source).into());
                }
                visit(node, source, &mut file.references, &mut Vec::new());
            }
            "function_declaration" if source_set == "testCoreInternal" => {
                if let Some(name) = node.child_by_field_name("name") {
                    file.classifiers.push(identifier(name, source).into());
                }
            }
            _ => visit(node, source, &mut file.references, &mut Vec::new()),
        }
    }
    let expected = file
        .path
        .strip_prefix(source_root)?
        .parent()
        .unwrap()
        .iter()
        .map(|segment| segment.to_string_lossy())
        .collect::<Vec<_>>()
        .join(".");
    if SOURCE_SETS.contains(&source_set) && file.package != expected {
        record(
            findings,
            &file.path,
            "dp-kotlin-package-path",
            &format!("expected package {expected:?}, found {:?}", file.package),
            package_line,
        );
    }
    Ok(file)
}

fn under(path: &str, package: &str) -> bool {
    path == package
        || path
            .strip_prefix(package)
            .is_some_and(|suffix| suffix.starts_with('.'))
}

fn matches_layer(from: &str, to: &str, module: &str) -> impl Iterator<Item = &'static str> {
    let from = from.strip_prefix(PACKAGE).unwrap_or("");
    let to = to.strip_prefix(PACKAGE).unwrap_or("");
    let app = module == "app";
    [
        (
            app && !under(from, "app") && !under(from, "adapter") && under(to, "adapter"),
            "dp-app-adapter-boundary",
        ),
        (
            app && (under(from, "port") || under(from, "adapter"))
                && ["app", "ui", "navigation"]
                    .iter()
                    .any(|layer| under(to, layer)),
            "dp-app-port-adapter-boundary",
        ),
        (
            app && ["ui.components", "ui.theme", "ui.tokens"]
                .iter()
                .any(|layer| under(from, layer))
                && ["app", "navigation", "ui.home", "ui.overlay", "ui.settings"]
                    .iter()
                    .any(|layer| under(to, layer)),
            "dp-app-shared-ui-boundary",
        ),
        (
            app && under(from, "ui.tokens")
                && ["ui.components", "ui.theme"]
                    .iter()
                    .any(|layer| under(to, layer)),
            "dp-app-ui-token-layer",
        ),
        (
            app && under(from, "ui.overlay") && under(to, "ui.home"),
            "dp-app-overlay-home",
        ),
        (
            app && under(from, "ui.home") && under(to, "app.AppServices"),
            "dp-app-home-composition",
        ),
        (
            app && under(from, "ui.settings") && under(to, "app.AppServices"),
            "dp-app-settings-composition",
        ),
        (
            app && under(from, "update")
                && ["CoPlayActivity", "CarPlayHostActivity", "app.AppServices"]
                    .iter()
                    .any(|host| under(to, host)),
            "dp-app-update-host",
        ),
        (
            module == "shared" && under(from, "network") && under(to, "orchestration"),
            "dp-shared-network-orchestration",
        ),
        (
            module == "shared"
                && !under(from, "network")
                && !under(from, "orchestration")
                && under(to, "orchestration"),
            "dp-shared-platform-orchestration",
        ),
    ]
    .into_iter()
    .filter_map(|(blocked, rule)| blocked.then_some(rule))
}

fn scan_test_fixture_visibility(files: &[KotlinFile], findings: &mut Findings) {
    let mut shared_internal = Symbols::default();
    for file in files
        .iter()
        .filter(|file| file.module == "shared" && file.source_set == "testCoreInternal")
    {
        for name in &file.classifiers {
            shared_internal
                .classifiers
                .insert(format!("{}.{name}", file.package));
        }
    }
    for file in files.iter().filter(|file| {
        (file.module == "app" && TEST_SOURCES.contains(&file.source_set))
            || (file.module == "shared"
                && matches!(file.source_set, "testCore" | "testCoreShadows"))
    }) {
        for reference in file.imports.values().chain(&file.references) {
            let mut targets = BTreeSet::new();
            resolve(
                file,
                &reference.name,
                &shared_internal,
                &mut BTreeSet::new(),
                &mut targets,
            );
            for target in targets {
                let mut name = target.as_str();
                while let Some((prefix, _)) = name.rsplit_once('.') {
                    if shared_internal.classifiers.contains(name) {
                        record(
                            findings,
                            &file.path,
                            "dp-kotlin-shared-internal-fixture",
                            name,
                            reference.line,
                        );
                        break;
                    }
                    name = prefix;
                }
            }
        }
    }
}

#[derive(Default)]
struct Symbols<'a> {
    classifiers: BTreeSet<String>,
    aliases: BTreeMap<String, Vec<(&'a KotlinFile, &'a TypeAlias)>>,
}

fn expand_alias(
    name: &str,
    symbols: &Symbols<'_>,
    visited: &mut BTreeSet<String>,
    targets: &mut BTreeSet<String>,
) {
    // A qualifier can be an alias to a class with a companion or nested class.
    let mut prefix = name;
    loop {
        if let Some(definitions) = symbols.aliases.get(prefix) {
            if visited.insert(prefix.into()) {
                for (file, alias) in definitions {
                    for reference in &alias.types {
                        resolve(file, &reference.name, symbols, visited, targets);
                    }
                }
            }
            return;
        }
        let Some((parent, _)) = prefix.rsplit_once('.') else {
            return;
        };
        prefix = parent;
    }
}

fn resolve(
    file: &KotlinFile,
    name: &str,
    symbols: &Symbols<'_>,
    visited: &mut BTreeSet<String>,
    targets: &mut BTreeSet<String>,
) {
    if name.starts_with(PACKAGE) || symbols.aliases.contains_key(name) {
        targets.insert(name.into());
        expand_alias(name, symbols, visited, targets);
        return;
    }
    let head = name.split('.').next().unwrap();
    if let Some(import) = file.imports.get(head) {
        // The import itself records the direct edge, while a use also follows any alias.
        targets.insert(import.name.clone());
        expand_alias(&import.name, symbols, visited, targets);
        return;
    }
    let local = format!("{}.{head}", file.package);
    if symbols.classifiers.contains(&local) {
        let qualified = format!("{}.{name}", file.package);
        targets.insert(qualified.clone());
        expand_alias(&qualified, symbols, visited, targets);
    } else {
        for star in &file.stars {
            if symbols
                .classifiers
                .contains(&format!("{}.{head}", star.name))
            {
                let qualified = format!("{}.{name}", star.name);
                targets.insert(qualified.clone());
                expand_alias(&qualified, symbols, visited, targets);
            }
        }
    }
}

fn scan_variant(files: &[KotlinFile], variant: &str, findings: &mut Findings) {
    for module in MODULES {
        let visible_sources = files.iter().filter(|file| {
            (file.module == module || (module == "app" && file.module == "shared"))
                && (file.source_set == "main" || file.source_set == variant)
        });
        let mut symbols = Symbols::default();
        for file in visible_sources.clone() {
            for name in &file.classifiers {
                symbols
                    .classifiers
                    .insert(format!("{}.{name}", file.package));
            }
            for alias in &file.aliases {
                symbols
                    .aliases
                    .entry(format!("{}.{}", file.package, alias.name))
                    .or_default()
                    .push((file, alias));
            }
        }
        for file in visible_sources.filter(|file| file.module == module) {
            let mut check = |target: &str, line| {
                for rule in matches_layer(&file.package, target, module) {
                    let target = if matches!(
                        rule,
                        "dp-app-home-composition" | "dp-app-settings-composition"
                    ) {
                        "run.jianyun.coplay.app.AppServices"
                    } else {
                        target
                    };
                    record(findings, &file.path, rule, target, line);
                }
            };
            for import in file.imports.values().chain(&file.references) {
                let mut targets = BTreeSet::new();
                resolve(
                    file,
                    &import.name,
                    &symbols,
                    &mut BTreeSet::new(),
                    &mut targets,
                );
                for target in targets {
                    check(&target, import.line);
                }
            }
            for star in &file.stars {
                check(&format!("{}.*", star.name), star.line);
            }
        }
    }
}

pub(super) fn scan(findings: &mut Findings) -> Result<usize> {
    let mut parser = Parser::new();
    parser.set_language(&tree_sitter_kotlin_ng::LANGUAGE.into())?;
    let mut sources = Vec::new();
    for module in MODULES {
        for source_set in SOURCE_SETS.into_iter().chain(TEST_SOURCES) {
            for language_dir in ["java", "kotlin"] {
                let root = Path::new(module)
                    .join("src")
                    .join(source_set)
                    .join(language_dir);
                if !root.is_dir() {
                    continue;
                }
                let mut paths = Vec::new();
                files(&root, "kt", &mut paths)?;
                for path in paths {
                    let source = fs::read_to_string(&path)?;
                    sources.push(parse(
                        &mut parser,
                        path,
                        module,
                        source_set,
                        &root,
                        &source,
                        findings,
                    )?);
                }
            }
        }
    }
    for variant in ["debug", "release"] {
        scan_variant(&sources, variant, findings);
    }
    scan_test_fixture_visibility(&sources, findings);
    Ok(sources.len())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn shared_internal_fixture_is_visible_only_to_own_module_tests() {
        let mut findings = Findings::new();
        let sources = [
            fixture("shared", "testCoreInternal", "fixture/LocalOnly.kt",
                "package run.jianyun.coplay.fixture\nobject LocalOnly", &mut findings),
            fixture("shared", "test", "fixture/Allowed.kt",
                "package run.jianyun.coplay.fixture\nval fixture = LocalOnly.create()", &mut findings),
            fixture("shared", "testCore", "fixture/Portable.kt",
                "package run.jianyun.coplay.fixture\nval fixture = LocalOnly.create()", &mut findings),
            fixture("app", "androidTest", "Example.kt",
                "package run.jianyun.coplay\nimport run.jianyun.coplay.fixture.*\nval fixture = LocalOnly.create()", &mut findings),
        ];
        scan_test_fixture_visibility(&sources, &mut findings);
        assert_eq!(findings.len(), 2, "{findings:?}");
        assert!(findings
            .keys()
            .all(|edge| edge.rule == "dp-kotlin-shared-internal-fixture"));
    }

    #[test]
    fn update_and_shared_platform_packages_use_narrow_host_interfaces() {
        assert_eq!(
            matches_layer(
                "run.jianyun.coplay.update",
                "run.jianyun.coplay.CoPlayActivity",
                "app"
            )
            .collect::<Vec<_>>(),
            ["dp-app-update-host"],
        );
        assert_eq!(
            matches_layer(
                "run.jianyun.coplay.transport.ncm",
                "run.jianyun.coplay.orchestration.Owner",
                "shared"
            )
            .collect::<Vec<_>>(),
            ["dp-shared-platform-orchestration"],
        );
        assert_eq!(
            matches_layer(
                "run.jianyun.coplay.update",
                "run.jianyun.coplay.update.UpdateCatalog",
                "app"
            )
            .count(),
            0,
        );
    }
    #[test]
    fn constructor_references_expand_wildcard_aliases_and_incomplete_parses_are_visible() {
        let mut findings = Findings::new();
        let sources = [
            fixture("app", "main", "Alias.kt", "package run.jianyun.coplay\ntypealias Hidden = run.jianyun.coplay.ui.home.HomeState", &mut findings),
            fixture("app", "main", "ui/home/HomeState.kt", "package run.jianyun.coplay.ui.home\nclass HomeState", &mut findings),
            fixture("app", "main", "ui/components/View.kt", "package run.jianyun.coplay.ui.components\nimport run.jianyun.coplay.*\nval factory = ::Hidden", &mut findings),
            fixture("app", "main", "ui/components/Local.kt", "package run.jianyun.coplay.ui.components\nclass Local\nval local = ::Local", &mut findings),
        ];
        scan_variant(&sources, "debug", &mut findings);
        assert_eq!(findings.len(), 1, "{findings:?}");
        assert!(findings
            .keys()
            .any(|edge| edge.rule == "dp-app-shared-ui-boundary"
                && edge.file.ends_with("View.kt")
                && edge.target.ends_with("HomeState")));
        fixture(
            "app",
            "main",
            "Broken.kt",
            "package run.jianyun.coplay\nfun broken( =",
            &mut findings,
        );
        assert!(findings
            .keys()
            .any(|edge| edge.rule == "dp-kotlin-parse-incomplete"));
    }

    fn fixture(
        module: &'static str,
        source_set: &'static str,
        path: &str,
        source: &str,
        findings: &mut Findings,
    ) -> KotlinFile {
        let root = Path::new(module)
            .join("src")
            .join(source_set)
            .join("kotlin");
        let path = root.join("run/jianyun/coplay").join(path);
        let mut parser = Parser::new();
        parser
            .set_language(&tree_sitter_kotlin_ng::LANGUAGE.into())
            .unwrap();
        parse(
            &mut parser,
            path,
            module,
            source_set,
            &root,
            source,
            findings,
        )
        .unwrap()
    }

    #[test]
    fn package_and_explicit_paths_are_normalized_by_kotlin_syntax() {
        let mut findings = Findings::new();
        let mut sources = Vec::new();
        for (name, content, rule) in [
            ("WrongPackage.kt", "package run.jianyun.coplay.adapter\nfun get() = Session", "dp-kotlin-package-path"),
            ("Import.kt", "package run.jianyun.coplay\nimport run.jianyun.coplay.adapter.Session as Source\nfun get() = Source", "dp-app-adapter-boundary"),
            ("Escaped.kt", "package run.jianyun.coplay\nimport run.jianyun.coplay.`adapter`.Session", "dp-app-adapter-boundary"),
            ("Comment.kt", "package run.jianyun.coplay\nimport run.jianyun.coplay./* owner */adapter.Session", "dp-app-adapter-boundary"),
            ("Qualified.kt", "package run.jianyun.coplay\nfun get() = run.jianyun.coplay.`adapter`.Session", "dp-app-adapter-boundary"),
            ("ui/components/Generic.kt", "package run.jianyun.coplay.ui.components\nfun render(states: List<run.jianyun.coplay.ui.home.HomeViewState>) = states.size", "dp-app-shared-ui-boundary"),
            ("Allowed.kt", "package run.jianyun.`coplay`\n// import run.jianyun.coplay.adapter.Session\nval text = \"run.jianyun.coplay.adapter.Session\"\nval state: run.jianyun.coplay.adapterLike.Session? = null", ""),
        ] {
            sources.push(fixture("app", "debug", name, content, &mut findings));
            assert_eq!(sources.last().unwrap().path.file_name().unwrap(), Path::new(name).file_name().unwrap());
            let mut individual = findings.clone();
            scan_variant(&sources, "debug", &mut individual);
            let actual: Vec<_> = individual.keys()
                .filter(|edge| Path::new(&edge.file) == sources.last().unwrap().path)
                .map(|edge| edge.rule.as_str()).collect();
            assert_eq!(actual, if rule.is_empty() { vec![] } else { vec![rule] }, "{name}");
        }
    }

    #[test]
    fn aliases_are_expanded_through_imports_and_same_package_chains_for_the_active_variant() {
        let mut findings = Findings::new();
        let sources = [
            fixture(
                "app",
                "main",
                "Aliases.kt",
                r#"
                package run.jianyun.coplay
                import run.jianyun.coplay.ui.home.*
                internal typealias Bag = List<HomeViewState?>
                internal typealias Display = Bag
            "#,
                &mut findings,
            ),
            fixture(
                "app",
                "main",
                "ui/home/HomeViewState.kt",
                "package run.jianyun.coplay.ui.home\ninternal class HomeViewState",
                &mut findings,
            ),
            fixture(
                "app",
                "main",
                "ui/components/Shadow.kt",
                "package run.jianyun.coplay.ui.components\nimport run.jianyun.coplay.*\ninternal fun <Display> render(state: Display) = state",
                &mut findings,
            ),
            fixture(
                "app",
                "main",
                "ui/components/Explicit.kt",
                r#"
                package run.jianyun.coplay.ui.components
                import run.jianyun.coplay.Display as Model
                internal fun render(state: Model) = state
            "#,
                &mut findings,
            ),
            fixture(
                "app",
                "main",
                "ui/components/Star.kt",
                r#"
                package run.jianyun.coplay.ui.components
                import run.jianyun.coplay.*
                internal fun render(state: Display) = state
            "#,
                &mut findings,
            ),
            fixture(
                "app",
                "main",
                "ui/components/Qualified.kt",
                r#"
                package run.jianyun.coplay.ui.components
                internal fun render(state: run.jianyun.coplay.Display) = state
            "#,
                &mut findings,
            ),
            fixture(
                "app",
                "debug",
                "Variant.kt",
                r#"
                package run.jianyun.coplay
                internal typealias Variant = run.jianyun.coplay.ui.home.HomeViewState
            "#,
                &mut findings,
            ),
            fixture(
                "app",
                "release",
                "Variant.kt",
                r#"
                package run.jianyun.coplay
                internal typealias Variant = String
            "#,
                &mut findings,
            ),
            fixture(
                "app",
                "release",
                "ui/components/VariantConsumer.kt",
                r#"
                package run.jianyun.coplay.ui.components
                import run.jianyun.coplay.Variant
                internal fun render(state: Variant) = state
            "#,
                &mut findings,
            ),
        ];
        scan_variant(&sources, "debug", &mut findings);
        scan_variant(&sources, "release", &mut findings);
        let actual: Vec<_> = findings
            .keys()
            .map(|edge| {
                (
                    Path::new(&edge.file).file_name().unwrap().to_str().unwrap(),
                    edge.target.as_str(),
                )
            })
            .collect();
        assert_eq!(
            actual,
            ["Explicit.kt", "Qualified.kt", "Star.kt"]
                .map(|file| (file, "run.jianyun.coplay.ui.home.HomeViewState"))
        );
    }

    #[test]
    fn owners_can_use_real_ports_and_only_reverse_edges_are_reported() {
        let mut findings = Findings::new();
        let mut sources = vec![fixture(
            "app",
            "main",
            "app/AppServices.kt",
            "package run.jianyun.coplay.app\ninternal object AppServices",
            &mut findings,
        )];
        for (module, path, package, imports, expected) in [
            (
                "app",
                "app/Services.kt",
                "app",
                "import run.jianyun.coplay.adapter.Session",
                "",
            ),
            (
                "app",
                "adapter/Owner.kt",
                "adapter",
                "import run.jianyun.coplay.port.Session",
                "",
            ),
            (
                "app",
                "port/Session.kt",
                "port",
                "import run.jianyun.coplay.app.AppServices",
                "dp-app-port-adapter-boundary",
            ),
            (
                "app",
                "adapter/Bad.kt",
                "adapter",
                "import run.jianyun.coplay.navigation.Screen",
                "dp-app-port-adapter-boundary",
            ),
            (
                "app",
                "ui/theme/Palette.kt",
                "ui.theme",
                "import run.jianyun.coplay.ui.settings.Panel",
                "dp-app-shared-ui-boundary",
            ),
            (
                "app",
                "ui/components/Card.kt",
                "ui.components",
                "import run.jianyun.coplay.ui.tokens.Spacing",
                "",
            ),
            (
                "app",
                "ui/tokens/Layout.kt",
                "ui.tokens",
                "import run.jianyun.coplay.ui.components.Card",
                "dp-app-ui-token-layer",
            ),
            (
                "app",
                "ui/overlay/Sheet.kt",
                "ui.overlay",
                "import run.jianyun.coplay.ui.home.*",
                "dp-app-overlay-home",
            ),
            (
                "app",
                "ui/home/Page.kt",
                "ui.home",
                "import run.jianyun.coplay.port.SettingsRepository",
                "",
            ),
            (
                "app",
                "ui/home/Setting.kt",
                "ui.home",
                "import run.jianyun.coplay.app.*\nval prefs = AppServices.settings",
                "dp-app-home-composition",
            ),
            (
                "app",
                "ui/settings/Panel.kt",
                "ui.settings",
                "import run.jianyun.coplay.app.*\nval settings = AppServices.settings",
                "dp-app-settings-composition",
            ),
            (
                "app",
                "ui/settings/Setting.kt",
                "ui.settings",
                "import run.jianyun.coplay.port.SettingsRepository",
                "",
            ),
            (
                "shared",
                "network/Vpn.kt",
                "network",
                "import run.jianyun.coplay.orchestration.VpnAttachmentCore",
                "dp-shared-network-orchestration",
            ),
            (
                "shared",
                "orchestration/Controller.kt",
                "orchestration",
                "import run.jianyun.coplay.network.Vpn",
                "",
            ),
            (
                "samples/maphost",
                "maphost/Host.kt",
                "maphost",
                "val name = \"maphost\"",
                "",
            ),
        ] {
            let file = fixture(
                module,
                "main",
                path,
                &format!("package run.jianyun.coplay.{package}\n{imports}"),
                &mut findings,
            );
            sources.push(file);
            let mut individual = findings.clone();
            scan_variant(&sources, "debug", &mut individual);
            let actual: Vec<_> = individual
                .keys()
                .filter(|edge| Path::new(&edge.file) == sources.last().unwrap().path)
                .map(|edge| edge.rule.as_str())
                .collect();
            assert_eq!(
                actual,
                if expected.is_empty() {
                    vec![]
                } else {
                    vec![expected]
                },
                "{path}"
            );
        }
    }

    #[test]
    fn only_the_project_composition_package_can_select_adapters() {
        let adapter = "run.jianyun.coplay.adapter.Session";
        assert_eq!(
            matches_layer("app", adapter, "app").collect::<Vec<_>>(),
            ["dp-app-adapter-boundary"],
        );
        assert_eq!(
            matches_layer("run.jianyun.coplay.app", adapter, "app").count(),
            0
        );
    }
    #[test]
    fn literal_project_reflection_obeys_the_same_layers_as_imports() {
        let mut findings = Findings::new();
        let sources = [
                fixture("app", "main", "update/Lookup.kt",
                    "package run.jianyun.coplay.update\nval host = Class.forName(\"run.jianyun.coplay.CoPlayActivity\")", &mut findings),
                fixture("shared", "main", "transport/Lookup.kt",
                    "package run.jianyun.coplay.transport\nval host = loader.loadClass(\"run.jianyun.coplay.orchestration.Controller\")", &mut findings),
                fixture("shared", "main", "transport/Vehicle.kt",
                    "package run.jianyun.coplay.transport\nval service = Class.forName(\"com.ecarx.api.Service\")", &mut findings),
            ];
        scan_variant(&sources, "debug", &mut findings);
        assert_eq!(findings.len(), 2, "{findings:?}");
    }

    #[test]
    fn reflection_normalizes_nested_classes_without_following_interpolation() {
        let mut findings = Findings::new();
        let sources = [
            fixture(
                "app",
                "main",
                "update/NestedLookup.kt",
                r#"package run.jianyun.coplay.update
val host = Class.forName("run.jianyun.coplay.CoPlayActivity\$Companion")
val dynamicHost = Class.forName("run.jianyun.coplay.CoPlayActivity$suffix")
val external = Class.forName("com.ecarx.api.Service\$Bridge")
val label = "run.jianyun.coplay.CoPlayActivity\$Companion"
"#,
                &mut findings,
            ),
            fixture(
                "shared",
                "main",
                "transport/NestedLookup.kt",
                r#"package run.jianyun.coplay.transport
val host = loader.loadClass("run.jianyun.coplay.orchestration.Controller\$Nested\$Child")
val allowed = loader.loadClass("run.jianyun.coplay.transport.Adapter\$Nested")
"#,
                &mut findings,
            ),
        ];
        scan_variant(&sources, "debug", &mut findings);
        let actual: Vec<_> = findings
            .iter()
            .map(|(edge, line)| (edge.target.as_str(), *line))
            .collect();
        assert_eq!(
            actual,
            [
                ("run.jianyun.coplay.CoPlayActivity.Companion", 2),
                (
                    "run.jianyun.coplay.orchestration.Controller.Nested.Child",
                    2
                ),
            ]
        );
    }
}
