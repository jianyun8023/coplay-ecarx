// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial

mod srp;

use super::crypto::{
    controller_public_key, ed25519_sign, ed25519_verify, hkdf32, SecureRandom, StreamKey,
};
use super::tlv8::{decode, encode};
use srp::Challenge;

pub struct PairSetup {
    private_seed: Vec<u8>,
    public_key: Vec<u8>,
    accessory_id: Vec<u8>,
    challenge: Option<Challenge>,
    session: Option<[u8; 64]>,
    complete: bool,
}

// M5 suspends while the platform persists the pairing. The keys travel with the
// request because the callback may negotiate a different session before returning.
pub struct Enrollment {
    pub controller_id: Vec<u8>,
    pub controller_key: Vec<u8>,
    session: [u8; 64],
    cipher: StreamKey,
}

pub enum Step {
    Reply(Vec<u8>),
    Save(Enrollment),
}

fn error(state: u8) -> Vec<u8> {
    encode(&[(6, &[state]), (7, &[2])])
}

impl Enrollment {
    /// Finish this request when persistence failed, without marking pairing complete.
    pub fn save_failed(self) -> Vec<u8> {
        error(5)
    }
}

impl PairSetup {
    pub fn new(private_seed: Vec<u8>, public_key: Vec<u8>, accessory_id: Vec<u8>) -> Self {
        Self {
            private_seed,
            public_key,
            accessory_id,
            challenge: None,
            session: None,
            complete: false,
        }
    }

    pub fn complete(&self) -> bool {
        self.complete
    }

    pub fn handle(&mut self, random: SecureRandom<'_>, body: &[u8]) -> Step {
        self.respond(body, || Challenge::generate(random))
    }

    fn respond(&mut self, body: &[u8], challenge: impl FnOnce() -> Option<Challenge>) -> Step {
        let mut fields = decode(body);
        let state = fields
            .get(&6)
            .and_then(|bytes| bytes.first())
            .copied()
            .unwrap_or(0);
        let reply = match state {
            1 => match challenge() {
                Some(challenge) => self.offer(challenge),
                None => error(1),
            },
            3 => {
                let proof = self
                    .challenge
                    .as_ref()
                    .and_then(|challenge| challenge.prove(fields.get(&3)?, fields.get(&4)?));
                match proof {
                    Some(valid) => {
                        self.session = Some(valid.session);
                        encode(&[(6, &[4]), (4, &valid.server)])
                    }
                    None => error(4),
                }
            }
            5 => {
                let (Some(session), Some(sealed)) = (self.session, fields.remove(&5)) else {
                    return Step::Reply(error(6));
                };
                return Self::enroll(session, sealed);
            }
            other => error(other),
        };
        Step::Reply(reply)
    }

    fn offer(&mut self, challenge: Challenge) -> Vec<u8> {
        let challenge = self.challenge.insert(challenge);
        encode(&[(6, &[2]), (3, &challenge.public), (2, &challenge.salt)])
    }

    fn enroll(session: [u8; 64], mut sealed: Vec<u8>) -> Step {
        let key = hkdf32(
            &session,
            b"Pair-Setup-Encrypt-Salt",
            b"Pair-Setup-Encrypt-Info",
        );
        let cipher = StreamKey::new(&key).unwrap();
        let Some(length) = cipher.open(*b"\0\0\0\0PS-Msg05", &[], &mut sealed) else {
            return Step::Reply(error(5));
        };
        let mut fields = decode(&sealed[..length]);
        let (Some(controller_id), Some(controller_key), Some(signature)) =
            (fields.remove(&1), fields.remove(&3), fields.remove(&10))
        else {
            return Step::Reply(error(6));
        };
        let Some(public) = controller_public_key(&controller_key) else {
            return Step::Reply(error(6));
        };
        let prefix = hkdf32(
            &session,
            b"Pair-Setup-Controller-Sign-Salt",
            b"Pair-Setup-Controller-Sign-Info",
        );
        let transcript = [&prefix[..], &controller_id, &controller_key].concat();
        if !ed25519_verify(public, &transcript, &signature) {
            return Step::Reply(error(6));
        }
        Step::Save(Enrollment {
            controller_id,
            controller_key,
            session,
            cipher,
        })
    }

    pub fn saved(&mut self, enrollment: Enrollment) -> Vec<u8> {
        let Some(seed) = self.private_seed.first_chunk::<32>() else {
            return error(5);
        };
        let prefix = hkdf32(
            &enrollment.session,
            b"Pair-Setup-Accessory-Sign-Salt",
            b"Pair-Setup-Accessory-Sign-Info",
        );
        let transcript = [&prefix[..], &self.accessory_id, &self.public_key].concat();
        let signature = ed25519_sign(seed, &transcript);
        let identity = encode(&[
            (1, &self.accessory_id),
            (3, &self.public_key),
            (10, &signature),
        ]);
        let Some(sealed) = enrollment.cipher.seal(*b"\0\0\0\0PS-Msg06", &[], &identity) else {
            return error(5);
        };
        self.complete = true;
        encode(&[(6, &[6]), (5, &sealed)])
    }
}

#[cfg(test)]
mod tests;
