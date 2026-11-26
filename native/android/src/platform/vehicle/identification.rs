use crate::platform::jvm::Env;
use carplay_core::vehicle::identification::{group20, group21};
use jni_sys::{jbyteArray, jclass, jint, jintArray, JNIEnv};

unsafe fn read_name(env: *mut JNIEnv, value: jbyteArray) -> Option<Vec<u8>> {
    if value.is_null() {
        return None;
    }
    let e = Env(env);
    let mut bytes = vec![0u8; e.array_len(value)];
    e.read_array(value, 0, &mut bytes).then_some(bytes)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeVehicleIdentification_group20(
    env: *mut JNIEnv,
    _class: jclass,
    name_payload: jbyteArray,
    connectors: jintArray,
) -> jbyteArray {
    let Some(name) = (unsafe { read_name(env, name_payload) }) else {
        return std::ptr::null_mut();
    };
    if connectors.is_null() {
        return std::ptr::null_mut();
    }
    let f = unsafe { &**env };
    let count = unsafe { (f.GetArrayLength.unwrap())(env, connectors) } as usize;
    let mut values = vec![0i32; count];
    unsafe {
        (f.GetIntArrayRegion.unwrap())(env, connectors, 0, count as jint, values.as_mut_ptr())
    };
    if Env(env).clear_exception() || values.iter().any(|value| !(0..=255).contains(value)) {
        return std::ptr::null_mut();
    }
    Env(env).byte_array(&group20(&name, &values))
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeVehicleIdentification_group21(
    env: *mut JNIEnv,
    _class: jclass,
    name_payload: jbyteArray,
) -> jbyteArray {
    let Some(name) = (unsafe { read_name(env, name_payload) }) else {
        return std::ptr::null_mut();
    };
    Env(env).byte_array(&group21(&name))
}
