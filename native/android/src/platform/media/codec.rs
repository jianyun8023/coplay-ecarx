//! SDK byte-array adapters for screen configuration and receiver wire conversions.
use carplay_core::media::video::annexb;
use carplay_core::media::video::codec::{avc_parameter_sets, config, hevc_csd, Codec};
use jni_sys::{jboolean, jbyteArray, jclass, jint, jintArray, jlong, jobjectArray, JNIEnv};
use std::ptr::null_mut;

unsafe fn read(env: *mut JNIEnv, array: jbyteArray) -> Option<Vec<u8>> {
    let f = &**env;
    let count = (f.GetArrayLength.unwrap())(env, array);
    let mut bytes = vec![0; count as usize];
    if count != 0 {
        (f.GetByteArrayRegion.unwrap())(env, array, 0, count, bytes.as_mut_ptr().cast());
    }
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        None
    } else {
        Some(bytes)
    }
}
unsafe fn bytes(env: *mut JNIEnv, values: &[u8]) -> jbyteArray {
    let out = ((**env).NewByteArray.unwrap())(env, values.len() as i32);
    if !out.is_null() {
        ((**env).SetByteArrayRegion.unwrap())(
            env,
            out,
            0,
            values.len() as i32,
            values.as_ptr().cast(),
        );
    }
    out
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeScreenCodec_avcParameterSets(
    env: *mut JNIEnv,
    _: jclass,
    input: jbyteArray,
) -> jobjectArray {
    let Some(input) = read(env, input) else {
        return null_mut();
    };
    let f = &**env;
    if (f.PushLocalFrame.unwrap())(env, 8) < 0 {
        return null_mut();
    }
    let result = (|| {
        let c = (f.FindClass.unwrap())(env, c"[B".as_ptr());
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            return None;
        }
        let out = (f.NewObjectArray.unwrap())(env, 2, c, null_mut());
        if out.is_null() {
            return None;
        }
        for (i, value) in avc_parameter_sets(&input).iter().enumerate() {
            let value = bytes(env, value);
            if (f.ExceptionCheck.unwrap())(env) != 0 {
                return None;
            }
            (f.SetObjectArrayElement.unwrap())(env, out, i as i32, value);
            (f.DeleteLocalRef.unwrap())(env, value);
            if (f.ExceptionCheck.unwrap())(env) != 0 {
                return None;
            }
        }
        Some(out)
    })()
    .unwrap_or(null_mut());
    (f.PopLocalFrame.unwrap())(env, result)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeScreenCodec_hevcCsd(
    env: *mut JNIEnv,
    _: jclass,
    input: jbyteArray,
) -> jbyteArray {
    let Some(input) = read(env, input) else {
        return null_mut();
    };
    bytes(env, &hevc_csd(&input))
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeScreenCodec_annexBCopy(
    env: *mut JNIEnv,
    _: jclass,
    input: jbyteArray,
) -> jbyteArray {
    let Some(mut value) = read(env, input) else {
        return null_mut();
    };
    if annexb::starts_with_start_code(&value) {
        return input;
    }
    if !annexb::to_annex_b_in_place(&mut value) {
        value.clear();
    }
    bytes(env, &value)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeScreenCodec_randomAccess(
    env: *mut JNIEnv,
    _: jclass,
    input: jbyteArray,
    hevc: jboolean,
) -> jboolean {
    let Some(input) = read(env, input) else {
        return 0;
    };
    let flag = if hevc != 0 {
        annexb::FLAG_RANDOM_ACCESS_H265
    } else {
        annexb::FLAG_RANDOM_ACCESS_H264
    };
    (annexb::random_access_flags(&input) & flag != 0) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeScreenCodec_senderNanos(
    env: *mut JNIEnv,
    _: jclass,
    header: jbyteArray,
) -> jlong {
    read(env, header).map_or(0, |bytes| annexb::sender_nanos(&bytes))
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeScreenCodec_annexB(
    env: *mut JNIEnv,
    _: jclass,
    payload: jbyteArray,
) {
    let Some(mut bytes) = read(env, payload) else {
        return;
    };
    if annexb::to_annex_b_in_place(&mut bytes) {
        ((**env).SetByteArrayRegion.unwrap())(
            env,
            payload,
            0,
            bytes.len() as jint,
            bytes.as_ptr().cast(),
        );
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeScreenCodec_config(
    env: *mut JNIEnv,
    _: jclass,
    payload: jbyteArray,
) -> jintArray {
    let Some(bytes) = read(env, payload) else {
        return null_mut();
    };
    let f = &**env;
    let result = (f.NewIntArray.unwrap())(env, 2);
    if !result.is_null() {
        let layout = config(&bytes);
        let values = [
            match layout.codec {
                Codec::Avc => 0,
                Codec::Hevc => 1,
                Codec::Other(value) => value as i32,
            },
            layout.offset as i32,
        ];
        (f.SetIntArrayRegion.unwrap())(env, result, 0, 2, values.as_ptr());
    }
    result
}
