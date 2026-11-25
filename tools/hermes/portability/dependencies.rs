use crate::Result;
use serde::Deserialize;
use std::{
    collections::{BTreeSet, HashMap, HashSet},
    path::Path,
    process::Command,
};

#[derive(Deserialize)]
struct Metadata {
    packages: Vec<Package>,
    resolve: Resolve,
}

#[derive(Deserialize)]
struct Package {
    id: String,
    name: String,
}

#[derive(Deserialize)]
struct Resolve {
    nodes: Vec<Node>,
}

#[derive(Deserialize)]
struct Node {
    id: String,
    deps: Vec<Edge>,
}

#[derive(Deserialize)]
struct Edge {
    pkg: String,
    dep_kinds: Vec<Kind>,
}

#[derive(Deserialize)]
struct Kind {
    kind: Option<String>,
}

fn forbidden_edges(metadata: &Metadata) -> Result<(usize, BTreeSet<String>)> {
    let names: HashMap<_, _> = metadata
        .packages
        .iter()
        .map(|p| (p.id.as_str(), p.name.as_str()))
        .collect();
    let nodes: HashMap<_, _> = metadata
        .resolve
        .nodes
        .iter()
        .map(|n| (n.id.as_str(), &n.deps))
        .collect();
    let core = metadata
        .packages
        .iter()
        .find(|p| p.name == "carplay-core")
        .ok_or("missing carplay-core in Cargo metadata")?
        .id
        .as_str();
    let mut seen = HashSet::new();
    let mut hits = BTreeSet::new();
    let mut pending = vec![core];
    while let Some(id) = pending.pop() {
        if !seen.insert(id) {
            continue;
        }
        for edge in nodes[id] {
            if !edge.dep_kinds.is_empty()
                && edge
                    .dep_kinds
                    .iter()
                    .all(|kind| matches!(kind.kind.as_deref(), Some("dev" | "build")))
            {
                continue;
            }
            let name = names[edge.pkg.as_str()];
            if matches!(name, "jni" | "jni-sys" | "carplay-android")
                || (id == core && name == "libc")
            {
                hits.insert(format!("{} -> {name}", names[id]));
            }
            pending.push(edge.pkg.as_str());
        }
    }
    Ok((seen.len(), hits))
}

fn read_metadata(manifest: &Path) -> Result<Metadata> {
    let result = Command::new("cargo")
        .args([
            "metadata",
            "--format-version",
            "1",
            "--locked",
            "--all-features",
            "--manifest-path",
        ])
        .arg(manifest)
        .output()?;
    if !result.status.success() {
        return Err(format!(
            "Cargo metadata failed: {}",
            String::from_utf8_lossy(&result.stderr)
        )
        .into());
    }
    Ok(serde_json::from_slice(&result.stdout)?)
}

pub(super) fn check() -> Result<()> {
    let metadata = read_metadata(Path::new("native/Cargo.toml"))?;
    let (size, hits) = forbidden_edges(&metadata)?;
    if !hits.is_empty() {
        return Err(format!(
            "move JNI, Android and direct libc dependencies out of carplay-core:\n{}",
            hits.into_iter().collect::<Vec<_>>().join("\n")
        )
        .into());
    }
    println!("portability: carplay-core dependency closure clean ({size} packages)");
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;

    #[test]
    fn resolves_optional_renamed_dependencies_from_cargo() {
        let dir = tempfile::tempdir().unwrap();
        let manifest = dir.path().join("Cargo.toml");
        for (path, content) in [
            ("Cargo.toml", "[package]\nname = \"carplay-core\"\nversion = \"0.1.0\"\n[dependencies]\nbridge = { package = \"jni\", path = \"fixture-jni\", optional = true }\n"),
            ("src/lib.rs", ""),
            ("fixture-jni/Cargo.toml", "[package]\nname = \"jni\"\nversion = \"0.1.0\"\n"),
            ("fixture-jni/src/lib.rs", ""),
        ] {
            let path = dir.path().join(path);
            fs::create_dir_all(path.parent().unwrap()).unwrap();
            fs::write(path, content).unwrap();
        }
        let status = Command::new("cargo")
            .args(["generate-lockfile", "--offline", "--manifest-path"])
            .arg(&manifest)
            .status()
            .unwrap();
        assert!(status.success());
        let (_, hits) = forbidden_edges(&read_metadata(&manifest).unwrap()).unwrap();
        assert_eq!(hits, BTreeSet::from(["carplay-core -> jni".to_owned()]));
    }

    #[test]
    fn rejects_resolved_jni_and_direct_libc_preserving_transitive_libc() {
        let meta: Metadata = serde_json::from_str(r#"{
          "packages":[{"id":"core","name":"carplay-core"},{"id":"wrapper","name":"wrapper"},
            {"id":"libc","name":"libc"},{"id":"jni","name":"jni"},{"id":"dev","name":"jni-sys"}],
          "resolve":{"nodes":[
            {"id":"core","deps":[{"pkg":"wrapper","dep_kinds":[{"kind":null}]},{"pkg":"libc","dep_kinds":[{"kind":null}]},{"pkg":"dev","dep_kinds":[{"kind":"dev"}]}]},
            {"id":"wrapper","deps":[{"pkg":"libc","dep_kinds":[{"kind":null}]},{"pkg":"jni","dep_kinds":[{"kind":null}]}]},
            {"id":"libc","deps":[]},{"id":"jni","deps":[]},{"id":"dev","deps":[]}
          ]}
        }"#).unwrap();
        assert_eq!(
            forbidden_edges(&meta).unwrap(),
            (
                4,
                BTreeSet::from([
                    "carplay-core -> libc".to_owned(),
                    "wrapper -> jni".to_owned(),
                ])
            )
        );
    }
}
