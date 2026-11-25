use super::*;

pub const FEATURE_BITS: [i32; 2] = [0, 64];

pub fn playable_url(url: &[u16], iphone_loads_app_schemes: bool) -> bool {
    let Some(end) = url.iter().position(|&unit| unit == b':' as u16) else {
        return false;
    };
    let scheme = String::from_utf16_lossy(&url[..end]).to_lowercase();
    match scheme.as_str() {
        "http" | "https" => true,
        "file" | "content" | "asset" | "rawresource" | "android.resource" | "skd" => false,
        _ => {
            iphone_loads_app_schemes
                && scheme
                    .as_bytes()
                    .first()
                    .is_some_and(u8::is_ascii_lowercase)
                && scheme.bytes().all(|byte| {
                    byte.is_ascii_lowercase()
                        || byte.is_ascii_digit()
                        || matches!(byte, b'+' | b'.' | b'-')
                })
        }
    }
}

pub fn features_ex(big_endian: &[u8]) -> Value {
    let mut bytes: Vec<u8> = big_endian.iter().rev().copied().collect();
    while bytes.last() == Some(&0) {
        bytes.pop();
    }
    const ALPHABET: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut encoded = String::new();
    for chunk in bytes.chunks(3) {
        let bits = (u32::from(chunk[0]) << 16)
            | (u32::from(*chunk.get(1).unwrap_or(&0)) << 8)
            | u32::from(*chunk.get(2).unwrap_or(&0));
        encoded.push(ALPHABET[(bits >> 18 & 63) as usize] as char);
        encoded.push(ALPHABET[(bits >> 12 & 63) as usize] as char);
        encoded.push(if chunk.len() > 1 {
            ALPHABET[(bits >> 6 & 63) as usize] as char
        } else {
            '='
        });
        encoded.push(if chunk.len() > 2 {
            ALPHABET[(bits & 63) as usize] as char
        } else {
            '='
        });
    }
    text(&encoded)
}
pub fn info(features: Value, allowed: bool) -> Value {
    dict([
        ("videoPlaybackAllowed", Value::Bool(allowed)),
        ("featuresEx", features),
        (
            "playbackCapabilities",
            dict([
                ("supportsOfflineHLS", Value::Bool(false)),
                ("supportsAirPlayVideoWithSharePlay", Value::Bool(false)),
                ("supportsInterstitials", Value::Bool(false)),
                ("supportsIntegratedTimeline", Value::Bool(false)),
                ("supportsAVMetrics", Value::Bool(false)),
                ("supportsUIForAudioOnlyContent", Value::Bool(true)),
                ("supportsFPSSecureStop", Value::Bool(false)),
            ]),
        ),
    ])
}
fn seconds(time: &Value) -> Option<f64> {
    let value = number(get(time, "value")?)?;
    let scale = number(get(time, "timescale")?)?;
    (scale > 0.0).then_some(value / scale)
}
fn millis(seconds: f64) -> i32 {
    ((seconds * 1000.0) as i64).clamp(0, i64::from(i32::MAX)) as i32
}
pub fn cm_time(seconds: f64) -> Value {
    dict([
        ("value", long(java_round(seconds * 1000.0))),
        ("timescale", long(1000)),
        ("flags", long(1)),
        ("epoch", long(0)),
    ])
}
fn range(start: f64, duration: f64) -> Value {
    dict([("start", cm_time(start)), ("duration", cm_time(duration))])
}
fn strip(value: Value) -> Value {
    match value {
        Value::Dict(entries) => Value::Dict(
            entries
                .into_iter()
                .filter(|(_, value)| !matches!(value, Value::Null))
                .map(|(key, value)| (key, strip(value)))
                .collect(),
        ),
        Value::Array(values) => array(
            values
                .into_iter()
                .filter(|value| !matches!(value, Value::Null))
                .map(strip),
        ),
        value => value,
    }
}
pub struct PlayerSnapshot {
    pub prepared: bool,
    pub playing: bool,
    pub position: f64,
    pub duration: f64,
    pub buffered: f64,
}

#[derive(Debug, PartialEq)]
pub struct PlayRequest {
    pub uuid: Value,
    pub url: Vec<u16>,
    pub start_millis: i32,
}

pub fn play(message: &Value, app_schemes: bool) -> Option<PlayRequest> {
    let item = get(message, "item")?;
    let Value::String(url) = get(item, "Content-Location")? else {
        return None;
    };
    if !playable_url(url, app_schemes) {
        return None;
    }
    let start = get(item, "Start-Position-Seconds")
        .and_then(number)
        .or_else(|| get(item, "Start-Position").and_then(seconds));
    Some(PlayRequest {
        uuid: get(item, "uuid").cloned().unwrap_or(Value::Null),
        url: url.clone(),
        start_millis: start.map_or(0, millis),
    })
}

pub fn seek(message: &Value) -> Option<i32> {
    get(message, "time").and_then(seconds).map(millis)
}

pub fn playback_info(id: Value, uuid: Value, state: Option<PlayerSnapshot>) -> Value {
    let ready = state.as_ref().is_some_and(|s| s.prepared);
    let playing = state.as_ref().is_some_and(|s| s.playing);
    let mut info = dict([
        ("item", dict([("uuid", uuid)])),
        ("rate", Value::Double(if playing { 1.0 } else { 0.0 })),
        ("readyToPlay", Value::Bool(ready)),
        ("playbackLikelyToKeepUp", Value::Bool(ready)),
    ]);
    if let Some(state) = state.as_ref().filter(|_| ready) {
        put(&mut info, "position", cm_time(state.position));
        put(&mut info, "duration", cm_time(state.duration));
        put(
            &mut info,
            "seekableTimeRanges",
            array([range(0.0, state.duration)]),
        );
        put(
            &mut info,
            "loadedTimeRanges",
            array([range(0.0, state.buffered)]),
        );
    }
    for name in [
        "droppedVideoFrames",
        "totalVideoFrames",
        "decodedFrameCount",
    ] {
        put(&mut info, name, long(0));
    }
    put(
        &mut info,
        "playbackState",
        text(if !ready {
            "loading"
        } else if playing {
            "playing"
        } else {
            "paused"
        }),
    );
    put(&mut info, "interstitialInfo", dict([]));
    strip(dict([
        ("info", info),
        ("kind", text("response")),
        ("type", text("playbackInfo")),
        ("messageID", id),
    ]))
}

pub fn seek_response(id: Value) -> Value {
    strip(dict([
        ("type", text("seek")),
        ("kind", text("response")),
        ("messageID", id),
    ]))
}

pub fn property(id: Value, key: Value, state: Option<PlayerSnapshot>) -> Value {
    let ready = state.as_ref().filter(|s| s.prepared);
    let value = if key == text("hasEnabledAudio") {
        Value::Bool(true)
    } else if key == text("muted") {
        Value::Bool(false)
    } else if key == text("seekableTimeRanges") {
        ready
            .map(|s| array([range(0.0, s.duration)]))
            .unwrap_or(Value::Null)
    } else if key == text("loadedTimeRanges") {
        ready
            .map(|s| array([range(0.0, s.buffered)]))
            .unwrap_or(Value::Null)
    } else {
        Value::Null
    };
    strip(dict([
        ("key", key),
        ("value", value),
        ("kind", text("response")),
        ("type", text("property")),
        ("messageID", id),
    ]))
}

pub fn error(uuid: Value, code: i32) -> Value {
    strip(dict([
        ("type", text("error")),
        (
            "error",
            dict([("domain", text("")), ("code", long(i64::from(code)))]),
        ),
        ("uuid", uuid),
    ]))
}

pub fn playback_state(playing: bool, uuid: Value) -> Value {
    if playing {
        strip(dict([
            ("type", text("playbackState")),
            ("name", text("playing")),
            ("item", dict([("uuid", uuid)])),
        ]))
    } else {
        dict([("type", text("playbackState")), ("name", text("paused"))])
    }
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct AvailabilitySnapshot {
    pub desired: Option<bool>,
    pub enabled: bool,
    pub ready: bool,
    pub published: Option<bool>,
}

#[derive(Default)]
pub struct Availability {
    state: AvailabilitySnapshot,
}

pub enum AvailabilityEvent {
    Desired(bool),
    Enabled(bool),
    Ready(bool),
    Published(bool),
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum AvailabilityAction {
    Pending,
    Unchanged,
    Publish(bool),
}

impl Availability {
    pub fn restore(state: AvailabilitySnapshot) -> Self {
        Self { state }
    }
    pub fn snapshot(&self) -> AvailabilitySnapshot {
        self.state
    }
    pub fn apply(&mut self, event: AvailabilityEvent) -> AvailabilityAction {
        let state = &mut self.state;
        match event {
            AvailabilityEvent::Desired(value) => state.desired = Some(value),
            AvailabilityEvent::Enabled(value) => {
                if state.enabled != value {
                    state.enabled = value;
                    if !value {
                        state.published = None;
                    }
                }
            }
            AvailabilityEvent::Ready(value) => {
                if state.ready != value {
                    state.ready = value;
                    if !value {
                        state.published = None;
                    }
                }
            }
            AvailabilityEvent::Published(value) => state.published = Some(value),
        }
        match state.desired {
            Some(desired) if state.enabled && state.ready => {
                if state.published == Some(desired) {
                    AvailabilityAction::Unchanged
                } else {
                    AvailabilityAction::Publish(desired)
                }
            }
            _ => AvailabilityAction::Pending,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn url_policy_keeps_remote_app_and_local_schemes_separate() {
        for url in ["http:", "HTTPS://host/path", "https://host/\u{fffd}"] {
            let url: Vec<u16> = url.encode_utf16().collect();
            assert!(playable_url(&url, false));
        }
        for url in ["a:", "APP+2.-://host", "\u{212a}://host"] {
            let url: Vec<u16> = url.encode_utf16().collect();
            assert!(!playable_url(&url, false));
            assert!(playable_url(&url, true));
        }
        for url in [
            "",
            "https",
            "://host",
            "1app:",
            "app_name:",
            " file:",
            "FILE://host",
            "content:",
            "asset:",
            "rawresource:",
            "android.resource:",
            "SKD:",
            "\u{130}:",
        ] {
            assert!(
                !playable_url(&url.encode_utf16().collect::<Vec<_>>(), true),
                "{url}"
            );
        }
        assert!(!playable_url(&[0xd800, b':' as u16], true));
    }

    #[test]
    fn capability_and_availability_contracts() {
        assert_eq!(
            features_ex(&[1, 0, 0, 0, 0x61, 0x56, 0x53, 0xae, 0xe3]),
            text("465TVmEAAAAB")
        );
        assert_eq!(features_ex(&[255]), text("/w=="));
        assert_eq!(
            features_ex(&[255, 0x7f, 255, 255, 255, 0, 0, 0, 1]),
            text("AQAAAP///3//")
        );
        assert_eq!(
            features_ex(&[0x80, 0, 0, 0, 0, 0, 0, 1]),
            text("AQAAAAAAAIA=")
        );
        let mut state = Availability::default();
        assert_eq!(
            state.apply(AvailabilityEvent::Desired(true)),
            AvailabilityAction::Pending
        );
        assert_eq!(
            state.apply(AvailabilityEvent::Enabled(true)),
            AvailabilityAction::Pending
        );
        assert_eq!(
            state.apply(AvailabilityEvent::Ready(true)),
            AvailabilityAction::Publish(true)
        );
        assert_eq!(
            state.apply(AvailabilityEvent::Published(true)),
            AvailabilityAction::Unchanged
        );
        assert_eq!(
            state.apply(AvailabilityEvent::Ready(false)),
            AvailabilityAction::Pending
        );
        assert_eq!(
            state.apply(AvailabilityEvent::Ready(true)),
            AvailabilityAction::Publish(true)
        );
        assert_eq!(java_round(-0.5), 0);
        assert_eq!(java_round(-1.5), -1);
    }
}
