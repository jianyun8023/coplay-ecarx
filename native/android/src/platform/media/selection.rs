use carplay_core::media::video::selection::{
    probe, probe_due, retry_attempt, retry_commit, select_decoder, software_name,
    DecoderCapabilities,
};
use jni_sys::{jboolean, jclass, jint, jintArray, jlong, jlongArray, jstring, JNIEnv};
use std::ptr::null_mut;

/// NativeVideoPolicy's installed-codec flags; unknown bits do not affect selection.
pub(super) fn decoder_capabilities(flags: &[i32]) -> Vec<DecoderCapabilities> {
    flags
        .iter()
        .map(|flags| DecoderCapabilities {
            software: flags & 1 != 0,
            alias: flags & 2 != 0,
        })
        .collect()
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeVideoPolicy_softwareName(
    env: *mut JNIEnv,
    _: jclass,
    name: jstring,
) -> jboolean {
    let f = &**env;
    let length = (f.GetStringLength.unwrap())(env, name) as usize;
    let chars = (f.GetStringChars.unwrap())(env, name, null_mut());
    if chars.is_null() {
        return 0;
    }
    let units = std::slice::from_raw_parts(chars, length);
    let result = software_name(units);
    (f.ReleaseStringChars.unwrap())(env, name, chars);
    result as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeVideoPolicy_select(
    env: *mut JNIEnv,
    _: jclass,
    input: jintArray,
    software: jboolean,
) -> jint {
    let f = &**env;
    let count = (f.GetArrayLength.unwrap())(env, input);
    let mut flags = vec![0; count as usize];
    if count != 0 {
        (f.GetIntArrayRegion.unwrap())(env, input, 0, count, flags.as_mut_ptr());
    }
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return -1;
    }
    select_decoder(&decoder_capabilities(&flags), software != 0)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeVideoPolicy_probe(
    env: *mut JNIEnv,
    _: jclass,
    now: jlong,
    interval: jlong,
    failed: jboolean,
) -> jlongArray {
    let f = &**env;
    let result = (f.NewLongArray.unwrap())(env, 2);
    if !result.is_null() {
        let plan = probe(now, interval, failed != 0);
        let values = [plan.deadline_ns, plan.interval_ms];
        (f.SetLongArrayRegion.unwrap())(env, result, 0, 2, values.as_ptr());
    }
    result
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeVideoPolicy_probeDue(
    _: *mut JNIEnv,
    _: jclass,
    due: jlong,
    now: jlong,
) -> jboolean {
    probe_due(due, now) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeVideoPolicy_retryCreate(
    env: *mut JNIEnv,
    _: jclass,
) -> jlongArray {
    ((**env).NewLongArray.unwrap())(env, 1)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeVideoPolicy_retryAttempt(
    env: *mut JNIEnv,
    _: jclass,
    token: jlongArray,
    count: jint,
) -> jint {
    let f = &**env;
    let mut value = 0;
    (f.GetLongArrayRegion.unwrap())(env, token, 0, 1, &mut value);
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return 0;
    }
    retry_attempt(value, count)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeVideoPolicy_retryCommit(
    env: *mut JNIEnv,
    _: jclass,
    token: jlongArray,
) -> jint {
    let f = &**env;
    let mut value = 0;
    (f.GetLongArrayRegion.unwrap())(env, token, 0, 1, &mut value);
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return 0;
    }
    let mut next = value;
    let attempt = retry_commit(&mut next);
    (f.SetLongArrayRegion.unwrap())(env, token, 0, 1, &next);
    attempt
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn jni_codec_flags_keep_order_aliases_unknown_bits_and_the_default_exception() {
        unsafe extern "system" fn array_len(_: *mut JNIEnv, array: jni_sys::jarray) -> jint {
            (*array.cast::<Vec<i32>>()).len() as jint
        }
        unsafe extern "system" fn read_array(
            _: *mut JNIEnv,
            array: jintArray,
            offset: jint,
            length: jint,
            output: *mut jint,
        ) {
            let values = &*array.cast::<Vec<i32>>();
            std::slice::from_raw_parts_mut(output, length as usize)
                .copy_from_slice(&values[offset as usize..(offset + length) as usize]);
        }
        unsafe extern "system" fn exception_check(_: *mut JNIEnv) -> jboolean {
            0
        }
        unsafe {
            let mut functions: jni_sys::JNINativeInterface_ = std::mem::zeroed();
            functions.GetArrayLength = Some(array_len);
            functions.GetIntArrayRegion = Some(read_array);
            functions.ExceptionCheck = Some(exception_check);
            let mut env = &functions as JNIEnv;
            for (mut flags, hardware, software, preferred) in [
                (vec![2, 1, 0, 1], 2, 1, 1),
                (vec![2, 3], -1, -1, 1),
                (vec![-1, i32::MIN, 5], 1, 2, 0),
                (vec![], -1, -1, -1),
            ] {
                let input = (&mut flags as *mut Vec<i32>).cast();
                for (requested, expected) in [(0, hardware), (1, software)] {
                    assert_eq!(
                        Java_run_jianyun_coplay_media_NativeVideoPolicy_select(
                            &mut env,
                            null_mut(),
                            input,
                            requested,
                        ),
                        expected
                    );
                }
                assert_eq!(super::super::selection_configuration::Java_run_jianyun_coplay_media_NativeVideoPolicy_defaultDecoder(
                    &mut env, null_mut(), input, 1, 1,
                ), preferred);
            }
        }
    }

    #[test]
    fn jni_probe_keeps_deadline_then_interval_and_wrapping_arithmetic() {
        unsafe extern "system" fn new_array(_: *mut JNIEnv, length: jint) -> jlongArray {
            Box::into_raw(Box::new(vec![0i64; length as usize])).cast()
        }
        unsafe extern "system" fn write_array(
            _: *mut JNIEnv,
            array: jlongArray,
            offset: jint,
            length: jint,
            input: *const jlong,
        ) {
            let values = &mut *array.cast::<Vec<i64>>();
            values[offset as usize..(offset + length) as usize]
                .copy_from_slice(std::slice::from_raw_parts(input, length as usize));
        }
        unsafe {
            let mut functions: jni_sys::JNINativeInterface_ = std::mem::zeroed();
            functions.NewLongArray = Some(new_array);
            functions.SetLongArrayRegion = Some(write_array);
            let mut env = &functions as JNIEnv;
            for (now, interval, failed, expected) in [
                (5, 2000, 1, [4_000_000_005, 4000]),
                (5, 30000, 1, [30_000_000_005, 30000]),
                (i64::MAX, 1, 0, [i64::MIN + 999_999, 1]),
                (5, i64::MAX, 1, [-1_999_995, -2]),
            ] {
                let result = Java_run_jianyun_coplay_media_NativeVideoPolicy_probe(
                    &mut env,
                    null_mut(),
                    now,
                    interval,
                    failed,
                );
                assert_eq!(*Box::from_raw(result.cast::<Vec<i64>>()), expected);
            }
        }
    }
}
