use crate::media::video::selection::{
    probe, probe_due, retry_attempt, retry_commit, select_decoder, software_name,
};
use jni_sys::{jboolean, jclass, jint, jintArray, jlong, jlongArray, jstring, JNIEnv};
use std::ptr::null_mut;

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
    select_decoder(&flags, software != 0)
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
        (f.SetLongArrayRegion.unwrap())(
            env,
            result,
            0,
            2,
            probe(now, interval, failed != 0).as_ptr(),
        );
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
