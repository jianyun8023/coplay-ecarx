// SPDX-License-Identifier: GPL-3.0-only
// Tests retained from CoPlay 06c3b993f76331ce8dc0f2995ee172edafb04041.
// Based on LIVI by Lasse Heitgres (https://github.com/f-io/LIVI).
// Pinned LIVI test references: 6ac88bab7351a39b0cffac20c5dcf92ca848319b, GPL-3.0-or-later.

use super::*;
use ring::{
    digest,
    signature::{self, Ed25519KeyPair, KeyPair},
};
use std::collections::HashMap;

const IDENTIFIER: u8 = 1;
const PUBLIC_KEY: u8 = 3;
const ENCRYPTED: u8 = 5;
const STATE: u8 = 6;
const SIGNATURE: u8 = 10;

fn fixed_random(buf: &mut [u8]) -> bool {
    buf.fill(0x42);
    true
}

fn responder() -> PairVerify {
    PairVerify::new(vec![5; 32], b"accessory\0id".to_vec())
}
fn controller() -> Ed25519KeyPair {
    Ed25519KeyPair::from_seed_unchecked(&[9; 32]).unwrap()
}
fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

fn begin(owner: &mut PairVerify, suffix: &[u8]) -> (Vec<u8>, Vec<u8>, [u8; 32]) {
    let (private, public) = x25519_pair([7; 32]);
    let raw = [public.as_slice(), suffix].concat();
    let reply = decode(&owner.handle(
        &fixed_random,
        &encode(&[(STATE, &[1]), (PUBLIC_KEY, &raw)]),
        |_| panic!("M1 must not consult storage"),
    ));
    assert_eq!(reply[&STATE], [2]);
    let own = &reply[&PUBLIC_KEY];
    let shared = x25519_shared(private, own.as_slice().try_into().unwrap()).unwrap();
    assert_eq!(owner.shared, Some(shared));
    let key = hkdf32(
        &shared,
        b"Pair-Verify-Encrypt-Salt",
        b"Pair-Verify-Encrypt-Info",
    );
    let mut sealed = reply[&ENCRYPTED].clone();
    let len = StreamKey::new(&key)
        .unwrap()
        .open(*b"\0\0\0\0PV-Msg02", &[], &mut sealed)
        .unwrap();
    let sub = decode(&sealed[..len]);
    assert_eq!(sub[&IDENTIFIER], owner.accessory_id);
    let accessory = Ed25519KeyPair::from_seed_unchecked(&[5; 32]).unwrap();
    signature::UnparsedPublicKey::new(&signature::ED25519, accessory.public_key())
        .verify(
            &[own.as_slice(), &owner.accessory_id, &raw].concat(),
            &sub[&SIGNATURE],
        )
        .unwrap();
    (raw, own.clone(), shared)
}

fn finish(raw: &[u8], own: &[u8], shared: &[u8], id: &[u8], signing: &Ed25519KeyPair) -> Vec<u8> {
    let signature = signing.sign(&[raw, id, own].concat());
    let sub = encode(&[(IDENTIFIER, id), (SIGNATURE, signature.as_ref())]);
    let key = hkdf32(
        shared,
        b"Pair-Verify-Encrypt-Salt",
        b"Pair-Verify-Encrypt-Info",
    );
    let sealed = StreamKey::new(&key)
        .unwrap()
        .seal(*b"\0\0\0\0PV-Msg03", &[], &sub)
        .unwrap();
    encode(&[(STATE, &[3]), (ENCRYPTED, &sealed)])
}

#[test]
fn pinned_livi_primitive_and_tlv_vectors() {
    // LIVI's ts_vectors.json at 6ac88bab7351a39b0cffac20c5dcf92ca848319b (no full Verify transcript vector).
    assert_eq!(
        hex(&hkdf32(
            &[9; 32],
            b"Control-Salt",
            b"Control-Read-Encryption-Key"
        )),
        "1685445548b7b7ca1bbf7f87f12bbe0565947c3b71d23fd1210346031274f100"
    );
    assert_eq!(hex(Ed25519KeyPair::from_seed_unchecked(&[5; 32]).unwrap().sign(b"sign me").as_ref()),
        "c30aa1a26a5de91b79931f02fdf8e338690c52abbd2cef801983ca6beb9141816638ae6776ffbf74b234515e2cdd385b75858a36da963948cfd505e1c3b34707");
    assert_eq!(
        hex(&StreamKey::new(&[4; 32])
            .unwrap()
            .seal(*b"\0\0\0\0PV-Msg02", &[], b"sub tlv")
            .unwrap()),
        "f550e0b9ef38a5d0558f3b5daa13b289de319324a5a10d"
    );
    let tlv = encode(&[(6, &[1]), (3, &[7; 300]), (3, b"x"), (1, &[])]);
    assert_eq!(tlv.len(), 314);
    assert_eq!(
        hex(digest::digest(&digest::SHA256, &tlv).as_ref()),
        "967d480c85875da5c4d93f5069885682a34715f8b85e57c9da3a7d5924fe222c"
    );
}

#[test]
fn complete_handshake_authenticates_both_sides_and_crosses_control_keys() {
    let mut owner = responder();
    let (raw, own, shared) = begin(&mut owner, &[]);
    assert!(owner.keys.is_none());
    assert!(owner.controller_id.is_none());
    let id = b"controller\0\xff";
    let request = finish(&raw, &own, &shared, id, &controller());
    let reply = owner.handle(&fixed_random, &request, |found| {
        assert_eq!(found, id);
        Some(controller().public_key().as_ref().to_vec())
    });
    assert_eq!(reply, encode(&[(STATE, &[4])]));
    assert_eq!(owner.controller_id.as_deref(), Some(id.as_slice()));
    assert_eq!(
        owner.keys,
        Some(ControlKeys {
            read: hkdf32(&shared, b"Control-Salt", b"Control-Write-Encryption-Key"),
            write: hkdf32(&shared, b"Control-Salt", b"Control-Read-Encryption-Key"),
        })
    );
}

#[test]
fn long_public_keys_use_prefix_for_crypto_but_complete_raw_for_transcript() {
    let mut owner = PairVerify::new(
        [vec![5; 32], vec![7; 80]].concat(),
        b"accessory\0id".to_vec(),
    );
    let (raw, own, shared) = begin(&mut owner, &[17; 300]);
    let mut stored = controller().public_key().as_ref().to_vec();
    stored.extend_from_slice(b"ignored key suffix");
    assert_eq!(
        owner.handle(
            &fixed_random,
            &finish(&raw, &own, &shared, b"id", &controller()),
            |_| Some(stored)
        ),
        encode(&[(STATE, &[4])])
    );
}

#[test]
fn malformed_and_out_of_order_messages_preserve_error_state() {
    let mut owner = responder();
    for state in [0, 2, 4, 255] {
        assert_eq!(
            owner.handle(&fixed_random, &encode(&[(STATE, &[state])]), |_| None),
            error(state)
        );
    }
    assert_eq!(owner.handle(&fixed_random, &[], |_| None), error(0));
    assert_eq!(
        owner.handle(&fixed_random, &encode(&[(STATE, &[1])]), |_| None),
        error(2)
    );
    assert_eq!(
        owner.handle(&fixed_random, &encode(&[(STATE, &[3])]), |_| None),
        error(4)
    );
    for key in [vec![], vec![1; 31], vec![0; 32]] {
        assert_eq!(
            owner.handle(
                &fixed_random,
                &encode(&[(STATE, &[1]), (PUBLIC_KEY, &key)]),
                |_| None
            ),
            error(1)
        );
    }
    begin(&mut owner, &[]);
    assert_eq!(
        owner.handle(
            &fixed_random,
            &encode(&[(STATE, &[3]), (ENCRYPTED, &[0; 5])]),
            |_| None
        ),
        error(3)
    );
    assert_eq!(
        owner.handle(
            &fixed_random,
            &encode(&[(STATE, &[3]), (ENCRYPTED, &[0; 16])]),
            |_| None
        ),
        error(3)
    );
}

#[test]
fn randomness_stays_after_m1_field_lookup_and_failure_preserves_verified_state() {
    let mut owner = responder();
    let unexpected = |_: &mut [u8]| panic!("this request must not consume randomness");
    for (body, state) in [
        (vec![], 0),
        (encode(&[(STATE, &[1])]), 2),
        (encode(&[(STATE, &[3])]), 4),
        (encode(&[(STATE, &[3]), (ENCRYPTED, &[0; 16])]), 4),
        (encode(&[(STATE, &[255])]), 255),
    ] {
        assert_eq!(owner.handle(&unexpected, &body, |_| None), error(state));
    }

    let (raw, own, shared) = begin(&mut owner, &[]);
    let m3 = finish(&raw, &own, &shared, b"id", &controller());
    let lookup = |_: &[u8]| Some(controller().public_key().as_ref().to_vec());
    assert_eq!(
        owner.handle(&unexpected, &m3, lookup),
        encode(&[(STATE, &[4])])
    );
    let keys = owner.keys;
    let calls = std::cell::Cell::new(0);
    let fail = |buf: &mut [u8]| {
        calls.set(calls.get() + 1);
        assert_eq!(buf.len(), 32);
        buf[..16].fill(7);
        false
    };
    let m1 = encode(&[(STATE, &[1]), (PUBLIC_KEY, &raw)]);
    assert_eq!(owner.handle(&fail, &m1, |_| None), error(1));
    assert_eq!(calls.get(), 1);
    let transcript = owner.transcript.as_ref().unwrap();
    assert_eq!(transcript.controller, raw);
    assert_eq!(transcript.accessory.as_slice(), own);
    assert_eq!(owner.shared, Some(shared));
    assert_eq!(owner.keys, keys);
    assert_eq!(owner.controller_id.as_deref(), Some(b"id".as_slice()));
    assert_eq!(
        owner.handle(&unexpected, &m3, lookup),
        encode(&[(STATE, &[4])])
    );

    // A present but invalid peer still consumes a seed before agreement validation.
    let random = |buf: &mut [u8]| {
        calls.set(calls.get() + 1);
        assert_eq!(buf.len(), 32);
        fixed_random(buf)
    };
    for key in [vec![], vec![1; 31], vec![0; 32]] {
        let body = encode(&[(STATE, &[1]), (PUBLIC_KEY, &key)]);
        assert_eq!(owner.handle(&random, &body, |_| None), error(1));
        assert_eq!(owner.transcript.as_ref().unwrap().controller, key);
        assert_eq!(owner.shared, Some(shared));
        assert_eq!(owner.keys, keys);
    }
    assert_eq!(calls.get(), 4);
}

#[test]
fn unknown_controller_bad_signatures_and_short_stored_keys_are_authentication_errors() {
    let mut owner = responder();
    let (raw, own, shared) = begin(&mut owner, &[]);
    let request = finish(&raw, &own, &shared, b"id", &controller());
    assert_eq!(owner.handle(&fixed_random, &request, |_| None), error(4));
    assert_eq!(
        owner.handle(&fixed_random, &request, |_| Some(vec![1; 31])),
        error(4)
    );
    let other = Ed25519KeyPair::from_seed_unchecked(&[8; 32]).unwrap();
    let forged = finish(&raw, &own, &shared, b"id", &other);
    assert_eq!(
        owner.handle(&fixed_random, &forged, |_| {
            Some(controller().public_key().as_ref().to_vec())
        }),
        error(4)
    );
    assert!(owner.keys.is_none());
}

#[test]
fn stored_ed_public_keys_reject_low_order_and_noncanonical_y_including_both_signs() {
    let mut bad = vec![[0; 32], {
        let mut p = [0; 32];
        p[0] = 1;
        p
    }];
    for encoded in [
        "c7176a703d4dd84fba3c0b760d10670f2a2053fa2c39ccc64ec7fd7792ac037a",
        "26e8958fc2b227b045c3f489f2ef98f0d5dfac05d3c63339b13802886d53fc05",
    ] {
        let bytes: Vec<u8> = encoded
            .as_bytes()
            .chunks(2)
            .map(|pair| u8::from_str_radix(std::str::from_utf8(pair).unwrap(), 16).unwrap())
            .collect();
        bad.push(bytes.try_into().unwrap());
    }
    for first in 0xec..=0xff {
        let mut point = [0xff; 32];
        point[0] = first;
        point[31] = 0x7f;
        bad.push(point);
    }
    for point in bad {
        for sign in [0, 0x80] {
            let mut point = point;
            point[31] |= sign;
            assert!(controller_public_key(&point).is_none(), "{}", hex(&point));
        }
    }
    assert!(controller_public_key(controller().public_key().as_ref()).is_some());

    let mut owner = responder();
    let (_, _, shared) = begin(&mut owner, &[]);
    let mut forged = [0; 64];
    forged[..32].fill(0x66);
    forged[0] = 0x58;
    forged[32] = 1;
    let sub = encode(&[(IDENTIFIER, b"identity"), (SIGNATURE, &forged)]);
    let key = hkdf32(
        &shared,
        b"Pair-Verify-Encrypt-Salt",
        b"Pair-Verify-Encrypt-Info",
    );
    let sealed = StreamKey::new(&key)
        .unwrap()
        .seal(*b"\0\0\0\0PV-Msg03", &[], &sub)
        .unwrap();
    let reply = owner.handle(
        &fixed_random,
        &encode(&[(STATE, &[3]), (ENCRYPTED, &sealed)]),
        |_| {
            let mut identity = vec![0; 32];
            identity[0] = 1;
            Some(identity)
        },
    );
    assert_eq!(reply, error(4));
    assert!(owner.keys.is_none());
}

#[test]
fn failed_new_m1_replaces_public_transcript_but_retains_previous_shared_secret() {
    let mut owner = responder();
    let (raw, own, shared) = begin(&mut owner, &[]);
    let old_m3 = finish(&raw, &own, &shared, b"id", &controller());
    assert_eq!(
        owner.handle(
            &fixed_random,
            &encode(&[(STATE, &[1]), (PUBLIC_KEY, &[1; 31])]),
            |_| None
        ),
        error(1)
    );
    assert_eq!(owner.shared, Some(shared));
    assert_eq!(
        owner.handle(&fixed_random, &old_m3, |_| {
            Some(controller().public_key().as_ref().to_vec())
        }),
        error(4)
    );
    assert!(owner.keys.is_none());
}

#[test]
fn repeated_or_failed_handshakes_do_not_clear_verified_metadata_or_keys() {
    let mut owner = responder();
    let (raw, own, shared) = begin(&mut owner, &[]);
    assert_eq!(
        owner.handle(
            &fixed_random,
            &finish(&raw, &own, &shared, b"id", &controller()),
            |_| Some(controller().public_key().as_ref().to_vec())
        ),
        encode(&[(STATE, &[4])])
    );
    let keys = owner.keys;
    begin(&mut owner, &[]);
    assert_eq!(owner.keys, keys);
    assert_eq!(owner.controller_id.as_deref(), Some(b"id".as_slice()));
    assert_eq!(
        owner.handle(
            &fixed_random,
            &encode(&[(STATE, &[3]), (ENCRYPTED, &[0; 16])]),
            |_| None
        ),
        error(3)
    );
    assert_eq!(owner.keys, keys);
    assert_eq!(owner.controller_id.as_deref(), Some(b"id".as_slice()));
}

#[test]
fn bad_identity_seed_is_rejected_at_signing_after_shared_is_published() {
    let mut owner = PairVerify::new(vec![5; 31], b"id".to_vec());
    let (_, public) = x25519_pair([7; 32]);
    assert_eq!(
        owner.handle(
            &fixed_random,
            &encode(&[(STATE, &[1]), (PUBLIC_KEY, public.as_slice())]),
            |_| None
        ),
        error(1)
    );
    assert!(owner.shared.is_some());
    assert!(owner.cipher.is_some());
    assert!(owner.keys.is_none());
}

#[test]
fn truncated_items_are_ignored_and_duplicate_fragment_rules_match_kotlin() {
    assert_eq!(decode(&[6, 1, 1, 3, 2, 8])[&6], [1]);
    assert!(!decode(&[6, 1, 1, 3, 2, 8]).contains_key(&3));
    let mut data = encode(&[(3, &[7; 300]), (3, b"x"), (1, &[])]);
    data.extend_from_slice(&[3, 4, 1]);
    let decoded = decode(&data);
    assert_eq!(decoded[&3], b"x");
    assert_eq!(decoded[&255], []);
    assert_eq!(decoded[&1], []);
    let mut fragmented = vec![3, 255];
    fragmented.extend_from_slice(&[7; 255]);
    fragmented.extend_from_slice(&[3, 1, 8]);
    assert_eq!(decode(&fragmented)[&3], [vec![7; 255], vec![8]].concat());
}

fn transcript() -> HashMap<String, Vec<u8>> {
    let text = include_str!(concat!(
        env!("CARGO_MANIFEST_DIR"),
        "/../../shared/src/test/resources/pair-verify-transcript.properties"
    ));
    let mut map = HashMap::new();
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

fn arr32(bytes: &[u8]) -> [u8; 32] {
    bytes.try_into().unwrap()
}

/// Complete M1..M4 lifecycle against a fixed external transcript: the responder's M2 and M4
/// bytes and the derived control keys must equal the independently generated reference.
#[test]
fn external_complete_transcript_matches_byte_for_byte_and_derives_control_keys() {
    let fixture = transcript();
    let accessory_id = fixture["accessory_id"].clone();
    let controller_id = fixture["controller_id"].clone();
    let controller_public = fixture["controller_public"].clone();
    let mut owner = PairVerify::new(fixture["accessory_seed"].clone(), accessory_id);

    // M1 -> M2: no stored key is consulted, and control keys do not exist yet.
    let calls = std::cell::Cell::new(0);
    let m2 = owner.handle(
        &|buf| {
            calls.set(calls.get() + 1);
            buf.copy_from_slice(&fixture["ephemeral_scalar"]);
            true
        },
        &fixture["m1_request"],
        |_| panic!("M1 must not consult storage"),
    );
    assert_eq!(calls.get(), 1);
    assert_eq!(m2, fixture["expected_m2"]);
    assert!(owner.keys.is_none());

    // M3 -> M4: verifies the controller signature, crosses control keys, marks the session.
    let m4 = owner.handle(&fixed_random, &fixture["m3_request"], |found| {
        assert_eq!(found, controller_id.as_slice());
        Some(controller_public.clone())
    });
    assert_eq!(m4, fixture["expected_m4"]);
    assert_eq!(
        owner.controller_id.as_deref(),
        Some(controller_id.as_slice())
    );
    assert_eq!(
        owner.keys,
        Some(ControlKeys {
            read: arr32(&fixture["control_read_key"]),
            write: arr32(&fixture["control_write_key"]),
        })
    );
}
