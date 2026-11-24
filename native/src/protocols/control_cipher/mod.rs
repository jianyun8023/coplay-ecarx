// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial

use ring::aead::{Aad, LessSafeKey, Nonce, UnboundKey, CHACHA20_POLY1305, NONCE_LEN};

mod jni;
#[cfg(test)]
mod tests;

const MAX_PAYLOAD: usize = 16 * 1024;

#[derive(Debug, PartialEq, Eq)]
pub enum Error {
    InvalidKey,
    AuthFailed,
    SealFailed,
}

pub struct Decrypted {
    pub data: Vec<u8>,
    pub consumed: usize,
}

pub struct ControlCipher {
    read_key: Option<LessSafeKey>,
    read_counter: u64,
    write_key: Option<LessSafeKey>,
    write_counter: u64,
}

fn frame_nonce(counter: u64) -> Nonce {
    let mut bytes = [0; NONCE_LEN];
    bytes[4..].copy_from_slice(&counter.to_le_bytes());
    Nonce::assume_unique_for_key(bytes)
}

impl ControlCipher {
    pub fn new(read: &[u8], write: &[u8]) -> Self {
        let bind = |bytes: &[u8]| {
            UnboundKey::new(&CHACHA20_POLY1305, bytes)
                .ok()
                .map(LessSafeKey::new)
        };
        Self {
            read_key: bind(read),
            read_counter: 0,
            write_key: bind(write),
            write_counter: 0,
        }
    }

    pub fn encrypt(&mut self, plain: &[u8]) -> Result<Vec<u8>, Error> {
        let key = self.write_key.as_ref().ok_or(Error::InvalidKey)?;
        let frames = plain.chunks(MAX_PAYLOAD).len().max(1);
        let overhead = 2 + CHACHA20_POLY1305.tag_len();
        let mut wire = Vec::with_capacity(plain.len() + frames * overhead);
        let mut remaining = plain;

        // Even an empty write carries a length and an authentication tag.
        loop {
            let (payload, rest) = remaining.split_at(remaining.len().min(MAX_PAYLOAD));
            let header = (payload.len() as u16).to_le_bytes();
            wire.extend_from_slice(&header);
            let start = wire.len();
            wire.extend_from_slice(payload);
            let tag = key
                .seal_in_place_separate_tag(
                    frame_nonce(self.write_counter),
                    Aad::from(header),
                    &mut wire[start..],
                )
                .map_err(|_| Error::SealFailed)?;
            wire.extend_from_slice(tag.as_ref());
            self.write_counter = self.write_counter.wrapping_add(1);
            if rest.is_empty() {
                return Ok(wire);
            }
            remaining = rest;
        }
    }

    pub fn decrypt(&mut self, buffer: &[u8]) -> Result<Decrypted, Error> {
        let mut result = Decrypted {
            data: Vec::new(),
            consumed: 0,
        };
        while let Some((header, body)) = buffer[result.consumed..].split_first_chunk::<2>() {
            let payload_len = usize::from(u16::from_le_bytes(*header));
            let Some(sealed) = body.get(..payload_len + CHACHA20_POLY1305.tag_len()) else {
                break;
            };
            let key = self.read_key.as_ref().ok_or(Error::InvalidKey)?;
            let start = result.data.len();
            result.data.extend_from_slice(sealed);
            key.open_in_place(
                frame_nonce(self.read_counter),
                Aad::from(header),
                &mut result.data[start..],
            )
            .map_err(|_| Error::AuthFailed)?;
            result.data.truncate(start + payload_len);
            result.consumed += header.len() + sealed.len();
            self.read_counter = self.read_counter.wrapping_add(1);
        }
        Ok(result)
    }
}
