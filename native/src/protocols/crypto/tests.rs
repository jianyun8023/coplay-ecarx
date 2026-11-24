// SPDX-License-Identifier: GPL-3.0-only
// Tests retained from CoPlay 06c3b993f76331ce8dc0f2995ee172edafb04041.

use super::*;
use ring::aead::{Aad, LessSafeKey, Nonce, UnboundKey, CHACHA20_POLY1305};

#[test]
fn opens_what_ring_sealed_and_rejects_a_flipped_bit() {
    let key = [7u8; 32];
    let sealer = LessSafeKey::new(UnboundKey::new(&CHACHA20_POLY1305, &key).unwrap());
    let mut data = b"carplay frame".to_vec();
    sealer
        .seal_in_place_append_tag(
            Nonce::assume_unique_for_key(counter_nonce(3)),
            Aad::from(b"hdr"),
            &mut data,
        )
        .unwrap();
    let opener = StreamKey::new(&key).unwrap();
    let mut good = data.clone();
    assert_eq!(opener.open(counter_nonce(3), b"hdr", &mut good), Some(13));
    assert_eq!(&good[..13], b"carplay frame");
    data[0] ^= 1;
    assert_eq!(opener.open(counter_nonce(3), b"hdr", &mut data), None);
    assert_eq!(&data[..13], &[0; 13]);
}

#[test]
fn named_key_pairs_preserve_private_public_roles_and_agreement() {
    let first = KeyPair::x25519([1; 32]);
    let second = KeyPair::x25519([2; 32]);
    assert_eq!(x25519_pair([1; 32]), (first.private, first.public));
    assert_eq!(
        x25519_shared(first.private, second.public),
        x25519_shared(second.private, first.public)
    );
    let signing = KeyPair::ed25519([3; 32]).unwrap();
    assert_eq!(signing.private, [3; 32]);
    assert!(ed25519_verify(
        &signing.public,
        b"transcript",
        &ed25519_sign(&signing.private, b"transcript")
    ));
}

#[test]
fn incremental_sha512_keeps_part_order_and_empty_parts() {
    let mut hash = Sha512::new();
    for part in [b"a".as_slice(), b"", b"bc"] {
        hash.update(part);
    }
    assert_eq!(
        hash.finish().as_slice(),
        ring::digest::digest(&ring::digest::SHA512, b"abc").as_ref()
    );
}
