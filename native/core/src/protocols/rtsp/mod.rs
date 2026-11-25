// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial

//! RTSP text framing for the AirPlay control channel.

#[cfg(test)]
mod tests;

use crate::protocols::control_cipher::{ControlCipher, Error as CipherError};
use std::collections::HashMap;

pub const MAX_HEADER_BYTES: usize = 16 * 1024;
pub const MAX_BODY_BYTES: usize = 1024 * 1024;
const END_OF_HEADER: &[u8] = b"\r\n\r\n";

#[derive(Debug, PartialEq)]
pub struct Request<'a> {
    pub method: String,
    pub path: String,
    pub protocol: String,
    pub headers: HashMap<String, String>,
    pub body: &'a [u8],
}

#[derive(Debug, PartialEq)]
pub struct Parsed<'a> {
    pub messages: Vec<Request<'a>>,
    pub rest: &'a [u8],
}

pub fn parse(mut buffer: &[u8]) -> Result<Parsed<'_>, String> {
    let mut messages = Vec::new();
    while !buffer.is_empty() {
        let prefix = &buffer[..buffer.len().min(MAX_HEADER_BYTES + END_OF_HEADER.len())];
        let Some(end) = prefix
            .windows(END_OF_HEADER.len())
            .position(|w| w == END_OF_HEADER)
        else {
            if buffer.len() > MAX_HEADER_BYTES {
                return Err(format!("RTSP header over {MAX_HEADER_BYTES} bytes"));
            }
            break;
        };

        let text: String = buffer[..end]
            .iter()
            .map(|&b| {
                if b.is_ascii() {
                    char::from(b)
                } else {
                    char::REPLACEMENT_CHARACTER
                }
            })
            .collect();
        let mut lines = text.split("\r\n");
        let mut first = lines.next().unwrap_or_default().splitn(3, ' ');
        let mut headers = HashMap::new();
        let whitespace = |c| matches!(c, '\t'..='\r' | '\u{1c}'..=' ');
        for line in lines {
            if let Some((name, value)) = line.split_once(':') {
                headers.insert(
                    name.trim_matches(whitespace).to_ascii_lowercase(),
                    value.trim_matches(whitespace).to_owned(),
                );
            }
        }
        let size = headers
            .get("content-length")
            .and_then(|v| v.parse::<i32>().ok())
            .unwrap_or_default()
            .max(0) as usize;
        if size > MAX_BODY_BYTES {
            return Err(format!("RTSP body of {size} bytes over {MAX_BODY_BYTES}"));
        }
        let after_header = &buffer[end + END_OF_HEADER.len()..];
        let Some((body, next)) = after_header.split_at_checked(size) else {
            break;
        };
        messages.push(Request {
            method: first.next().unwrap_or_default().to_owned(),
            path: first.next().unwrap_or_default().to_owned(),
            protocol: first.next().unwrap_or("RTSP/1.0").to_owned(),
            headers,
            body,
        });
        buffer = next;
    }
    Ok(Parsed {
        messages,
        rest: buffer,
    })
}

pub(crate) fn header(start: &str, headers: &[(String, String)]) -> String {
    let mut lines = String::from(start);
    lines.push_str("\r\n");
    for (name, value) in headers {
        lines.push_str(name);
        lines.push_str(": ");
        lines.push_str(value);
        lines.push_str("\r\n");
    }
    lines.push_str("\r\n");
    lines
}

pub fn response(
    protocol: &str,
    status: i32,
    reason: Option<&str>,
    cseq: Option<&str>,
    mut headers: Vec<(String, String)>,
    body: &[u8],
) -> Vec<u8> {
    let reason = reason.unwrap_or(match status {
        400 => "Bad Request",
        404 => "Not Found",
        500 => "Internal Server Error",
        _ => "OK",
    });
    let length = body.len().to_string();
    for (name, value) in [("CSeq", cseq), ("Content-Length", Some(length.as_str()))] {
        if let Some(value) = value {
            match headers.iter_mut().find(|(key, _)| key == name) {
                Some((_, old)) => value.clone_into(old),
                None => headers.push((name.to_owned(), value.to_owned())),
            }
        }
    }
    let text = header(&format!("{protocol} {status} {reason}"), &headers);
    let mut wire = Vec::with_capacity(text.len() + body.len());
    wire.extend(
        text.encode_utf16()
            .map(|unit| if unit < 128 { unit as u8 } else { b'?' }),
    );
    wire.extend_from_slice(body);
    wire
}

#[derive(Default)]
pub struct Input {
    encrypted: Vec<u8>,
    plaintext: Vec<u8>,
}

impl Input {
    pub fn pending_encrypted_len(&self) -> usize {
        self.encrypted.len()
    }

    pub fn receive(
        &mut self,
        chunk: &[u8],
        cipher: Option<&mut ControlCipher>,
    ) -> Result<(), CipherError> {
        if let Some(cipher) = cipher {
            self.encrypted.extend_from_slice(chunk);
            let decrypted = cipher.decrypt(&self.encrypted)?;
            self.encrypted.drain(..decrypted.consumed);
            self.plaintext.extend(decrypted.data);
        } else {
            self.plaintext.extend_from_slice(chunk);
        }
        Ok(())
    }

    /// Borrow complete requests and consume their plaintext only after materialization succeeds.
    /// Returning `None` retains the entire batch for retry; parse failures also retain input.
    pub fn deliver<T>(
        &mut self,
        materialize: impl FnOnce(&[Request<'_>]) -> Option<T>,
    ) -> Result<Option<T>, String> {
        let batch = parse(&self.plaintext)?;
        let consumed = self.plaintext.len() - batch.rest.len();
        let result = materialize(&batch.messages);
        if result.is_some() {
            self.plaintext.drain(..consumed);
        }
        Ok(result)
    }
}
