use super::*;

pub(super) const MAIN_UUID: &str = "b7e6c5a0-1111-4000-8000-000000000001";
const ALT_UUID: &str = "b7e6c5a0-2222-4000-8000-000000000002";
pub fn features(disable_audio: bool) -> i64 {
    let all = 0x615653aee2i64;
    if disable_audio {
        all & !0x10004540a00
    } else {
        all
    }
}
pub fn buffered_enabled(buffered: bool, disable_audio: bool) -> bool {
    buffered && !disable_audio
}

#[derive(Clone, Copy, Default)]
pub struct Insets {
    pub top: i32,
    pub bottom: i32,
    pub left: i32,
    pub right: i32,
}

pub struct Area {
    pub width: i32,
    pub height: i32,
    pub x: i32,
    pub y: i32,
    pub dock: Option<i32>,
}

pub struct Display {
    pub width: i32,
    pub height: i32,
    pub width_mm: Option<i32>,
    pub height_mm: Option<i32>,
    pub fps: i32,
    pub input: i32,
    pub view: Option<Insets>,
    pub safe: Option<Insets>,
    pub draw_outside: Option<bool>,
    pub url: Option<Vec<u16>>,
    pub features: Option<i32>,
    pub areas: Option<Vec<Area>>,
    pub initial: i32,
    pub corner_masks: Option<bool>,
    pub disable_safe: bool,
}
impl Display {
    fn area(&self, area: Option<&Area>, disable_safe: bool) -> Value {
        let view = area
            .map(|a| Insets {
                top: a.y,
                bottom: self.height.wrapping_sub(a.y).wrapping_sub(a.height),
                left: a.x,
                right: self.width.wrapping_sub(a.x).wrapping_sub(a.width),
            })
            .unwrap_or(self.view.unwrap_or_default());
        let rect = |insets: Insets| {
            dict([
                (
                    "widthPixels",
                    int(self
                        .width
                        .wrapping_sub(insets.left)
                        .wrapping_sub(insets.right)),
                ),
                (
                    "heightPixels",
                    int(self
                        .height
                        .wrapping_sub(insets.top)
                        .wrapping_sub(insets.bottom)),
                ),
                ("originXPixels", int(insets.left)),
                ("originYPixels", int(insets.top)),
            ])
        };
        let mut value = rect(view);
        if let Some(dock) = area.and_then(|a| a.dock) {
            put(&mut value, "viewAreaStatusBarEdge", int(dock));
        }
        if !disable_safe {
            let safe = self.safe.unwrap_or_default();
            let clipped = if area.is_none() {
                safe
            } else {
                Insets {
                    top: safe.top.max(view.top),
                    bottom: safe.bottom.max(view.bottom),
                    left: safe.left.max(view.left),
                    right: safe.right.max(view.right),
                }
            };
            let safe = if area.is_some()
                && (clipped.left.wrapping_add(clipped.right) >= self.width
                    || clipped.top.wrapping_add(clipped.bottom) >= self.height)
            {
                view
            } else {
                clipped
            };
            let mut safe = rect(safe);
            put(
                &mut safe,
                "drawUIOutsideSafeArea",
                Value::Bool(self.draw_outside.unwrap_or(true)),
            );
            put(&mut value, "safeArea", safe);
        }
        value
    }
    fn entry(&self, main: bool) -> Value {
        let width_mm = self.width_mm.unwrap_or(200).clamp(1, 2000);
        let height_mm = self
            .height_mm
            .unwrap_or_else(|| {
                (java_round(f64::from(width_mm) * f64::from(self.height) / f64::from(self.width)))
                    as i32
            })
            .clamp(1, 2000);
        let fps = ((self.fps.clamp(30, 60) - 30 + 2) / 5) * 5 + 30;
        let mut value = dict([
            ("uuid", text(if main { MAIN_UUID } else { ALT_UUID })),
            ("type", int(if main { 110 } else { 111 })),
            ("maxFPS", int(fps)),
            ("widthPixels", int(self.width)),
            ("heightPixels", int(self.height)),
            ("widthPhysical", int(width_mm)),
            ("heightPhysical", int(height_mm)),
            ("features", int(self.features.unwrap_or(0x0a))),
            ("primaryInputDevice", int(self.input)),
            ("uiAppearanceMode", int(0)),
            ("uiAppearanceSetting", int(0)),
            ("mapAppearanceMode", int(0)),
            ("mapAppearanceSetting", int(0)),
        ]);
        let areas = self.areas.as_deref().filter(|areas| !areas.is_empty());
        let disable_safe = main && self.disable_safe;
        put(
            &mut value,
            "viewAreas",
            match areas {
                Some(areas) => array(areas.iter().map(|area| self.area(Some(area), disable_safe))),
                None => array([self.area(None, disable_safe)]),
            },
        );
        put(
            &mut value,
            "initialViewArea",
            int(areas.map_or(0, |areas| self.initial.clamp(0, areas.len() as i32 - 1))),
        );
        if main {
            if let Some(corner) = self.corner_masks {
                put(&mut value, "cornerMasks", Value::Bool(corner));
            }
        }
        if areas.is_some_and(|areas| areas.len() > 1) {
            put(&mut value, "viewAreaTransitionControl", Value::Bool(true));
        }
        if let Some(url) = &self.url {
            put(&mut value, "initialURL", Value::String(url.clone()));
        }
        value
    }
}

pub struct Icon {
    pub data: Vec<u8>,
    pub width: i32,
    pub height: i32,
}

pub struct Configuration {
    pub main: Display,
    pub cluster: Option<Display>,
    pub disable_audio: bool,
    pub rate: i32,
    pub microphone: bool,
    pub buffered: bool,
    pub opus_input: bool,
    pub speech_restricted: bool,
    pub call_rate: bool,
    pub hevc: bool,
    pub video: bool,
    pub allowed: bool,
    pub icons: Vec<Icon>,
    pub hid: Vec<Value>,
    pub source_version: Vec<u16>,
    pub model: Vec<u16>,
    pub manufacturer: Vec<u16>,
    pub device_id: Vec<u16>,
    pub bt_mac: Vec<u16>,
    pub device_name: Vec<u16>,
    pub right_hand_drive: bool,
    pub oem_label: Vec<u16>,
}

pub fn build(
    config: &Configuration,
    mut video_features: impl FnMut(i64) -> Result<Value>,
) -> Result<Value> {
    let Configuration {
        main,
        cluster,
        disable_audio,
        rate,
        microphone,
        buffered,
        opus_input,
        speech_restricted,
        call_rate,
        hevc,
        video,
        allowed,
        icons,
        hid,
        ..
    } = config;
    let (
        disable_audio,
        rate,
        microphone,
        buffered,
        opus_input,
        speech_restricted,
        call_rate,
        hevc,
        video,
        allowed,
    ) = (
        *disable_audio,
        *rate,
        *microphone,
        *buffered,
        *opus_input,
        *speech_restricted,
        *call_rate,
        *hevc,
        *video,
        *allowed,
    );
    let resource = |id| {
        dict([
            ("resourceID", int(id)),
            ("transferType", int(1)),
            ("transferPriority", int(100)),
            ("takeConstraint", int(100)),
            ("borrowConstraint", int(100)),
            ("unborrowConstraint", int(100)),
        ])
    };
    let mut value = dict([
        (
            "sourceVersion",
            Value::String(config.source_version.clone()),
        ),
        ("features", long(features(disable_audio))),
        ("statusFlags", long(4)),
        ("model", Value::String(config.model.clone())),
        ("manufacturer", Value::String(config.manufacturer.clone())),
        ("deviceID", Value::String(config.device_id.clone())),
        (
            "bluetoothIDs",
            array([Value::String(config.bt_mac.clone())]),
        ),
        ("name", Value::String(config.device_name.clone())),
        ("rightHandDrive", Value::Bool(config.right_hand_drive)),
        ("keepAliveLowPower", Value::Bool(false)),
        ("keepAliveSendStatsAsBody", Value::Bool(false)),
        (
            "modes",
            dict([
                ("resources", array([resource(1), resource(2)])),
                (
                    "appStates",
                    array([
                        dict([("appStateID", int(2)), ("state", Value::Bool(false))]),
                        dict([("appStateID", int(1)), ("speechMode", int(-1))]),
                        dict([("appStateID", int(3)), ("state", Value::Bool(false))]),
                    ]),
                ),
            ]),
        ),
    ]);
    if !disable_audio {
        let latency = |kind, name: Option<&str>| {
            let mut value = dict([
                ("type", int(kind)),
                ("inputLatencyMicros", long(0)),
                ("outputLatencyMicros", long(0)),
            ]);
            if let Some(name) = name {
                put(&mut value, "audioType", text(name));
            }
            value
        };
        put(
            &mut value,
            "audioLatencies",
            array(
                [
                    (100, None),
                    (100, Some("default")),
                    (100, Some("media")),
                    (100, Some("telephony")),
                    (100, Some("speechRecognition")),
                    (100, Some("alert")),
                    (101, None),
                    (101, Some("default")),
                    (102, Some("default")),
                ]
                .map(|(kind, name)| latency(kind, name)),
            ),
        );
        let pcm = 0x3fc | if rate == 48000 { 0xc000 } else { 0xc00 };
        let speech = if speech_restricted { pcm & !0x3c } else { pcm };
        let mono = 0x154 | if rate == 48000 { 0x4000 } else { 0x400 };
        let opus = 0x70000000;
        let aac = if rate == 48000 { 0x800000 } else { 0x400000 };
        let input = microphone.then_some(mono);
        let wireless_input = microphone.then_some(if opus_input { mono | opus } else { mono });
        let call_input = if call_rate && microphone {
            Some(0x154)
        } else {
            wireless_input
        };
        let format = |kind, name: &str, output, input: Option<i32>| {
            let mut value = dict([
                ("type", int(kind)),
                ("audioType", text(name)),
                ("audioOutputFormats", int(output)),
            ]);
            if let Some(input) = input {
                put(&mut value, "audioInputFormats", int(input));
            }
            value
        };
        let mut formats = vec![
            format(100, "compatibility", pcm, input),
            format(101, "compatibility", pcm, None),
            format(100, "default", speech | opus, wireless_input),
            format(100, "alert", speech | opus, None),
            format(100, "media", pcm, None),
            format(
                100,
                "telephony",
                if call_rate { 0x154 } else { mono | opus },
                call_input,
            ),
            format(100, "speechRecognition", mono | opus, wireless_input),
            format(101, "default", speech | opus, None),
            format(102, "media", aac, None),
        ];
        // iOS 27 opens buffered music with AAC-LC, not PCM or ALAC.
        if buffered {
            formats.push(format(103, "media", aac, None));
        }
        put(&mut value, "audioFormats", array(formats));
    }
    put(
        &mut value,
        "extendedFeatures",
        array([text("vocoderInfo"), text("enhancedRequestCarUI")]),
    );
    let mut displays = vec![main.entry(true)];
    if let Some(cluster) = cluster {
        displays.push(cluster.entry(false));
    }
    put(&mut value, "displays", array(displays));
    put(&mut value, "hidDevices", array(hid.iter().cloned()));
    if !icons.is_empty() {
        put(&mut value, "oemIconVisible", Value::Bool(true));
        put(
            &mut value,
            "oemIconLabel",
            Value::String(config.oem_label.clone()),
        );
        let icons = icons
            .iter()
            .map(|icon| {
                dict([
                    ("imageData", Value::Data(icon.data.clone())),
                    ("widthPixels", int(icon.width)),
                    ("heightPixels", int(icon.height)),
                    ("prerendered", Value::Bool(true)),
                ])
            })
            .collect::<Vec<_>>();
        put(&mut value, "oemIcons", array(icons));
    }
    if hevc {
        put(&mut value, "hevcInfo", dict([]));
    }
    if buffered_enabled(buffered, disable_audio) {
        put(&mut value, "mainBufferedInfo", dict([]));
    }
    if video {
        put(
            &mut value,
            "videoPlaybackInfo",
            super::video::info(video_features(features(disable_audio))?, allowed),
        );
    }
    Ok(value)
}

pub fn view_area(index: i32, count: i32) -> Value {
    dict([
        ("type", text("updateViewArea")),
        (
            "params",
            dict([
                ("uuid", text(MAIN_UUID)),
                ("viewAreaIndex", int(index)),
                ("animationDurationMillis", int(300)),
                (
                    "adjacentViewAreas",
                    array((0..count).filter(|i| *i != index).map(int)),
                ),
            ]),
        ),
    ])
}
