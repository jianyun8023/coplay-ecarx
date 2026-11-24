use super::{dict, error_code, remaining, string, text, Text, Value};
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum PairStage {
    BeforeConnect,
    Connecting,
    BeforeSetValue,
    SettingValue,
    SetValueResponse,
    BeforePublicKey,
    ReadingPublicKey,
    PublicKeyResponse,
    BeforeWifiAddress,
    ReadingWifiAddress,
    WifiAddressResponse,
    GeneratingRecord,
    LoggingPrepared,
    BeforeAttempt,
    LoggingAttempt,
    Pairing,
    PairResponse,
    ReportingTrust,
    BeforeSleep,
    Sleeping,
    LoggingSet,
}

/// Facts reported after executing the previously returned effect.
pub enum PairEvent {
    Continue,
    CancellationChecked { cancelled: bool },
    EffectCompleted,
    Response,
    GeneratedRecord,
    SleepInterrupted,
    ResponseTimedOut,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum PairError {
    Cancelled,
    TimedOut,
    UserDenied,
    PasswordProtected,
    Remote,
    InvalidResponse,
}

pub enum Effect {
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
    Error(PairError, Text),
}
/// Owned facts persisted by the caller between steps; no Java word layout crosses this boundary.
pub struct PairSnapshot {
    pub stage: PairStage,
    pub deadline: i64,
    pub attempt: i64,
    pub retry_millis: i64,
    pub last_sleep_millis: i64,
    pub label: Text,
    pub system_buid: Text,
    pub key: Option<Vec<u8>>,
    pub wifi: Option<Text>,
    pub record: Option<Value>,
    pub response: Option<Value>,
}
pub struct Pair {
    state: PairSnapshot,
}
impl Pair {
    pub fn from_snapshot(state: PairSnapshot) -> Self {
        Self { state }
    }
    pub fn into_snapshot(self) -> PairSnapshot {
        self.state
    }
    fn budget(&self, now: i64, human: bool) -> Result<i64, Effect> {
        remaining(self.state.deadline, now)
            .map(|n| if human { n } else { n.min(5000) })
            .ok_or(Effect::Error(PairError::TimedOut, Vec::new()))
    }
    fn remote(code: Text) -> Effect {
        Effect::Error(
            if code == text("UserDeniedPairing") {
                PairError::UserDenied
            } else if code == text("PasswordProtected") {
                PairError::PasswordProtected
            } else {
                PairError::Remote
            },
            code,
        )
    }
    fn invalid(message: &str) -> Effect {
        Effect::Error(PairError::InvalidResponse, text(message))
    }
    fn error(&self) -> Result<Option<Text>, Effect> {
        error_code(self.state.response.as_ref().unwrap())
            .map_err(|_| Self::invalid("Error was not text or integer"))
    }
    fn request(&self, which: PairStage, now: i64) -> Effect {
        let human = which == PairStage::Pairing;
        let budget = match self.budget(now, human) {
            Ok(n) => n,
            Err(e) => return e,
        };
        let label = Value::Text(self.state.label.clone());
        let value = match which {
            PairStage::SettingValue => dict(vec![
                ("Label", label),
                ("Request", string("SetValue")),
                ("Key", string("UntrustedHostBUID")),
                ("Value", Value::Text(self.state.system_buid.clone())),
            ]),
            PairStage::ReadingPublicKey | PairStage::ReadingWifiAddress => dict(vec![
                ("Label", label),
                ("Request", string("GetValue")),
                (
                    "Key",
                    string(if which == PairStage::ReadingPublicKey {
                        "DevicePublicKey"
                    } else {
                        "WiFiAddress"
                    }),
                ),
            ]),
            PairStage::Pairing => dict(vec![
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
    /// Resume a snapshot after its requested effect. Store response/record facts in the snapshot
    /// before reporting Response/GeneratedRecord. Transport failures are not ResponseTimedOut.
    pub fn step(&mut self, event: PairEvent, now: i64) -> Effect {
        use PairStage::*;
        let result: Result<Effect, Effect> = (|| {
            if matches!(event, PairEvent::SleepInterrupted) {
                return Ok(Effect::Error(PairError::Cancelled, Vec::new()));
            }
            if matches!(event, PairEvent::ResponseTimedOut) {
                return Ok(Effect::Error(PairError::TimedOut, Vec::new()));
            }
            if matches!(event, PairEvent::Continue) {
                return Ok(Effect::Check);
            }
            if matches!(event, PairEvent::Response) {
                self.state.stage = match self.state.stage {
                    SettingValue => SetValueResponse,
                    ReadingPublicKey => PublicKeyResponse,
                    ReadingWifiAddress => WifiAddressResponse,
                    Pairing => PairResponse,
                    _ => unreachable!(),
                };
                return Ok(Effect::Check);
            }
            if matches!(event, PairEvent::GeneratedRecord) {
                self.state.stage = LoggingPrepared;
                return Ok(Effect::LogPrepared);
            }
            if let PairEvent::CancellationChecked { cancelled } = event {
                if cancelled {
                    return Ok(Effect::Error(PairError::Cancelled, Vec::new()));
                }
                let stage = self.state.stage;
                return Ok(match stage {
                    BeforeConnect => {
                        self.state.stage = Connecting;
                        Effect::Connect(self.budget(now, false)?)
                    }
                    BeforeSetValue | BeforePublicKey | BeforeWifiAddress => {
                        let next = match stage {
                            BeforeSetValue => SettingValue,
                            BeforePublicKey => ReadingPublicKey,
                            _ => ReadingWifiAddress,
                        };
                        self.state.stage = next;
                        self.request(next, now)
                    }
                    SetValueResponse => {
                        if let Some(code) = self.error()? {
                            return Ok(Self::remote(code));
                        }
                        self.state.stage = LoggingSet;
                        Effect::LogSet
                    }
                    PublicKeyResponse | WifiAddressResponse => {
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
                        if stage == PublicKeyResponse {
                            self.state.key = Some(match value {
                                Value::Data(b) => b.clone(),
                                _ => return Ok(Self::invalid("DevicePublicKey was not data")),
                            });
                            self.state.stage = BeforeWifiAddress;
                            Effect::Check
                        } else {
                            self.state.wifi = Some(match value {
                                Value::Text(t) => t.clone(),
                                _ => return Ok(Self::invalid("WiFiAddress was not text")),
                            });
                            self.state.stage = GeneratingRecord;
                            Effect::Generate(
                                self.state.key.as_ref().unwrap().clone(),
                                self.state.wifi.as_ref().unwrap().clone(),
                            )
                        }
                    }
                    BeforeAttempt => {
                        self.state.attempt += 1;
                        self.state.stage = LoggingAttempt;
                        Effect::LogAttempt(self.state.attempt)
                    }
                    PairResponse => match self.error()? {
                        None => Effect::Done(
                            match self.state.response.as_ref().unwrap().get("EscrowBag") {
                                None => None,
                                Some(Value::Data(b)) => Some(b.clone()),
                                _ => return Ok(Self::invalid("EscrowBag was not data")),
                            },
                        ),
                        Some(code) if code == text("PairingDialogResponsePending") => {
                            self.state.stage = ReportingTrust;
                            Effect::Trust
                        }
                        Some(code) => Self::remote(code),
                    },
                    BeforeSleep => {
                        self.state.last_sleep_millis = self
                            .state
                            .retry_millis
                            .min(100)
                            .min(self.budget(now, true)?);
                        self.state.stage = Sleeping;
                        Effect::Sleep(self.state.last_sleep_millis)
                    }
                    _ => unreachable!("private Pair cancellation stage"),
                });
            }
            // The platform has completed the requested I/O, log, callback or sleep effect.
            Ok(match self.state.stage {
                Connecting => {
                    self.state.stage = BeforeSetValue;
                    Effect::Check
                }
                LoggingSet => {
                    self.state.stage = BeforePublicKey;
                    Effect::Check
                }
                LoggingPrepared => {
                    self.state.stage = BeforeAttempt;
                    Effect::Check
                }
                LoggingAttempt => {
                    self.state.stage = Pairing;
                    self.request(Pairing, now)
                }
                ReportingTrust => {
                    self.state.retry_millis = 1000;
                    self.state.stage = BeforeSleep;
                    Effect::Check
                }
                Sleeping => {
                    self.state.retry_millis -= self.state.last_sleep_millis;
                    self.state.stage = if self.state.retry_millis > 0 {
                        BeforeSleep
                    } else {
                        BeforeAttempt
                    };
                    Effect::Check
                }
                _ => unreachable!("private Pair effect stage"),
            })
        })();
        result.unwrap_or_else(|e| e)
    }
}

pub fn pair_record(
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

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ServiceStage {
    ConnectLockdown,
    StartSession,
    SessionResponse,
    StartService,
    ServiceResponse,
    Done,
    Finished,
}
pub enum ServiceInput {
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
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ServiceRejection {
    Other,
    InvalidPairRecord,
    InvalidHostId,
}
pub enum ServiceEffect {
    Connect { port: i64, timeout: i64 },
    Request(Value, i64),
    EnableTls(i64),
    OpenService { port: i64, timeout: i64, tls: bool },
    Done,
    Error(ServiceRejection, Text),
}

pub fn service_step(input: ServiceInput) -> (ServiceStage, ServiceEffect) {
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

fn service_response(
    response: &Value,
    session: bool,
) -> Result<(i64, bool), (ServiceRejection, Text)> {
    let request = if session {
        "StartSession"
    } else {
        "StartService"
    };
    match error_code(response) {
        Err(_) => {
            return Err((
                ServiceRejection::Other,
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
            Some(Value::Bool(false)) => Err((
                ServiceRejection::Other,
                text("StartSession did not enable TLS"),
            )),
            _ => Err((
                ServiceRejection::Other,
                text("StartSession response omitted boolean EnableSessionSSL"),
            )),
        };
    }
    let port = match response.get("Port") {
        Some(Value::Int(n)) => *n,
        _ => {
            return Err((
                ServiceRejection::Other,
                text("StartService response omitted integer Port"),
            ))
        }
    };
    if !(1..=65535).contains(&port) {
        return Err((
            ServiceRejection::Other,
            text("StartService returned an invalid Port"),
        ));
    }
    Ok((
        port,
        matches!(response.get("EnableServiceSSL"), Some(Value::Bool(true))),
    ))
}

/// Classify the protocol's rejection text once; numeric JNI reason codes stay on the platform.
fn rejection_reason(code: &Text) -> ServiceRejection {
    let s = String::from_utf16_lossy(code).to_ascii_lowercase();
    if s.contains("invalidpairrecord") {
        ServiceRejection::InvalidPairRecord
    } else if s.contains("invalidhostid") {
        ServiceRejection::InvalidHostId
    } else {
        ServiceRejection::Other
    }
}

#[cfg(test)]
mod rejection_tests {
    use super::{rejection_reason, ServiceRejection};

    #[test]
    fn rejection_reason_classifies_lockdown_codes_structurally() {
        let code = |s: &str| -> Vec<u16> { s.encode_utf16().collect() };
        assert_eq!(
            rejection_reason(&code("InvalidPairRecord")),
            ServiceRejection::InvalidPairRecord
        );
        assert_eq!(
            rejection_reason(&code("InvalidHostID")),
            ServiceRejection::InvalidHostId
        );
        assert_eq!(
            rejection_reason(&code("invalidpairrecord")),
            ServiceRejection::InvalidPairRecord
        );
        assert_eq!(
            rejection_reason(&code("InvalidHostId")),
            ServiceRejection::InvalidHostId
        );
        assert_eq!(
            rejection_reason(&code("SomeOtherError")),
            ServiceRejection::Other
        );
        assert_eq!(rejection_reason(&code("")), ServiceRejection::Other);
    }
}
