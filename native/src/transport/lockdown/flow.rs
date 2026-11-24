use super::{dict, error_code, remaining, string, text, Text, Value};
pub(crate) enum Effect {
    Check,
    Connect(i64),
    Request(Value, i64, bool),
    Generate(Vec<u8>, Text),
    LogSet,
    LogPrepared,
    LogAttempt(i64),
    Trust,
    Sleep(i64),
    Done(Option<Vec<u8>>),
    Error(i64, Text),
}
/// Owned facts persisted by the caller between steps; no Java word layout crosses this boundary.
pub(crate) struct PairSnapshot {
    pub(crate) stage: i64,
    pub(crate) deadline: i64,
    pub(crate) attempt: i64,
    pub(crate) retry_millis: i64,
    pub(crate) last_sleep_millis: i64,
    pub(crate) label: Text,
    pub(crate) system_buid: Text,
    pub(crate) key: Option<Vec<u8>>,
    pub(crate) wifi: Option<Text>,
    pub(crate) record: Option<Value>,
    pub(crate) response: Option<Value>,
}
pub(crate) struct Pair {
    state: PairSnapshot,
}
impl Pair {
    pub(crate) fn from_snapshot(state: PairSnapshot) -> Self {
        Self { state }
    }
    pub(crate) fn into_snapshot(self) -> PairSnapshot {
        self.state
    }
    fn budget(&self, now: i64, human: bool) -> Result<i64, Effect> {
        remaining(self.state.deadline, now)
            .map(|n| if human { n } else { n.min(5000) })
            .ok_or(Effect::Error(1, Vec::new()))
    }
    fn remote(code: Text) -> Effect {
        Effect::Error(
            if code == text("UserDeniedPairing") {
                2
            } else if code == text("PasswordProtected") {
                3
            } else {
                4
            },
            code,
        )
    }
    fn invalid(message: &str) -> Effect {
        Effect::Error(5, text(message))
    }
    fn error(&self) -> Result<Option<Text>, Effect> {
        error_code(self.state.response.as_ref().unwrap())
            .map_err(|_| Self::invalid("Error was not text or integer"))
    }
    fn request(&self, which: i64, now: i64) -> Effect {
        let human = which == 15;
        let budget = match self.budget(now, human) {
            Ok(n) => n,
            Err(e) => return e,
        };
        let label = Value::Text(self.state.label.clone());
        let value = match which {
            3 => dict(vec![
                ("Label", label),
                ("Request", string("SetValue")),
                ("Key", string("UntrustedHostBUID")),
                ("Value", Value::Text(self.state.system_buid.clone())),
            ]),
            6 | 9 => dict(vec![
                ("Label", label),
                ("Request", string("GetValue")),
                (
                    "Key",
                    string(if which == 6 {
                        "DevicePublicKey"
                    } else {
                        "WiFiAddress"
                    }),
                ),
            ]),
            15 => dict(vec![
                ("Label", label),
                ("PairRecord", self.state.record.as_ref().unwrap().clone()),
                ("Request", string("Pair")),
                ("ProtocolVersion", string("2")),
                (
                    "PairingOptions",
                    dict(vec![("ExtendedPairingErrors", Value::Bool(true))]),
                ),
            ]),
            _ => unreachable!(),
        };
        Effect::Request(value, budget, human)
    }
    pub(crate) fn step(&mut self, event: i32, cancelled: bool, now: i64) -> Effect {
        // Events: cancellation result=1, effect completed=2, response=3, generated record=4,
        // interrupted sleep=5, local human-response deadline=6. Transport failures never enter 6.
        // Stages alternate the requested effect with its before/after cancellation checks:
        // connect 0..1; SetValue 2..4 (+log 20); DevicePublicKey 5..7; WiFiAddress 8..10;
        // generate/log 11..12; Pair check/log/read/reply 13..16; trust/check/sleep 17..19.
        let result: Result<Effect, Effect> = (|| {
            if event == 5 {
                return Ok(Effect::Error(0, Vec::new()));
            }
            if event == 6 {
                return Ok(Effect::Error(1, Vec::new()));
            }
            if event == 0 {
                return Ok(Effect::Check);
            }
            if event == 3 {
                self.state.stage = match self.state.stage {
                    3 => 4,
                    6 => 7,
                    9 => 10,
                    15 => 16,
                    _ => unreachable!(),
                };
                return Ok(Effect::Check);
            }
            if event == 4 {
                self.state.stage = 12;
                return Ok(Effect::LogPrepared);
            }
            if event == 1 {
                if cancelled {
                    return Ok(Effect::Error(0, Vec::new()));
                }
                let stage = self.state.stage;
                return Ok(match stage {
                    0 => {
                        self.state.stage = 1;
                        Effect::Connect(self.budget(now, false)?)
                    }
                    2 | 5 | 8 => {
                        let next = match stage {
                            2 => 3,
                            5 => 6,
                            _ => 9,
                        };
                        self.state.stage = next;
                        self.request(next, now)
                    }
                    4 => {
                        if let Some(code) = self.error()? {
                            return Ok(Self::remote(code));
                        }
                        self.state.stage = 20;
                        Effect::LogSet
                    }
                    7 | 10 => {
                        if let Some(code) = self.error()? {
                            return Ok(Self::remote(code));
                        }
                        let value = self
                            .state
                            .response
                            .as_ref()
                            .unwrap()
                            .get("Value")
                            .ok_or_else(|| Self::invalid("GetValue response omitted Value"))?;
                        if stage == 7 {
                            self.state.key = Some(match value {
                                Value::Data(b) => b.clone(),
                                _ => return Ok(Self::invalid("DevicePublicKey was not data")),
                            });
                            self.state.stage = 8;
                            Effect::Check
                        } else {
                            self.state.wifi = Some(match value {
                                Value::Text(t) => t.clone(),
                                _ => return Ok(Self::invalid("WiFiAddress was not text")),
                            });
                            self.state.stage = 11;
                            Effect::Generate(
                                self.state.key.as_ref().unwrap().clone(),
                                self.state.wifi.as_ref().unwrap().clone(),
                            )
                        }
                    }
                    13 => {
                        self.state.attempt += 1;
                        self.state.stage = 14;
                        Effect::LogAttempt(self.state.attempt)
                    }
                    16 => match self.error()? {
                        None => Effect::Done(
                            match self.state.response.as_ref().unwrap().get("EscrowBag") {
                                None => None,
                                Some(Value::Data(b)) => Some(b.clone()),
                                _ => return Ok(Self::invalid("EscrowBag was not data")),
                            },
                        ),
                        Some(code) if code == text("PairingDialogResponsePending") => {
                            self.state.stage = 17;
                            Effect::Trust
                        }
                        Some(code) => Self::remote(code),
                    },
                    18 => {
                        self.state.last_sleep_millis = self
                            .state
                            .retry_millis
                            .min(100)
                            .min(self.budget(now, true)?);
                        self.state.stage = 19;
                        Effect::Sleep(self.state.last_sleep_millis)
                    }
                    _ => unreachable!("private Pair cancellation stage"),
                });
            }
            // The platform has completed the requested I/O, log, callback or sleep effect.
            Ok(match self.state.stage {
                1 => {
                    self.state.stage = 2;
                    Effect::Check
                }
                20 => {
                    self.state.stage = 5;
                    Effect::Check
                }
                12 => {
                    self.state.stage = 13;
                    Effect::Check
                }
                14 => {
                    self.state.stage = 15;
                    self.request(15, now)
                }
                17 => {
                    self.state.retry_millis = 1000;
                    self.state.stage = 18;
                    Effect::Check
                }
                19 => {
                    self.state.retry_millis -= self.state.last_sleep_millis;
                    self.state.stage = if self.state.retry_millis > 0 { 18 } else { 13 };
                    Effect::Check
                }
                _ => unreachable!("private Pair effect stage"),
            })
        })();
        result.unwrap_or_else(|e| e)
    }
}

pub(crate) fn pair_record(
    device_certificate: Vec<u8>,
    host_certificate: Vec<u8>,
    host_id: Text,
    root_certificate: Vec<u8>,
    system_buid: Text,
) -> Value {
    dict(vec![
        ("DeviceCertificate", Value::Data(device_certificate)),
        ("HostCertificate", Value::Data(host_certificate)),
        ("HostID", Value::Text(host_id)),
        ("RootCertificate", Value::Data(root_certificate)),
        ("SystemBUID", Value::Text(system_buid)),
    ])
}

#[derive(Clone, Copy)]
pub(crate) enum ServiceStage {
    ConnectLockdown,
    StartSession,
    SessionResponse,
    StartService,
    ServiceResponse,
    Done,
    Finished,
}
pub(crate) enum ServiceInput {
    ConnectLockdown,
    StartSession {
        label: Text,
        host_id: Text,
        system_buid: Text,
    },
    SessionResponse(Value),
    StartService(Text),
    ServiceResponse(Value),
    Done,
}
pub(crate) enum ServiceEffect {
    Connect { port: i64, timeout: i64 },
    Request(Value, i64),
    EnableTls(i64),
    OpenService { port: i64, timeout: i64, tls: bool },
    Done,
    Error(i64, Text),
}

pub(crate) fn service_step(input: ServiceInput) -> (ServiceStage, ServiceEffect) {
    match input {
        ServiceInput::ConnectLockdown => (
            ServiceStage::StartSession,
            ServiceEffect::Connect {
                port: 62078,
                timeout: 5000,
            },
        ),
        ServiceInput::StartSession {
            label,
            host_id,
            system_buid,
        } => (
            ServiceStage::SessionResponse,
            ServiceEffect::Request(
                dict(vec![
                    ("Label", Value::Text(label)),
                    ("Request", string("StartSession")),
                    ("HostID", Value::Text(host_id)),
                    ("SystemBUID", Value::Text(system_buid)),
                ]),
                5000,
            ),
        ),
        ServiceInput::SessionResponse(response) => (
            ServiceStage::StartService,
            match service_response(&response, true) {
                Ok(_) => ServiceEffect::EnableTls(5000),
                Err((reason, text)) => ServiceEffect::Error(reason, text),
            },
        ),
        ServiceInput::StartService(service) => (
            ServiceStage::ServiceResponse,
            ServiceEffect::Request(
                dict(vec![
                    ("Request", string("StartService")),
                    ("Service", Value::Text(service)),
                ]),
                5000,
            ),
        ),
        ServiceInput::ServiceResponse(response) => (
            ServiceStage::Done,
            match service_response(&response, false) {
                Ok((port, tls)) => ServiceEffect::OpenService {
                    port,
                    timeout: 5000,
                    tls,
                },
                Err((reason, text)) => ServiceEffect::Error(reason, text),
            },
        ),
        ServiceInput::Done => (ServiceStage::Finished, ServiceEffect::Done),
    }
}

fn service_response(response: &Value, session: bool) -> Result<(i64, bool), (i64, Text)> {
    let request = if session {
        "StartSession"
    } else {
        "StartService"
    };
    match error_code(response) {
        Err(_) => {
            return Err((
                0,
                text(&format!("{request} response Error was not text or integer")),
            ))
        }
        Ok(Some(code)) => {
            // Classify the Lockdown rejection here so the platform carries a structured code, not text.
            let reason = rejection_reason(&code);
            let mut t = text(&format!("Lockdown {request} failed: "));
            t.extend(code);
            return Err((reason, t));
        }
        _ => {}
    }
    if session {
        return match response.get("EnableSessionSSL") {
            Some(Value::Bool(true)) => Ok((0, true)),
            Some(Value::Bool(false)) => Err((0, text("StartSession did not enable TLS"))),
            _ => Err((
                0,
                text("StartSession response omitted boolean EnableSessionSSL"),
            )),
        };
    }
    let port = match response.get("Port") {
        Some(Value::Int(n)) => *n,
        _ => return Err((0, text("StartService response omitted integer Port"))),
    };
    if !(1..=65535).contains(&port) {
        return Err((0, text("StartService returned an invalid Port")));
    }
    Ok((
        port,
        matches!(response.get("EnableServiceSSL"), Some(Value::Bool(true))),
    ))
}

/// Structured Lockdown rejection code carried to the platform: 1 = invalid pair record,
/// 2 = invalid host id, 0 = any other failure. The platform no longer string-matches the message.
fn rejection_reason(code: &Text) -> i64 {
    let s = String::from_utf16_lossy(code).to_ascii_lowercase();
    if s.contains("invalidpairrecord") {
        1
    } else if s.contains("invalidhostid") {
        2
    } else {
        0
    }
}

#[cfg(test)]
mod rejection_tests {
    use super::rejection_reason;

    #[test]
    fn rejection_reason_classifies_lockdown_codes_structurally() {
        let code = |s: &str| -> Vec<u16> { s.encode_utf16().collect() };
        assert_eq!(rejection_reason(&code("InvalidPairRecord")), 1);
        assert_eq!(rejection_reason(&code("InvalidHostID")), 2);
        assert_eq!(rejection_reason(&code("invalidpairrecord")), 1);
        assert_eq!(rejection_reason(&code("InvalidHostId")), 2);
        assert_eq!(rejection_reason(&code("SomeOtherError")), 0);
        assert_eq!(rejection_reason(&code("")), 0);
    }
}
