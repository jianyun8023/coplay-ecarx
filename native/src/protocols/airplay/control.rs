use super::*;

pub fn remote_stream(stream_id: Option<i64>, data_is_bytes: bool) -> Option<i64> {
    stream_id.filter(|_| data_is_bytes)
}

fn hex_uid(uid: i32) -> String {
    if uid < 0 {
        format!("-{:x}", uid.unsigned_abs())
    } else {
        format!("{uid:x}")
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum IapEnvelope {
    Command,
    Remote,
}

pub enum Command {
    VideoPlaybackAllowed {
        allowed: bool,
    },
    StopUi {
        uuid: Vec<u16>,
    },
    ShowUi {
        uuid: Vec<u16>,
        url: Vec<u16>,
    },
    ForceKeyFrame {
        uuid: Option<Vec<u16>>,
    },
    MapZoom {
        zoom_in: bool,
    },
    Siri {
        action: i32,
    },
    NavigationExit {
        claim: bool,
    },
    IapMessage {
        data: Vec<u8>,
        envelope: IapEnvelope,
    },
    NightMode {
        night: bool,
    },
    HidReport {
        uid: i32,
        report: Vec<u8>,
    },
    PeerReply {
        timing: i32,
        event: i32,
        keep_alive: Option<i32>,
        features: Vec<Value>,
    },
    StreamReply {
        kind: i32,
        port: i32,
    },
    StreamsReply {
        streams: Vec<Value>,
    },
    HidDevice {
        uid: i32,
        name: Vec<u16>,
        descriptor: Vec<u8>,
        display: Vec<u16>,
    },
    Header {
        sequence: i32,
        size: i32,
        stream: Option<i64>,
    },
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum UiRequest {
    None,
    Main,
    Video,
}

#[derive(Debug, PartialEq, Eq)]
pub struct Interpretation {
    pub noisy: bool,
    pub duck: Option<bool>,
    pub ui: UiRequest,
    pub navigation_entity: Option<i32>,
}

pub fn keep_alive_supported(value: &Value) -> bool {
    value == &Value::Bool(true) || value == &long(1)
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SiriAction {
    Request,
    Release,
}

pub fn siri_sequence() -> [SiriAction; 2] {
    [SiriAction::Request, SiriAction::Release]
}

pub fn interpret(kind: &[u16], params: &Value) -> Interpretation {
    let is = |name: &str| kind.iter().copied().eq(name.encode_utf16());
    let noisy = ["modesChanged", "duckAudio", "unduckAudio", "suggestUI"]
        .iter()
        .any(|name| is(name));
    let duck = if is("duckAudio") {
        Some(true)
    } else if is("unduckAudio") {
        Some(false)
    } else {
        None
    };
    let ui = if !is("requestUI") {
        UiRequest::None
    } else if get(params, "url") == Some(&text("videoplayback:")) {
        UiRequest::Video
    } else {
        UiRequest::Main
    };
    let to_int = |value: &Value| match value {
        Value::Int32(n) => Some(*n),
        Value::Int(n) => Some(*n as i64 as i32),
        Value::Float(n) => Some(*n as i32),
        Value::Double(n) => Some(*n as i32),
        _ => None,
    };
    let entity = if is("modesChanged") {
        get(params, "appStates")
            .and_then(|value| {
                if let Value::Array(values) = value {
                    Some(values)
                } else {
                    None
                }
            })
            .and_then(|values| {
                values
                    .iter()
                    .find(|value| get(value, "appStateID").and_then(to_int) == Some(3))
            })
            .and_then(|value| get(value, "entity"))
            .and_then(to_int)
    } else {
        None
    };
    Interpretation {
        noisy,
        duck,
        ui,
        navigation_entity: entity,
    }
}

pub fn command(command: Command) -> Value {
    let params = |kind: &str, params| dict([("type", text(kind)), ("params", params)]);
    match command {
        Command::VideoPlaybackAllowed { allowed } => params(
            "setVideoPlaybackAllowed",
            dict([("videoPlaybackAllowed", Value::Bool(allowed))]),
        ),
        Command::StopUi { uuid } => params("stopUI", dict([("uuid", Value::String(uuid))])),
        Command::ShowUi { uuid, url } => params(
            "showUI",
            dict([("uuid", Value::String(uuid)), ("url", Value::String(url))]),
        ),
        Command::ForceKeyFrame { uuid } => {
            if uuid.is_none() {
                dict([("type", text("forceKeyFrame"))])
            } else {
                params(
                    "forceKeyFrame",
                    dict([("uuid", Value::String(uuid.unwrap()))]),
                )
            }
        }
        Command::MapZoom { zoom_in } => params(
            "changeMapZoomLevel",
            dict([
                ("uuid", text("b7e6c5a0-2222-4000-8000-000000000002")),
                ("zoomDirection", int(if zoom_in { 0 } else { 1 })),
            ]),
        ),
        Command::Siri { action } => params("requestSiri", dict([("siriAction", int(action))])),
        Command::NavigationExit { claim } => params(
            "changeModes",
            dict([
                (
                    "appStates",
                    array([dict([
                        ("appStateID", int(3)),
                        ("state", Value::Bool(claim)),
                    ])]),
                ),
                (
                    "reasonStr",
                    text(if claim {
                        "User requested navigation exit"
                    } else {
                        "Navigation exit arbitration complete"
                    }),
                ),
            ]),
        ),
        Command::IapMessage { data, envelope } => {
            if envelope == IapEnvelope::Command {
                params("iAPSendMessage", dict([("data", Value::Data(data))]))
            } else {
                dict([("params", dict([("data", Value::Data(data))]))])
            }
        }
        Command::NightMode { night } => {
            params("setNightMode", dict([("nightMode", Value::Bool(night))]))
        }
        Command::HidReport { uid, report } => {
            let uid = hex_uid(uid);
            dict([
                ("type", text("hidSendReport")),
                ("uuid", text(&uid)),
                ("hidReport", Value::Data(report)),
            ])
        }
        Command::PeerReply {
            timing,
            event,
            keep_alive,
            features,
        } => {
            let mut response = dict([("timingPort", int(timing)), ("eventPort", int(event))]);
            if let Some(port) = keep_alive {
                put(&mut response, "keepAlivePort", int(port));
            }
            put(&mut response, "enabledFeatures", array(features));
            response
        }
        Command::StreamReply { kind, port } => dict([("type", int(kind)), ("dataPort", int(port))]),
        Command::StreamsReply { streams } => dict([("streams", array(streams))]),
        Command::HidDevice {
            uid,
            name,
            descriptor,
            display,
        } => dict([
            ("hidProductID", long(1)),
            ("hidVendorID", long(2)),
            ("hidCountryCode", long(0)),
            ("uuid", text(&hex_uid(uid))),
            ("name", Value::String(name)),
            ("displayUUID", Value::String(display)),
            ("hidDescriptor", Value::Data(descriptor)),
        ]),
        Command::Header {
            sequence,
            size,
            stream,
        } => {
            let mut headers = Vec::new();
            if let Some(stream) = stream {
                headers.push(("X-Apple-StreamID".into(), stream.to_string()));
            }
            headers.extend([
                (
                    "Content-Type".into(),
                    "application/x-apple-binary-plist".into(),
                ),
                ("Content-Length".into(), size.to_string()),
                ("CSeq".into(), sequence.to_string()),
            ]);
            text(&crate::protocols::rtsp::header(
                "POST /command RTSP/1.0",
                &headers,
            ))
        }
    }
}

#[cfg(test)]
mod remote_stream_tests {
    use super::remote_stream;

    #[test]
    fn remote_stream_requires_an_id_and_byte_data() {
        assert_eq!(remote_stream(Some(5), true), Some(5));
        assert_eq!(remote_stream(Some(5), false), None);
        assert_eq!(remote_stream(None, true), None);
    }
}

#[cfg(test)]
mod command_interpretation_tests {
    use super::*;

    #[test]
    fn command_interprets_noise_duck_and_ui() {
        let read =
            |kind: &str, params| interpret(&kind.encode_utf16().collect::<Vec<_>>(), &params);
        assert_eq!(
            read("duckAudio", dict([])),
            Interpretation {
                noisy: true,
                duck: Some(true),
                ui: UiRequest::None,
                navigation_entity: None,
            }
        );
        assert_eq!(read("unduckAudio", dict([])).duck, Some(false));
        assert_eq!(
            read("requestUI", dict([("url", text("videoplayback:"))])).ui,
            UiRequest::Video
        );
        assert_eq!(
            read("requestUI", dict([("url", text("http://x"))])).ui,
            UiRequest::Main
        );
        assert_eq!(
            read("volume", dict([])),
            Interpretation {
                noisy: false,
                duck: None,
                ui: UiRequest::None,
                navigation_entity: None,
            }
        );
    }

    #[test]
    fn command_extracts_the_navigation_entity_from_app_states() {
        let params = dict([(
            "appStates",
            array([
                dict([("appStateID", int(1)), ("entity", int(7))]),
                dict([("appStateID", int(3)), ("entity", int(42))]),
            ]),
        )]);
        assert_eq!(
            interpret(&"modesChanged".encode_utf16().collect::<Vec<_>>(), &params)
                .navigation_entity,
            Some(42)
        );
    }
}
