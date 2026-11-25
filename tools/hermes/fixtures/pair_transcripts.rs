use chacha20poly1305::{aead::Aead, ChaCha20Poly1305, KeyInit, Nonce};
use ed25519_dalek::{Signer, SigningKey};
use hkdf::Hkdf;
use sha2::Sha512;
use std::{
    collections::BTreeMap,
    env,
    ffi::OsString,
    fs, io,
    path::{Path, PathBuf},
};
use x25519_dalek::{PublicKey, StaticSecret};

const ACCESSORY: &[u8] = b"diplay-accessory\0id";
const CONTROLLER: &[u8] = b"controller\0id";
const RESOURCES: &str = "../../../shared/src/test/resources";
const SRP: &str =
    include_str!("../../../shared/src/test/resources/pairsetup-srp-golden.properties");
type Fixture = Vec<(&'static str, Vec<u8>)>;

fn hkdf(key: &[u8], salt: &[u8], info: &[u8]) -> [u8; 32] {
    let mut out = [0; 32];
    Hkdf::<Sha512>::new(Some(salt), key)
        .expand(info, &mut out)
        .unwrap();
    out
}

fn seal(key: &[u8; 32], nonce: &[u8; 12], message: &[u8]) -> Vec<u8> {
    ChaCha20Poly1305::new(key.into())
        .encrypt(Nonce::from_slice(nonce), message)
        .unwrap()
}

fn tlv(items: &[(u8, &[u8])]) -> Vec<u8> {
    let mut out = Vec::new();
    let mut previous = None;
    for &(kind, value) in items {
        if previous == Some(kind) {
            out.extend([255, 0]);
        }
        if value.is_empty() {
            out.extend([kind, 0]);
        }
        for chunk in value.chunks(255) {
            out.extend([kind, chunk.len() as u8]);
            out.extend(chunk);
        }
        previous = Some(kind);
    }
    out
}

fn verify() -> Fixture {
    let seed = [0x11; 32];
    let accessory = SigningKey::from_bytes(&seed);
    let ephemeral = [0x42; 32];
    let accessory_public = PublicKey::from(&StaticSecret::from(ephemeral));
    let controller = SigningKey::from_bytes(&[0x33; 32]);
    let controller_secret = StaticSecret::from([0x24; 32]);
    let controller_public = PublicKey::from(&controller_secret);
    let shared = controller_secret.diffie_hellman(&accessory_public);
    let shared = shared.as_bytes();
    let client = controller_public.as_bytes();
    let server = accessory_public.as_bytes();
    let key = hkdf(
        shared,
        b"Pair-Verify-Encrypt-Salt",
        b"Pair-Verify-Encrypt-Info",
    );
    let server_sig = accessory
        .sign(&[&server[..], ACCESSORY, &client[..]].concat())
        .to_bytes();
    let client_sig = controller
        .sign(&[&client[..], CONTROLLER, &server[..]].concat())
        .to_bytes();
    let m2 = seal(
        &key,
        b"\0\0\0\0PV-Msg02",
        &tlv(&[(1, ACCESSORY), (10, &server_sig)]),
    );
    let m3 = seal(
        &key,
        b"\0\0\0\0PV-Msg03",
        &tlv(&[(1, CONTROLLER), (10, &client_sig)]),
    );
    vec![
        ("accessory_seed", seed.to_vec()),
        ("accessory_id", ACCESSORY.to_vec()),
        ("ephemeral_scalar", ephemeral.to_vec()),
        ("controller_id", CONTROLLER.to_vec()),
        (
            "controller_public",
            controller.verifying_key().to_bytes().to_vec(),
        ),
        ("m1_request", tlv(&[(6, &[1]), (3, client)])),
        ("expected_m2", tlv(&[(6, &[2]), (3, server), (5, &m2)])),
        ("m3_request", tlv(&[(6, &[3]), (5, &m3)])),
        ("expected_m4", tlv(&[(6, &[4])])),
        (
            "control_read_key",
            hkdf(shared, b"Control-Salt", b"Control-Write-Encryption-Key").to_vec(),
        ),
        (
            "control_write_key",
            hkdf(shared, b"Control-Salt", b"Control-Read-Encryption-Key").to_vec(),
        ),
    ]
}

fn setup() -> Fixture {
    let golden: BTreeMap<_, Vec<u8>> = SRP
        .lines()
        .map(str::trim)
        .filter(|line| !line.starts_with('#'))
        .filter_map(|line| line.split_once('='))
        .map(|(key, hex)| {
            let bytes = (0..hex.len())
                .step_by(2)
                .map(|at| u8::from_str_radix(&hex[at..at + 2], 16).unwrap())
                .collect();
            (key, bytes)
        })
        .collect();
    assert_eq!(golden["salt"].len(), 16);
    assert_eq!(golden["b"].len(), 32);
    assert_eq!(golden["M2"].len(), 64);
    let seed = [0x21; 32];
    let accessory = SigningKey::from_bytes(&seed);
    let server = accessory.verifying_key().to_bytes();
    let controller = SigningKey::from_bytes(&[0x31; 32]);
    let client = controller.verifying_key().to_bytes();
    let session = &golden["K"];
    let encryption = hkdf(
        session,
        b"Pair-Setup-Encrypt-Salt",
        b"Pair-Setup-Encrypt-Info",
    );
    let client_key = hkdf(
        session,
        b"Pair-Setup-Controller-Sign-Salt",
        b"Pair-Setup-Controller-Sign-Info",
    );
    let server_key = hkdf(
        session,
        b"Pair-Setup-Accessory-Sign-Salt",
        b"Pair-Setup-Accessory-Sign-Info",
    );
    let client_sig = controller
        .sign(&[&client_key[..], CONTROLLER, &client[..]].concat())
        .to_bytes();
    let server_sig = accessory
        .sign(&[&server_key[..], ACCESSORY, &server[..]].concat())
        .to_bytes();
    let m5 = seal(
        &encryption,
        b"\0\0\0\0PS-Msg05",
        &tlv(&[(1, CONTROLLER), (3, &client), (10, &client_sig)]),
    );
    let m6 = seal(
        &encryption,
        b"\0\0\0\0PS-Msg06",
        &tlv(&[(1, ACCESSORY), (3, &server), (10, &server_sig)]),
    );
    vec![
        ("accessory_seed", seed.to_vec()),
        ("accessory_public", server.to_vec()),
        ("accessory_id", ACCESSORY.to_vec()),
        ("srp_salt", golden["salt"].clone()),
        ("srp_b_private", golden["b"].clone()),
        ("controller_id", CONTROLLER.to_vec()),
        ("controller_public", client.to_vec()),
        ("m1_request", tlv(&[(6, &[1]), (0, &[99])])),
        (
            "expected_m2",
            tlv(&[(6, &[2]), (3, &golden["B"]), (2, &golden["salt"])]),
        ),
        (
            "m3_request",
            tlv(&[(6, &[3]), (3, &golden["A"]), (4, &golden["M1"])]),
        ),
        ("expected_m4", tlv(&[(6, &[4]), (4, &golden["M2"])])),
        ("m5_request", tlv(&[(6, &[5]), (5, &m5)])),
        ("expected_m6", tlv(&[(6, &[6]), (5, &m6)])),
    ]
}

fn render(name: &str, fixture: Fixture) -> String {
    use std::fmt::Write;
    let mut output = format!(
        "# Complete AirPlay {name} transcript (byte-exact expected responses).\n\
        # Generated by the Hermes pair-transcripts example using X25519/Ed25519,\n\
        # ChaCha20-Poly1305, HKDF-SHA512 and the independently recomputed SRP fixture.\n\
        # Deterministic fixed inputs only; NOT exported from the Rust/Kotlin production code.\n"
    );
    for (key, value) in fixture {
        write!(output, "{key}=").unwrap();
        for byte in value {
            write!(output, "{byte:02x}").unwrap();
        }
        output.push('\n');
    }
    output
}

fn run(args: &[OsString]) -> io::Result<()> {
    let usage = "Usage: pair-transcripts [--check] [DIRECTORY]";
    if args == ["--help"] || args == ["-h"] {
        println!("{usage}");
        return Ok(());
    }
    let check = args.first().is_some_and(|arg| arg == "--check");
    let args = &args[usize::from(check)..];
    let output = match args {
        [] => Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("fixtures")
            .join(RESOURCES),
        [path] if !path.to_string_lossy().starts_with('-') => PathBuf::from(path),
        _ => return Err(io::Error::new(io::ErrorKind::InvalidInput, usage)),
    };
    if !check {
        fs::create_dir_all(&output)?;
    }
    for (name, fixture) in [
        ("pair-verify-transcript.properties", verify()),
        ("pair-setup-transcript.properties", setup()),
    ] {
        let path = output.join(name);
        let expected = render(name, fixture);
        if check {
            let actual = fs::read_to_string(&path).map_err(|error| {
                io::Error::new(error.kind(), format!("{}: {error}", path.display()))
            })?;
            if actual != expected {
                return Err(io::Error::new(
                    io::ErrorKind::InvalidData,
                    format!(
                        "{}: pairing fixture differs from the independent generator",
                        path.display()
                    ),
                ));
            }
            println!("verified {}", path.display());
        } else {
            fs::write(&path, expected)?;
            println!("wrote {}", path.display());
        }
    }
    Ok(())
}

fn main() -> io::Result<()> {
    run(&env::args_os().skip(1).collect::<Vec<_>>())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn check_mode_reports_missing_or_changed_fixtures_without_rewriting_them() {
        let root = tempfile::tempdir().unwrap();
        let output = root.path().join("vectors");
        let check_args = [OsString::from("--check"), output.clone().into_os_string()];
        assert!(run(&check_args).is_err());
        assert!(!output.exists());
        run(&[output.clone().into_os_string()]).unwrap();
        run(&check_args).unwrap();
        let path = output.join("pair-verify-transcript.properties");
        fs::write(&path, "changed fixture").unwrap();
        assert!(run(&check_args)
            .unwrap_err()
            .to_string()
            .contains("pair-verify-transcript.properties"));
        assert_eq!(fs::read_to_string(path).unwrap(), "changed fixture");
        assert!(run(&["--unknown".into()]).is_err());
        assert!(run(&[output.into_os_string(), "extra".into()]).is_err());
    }

    #[test]
    fn independent_generator_reproduces_both_pairing_transcripts() {
        assert_eq!(
            render("pair-verify-transcript.properties", verify()),
            include_str!("../../../shared/src/test/resources/pair-verify-transcript.properties")
        );
        assert_eq!(
            render("pair-setup-transcript.properties", setup()),
            include_str!("../../../shared/src/test/resources/pair-setup-transcript.properties")
        );
    }
}
