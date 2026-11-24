// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial

use num_bigint::BigUint;
use ring::digest::{Context, SHA512};
use ring::rand::{SecureRandom, SystemRandom};
use std::sync::LazyLock;

// RFC 5054 Appendix A selects the 3072-bit modulus from RFC 3526 §4, with g = 5.
const GROUP_HEX: &str = concat!(
    "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD1",
    "29024E088A67CC74020BBEA63B139B22514A08798E3404DD",
    "EF9519B3CD3A431B302B0A6DF25F14374FE1356D6D51C245",
    "E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7ED",
    "EE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3D",
    "C2007CB8A163BF0598DA48361C55D39A69163FA8FD24CF5F",
    "83655D23DCA3AD961C62F356208552BB9ED529077096966D",
    "670C354E4ABC9804F1746C08CA18217C32905E462E36CE3B",
    "E39E772C180E86039B2783A2EC07A28FB5C55DF06F4C52C9",
    "DE2BCBF6955817183995497CEA956AE515D2261898FA0510",
    "15728E5A8AAAC42DAD33170D04507A33A85521ABDF1CBA64",
    "ECFB850458DBEF0A8AEA71575D060C7DB3970F85A6E1E4C7",
    "ABF5AE8CDB0933D71E8C94E04A25619DCEE3D2261AD2EE6B",
    "F12FFA06D98A0864D87602733EC86A64521F2B18177B200C",
    "BBE117577A615D6C770988C0BAD946E208E24FA074E5AB31",
    "43DB5BFCE0FD108E4B82D120A93AD2CAFFFFFFFFFFFFFFFF",
);

struct Group {
    modulus: BigUint,
    generator: BigUint,
    multiplier: BigUint,
    proof_prefix: [u8; 64],
}

static GROUP: LazyLock<Group> = LazyLock::new(|| {
    let modulus = BigUint::parse_bytes(GROUP_HEX.as_bytes(), 16).unwrap();
    let generator = BigUint::from(5u8);
    let encoded = modulus.to_bytes_be();
    let multiplier = BigUint::from_bytes_be(&hash(&[&encoded, &padded(&generator)]));
    let mut proof_prefix = hash(&[&encoded]);
    for (byte, other) in proof_prefix.iter_mut().zip(hash(&[&[5]])) {
        *byte ^= other;
    }
    Group {
        modulus,
        generator,
        multiplier,
        proof_prefix,
    }
});

fn hash(parts: &[&[u8]]) -> [u8; 64] {
    let mut digest = Context::new(&SHA512);
    for part in parts {
        digest.update(part);
    }
    digest.finish().as_ref().try_into().unwrap()
}

fn padded(value: &BigUint) -> Vec<u8> {
    let minimal = value.to_bytes_be();
    let mut field = vec![0; 384usize.saturating_sub(minimal.len())];
    field.extend_from_slice(&minimal);
    field
}

pub(super) struct Challenge {
    pub(super) salt: [u8; 16],
    pub(super) public: Vec<u8>,
    verifier: BigUint,
    secret: BigUint,
}

pub(super) struct Proof {
    pub(super) session: [u8; 64],
    pub(super) server: [u8; 64],
}

impl Challenge {
    pub(super) fn generate() -> Option<Self> {
        let random = SystemRandom::new();
        let mut salt = [0; 16];
        let mut private = [0; 32];
        random.fill(&mut salt).ok()?;
        random.fill(&mut private).ok()?;
        Some(Self::from_secret(salt, private))
    }

    pub(super) fn from_secret(salt: [u8; 16], private: [u8; 32]) -> Self {
        let group = &*GROUP;
        let password = hash(&[b"Pair-Setup:3939"]);
        let exponent = BigUint::from_bytes_be(&hash(&[&salt, &password]));
        let verifier = group.generator.modpow(&exponent, &group.modulus);
        let secret = BigUint::from_bytes_be(&private);
        let ephemeral = group.generator.modpow(&secret, &group.modulus);
        let public = padded(&((&group.multiplier * &verifier + ephemeral) % &group.modulus));
        Self {
            salt,
            public,
            verifier,
            secret,
        }
    }

    pub(super) fn prove(&self, public: &[u8], proof: &[u8]) -> Option<Proof> {
        let group = &*GROUP;
        let client = BigUint::from_bytes_be(public);
        let residue = &client % &group.modulus;
        if residue == BigUint::default() {
            return None;
        }
        let client = padded(&client);
        let scramble = BigUint::from_bytes_be(&hash(&[&client, &self.public]));
        let base = residue * self.verifier.modpow(&scramble, &group.modulus) % &group.modulus;
        let secret = base.modpow(&self.secret, &group.modulus);
        let session = hash(&[&secret.to_bytes_be()]);
        let expected = hash(&[
            &group.proof_prefix,
            &hash(&[b"Pair-Setup"]),
            &self.salt,
            &client,
            &self.public,
            &session,
        ]);
        #[allow(deprecated)]
        ring::constant_time::verify_slices_are_equal(&expected, proof).ok()?;
        let server = hash(&[&client, proof, &session]);
        Some(Proof { session, server })
    }
}

#[cfg(test)]
mod tests;
