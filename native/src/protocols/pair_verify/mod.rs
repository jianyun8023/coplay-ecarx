// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial

use super::crypto::{
    controller_public_key, ed25519_sign, ed25519_verify, hkdf32, random32, x25519_pair,
    x25519_shared, SecureRandom, StreamKey,
};
use super::tlv8::{decode, encode};

struct Transcript {
    controller: Vec<u8>,
    accessory: [u8; 32],
}

/// Accessory control-channel keys, crossed against the controller's read/write roles.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct ControlKeys {
    pub read: [u8; 32],
    pub write: [u8; 32],
}

pub struct PairVerify {
    private_seed: Vec<u8>,
    accessory_id: Vec<u8>,
    transcript: Option<Transcript>,
    cipher: Option<StreamKey>,
    shared: Option<[u8; 32]>,
    controller_id: Option<Vec<u8>>,
    keys: Option<ControlKeys>,
}

fn error(state: u8) -> Vec<u8> {
    encode(&[(6, &[state]), (7, &[2])])
}

impl PairVerify {
    pub fn new(seed: Vec<u8>, accessory_id: Vec<u8>) -> Self {
        Self {
            private_seed: seed,
            accessory_id,
            transcript: None,
            cipher: None,
            shared: None,
            controller_id: None,
            keys: None,
        }
    }

    pub fn shared_secret(&self) -> Option<&[u8; 32]> {
        self.shared.as_ref()
    }

    pub fn controller_id(&self) -> Option<&[u8]> {
        self.controller_id.as_deref()
    }

    pub fn verified(&self) -> bool {
        self.keys.is_some()
    }

    pub fn control_keys(&self) -> Option<&ControlKeys> {
        self.keys.as_ref()
    }

    /// Process wire TLV, requesting entropy and stored identity only at their handshake steps.
    pub fn handle(
        &mut self,
        random: SecureRandom<'_>,
        body: &[u8],
        lookup: impl FnOnce(&[u8]) -> Option<Vec<u8>>,
    ) -> Vec<u8> {
        self.handle_with_rng(body, lookup, || random32(random))
    }

    fn handle_with_rng(
        &mut self,
        body: &[u8],
        lookup: impl FnOnce(&[u8]) -> Option<Vec<u8>>,
        fresh: impl FnOnce() -> Option<[u8; 32]>,
    ) -> Vec<u8> {
        let mut fields = decode(body);
        let state = fields
            .get(&6)
            .and_then(|bytes| bytes.first())
            .copied()
            .unwrap_or(0);
        match state {
            1 => {
                let Some(controller) = fields.remove(&3) else {
                    return error(2);
                };
                let Some(seed) = fresh() else { return error(1) };
                self.begin(controller, seed)
            }
            3 => {
                let Some(sealed) = fields.remove(&5) else {
                    return error(4);
                };
                self.authenticate(sealed, lookup)
            }
            other => error(other),
        }
    }

    fn begin(&mut self, controller: Vec<u8>, ephemeral_seed: [u8; 32]) -> Vec<u8> {
        let (private, accessory) = x25519_pair(ephemeral_seed);
        // M3 uses the most recently exchanged public keys even when this agreement fails.
        let transcript = self.transcript.insert(Transcript {
            controller,
            accessory,
        });
        let Some(peer) = transcript.controller.first_chunk::<32>() else {
            return error(1);
        };
        let Some(secret) = x25519_shared(private, *peer) else {
            return error(1);
        };
        self.shared = Some(secret);
        let key = hkdf32(
            &secret,
            b"Pair-Verify-Encrypt-Salt",
            b"Pair-Verify-Encrypt-Info",
        );
        let cipher = self.cipher.insert(StreamKey::new(&key).unwrap());
        let Some(seed) = self.private_seed.first_chunk::<32>() else {
            return error(1);
        };
        let signed = [&accessory[..], &self.accessory_id, &transcript.controller].concat();
        let signature = ed25519_sign(seed, &signed);
        let identity = encode(&[(1, &self.accessory_id), (10, &signature)]);
        let Some(sealed) = cipher.seal(*b"\0\0\0\0PV-Msg02", &[], &identity) else {
            return error(1);
        };
        encode(&[(6, &[2]), (3, &accessory), (5, &sealed)])
    }

    fn authenticate(
        &mut self,
        mut sealed: Vec<u8>,
        lookup: impl FnOnce(&[u8]) -> Option<Vec<u8>>,
    ) -> Vec<u8> {
        let (Some(cipher), Some(transcript), Some(secret)) =
            (&self.cipher, &self.transcript, self.shared)
        else {
            return error(4);
        };
        let Some(length) = cipher.open(*b"\0\0\0\0PV-Msg03", &[], &mut sealed) else {
            return error(3);
        };
        let mut identity = decode(&sealed[..length]);
        let (Some(id), Some(signature)) = (identity.remove(&1), identity.remove(&10)) else {
            return error(4);
        };
        let Some(stored) = lookup(&id) else {
            return error(4);
        };
        let Some(public) = controller_public_key(&stored) else {
            return error(4);
        };
        let signed = [&transcript.controller[..], &id, &transcript.accessory].concat();
        if !ed25519_verify(public, &signed, &signature) {
            return error(4);
        }
        self.keys = Some(ControlKeys {
            read: hkdf32(&secret, b"Control-Salt", b"Control-Write-Encryption-Key"),
            write: hkdf32(&secret, b"Control-Salt", b"Control-Read-Encryption-Key"),
        });
        self.controller_id = Some(id);
        encode(&[(6, &[4])])
    }
}

#[cfg(test)]
mod tests;
