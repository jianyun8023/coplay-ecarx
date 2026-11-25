use carplay_core::vehicle::hid::{
    descriptor, index_press_release, index_report, knob_report, touch_report, Contact,
};
use jni_sys::{jboolean, jbooleanArray, jbyteArray, jclass, jdoubleArray, jint, jintArray, JNIEnv};
use std::ptr::null_mut;

unsafe fn bytes(env: *mut JNIEnv, bytes: &[u8]) -> jbyteArray {
    let f = &**env;
    let result = (f.NewByteArray.unwrap())(env, bytes.len() as jint);
    if result.is_null() {
        return null_mut();
    }
    (f.SetByteArrayRegion.unwrap())(
        env,
        result,
        0,
        bytes.len() as jint,
        bytes.as_ptr() as *const i8,
    );
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        null_mut()
    } else {
        result
    }
}

unsafe fn invalid(env: *mut JNIEnv, message: &std::ffi::CStr) -> jbyteArray {
    let class = ((**env).FindClass.unwrap())(env, c"java/lang/IllegalArgumentException".as_ptr());
    if !class.is_null() {
        ((**env).ThrowNew.unwrap())(env, class, message.as_ptr());
    }
    null_mut()
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_hidTouchReport(
    env: *mut JNIEnv,
    _class: jclass,
    ids: jintArray,
    xy: jdoubleArray,
    down: jbooleanArray,
) -> jbyteArray {
    if ids.is_null() || xy.is_null() || down.is_null() {
        return invalid(env, c"HID contact arrays are null");
    }
    let f = &**env;
    let count = (f.GetArrayLength.unwrap())(env, ids) as usize;
    if (f.GetArrayLength.unwrap())(env, xy) as usize != count * 2
        || (f.GetArrayLength.unwrap())(env, down) as usize != count
    {
        return invalid(env, c"HID contact array lengths differ");
    }
    let mut ids_data = vec![0; count];
    (f.GetIntArrayRegion.unwrap())(env, ids, 0, count as jint, ids_data.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return null_mut();
    }
    let mut xy_data = vec![0.0; count * 2];
    (f.GetDoubleArrayRegion.unwrap())(env, xy, 0, (count * 2) as jint, xy_data.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return null_mut();
    }
    let mut down_data = vec![0; count];
    (f.GetBooleanArrayRegion.unwrap())(env, down, 0, count as jint, down_data.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return null_mut();
    }
    let contacts: Vec<_> = ids_data
        .iter()
        .enumerate()
        .map(|(i, &id)| Contact {
            id,
            x: xy_data[i * 2],
            y: xy_data[i * 2 + 1],
            down: down_data[i] != 0,
        })
        .collect();
    bytes(env, &touch_report(&contacts))
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_hidKnobReport(
    env: *mut JNIEnv,
    _class: jclass,
    select: jboolean,
    home: jboolean,
    back: jboolean,
    x: jint,
    y: jint,
    wheel: jint,
) -> jbyteArray {
    bytes(
        env,
        &knob_report(select != 0, home != 0, back != 0, x, y, wheel),
    )
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_hidIndexReport(
    env: *mut JNIEnv,
    _class: jclass,
    index: jint,
) -> jbyteArray {
    bytes(env, &index_report(index))
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_hidIndexPressRelease(
    env: *mut JNIEnv,
    _class: jclass,
    index: jint,
) -> jbyteArray {
    bytes(env, &index_press_release(index))
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_hidDescriptor(
    env: *mut JNIEnv,
    _class: jclass,
    kind: jint,
    x_max: jint,
    y_max: jint,
) -> jbyteArray {
    match descriptor(kind, x_max, y_max) {
        Some(descriptor) => bytes(env, &descriptor),
        None => invalid(env, c"HID descriptor kind must be in 0..3"),
    }
}
