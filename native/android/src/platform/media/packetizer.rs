use carplay_core::media::audio::packetizer::{
    advance, frame_millis, opus_clock, plan, PacketCounters,
};
use carplay_core::media::audio::uplink;
use jni_sys::{jboolean, jbyteArray, jclass, jint, jintArray, jlong, jlongArray, JNIEnv};
use ring::aead::{LessSafeKey, UnboundKey, CHACHA20_POLY1305};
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

unsafe fn bytes(env: *mut JNIEnv, value: &[u8]) -> jbyteArray {
    let f = &**env;
    let result = (f.NewByteArray.unwrap())(env, value.len() as jint);
    if !result.is_null() && !value.is_empty() {
        (f.SetByteArrayRegion.unwrap())(env, result, 0, value.len() as jint, value.as_ptr().cast());
    }
    result
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMicrophonePacketizer_counters(
    env: *mut JNIEnv,
    _: jclass,
    sequence: jint,
    timestamp: jint,
    nonce: jlong,
) -> jlongArray {
    let f = &**env;
    let result = (f.NewLongArray.unwrap())(env, 3);
    if !result.is_null() {
        (f.SetLongArrayRegion.unwrap())(
            env,
            result,
            0,
            3,
            [sequence as i64, timestamp as i64, nonce].as_ptr(),
        );
    }
    result
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMicrophonePacketizer_counter(
    env: *mut JNIEnv,
    _: jclass,
    owner: jlongArray,
    field: jint,
    write: jboolean,
    value: jlong,
) -> jlong {
    let f = &**env;
    if !(0..3).contains(&field) {
        let class = (f.FindClass.unwrap())(env, c"java/lang/IllegalArgumentException".as_ptr());
        if !class.is_null() {
            (f.ThrowNew.unwrap())(env, class, c"Invalid microphone counter".as_ptr());
        }
        return 0;
    }
    if write != 0 {
        (f.SetLongArrayRegion.unwrap())(env, owner, field, 1, &value);
        return value;
    }
    let mut result = 0;
    (f.GetLongArrayRegion.unwrap())(env, owner, field, 1, &mut result);
    result
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMicrophonePacketizer_seal(
    env: *mut JNIEnv,
    _: jclass,
    owner: jlongArray,
    key: jbyteArray,
    payload_type: jint,
    body: jbyteArray,
    samples: jint,
) -> jbyteArray {
    let f = &**env;
    let Some(key) = read(env, key) else {
        return null_mut();
    };
    let Ok(key) = UnboundKey::new(&CHACHA20_POLY1305, &key) else {
        let class = (f.FindClass.unwrap())(env, c"java/lang/IllegalArgumentException".as_ptr());
        if !class.is_null() {
            (f.ThrowNew.unwrap())(env, class, c"ChaCha20 requires a 256 bit key".as_ptr());
        }
        return null_mut();
    };
    let Some(body) = read(env, body) else {
        return null_mut();
    };
    let mut state = [0; 3];
    (f.GetLongArrayRegion.unwrap())(env, owner, 0, 3, state.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return null_mut();
    }
    let mut counters = PacketCounters {
        sequence: state[0],
        timestamp: state[1],
        nonce: state[2],
    };
    let mut packet = vec![0; 12];
    packet.extend_from_slice(&body);
    if !uplink::seal(
        &LessSafeKey::new(key),
        (payload_type & 0x7f) as u8,
        counters.sequence as u16,
        counters.timestamp as u32,
        counters.nonce as u64,
        &mut packet,
    ) {
        let class = (f.FindClass.unwrap())(env, c"java/lang/IllegalStateException".as_ptr());
        if !class.is_null() {
            (f.ThrowNew.unwrap())(env, class, c"Could not seal microphone packet".as_ptr());
        }
        return null_mut();
    }
    let result = bytes(env, &packet);
    if !result.is_null() && (f.ExceptionCheck.unwrap())(env) == 0 {
        advance(&mut counters, samples);
        let state = [counters.sequence, counters.timestamp, counters.nonce];
        (f.SetLongArrayRegion.unwrap())(env, owner, 0, 3, state.as_ptr());
    }
    result
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMicrophonePacketizer_wirePcm(
    env: *mut JNIEnv,
    _: jclass,
    pcm: jbyteArray,
) -> jbyteArray {
    let Some(mut pcm) = read(env, pcm) else {
        return null_mut();
    };
    for pair in pcm.chunks_exact_mut(2) {
        pair.swap(0, 1);
    }
    bytes(env, &pcm)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMicrophonePacketizer_plan(
    env: *mut JNIEnv,
    _: jclass,
    opus: jboolean,
    rate: jint,
    channels: jint,
    millis: jint,
    clock: jint,
) -> jintArray {
    let f = &**env;
    let result = (f.NewIntArray.unwrap())(env, 4);
    if !result.is_null() {
        let plan = plan(opus != 0, rate, channels, millis, clock);
        let row = [
            plan.capture_samples,
            plan.rtp_clock_rate,
            plan.rtp_samples,
            plan.pcm_bytes,
        ];
        (f.SetIntArrayRegion.unwrap())(env, result, 0, 4, row.as_ptr());
    }
    result
}

#[no_mangle]
pub extern "system" fn Java_run_jianyun_coplay_airplay_NativeMicrophonePacketizer_opusClockRate(
    _: *mut JNIEnv,
    _: jclass,
    bits: jlong,
) -> jint {
    opus_clock(bits)
}

#[no_mangle]
pub extern "system" fn Java_run_jianyun_coplay_airplay_NativeMicrophonePacketizer_pcmFrameMillis(
    _: *mut JNIEnv,
    _: jclass,
    rate: jint,
    channels: jint,
) -> jint {
    frame_millis(rate, channels)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::Cell;

    thread_local! {
        static FAILURE: Cell<i32> = const { Cell::new(0) };
        static PENDING: Cell<bool> = const { Cell::new(false) };
    }

    #[test]
    fn counters_commit_only_after_successful_jni_packet_publication() {
        unsafe extern "system" fn length(_: *mut JNIEnv, array: jni_sys::jarray) -> jint {
            (&*(array as *const Vec<u8>)).len() as jint
        }
        unsafe extern "system" fn read_bytes(
            _: *mut JNIEnv,
            array: jbyteArray,
            offset: jint,
            length: jint,
            out: *mut i8,
        ) {
            let bytes = &*(array as *const Vec<u8>);
            std::ptr::copy_nonoverlapping(
                bytes.as_ptr().add(offset as usize),
                out.cast(),
                length as usize,
            );
        }
        unsafe extern "system" fn read_state(
            _: *mut JNIEnv,
            array: jlongArray,
            _: jint,
            _: jint,
            out: *mut i64,
        ) {
            if FAILURE.with(|f| f.get()) == 1 {
                PENDING.with(|p| p.set(true));
                return;
            }
            std::ptr::copy_nonoverlapping(array as *const i64, out, 3);
        }
        unsafe extern "system" fn write_state(
            _: *mut JNIEnv,
            array: jlongArray,
            _: jint,
            _: jint,
            input: *const i64,
        ) {
            std::ptr::copy_nonoverlapping(input, array as *mut i64, 3);
        }
        unsafe extern "system" fn new_bytes(_: *mut JNIEnv, length: jint) -> jbyteArray {
            if FAILURE.with(|f| f.get()) == 2 {
                return null_mut();
            }
            Box::into_raw(Box::new(vec![0u8; length as usize])) as jbyteArray
        }
        unsafe extern "system" fn write_bytes(
            _: *mut JNIEnv,
            array: jbyteArray,
            offset: jint,
            length: jint,
            input: *const i8,
        ) {
            if FAILURE.with(|f| f.get()) == 3 {
                PENDING.with(|p| p.set(true));
                return;
            }
            let bytes = &mut *(array as *mut Vec<u8>);
            std::ptr::copy_nonoverlapping(
                input.cast(),
                bytes.as_mut_ptr().add(offset as usize),
                length as usize,
            );
        }
        unsafe extern "system" fn exception(_: *mut JNIEnv) -> jboolean {
            PENDING.with(|p| p.get()) as jboolean
        }
        unsafe extern "system" fn find_class(_: *mut JNIEnv, _: *const std::ffi::c_char) -> jclass {
            std::ptr::dangling_mut()
        }
        unsafe extern "system" fn throw(
            _: *mut JNIEnv,
            _: jclass,
            _: *const std::ffi::c_char,
        ) -> jint {
            PENDING.with(|p| p.set(true));
            0
        }

        unsafe {
            let mut functions: jni_sys::JNINativeInterface_ = std::mem::zeroed();
            functions.GetArrayLength = Some(length);
            functions.GetByteArrayRegion = Some(read_bytes);
            functions.GetLongArrayRegion = Some(read_state);
            functions.SetLongArrayRegion = Some(write_state);
            functions.NewByteArray = Some(new_bytes);
            functions.SetByteArrayRegion = Some(write_bytes);
            functions.ExceptionCheck = Some(exception);
            functions.FindClass = Some(find_class);
            functions.ThrowNew = Some(throw);
            let mut env = &functions as JNIEnv;
            for failure in 0..=4 {
                FAILURE.with(|f| f.set(failure));
                PENDING.with(|p| p.set(false));
                let mut key: Vec<u8> = (0..if failure == 4 { 31 } else { 32 }).collect();
                let mut body = vec![2u8, 1, 4, 3];
                let mut state = [7i64, 960, 3];
                let result = Java_run_jianyun_coplay_airplay_NativeMicrophonePacketizer_seal(
                    &mut env,
                    null_mut(),
                    state.as_mut_ptr() as jlongArray,
                    &mut key as *mut Vec<u8> as jbyteArray,
                    100,
                    &mut body as *mut Vec<u8> as jbyteArray,
                    960,
                );
                assert_eq!(
                    state,
                    if failure == 0 {
                        [8, 1920, 4]
                    } else {
                        [7, 960, 3]
                    }
                );
                assert_eq!(PENDING.with(|p| p.get()), matches!(failure, 1 | 3 | 4));
                assert_eq!(result.is_null(), matches!(failure, 1 | 2 | 4));
                if !result.is_null() {
                    let packet = Box::from_raw(result as *mut Vec<u8>);
                    if failure == 0 {
                        let hex: String = packet.iter().map(|byte| format!("{byte:02x}")).collect();
                        assert_eq!(hex, "80640007000003c00000000055727079e7668ab0538bf19d08f4688b9121d2050300000000000000");
                    }
                }
            }
        }
    }
}
