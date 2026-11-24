// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial

//! Stateless pairing primitives and the authenticated key held by each media stream.

use curve25519_dalek::{
    edwards::CompressedEdwardsY, montgomery::MontgomeryPoint, scalar::clamp_integer,
};
use ring::{
    aead::{Aad, LessSafeKey, Nonce, UnboundKey, CHACHA20_POLY1305},
    digest::{Context, SHA512},
    hkdf,
    signature::{self, Ed25519KeyPair, KeyPair as _},
};

#[cfg(test)]
mod tests;

pub const TAG_LEN: usize = 16;

/// Fill the entire buffer with cryptographically secure random bytes supplied by the platform.
/// False means failure; callers must discard the buffer, which may be partially filled.
pub(crate) type SecureRandom<'a> = &'a dyn Fn(&mut [u8]) -> bool;

pub(crate) fn random32(random: SecureRandom<'_>) -> Option<[u8; 32]> {
    let mut seed = [0; 32];
    random(&mut seed).then_some(seed)
}

/// Key material is named independently of the platform's private/public array order.
pub struct KeyPair {
    pub private: [u8; 32],
    pub public: [u8; 32],
}

impl KeyPair {
    pub fn x25519(seed: [u8; 32]) -> Self {
        Self {
            private: clamp_integer(seed),
            public: MontgomeryPoint::mul_base_clamped(seed).to_bytes(),
        }
    }

    pub fn ed25519(seed: [u8; 32]) -> Option<Self> {
        let key = Ed25519KeyPair::from_seed_unchecked(&seed).ok()?;
        Some(Self {
            private: seed,
            public: key
                .public_key()
                .as_ref()
                .try_into()
                .expect("Ed25519 public key is 32 bytes"),
        })
    }
}

// The not-yet-migrated pair_verify owner retains its protocol-internal tuple contract.
// Platform callers use KeyPair; this adapter is not part of the public core API.
pub(super) fn x25519_pair(seed: [u8; 32]) -> ([u8; 32], [u8; 32]) {
    let pair = KeyPair::x25519(seed);
    (pair.private, pair.public)
}

pub fn x25519_shared(private: [u8; 32], peer: [u8; 32]) -> Option<[u8; 32]> {
    let agreed = MontgomeryPoint(peer).mul_clamped(private);
    (agreed != MontgomeryPoint([0; 32])).then_some(agreed.to_bytes())
}

/// Pairing transcripts keep the entire wire field. The signing API consumes only its prefix.
pub fn controller_public_key(raw: &[u8]) -> Option<&[u8; 32]> {
    let encoded = raw.first_chunk::<32>()?;
    let mut y = *encoded;
    y[31] &= 0x7f;

    // In little endian p = 2^255 - 19 has low byte ed and all remaining bits set.
    if y[31] == 0x7f && y[1..31] == [0xff; 30] && y[0] >= 0xed {
        return None;
    }
    // The two possible signs have the same order. Undecodable points are left
    // to the signature verifier, as required by the controller key interface.
    if CompressedEdwardsY(y)
        .decompress()
        .is_some_and(|point| point.is_small_order())
    {
        return None;
    }
    Some(encoded)
}

pub fn ed25519_sign(seed: &[u8; 32], message: &[u8]) -> [u8; 64] {
    let key = Ed25519KeyPair::from_seed_unchecked(seed).expect("Ed25519 seed is 32 bytes");
    key.sign(message)
        .as_ref()
        .try_into()
        .expect("Ed25519 signatures are 64 bytes")
}

pub fn ed25519_verify(public_key: &[u8; 32], message: &[u8], signed: &[u8]) -> bool {
    signature::UnparsedPublicKey::new(&signature::ED25519, public_key)
        .verify(message, signed)
        .is_ok()
}

/// Incremental hashing keeps platform array traversal and local-reference lifetime outside core.
pub struct Sha512(Context);

impl Sha512 {
    pub fn new() -> Self {
        Self(Context::new(&SHA512))
    }

    pub fn update(&mut self, part: &[u8]) {
        self.0.update(part);
    }

    pub fn finish(self) -> [u8; 64] {
        self.0
            .finish()
            .as_ref()
            .try_into()
            .expect("SHA512 digest is 64 bytes")
    }
}

struct OutputLen(usize);

impl hkdf::KeyType for OutputLen {
    fn len(&self) -> usize {
        self.0
    }
}

pub fn derive(input: &[u8], salt: &[u8], info: &[u8], output: &mut [u8]) {
    let secret = hkdf::Salt::new(hkdf::HKDF_SHA512, salt).extract(input);
    secret
        .expand(&[info], OutputLen(output.len()))
        .and_then(|key| key.fill(output))
        .expect("validated HKDF-SHA512 output length");
}

pub(super) fn hkdf32(input: &[u8], salt: &[u8], info: &[u8]) -> [u8; 32] {
    let mut key = [0; 32];
    derive(input, salt, info, &mut key);
    key
}

pub fn counter_nonce(counter: u64) -> [u8; 12] {
    let mut nonce = [0; 12];
    nonce[4..].copy_from_slice(&counter.to_le_bytes());
    nonce
}

pub struct StreamKey(LessSafeKey);

impl StreamKey {
    pub fn new(key: &[u8]) -> Option<Self> {
        UnboundKey::new(&CHACHA20_POLY1305, key)
            .ok()
            .map(|key| Self(LessSafeKey::new(key)))
    }

    pub fn seal(&self, nonce: [u8; 12], aad: &[u8], plaintext: &[u8]) -> Option<Vec<u8>> {
        let mut wire = Vec::with_capacity(plaintext.len() + TAG_LEN);
        wire.extend_from_slice(plaintext);
        self.seal_owned(nonce, aad, wire)
    }

    pub fn seal_owned(&self, nonce: [u8; 12], aad: &[u8], mut wire: Vec<u8>) -> Option<Vec<u8>> {
        self.0
            .seal_in_place_append_tag(
                Nonce::assume_unique_for_key(nonce),
                Aad::from(aad),
                &mut wire,
            )
            .ok()?;
        Some(wire)
    }

    pub fn open(&self, nonce: [u8; 12], aad: &[u8], sealed: &mut [u8]) -> Option<usize> {
        // ring authenticates in place and wipes the plaintext region on failure.
        self.0
            .open_in_place(Nonce::assume_unique_for_key(nonce), Aad::from(aad), sealed)
            .ok()
            .map(|plaintext| plaintext.len())
    }
}

#[derive(Debug, PartialEq, Eq)]
pub enum SignatureError {
    Syntax,
    Integer,
    RawSize,
}

pub fn ecdsa_raw_to_der(raw: &[u8]) -> Result<Vec<u8>, SignatureError> {
    let raw: &[u8; 64] = raw.try_into().map_err(|_| SignatureError::RawSize)?;
    let mut der = Vec::with_capacity(72);
    der.extend_from_slice(&[0x30, 0]);
    for half in raw.chunks_exact(32) {
        let first = half.iter().position(|&b| b != 0).unwrap_or(31);
        let magnitude = &half[first..];
        let padded = magnitude[0] >= 0x80;
        der.extend_from_slice(&[2, magnitude.len() as u8 + u8::from(padded)]);
        if padded {
            der.push(0);
        }
        der.extend_from_slice(magnitude);
    }
    der[1] = (der.len() - 2) as u8;
    Ok(der)
}

/// Consume a BER length; only the outer constructed sequence may use indefinite form.
fn length(input: &mut &[u8]) -> Result<Option<usize>, SignatureError> {
    let (&first, rest) = input.split_first().ok_or(SignatureError::Syntax)?;
    *input = rest;
    match first {
        0..=127 => Ok(Some(usize::from(first))),
        128 => Ok(None),
        129..=132 => {
            let (octets, rest) = input
                .split_at_checked(usize::from(first - 128))
                .ok_or(SignatureError::Syntax)?;
            *input = rest;
            Ok(Some(
                octets
                    .iter()
                    .fold(0, |size, &b| (size << 8) | usize::from(b)),
            ))
        }
        _ => Err(SignatureError::Syntax),
    }
}

fn integer<'a>(sequence: &mut &'a [u8]) -> Result<&'a [u8], SignatureError> {
    *sequence = sequence.strip_prefix(&[2]).ok_or(SignatureError::Syntax)?;
    let size = length(sequence)?.ok_or(SignatureError::Syntax)?;
    let (value, rest) = sequence
        .split_at_checked(size)
        .ok_or(SignatureError::Syntax)?;
    match value {
        [] => Err(SignatureError::Syntax),
        [0, second, ..] if *second < 0x80 => Err(SignatureError::Syntax),
        [0xff, second, ..] if *second >= 0x80 => Err(SignatureError::Syntax),
        _ => {
            *sequence = rest;
            Ok(value)
        }
    }
}

pub fn ecdsa_der_to_raw(der: &[u8]) -> Result<[u8; 64], SignatureError> {
    let mut sequence = der.strip_prefix(&[0x30]).ok_or(SignatureError::Syntax)?;
    match length(&mut sequence)? {
        None => {
            sequence = sequence
                .strip_suffix(&[0, 0])
                .ok_or(SignatureError::Syntax)?
        }
        Some(size) if size != sequence.len() => return Err(SignatureError::Syntax),
        Some(_) => {}
    }
    let components = [integer(&mut sequence)?, integer(&mut sequence)?];
    if !sequence.is_empty() {
        return Err(SignatureError::Syntax);
    }

    let mut raw = [0; 64];
    for (encoded, out) in components.into_iter().zip(raw.chunks_exact_mut(32)) {
        let bytes = encoded.strip_prefix(&[0]).unwrap_or(encoded);
        if encoded[0] >= 0x80 || bytes.is_empty() || bytes.len() > 32 {
            return Err(SignatureError::Integer);
        }
        out[32 - bytes.len()..].copy_from_slice(bytes);
    }
    Ok(raw)
}
