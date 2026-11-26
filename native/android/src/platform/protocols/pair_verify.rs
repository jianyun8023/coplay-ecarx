// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial

use carplay_core::protocols::pair_verify::PairVerify;
use jni_sys::{jboolean, jbyteArray, jclass, jlong, jobject, jvalue, JNIEnv, JNI_FALSE};
use std::ptr::null_mut;

unsafe fn read_bytes(env: *mut JNIEnv, source: jbyteArray) -> Option<Vec<u8>> {
    let jni = &**env;
    if source.is_null() {
        let error = jni.FindClass.unwrap()(env, c"java/lang/NullPointerException".as_ptr());
        if !error.is_null() {
            jni.ThrowNew.unwrap()(env, error, c"null pair-verify array".as_ptr());
        }
        return None;
    }
    let len = jni.GetArrayLength.unwrap()(env, source);
    let mut bytes = vec![0; len as usize];
    jni.GetByteArrayRegion.unwrap()(env, source, 0, len, bytes.as_mut_ptr().cast());
    (jni.ExceptionCheck.unwrap()(env) == JNI_FALSE).then_some(bytes)
}

unsafe fn java_bytes(env: *mut JNIEnv, bytes: &[u8]) -> jbyteArray {
    let jni = &**env;
    let len = bytes.len() as i32;
    let target = jni.NewByteArray.unwrap()(env, len);
    if !target.is_null() {
        jni.SetByteArrayRegion.unwrap()(env, target, 0, len, bytes.as_ptr().cast());
    }
    target
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativePairVerify_create(
    env: *mut JNIEnv,
    _: jclass,
    private_seed: jbyteArray,
    id: jbyteArray,
) -> jlong {
    let Some(seed) = read_bytes(env, private_seed) else {
        return 0;
    };
    let Some(accessory) = read_bytes(env, id) else {
        return 0;
    };
    Box::into_raw(Box::new(PairVerify::new(seed, accessory))) as jlong
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativePairVerify_handle(
    env: *mut JNIEnv,
    class: jclass,
    handle: jlong,
    request: jbyteArray,
    store: jobject,
) -> jbyteArray {
    let Some(owner) = (handle as *mut PairVerify).as_mut() else {
        return null_mut();
    };
    let Some(body) = read_bytes(env, request) else {
        return null_mut();
    };
    let jni = &**env;
    let reply = owner.handle(&super::secure_random::fill, &body, |id| {
        let method = jni_member!(
            static_method,
            "run/jianyun/coplay/airplay/NativePairVerify",
            c"lookup",
            c"(Lrun/jianyun/coplay/airplay/PairingStore;[B)[B",
            jni.GetStaticMethodID.unwrap(),
            env,
            class
        );
        if method.is_null() {
            return None;
        }
        let identifier = java_bytes(env, id);
        if identifier.is_null() || jni.ExceptionCheck.unwrap()(env) != JNI_FALSE {
            return None;
        }
        let args = [jvalue { l: store }, jvalue { l: identifier }];
        let key = jni.CallStaticObjectMethodA.unwrap()(env, class, method, args.as_ptr());
        if key.is_null() || jni.ExceptionCheck.unwrap()(env) != JNI_FALSE {
            return None;
        }
        read_bytes(env, key)
    });
    if jni.ExceptionCheck.unwrap()(env) != JNI_FALSE {
        return null_mut();
    }
    java_bytes(env, &reply)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativePairVerify_shared(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
) -> jbyteArray {
    let secret = (handle as *const PairVerify)
        .as_ref()
        .and_then(PairVerify::shared_secret);
    secret.map_or(null_mut(), |key| java_bytes(env, key))
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativePairVerify_controllerId(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
) -> jbyteArray {
    let identifier = (handle as *const PairVerify)
        .as_ref()
        .and_then(PairVerify::controller_id);
    identifier.map_or(null_mut(), |bytes| java_bytes(env, bytes))
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativePairVerify_verified(
    _: *mut JNIEnv,
    _: jclass,
    handle: jlong,
) -> jboolean {
    (handle as *const PairVerify)
        .as_ref()
        .is_some_and(PairVerify::verified) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativePairVerify_keys(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
) -> jobject {
    let Some(keys) = (handle as *const PairVerify)
        .as_ref()
        .and_then(PairVerify::control_keys)
    else {
        return null_mut();
    };
    let jni = &**env;
    let dto = jni.FindClass.unwrap()(
        env,
        c"run/jianyun/coplay/airplay/PairVerify$ControlKeys".as_ptr(),
    );
    if dto.is_null() {
        return null_mut();
    }
    let init = jni_member!(
        method,
        "run/jianyun/coplay/airplay/PairVerify$ControlKeys",
        c"<init>",
        c"([B[B)V",
        jni.GetMethodID.unwrap(),
        env,
        dto
    );
    if init.is_null() {
        return null_mut();
    }
    let read = java_bytes(env, &keys.read);
    if read.is_null() || jni.ExceptionCheck.unwrap()(env) != JNI_FALSE {
        return null_mut();
    }
    let write = java_bytes(env, &keys.write);
    if write.is_null() || jni.ExceptionCheck.unwrap()(env) != JNI_FALSE {
        return null_mut();
    }
    let args = [jvalue { l: read }, jvalue { l: write }];
    jni.NewObjectA.unwrap()(env, dto, init, args.as_ptr())
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativePairVerify_destroy(
    _: *mut JNIEnv,
    _: jclass,
    handle: jlong,
) {
    if handle != 0 {
        drop(Box::from_raw(handle as *mut PairVerify));
    }
}
