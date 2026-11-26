use crate::platform::jvm::Env;
use carplay_core::vehicle::hid::Contact;
use carplay_core::vehicle::touch_slots::{assign_report, TouchSlots};
use jni_sys::{jbooleanArray, jbyteArray, jclass, jdoubleArray, jint, jintArray, jlong, JNIEnv};

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeTouchSlots_create(
    _env: *mut JNIEnv,
    _class: jclass,
    slots: jint,
) -> jlong {
    if !(1..=8).contains(&slots) {
        return 0;
    }
    Box::into_raw(Box::new(TouchSlots::new(slots as usize))) as jlong
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeTouchSlots_destroy(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) {
    if handle != 0 {
        drop(unsafe { Box::from_raw(handle as *mut TouchSlots) });
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeTouchSlots_assignReport(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    ids: jintArray,
    xs: jdoubleArray,
    ys: jdoubleArray,
    down: jbooleanArray,
    width: jint,
    height: jint,
) -> jbyteArray {
    if handle == 0 || ids.is_null() || xs.is_null() || ys.is_null() || down.is_null() {
        return std::ptr::null_mut();
    }
    let f = unsafe { &**env };
    let count = unsafe { (f.GetArrayLength.unwrap())(env, ids) } as usize;
    let size_mismatch = unsafe {
        (f.GetArrayLength.unwrap())(env, xs) as usize != count
            || (f.GetArrayLength.unwrap())(env, ys) as usize != count
            || (f.GetArrayLength.unwrap())(env, down) as usize != count
    };
    if size_mismatch {
        return std::ptr::null_mut();
    }
    let mut id_data = vec![0i32; count];
    let mut x_data = vec![0f64; count];
    let mut y_data = vec![0f64; count];
    let mut down_data = vec![0u8; count];
    unsafe {
        (f.GetIntArrayRegion.unwrap())(env, ids, 0, count as jint, id_data.as_mut_ptr());
        (f.GetDoubleArrayRegion.unwrap())(env, xs, 0, count as jint, x_data.as_mut_ptr());
        (f.GetDoubleArrayRegion.unwrap())(env, ys, 0, count as jint, y_data.as_mut_ptr());
        (f.GetBooleanArrayRegion.unwrap())(env, down, 0, count as jint, down_data.as_mut_ptr());
    }
    if Env(env).clear_exception() {
        return std::ptr::null_mut();
    }
    let contacts: Vec<Contact> = (0..count)
        .map(|i| Contact {
            id: id_data[i],
            x: x_data[i],
            y: y_data[i],
            down: down_data[i] != 0,
        })
        .collect();
    let slots = unsafe { &mut *(handle as *mut TouchSlots) };
    let report = assign_report(slots, &contacts, width as f64, height as f64);
    Env(env).byte_array(&report)
}
