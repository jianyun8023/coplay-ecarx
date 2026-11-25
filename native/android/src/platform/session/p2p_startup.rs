//! Wi-Fi Direct startup JNI arrays and entry points over the core's policy and state.

use carplay_core::session::p2p_startup::{
    channel_plan, frequency, remembered_request, requires_hotspot_interlock, valid_channel,
    ChannelPreference, CompatibilityEffect, PlanInput, RejectionEffect, Request, RequestMode,
    Startup, StartupSnapshot,
};
use jni_sys::{jboolean, jclass, jint, jintArray, jlong, JNIEnv};

fn input(
    station: i32,
    preferred_mode: i32,
    preferred_frequency: i32,
    has_preferred_frequency: bool,
    channel: i32,
    band: bool,
    five: bool,
) -> PlanInput {
    PlanInput {
        station_frequency_mhz: station,
        prefer_compatible: preferred_mode == 4,
        preferred_frequency_mhz: has_preferred_frequency.then_some(preferred_frequency),
        channel: match channel {
            0 => ChannelPreference::Automatic,
            -5 => ChannelPreference::FiveGhz,
            -2 => ChannelPreference::TwoGhz,
            value if value > 0 => ChannelPreference::Fixed(value),
            _ => ChannelPreference::Other,
        },
        band_requests: band,
        five_ghz: five,
    }
}
fn request_words(request: Request) -> [i32; 2] {
    [request.mode as i32, request.frequency_mhz]
}
fn progress_words(state: &Startup) -> [i32; 2] {
    let snapshot = state.snapshot();
    [
        snapshot.cursor.map(|index| index as i32).unwrap_or(-1),
        snapshot.busy_retried as i32,
    ]
}
fn encode(state: &Startup) -> Vec<i32> {
    let snapshot = state.snapshot();
    let mut values = vec![
        snapshot.cursor.map(|index| index as i32).unwrap_or(-1),
        snapshot.busy_retried as i32,
        snapshot.manual as i32,
    ];
    values.extend(snapshot.plan.into_iter().flat_map(request_words));
    values
}

unsafe fn array(env: *mut JNIEnv, values: &[i32]) -> jintArray {
    let f = &**env;
    let result = (f.NewIntArray.unwrap())(env, values.len() as jint);
    if !result.is_null() {
        (f.SetIntArrayRegion.unwrap())(env, result, 0, values.len() as jint, values.as_ptr());
    }
    result
}
unsafe fn read(env: *mut JNIEnv, owner: jintArray) -> Option<Startup> {
    let f = &**env;
    let length = (f.GetArrayLength.unwrap())(env, owner);
    let mut values = vec![0; length as usize];
    (f.GetIntArrayRegion.unwrap())(env, owner, 0, length, values.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 || values.len() < 5 {
        None
    } else {
        if values[0] < -1 || !(0..=1).contains(&values[1]) || !(0..=1).contains(&values[2]) {
            return None;
        }
        let mut plan = Vec::new();
        for pair in values[3..].chunks_exact(2) {
            let mode = match pair[0] {
                0 => RequestMode::AlignedFiveGhz,
                1 => RequestMode::AlignedTwoGhz,
                2 => RequestMode::FixedFiveGhz,
                3 => RequestMode::FixedTwoGhz,
                4 => RequestMode::Compatible,
                5 => RequestMode::Manual,
                6 => RequestMode::BandFiveGhz,
                7 => RequestMode::BandTwoGhz,
                _ => return None,
            };
            plan.push(Request {
                mode,
                frequency_mhz: pair[1],
            });
        }
        Some(Startup::from_snapshot(StartupSnapshot {
            cursor: (values[0] >= 0).then_some(values[0] as usize),
            busy_retried: values[1] != 0,
            manual: values[2] != 0,
            plan,
        }))
    }
}

#[no_mangle]
pub extern "system" fn Java_run_jianyun_coplay_network_NativeP2pStartup_validChannel(
    _: *mut JNIEnv,
    _: jclass,
    channel: jint,
) -> jboolean {
    valid_channel(channel) as jboolean
}
#[no_mangle]
pub extern "system" fn Java_run_jianyun_coplay_network_NativeP2pStartup_frequency(
    _: *mut JNIEnv,
    _: jclass,
    channel: jint,
) -> jint {
    frequency(channel)
}
#[no_mangle]
pub extern "system" fn Java_run_jianyun_coplay_network_NativeP2pStartup_remembered(
    _: *mut JNIEnv,
    _: jclass,
    value: jint,
) -> jint {
    remembered_request(value)
        .map(|request| request.mode as i32)
        .unwrap_or(-1)
}
#[no_mangle]
pub extern "system" fn Java_run_jianyun_coplay_network_NativeP2pStartup_hotspotConflict(
    _: *mut JNIEnv,
    _: jclass,
    sdk: jint,
    hotspot: jboolean,
    busy: jboolean,
    reply: jlong,
) -> jboolean {
    requires_hotspot_interlock(sdk >= 33, hotspot != 0, busy != 0, reply) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_network_NativeP2pStartup_plan(
    env: *mut JNIEnv,
    _: jclass,
    station: jint,
    preferred_mode: jint,
    preferred_frequency: jint,
    has_preferred_frequency: jboolean,
    channel: jint,
    band: jboolean,
    five: jboolean,
) -> jintArray {
    let values: Vec<_> = channel_plan(input(
        station,
        preferred_mode,
        preferred_frequency,
        has_preferred_frequency != 0,
        channel,
        band != 0,
        five != 0,
    ))
    .into_iter()
    .flat_map(request_words)
    .collect();
    array(env, &values)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_network_NativeP2pStartup_start(
    env: *mut JNIEnv,
    _: jclass,
    station: jint,
    preferred_mode: jint,
    preferred_frequency: jint,
    has_preferred_frequency: jboolean,
    channel: jint,
    band: jboolean,
    five: jboolean,
) -> jintArray {
    let state = Startup::new(input(
        station,
        preferred_mode,
        preferred_frequency,
        has_preferred_frequency != 0,
        channel,
        band != 0,
        five != 0,
    ));
    array(env, &encode(&state))
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_network_NativeP2pStartup_current(
    env: *mut JNIEnv,
    _: jclass,
    owner: jintArray,
) -> jintArray {
    let Some(values) = read(env, owner) else {
        return std::ptr::null_mut();
    };
    let Some(request) = values.current() else {
        return std::ptr::null_mut();
    };
    array(env, &request_words(request))
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_network_NativeP2pStartup_compatibility(
    env: *mut JNIEnv,
    _: jclass,
    owner: jintArray,
) -> jint {
    let Some(mut values) = read(env, owner) else {
        return 0;
    };
    let result = match values.compatibility() {
        CompatibilityEffect::PreserveFailure => 0,
        CompatibilityEffect::RejectManual => 1,
        CompatibilityEffect::RetryCompatible => 2,
    };
    ((**env).SetIntArrayRegion.unwrap())(env, owner, 0, 2, progress_words(&values).as_ptr());
    result
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_network_NativeP2pStartup_rejected(
    env: *mut JNIEnv,
    _: jclass,
    owner: jintArray,
    busy: jboolean,
    terminal: jboolean,
) -> jint {
    let Some(mut values) = read(env, owner) else {
        return 0;
    };
    let result = match values.rejected(busy != 0, terminal != 0) {
        RejectionEffect::PreserveFailure => 0,
        RejectionEffect::AddChannelContext => 1,
        RejectionEffect::Retry => 2,
    };
    ((**env).SetIntArrayRegion.unwrap())(env, owner, 0, 2, progress_words(&values).as_ptr());
    result
}
