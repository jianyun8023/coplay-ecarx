use carplay_core::session::playback::keys::{
    media_key_route, KeyFacts, KeyMode, KeyRoute, MediaButton, MediaInput,
};
use carplay_core::session::playback::ownership::{
    MediaOwnership, NowPlayingFact, ObservedPlayback, OwnershipEffects, OwnershipEvent,
    OwnershipFacts, OwnershipPhase, OwnershipSnapshot, OwnershipView, TimerKind,
};
use carplay_core::session::playback::presence::{MediaPresence, PresenceEvent};
use jni_sys::{jboolean, jclass, jint, jlong, jlongArray, jstring, JNIEnv};

const OWNERSHIP_WORDS: usize = 11;
const EFFECT_WORDS: usize = 4;

const PHASES: [(i64, OwnershipPhase); 6] = [
    (0, OwnershipPhase::Active),
    (1, OwnershipPhase::Held),
    (2, OwnershipPhase::Pausing),
    (3, OwnershipPhase::Suspended { confirmed: true }),
    (4, OwnershipPhase::Suspended { confirmed: false }),
    (5, OwnershipPhase::ResumeCandidate),
];
const TIMERS: [(i64, TimerKind); 3] = [
    (1, TimerKind::PauseTimeout),
    (2, TimerKind::SustainCheck),
    (3, TimerKind::SettleCheck),
];
const ROUTES: [(i32, KeyRoute); 4] = [
    (0, KeyRoute::Forward),
    (1, KeyRoute::Drop),
    (2, KeyRoute::Select),
    (3, KeyRoute::ResumeThenPlay),
];

fn code_of<C: Copy, T: PartialEq>(table: &[(C, T)], value: T) -> C {
    table
        .iter()
        .find(|(_, v)| *v == value)
        .map(|(c, _)| *c)
        .unwrap()
}

fn value_of<C: PartialEq, T: Copy>(table: &[(C, T)], code: C) -> Option<T> {
    table.iter().find(|(c, _)| *c == code).map(|(_, v)| *v)
}

fn optional(value: Option<i64>) -> i64 {
    value.unwrap_or(-1)
}

fn present(word: i64) -> Option<i64> {
    (word >= 0).then_some(word)
}

fn flag(word: i64) -> Option<bool> {
    match word {
        0 => Some(false),
        1 => Some(true),
        _ => None,
    }
}

pub(super) fn encode_ownership(ownership: &MediaOwnership) -> [i64; OWNERSHIP_WORDS] {
    let s = ownership.snapshot();
    [
        code_of(&PHASES, s.phase),
        i64::from(s.pause_sends),
        s.generation,
        s.since_ms,
        optional(s.elapsed_baseline_ms),
        i64::from(s.sustain_checks),
        s.stream_started as i64,
        match s.last_playing {
            ObservedPlayback::Unknown => -1,
            ObservedPlayback::Paused => 0,
            ObservedPlayback::Playing => 1,
        },
        optional(s.last_elapsed_ms),
        s.track_key as i64,
        s.awaiting_unsuspend as i64,
    ]
}

pub(super) fn decode_ownership(words: &[i64; OWNERSHIP_WORDS]) -> Option<MediaOwnership> {
    Some(MediaOwnership::from_snapshot(OwnershipSnapshot {
        phase: value_of(&PHASES, words[0])?,
        pause_sends: u8::try_from(words[1]).ok()?,
        generation: words[2],
        since_ms: words[3],
        elapsed_baseline_ms: present(words[4]),
        sustain_checks: u8::try_from(words[5]).ok()?,
        stream_started: flag(words[6])?,
        last_playing: match words[7] {
            -1 => ObservedPlayback::Unknown,
            0 => ObservedPlayback::Paused,
            1 => ObservedPlayback::Playing,
            _ => return None,
        },
        last_elapsed_ms: present(words[8]),
        track_key: words[9] as u64,
        awaiting_unsuspend: flag(words[10])?,
    }))
}

fn decode_presence(word: i64) -> Option<MediaPresence> {
    Some(if flag(word)? {
        MediaPresence::Displaced
    } else {
        MediaPresence::Present
    })
}

fn encode_effects(effects: &OwnershipEffects) -> [i64; EFFECT_WORDS] {
    let mask = [
        (effects.send_pause, 1),
        (effects.send_play, 2),
        (effects.schedule.is_some(), 4),
        (effects.resume_output, 8),
        (effects.reclaim, 16),
        (effects.yield_source, 32),
        (effects.presence_changed, 64),
        (effects.suspend_output, 128),
        (effects.session_reset, 256),
    ]
    .iter()
    .filter(|(set, _)| *set)
    .fold(0, |mask, (_, bit)| mask | bit);
    match effects.schedule {
        Some(timer) => [
            mask,
            code_of(&TIMERS, timer.kind),
            timer.delay_ms,
            timer.generation,
        ],
        None => [mask, 0, 0, 0],
    }
}

fn ownership_event(code: i32, timer: i32, generation: i64) -> Option<OwnershipEvent> {
    Some(match code {
        1 => OwnershipEvent::FocusLost,
        2 => OwnershipEvent::MediaStreamStarted,
        3 => OwnershipEvent::MediaStreamEnded,
        4 => OwnershipEvent::Timer {
            kind: value_of(&TIMERS, i64::from(timer))?,
            generation,
        },
        5 => OwnershipEvent::UserResume,
        _ => return None,
    })
}

fn media_button(index: i32) -> MediaButton {
    match index {
        1 => MediaButton::Play,
        2 => MediaButton::Pause,
        3 => MediaButton::PlayPause,
        4 => MediaButton::Next,
        5 => MediaButton::Previous,
        _ => MediaButton::Other,
    }
}

fn media_input(code: i32, button: i32, head_unit_handles: bool) -> Option<MediaInput> {
    Some(match code {
        0 => MediaInput::HeadUnitPlay,
        1 => MediaInput::HeadUnitPause,
        2 => MediaInput::HeadUnitSkip,
        3 => MediaInput::HeadUnitSourceSelect,
        4 => MediaInput::VehicleKey {
            button: media_button(button),
            head_unit_handles,
        },
        5 => MediaInput::ReceiverUi {
            button: media_button(button),
        },
        6 => MediaInput::SystemPause,
        _ => return None,
    })
}

unsafe fn invalid(env: *mut JNIEnv) {
    let f = &**env;
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return;
    }
    let class = (f.FindClass.unwrap())(env, c"java/lang/IllegalArgumentException".as_ptr());
    if !class.is_null() {
        (f.ThrowNew.unwrap())(env, class, c"invalid media ownership token".as_ptr());
    }
}

unsafe fn read_words<const N: usize>(env: *mut JNIEnv, array: jlongArray) -> Option<[i64; N]> {
    let f = &**env;
    if array.is_null() || (f.GetArrayLength.unwrap())(env, array) as usize != N {
        invalid(env);
        return None;
    }
    let mut words = [0; N];
    (f.GetLongArrayRegion.unwrap())(env, array, 0, N as i32, words.as_mut_ptr());
    ((f.ExceptionCheck.unwrap())(env) == 0).then_some(words)
}

unsafe fn write_words(env: *mut JNIEnv, array: jlongArray, words: &[i64]) {
    let f = &**env;
    (f.SetLongArrayRegion.unwrap())(env, array, 0, words.len() as i32, words.as_ptr());
}

unsafe fn read_text(env: *mut JNIEnv, value: jstring) -> Option<Option<Vec<u16>>> {
    if value.is_null() {
        return Some(None);
    }
    let f = &**env;
    let size = (f.GetStringLength.unwrap())(env, value);
    let mut units = vec![0u16; size.max(0) as usize];
    (f.GetStringRegion.unwrap())(env, value, 0, size, units.as_mut_ptr());
    ((f.ExceptionCheck.unwrap())(env) == 0).then_some(Some(units))
}

unsafe fn read_presence(env: *mut JNIEnv, presence: jlongArray) -> Option<MediaPresence> {
    let words = read_words::<1>(env, presence)?;
    let decoded = decode_presence(words[0]);
    if decoded.is_none() {
        invalid(env);
    }
    decoded
}

unsafe fn read_ownership(env: *mut JNIEnv, ownership: jlongArray) -> Option<MediaOwnership> {
    let words = read_words::<OWNERSHIP_WORDS>(env, ownership)?;
    let decoded = decode_ownership(&words);
    if decoded.is_none() {
        invalid(env);
    }
    decoded
}

pub(super) unsafe fn read_view(
    env: *mut JNIEnv,
    ownership: jlongArray,
    presence: jlongArray,
) -> Option<OwnershipView> {
    let ownership = if ownership.is_null() {
        None
    } else {
        Some(read_ownership(env, ownership)?)
    };
    Some(OwnershipView {
        ownership,
        presence: read_presence(env, presence)?,
    })
}

unsafe fn report(env: *mut JNIEnv, out: jlongArray, effects: &OwnershipEffects) {
    if read_words::<EFFECT_WORDS>(env, out).is_some() {
        write_words(env, out, &encode_effects(effects));
    }
}

unsafe fn advance(
    env: *mut JNIEnv,
    ownership: jlongArray,
    presence: jlongArray,
    out: jlongArray,
    event: Option<OwnershipEvent>,
    facts: OwnershipFacts,
) {
    let (Some(mut owner), Some(mut place)) =
        (read_ownership(env, ownership), read_presence(env, presence))
    else {
        return;
    };
    let Some(event) = event else {
        invalid(env);
        return;
    };
    let effects = owner.step(&mut place, event, facts);
    write_words(env, ownership, &encode_ownership(&owner));
    write_words(env, presence, &[place.displaced() as i64]);
    report(env, out, &effects);
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeMediaOwnership_start(
    env: *mut JNIEnv,
    _: jclass,
    ownership: jlongArray,
    presence: jlongArray,
    scheduler_suspended: jboolean,
    now_ms: jlong,
    out: jlongArray,
) {
    if read_words::<OWNERSHIP_WORDS>(env, ownership).is_none() {
        return;
    }
    let Some(place) = read_presence(env, presence) else {
        return;
    };
    let (owner, effects) = MediaOwnership::start(
        place,
        OwnershipFacts {
            scheduler_suspended: scheduler_suspended != 0,
            now_ms,
        },
    );
    write_words(env, ownership, &encode_ownership(&owner));
    report(env, out, &effects);
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeMediaOwnership_end(
    env: *mut JNIEnv,
    _: jclass,
    presence: jlongArray,
    out: jlongArray,
) {
    if let Some(place) = read_presence(env, presence) {
        report(env, out, &MediaOwnership::end(place));
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeMediaOwnership_outputAttached(
    env: *mut JNIEnv,
    _: jclass,
    presence: jlongArray,
    out: jlongArray,
) {
    if let Some(place) = read_presence(env, presence) {
        report(env, out, &MediaOwnership::output_attached(place));
    }
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeMediaOwnership_event(
    env: *mut JNIEnv,
    _: jclass,
    ownership: jlongArray,
    presence: jlongArray,
    event: jint,
    timer: jint,
    generation: jlong,
    scheduler_suspended: jboolean,
    now_ms: jlong,
    out: jlongArray,
) {
    advance(
        env,
        ownership,
        presence,
        out,
        ownership_event(event, timer, generation),
        OwnershipFacts {
            scheduler_suspended: scheduler_suspended != 0,
            now_ms,
        },
    );
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeMediaOwnership_nowPlaying(
    env: *mut JNIEnv,
    _: jclass,
    ownership: jlongArray,
    presence: jlongArray,
    playing: jboolean,
    elapsed_ms: jlong,
    title: jstring,
    album: jstring,
    artist: jstring,
    scheduler_suspended: jboolean,
    now_ms: jlong,
    out: jlongArray,
) {
    let (Some(title), Some(album), Some(artist)) = (
        read_text(env, title),
        read_text(env, album),
        read_text(env, artist),
    ) else {
        return;
    };
    advance(
        env,
        ownership,
        presence,
        out,
        Some(OwnershipEvent::NowPlaying(NowPlayingFact {
            playing: playing != 0,
            elapsed_ms: present(elapsed_ms),
            title,
            album,
            artist,
        })),
        OwnershipFacts {
            scheduler_suspended: scheduler_suspended != 0,
            now_ms,
        },
    );
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeMediaOwnership_held(
    env: *mut JNIEnv,
    _: jclass,
    ownership: jlongArray,
    presence: jlongArray,
) -> jboolean {
    read_view(env, ownership, presence).is_some_and(|view| view.held()) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeMediaOwnership_displaced(
    env: *mut JNIEnv,
    _: jclass,
    presence: jlongArray,
) -> jboolean {
    read_presence(env, presence).is_some_and(MediaPresence::displaced) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeMediaOwnership_userExit(
    env: *mut JNIEnv,
    _: jclass,
    presence: jlongArray,
) -> jboolean {
    let Some(mut place) = read_presence(env, presence) else {
        return 0;
    };
    let changed = place.apply(PresenceEvent::UserExit);
    write_words(env, presence, &[place.displaced() as i64]);
    changed as jboolean
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeMediaOwnership_route(
    env: *mut JNIEnv,
    _: jclass,
    ownership: jlongArray,
    presence: jlongArray,
    input: jint,
    button: jint,
    head_unit_handles: jboolean,
    head_unit_mode: jboolean,
    head_unit_registered: jboolean,
    scheduler_suspended: jboolean,
    foreign_music: jboolean,
) -> jint {
    let drop = code_of(&ROUTES, KeyRoute::Drop);
    let Some(view) = read_view(env, ownership, presence) else {
        return drop;
    };
    let Some(input) = media_input(input, button, head_unit_handles != 0) else {
        invalid(env);
        return drop;
    };
    code_of(
        &ROUTES,
        media_key_route(
            view,
            input,
            KeyFacts {
                mode: if head_unit_mode != 0 {
                    KeyMode::HeadUnit
                } else {
                    KeyMode::MediaSession
                },
                head_unit_registered: head_unit_registered != 0,
                scheduler_suspended: scheduler_suspended != 0,
                foreign_music: foreign_music != 0,
            },
        ),
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    use carplay_core::session::playback::ownership::TimerRequest;

    fn snapshot(phase: OwnershipPhase) -> OwnershipSnapshot {
        OwnershipSnapshot {
            phase,
            pause_sends: 2,
            generation: i64::MIN,
            since_ms: i64::MAX,
            elapsed_baseline_ms: Some(0),
            sustain_checks: 1,
            stream_started: true,
            last_playing: ObservedPlayback::Playing,
            last_elapsed_ms: None,
            track_key: u64::MAX,
            awaiting_unsuspend: true,
        }
    }

    #[test]
    fn ownership_token_round_trips_every_phase_in_eleven_words() {
        for (code, phase) in PHASES {
            let owner = MediaOwnership::from_snapshot(snapshot(phase));
            let words = encode_ownership(&owner);
            assert_eq!(words, [code, 2, i64::MIN, i64::MAX, 0, 1, 1, 1, -1, -1, 1]);
            assert_eq!(decode_ownership(&words), Some(owner));
        }
        let fresh = MediaOwnership::start(MediaPresence::Present, OwnershipFacts::default()).0;
        assert_eq!(
            encode_ownership(&fresh),
            [0, 0, 0, 0, -1, 0, 0, -1, -1, 0, 0]
        );
        assert_eq!(decode_ownership(&encode_ownership(&fresh)), Some(fresh));
    }

    #[test]
    fn malformed_ownership_and_presence_words_are_rejected() {
        let valid = encode_ownership(&MediaOwnership::default());
        for (index, word) in [(0, 6), (1, 256), (5, -1), (6, 2), (7, 2), (10, -1)] {
            let mut words = valid;
            words[index] = word;
            assert!(decode_ownership(&words).is_none(), "{index}={word}");
        }
        assert_eq!(decode_presence(0), Some(MediaPresence::Present));
        assert_eq!(decode_presence(1), Some(MediaPresence::Displaced));
        assert!(decode_presence(2).is_none());
    }

    #[test]
    fn effects_encode_bits_and_timer() {
        assert_eq!(encode_effects(&OwnershipEffects::default()), [0, 0, 0, 0]);
        let all = OwnershipEffects {
            send_pause: true,
            send_play: true,
            schedule: Some(TimerRequest {
                kind: TimerKind::SettleCheck,
                delay_ms: 5_000,
                generation: 9,
            }),
            resume_output: true,
            reclaim: true,
            yield_source: true,
            presence_changed: true,
            suspend_output: true,
            session_reset: true,
        };
        assert_eq!(encode_effects(&all), [511, 3, 5_000, 9]);
        let (_, held) = MediaOwnership::start(MediaPresence::Displaced, OwnershipFacts::default());
        assert_eq!(encode_effects(&held), [4 | 32 | 128, 3, 5_000, 1]);
        assert_eq!(
            encode_effects(&MediaOwnership::end(MediaPresence::Present)),
            [256, 0, 0, 0]
        );
        assert_eq!(
            encode_effects(&MediaOwnership::output_attached(MediaPresence::Displaced)),
            [128, 0, 0, 0]
        );
    }

    #[test]
    fn event_input_and_route_codes_are_explicit() {
        assert_eq!(ownership_event(1, 0, 0), Some(OwnershipEvent::FocusLost));
        assert_eq!(
            ownership_event(2, 0, 0),
            Some(OwnershipEvent::MediaStreamStarted)
        );
        assert_eq!(
            ownership_event(3, 0, 0),
            Some(OwnershipEvent::MediaStreamEnded)
        );
        assert_eq!(ownership_event(5, 9, 9), Some(OwnershipEvent::UserResume));
        for (code, kind) in TIMERS {
            assert_eq!(
                ownership_event(4, code as i32, 7),
                Some(OwnershipEvent::Timer {
                    kind,
                    generation: 7
                })
            );
        }
        for (code, timer) in [(0, 0), (4, 0), (4, 4), (6, 0)] {
            assert!(ownership_event(code, timer, 0).is_none());
        }
        assert_eq!(
            media_input(4, 3, true),
            Some(MediaInput::VehicleKey {
                button: MediaButton::PlayPause,
                head_unit_handles: true
            })
        );
        assert_eq!(
            media_input(5, 9, false),
            Some(MediaInput::ReceiverUi {
                button: MediaButton::Other
            })
        );
        assert!(media_input(7, 1, false).is_none());
        assert_eq!(ROUTES.map(|(code, _)| code), [0, 1, 2, 3]);
        assert_eq!(value_of(&ROUTES, 3), Some(KeyRoute::ResumeThenPlay));
    }
}
