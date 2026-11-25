use super::abi_elf;
use crate::Result;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::{
    collections::{BTreeMap, BTreeSet},
    fs::{self, File},
    io::Read,
    path::{Path, PathBuf},
};

const ABIS: [&str; 3] = ["arm64-v8a", "armeabi-v7a", "x86_64"];
const LIBRARY: &str = "libcarplay_media.so";
const INPUTS: [&str; 8] = [
    "scripts/check_rust_android_native.sh",
    "tools/hermes/artifacts/mod.rs",
    "tools/hermes/artifacts/native_inputs.rs",
    "tools/hermes/Cargo.toml",
    "tools/hermes/Cargo.lock",
    "shared/rust-android-inputs.gradle",
    "shared/src/main/jni/speex_echo.c",
    "shared/src/main/jni/speex_echo.h",
];

type Fingerprints = BTreeMap<String, [u8; 32]>;

fn collect(
    root: &Path,
    directory: &Path,
    ignore_output: bool,
    result: &mut Fingerprints,
) -> Result<()> {
    for entry in fs::read_dir(root.join(directory))? {
        let entry = entry?;
        let name = entry.file_name();
        let path = directory.join(&name);
        let kind = entry.file_type()?;
        if ignore_output
            && matches!(
                name.to_str(),
                Some("target" | ".git" | "__pycache__" | ".DS_Store" | "Thumbs.db")
            )
        {
            continue;
        }
        if kind.is_dir() {
            collect(root, &path, ignore_output, result)?;
        } else if (kind.is_file() || (kind.is_symlink() && entry.path().is_file()))
            && !(ignore_output
                && (matches!(
                    path.extension().and_then(|ext| ext.to_str()),
                    Some("pyc" | "pyo" | "swp" | "swo")
                ) || name.to_string_lossy().ends_with('~')))
        {
            let name = path.to_str().ok_or("Rust build input path is not UTF-8")?;
            result.insert(name.into(), Sha256::digest(fs::read(entry.path())?).into());
        }
    }
    Ok(())
}

fn fingerprints(root: &Path) -> Result<Fingerprints> {
    let mut files = BTreeMap::new();
    collect(root, Path::new("native"), true, &mut files)?;
    collect(
        root,
        Path::new("shared/src/main/jni/speexdsp"),
        false,
        &mut files,
    )?;
    for path in INPUTS {
        files.insert(
            path.into(),
            Sha256::digest(fs::read(root.join(path))?).into(),
        );
    }
    Ok(files)
}

fn digest(files: &Fingerprints) -> String {
    let mut hasher = Sha256::new();
    for (path, checksum) in files {
        hasher.update(path);
        hasher.update([0]);
        hasher.update(checksum);
    }
    format!("{:x}", hasher.finalize())
}

fn hex(bytes: [u8; 32]) -> String {
    bytes.iter().map(|byte| format!("{byte:02x}")).collect()
}

fn check_elf(path: &Path, abi: &str) -> Result<()> {
    let (class, machine) = abi_elf(abi)?;
    let mut header = [0; 20];
    if File::open(path)?.read_exact(&mut header).is_err()
        || header[..6] != [0x7f, b'E', b'L', b'F', class, 1]
        || u16::from_le_bytes([header[18], header[19]]) != machine
    {
        return Err(format!(
            "{abi}: missing or wrong ELF architecture: {}",
            path.display()
        )
        .into());
    }
    if u16::from_le_bytes([header[16], header[17]]) != 3 {
        return Err(format!(
            "{abi}: ELF is not an ET_DYN shared library: {}",
            path.display()
        )
        .into());
    }
    Ok(())
}

#[derive(Debug, PartialEq, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct Receipt {
    schema: u8,
    abi: String,
    source_sha256: String,
    source_files: BTreeMap<String, String>,
    library_sha256: String,
}

fn receipt(files: &Fingerprints, source: &str, abi: &str, library: &Path) -> Result<Receipt> {
    Ok(Receipt {
        schema: 2,
        abi: abi.into(),
        source_sha256: source.into(),
        source_files: files
            .iter()
            .map(|(path, checksum)| (path.clone(), hex(*checksum)))
            .collect(),
        library_sha256: format!("{:x}", Sha256::digest(fs::read(library)?)),
    })
}

fn stamp(root: &Path, inputs: &Path, abi: &str, source: &str) -> Result<()> {
    let files = fingerprints(root)?;
    if digest(&files) != source {
        return Err(
            "Rust build inputs changed during compilation; rebuild from a stable source tree"
                .into(),
        );
    }
    let library = inputs.join(abi).join(LIBRARY);
    check_elf(&library, abi)?;
    let mut bytes = serde_json::to_vec(&receipt(&files, source, abi, &library)?)?;
    bytes.push(b'\n');
    fs::write(inputs.join(abi).join("provenance.json"), bytes)?;
    Ok(())
}

fn verify(root: &Path, inputs: &Path, abis: &[&str]) -> Result<()> {
    if abis.is_empty() {
        return Err("no Rust Android ABIs selected".into());
    }
    let files = fingerprints(root)?;
    let source = digest(&files);
    for abi in abis {
        abi_elf(abi)?;
        let directory = inputs.join(abi);
        let library = directory.join(LIBRARY);
        let metadata = directory.join("provenance.json");
        let bytes =
            fs::read(&metadata).map_err(|error| format!("{}: {error}", metadata.display()))?;
        let received: Receipt = serde_json::from_slice(&bytes).map_err(|error| {
            format!("{abi}: unsupported or invalid Rust provenance metadata: {error}")
        })?;
        if received.schema != 2 || received.abi != *abi {
            return Err(format!("{abi}: unsupported or invalid Rust provenance metadata").into());
        }
        if received.source_sha256 != source {
            let paths: BTreeSet<_> = received.source_files.keys().chain(files.keys()).collect();
            let difference = paths
                .into_iter()
                .find_map(|path| {
                    let old = received.source_files.get(path);
                    let new = files.get(path).copied().map(hex);
                    if old == new.as_ref() {
                        return None;
                    }
                    let change = if old.is_none() {
                        "added"
                    } else if new.is_none() {
                        "removed"
                    } else {
                        "changed"
                    };
                    Some(format!(" (first difference: {path} [{change}])"))
                })
                .unwrap_or_default();
            return Err(format!("{abi}: Rust source inputs changed{difference}").into());
        }
        let expected = receipt(&files, &source, abi, &library)?;
        if received.library_sha256 != expected.library_sha256 {
            return Err(format!(
                "{abi}: Rust library bytes do not match provenance receipt: {}",
                library.display()
            )
            .into());
        }
        if received != expected {
            return Err(format!("{abi}: inconsistent Rust provenance metadata").into());
        }
        check_elf(&library, abi)?;
    }
    Ok(())
}

fn stage(root: &Path, inputs: &Path, output: &Path, abis: &[&str]) -> Result<()> {
    verify(root, inputs, abis)?;
    if output.exists() {
        fs::remove_dir_all(output)?;
    }
    for abi in abis {
        let target = output.join(abi);
        fs::create_dir_all(&target)?;
        let checked_in = root.join("shared/src/main/jniLibs").join(abi);
        if checked_in.is_dir() {
            for item in fs::read_dir(&checked_in)? {
                let item = item?;
                if item.file_name() != LIBRARY
                    && item.path().extension().is_some_and(|ext| ext == "so")
                {
                    fs::copy(item.path(), target.join(item.file_name()))?;
                }
            }
        }
        fs::copy(inputs.join(abi).join(LIBRARY), target.join(LIBRARY))?;
    }
    Ok(())
}

fn run_inner(command: &str, args: &[&str]) -> Result<()> {
    let mut options = BTreeMap::new();
    let mut pairs = args.chunks_exact(2);
    for pair in &mut pairs {
        let allowed = pair[0] == "--root"
            || match command {
                "stamp" => matches!(pair[0], "--inputs" | "--abi" | "--source"),
                "verify" => matches!(pair[0], "--inputs" | "--abis"),
                "stage" => matches!(pair[0], "--inputs" | "--abis" | "--output"),
                _ => false,
            };
        if !allowed || options.insert(pair[0], pair[1]).is_some() {
            return Err(format!("invalid option {}", pair[0]).into());
        }
    }
    if !pairs.remainder().is_empty() {
        return Err("missing option value".into());
    }
    let required = |key| {
        options
            .get(key)
            .copied()
            .ok_or_else(|| format!("{command} requires {key}"))
    };
    let root = options
        .get("--root")
        .map(PathBuf::from)
        .unwrap_or(std::env::current_dir()?);
    let inputs = options
        .get("--inputs")
        .map(PathBuf::from)
        .unwrap_or_else(|| root.join(".native/rust-android"));
    let abis = options
        .get("--abis")
        .map(|abis| {
            abis.split(',')
                .map(str::trim)
                .filter(|abi| !abi.is_empty())
                .collect()
        })
        .unwrap_or_else(|| ABIS.to_vec());
    match command {
        "fingerprint" => println!("{}", digest(&fingerprints(&root)?)),
        "stamp" => stamp(&root, &inputs, required("--abi")?, required("--source")?)?,
        "verify" => verify(&root, &inputs, &abis)?,
        "stage" => stage(&root, &inputs, Path::new(required("--output")?), &abis)?,
        _ => return Err(format!("unsupported native-inputs command: {command}").into()),
    }
    Ok(())
}

pub(crate) fn run(command: &str, args: &[&str]) -> Result<()> {
    run_inner(command, args).map_err(|error|
        format!("Invalid Rust Android inputs: {error}. Run scripts/check_rust_android_native.sh for the affected ABI(s), then retry Gradle.").into())
}

#[cfg(test)]
#[path = "native_inputs_tests.rs"]
mod tests;
