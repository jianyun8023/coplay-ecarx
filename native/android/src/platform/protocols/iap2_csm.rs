use super::iap2_body::{byte_array, read_bytes, throw};
use carplay_core::protocols::iap2_csm::{encode, split, Framer};
use jni_sys::{jboolean, jbyteArray, jclass, jint, jlong, jobjectArray, jvalue, JNIEnv};
use std::ptr::null_mut;

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_iap2_wire_NativeIap2Csm_create(
    _: *mut JNIEnv,
    _: jclass,
) -> jlong {
    Box::into_raw(Box::new(Framer::default())) as jlong
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_iap2_wire_NativeIap2Csm_destroy(
    _: *mut JNIEnv,
    _: jclass,
    handle: jlong,
) {
    if handle != 0 {
        drop(Box::from_raw(handle as *mut Framer));
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_iap2_wire_NativeIap2Csm_offer(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    chunk: jbyteArray,
) -> jobjectArray {
    if handle == 0 {
        return null_mut();
    }
    let Some(bytes) = read_bytes(env, chunk) else {
        return null_mut();
    };
    let frames = (&mut *(handle as *mut Framer)).offer(&bytes);
    let f = &**env;
    if (f.PushLocalFrame.unwrap())(env, 16) < 0 {
        return null_mut();
    }
    let result = (|| {
        let class = (f.FindClass.unwrap())(env, c"run/jianyun/coplay/iap2/wire/Iap2Frame".as_ptr());
        if class.is_null() {
            return None;
        }
        let init = jni_member!(
            method,
            "run/jianyun/coplay/iap2/wire/Iap2Frame",
            c"<init>",
            c"(I[B)V",
            f.GetMethodID.unwrap(),
            env,
            class
        );
        if init.is_null() {
            return None;
        }
        let array = (f.NewObjectArray.unwrap())(env, frames.len() as jint, class, null_mut());
        if array.is_null() {
            return None;
        }
        for (index, (id, payload)) in frames.iter().enumerate() {
            let bytes = byte_array(env, payload);
            if bytes.is_null() {
                return None;
            }
            let args = [jvalue { i: *id as jint }, jvalue { l: bytes }];
            let frame = (f.NewObjectA.unwrap())(env, class, init, args.as_ptr());
            (f.DeleteLocalRef.unwrap())(env, bytes);
            if (f.ExceptionCheck.unwrap())(env) != 0 || frame.is_null() {
                return None;
            }
            (f.SetObjectArrayElement.unwrap())(env, array, index as jint, frame);
            (f.DeleteLocalRef.unwrap())(env, frame);
            if (f.ExceptionCheck.unwrap())(env) != 0 {
                return None;
            }
        }
        Some(array)
    })();
    (f.PopLocalFrame.unwrap())(env, result.unwrap_or(null_mut()))
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_iap2_wire_NativeIap2Csm_encode(
    env: *mut JNIEnv,
    _: jclass,
    parameter: jboolean,
    id: jint,
    payload: jbyteArray,
) -> jbyteArray {
    let Some(bytes) = read_bytes(env, payload) else {
        return null_mut();
    };
    match encode(parameter != 0, id, &bytes) {
        Ok(out) => byte_array(env, &out),
        Err(message) => {
            throw(env, "java/lang/IllegalArgumentException", &message);
            null_mut()
        }
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_iap2_wire_NativeIap2Csm_split(
    env: *mut JNIEnv,
    _: jclass,
    frame: jbyteArray,
    chunk_size: jint,
) -> jobjectArray {
    let Some(bytes) = read_bytes(env, frame) else {
        return null_mut();
    };
    let chunks = match split(&bytes, chunk_size) {
        Ok(chunks) => chunks,
        Err(message) => {
            throw(env, "java/lang/IllegalArgumentException", message);
            return null_mut();
        }
    };
    let f = &**env;
    let class = (f.FindClass.unwrap())(env, c"[B".as_ptr());
    if class.is_null() {
        return null_mut();
    }
    let array = (f.NewObjectArray.unwrap())(env, chunks.len() as jint, class, null_mut());
    (f.DeleteLocalRef.unwrap())(env, class);
    if array.is_null() {
        return null_mut();
    }
    for (index, chunk) in chunks.iter().enumerate() {
        let item = byte_array(env, chunk);
        if item.is_null() {
            return null_mut();
        }
        (f.SetObjectArrayElement.unwrap())(env, array, index as jint, item);
        (f.DeleteLocalRef.unwrap())(env, item);
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            return null_mut();
        }
    }
    array
}
