// SPDX-License-Identifier: GPL-3.0-only
// Tests retained from CoPlay 06c3b993f76331ce8dc0f2995ee172edafb04041.
// Based on LIVI by Lasse Heitgres (https://github.com/f-io/LIVI).
// Pinned LIVI test references: 6ac88bab7351a39b0cffac20c5dcf92ca848319b, GPL-3.0-or-later.

use super::*;
fn golden(name: &str) -> Vec<u8> {
    let file = include_str!(concat!(
        env!("CARGO_MANIFEST_DIR"),
        "/../../shared/src/test/resources/pairsetup-srp-golden.properties"
    ));
    let hex = file
        .lines()
        .find_map(|line| line.strip_prefix(&format!("{name}=")))
        .unwrap();
    hex.as_bytes()
        .chunks(2)
        .map(|pair| u8::from_str_radix(std::str::from_utf8(pair).unwrap(), 16).unwrap())
        .collect()
}
#[test]
fn independent_srp_transcript_and_pinned_livi_b_match() {
    let srp = Challenge::from_secret([0x11; 16], [0x22; 32]);
    assert_eq!(srp.public, golden("B"));
    assert_eq!(srp.salt.as_slice(), golden("salt"));
    let proof = srp.prove(&golden("A"), &golden("M1")).unwrap();
    assert_eq!(proof.session.as_slice(), golden("K"));
    assert_eq!(proof.server.as_slice(), golden("M2"));
}
#[test]
fn failures_and_leading_zero_a_preserve_session() {
    let srp = Challenge::from_secret([0x11; 16], [0x22; 32]);
    for a in [
        vec![],
        vec![0],
        GROUP.modulus.to_bytes_be(),
        (&GROUP.modulus * 2u8).to_bytes_be(),
    ] {
        assert!(srp.prove(&a, &golden("M1")).is_none());
    }
    assert!(srp.prove(&golden("A"), &[0; 64]).is_none());
    assert!(srp
        .prove(&[vec![0, 0], golden("A")].concat(), &golden("M1"))
        .is_some());
    assert_eq!(BigUint::ZERO.to_bytes_be(), [0]);
    assert_eq!(padded(&(BigUint::from(1u8) << 3080)).len(), 386);
}
