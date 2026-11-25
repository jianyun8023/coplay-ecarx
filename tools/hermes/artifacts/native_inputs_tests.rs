use super::*;

struct Fixture {
    root: tempfile::TempDir,
    inputs: PathBuf,
    output: PathBuf,
    digest: String,
}

fn write(root: &Path, path: &str, bytes: impl AsRef<[u8]>) {
    let path = root.join(path);
    fs::create_dir_all(path.parent().unwrap()).unwrap();
    fs::write(path, bytes).unwrap();
}

const NATIVE: &[&str] = &[
    "native/Cargo.toml",
    "native/Cargo.lock",
    "native/rust-toolchain.toml",
    "native/core/Cargo.toml",
    "native/core/build.rs",
    "native/core/src/lib.rs",
    "native/android/Cargo.toml",
    "native/android/src/lib.rs",
    "shared/src/main/jni/speexdsp/mdf.c",
];

impl Fixture {
    fn new() -> Self {
        let root = tempfile::tempdir().unwrap();
        let path = root.path();
        for name in INPUTS.iter().chain(NATIVE) {
            write(path, name, name);
        }
        let inputs = path.join(".native/rust-android");
        let output = path.join("verified");
        let digest = digest(&fingerprints(path).unwrap());
        for abi in ABIS {
            let (class, machine) = abi_elf(abi).unwrap();
            let mut elf = [0; 64];
            elf[..6].copy_from_slice(&[127, 69, 76, 70, class, 1]);
            elf[16..18].copy_from_slice(&3u16.to_le_bytes());
            elf[18..20].copy_from_slice(&machine.to_le_bytes());
            write(&inputs, &format!("{abi}/{LIBRARY}"), elf);
            stamp(path, &inputs, abi, &digest).unwrap();
        }
        Self {
            root,
            inputs,
            output,
            digest,
        }
    }

    fn verify(&self) -> Result<()> {
        verify(self.root.path(), &self.inputs, &ABIS)
    }

    fn expect(&self, message: &str) {
        let error = self.verify().unwrap_err().to_string();
        assert!(
            error.contains(message),
            "{error:?} should contain {message:?}"
        );
    }

    fn library(&self, abi: &str) -> PathBuf {
        self.inputs.join(abi).join(LIBRARY)
    }
}

#[test]
fn rejects_options_that_would_be_ignored_by_the_selected_command() {
    let f = Fixture::new();
    for (command, ignored) in [("verify", "--abi"), ("fingerprint", "--inputs")] {
        let error = run_inner(
            command,
            &[
                "--root",
                f.root.path().to_str().unwrap(),
                ignored,
                "arm64-v8a",
            ],
        )
        .unwrap_err()
        .to_string();
        assert!(
            error.contains(&format!("invalid option {ignored}")),
            "{error}"
        );
    }
}

#[test]
fn stages_verified_libraries_and_keeps_previous_stage_when_a_receipt_or_library_is_missing() {
    let f = Fixture::new();
    for abi in ABIS {
        let directory = format!("shared/src/main/jniLibs/{abi}");
        write(
            f.root.path(),
            &format!("{directory}/{LIBRARY}"),
            "stale Rust",
        );
        write(
            f.root.path(),
            &format!("{directory}/libplatform.so"),
            "C prebuilt",
        );
    }
    stage(f.root.path(), &f.inputs, &f.output, &ABIS).unwrap();
    for abi in ABIS {
        assert_eq!(
            fs::read(f.output.join(abi).join(LIBRARY)).unwrap(),
            fs::read(f.library(abi)).unwrap()
        );
        assert_eq!(
            fs::read(f.output.join(abi).join("libplatform.so")).unwrap(),
            b"C prebuilt"
        );
    }
    stage(f.root.path(), &f.inputs, &f.output, &["arm64-v8a"]).unwrap();
    assert!(!f.output.join("x86_64").exists());
    let library = f.library("x86_64");
    let bytes = fs::read(&library).unwrap();
    fs::remove_file(&library).unwrap();
    assert!(f.verify().is_err());
    fs::write(library, bytes).unwrap();
    fs::remove_file(f.inputs.join("arm64-v8a/provenance.json")).unwrap();
    f.expect("provenance.json");
    assert!(stage(f.root.path(), &f.inputs, &f.output, &ABIS).is_err());
    assert!(f.output.join("arm64-v8a").join(LIBRARY).exists());
}

#[test]
fn content_changes_additions_and_deletions_invalidate_receipts_in_source_archives() {
    let f = Fixture::new();
    let root = f.root.path();
    assert!(!root.join(".git").exists());
    for path in INPUTS.iter().chain(NATIVE) {
        write(root, path, "different bytes");
        assert_ne!(digest(&fingerprints(root).unwrap()), f.digest);
        f.expect(&format!("{path} [changed]"));
        write(root, path, path);
    }
    for path in [
        "native/core/src/new.rs",
        "native/android/src/new.rs",
        "native/.cargo/config.toml",
    ] {
        write(root, path, "new");
        f.expect(&format!("{path} [added]"));
        fs::remove_file(root.join(path)).unwrap();
    }
    for path in ["native/core/src/lib.rs", "native/android/src/lib.rs"] {
        fs::remove_file(root.join(path)).unwrap();
        f.expect(&format!("{path} [removed]"));
        write(root, path, path);
    }
    for path in [
        "native/target/output",
        "native/core/target/debug/output",
        "native/android/target/debug/output",
        "native/core/.DS_Store",
        "native/core/Thumbs.db",
        "native/core/helper.pyc",
        "native/core/helper.pyo",
        "native/core/.lib.rs.swo",
        "native/core/.lib.rs.swp",
        "native/core/lib.rs~",
        "native/core/__pycache__/helper.pyc",
        "native/core/.git/index",
    ] {
        write(root, path, "generated");
        assert_eq!(digest(&fingerprints(root).unwrap()), f.digest, "{path}");
    }
    f.verify().unwrap();
}

#[test]
fn rejects_wrong_abi_non_shared_elf_tampering_and_inconsistent_receipts() {
    let f = Fixture::new();
    let root = f.root.path();
    let x86 = f.library("x86_64");
    let original = fs::read(&x86).unwrap();
    fs::copy(f.library("arm64-v8a"), &x86).unwrap();
    assert!(stamp(root, &f.inputs, "x86_64", &f.digest)
        .unwrap_err()
        .to_string()
        .contains("wrong ELF"));
    fs::write(&x86, original).unwrap();
    for abi in ABIS {
        let library = f.library(abi);
        for kind in [0, 1, 2] {
            let mut bytes = fs::read(&library).unwrap();
            bytes[16] = kind;
            fs::write(&library, bytes).unwrap();
            assert!(stamp(root, &f.inputs, abi, &f.digest)
                .unwrap_err()
                .to_string()
                .contains("ET_DYN"));
            let valid_hash =
                receipt(&fingerprints(root).unwrap(), &f.digest, abi, &library).unwrap();
            fs::write(
                f.inputs.join(abi).join("provenance.json"),
                serde_json::to_vec(&valid_hash).unwrap(),
            )
            .unwrap();
            assert!(verify(root, &f.inputs, &[abi])
                .unwrap_err()
                .to_string()
                .contains("ET_DYN"));
        }
    }
    let clean = Fixture::new();
    let path = clean.inputs.join("arm64-v8a/provenance.json");
    let mut receipt: Receipt = serde_json::from_slice(&fs::read(&path).unwrap()).unwrap();
    receipt.schema = 1;
    fs::write(&path, serde_json::to_vec(&receipt).unwrap()).unwrap();
    clean.expect("unsupported or invalid Rust provenance metadata");
    receipt.schema = 2;
    receipt
        .source_files
        .insert("native/core/src/lib.rs".into(), "0".repeat(64));
    fs::write(&path, serde_json::to_vec(&receipt).unwrap()).unwrap();
    clean.expect("inconsistent Rust provenance metadata");
    receipt.source_files = fingerprints(clean.root.path())
        .unwrap()
        .into_iter()
        .map(|(name, digest)| (name, hex(digest)))
        .collect();
    fs::write(&path, serde_json::to_vec(&receipt).unwrap()).unwrap();
    let mut bytes = fs::read(clean.library("armeabi-v7a")).unwrap();
    bytes.push(1);
    fs::write(clean.library("armeabi-v7a"), bytes).unwrap();
    clean.expect("armeabi-v7a: Rust library bytes do not match");
}

#[test]
fn changing_inputs_during_compilation_or_rebuilding_one_abi_cannot_bless_other_abis() {
    let f = Fixture::new();
    let root = f.root.path();
    write(root, "native/core/src/lib.rs", "new build input");
    assert!(stamp(root, &f.inputs, "arm64-v8a", &f.digest)
        .unwrap_err()
        .to_string()
        .contains("during compilation"));
    stamp(
        root,
        &f.inputs,
        "arm64-v8a",
        &digest(&fingerprints(root).unwrap()),
    )
    .unwrap();
    verify(root, &f.inputs, &["arm64-v8a"]).unwrap();
    f.expect("armeabi-v7a: Rust source inputs changed");
}
