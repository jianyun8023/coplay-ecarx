//! Complete accessory MFiSAP /auth-setup protocol; certificate/signature effects are platform-owned.
//! Compared with LIVI 6ac88bab7351a39b0cffac20c5dcf92ca848319b livi-cp/auth_setup.rs.
//! This ports our existing MFI/BAA behavior, not its Tokio signer runtime or implementation.
use super::crypto::{random32, x25519_shared, KeyPair, SecureRandom};
use aes::cipher::{KeyIvInit, StreamCipher};
use ring::digest::{self, SHA1_FOR_LEGACY_USE_ONLY, SHA256};

#[derive(Debug)]
pub enum Error {
    Random,
    Agreement,
}
pub enum Start {
    Ignored,
    Ready(Sap),
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Challenge {
    MfiSha1,
    MfiSha256,
    BaaTranscript,
}

pub enum Certificates<'a> {
    Mfi {
        certificate: &'a [u8],
    },
    Baa {
        leaf: &'a [u8],
        intermediate: &'a [u8],
    },
}

pub struct Response {
    pub wire: Vec<u8>,
}

pub struct EncryptedSignature(Vec<u8>);

pub struct Sap {
    public: [u8; 32],
    peer: [u8; 32],
    key: [u8; 16],
    iv: [u8; 16],
}
fn hash(algorithm: &'static digest::Algorithm, parts: &[&[u8]]) -> Vec<u8> {
    let mut context = digest::Context::new(algorithm);
    for p in parts {
        context.update(p)
    }
    context.finish().as_ref().to_vec()
}
fn aes_ctr(key: &[u8; 16], iv: &[u8; 16], mut value: Vec<u8>) -> Vec<u8> {
    ctr::Ctr128BE::<aes::Aes128>::new(key.into(), iv.into()).apply_keystream(&mut value);
    value
}
impl Sap {
    pub(crate) fn start(random: SecureRandom<'_>, body: &[u8]) -> Result<Start, Error> {
        if body.len() != 33 || body[0] != 1 {
            return Ok(Start::Ignored);
        }
        Self::new(
            body[1..].try_into().unwrap(),
            random32(random).ok_or(Error::Random)?,
        )
        .map(Start::Ready)
    }
    fn new(peer: [u8; 32], seed: [u8; 32]) -> Result<Self, Error> {
        let pair = KeyPair::x25519(seed);
        let shared = x25519_shared(pair.private, peer).ok_or(Error::Agreement)?;
        // Match the existing NativeCrypto agreement failure, rather than LIVI's invalid-peer null.
        let key = hash(&SHA1_FOR_LEGACY_USE_ONLY, &[b"AES-KEY", &shared])[..16]
            .try_into()
            .unwrap();
        let iv = hash(&SHA1_FOR_LEGACY_USE_ONLY, &[b"AES-IV", &shared])[..16]
            .try_into()
            .unwrap();
        Ok(Self {
            public: pair.public,
            peer,
            key,
            iv,
        })
    }
    pub fn challenge(&self, challenge: Challenge) -> Vec<u8> {
        match challenge {
            Challenge::MfiSha1 => hash(&SHA1_FOR_LEGACY_USE_ONLY, &[&self.public, &self.peer]),
            Challenge::MfiSha256 => hash(&SHA256, &[&self.public, &self.peer]),
            Challenge::BaaTranscript => [self.public.as_slice(), self.peer.as_slice()].concat(),
        }
    }
    pub fn response(
        &self,
        certificates: Certificates<'_>,
        signature: EncryptedSignature,
    ) -> Response {
        let (certificate, intermediate) = match certificates {
            Certificates::Mfi { certificate } => (certificate, None),
            Certificates::Baa { leaf, intermediate } => (leaf, Some(intermediate)),
        };
        let mut out = self.public.to_vec();
        for value in [certificate, signature.0.as_slice()] {
            out.extend_from_slice(&(value.len() as u32).to_be_bytes());
            out.extend_from_slice(value);
        }
        if let Some(value) = intermediate {
            let value = baic(value);
            out.extend_from_slice(&(value.len() as u32).to_be_bytes());
            out.extend(value);
        }
        Response { wire: out }
    }

    pub fn encrypt(&self, signature: Vec<u8>) -> EncryptedSignature {
        EncryptedSignature(aes_ctr(&self.key, &self.iv, signature))
    }
}
fn baic(intermediate: &[u8]) -> Vec<u8> {
    let mut out = b"\xe1\x44baIC".to_vec();
    let n = intermediate.len();
    if n <= 32 {
        out.push((0x70 + n) as u8)
    } else if n <= 255 {
        out.extend_from_slice(&[0x91, n as u8])
    } else if n <= 65535 {
        out.push(0x92);
        out.extend_from_slice(&(n as u16).to_le_bytes())
    } else {
        out.push(0x93);
        out.extend_from_slice(&(n as u32).to_le_bytes())
    }
    out.extend_from_slice(intermediate);
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    fn hex(s: &str) -> Vec<u8> {
        s.as_bytes()
            .chunks_exact(2)
            .map(|p| u8::from_str_radix(std::str::from_utf8(p).unwrap(), 16).unwrap())
            .collect()
    }
    #[test]
    fn aes_ctr128be_matches_nist_sp800_38a_f5_1() {
        // NIST SP 800-38A F.5.1, first two blocks; public non-secret primitive vector.
        let key = hex("2b7e151628aed2a6abf7158809cf4f3c").try_into().unwrap();
        let iv = hex("f0f1f2f3f4f5f6f7f8f9fafbfcfdfeff").try_into().unwrap();
        let plain = hex("6bc1bee22e409f96e93d7e117393172aae2d8a571e03ac9c9eb76fac45af8e51");
        assert_eq!(
            aes_ctr(&key, &iv, plain),
            hex("874d6191b620e3261bef6864990db6ce9806f66b7970fdff8617187bb9fffdff")
        );
    }
    #[test]
    fn baic_boundaries_preserve_short_and_little_endian_length_markers() {
        for (n, prefix) in [
            (32, vec![0x90]),
            (33, vec![0x91, 33]),
            (255, vec![0x91, 255]),
            (256, vec![0x92, 0, 1]),
            (65535, vec![0x92, 255, 255]),
            (65536, vec![0x93, 0, 0, 1, 0]),
        ] {
            let value = baic(&vec![9; n]);
            assert_eq!(&value[..6], b"\xe1\x44baIC");
            assert_eq!(&value[6..6 + prefix.len()], prefix);
            assert_eq!(value.len(), 6 + prefix.len() + n);
        }
    }
    #[test]
    fn malformed_requests_skip_randomness_and_invalid_peer_keeps_agreement_failure() {
        let calls = std::cell::Cell::new(0);
        let random = |buf: &mut [u8]| {
            calls.set(calls.get() + 1);
            assert_eq!(buf.len(), 32);
            buf.fill(1);
            true
        };
        for body in [vec![], vec![0; 33], vec![1; 32], vec![1; 34]] {
            assert!(matches!(Sap::start(&random, &body), Ok(Start::Ignored)));
        }
        assert_eq!(calls.get(), 0);
        let mut body = [0; 33];
        body[0] = 1;
        assert!(matches!(Sap::start(&random, &body), Err(Error::Agreement)));
        assert_eq!(calls.get(), 1);

        // Random failure precedes agreement, even when the peer is invalid.
        let fail = |buf: &mut [u8]| {
            calls.set(calls.get() + 1);
            assert_eq!(buf.len(), 32);
            buf[..16].fill(7);
            false
        };
        assert!(matches!(Sap::start(&fail, &body), Err(Error::Random)));
        assert_eq!(calls.get(), 2);

        body[1..].copy_from_slice(&KeyPair::x25519([2; 32]).public);
        let Ok(Start::Ready(sap)) = Sap::start(&random, &body) else {
            panic!("valid request must consume the injected seed")
        };
        assert_eq!(calls.get(), 3);
        let expected = Sap::new(body[1..].try_into().unwrap(), [1; 32]).unwrap();
        assert_eq!(sap.public, expected.public);
        assert_eq!(sap.key, expected.key);
        assert_eq!(sap.iv, expected.iv);
    }

    #[test]
    fn named_challenges_and_certificates_keep_transcripts_and_response_layout() {
        let sap = Sap::new(KeyPair::x25519([2; 32]).public, [1; 32]).unwrap();
        let transcript = [sap.public.as_slice(), sap.peer.as_slice()].concat();
        assert_eq!(sap.challenge(Challenge::BaaTranscript), transcript);
        for (challenge, algorithm) in [
            (Challenge::MfiSha1, &SHA1_FOR_LEGACY_USE_ONLY),
            (Challenge::MfiSha256, &SHA256),
        ] {
            assert_eq!(
                sap.challenge(challenge),
                digest::digest(algorithm, &transcript).as_ref()
            );
        }
        let signed = b"signature".to_vec();
        let encrypted = aes_ctr(&sap.key, &sap.iv, signed.clone());
        let mut expected = sap.public.to_vec();
        for bytes in [b"leaf".as_slice(), encrypted.as_slice()] {
            expected.extend_from_slice(&(bytes.len() as u32).to_be_bytes());
            expected.extend_from_slice(bytes);
        }
        assert_eq!(
            sap.response(
                Certificates::Mfi {
                    certificate: b"leaf"
                },
                sap.encrypt(signed.clone())
            )
            .wire,
            expected
        );
        let intermediate = baic(b"issuer");
        expected.extend_from_slice(&(intermediate.len() as u32).to_be_bytes());
        expected.extend_from_slice(&intermediate);
        assert_eq!(
            sap.response(
                Certificates::Baa {
                    leaf: b"leaf",
                    intermediate: b"issuer"
                },
                sap.encrypt(signed)
            )
            .wire,
            expected
        );
    }
}
