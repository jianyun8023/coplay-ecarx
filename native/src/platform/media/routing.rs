use crate::media::audio::routing::{channel, speaker};
use jni_sys::{jclass, jint, jintArray, jstring, JNIEnv};

unsafe fn selection(env: *mut JNIEnv, values: [i32; 3]) -> jintArray {
    let f = &**env;
    let result = (f.NewIntArray.unwrap())(env, 3);
    if !result.is_null() {
        (f.SetIntArrayRegion.unwrap())(env, result, 0, 3, values.as_ptr());
    }
    result
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeAudioRouting_map(
    env: *mut JNIEnv,
    _: jclass,
    audio_type: jstring,
    payload: jint,
    mode: jint,
    navigation: jint,
) -> jintArray {
    let f = &**env;
    let length = (f.GetStringLength.unwrap())(env, audio_type);
    let mut text = vec![0; length as usize];
    (f.GetStringRegion.unwrap())(env, audio_type, 0, length, text.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return std::ptr::null_mut();
    }
    selection(env, channel(&text, payload, mode == 1, navigation))
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeAudioRouting_speaker(
    env: *mut JNIEnv,
    _: jclass,
    channel: jint,
    content: jint,
    stream: jint,
) -> jintArray {
    selection(env, speaker(channel, content, stream))
}
