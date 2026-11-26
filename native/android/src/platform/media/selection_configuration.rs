use carplay_core::media::video::selection::configuration::{self, *};

fn snapshot(v: &[i64; 26]) -> ConfigurationSnapshot {
    ConfigurationSnapshot {
        requested_rate: v[0] as i32,
        active_rate: v[1] as i32,
        vendor_active: v[5] != 0,
        vendor_refused: v[7] != 0,
        hardware_failed: v[11] != 0,
        probe_interval_ms: v[12],
        attempt_index: v[15],
        round_rate: v[16] as i32,
        sdk: v[19] as i32,
        candidate_rate: v[22] as i32,
        succeeded: v[24] != 0,
        rendered: v[25] != 0,
        capabilities: RoundCapabilities {
            fallback_available: v[17] & 1 != 0,
            fallback_software: v[17] & 2 != 0,
        },
    }
}

fn store(v: &mut [i64; 26], state: ConfigurationSnapshot) {
    v[0] = state.requested_rate as i64;
    v[1] = state.active_rate as i64;
    v[5] = state.vendor_active as i64;
    v[7] = state.vendor_refused as i64;
    v[11] = state.hardware_failed as i64;
    v[12] = state.probe_interval_ms;
    v[15] = state.attempt_index;
    v[16] = state.round_rate as i64;
    v[19] = state.sdk as i64;
    v[22] = state.candidate_rate as i64;
    v[24] = state.succeeded as i64;
    v[25] = state.rendered as i64;
}

fn configuration_create(rate: i32, refused: bool) -> [i64; 26] {
    let mut v = [0; 26];
    store(&mut v, configuration::configuration_create(rate, refused));
    v
}

fn configuration_begin(v: &mut [i64; 26], rate: i32, flags: i32, sdk: i32) {
    let mut state = snapshot(v);
    configuration::configuration_begin(
        &mut state,
        rate,
        RoundCapabilities {
            fallback_available: flags & 1 != 0,
            fallback_software: flags & 2 != 0,
        },
        sdk,
    );
    v[15..25].fill(0);
    v[17] = flags as i64;
    store(v, state);
}

fn round_next(v: &mut [i64; 26]) -> Option<[i32; 3]> {
    let mut state = snapshot(v);
    let attempt = configuration::round_next(&mut state);
    store(v, state);
    attempt.map(|attempt| {
        [
            match attempt.decoder {
                DecoderChoice::Primary => 0,
                DecoderChoice::Fallback => 1,
            },
            attempt.tuned as i32,
            attempt.operating_rate,
        ]
    })
}

fn round_result(v: &mut [i64; 26], success: bool) -> i32 {
    let mut state = snapshot(v);
    let result = configuration::round_result(&mut state, success);
    store(v, state);
    match result {
        RoundResult::Failed | RoundResult::Configured => 0,
        RoundResult::OperatingRateRemoved => 1,
    }
}

fn name_flags(name: &[u16]) -> i32 {
    configuration::name_capabilities(name).vendor_parameters as i32
}

fn configure_event(v: &mut [i64; 26], event: i32, a: i32, flags: i32) -> Option<i32> {
    let event = match event {
        0 => ConfigurationEvent::BeginPass,
        1 => ConfigurationEvent::ActiveRate(a),
        2 => ConfigurationEvent::RuntimeVendorRejected,
        3 => ConfigurationEvent::DisableOperatingRate,
        7 => ConfigurationEvent::HardwareFailed(a != 0),
        8 => ConfigurationEvent::VendorAccepted(flags & 1 != 0),
        9 => ConfigurationEvent::ProbeFailed,
        12 => ConfigurationEvent::FailureBeforeFirstFrame {
            codec_failed: flags & 1 != 0,
        },
        13 => ConfigurationEvent::Released,
        17 => ConfigurationEvent::Rendered,
        18 => ConfigurationEvent::ResetRendered,
        19 => ConfigurationEvent::VendorRejected {
            attempted: flags & 1 != 0,
        },
        _ => return None,
    };
    let mut state = snapshot(v);
    let effect = configuration::configure_event(&mut state, event);
    store(v, state);
    Some(match effect {
        ConfigurationEffect::None => 0,
        ConfigurationEffect::VendorRejected | ConfigurationEffect::RetryWithoutOperatingRate => 1,
        ConfigurationEffect::DisabledOperatingRate { previous } => previous,
    })
}

fn software_outcome(
    v: &mut [i64; 26],
    hardware: bool,
    software: bool,
    preferred: bool,
    same: bool,
) -> SoftwareOutcome {
    let mut state = snapshot(v);
    let outcome = configuration::software_outcome(&mut state, hardware, software, preferred, same);
    store(v, state);
    outcome
}

fn configuration_query(v: &[i64; 26], field: i32) -> Option<i64> {
    match field {
        0 | 1 | 5 | 7 | 11 | 12 | 22 => Some(v[field as usize]),
        _ => None,
    }
}

fn format_flags(v: &[i64; 26], tuned: bool, vendor: bool, sdk: i32, low: bool, flags: i32) -> i32 {
    let options = configuration::format_options(
        &snapshot(v),
        tuned,
        vendor,
        sdk,
        low,
        NameCapabilities {
            vendor_parameters: flags & 1 != 0,
        },
    );
    options.low_latency as i32 | ((options.vendor_parameters as i32) << 1)
}

use jni_sys::{jboolean, jclass, jint, jintArray, jlong, jlongArray, jstring, JNIEnv};
use std::ptr::null_mut;

unsafe fn invalid(env: *mut JNIEnv) {
    let f = &**env;
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return;
    }
    let c = (f.FindClass.unwrap())(env, c"java/lang/IllegalArgumentException".as_ptr());
    if !c.is_null() {
        (f.ThrowNew.unwrap())(env, c, c"Invalid decoder configuration state".as_ptr());
    }
}
unsafe fn ints(env: *mut JNIEnv, values: &[i32]) -> jintArray {
    let out = ((**env).NewIntArray.unwrap())(env, values.len() as i32);
    if !out.is_null() {
        ((**env).SetIntArrayRegion.unwrap())(env, out, 0, values.len() as i32, values.as_ptr());
    }
    out
}
unsafe fn read_ints(env: *mut JNIEnv, input: jintArray) -> Option<Vec<i32>> {
    let f = &**env;
    let n = (f.GetArrayLength.unwrap())(env, input);
    let mut v = vec![0; n as usize];
    if n > 0 {
        (f.GetIntArrayRegion.unwrap())(env, input, 0, n, v.as_mut_ptr());
    }
    ((f.ExceptionCheck.unwrap())(env) == 0).then_some(v)
}
unsafe fn read_state(env: *mut JNIEnv, input: jlongArray) -> Option<[i64; 26]> {
    if input.is_null() || ((**env).GetArrayLength.unwrap())(env, input) != 26 {
        invalid(env);
        return None;
    }
    let mut v = [0; 26];
    ((**env).GetLongArrayRegion.unwrap())(env, input, 0, 26, v.as_mut_ptr());
    (((**env).ExceptionCheck.unwrap())(env) == 0).then_some(v)
}
unsafe fn write_state(env: *mut JNIEnv, input: jlongArray, v: &[i64; 26]) {
    ((**env).SetLongArrayRegion.unwrap())(env, input, 0, 26, v.as_ptr());
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeVideoPolicy_nameFlags(
    env: *mut JNIEnv,
    _: jclass,
    name: jstring,
) -> jint {
    let f = &**env;
    let len = (f.GetStringLength.unwrap())(env, name) as usize;
    let chars = (f.GetStringChars.unwrap())(env, name, null_mut());
    if chars.is_null() {
        return 0;
    }
    let result = name_flags(std::slice::from_raw_parts(chars, len));
    (f.ReleaseStringChars.unwrap())(env, name, chars);
    result
}
#[no_mangle]
pub extern "system" fn Java_run_jianyun_coplay_media_NativeVideoPolicy_operatingRate(
    _: *mut JNIEnv,
    _: jclass,
    stream_type: jint,
    labelled: jboolean,
    frame_rate: jint,
) -> jint {
    operating_rate(stream_type, labelled != 0, frame_rate)
}
#[no_mangle]
pub extern "system" fn Java_run_jianyun_coplay_media_NativeVideoPolicy_workerWait(
    _: *mut JNIEnv,
    _: jclass,
    drains: jboolean,
    last: jlong,
    now: jlong,
) -> jlong {
    worker_wait(drains != 0, last, now)
}
#[no_mangle]
pub extern "system" fn Java_run_jianyun_coplay_media_NativeVideoPolicy_prefersSoftware(
    _: *mut JNIEnv,
    _: jclass,
    sdk: jint,
    hevc: jboolean,
    requested: jboolean,
) -> jboolean {
    prefers_software(sdk, hevc != 0, requested != 0) as jboolean
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeVideoPolicy_defaultDecoder(
    env: *mut JNIEnv,
    _: jclass,
    flags: jintArray,
    software: jboolean,
    hardware_failed: jboolean,
) -> jint {
    let Some(flags) = read_ints(env, flags) else {
        return -1;
    };
    default_decoder(
        &super::selection::decoder_capabilities(&flags),
        software != 0,
        hardware_failed != 0,
    )
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeVideoPolicy_softwareOutcome(
    env: *mut JNIEnv,
    _: jclass,
    state: jlongArray,
    hardware: jboolean,
    software: jboolean,
    preferred: jboolean,
    same_hardware: jboolean,
) -> jint {
    let Some(mut v) = read_state(env, state) else {
        return 0;
    };
    match software_outcome(
        &mut v,
        hardware != 0,
        software != 0,
        preferred != 0,
        same_hardware != 0,
    ) {
        SoftwareOutcome::Keep => 0,
        SoftwareOutcome::ResetProbeInterval => {
            write_state(env, state, &v);
            0
        }
        SoftwareOutcome::ProbeHardware => 1,
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeVideoPolicy_configurationCreate(
    env: *mut JNIEnv,
    _: jclass,
    rate: jint,
    vendor_refused: jboolean,
) -> jlongArray {
    let v = configuration_create(rate, vendor_refused != 0);
    let out = ((**env).NewLongArray.unwrap())(env, 26);
    if !out.is_null() {
        write_state(env, out, &v);
    }
    out
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeVideoPolicy_configurationBegin(
    env: *mut JNIEnv,
    _: jclass,
    state: jlongArray,
    rate: jint,
    flags: jint,
    sdk: jint,
) {
    let Some(mut v) = read_state(env, state) else {
        return;
    };
    configuration_begin(&mut v, rate, flags, sdk);
    write_state(env, state, &v);
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeVideoPolicy_configurationNext(
    env: *mut JNIEnv,
    _: jclass,
    state: jlongArray,
) -> jintArray {
    let Some(mut v) = read_state(env, state) else {
        return null_mut();
    };
    let candidate = round_next(&mut v);
    write_state(env, state, &v);
    ints(
        env,
        candidate
            .as_ref()
            .map_or(&[], |candidate| candidate.as_slice()),
    )
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeVideoPolicy_configurationResult(
    env: *mut JNIEnv,
    _: jclass,
    state: jlongArray,
    success: jboolean,
) -> jint {
    let Some(mut v) = read_state(env, state) else {
        return 0;
    };
    let result = round_result(&mut v, success != 0);
    write_state(env, state, &v);
    result
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeVideoPolicy_configurationQuery(
    env: *mut JNIEnv,
    _: jclass,
    state: jlongArray,
    field: jint,
) -> jlong {
    let Some(v) = read_state(env, state) else {
        return 0;
    };
    match configuration_query(&v, field) {
        Some(value) => value,
        None => {
            invalid(env);
            0
        }
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeVideoPolicy_configurationEvent(
    env: *mut JNIEnv,
    _: jclass,
    state: jlongArray,
    event: jint,
    a: jint,
    flags: jint,
) -> jint {
    let Some(mut v) = read_state(env, state) else {
        return 0;
    };
    let Some(result) = configure_event(&mut v, event, a, flags) else {
        invalid(env);
        return 0;
    };
    write_state(env, state, &v);
    result
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeVideoPolicy_formatFlags(
    env: *mut JNIEnv,
    _: jclass,
    state: jlongArray,
    tuned: jboolean,
    vendor_requested: jboolean,
    sdk: jint,
    advertised_low_latency: jboolean,
    name_flags: jint,
) -> jint {
    let Some(v) = read_state(env, state) else {
        return 0;
    };
    format_flags(
        &v,
        tuned != 0,
        vendor_requested != 0,
        sdk,
        advertised_low_latency != 0,
        name_flags,
    )
}

#[cfg(test)]
mod contracts {
    use super::*;

    #[test]
    fn round_advances_after_failures_and_commits_only_success() {
        let mut v = [0; 26];
        v[16] = 60;
        v[17] = 3;
        v[19] = 28;
        assert_eq!(round_next(&mut v), Some([0, 1, 60]));
        assert_eq!(round_result(&mut v, false), 0);
        v[11] = 1;
        assert_eq!(round_next(&mut v), Some([1, 0, 0]));
        assert_eq!(round_result(&mut v, true), 1);
        assert_eq!(round_next(&mut v), None);
    }

    #[test]
    fn active_degradation_notifies_vendor_rejection_once() {
        let mut v = [0; 26];
        v[0] = 60;
        v[12] = 2_000;
        assert_eq!(configure_event(&mut v, 8, 0, 1), Some(0));
        assert_eq!(configure_event(&mut v, 2, 0, 0), Some(1));
        assert_eq!(configure_event(&mut v, 2, 0, 0), Some(0));
        assert_eq!(configure_event(&mut v, 3, 0, 0), Some(60));
        assert_eq!(v[0], 0);
        assert_eq!(configure_event(&mut v, 1, 30, 0), Some(0));
        assert_eq!(configure_event(&mut v, 12, 0, 1), Some(1));
        assert_eq!(configure_event(&mut v, 17, 0, 0), Some(0));
        assert_eq!(configure_event(&mut v, 12, 0, 1), Some(0));
        assert_eq!(configure_event(&mut v, 18, 0, 0), Some(0));
        assert_eq!(configure_event(&mut v, 12, 0, 1), Some(1));
        assert_eq!(configure_event(&mut v, 19, 0, 0), Some(0));
        assert_eq!(configure_event(&mut v, 19, 0, 1), Some(1));
        for expected in [4_000, 8_000, 16_000, 30_000, 30_000] {
            assert_eq!(configure_event(&mut v, 9, 0, 0), Some(0));
            assert_eq!(v[12], expected);
        }
        assert_eq!(
            name_flags(
                &"omx.qcom.video.decoder.avc"
                    .encode_utf16()
                    .collect::<Vec<_>>()
            ),
            1
        );
    }
}
