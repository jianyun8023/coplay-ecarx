use crate::Result;
use regex::{Captures, Regex};
use serde::Serialize;
use std::{collections::BTreeMap, env, fs, path::Path};

fn plain(markdown: &str) -> String {
    let header = Regex::new(r"^\s{0,3}#{1,6}\s+(.*?)\s*#*\s*$").unwrap();
    let bullet = Regex::new(r"^(\s*)[-*+]\s+").unwrap();
    let image = Regex::new(r"!\[([^\]]*)\]\([^)]*\)").unwrap();
    let link = Regex::new(r"\[([^\]]+)\]\([^)]*\)").unwrap();
    let code = Regex::new(r"\x60([^\x60]*)\x60").unwrap();
    let strong = Regex::new(r"\*\*(.+?)\*\*|__(.+?)__").unwrap();
    let blank = Regex::new(r"\n{3,}").unwrap();

    let body = markdown.replace("\r\n", "\n");
    let lines = body
        .split('\n')
        .map(|line| {
            let text = match header.captures(line) {
                Some(captures) => captures[1].to_owned(),
                None => bullet.replace(line, "$1• ").into_owned(),
            };
            let text = image.replace_all(&text, "$1");
            let text = link.replace_all(&text, "$1");
            let text = code.replace_all(&text, "$1");
            let text = strong.replace_all(&text, |captures: &Captures<'_>| {
                captures
                    .get(1)
                    .or_else(|| captures.get(2))
                    .unwrap()
                    .as_str()
                    .to_owned()
            });
            emphasis(&text)
        })
        .collect::<Vec<_>>()
        .join("\n");
    blank.replace_all(&lines, "\n\n").trim().to_owned()
}

fn emphasis(mut line: &str) -> String {
    let mut plain = String::new();
    let word_or_star = |ch: char| ch.is_alphanumeric() || matches!(ch, '_' | '*');
    while let Some((start, end)) = line.match_indices('*').find_map(|(start, _)| {
        if line[..start].chars().next_back().is_some_and(word_or_star) {
            return None;
        }
        let inner = &line[start + 1..];
        if inner.starts_with(char::is_whitespace) {
            return None;
        }
        inner.match_indices('*').find_map(|(end, _)| {
            (end > 0
                && !inner[..end].ends_with(char::is_whitespace)
                && !inner[end + 1..].chars().next().is_some_and(word_or_star))
            .then_some((start, start + 1 + end))
        })
    }) {
        plain.push_str(&line[..start]);
        plain.push_str(&line[start + 1..end]);
        line = &line[end + 1..];
    }
    plain.push_str(line);
    plain
}

#[derive(Serialize)]
struct Manifest<'a> {
    tag: &'a str,
    apk: String,
    apks: BTreeMap<&'a str, String>,
    notes: String,
}

fn manifest<'a>(tag: &'a str, default: &str, abis: &'a str, notes: &str) -> Result<Manifest<'a>> {
    if !tag
        .strip_prefix('v')
        .is_some_and(|value| !value.is_empty() && value.bytes().all(|b| b.is_ascii_digit()))
    {
        return Err("release tag must be v<versionCode>".into());
    }
    let mut apks = BTreeMap::new();
    for abi in abis.split_whitespace() {
        crate::artifacts::abi_elf(abi)?;
        if apks
            .insert(abi, format!("CoPlay-{tag}-{abi}-release.apk"))
            .is_some()
        {
            return Err(format!("duplicate release ABI: {abi}").into());
        }
    }
    let apk = apks
        .get(default)
        .cloned()
        .ok_or("default ABI is missing from the release ABI list")?;
    Ok(Manifest {
        tag,
        apk,
        apks,
        notes: plain(notes),
    })
}

pub(super) fn write_manifest(output: &Path) -> Result<()> {
    let tag = env::var("UPDATE_TAG")?;
    let default = env::var("DEFAULT_ABI")?;
    let abis = env::var("ABIS")?;
    let notes = env::var("RELEASE_NOTES").unwrap_or_default();
    let manifest = manifest(&tag, &default, &abis, &notes)?;
    serde_json::to_writer(fs::File::create(output)?, &manifest)?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn converts_headings_bullets_links_code_emphasis_and_image_alt_text() {
        assert_eq!(plain("## 标题 ##\r\n\r\n\r\n- **消息** 和 [链接](https://example.org)\r\n  + ![图](file) \x60code\x60 *强调*\r\n__结束__"),
            "标题\n\n• 消息 和 链接\n  • 图 code 强调\n结束");
        assert_eq!(plain("foo*bar*baz\n车*载*端\n\n"), "foo*bar*baz\n车*载*端");
        assert_eq!(
            plain("**one** __two__ *three* and *four*"),
            "one two three and four"
        );
    }

    #[test]
    fn release_notes_match_the_app_update_contract() {
        let markdown = include_str!("../../../app/src/test/resources/update/release-v143.md");
        let expected = include_str!("../../../app/src/test/resources/update/release-v143.txt");
        assert_eq!(plain(markdown), expected);
        assert_eq!(plain(expected), expected);
    }

    #[test]
    fn preserves_the_public_update_manifest_fields_and_per_abi_names() {
        let value = serde_json::to_value(
            manifest("v155", "arm64-v8a", "arm64-v8a x86_64", "# 说明").unwrap(),
        )
        .unwrap();
        assert_eq!(
            value,
            serde_json::json!({
                "tag": "v155",
                "apk": "CoPlay-v155-arm64-v8a-release.apk",
                "apks": {"arm64-v8a": "CoPlay-v155-arm64-v8a-release.apk", "x86_64": "CoPlay-v155-x86_64-release.apk"},
                "notes": "说明"
            })
        );
        assert!(manifest("v155", "arm64-v8a", "x86_64", "").is_err());
        assert!(manifest("v155", "riscv64", "riscv64", "").is_err());
        assert!(manifest("v155", "arm64-v8a", "arm64-v8a arm64-v8a", "").is_err());
        assert!(manifest("v../155", "arm64-v8a", "arm64-v8a", "").is_err());
    }
}
pub(super) mod preflight;
