use crate::platform::jvm::Env;
use carplay_core::media::packet::{bytes, release, retain, PacketHandle};
use jni_sys::{jbyteArray, jclass, jint, jlong, jobject, JNIEnv};
use std::ptr::NonNull;

pub(super) unsafe fn from_jni(handle: jlong) -> PacketHandle {
    unsafe { PacketHandle::from_non_null(NonNull::new(handle as *mut _)) }
}

pub(super) fn into_jni(handle: PacketHandle) -> jlong {
    handle
        .non_null()
        .map_or(0, |pointer| pointer.as_ptr() as jlong)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_packetRetain(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) {
    unsafe { retain(from_jni(handle)) };
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_packetRelease(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) {
    unsafe { release(from_jni(handle)) };
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_packetCopyInto(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    offset: jint,
    length: jint,
    target: jobject,
    position: jint,
) -> jint {
    if handle == 0 || offset < 0 || length < 0 || target.is_null() || position < 0 {
        return -1;
    }
    let handle = unsafe { from_jni(handle) };
    let source = unsafe { bytes(&handle) };
    let (offset, length, position) = (offset as usize, length as usize, position as usize);
    if offset > source.len() || length > source.len() - offset {
        return -1;
    }
    let Some((address, capacity)) = Env(env).direct_buffer(target) else {
        return -1;
    };
    if position > capacity || length > capacity - position {
        return -1;
    }
    unsafe {
        std::ptr::copy_nonoverlapping(source.as_ptr().add(offset), address.add(position), length);
    }
    length as jint
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_packetRead(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    offset: jint,
    length: jint,
    out: jbyteArray,
    out_offset: jint,
) -> jni_sys::jboolean {
    if handle == 0 || offset < 0 || length < 0 || out.is_null() || out_offset < 0 {
        return 0;
    }
    let handle = unsafe { from_jni(handle) };
    let source = unsafe { bytes(&handle) };
    let (offset, length) = (offset as usize, length as usize);
    if offset > source.len() || length > source.len() - offset {
        return 0;
    }
    let e = Env(env);
    if (out_offset as usize) + length > e.array_len(out) {
        return 0;
    }
    e.write_array(out, out_offset as usize, &source[offset..offset + length]) as jni_sys::jboolean
}
