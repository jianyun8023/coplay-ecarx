// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial

use carplay_core::protocols::pair_setup::{Enrollment, PairSetup, Step};
use jni_sys::{jboolean, jbyteArray, jclass, jlong, jobject, jvalue, JNIEnv, JNI_FALSE};
use std::ptr::null_mut;
use std::sync::{Arc, Mutex};

unsafe fn read_bytes(env: *mut JNIEnv, source: jbyteArray) -> Option<Vec<u8>> {
    let jni = &**env;
    if source.is_null() {
        let error = jni.FindClass.unwrap()(env, c"java/lang/NullPointerException".as_ptr());
        if !error.is_null() {
            jni.ThrowNew.unwrap()(env, error, c"null pair-setup array".as_ptr());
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

// None leaves a JVM failure pending. Only an Exception from the actual save
// maps to a negative protocol reply. Errors escape as the original Throwable.
unsafe fn persist(
    env: *mut JNIEnv,
    class: jclass,
    store: jobject,
    enrollment: &Enrollment,
) -> Option<bool> {
    let jni = &**env;
    let ordinary = jni.FindClass.unwrap()(env, c"java/lang/Exception".as_ptr());
    if ordinary.is_null() {
        return None;
    }
    let save = jni.GetStaticMethodID.unwrap()(
        env,
        class,
        c"save".as_ptr(),
        c"(Lrun/jianyun/coplay/airplay/PairingStore;[B[B)V".as_ptr(),
    );
    if save.is_null() {
        return None;
    }
    let identifier = java_bytes(env, &enrollment.controller_id);
    if identifier.is_null() || jni.ExceptionCheck.unwrap()(env) != JNI_FALSE {
        return None;
    }
    let key = java_bytes(env, &enrollment.controller_key);
    if key.is_null() || jni.ExceptionCheck.unwrap()(env) != JNI_FALSE {
        return None;
    }
    let args = [
        jvalue { l: store },
        jvalue { l: identifier },
        jvalue { l: key },
    ];
    jni.CallStaticVoidMethodA.unwrap()(env, class, save, args.as_ptr());
    let failure = jni.ExceptionOccurred.unwrap()(env);
    if failure.is_null() {
        return Some(true);
    }
    jni.ExceptionClear.unwrap()(env);
    if jni.IsInstanceOf.unwrap()(env, failure, ordinary) != JNI_FALSE {
        Some(false)
    } else {
        jni.Throw.unwrap()(env, failure);
        None
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativePairSetup_create(
    env: *mut JNIEnv,
    _: jclass,
    seed: jbyteArray,
    public: jbyteArray,
    id: jbyteArray,
) -> jlong {
    let Some(private_seed) = read_bytes(env, seed) else {
        return 0;
    };
    let Some(public_key) = read_bytes(env, public) else {
        return 0;
    };
    let Some(identifier) = read_bytes(env, id) else {
        return 0;
    };
    let owner = PairSetup::new(private_seed, public_key, identifier);
    Arc::into_raw(Arc::new(Mutex::new(owner))) as jlong
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativePairSetup_handle(
    env: *mut JNIEnv,
    class: jclass,
    handle: jlong,
    request: jbyteArray,
    store: jobject,
) -> jbyteArray {
    let owner = handle as *const Mutex<PairSetup>;
    if owner.is_null() {
        return null_mut();
    }
    // The synchronized facade owns one strong reference on entry. Acquire a
    // second one for this call before the store can reenter close().
    Arc::increment_strong_count(owner);
    let active = Arc::from_raw(owner);
    let Some(body) = read_bytes(env, request) else {
        return null_mut();
    };
    let step = active
        .lock()
        .unwrap()
        .handle(&super::secure_random::fill, &body);
    let reply = match step {
        Step::Reply(reply) => reply,
        Step::Save(enrollment) => match persist(env, class, store, &enrollment) {
            Some(true) => active.lock().unwrap().saved(enrollment),
            Some(false) => enrollment.save_failed(),
            None => return null_mut(),
        },
    };
    java_bytes(env, &reply)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativePairSetup_complete(
    _: *mut JNIEnv,
    _: jclass,
    handle: jlong,
) -> jboolean {
    let owner = (handle as *const Mutex<PairSetup>).as_ref();
    owner.is_some_and(|state| state.lock().unwrap().complete()) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativePairSetup_destroy(
    _: *mut JNIEnv,
    _: jclass,
    handle: jlong,
) {
    if handle != 0 {
        drop(Arc::from_raw(handle as *const Mutex<PairSetup>));
    }
}
