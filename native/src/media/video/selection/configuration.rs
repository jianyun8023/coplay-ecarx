//! One stream's decoder degradation policy; Android supplies capability/results and executes attempts.
use jni_sys::{jboolean, jclass, jint, jintArray, jlong, jlongArray, jstring, JNIEnv};
use std::ptr::null_mut;

fn attempts(rate: i32, software: bool) -> Vec<[i32; 3]> {
    let mut out = Vec::new();
    if rate > 0 {
        out.push([0, 1, rate]);
    }
    out.extend([[0, 1, 0], [0, 0, 0]]);
    if software {
        out.push([1, 0, 0]);
    }
    out
}
fn round_next(v: &mut [i64; 26]) -> Option<[i32; 3]> {
    if v[24] != 0 {
        return None;
    }
    let flags = v[17] as i32;
    let list = attempts(v[16] as i32, flags & 1 != 0);
    while (v[15] as usize) < list.len() {
        let index = v[15] as usize;
        v[15] += 1;
        let candidate = list[index];
        let name = candidate[0];
        let software = name != 0 && flags & 2 != 0;
        if (name == 0 && v[11] != 0) || (v[19] < 29 && v[11] == 0 && software) {
            continue;
        }
        v[22] = candidate[2] as i64;
        return Some(candidate);
    }
    None
}
fn round_result(v: &mut [i64; 26], success: bool) -> i32 {
    if !success {
        return 0;
    }
    v[24] = 1;
    (v[16] > 0 && v[22] == 0) as i32
}
fn name_flags(name: &[u16]) -> i32 {
    let starts = |prefix: &[u8]| {
        name.iter()
            .take(prefix.len())
            .copied()
            .eq(prefix.iter().copied().map(u16::from))
    };
    (starts(b"c2.qti.") || starts(b"omx.qcom.")) as i32
}
fn configure_event(v: &mut [i64], event: i32, a: i32, flags: i32) -> i32 {
    match event {
        0 => {
            v[11] = 0;
            0
        } // new configure pass
        1 => {
            v[1] = a as i64;
            0
        }
        2 => {
            // runtime private-parameter rejection
            if v[5] != 0 && v[7] == 0 {
                v[7] = 1;
                1
            } else {
                0
            }
        }
        3 => {
            let previous = v[0] as i32;
            v[0] = 0;
            previous
        }
        7 => {
            v[11] = a as i64;
            0
        }
        8 => {
            // facts about the codec which configure/start actually accepted
            v[5] = (flags & 1 != 0) as i64;
            0
        }
        9 => {
            v[12] = super::probe(0, v[12], true)[1];
            0
        }
        12 => (v[1] > 0 && flags & 1 != 0 && v[25] == 0) as i32, // codec failure before first rendered frame
        13 => {
            v[1] = 0;
            v[5] = 0;
            0
        }
        17 => {
            v[25] = 1;
            0
        }
        18 => {
            v[25] = 0;
            0
        }
        19 => {
            if flags & 1 != 0 {
                v[7] = 1;
                1
            } else {
                0
            }
        }
        _ => unreachable!(),
    }
}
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
    if stream_type == 110 && labelled == 0 && frame_rate > 0 {
        frame_rate
    } else {
        0
    }
}
#[no_mangle]
pub extern "system" fn Java_run_jianyun_coplay_media_NativeVideoPolicy_workerWait(
    _: *mut JNIEnv,
    _: jclass,
    drains: jboolean,
    last: jlong,
    now: jlong,
) -> jlong {
    if drains != 0 && last != 0 && now.wrapping_sub(last) < 500_000_000 {
        5
    } else {
        50
    }
}
#[no_mangle]
pub extern "system" fn Java_run_jianyun_coplay_media_NativeVideoPolicy_prefersSoftware(
    _: *mut JNIEnv,
    _: jclass,
    sdk: jint,
    hevc: jboolean,
    requested: jboolean,
) -> jboolean {
    (sdk >= 29 && hevc != 0 && requested != 0) as jboolean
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
    if software != 0 {
        if let Some(index) = flags.iter().position(|f| f & 1 != 0) {
            return index as i32;
        }
    }
    if hardware_failed != 0 {
        -1
    } else {
        super::select_decoder(&flags, false)
    }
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
    if hardware == 0 || software == 0 || preferred != 0 {
        if hardware != 0 && same_hardware != 0 {
            v[12] = 2_000;
            write_state(env, state, &v);
        }
        0
    } else {
        1
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeVideoPolicy_configurationCreate(
    env: *mut JNIEnv,
    _: jclass,
    rate: jint,
    vendor_refused: jboolean,
) -> jlongArray {
    let mut v = [0; 26];
    v[0] = rate as i64;
    v[7] = (vendor_refused != 0) as i64;
    v[12] = 2_000;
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
    configure_event(&mut v, 0, 0, 0);
    v[15..25].copy_from_slice(&[0, rate as i64, flags as i64, 0, sdk as i64, 0, 0, 0, 0, 0]);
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
    match field {
        0 | 1 | 5 | 7 | 11 | 12 | 22 => v[field as usize],
        _ => {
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
    let low = tuned != 0 && sdk >= 30 && advertised_low_latency != 0;
    let vendor = tuned != 0 && vendor_requested != 0 && v[7] == 0 && name_flags & 1 != 0;
    (low as i32) | ((vendor as i32) << 1)
}

#[cfg(test)]
mod contracts {
    use super::*;

    #[test]
    fn attempts_keep_rate_first_and_software_last() {
        assert_eq!(
            attempts(30, true),
            [[0, 1, 30], [0, 1, 0], [0, 0, 0], [1, 0, 0]]
        );
        assert_eq!(attempts(-1, false), [[0, 1, 0], [0, 0, 0]]);
    }

    #[test]
    fn round_advances_after_failures_and_commits_only_success() {
        let mut v = [0; 26];
        v[16] = 60;
        v[17] = 3;
        v[19] = 28;
        assert_eq!(round_next(&mut v), Some([0, 1, 60]));
        assert_eq!(round_result(&mut v, false), 0);
        v[11] = 1; // hardware creation exhausted its retries
        assert_eq!(round_next(&mut v), Some([1, 0, 0]));
        assert_eq!(round_result(&mut v, true), 1);
        assert_eq!(round_next(&mut v), None);
    }

    #[test]
    fn active_degradation_notifies_vendor_rejection_once() {
        let mut v = [0; 26];
        v[0] = 60;
        v[12] = 2_000;
        configure_event(&mut v, 8, 0, 1);
        assert_eq!(configure_event(&mut v, 2, 0, 0), 1);
        assert_eq!(configure_event(&mut v, 2, 0, 0), 0);
        assert_eq!(configure_event(&mut v, 3, 0, 0), 60);
        assert_eq!(v[0], 0);
        configure_event(&mut v, 1, 30, 0);
        assert_eq!(configure_event(&mut v, 12, 0, 1), 1);
        configure_event(&mut v, 17, 0, 0);
        assert_eq!(configure_event(&mut v, 12, 0, 1), 0);
        configure_event(&mut v, 18, 0, 0);
        assert_eq!(configure_event(&mut v, 12, 0, 1), 1);
        assert_eq!(configure_event(&mut v, 19, 0, 0), 0);
        assert_eq!(configure_event(&mut v, 19, 0, 1), 1);
        for expected in [4_000, 8_000, 16_000, 30_000, 30_000] {
            configure_event(&mut v, 9, 0, 0);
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
