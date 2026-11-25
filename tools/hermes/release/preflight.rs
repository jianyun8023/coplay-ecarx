use crate::{artifacts, report, Result};
use regex::Regex;
use serde::Deserialize;
use std::{
    collections::{BTreeMap, BTreeSet},
    env, fs,
    path::Path,
    process::{Command, Stdio},
};

pub(crate) fn apk(abi: &str, path: &Path) -> Result<String> {
    artifacts::abi_elf(abi)?;
    let sdk = env::var("ANDROID_HOME")?;
    let version = env::var("COPLAY_BUILD_TOOLS_VERSION")?;
    let bin = Path::new(&sdk).join("build-tools").join(version);
    let signature = Command::new(bin.join("apksigner"))
        .args(["verify", "--min-sdk-version", "28"])
        .arg(path)
        .stdout(Stdio::inherit())
        .stderr(Stdio::inherit())
        .status()?;
    if !signature.success() {
        return Err(format!("{}: APK signature verification failed", path.display()).into());
    }
    let result = Command::new(bin.join("aapt2"))
        .args(["dump", "badging"])
        .arg(path)
        .output()?;
    if !result.status.success() {
        return Err(format!("aapt2 failed: {}", String::from_utf8_lossy(&result.stderr)).into());
    }
    let tag = identity(
        &String::from_utf8(result.stdout)?,
        abi,
        path.file_name()
            .and_then(|s| s.to_str())
            .ok_or("invalid APK name")?,
    )?;
    artifacts::check_apk("public", abi, path)?;
    Ok(tag)
}

fn identity(badging: &str, abi: &str, filename: &str) -> Result<String> {
    let pattern = Regex::new(r"(?m)^package: name='([^']+)' versionCode='([0-9]+)'")?;
    let fields = pattern
        .captures(badging)
        .ok_or("missing APK package/versionCode")?;
    if &fields[1] != "run.jianyun.coplay" {
        return Err(format!("unexpected applicationId: {}", &fields[1]).into());
    }
    let tag = format!("v{}", &fields[2]);
    if filename != format!("CoPlay-{tag}-{abi}-release.apk") {
        return Err(format!("{filename}: expected CoPlay-{tag}-{abi}-release.apk").into());
    }
    Ok(tag)
}

#[derive(Deserialize)]
struct Manifest {
    tag: String,
    apk: String,
    apks: BTreeMap<String, String>,
    notes: String,
}

pub(crate) fn verify(tag: &str, directory: &Path) -> Result<()> {
    crate::source::check()?;
    crate::source::check_licenses()?;
    if !Command::new("mise")
        .args(["run", "native:prebuilt"])
        .status()?
        .success()
    {
        return Err("prebuilt native verification failed".into());
    }
    let manifest: Manifest =
        serde_json::from_slice(&fs::read(directory.join("coplay-update.json"))?)?;
    if manifest.tag != tag {
        return Err(format!("manifest tag {} differs from {tag}", manifest.tag).into());
    }
    let default = manifest
        .apks
        .iter()
        .find(|(_, name)| *name == &manifest.apk)
        .map(|(abi, _)| abi.as_str())
        .ok_or("default APK missing from ABI map")?;
    let abis = manifest.apks.keys().cloned().collect::<Vec<_>>().join(" ");
    let expected = super::manifest(tag, default, &abis, &manifest.notes)?;
    if expected
        .apks
        .iter()
        .any(|(abi, name)| manifest.apks.get(*abi) != Some(name))
    {
        return Err("manifest APK filenames do not match tag and ABI".into());
    }
    let mut required = BTreeSet::from([
        "CoPlay-licenses.zip".to_owned(),
        "CoPlay-source.tar.gz".into(),
        "SOURCE-REVISION.txt".into(),
        "coplay-update.json".into(),
        format!("CoPlay-{tag}-mapping.txt"),
    ]);
    for (abi, name) in &manifest.apks {
        if apk(abi, &directory.join(name))? != tag {
            return Err(format!("{name}: version mismatch with {tag}").into());
        }
        required.insert(name.clone());
    }
    verify_hashes(directory, &required)?;
    println!(
        "release preflight: {tag}, {} ABI(s), {} hashed artifacts",
        manifest.apks.len(),
        required.len()
    );
    Ok(())
}

fn verify_hashes(directory: &Path, required: &BTreeSet<String>) -> Result<()> {
    let mut seen = BTreeSet::new();
    for row in fs::read_to_string(directory.join("SHA256SUMS.txt"))?.lines() {
        let (hash, file) = row.split_once(' ').ok_or("invalid SHA256SUMS row")?;
        let file = file.trim_start_matches([' ', '*']);
        if Path::new(file).file_name().and_then(|s| s.to_str()) != Some(file)
            || !seen.insert(file.to_owned())
        {
            return Err(format!("invalid or duplicate release artifact: {file}").into());
        }
        let bytes = fs::read(directory.join(file))?;
        if bytes.is_empty() || report::hash(&bytes) != hash {
            return Err(format!("{file}: empty artifact or SHA256 mismatch").into());
        }
    }
    if !required.is_subset(&seen) {
        return Err(format!(
            "SHA256SUMS missing artifacts: {:?}",
            required.difference(&seen).collect::<Vec<_>>()
        )
        .into());
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn release_identity_and_hashes_reject_drift() {
        let badging = "package: name='run.jianyun.coplay' versionCode='155' versionName='1'";
        assert_eq!(
            identity(badging, "arm64-v8a", "CoPlay-v155-arm64-v8a-release.apk").unwrap(),
            "v155"
        );
        assert!(identity(badging, "arm64-v8a", "CoPlay-v154-arm64-v8a-release.apk").is_err());
        assert!(identity(
            &badging.replace("run.jianyun.coplay", "other"),
            "arm64-v8a",
            "CoPlay-v155-arm64-v8a-release.apk"
        )
        .is_err());
        let temp = tempfile::tempdir().unwrap();
        fs::write(temp.path().join("mapping.txt"), "data").unwrap();
        let required = BTreeSet::from(["mapping.txt".into()]);
        fs::write(
            temp.path().join("SHA256SUMS.txt"),
            format!("{}  mapping.txt\n", report::hash(b"data")),
        )
        .unwrap();
        verify_hashes(temp.path(), &required).unwrap();
        fs::write(temp.path().join("mapping.txt"), "changed").unwrap();
        assert!(verify_hashes(temp.path(), &required).is_err());
        assert!(verify_hashes(temp.path(), &BTreeSet::from(["missing".into()])).is_err());
    }
}
