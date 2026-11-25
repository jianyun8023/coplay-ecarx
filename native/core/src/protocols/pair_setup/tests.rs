// SPDX-License-Identifier: GPL-3.0-only
// Tests retained from CoPlay 06c3b993f76331ce8dc0f2995ee172edafb04041.

use super::*;
use ring::signature::{self, Ed25519KeyPair, KeyPair};

fn unexpected_random(_: &mut [u8]) -> bool {
    panic!("only M1 may request randomness")
}

fn m5(key: &[u8; 64], public: &[u8], signer: &Ed25519KeyPair) -> Vec<u8> {
    let sign_key = hkdf32(
        key,
        b"Pair-Setup-Controller-Sign-Salt",
        b"Pair-Setup-Controller-Sign-Info",
    );
    let signature = signer.sign(&[&sign_key[..], b"controller\0", public].concat());
    let sub = encode(&[(1, b"controller\0"), (3, public), (10, signature.as_ref())]);
    let encryption = hkdf32(key, b"Pair-Setup-Encrypt-Salt", b"Pair-Setup-Encrypt-Info");
    let sealed = StreamKey::new(&encryption)
        .unwrap()
        .seal(*b"\0\0\0\0PS-Msg05", &[], &sub)
        .unwrap();
    encode(&[(6, &[5]), (5, &sealed)])
}

#[test]
fn save_is_a_separate_commit_and_m6_keeps_the_pre_callback_session_key() {
    let accessory = Ed25519KeyPair::from_seed_unchecked(&[31; 32]).unwrap();
    let controller = Ed25519KeyPair::from_seed_unchecked(&[11; 32]).unwrap();
    let mut owner = PairSetup::new(
        vec![31; 32],
        accessory.public_key().as_ref().to_vec(),
        b"accessory\0".to_vec(),
    );
    let key = [17; 64];
    owner.session = Some(key);
    let raw_public = [controller.public_key().as_ref(), &[7; 300]].concat();
    let Step::Save(saved) = owner.handle(&unexpected_random, &m5(&key, &raw_public, &controller))
    else {
        panic!("valid M5 must request a store commit")
    };
    assert_eq!(saved.controller_id, b"controller\0");
    assert_eq!(saved.controller_key, raw_public);
    assert!(!owner.complete);
    // A store callback may reenter authentication; the in-flight M6 uses its captured K.
    owner.session = Some([23; 64]);
    let response = decode(&owner.saved(saved));
    assert_eq!(response[&6], [6]);
    let encryption = hkdf32(&key, b"Pair-Setup-Encrypt-Salt", b"Pair-Setup-Encrypt-Info");
    let mut encrypted = response[&5].clone();
    let len = StreamKey::new(&encryption)
        .unwrap()
        .open(*b"\0\0\0\0PS-Msg06", &[], &mut encrypted)
        .unwrap();
    let sub = decode(&encrypted[..len]);
    assert_eq!(sub[&1], b"accessory\0");
    let sign_key = hkdf32(
        &key,
        b"Pair-Setup-Accessory-Sign-Salt",
        b"Pair-Setup-Accessory-Sign-Info",
    );
    signature::UnparsedPublicKey::new(&signature::ED25519, &sub[&3])
        .verify(&[&sign_key[..], &sub[&1], &sub[&3]].concat(), &sub[&10])
        .unwrap();
    assert!(owner.complete);
}

#[test]
fn invalid_identity_signing_fails_after_the_save_step_without_completing() {
    let controller = Ed25519KeyPair::from_seed_unchecked(&[11; 32]).unwrap();
    let mut owner = PairSetup::new(vec![31; 31], vec![0; 32], b"accessory".to_vec());
    let key = [17; 64];
    owner.session = Some(key);
    let Step::Save(saved) = owner.handle(
        &unexpected_random,
        &m5(&key, controller.public_key().as_ref(), &controller),
    ) else {
        panic!("invalid accessory seed must not prevent the store commit")
    };
    assert_eq!(owner.saved(saved), error(5));
    assert!(!owner.complete);
    let Step::Reply(reply) = owner.handle(&unexpected_random, &m5(&key, &[1; 31], &controller))
    else {
        panic!("short controller key must not reach the store")
    };
    assert_eq!(reply, error(6));
}

#[test]
fn randomness_is_m1_only_and_salt_or_private_failure_retains_the_prior_session() {
    let mut owner = PairSetup::new(vec![31; 32], vec![0; 32], b"accessory".to_vec());
    owner.challenge = Some(Challenge::from_secret([0x11; 16], [0x22; 32]));
    owner.session = Some([17; 64]);
    owner.complete = true;
    let public = owner.challenge.as_ref().unwrap().public.clone();
    for (body, state) in [
        (vec![], 0),
        (encode(&[(6, &[3])]), 4),
        (encode(&[(6, &[5])]), 6),
        (encode(&[(6, &[255])]), 255),
    ] {
        let Step::Reply(reply) = owner.handle(&unexpected_random, &body) else {
            panic!("invalid request must reply")
        };
        assert_eq!(reply, error(state));
    }

    for fail_on in [1, 2] {
        let calls = std::cell::RefCell::new(Vec::new());
        let random = |buf: &mut [u8]| {
            let mut calls = calls.borrow_mut();
            calls.push(buf.len());
            if calls.len() == fail_on {
                buf[..8].fill(0x99);
                false
            } else {
                buf.fill(0x99);
                true
            }
        };
        let Step::Reply(reply) = owner.handle(&random, &encode(&[(6, &[1])])) else {
            panic!("random failure must reply")
        };
        assert_eq!(reply, error(1));
        assert_eq!(*calls.borrow(), [16, 32][..fail_on]);
        let challenge = owner.challenge.as_ref().unwrap();
        assert_eq!(challenge.salt, [0x11; 16]);
        assert_eq!(challenge.public, public);
        assert_eq!(owner.session, Some([17; 64]));
        assert!(owner.complete);
    }
}

fn transcript() -> std::collections::HashMap<String, Vec<u8>> {
    let text = include_str!(concat!(
        env!("CARGO_MANIFEST_DIR"),
        "/../../shared/src/test/resources/pair-setup-transcript.properties"
    ));
    let mut map = std::collections::HashMap::new();
    for line in text.lines() {
        let line = line.trim();
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        if let Some((key, value)) = line.split_once('=') {
            let bytes: Vec<u8> = value
                .as_bytes()
                .chunks(2)
                .map(|pair| u8::from_str_radix(std::str::from_utf8(pair).unwrap(), 16).unwrap())
                .collect();
            map.insert(key.to_string(), bytes);
        }
    }
    map
}

/// Complete M1..M6 lifecycle against a fixed external transcript: M2/M4 replies, the
/// save commit, and the sealed M6 must all equal the independent reference byte-for-byte.
#[test]
fn external_complete_transcript_matches_byte_for_byte_through_save_and_m6() {
    let fixture = transcript();
    let salt: [u8; 16] = fixture["srp_salt"].as_slice().try_into().unwrap();
    let b_private: [u8; 32] = fixture["srp_b_private"].as_slice().try_into().unwrap();
    let mut owner = PairSetup::new(
        fixture["accessory_seed"].clone(),
        fixture["accessory_public"].clone(),
        fixture["accessory_id"].clone(),
    );

    let calls = std::cell::Cell::new(0);
    let random = |buf: &mut [u8]| {
        calls.set(calls.get() + 1);
        match calls.get() {
            1 => buf.copy_from_slice(&salt),
            2 => buf.copy_from_slice(&b_private),
            _ => panic!("M1 must request salt then private exactly once"),
        }
        true
    };
    let Step::Reply(m2) = owner.handle(&random, &fixture["m1_request"]) else {
        panic!("M1 must reply")
    };
    assert_eq!(calls.get(), 2);
    assert_eq!(m2, fixture["expected_m2"]);

    let Step::Reply(m4) = owner.handle(&unexpected_random, &fixture["m3_request"]) else {
        panic!("M3 must reply")
    };
    assert_eq!(m4, fixture["expected_m4"]);

    let Step::Save(saved) = owner.handle(&unexpected_random, &fixture["m5_request"]) else {
        panic!("authenticated M5 must request a store commit")
    };
    assert_eq!(saved.controller_id, fixture["controller_id"]);
    assert_eq!(saved.controller_key, fixture["controller_public"]);
    assert!(!owner.complete);

    let m6 = owner.saved(saved);
    assert_eq!(m6, fixture["expected_m6"]);
    assert!(owner.complete);
}
