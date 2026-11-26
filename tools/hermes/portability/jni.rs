mod callbacks;
pub(crate) use callbacks::check_r8;

use crate::{
    report::{Finding, Location, Report},
    Result,
};
use regex::Regex;
use std::{
    collections::{BTreeMap, BTreeSet},
    fs,
    path::{Path, PathBuf},
    process::Command,
};
use syn::{visit::Visit, FnArg, ReturnType, Type};

fn mangle(value: &str) -> String {
    let mut result = String::new();
    for ch in value.encode_utf16() {
        match ch {
            47 | 46 => result.push('_'),
            95 => result.push_str("_1"),
            59 => result.push_str("_2"),
            91 => result.push_str("_3"),
            48..=57 | 65..=90 | 97..=122 => result.push(char::from_u32(ch.into()).unwrap()),
            _ => result.push_str(&format!("_0{ch:04x}")),
        }
    }
    result
}

fn descriptors(descriptor: &str) -> Result<Vec<&str>> {
    let mut values = Vec::new();
    let mut tail = descriptor
        .strip_prefix('(')
        .ok_or("invalid JNI descriptor")?;
    while !tail.is_empty() {
        if let Some(next) = tail.strip_prefix(')') {
            tail = next;
            continue;
        }
        let start = tail;
        tail = tail.trim_start_matches('[');
        let length = match tail.as_bytes().first() {
            Some(b'L') => tail.find(';').ok_or("unterminated JNI object descriptor")? + 1,
            Some(b'Z' | b'B' | b'C' | b'S' | b'I' | b'J' | b'F' | b'D' | b'V') => 1,
            _ => return Err(format!("invalid JNI descriptor: {descriptor}").into()),
        };
        tail = &tail[length..];
        values.push(&start[..start.len() - tail.len()]);
    }
    Ok(values)
}

fn matches_type(rust: &str, jvm: &str) -> bool {
    match rust {
        "jobject" => jvm.starts_with('L') || jvm.starts_with('['),
        "jobjectArray" => jvm.starts_with("[L") || jvm.starts_with("[["),
        "jarray" => jvm.starts_with('['),
        "jclass" => jvm == "Ljava/lang/Class;",
        "jstring" => jvm == "Ljava/lang/String;",
        "jboolean" | "u8" => jvm == "Z",
        "jbyte" | "i8" => jvm == "B",
        "jchar" | "u16" => jvm == "C",
        "jshort" | "i16" => jvm == "S",
        "jint" | "i32" => jvm == "I",
        "jlong" | "i64" => jvm == "J",
        "jfloat" | "f32" => jvm == "F",
        "jdouble" | "f64" => jvm == "D",
        "void" => jvm == "V",
        "jbooleanArray" => jvm == "[Z",
        "jbyteArray" => jvm == "[B",
        "jcharArray" => jvm == "[C",
        "jshortArray" => jvm == "[S",
        "jintArray" => jvm == "[I",
        "jlongArray" => jvm == "[J",
        "jfloatArray" => jvm == "[F",
        "jdoubleArray" => jvm == "[D",
        _ => false,
    }
}

#[derive(Debug)]
struct Signature {
    types: Vec<String>,
    receiver: String,
    line: usize,
}

#[derive(Default)]
struct Exports {
    signatures: BTreeMap<String, Signature>,
}

fn c_signatures(source: &str) -> Result<BTreeMap<String, Signature>> {
    let declarations =
        Regex::new(r"(?m)^\s*JNIEXPORT\s+(\w+)\s+JNICALL\s+(Java_\w+)\s*\(([^)]*)\)\s*\{")?;
    let exports = Regex::new(r"(?m)^\s*JNIEXPORT\b")?;
    let first = Regex::new(r"^\s*JNIEnv\s*\*\s*\w+\s*$")?;
    let parameter = Regex::new(r"^\s*(\w+)\s+\w+\s*$")?;
    let mut signatures = BTreeMap::new();
    for declaration in declarations.captures_iter(source) {
        let line = source[..declaration.get(2).unwrap().start()]
            .bytes()
            .filter(|&byte| byte == b'\n')
            .count()
            + 1;
        let name = &declaration[2];
        let invalid = || format!("unsupported C JNI signature for {name} at line {line}");
        let mut arguments = declaration[3].split(',');
        if !arguments
            .next()
            .is_some_and(|argument| first.is_match(argument))
        {
            return Err(invalid().into());
        }
        let mut types = arguments.map(|argument| {
            parameter
                .captures(argument)
                .map(|capture| capture[1].to_owned())
                .ok_or_else(invalid)
        });
        let receiver = types.next().ok_or_else(invalid)??;
        let mut types = types.collect::<std::result::Result<Vec<_>, _>>()?;
        types.push(declaration[1].into());
        if signatures
            .insert(
                name.into(),
                Signature {
                    types,
                    receiver,
                    line,
                },
            )
            .is_some()
        {
            return Err(format!("duplicate C JNI export {name} at line {line}").into());
        }
    }
    if signatures.len() != exports.find_iter(source).count() {
        return Err("expected all JNIEXPORT C definitions to have explicit JNI signatures".into());
    }
    Ok(signatures)
}

fn matches_signature(signature: &Signature, descriptor: &str, is_static: bool) -> Result<bool> {
    let types = descriptors(descriptor)?;
    Ok(types.len() == signature.types.len()
        && signature
            .types
            .iter()
            .zip(types)
            .all(|(native, jvm)| matches_type(native, jvm))
        && signature.receiver == if is_static { "jclass" } else { "jobject" })
}

fn rust_type(ty: &Type) -> String {
    match ty {
        Type::Path(path) => path.path.segments.last().unwrap().ident.to_string(),
        Type::Ptr(ptr) => format!(
            "*{} {}",
            if ptr.mutability.is_some() {
                "mut"
            } else {
                "const"
            },
            rust_type(&ptr.elem)
        ),
        _ => "unsupported Rust JNI type".into(),
    }
}

impl<'ast> Visit<'ast> for Exports {
    fn visit_item_fn(&mut self, function: &'ast syn::ItemFn) {
        let name = function.sig.ident.to_string();
        if name.starts_with("Java_") {
            let inputs: Vec<_> = function
                .sig
                .inputs
                .iter()
                .map(|arg| match arg {
                    FnArg::Typed(arg) => rust_type(&arg.ty),
                    _ => "self".into(),
                })
                .collect();
            let mut types = inputs.iter().skip(2).cloned().collect::<Vec<_>>();
            types.push(match &function.sig.output {
                ReturnType::Default => "void".into(),
                ReturnType::Type(_, ty) => rust_type(ty),
            });
            let receiver = if inputs.first().is_some_and(|s| s == "*mut JNIEnv") {
                inputs.get(1).cloned().unwrap_or_default()
            } else {
                "invalid JNIEnv argument".into()
            };
            self.signatures.insert(
                name,
                Signature {
                    types,
                    receiver,
                    line: function.sig.ident.span().start().line,
                },
            );
        }
        syn::visit::visit_item_fn(self, function);
    }
}

fn java_methods(output: &str) -> Result<BTreeMap<String, (String, bool)>> {
    let declaration = Regex::new(r"\b(?:class|interface) ([^ <]+)")?;
    let method = Regex::new(r"\b([\w$-]+)\(")?;
    let mut class = String::new();
    let mut pending = None;
    let mut methods = BTreeMap::new();
    for line in output.lines() {
        if let Some(capture) = declaration.captures(line) {
            class = capture[1].into();
        }
        if line.contains(" native ") {
            let capture = method
                .captures(line)
                .ok_or("cannot parse native JVM method")?;
            pending = Some((
                format!("Java_{}_{}", mangle(&class), mangle(&capture[1])),
                line.contains(" static "),
            ));
        } else if let Some(descriptor) = line.trim().strip_prefix("descriptor: ") {
            if let Some((name, is_static)) = pending.take() {
                let arguments = descriptor
                    .strip_prefix('(')
                    .and_then(|s| s.split_once(')'))
                    .ok_or("invalid JVM method descriptor")?
                    .0;
                let long = format!("{name}__{}", mangle(arguments));
                methods.insert(long, (descriptor.into(), is_static));
            }
        }
    }
    Ok(methods)
}

pub(crate) fn check(jar: &Path, report_path: &Path) -> Result<()> {
    check_with_fixture(jar, report_path, None)
}

fn rust_sources() -> Result<Vec<PathBuf>> {
    let mut paths = Vec::new();
    crate::architecture::files(Path::new("native/android/src"), "rs", &mut paths)?;
    paths.retain(|path| {
        path.file_name()
            .is_none_or(|name| name != "ncm_host_test.rs")
    });
    paths.sort();
    Ok(paths)
}

fn check_with_fixture(jar: &Path, report_path: &Path, fixture: Option<&Path>) -> Result<()> {
    let mut report = Report::new("jni-contract", Path::new("."));
    report.status = "incomplete".into();
    report.write(report_path)?;
    let version = Command::new("javap").arg("-version").output()?;
    if !version.status.success() {
        return Err("javap -version failed".into());
    }
    report.tools.insert(
        "javap".into(),
        String::from_utf8_lossy(&version.stdout).trim().into(),
    );
    report.configuration.insert(
        "matcher".into(),
        crate::report::hash(
            concat!(include_str!("jni.rs"), include_str!("jni/callbacks.rs")).as_bytes(),
        ),
    );
    let bytes = fs::read(jar)?;
    report.input(jar, Some(&bytes), "available");
    let mut archive = zip::ZipArchive::new(std::io::Cursor::new(bytes))?;
    let mut classes = Vec::new();
    for i in 0..archive.len() {
        let file = archive.by_index(i)?;
        if let Some(name) = file.name()?.strip_suffix(".class") {
            classes.push(name.replace('/', "."));
        }
    }
    if classes.is_empty() {
        return Err("compiled JNI classes archive is empty".into());
    }
    let output = Command::new("javap")
        .args(["-p", "-s", "-classpath"])
        .arg(jar)
        .args(classes)
        .output()?;
    if !output.status.success() {
        return Err(format!("javap failed: {}", String::from_utf8_lossy(&output.stderr)).into());
    }
    let javap = String::from_utf8(output.stdout)?;
    let methods = java_methods(&javap)?;
    let test_methods = if let Some(fixture) = fixture {
        let bytes = fs::read(fixture)?;
        report.input(fixture, Some(&bytes), "available");
        let output = Command::new("javap")
            .args(["-p", "-s"])
            .arg(fixture)
            .output()?;
        if !output.status.success() {
            return Err(format!(
                "javap could not read {}: {}",
                fixture.display(),
                String::from_utf8_lossy(&output.stderr)
            )
            .into());
        }
        java_methods(&String::from_utf8(output.stdout)?)?
    } else {
        BTreeMap::new()
    };
    let mut contracts = callbacks::Contracts::default();
    let mut total = 0;
    let mut c_total = 0;
    let mut mismatches = 0;
    let mut fixture_count = 0;
    let mut production_matched = BTreeSet::new();
    let mut fixture_matched = BTreeSet::new();
    let sources = rust_sources()?.into_iter().chain([
        PathBuf::from("shared/src/main/jni/linux_i2c_jni.c"),
        PathBuf::from("shared/src/main/jni/local_hotspot_radio.c"),
    ]);
    for path in sources {
        let source = fs::read_to_string(&path)?;
        let c = path.extension().is_some_and(|extension| extension == "c");
        let (signatures, callbacks) = if c {
            (
                c_signatures(&source).map_err(|error| format!("{}: {error}", path.display()))?,
                false,
            )
        } else {
            let syntax = syn::parse_file(&source)?;
            let mut exports = Exports::default();
            exports.visit_file(&syntax);
            (exports.signatures, contracts.scan(&path, &syntax)?)
        };
        if callbacks || !signatures.is_empty() {
            report.input(&path, Some(source.as_bytes()), "available");
        }
        for (name, signature) in signatures {
            total += usize::from(!c);
            c_total += usize::from(c);
            let is_candidate = |method: &str| {
                method == name
                    || method
                        .strip_prefix(&name)
                        .is_some_and(|suffix| suffix.starts_with("__"))
            };
            let mut candidates: Vec<_> = methods
                .iter()
                .filter(|(method, _)| is_candidate(method))
                .collect();
            let fixture_only = candidates.is_empty() && !c;
            if fixture_only {
                candidates.extend(
                    test_methods
                        .iter()
                        .filter(|(method, _)| is_candidate(method)),
                );
                fixture_matched.extend(candidates.iter().map(|(method, _)| *method));
            } else {
                production_matched.extend(candidates.iter().map(|(method, _)| *method));
            }
            let result = match candidates.as_slice() {
                [(method, (descriptor, is_static))] => {
                    if matches_signature(&signature, descriptor, *is_static)? {
                        fixture_count += usize::from(fixture_only);
                        None
                    } else {
                        Some(format!(
                            "{method} {descriptor}: native {:?}, receiver {}",
                            signature.types, signature.receiver,
                        ))
                    }
                }
                _ => Some(format!(
                    "{name}: expected one compiled native JVM method, found {}",
                    candidates.len()
                )),
            };
            if let Some(message) = result {
                let unbound = candidates.is_empty() && !c;
                mismatches += usize::from(!unbound);
                report.findings.push(Finding::new(
                    if unbound { "dp-jni-unbound-export" } else { "dp-jni-signature" },
                    if unbound { "Warning" } else { "Error" },
                    if unbound { "P2" } else { "P1" },
                    if unbound { "No JVM caller in this compiled variant; review retained exports separately from callable signature mismatches." } else { "Compiled JVM descriptor differs from the native JNI declaration." },
                    if unbound { "unreviewed" } else { "current" },
                    &message,
                    vec![Location {
                        file: path.to_string_lossy().into_owned(),
                        line: Some(signature.line),
                        column: None,
                    }],
                ));
            }
        }
    }
    if total == 0 {
        return Err("no Rust JNI declarations found".into());
    }
    for (source, declarations, matched) in [
        (jar, &methods, production_matched),
        (fixture.unwrap_or(jar), &test_methods, fixture_matched),
    ] {
        for name in declarations.keys().filter(|name| !matched.contains(*name)) {
            mismatches += 1;
            report.findings.push(Finding::new(
                "dp-jni-signature",
                "Error",
                "P1",
                "A compiled native JVM declaration has no matching JNI export.",
                "current",
                name,
                vec![Location {
                    file: source.to_string_lossy().into_owned(),
                    line: None,
                    column: None,
                }],
            ));
        }
    }
    let unbound = report.findings.len() - mismatches;
    let callback_mismatches = contracts.check_compiled(&javap, &mut report)?;
    report.status = "complete".into();
    report.gate_status = if mismatches > 0 || callback_mismatches > 0 {
        "failed"
    } else {
        "passed"
    }
    .into();
    report.write(report_path)?;
    for finding in &report.findings {
        eprintln!(
            "{}:{} [{}] {}",
            finding.locations[0].file,
            finding.locations[0].line.unwrap_or(0),
            finding.rule,
            finding.message
        );
    }
    println!("JNI contract: {total} Rust exports ({fixture_count} verified test-fixture exports), {c_total} C exports, {mismatches} signature mismatches, {unbound} unbound exports, {callback_mismatches} callback mismatches");
    if mismatches > 0 || callback_mismatches > 0 {
        return Err("JNI signature contract failed".into());
    }
    Ok(())
}

pub(crate) fn check_variants(gradle_args: &[&str]) -> Result<()> {
    let mut preparing = Report::new("jni-contract", Path::new("."));
    preparing.status = "incomplete".into();
    for variant in ["debug", "release"] {
        preparing.write(Path::new(&format!(
            "build/reports/hermes/jni-{variant}.json"
        )))?;
    }
    let result = Command::new("./gradlew")
        .args([
            ":shared:bundleLibCompileToJarDebug",
            ":shared:bundleLibCompileToJarRelease",
            ":shared:compileDebugUnitTestKotlin",
        ])
        .args(gradle_args)
        .status()?;
    if !result.success() {
        preparing.status = "failed".into();
        preparing
            .errors
            .push("Gradle could not compile JNI classes".into());
        for variant in ["debug", "release"] {
            preparing.write(Path::new(&format!(
                "build/reports/hermes/jni-{variant}.json"
            )))?;
        }
        return Err("Gradle could not compile JNI classes".into());
    }
    let mut failures = Vec::new();
    let fixture = Path::new("shared/build/intermediates/built_in_kotlinc/debugUnitTest/compileDebugUnitTestKotlin/classes/run/jianyun/coplay/media/NativeVideoTiming.class");
    for (variant, task) in [("debug", "Debug"), ("release", "Release")] {
        let jar = format!("shared/build/intermediates/compile_library_classes_jar/{variant}/bundleLibCompileToJar{task}/classes.jar");
        if let Err(error) = check_with_fixture(
            Path::new(&jar),
            Path::new(&format!("build/reports/hermes/jni-{variant}.json")),
            Some(fixture),
        ) {
            failures.push(format!("{variant}: {error}"));
        }
    }
    if !failures.is_empty() {
        return Err(failures.join("\n").into());
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn checks_c_export_return_arguments_and_receiver() {
        let exports = c_signatures(
            "JNIEXPORT jbyteArray JNICALL\nJava_example_Native_get(JNIEnv * env, jobject self, jint fd) { }",
        )
        .unwrap();
        let signature = &exports["Java_example_Native_get"];
        assert_eq!(signature.line, 2);
        assert!(matches_signature(signature, "(I)[B", false).unwrap());
        assert!(!matches_signature(signature, "(I)[I", false).unwrap());
        assert!(!matches_signature(signature, "(J)[B", false).unwrap());
        assert!(!matches_signature(signature, "(I)[B", true).unwrap());
        assert!(c_signatures(
            "JNIEXPORT jint JNICALL Java_example_Native_get(void *env, jobject self) { }",
        )
        .is_err());
    }
    #[test]
    fn detects_primitive_array_return_and_receiver_changes() {
        let java = java_methods("public final class example.Native {\n public static native long read(int, byte[]);\n descriptor: (I[B)J\n}").unwrap();
        assert_eq!(
            java["Java_example_Native_read__I_3B"],
            ("(I[B)J".into(), true)
        );
        let desc = descriptors("(I[B[[Ljava/lang/String;)J").unwrap();
        assert_eq!(desc, ["I", "[B", "[[Ljava/lang/String;", "J"]);
        assert!(matches_type("jobjectArray", desc[2]));
        assert!(!matches_type("jlong", desc[0]));
        assert!(!matches_type("jintArray", desc[1]));
        assert!(!matches_type("jint", desc[3]));
        assert_eq!(
            mangle("Native$Inner.read_value"),
            "Native_00024Inner_read_1value"
        );
        let mut exports = Exports::default();
        exports.visit_file(&syn::parse_file("pub unsafe extern \"system\" fn Java_example_Native_read(env: *mut JNIEnv, _: jclass, value: jint, bytes: jbyteArray) -> jlong { 0 }").unwrap());
        assert_eq!(
            exports.signatures["Java_example_Native_read"].types,
            ["jint", "jbyteArray", "jlong"]
        );
    }
}
