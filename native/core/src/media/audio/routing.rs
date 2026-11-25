//! CarPlay metadata selects the route; Kotlin builds the Android AudioAttributes/AudioTrack.

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Channel {
    Media,
    Phone,
    Assistant,
    Navigation,
    Other(i32),
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Content {
    Music,
    Speech,
    Other(i32),
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Routing {
    pub channel: Channel,
    pub content: Content,
    /// Platform route identity, passed through for configured navigation routes.
    pub stream: i32,
}

pub fn channel(audio_type: &[u16], payload: i32, automotive: bool, navigation: i32) -> Routing {
    let name = |expected: &str| audio_type.iter().copied().eq(expected.encode_utf16());
    if name("telephony") {
        return Routing {
            channel: Channel::Phone,
            content: Content::Speech,
            stream: 3,
        };
    }
    if name("speechrecognition") {
        return Routing {
            channel: Channel::Assistant,
            content: Content::Speech,
            stream: 3,
        };
    }
    if name("media") || automotive && name("compatibility") {
        return Routing {
            channel: Channel::Media,
            content: Content::Music,
            stream: 3,
        };
    }
    if name("default") || name("alert") || name("compatibility") || payload != 102 {
        Routing {
            channel: Channel::Navigation,
            content: Content::Speech,
            stream: navigation,
        }
    } else {
        Routing {
            channel: Channel::Media,
            content: Content::Music,
            stream: 3,
        }
    }
}

pub fn speaker(route: Routing) -> Routing {
    if route.channel == Channel::Phone {
        Routing {
            channel: Channel::Media,
            content: Content::Speech,
            ..route
        }
    } else {
        route
    }
}
