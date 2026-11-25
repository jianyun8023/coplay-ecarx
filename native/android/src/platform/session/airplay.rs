//! AirPlay negotiation's Java arrays, strings, exceptions and exported entry points.
//! Session state and transitions remain in `carplay_core::session::airplay`.

use carplay_core::session::airplay::{
    event_command, features, select_teardown_types, AcceptedStream, Capabilities, Event,
    NavigationEffect, NavigationEvent, Route, Session, SessionSnapshot, StreamAction,
    TeardownStream,
};
use jni_sys::{
    jboolean, jbooleanArray, jclass, jint, jintArray, jlong, jlongArray, jobjectArray, jstring,
    JNIEnv,
};
use std::ptr::null_mut;

const WORDS: usize = 54;
fn decode_capabilities(bits: u32) -> Capabilities {
    Capabilities {
        hevc: bits & (1 << 0) != 0,
        alt_screen: bits & (1 << 1) != 0,
        corner_masks: bits & (1 << 2) != 0,
        video_playback: bits & (1 << 3) != 0,
        main_buffered: bits & (1 << 4) != 0,
    }
}
trait SessionToken: Sized {
    fn token(&self) -> [i64; WORDS];
    fn from_token(words: [i64; WORDS]) -> Option<Self>;
}
impl SessionToken for Session {
    fn token(&self) -> [i64; WORDS] {
        let state = self.snapshot();
        let mut words = [0; WORDS];
        words[..7].copy_from_slice(&[
            (((state.closed as i64) << 0)
                | ((state.notified as i64) << 1)
                | ((state.connecting as i64) << 2)
                | ((state.rendered as i64) << 3)
                | ((state.timing_peer as i64) << 4)
                | ((state.main_live as i64) << 5)
                | ((state.navigation_exit as i64) << 6)
                | ((state.cipher_enabled as i64) << 7)),
            (((state.capabilities.hevc as i64) << 0)
                | ((state.capabilities.alt_screen as i64) << 1)
                | ((state.capabilities.corner_masks as i64) << 2)
                | ((state.capabilities.video_playback as i64) << 3)
                | ((state.capabilities.main_buffered as i64) << 4)),
            state.cluster_setups as i64,
            state.cluster_stream as i64,
            state.timing_port as i64,
            state.main_epoch,
            state.streams.len() as i64,
        ]);
        for (target, stream) in words[7..14].iter_mut().zip(&state.streams) {
            *target = *stream as i64;
        }
        words[14] = state.event_cseq as i64;
        words[15] = state.pending_night.map(|v| v as i64).unwrap_or(-1);
        words[16] = state.night_requests.len() as i64;
        for (target, &(seq, night)) in words[17..49].chunks_exact_mut(2).zip(&state.night_requests)
        {
            target.copy_from_slice(&[seq as i64, night as i64]);
        }
        words[49] = state.navigation_request.is_some() as i64;
        words[50] = state.navigation_request.unwrap_or(0);
        words[51] = state.navigation_entity.is_some() as i64;
        words[52] = state.navigation_entity.unwrap_or(0) as i64;
        words[53] = state.next_remote_control_stream_id;
        words
    }

    fn from_token(words: [i64; WORDS]) -> Option<Self> {
        if !(0..256).contains(&words[0])
            || !(0..32).contains(&words[1])
            || !(0..=7).contains(&words[6])
            || words[2..5].iter().any(|&v| v != v as i32 as i64)
            || words[14] != words[14] as i32 as i64
            || !(-1..=1).contains(&words[15])
            || !(0..=16).contains(&words[16])
            || !(0..=1).contains(&words[49])
            || !(0..=1).contains(&words[51])
            || words[52] != words[52] as i32 as i64
            || words[53] < 3
        {
            return None;
        }
        let mut streams = Vec::new();
        for &word in &words[7..7 + words[6] as usize] {
            if word != word as i32 as i64
                || !matches!(word, 100..=103 | 110 | 111 | 130)
                || streams.contains(&(word as i32))
            {
                return None;
            }
            streams.push(word as i32);
        }
        let mut night_requests = Vec::new();
        for pair in words[17..17 + words[16] as usize * 2].chunks_exact(2) {
            if pair[0] != pair[0] as i32 as i64
                || !(0..=1).contains(&pair[1])
                || night_requests.iter().any(|&(seq, _)| seq == pair[0] as i32)
            {
                return None;
            }
            night_requests.push((pair[0] as i32, pair[1] != 0));
        }
        Some(Self::from_snapshot(SessionSnapshot {
            closed: words[0] & (1 << 0) != 0,
            notified: words[0] & (1 << 1) != 0,
            connecting: words[0] & (1 << 2) != 0,
            rendered: words[0] & (1 << 3) != 0,
            timing_peer: words[0] & (1 << 4) != 0,
            main_live: words[0] & (1 << 5) != 0,
            navigation_exit: words[0] & (1 << 6) != 0,
            cipher_enabled: words[0] & (1 << 7) != 0,
            capabilities: decode_capabilities(words[1] as u32),
            cluster_setups: words[2] as i32,
            cluster_stream: words[3] as i32,
            timing_port: words[4] as i32,
            main_epoch: words[5],
            streams,
            event_cseq: words[14] as i32,
            pending_night: (words[15] >= 0).then_some(words[15] != 0),
            night_requests,
            navigation_request: (words[49] != 0).then_some(words[50]),
            navigation_entity: (words[51] != 0).then_some(words[52] as i32),
            next_remote_control_stream_id: words[53],
        }))
    }
}

unsafe fn invalid(env: *mut JNIEnv) {
    let f = &**env;
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return;
    }
    let class = (f.FindClass.unwrap())(env, c"java/lang/IllegalArgumentException".as_ptr());
    if !class.is_null() {
        (f.ThrowNew.unwrap())(env, class, c"Invalid AirPlay negotiation value".as_ptr());
    }
}
unsafe fn read(env: *mut JNIEnv, token: jlongArray) -> Option<Session> {
    let f = &**env;
    if token.is_null() || (f.GetArrayLength.unwrap())(env, token) != WORDS as jint {
        invalid(env);
        return None;
    }
    let mut words = [0; WORDS];
    (f.GetLongArrayRegion.unwrap())(env, token, 0, WORDS as jint, words.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return None;
    }
    let state = Session::from_token(words);
    if state.is_none() {
        invalid(env);
    }
    state
}
unsafe fn save(env: *mut JNIEnv, token: jlongArray, state: &Session) {
    ((**env).SetLongArrayRegion.unwrap())(env, token, 0, WORDS as jint, state.token().as_ptr());
}
unsafe fn string(env: *mut JNIEnv, value: jstring) -> Option<String> {
    let f = &**env;
    if value.is_null() {
        invalid(env);
        return None;
    }
    let size = (f.GetStringLength.unwrap())(env, value);
    let mut text = vec![0u16; size as usize];
    (f.GetStringRegion.unwrap())(env, value, 0, size, text.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        None
    } else {
        Some(String::from_utf16_lossy(&text))
    }
}
unsafe fn ints(env: *mut JNIEnv, array: jintArray) -> Option<Vec<i32>> {
    if array.is_null() {
        return None;
    }
    let f = &**env;
    let size = (f.GetArrayLength.unwrap())(env, array);
    let mut values = vec![0; size as usize];
    (f.GetIntArrayRegion.unwrap())(env, array, 0, size, values.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        None
    } else {
        Some(values)
    }
}
unsafe fn int_array(env: *mut JNIEnv, values: &[i32]) -> jintArray {
    let f = &**env;
    let array = (f.NewIntArray.unwrap())(env, values.len() as jint);
    if !array.is_null() {
        (f.SetIntArrayRegion.unwrap())(env, array, 0, values.len() as jint, values.as_ptr());
    }
    array
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayNegotiation_create(
    env: *mut JNIEnv,
    _class: jclass,
    capabilities: jint,
) -> jlongArray {
    if !(0..32).contains(&capabilities) {
        invalid(env);
        return null_mut();
    }
    let array = ((**env).NewLongArray.unwrap())(env, WORDS as jint);
    if !array.is_null() {
        save(
            env,
            array,
            &Session::new(decode_capabilities(capabilities as u32)),
        );
    }
    array
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayNegotiation_query(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    field: jint,
) -> jlong {
    read(env, token)
        .map(|state| {
            let snapshot = state.snapshot();
            match field {
                0 => snapshot.closed as i64,
                1 => state.rendered() as i64,
                2 => snapshot.cluster_stream as i64,
                3 => snapshot.timing_port as i64,
                5 => state.main_live() as i64,
                6 => snapshot.main_epoch,
                7 => snapshot
                    .pending_night
                    .map(|night| night as i64)
                    .unwrap_or(-1),
                8 => snapshot.event_cseq as i64,
                9 => snapshot.navigation_request.is_some() as i64,
                10 => snapshot.navigation_request.unwrap_or(0),
                11 => state.navigation_timeout_millis(),
                _ => 0,
            }
        })
        .unwrap_or(0)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayNegotiation_event(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    event: jint,
    value: jint,
) -> jboolean {
    let Some(mut state) = read(env, token) else {
        return 0;
    };
    let event = match event {
        1 => Some(Event::Close),
        2 => Some(Event::Notify),
        3 => Some(Event::Connecting),
        4 => Some(Event::Rendered),
        6 => Some(Event::ClearCluster),
        7 => Some(Event::TimingPort(value)),
        8 => Some(Event::TimingPeer),
        9 => Some(Event::ClearTiming),
        10 => Some(Event::RemoveStream(value)),
        12 => Some(Event::PendingNight(value != 0)),
        13 => Some(Event::NextEventSequence),
        14 => Some(Event::ClearPendingNight),
        15 => Some(Event::NightRequest(value != 0)),
        _ => None,
    };
    let result = event.is_some_and(|event| state.apply(event));
    save(env, token, &state);
    result as jboolean
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayNegotiation_afterResponse(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    keys_available: jboolean,
) -> jint {
    let Some(mut state) = read(env, token) else {
        return 0;
    };
    let result = state.enable_cipher_after_response(keys_available != 0) as i32;
    save(env, token, &state);
    result
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayNegotiation_streamAction(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    stream: jint,
) -> jint {
    read(env, token)
        .map(|s| match s.plan_stream(stream) {
            StreamAction::Ignore => 0,
            StreamAction::Screen => 1,
            StreamAction::Audio => 2,
            StreamAction::BufferedAudio => 3,
            StreamAction::Data => 4,
            StreamAction::RejectBuffered => 5,
        })
        .unwrap_or(0)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayNegotiation_accepted(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    stream: jint,
) -> jint {
    let Some(mut state) = read(env, token) else {
        return 0;
    };
    let action = match state.accept_stream(stream) {
        AcceptedStream::None => 0,
        AcceptedStream::MainLease => 1,
        AcceptedStream::ClusterGeneration => 2,
    };
    save(env, token, &state);
    action
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayNegotiation_streams(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
) -> jintArray {
    let Some(state) = read(env, token) else {
        return null_mut();
    };
    int_array(env, state.streams())
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayNegotiation_route(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    method: jstring,
    path: jstring,
    size: jint,
) -> jint {
    let Some(state) = read(env, token) else {
        return 0;
    };
    let Some(method) = string(env, method) else {
        return 0;
    };
    let Some(path) = string(env, path) else {
        return 0;
    };
    match state.request_route(&method, &path, size) {
        Route::Ignore => 0,
        Route::Setup => 1,
        Route::SetParameter => 2,
        Route::Record => 3,
        Route::Teardown => 4,
        Route::BufferedControl => 5,
        Route::GetAnchor => 6,
        Route::PairSetup => 7,
        Route::PairVerify => 8,
        Route::AuthSetup => 9,
        Route::Info => 10,
        Route::Command => 11,
        Route::Feedback => 12,
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayNegotiation_eventCommand(
    env: *mut JNIEnv,
    _class: jclass,
    path: jstring,
) -> jboolean {
    match string(env, path) {
        Some(path) => event_command(&path) as jboolean,
        None => 0,
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayNegotiation_timingAction(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    port: jint,
    has_peer: jboolean,
) -> jint {
    read(env, token)
        .map(|s| {
            let plan = s.plan_timing(port, has_peer != 0);
            plan.start as i32 | ((plan.peer as i32) << 1)
        })
        .unwrap_or(0)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayNegotiation_prepareTeardown(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    types: jintArray,
) -> jint {
    let Some(mut state) = read(env, token) else {
        return 0;
    };
    let types = ints(env, types);
    if ((**env).ExceptionCheck.unwrap())(env) != 0 {
        return 0;
    }
    let plan = state.plan_teardown(types.as_deref());
    let actions = plan.main as i32 | ((plan.cluster as i32) << 1);
    save(env, token, &state);
    actions
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayNegotiation_finishTeardown(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    all: jboolean,
) -> jboolean {
    let Some(mut state) = read(env, token) else {
        return 0;
    };
    let clear_cluster = state.finish_teardown(all != 0);
    save(env, token, &state);
    clear_cluster as jboolean
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayNegotiation_nightResponse(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    seq: jint,
) -> jint {
    let Some(mut state) = read(env, token) else {
        return -1;
    };
    let night = state
        .take_night_response(seq)
        .map(|night| night as i32)
        .unwrap_or(-1);
    save(env, token, &state);
    night
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayNegotiation_remoteControlStream(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
) -> jlong {
    let Some(mut state) = read(env, token) else {
        return -1;
    };
    let id = state.remote_control_stream();
    save(env, token, &state);
    id
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayNegotiation_navigation(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    event: jint,
    value: jlong,
    present: jboolean,
) -> jint {
    let Some(mut state) = read(env, token) else {
        return -1;
    };
    let event = match event {
        1 => Some(NavigationEvent::Begin {
            request: (present != 0).then_some(value),
        }),
        2 => Some(NavigationEvent::Release),
        3 => Some(NavigationEvent::SetExit(present != 0)),
        4 => Some(NavigationEvent::Entity(value as i32)),
        _ => None,
    };
    let action = match event.map(|event| state.navigate(event)) {
        Some(NavigationEffect::Closed | NavigationEffect::Absent) => -1,
        Some(NavigationEffect::Claimed) => 1,
        Some(NavigationEffect::Released { write }) => write as i32,
        Some(NavigationEffect::Entity { changed, accessory }) => {
            changed as i32 | ((accessory as i32) << 1)
        }
        _ => 0,
    };
    save(env, token, &state);
    action
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayNegotiation_features(
    env: *mut JNIEnv,
    _class: jclass,
    capabilities: jint,
    proposed: jobjectArray,
) -> jobjectArray {
    let f = &**env;
    if proposed.is_null() {
        invalid(env);
        return null_mut();
    }
    let size = (f.GetArrayLength.unwrap())(env, proposed);
    let mut names = Vec::new();
    for index in 0..size {
        let value = (f.GetObjectArrayElement.unwrap())(env, proposed, index);
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            return null_mut();
        }
        let name = string(env, value);
        if !value.is_null() {
            (f.DeleteLocalRef.unwrap())(env, value);
        }
        let Some(name) = name else {
            return null_mut();
        };
        names.push(name);
    }
    let selected = features(decode_capabilities(capabilities as u32), &names);
    let class = (f.FindClass.unwrap())(env, c"java/lang/String".as_ptr());
    if class.is_null() {
        return null_mut();
    }
    let array = (f.NewObjectArray.unwrap())(env, selected.len() as jint, class, null_mut());
    if array.is_null() {
        return null_mut();
    }
    for (index, name) in selected.iter().enumerate() {
        let text: Vec<u16> = name.encode_utf16().collect();
        let value = (f.NewString.unwrap())(env, text.as_ptr(), text.len() as jint);
        if value.is_null() {
            return null_mut();
        }
        (f.SetObjectArrayElement.unwrap())(env, array, index as jint, value);
        (f.DeleteLocalRef.unwrap())(env, value);
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            return null_mut();
        }
    }
    array
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayNegotiation_teardownTypes(
    env: *mut JNIEnv,
    _class: jclass,
    types: jintArray,
    ids: jlongArray,
    present: jbooleanArray,
) -> jintArray {
    let Some(types) = ints(env, types) else {
        return null_mut();
    };
    let f = &**env;
    if ids.is_null()
        || present.is_null()
        || (f.GetArrayLength.unwrap())(env, ids) != types.len() as jint
        || (f.GetArrayLength.unwrap())(env, present) != types.len() as jint
    {
        invalid(env);
        return null_mut();
    }
    let mut values = vec![0; types.len()];
    let mut flags = vec![0; types.len()];
    (f.GetLongArrayRegion.unwrap())(env, ids, 0, values.len() as jint, values.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return null_mut();
    }
    (f.GetBooleanArrayRegion.unwrap())(env, present, 0, flags.len() as jint, flags.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return null_mut();
    }
    let streams: Vec<_> = types
        .into_iter()
        .zip(values)
        .zip(flags)
        .map(|((stream_type, id), present)| TeardownStream {
            stream_type,
            id: (present != 0).then_some(id),
        })
        .collect();
    select_teardown_types(&streams)
        .map(|types| int_array(env, &types))
        .unwrap_or(null_mut())
}
