use super::*;

pub fn features_txt(features: i64) -> Value {
    let low = features as u32;
    let high = (features as u64) >> 32;
    text(&if high == 0 {
        format!("0x{low:x}")
    } else {
        format!("0x{low:x},0x{high:x}")
    })
}
pub const STATUS_PATTERN: &std::ffi::CStr = c"^HTTP/\\d(?:\\.\\d)? (\\d{3})(?: |$)";

pub struct TxtRecord {
    pub device: Vec<u16>,
    pub disable_audio: bool,
    pub model: Vec<u16>,
    pub version: Vec<u16>,
    pub pairing: Vec<u16>,
    pub key: Vec<u16>,
}

pub fn txt(config: TxtRecord) -> Value {
    dict([
        ("deviceid", Value::String(config.device)),
        (
            "features",
            features_txt(info::features(config.disable_audio)),
        ),
        ("flags", text("0x4")),
        ("model", Value::String(config.model)),
        ("srcvers", Value::String(config.version)),
        ("protovers", text("1.1")),
        ("pi", Value::String(config.pairing)),
        ("pk", Value::String(config.key)),
    ])
}

pub struct ConnectProbe {
    pub host: Vec<u16>,
    pub port: i32,
    pub version: Vec<u16>,
    pub device: Vec<u16>,
}

pub fn connect_probe(input: ConnectProbe) -> Result<Vec<u16>> {
    let ConnectProbe {
        host,
        port,
        version,
        device,
    } = input;
    let host = if host.starts_with(&[91]) && host.ends_with(&[93]) && host.len() >= 2 {
        &host[1..host.len() - 1]
    } else {
        &host
    };
    let host = &host[..host.iter().position(|c| *c == 37).unwrap_or(host.len())];
    let blank = |c: &u16| matches!(*c, 9..=13 | 28..=32 | 160 | 5760 | 8192..=8202 | 8232 | 8233 | 8239 | 8287 | 12288);
    if host.iter().all(blank) {
        return Err("host must not be blank");
    }
    if !(1..=65535).contains(&port) {
        return Err("port must be in 1..65535");
    }
    if version.is_empty() {
        return Err("sourceVersion must not be empty");
    }
    let line_break = |value: &[u16]| value.iter().any(|c| matches!(*c, 10 | 13));
    if line_break(&version) {
        return Err("sourceVersion must not contain a line break");
    }
    if line_break(host) {
        return Err("host must not contain a line break");
    }
    let device: Vec<u16> = device.into_iter().filter(|c| *c != 58).collect();
    if device.is_empty() {
        return Err("deviceId must contain a hexadecimal value");
    }
    if line_break(&device) {
        return Err("deviceId must not contain a line break");
    }
    let mut request: Vec<u16> = "GET /ctrl-int/1/connect HTTP/1.1\r\nHost: "
        .encode_utf16()
        .collect();
    if host.contains(&58) {
        request.push(91);
        request.extend(host);
        request.push(93);
    } else {
        request.extend(host);
    }
    request.extend(format!(":{port}\r\nUser-Agent: AirPlay/").encode_utf16());
    request.extend(version);
    request.extend("\r\nAirPlay-Receiver-Device-ID: ".encode_utf16());
    request.extend(device);
    request.extend("\r\nConnection: close\r\n\r\n".encode_utf16());
    Ok(request)
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct ProbeRetrySnapshot {
    pub attempts: i64,
}

#[derive(Default)]
pub struct ProbeRetry {
    attempts: i64,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ProbeEvent {
    Advance,
    Failed,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ProbeAction {
    Attempt(i64),
    Stop,
    Cancel,
    Wait { millis: i64 },
}

impl ProbeRetry {
    pub fn restore(snapshot: ProbeRetrySnapshot) -> Option<Self> {
        (0..=7).contains(&snapshot.attempts).then_some(Self {
            attempts: snapshot.attempts,
        })
    }
    pub fn snapshot(&self) -> ProbeRetrySnapshot {
        ProbeRetrySnapshot {
            attempts: self.attempts,
        }
    }
    pub fn advance(&mut self, event: ProbeEvent, closed: bool) -> ProbeAction {
        match event {
            ProbeEvent::Advance => {
                if closed || self.attempts == 7 {
                    return ProbeAction::Stop;
                }
                self.attempts += 1;
                ProbeAction::Attempt(self.attempts)
            }
            ProbeEvent::Failed => {
                if closed {
                    ProbeAction::Cancel
                } else if self.attempts < 7 {
                    ProbeAction::Wait { millis: 1500 }
                } else {
                    ProbeAction::Stop
                }
            }
        }
    }
}

#[derive(Default)]
pub struct ProbeLine {
    bytes: Vec<u8>,
}

pub enum ProbeInput {
    Byte(u8),
    EndOfLine,
    EndOfStream,
}

#[derive(Debug, PartialEq, Eq)]
pub enum ProbeRead {
    Pending,
    Complete(Option<Vec<u8>>),
}

impl ProbeLine {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn feed(&mut self, input: ProbeInput) -> Result<ProbeRead> {
        match input {
            ProbeInput::EndOfStream => Ok(ProbeRead::Complete(if self.bytes.is_empty() {
                None
            } else {
                Some(std::mem::take(&mut self.bytes))
            })),
            ProbeInput::EndOfLine => {
                if self.bytes.last() == Some(&13) {
                    self.bytes.pop();
                }
                Ok(ProbeRead::Complete(Some(std::mem::take(&mut self.bytes))))
            }
            ProbeInput::Byte(byte) => {
                if self.bytes.len() >= 8192 {
                    return Err("AirPlay control probe status line over 8192 bytes");
                }
                self.bytes.push(byte);
                Ok(ProbeRead::Pending)
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn probe_attempts_cancel_and_exhaust_without_a_final_wait() {
        let mut state = ProbeRetry::default();
        assert_eq!(state.advance(ProbeEvent::Advance, true), ProbeAction::Stop);
        for attempt in 1..=7 {
            assert_eq!(
                state.advance(ProbeEvent::Advance, false),
                ProbeAction::Attempt(attempt)
            );
            assert_eq!(
                state.advance(ProbeEvent::Failed, false),
                if attempt < 7 {
                    ProbeAction::Wait { millis: 1500 }
                } else {
                    ProbeAction::Stop
                }
            );
        }
        assert_eq!(state.advance(ProbeEvent::Advance, false), ProbeAction::Stop);
        assert_eq!(state.advance(ProbeEvent::Failed, true), ProbeAction::Cancel);
    }
}
