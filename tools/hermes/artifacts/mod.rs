pub(super) mod native_inputs;

use crate::{source::packaged_credential, Result};
use std::{
    collections::{BTreeMap, BTreeSet},
    fs::{self, File},
    io::{Read, Seek},
    path::Path,
};
use zip::ZipArchive;

const LICENSES: &[(&str, &str)] = &[
    ("GPL-3.0.txt", "LICENSE"),
    ("AGPL-3.0.txt", "docs/licenses/DiAuto-AGPL-3.0.txt"),
    ("NOTICE.md", "NOTICE.md"),
    ("THIRD_PARTY_NOTICES.md", "docs/THIRD_PARTY_NOTICES.md"),
    ("SOURCE.txt", "docs/licenses/SOURCE.txt"),
    (
        "CoPlay-Commercial.txt",
        "docs/licenses/CoPlay-Commercial.txt",
    ),
    ("NATIVE-NOTICE.md", "shared/src/main/jniLibs/NOTICE.md"),
    (
        "SpeexDSP-COPYING.txt",
        "shared/src/main/jni/speexdsp/COPYING",
    ),
    (
        "Concentus-LICENSE.txt",
        "shared/src/testCore/java/org/concentus/LICENSE",
    ),
];

fn verify_archive<R: Read + Seek>(
    archive: &mut ZipArchive<R>,
    abi: &str,
    class: u8,
    machine: u16,
    public: bool,
) -> Result<()> {
    let library = format!("lib/{abi}/libcarplay_media.so");
    let mut libraries = BTreeSet::new();
    for position in 0..archive.len() {
        let mut entry = archive.by_index(position)?;
        let name = entry.name()?.into_owned();
        if public && packaged_credential(Path::new(&name)) {
            return Err(format!("public APK contains credential entry: {name}").into());
        }
        if !entry.is_dir() && name.starts_with("lib/") && name.split('/').nth(1) != Some(abi) {
            return Err(format!("expected only lib/{abi}/, found {name}").into());
        }
        if !entry.is_dir() && name.starts_with("lib/") && name.ends_with(".so") {
            let mut elf = [0; 20];
            entry
                .read_exact(&mut elf)
                .map_err(|error| format!("{name}: invalid ELF header: {error}"))?;
            if !libraries.insert(name.clone())
                || elf[..6] != [0x7f, b'E', b'L', b'F', class, 1]
                || u16::from_le_bytes([elf[16], elf[17]]) != 3
                || u16::from_le_bytes([elf[18], elf[19]]) != machine
            {
                return Err(format!(
                    "{name}: duplicate entry or unexpected ELF shared library for {abi}"
                )
                .into());
            }
        }
    }
    if !libraries.contains(&library) {
        return Err(format!("missing {library}").into());
    }
    Ok(())
}

pub(crate) fn abi_elf(abi: &str) -> Result<(u8, u16)> {
    Ok(match abi {
        "arm64-v8a" => (2, 183),
        "armeabi-v7a" => (1, 40),
        "x86_64" => (2, 62),
        _ => return Err(format!("unsupported ABI: {abi}").into()),
    })
}

fn verify_licenses<R: Read + Seek>(archive: &mut ZipArchive<R>, root: &Path) -> Result<()> {
    let mut sources: BTreeMap<_, _> = LICENSES
        .iter()
        .map(|(entry, source)| ((*entry).to_owned(), root.join(source)))
        .collect();
    let dependencies = root.join("docs/licenses/dependencies");
    let mut directories = vec![dependencies.clone()];
    while let Some(directory) = directories.pop() {
        for item in fs::read_dir(directory)? {
            let path = item?.path();
            if path.is_dir() {
                directories.push(path);
            } else if path.is_file() {
                sources.insert(
                    path.strip_prefix(&dependencies)?
                        .to_string_lossy()
                        .into_owned(),
                    path,
                );
            }
        }
    }
    for (entry, source) in sources {
        let mut bytes = Vec::new();
        archive
            .by_name(&format!("assets/licenses/{entry}"))
            .map_err(|error| format!("license asset {entry}: {error}"))?
            .read_to_end(&mut bytes)?;
        let expected =
            fs::read(&source).map_err(|error| format!("{}: {error}", source.display()))?;
        if bytes != expected {
            return Err(format!("license asset differs from {}: {entry}", source.display()).into());
        }
    }
    Ok(())
}

pub(super) fn check_apk(profile: &str, abi: &str, apk: &Path) -> Result<()> {
    let (class, machine) = abi_elf(abi)?;
    let public = match profile {
        "debug" => false,
        "public" => true,
        _ => return Err(format!("unsupported artifact profile: {profile}").into()),
    };
    let mut archive = ZipArchive::new(File::open(apk)?)?;
    verify_archive(&mut archive, abi, class, machine, public)
        .map_err(|error| format!("{}: {error}", apk.display()))?;
    if public {
        verify_licenses(&mut archive, Path::new("."))
            .map_err(|error| format!("{}: {error}", apk.display()))?;
    }
    println!("verified {} ({profile}, {abi})", apk.display());
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::{Cursor, Write};
    use zip::{write::SimpleFileOptions, ZipWriter};

    #[test]
    fn every_packaged_shared_library_requires_the_selected_elf_abi() {
        for (abi, class, machine) in [
            ("arm64-v8a", 2, 183u16),
            ("armeabi-v7a", 1, 40),
            ("x86_64", 2, 62),
        ] {
            let mut elf = [0u8; 20];
            elf[..6].copy_from_slice(&[0x7f, b'E', b'L', b'F', class, 1]);
            elf[16] = 3;
            elf[18..20].copy_from_slice(&machine.to_le_bytes());
            let mut wrong = elf;
            wrong[18] = 0;
            for (helper, valid) in [
                (&elf[..], true),
                (&wrong[..], false),
                (&b"not an ELF"[..], false),
            ] {
                let mut writer = ZipWriter::new(Cursor::new(Vec::new()));
                for (name, bytes) in [("libcarplay_media.so", &elf[..]), ("libhelper.so", helper)] {
                    writer
                        .start_file(format!("lib/{abi}/{name}"), SimpleFileOptions::default())
                        .unwrap();
                    writer.write_all(bytes).unwrap();
                }
                let mut archive = ZipArchive::new(writer.finish().unwrap()).unwrap();
                let result = verify_archive(&mut archive, abi, class, machine, false);
                assert_eq!(result.is_ok(), valid);
                if let Err(error) = result {
                    assert!(error.to_string().contains("libhelper.so"));
                }
            }
        }
    }

    #[test]
    fn public_apk_requires_current_native_and_dependency_license_assets() {
        let root = tempfile::tempdir().unwrap();
        let mut entries: Vec<_> = LICENSES
            .iter()
            .map(|(entry, source)| (*entry, *source))
            .collect();
        entries.extend([
            (
                "dependency.txt",
                "docs/licenses/dependencies/dependency.txt",
            ),
            ("nested/NOTICE", "docs/licenses/dependencies/nested/NOTICE"),
        ]);
        for (_, source) in &entries {
            let path = root.path().join(source);
            fs::create_dir_all(path.parent().unwrap()).unwrap();
            fs::write(path, source).unwrap();
        }
        for changed in [
            "",
            "GPL-3.0.txt",
            "NATIVE-NOTICE.md",
            "SpeexDSP-COPYING.txt",
            "Concentus-LICENSE.txt",
            "dependency.txt",
            "nested/NOTICE",
        ] {
            for missing in [false, true] {
                let mut writer = ZipWriter::new(Cursor::new(Vec::new()));
                for (entry, source) in &entries {
                    if *entry == changed && missing {
                        continue;
                    }
                    writer
                        .start_file(
                            format!("assets/licenses/{entry}"),
                            SimpleFileOptions::default(),
                        )
                        .unwrap();
                    writer
                        .write_all(if *entry == changed {
                            b"stale"
                        } else {
                            source.as_bytes()
                        })
                        .unwrap();
                }
                let mut archive = ZipArchive::new(writer.finish().unwrap()).unwrap();
                let result = verify_licenses(&mut archive, root.path());
                assert_eq!(
                    result.is_ok(),
                    changed.is_empty(),
                    "{changed}, missing={missing}: {result:?}"
                );
                if let Err(error) = result {
                    assert!(error.to_string().contains(changed), "{error}");
                }
            }
        }
    }

    #[test]
    fn checks_abi_elf_and_public_credentials() {
        let mut elf = [0; 20];
        elf[..6].copy_from_slice(b"\x7fELF\x02\x01");
        elf[16] = 3;
        elf[18] = 183;
        for (extra, machine, public, expected) in [
            (None, 183, true, true),
            (None, 40, true, false),
            (Some("lib/x86_64/extra.so"), 183, false, false),
            (Some("assets/offline-mfi/asset.bin"), 183, true, false),
            (Some("assets/offline-mfi/asset.bin"), 183, false, true),
        ] {
            let mut writer = ZipWriter::new(Cursor::new(Vec::new()));
            writer
                .start_file(
                    "lib/arm64-v8a/libcarplay_media.so",
                    SimpleFileOptions::default(),
                )
                .unwrap();
            writer.write_all(&elf).unwrap();
            if let Some(name) = extra {
                writer
                    .start_file(name, SimpleFileOptions::default())
                    .unwrap();
            }
            let mut archive = ZipArchive::new(writer.finish().unwrap()).unwrap();
            assert_eq!(
                verify_archive(&mut archive, "arm64-v8a", 2, machine, public).is_ok(),
                expected
            );
        }
    }
}
