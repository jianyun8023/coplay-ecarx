const NAMES: [&str; 12] = [
    "dim/actions/navigation/map",
    "dim/actions/navigation/fullscreenmap",
    "dim/actions/navigation/ongoing",
    "ihu/events/navigation/fullscreenmap",
    "ihu/events/navigation/ongoing",
    "ihu/info/navigation/turn-by-turn/next-turn",
    "ihu/info/navigation/turn-by-turn/icon",
    "ihu/info/navigation/turn-by-turn/lanesupport",
    "ihu/info/phoneprojection",
    "ihu/heartbeat/navigation",
    "ihu/events/navigation/distance",
    "ihu/events/navigation/ETA",
];
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Topic {
    MapAction,
    FullscreenMapAction,
    OngoingAction,
    FullscreenMapEvent,
    OngoingEvent,
    NextTurn,
    Icon,
    LaneSupport,
    Projection,
    Heartbeat,
    Distance,
    Eta,
}

pub const TOPICS: [Topic; 12] = [
    Topic::MapAction,
    Topic::FullscreenMapAction,
    Topic::OngoingAction,
    Topic::FullscreenMapEvent,
    Topic::OngoingEvent,
    Topic::NextTurn,
    Topic::Icon,
    Topic::LaneSupport,
    Topic::Projection,
    Topic::Heartbeat,
    Topic::Distance,
    Topic::Eta,
];
impl Topic {
    pub fn name(self) -> &'static str {
        NAMES[self as usize]
    }
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct TopicSnapshot {
    pub count: i64,
    pub seen: i64,
    pub reported: i64,
    pub reported_count: i64,
    pub retained: bool,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct ObserverSnapshot {
    pub sequence: i64,
    pub map_action: TopicSnapshot,
    pub fullscreen_map_action: TopicSnapshot,
    pub ongoing_action: TopicSnapshot,
    pub fullscreen_map_event: TopicSnapshot,
    pub ongoing_event: TopicSnapshot,
    pub next_turn: TopicSnapshot,
    pub icon: TopicSnapshot,
    pub lane_support: TopicSnapshot,
    pub projection: TopicSnapshot,
    pub heartbeat: TopicSnapshot,
    pub distance: TopicSnapshot,
    pub eta: TopicSnapshot,
}
impl ObserverSnapshot {
    pub fn topic(&self, topic: Topic) -> &TopicSnapshot {
        match topic {
            Topic::MapAction => &self.map_action,
            Topic::FullscreenMapAction => &self.fullscreen_map_action,
            Topic::OngoingAction => &self.ongoing_action,
            Topic::FullscreenMapEvent => &self.fullscreen_map_event,
            Topic::OngoingEvent => &self.ongoing_event,
            Topic::NextTurn => &self.next_turn,
            Topic::Icon => &self.icon,
            Topic::LaneSupport => &self.lane_support,
            Topic::Projection => &self.projection,
            Topic::Heartbeat => &self.heartbeat,
            Topic::Distance => &self.distance,
            Topic::Eta => &self.eta,
        }
    }
}

#[derive(Debug, PartialEq, Eq)]
pub enum Error {
    Suback,
    UnexpectedPacket,
    TopicLength,
}
impl Error {
    pub fn message(&self) -> &'static str {
        match self {
            Self::Suback => "suback",
            Self::UnexpectedPacket => "unexpected-packet",
            Self::TopicLength => "topic-length",
        }
    }
}

#[derive(Debug, PartialEq, Eq)]
pub struct SubscriptionAck {
    pub accepted: usize,
    pub denied: String,
}

pub struct Publication<'a> {
    pub topic: Topic,
    pub payload: &'a [u8],
    pub retained: bool,
}

pub const RETRY_MS: i64 = 5000;

pub fn subscribe() -> Vec<u8> {
    let mut body = vec![0, 1];
    for topic in TOPICS {
        super::string(&mut body, topic.name().as_bytes());
        body.push(0);
    }
    super::frame(0x82, &body)
}
pub fn suback(body: &[u8]) -> Result<SubscriptionAck, Error> {
    if body.len() != TOPICS.len() + 2 || body[..2] != [0, 1] {
        return Err(Error::Suback);
    }
    let denied: Vec<&str> = TOPICS
        .iter()
        .zip(&body[2..])
        .filter_map(|(&topic, &code)| (code != 0).then_some(topic.name()))
        .collect();
    Ok(SubscriptionAck {
        accepted: TOPICS.len() - denied.len(),
        denied: if denied.is_empty() {
            "none".into()
        } else {
            denied.join(",")
        },
    })
}
pub fn publication(header: i32, body: &[u8]) -> Result<Option<Publication<'_>>, Error> {
    if header >> 4 != 3 || header & 6 != 0 || body.len() < 2 {
        return Err(Error::UnexpectedPacket);
    }
    let end = 2 + u16::from_be_bytes([body[0], body[1]]) as usize;
    if end > body.len() {
        return Err(Error::TopicLength);
    }
    // Our exact ASCII subscriptions cannot match malformed UTF-8 or another topic.
    Ok(TOPICS
        .iter()
        .find(|topic| topic.name().as_bytes() == &body[2..end])
        .map(|&topic| Publication {
            topic,
            payload: &body[end..],
            retained: header & 1 != 0,
        }))
}
pub fn key(topic: &str, summary: &str) -> String {
    if topic != Topic::OngoingEvent.name() {
        return summary.into();
    }
    summary
        .replace("naviEvent=firstFrameReady", "naviEvent=active")
        .replace("naviEvent=ongoingNavi", "naviEvent=active")
}
pub fn blank(value: &[u16]) -> bool {
    value.iter().all(|&c| matches!(c, 9..=13 | 28..=32 | 0xa0 | 0x1680 | 0x2000..=0x200a | 0x2028 | 0x2029 | 0x202f | 0x205f | 0x3000))
}
pub fn summary(
    topic: Topic,
    mut value: impl FnMut(&str) -> Option<Vec<u16>>,
    periodicity: i32,
    lanes: usize,
) -> String {
    let topic = topic as usize;
    let enumeration = match topic {
        0 => Some(("statusType", &["always", "routeSet", "never"][..])),
        1 => Some(("action", &["switchMap"][..])),
        2 => Some((
            "action",
            &["iconLeftClicked", "iconCenterClicked", "iconRightClicked"][..],
        )),
        3 => Some(("mapRequest", &["showMap", "hideMap", "noRequest"][..])),
        4 => Some((
            "naviEvent",
            &["ongoingNavi", "idle", "firstFrameReady", "naviAppOff"][..],
        )),
        8 => Some((
            "statusType",
            &[
                "androidAutoNavigation",
                "carPlayNavigation",
                "noProjection",
                "androidAutoMedia",
                "carPlayMedia",
            ][..],
        )),
        _ => None,
    };
    if let Some((field, allowed)) = enumeration {
        let raw = String::from_utf16_lossy(&value(field).unwrap_or_default());
        let mut out = format!(
            "{field}={}",
            if allowed.contains(&raw.as_str()) {
                &raw
            } else {
                "unknown"
            }
        );
        if topic == 4 {
            out.push_str(&format!(
                " destinationPresent={}",
                value("destination").is_some_and(|v| !blank(&v))
            ));
        }
        return out;
    }
    let mut present = |field| value(field).is_some_and(|v| !blank(&v));
    match topic {
        5 => format!(
            "distancePresent={} roadPresent={}",
            present("distance"),
            present("address")
        ),
        6 => format!(
            "iconPresent={} imagePresent={}",
            present("iconId"),
            present("imageData")
        ),
        7 => format!("lanes={lanes}"),
        9 => format!(
            "timestampPresent={} periodicity={periodicity}",
            present("timestamp")
        ),
        10 => format!("distancePresent={}", present("distance")),
        11 => format!("etaPresent={}", present("destinationTime")),
        _ => unreachable!(),
    }
}
pub fn distance(value: &[u16]) -> String {
    let s = String::from_utf16_lossy(value);
    let digits = s.bytes().take_while(u8::is_ascii_digit).count();
    if !(1..=9).contains(&digits) {
        return "unknown".into();
    }
    let mut rest = &s[digits..];
    if rest.starts_with(['.', ',']) {
        rest = &rest[1..];
        let decimals = rest.bytes().take_while(u8::is_ascii_digit).count();
        if !(1..=3).contains(&decimals) {
            return "unknown".into();
        }
        rest = &rest[decimals..];
    }
    if matches!(rest, "" | "m" | "km" | " m" | " km") {
        s
    } else {
        "unknown".into()
    }
}
pub fn observe(
    state: &mut ObserverSnapshot,
    topic: Topic,
    previous: Option<&str>,
    summary: &str,
    retained: bool,
    now: i64,
    debug: bool,
    detail: &str,
) -> Option<String> {
    state.sequence = state.sequence.wrapping_add(1);
    let sequence = state.sequence;
    let s = match topic {
        Topic::MapAction => &mut state.map_action,
        Topic::FullscreenMapAction => &mut state.fullscreen_map_action,
        Topic::OngoingAction => &mut state.ongoing_action,
        Topic::FullscreenMapEvent => &mut state.fullscreen_map_event,
        Topic::OngoingEvent => &mut state.ongoing_event,
        Topic::NextTurn => &mut state.next_turn,
        Topic::Icon => &mut state.icon,
        Topic::LaneSupport => &mut state.lane_support,
        Topic::Projection => &mut state.projection,
        Topic::Heartbeat => &mut state.heartbeat,
        Topic::Distance => &mut state.distance,
        Topic::Eta => &mut state.eta,
    };
    let count = s.count.wrapping_add(1);
    let changed = previous.is_none_or(|p| key(topic.name(), p) != key(topic.name(), summary))
        || s.retained != retained;
    let emit = changed || now.wrapping_sub(s.reported) >= if debug { 1000 } else { 300_000 };
    let line = emit.then(|| format!("mqtt rx={sequence} count={count} suppressed={} gapMs={} retained={retained} topic={} {summary}{detail}",
        count.wrapping_sub(s.reported_count).wrapping_sub(1), if previous.is_some() { now.wrapping_sub(s.seen) } else { -1 }, topic.name()));
    s.count = count;
    s.seen = now;
    s.retained = retained;
    if emit {
        s.reported = now;
        s.reported_count = count;
    }
    line
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn allowlisted_distance_and_summary_never_return_addresses_or_images() {
        for text in ["1", "123456789", "5,123 km", "3.4m"] {
            assert_eq!(distance(&text.encode_utf16().collect::<Vec<_>>()), text);
        }
        for text in [
            "1234567890",
            "3.1234km",
            "3 m address",
            "3.",
            "٣m",
            "3 ",
            " 3m",
        ] {
            assert_eq!(
                distance(&text.encode_utf16().collect::<Vec<_>>()),
                "unknown"
            );
        }
        for topic in TOPICS {
            let result = summary(
                topic,
                |_| Some("private-address-image".encode_utf16().collect()),
                -1,
                2,
            );
            assert!(!result.contains("private-address-image"));
        }
        assert!(blank(&[0xa0, 0x1c]));
        assert!(!blank(&[0x85]));
    }
    #[test]
    fn refreshes_coalesce_but_retained_and_idle_transitions_emit_immediately() {
        let mut state = ObserverSnapshot::default();
        let a = "naviEvent=firstFrameReady destinationPresent=true";
        let b = "naviEvent=ongoingNavi destinationPresent=true";
        assert!(observe(
            &mut state,
            Topic::OngoingEvent,
            None,
            a,
            false,
            0,
            false,
            ""
        )
        .is_some());
        for i in 1..1000 {
            assert!(observe(
                &mut state,
                Topic::OngoingEvent,
                Some(a),
                b,
                false,
                i,
                false,
                ""
            )
            .is_none());
        }
        let line = observe(
            &mut state,
            Topic::OngoingEvent,
            Some(b),
            a,
            false,
            300_000,
            false,
            "",
        )
        .unwrap();
        assert!(line.contains("count=1001 suppressed=999 gapMs=299001"));
        assert!(observe(
            &mut state,
            Topic::OngoingEvent,
            Some(a),
            b,
            true,
            300_001,
            false,
            ""
        )
        .is_some());
        assert!(observe(
            &mut state,
            Topic::OngoingEvent,
            Some(b),
            "naviEvent=idle destinationPresent=true",
            true,
            300_002,
            false,
            ""
        )
        .is_some());
        assert!(publication(0x32, &[0, 0]).is_err());
        assert!(publication(0x30, &[0, 10]).is_err());
        assert_eq!(suback(&[0, 2]), Err(Error::Suback));
    }
}
