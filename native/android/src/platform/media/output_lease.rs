fn output_kind(code: i32) -> Option<OutputKind> {
    match code {
        0 => Some(OutputKind::Audio),
        1 => Some(OutputKind::Microphone),
        2 => Some(OutputKind::Screen),
        _ => None,
    }
}

use carplay_core::media::output_lease::{acquire, release, OutputKind};
use jni_sys::{jboolean, jclass, jint, jlong, jstring, JNIEnv};

unsafe fn read_utf16(env: *mut JNIEnv, string: jstring) -> Option<String> {
    if string.is_null() {
        return Some(String::new());
    }
    let f = &**env;
    let length = (f.GetStringLength.unwrap())(env, string);
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return None;
    }
    let mut units = vec![0u16; length.max(0) as usize];
    if length > 0 {
        (f.GetStringRegion.unwrap())(env, string, 0, length, units.as_mut_ptr());
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            return None;
        }
    }
    Some(String::from_utf16_lossy(&units))
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_outputLeaseAcquire(
    env: *mut JNIEnv,
    _class: jclass,
    epoch: jlong,
    holder: jlong,
    kind: jint,
    stream_type: jint,
    audio_type: jstring,
) {
    let Some(kind) = output_kind(kind) else {
        return;
    };
    let Some(audio_type) = read_utf16(env, audio_type) else {
        return;
    };
    acquire(epoch, holder, kind, stream_type, audio_type);
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_outputLeaseRelease(
    env: *mut JNIEnv,
    _class: jclass,
    epoch: jlong,
    holder: jlong,
    kind: jint,
    stream_type: jint,
    audio_type: jstring,
) -> jboolean {
    let Some(kind) = output_kind(kind) else {
        return 0;
    };
    let Some(audio_type) = read_utf16(env, audio_type) else {
        return 0;
    };
    release(epoch, holder, kind, stream_type, audio_type) as jboolean
}
