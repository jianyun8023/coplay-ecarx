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
}
