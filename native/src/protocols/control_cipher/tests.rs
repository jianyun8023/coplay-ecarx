// SPDX-License-Identifier: GPL-3.0-only
// Tests extracted from CoPlay 66b338c4c774d852c188e1ae3bd6a9af4aec3658.
// Based on LIVI by Lasse Heitgres (https://github.com/f-io/LIVI).
// The reference wire fixture is from ts_vectors.json at
// 6ac88bab7351a39b0cffac20c5dcf92ca848319b, GPL-3.0-or-later.

use super::*;
use crate::protocols::crypto::{counter_nonce, StreamKey};

#[test]
fn reference_vectors_match_across_subsequent_calls() {
    // LIVI ts_vectors.json at 6ac88bab7351a39b0cffac20c5dcf92ca848319b; wire fixture only.
    let mut owner = ControlCipher::new(&[1; 32], &[2; 32]);
    let first = owner
        .encrypt(&[vec![0x41; 16384], b"tail".to_vec()].concat())
        .unwrap()
        .wire;
    assert_eq!(first.len(), 16424);
    let sha = ring::digest::digest(&ring::digest::SHA256, &first)
        .as_ref()
        .iter()
        .map(|v| format!("{v:02x}"))
        .collect::<String>();
    assert_eq!(
        sha,
        "d9a80f2f38ddd9c2af5f3ac536cd481e4dcfa9dd38c87b6d400289ccfc8cabd2"
    );
    let second = owner.encrypt(b"second").unwrap().wire;
    assert_eq!(
        second
            .iter()
            .map(|v| format!("{v:02x}"))
            .collect::<String>(),
        "0600f46717c443a865be9990d158e4679a8fd58f23a1a863"
    );
}

#[test]
fn empty_and_chunked_frames_keep_independent_directions() {
    let mut ours = ControlCipher::new(&[1; 32], &[2; 32]);
    let mut theirs = ControlCipher::new(&[2; 32], &[1; 32]);
    for length in [0, 1, 16384, 16385, 32768, 32769] {
        let plain = vec![7; length];
        let wire = ours.encrypt(&plain).unwrap().wire;
        assert_eq!(
            wire.len(),
            length + length.max(1).div_ceil(MAX_PAYLOAD) * 18
        );
        let result = theirs.decrypt(&wire).unwrap();
        assert_eq!(result.data, plain);
        assert_eq!(result.consumed, wire.len());
        assert_eq!(
            ours.decrypt(&theirs.encrypt(b"reply").unwrap().wire)
                .unwrap()
                .data,
            b"reply"
        );
    }
}

#[test]
fn every_incomplete_boundary_preserves_counter_and_successful_prefix() {
    let mut encoder = ControlCipher::new(&[1; 32], &[1; 32]);
    let first = encoder.encrypt(b"first").unwrap().wire;
    let second = encoder.encrypt(b"second").unwrap().wire;
    for split in 0..second.len() {
        let mut decoder = ControlCipher::new(&[1; 32], &[1; 32]);
        let result = decoder
            .decrypt(&first[..split.min(first.len() - 1)])
            .unwrap();
        assert_eq!(result.consumed, 0);
        let result = decoder
            .decrypt(&[first.clone(), second[..split].to_vec()].concat())
            .unwrap();
        assert_eq!(result.data, b"first");
        assert_eq!(result.consumed, first.len());
        assert_eq!(decoder.decrypt(&second).unwrap().data, b"second");
    }
}

#[test]
fn decode_accepts_the_full_unsigned_16bit_length() {
    let header = u16::MAX.to_le_bytes();
    let sealed = StreamKey::new(&[7; 32])
        .unwrap()
        .seal(counter_nonce(0), &header, &vec![9; 65535])
        .unwrap();
    let wire = [header.to_vec(), sealed].concat();
    let mut decoder = ControlCipher::new(&[7; 32], &[0; 32]);
    assert_eq!(decoder.decrypt(&wire).unwrap().data, vec![9; 65535]);
}

#[test]
fn a_failure_keeps_the_counter_progress_of_preceding_successful_frames() {
    let mut encoder = ControlCipher::new(&[3; 32], &[3; 32]);
    let first = encoder.encrypt(b"first").unwrap().wire;
    let second = encoder.encrypt(b"second").unwrap().wire;
    let mut bad = second.clone();
    *bad.last_mut().unwrap() ^= 1;
    let mut decoder = ControlCipher::new(&[3; 32], &[3; 32]);
    assert!(matches!(
        decoder.decrypt(&[first, bad].concat()),
        Err(Error::AuthFailed)
    ));
    assert_eq!(decoder.read_counter, FrameCounter(1));
    assert_eq!(decoder.decrypt(&second).unwrap().data, b"second");
}

#[test]
fn counters_wrap_with_the_same_little_endian_nonce_as_kotlin_long() {
    let mut ours = ControlCipher::new(&[5; 32], &[5; 32]);
    ours.read_counter = FrameCounter(u64::MAX);
    ours.write_counter = FrameCounter(u64::MAX);
    let first = ours.encrypt(b"last").unwrap().wire;
    assert_eq!(ours.write_counter, FrameCounter(0));
    assert_eq!(ours.decrypt(&first).unwrap().data, b"last");
    assert_eq!(ours.read_counter, FrameCounter(0));
    let second = ours.encrypt(b"first").unwrap().wire;
    assert_eq!(ours.decrypt(&second).unwrap().data, b"first");
}

#[test]
fn bad_key_errors_remain_lazy_and_direction_specific() {
    let mut owner = ControlCipher::new(&[1; 31], &[2; 32]);
    assert_eq!(owner.decrypt(&[0, 0]).unwrap().consumed, 0);
    assert!(matches!(owner.decrypt(&[0; 18]), Err(Error::InvalidKey)));
    assert!(owner.encrypt(b"valid write").is_ok());
    let mut owner = ControlCipher::new(&[1; 32], &[]);
    assert_eq!(owner.encrypt(&[]), Err(Error::InvalidKey));
}
