use crate::media::video::selection::configuration::{
    configuration_begin, configuration_create, configuration_query, configure_event,
    default_decoder, format_flags, name_flags, operating_rate, prefers_software, round_next,
    round_result, software_outcome, worker_wait, SoftwareOutcome,
};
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
    if !matches!(event, 0..=3 | 7..=9 | 12..=13 | 17..=19) {
        invalid(env);
        return 0;
    }
    let result = configure_event(&mut v, event, a, flags);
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
