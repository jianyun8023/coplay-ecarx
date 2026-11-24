use crate::platform::jvm::Env;
use crate::vehicle::vehicle_speed::{pascd_encode, speed_gear, speed_sample, speed_snapshot};
use jni_sys::{
    jclass, jdouble, jdoubleArray, jint, jlong, jlongArray, jobjectArray, jstring, JNIEnv,
};

unsafe fn speed_read(env: *mut JNIEnv, state: jlongArray) -> Option<Vec<i64>> {
    let f = &**env;
    if state.is_null() {
        return None;
    }
    let count = (f.GetArrayLength.unwrap())(env, state);
    let mut words = vec![0; count as usize];
    (f.GetLongArrayRegion.unwrap())(env, state, 0, count, words.as_mut_ptr());
    ((f.ExceptionCheck.unwrap())(env) == 0).then_some(words)
}

unsafe fn speed_array(env: *mut JNIEnv, words: &[i64]) -> jlongArray {
    let f = &**env;
    let result = (f.NewLongArray.unwrap())(env, words.len() as jint);
    if !result.is_null() {
        (f.SetLongArrayRegion.unwrap())(env, result, 0, words.len() as jint, words.as_ptr());
    }
    result
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeVehicleSpeed_speedGear(
    env: *mut JNIEnv,
    _: jclass,
    state: jlongArray,
    gear: jint,
) -> jlongArray {
    let Some(words) = speed_read(env, state) else {
        return std::ptr::null_mut();
    };
    speed_array(env, &speed_gear(&words, gear))
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeVehicleSpeed_speedSample(
    env: *mut JNIEnv,
    _: jclass,
    state: jlongArray,
    elapsed: jlong,
    speed: jdouble,
) -> jlongArray {
    let Some(words) = speed_read(env, state) else {
        return std::ptr::null_mut();
    };
    speed_array(env, &speed_sample(&words, elapsed, speed))
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeVehicleSpeed_speedSnapshot(
    env: *mut JNIEnv,
    _: jclass,
    state: jlongArray,
) -> jdoubleArray {
    let Some(words) = speed_read(env, state) else {
        return std::ptr::null_mut();
    };
    let values = speed_snapshot(&words);
    let f = &**env;
    let result = (f.NewDoubleArray.unwrap())(env, values.len() as jint);
    if !result.is_null() {
        (f.SetDoubleArrayRegion.unwrap())(env, result, 0, values.len() as jint, values.as_ptr());
    }
    result
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeVehicleSpeed_pascdEncode(
    env: *mut JNIEnv,
    _class: jclass,
    gear: jint,
    formatted_parts: jobjectArray,
) -> jstring {
    if formatted_parts.is_null() {
        return std::ptr::null_mut();
    }
    let f = &**env;
    let count = (f.GetArrayLength.unwrap())(env, formatted_parts);
    if count < 3 || count % 2 == 0 || !(0..=3).contains(&gear) {
        return std::ptr::null_mut();
    }
    let mut parts = Vec::with_capacity(count as usize);
    for index in 0..count {
        let value = (f.GetObjectArrayElement.unwrap())(env, formatted_parts, index) as jstring;
        if value.is_null() {
            return std::ptr::null_mut();
        }
        let chars = (f.GetStringChars.unwrap())(env, value, std::ptr::null_mut());
        if chars.is_null() {
            (f.DeleteLocalRef.unwrap())(env, value);
            return std::ptr::null_mut();
        }
        let length = (f.GetStringLength.unwrap())(env, value) as usize;
        parts.push(String::from_utf16_lossy(std::slice::from_raw_parts(
            chars, length,
        )));
        (f.ReleaseStringChars.unwrap())(env, value, chars);
        (f.DeleteLocalRef.unwrap())(env, value);
    }
    match pascd_encode(gear, &parts) {
        Some(sentence) => Env(env).string(&sentence),
        None => std::ptr::null_mut(),
    }
}
