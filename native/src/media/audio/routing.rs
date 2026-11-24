//! CarPlay metadata selects the route; Kotlin builds the Android AudioAttributes/AudioTrack.

pub(crate) fn channel(
    audio_type: &[u16],
    payload: i32,
    automotive: bool,
    navigation: i32,
) -> [i32; 3] {
    let name = |expected: &str| audio_type.iter().copied().eq(expected.encode_utf16());
    if name("telephony") {
        return [1, 1, 3];
    }
    if name("speechrecognition") {
        return [2, 1, 3];
    }
    if name("media") || automotive && name("compatibility") {
        return [0, 0, 3];
    }
    if name("default") || name("alert") || name("compatibility") || payload != 102 {
        [3, 1, navigation]
    } else {
        [0, 0, 3]
    }
}

pub(crate) fn speaker(channel: i32, content: i32, stream: i32) -> [i32; 3] {
    if channel == 1 {
        [0, 1, stream]
    } else {
        [channel, content, stream]
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn known_types_override_payload_and_unknown_types_use_main_high_audio() {
        for automotive in [false, true] {
            for (name, expected) in [
                ("telephony", [1, 1, 3]),
                ("speechrecognition", [2, 1, 3]),
                ("media", [0, 0, 3]),
                ("default", [3, 1, 14]),
                ("alert", [3, 1, 14]),
            ] {
                assert_eq!(
                    channel(
                        &name.encode_utf16().collect::<Vec<_>>(),
                        102,
                        automotive,
                        14
                    ),
                    expected
                );
            }
            assert_eq!(channel(&[], 102, automotive, 7), [0, 0, 3]);
            assert_eq!(channel(&[], 100, automotive, 7), [3, 1, 7]);
        }
        let compatibility: Vec<_> = "compatibility".encode_utf16().collect();
        assert_eq!(channel(&compatibility, 102, false, 14), [3, 1, 14]);
        assert_eq!(channel(&compatibility, 100, true, 14), [0, 0, 3]);
        assert_eq!(speaker(1, 1, 7), [0, 1, 7]);
        assert_eq!(speaker(3, 1, 14), [3, 1, 14]);
    }
}
