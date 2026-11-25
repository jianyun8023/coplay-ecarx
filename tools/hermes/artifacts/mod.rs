pub(super) mod native_inputs;

use crate::{source::packaged_credential, Result};
use std::{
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
];

fn verify_archive<R: Read + Seek>(
    archive: &mut ZipArchive<R>,
    abi: &str,
    class: u8,
    machine: u16,
    public: bool,
) -> Result<()> {
    let library = format!("lib/{abi}/libcarplay_media.so");
    let mut found = false;
    for position in 0..archive.len() {
        let mut entry = archive.by_index(position)?;
        let name = entry.name()?.into_owned();
        if public && packaged_credential(Path::new(&name)) {
            return Err(format!("public APK contains credential entry: {name}").into());
        }
        if !entry.is_dir() && name.starts_with("lib/") && name.split('/').nth(1) != Some(abi) {
            return Err(format!("expected only lib/{abi}/, found {name}").into());
        }
        if name == library {
            let mut elf = [0; 20];
            entry.read_exact(&mut elf)?;
            if found
                || elf[..6] != [0x7f, b'E', b'L', b'F', class, 1]
                || u16::from_le_bytes([elf[16], elf[17]]) != 3
                || u16::from_le_bytes([elf[18], elf[19]]) != machine
            {
                return Err(format!(
                    "{name}: duplicate entry or unexpected ELF shared library for {abi}"
                )
                .into());
            }
            found = true;
        }
    }
    if !found {
        return Err(format!("missing {library}").into());
    }
    Ok(())
}

fn abi_elf(abi: &str) -> Result<(u8, u16)> {
    Ok(match abi {
        "arm64-v8a" => (2, 183),
        "armeabi-v7a" => (1, 40),
        "x86_64" => (2, 62),
        _ => return Err(format!("unsupported ABI: {abi}").into()),
    })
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
        for (entry, source) in LICENSES {
            let mut bytes = Vec::new();
            archive
                .by_name(&format!("assets/licenses/{entry}"))?
                .read_to_end(&mut bytes)?;
            if bytes != fs::read(source)? {
                return Err(format!(
                    "{}: license asset differs from {source}: {entry}",
                    apk.display()
                )
                .into());
            }
        }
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
