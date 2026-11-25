use crate::platform::jvm::Env;
use carplay_core::media::packet::{bytes, release, retain, Packet, PacketHandle};
use jni_sys::{jbyteArray, jclass, jint, jlong, jobject, JNIEnv};

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_packetRetain(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) {
    retain(PacketHandle::from_ptr(handle as *mut Packet));
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_packetRelease(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) {
    release(PacketHandle::from_ptr(handle as *mut Packet));
}

/// Copies `length` bytes from `offset` into the direct buffer `target` at `position`.
/// Returns the bytes copied, or -1 when the target is not direct or a bound does not hold.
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
    if handle == 0 || offset < 0 || length < 0 || position < 0 {
        return -1;
    }
    let source = bytes(PacketHandle::from_ptr(handle as *mut Packet));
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
    std::ptr::copy_nonoverlapping(source.as_ptr().add(offset), address.add(position), length);
    length as jint
}

/// Copies `length` bytes from `offset` into `out` at `out_offset`; false when a bound does not hold.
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
    if handle == 0 || offset < 0 || length < 0 || out_offset < 0 {
        return 0;
    }
    let source = bytes(PacketHandle::from_ptr(handle as *mut Packet));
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
