use crate::media::audio::scheduler::{
    buffer_plan, duck_output_may_notify, focus_diagnostics, focus_holds_media, focus_step,
    navigation_route, prompt_focus, sanitize_delay, start_bytes_for, write_disposition,
    AudioBufferProgress,
};
use jni_sys::{jboolean, jclass, jint, jintArray, jlong, jlongArray, jstring, JNIEnv};

#[no_mangle]
pub extern "system" fn Java_run_jianyun_coplay_media_NativeAudioScheduler_duckOutputMayNotify(
    _: *mut JNIEnv,
    _: jclass,
    ducked: jboolean,
    session_closing: jboolean,
    released_current: jboolean,
    owner_present: jboolean,
) -> jboolean {
    duck_output_may_notify(
        ducked != 0,
        session_closing != 0,
        released_current != 0,
        owner_present != 0,
    ) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeAudioScheduler_focusDiagnostics(
    env: *mut JNIEnv,
    _: jclass,
    token: jlongArray,
    event: jint,
    result: jint,
) -> jstring {
    let f = &**env;
    if token.is_null() || (f.GetArrayLength.unwrap())(env, token) != 10 || !(0..=2).contains(&event)
    {
        let class = (f.FindClass.unwrap())(env, c"java/lang/IllegalArgumentException".as_ptr());
        (f.ThrowNew.unwrap())(env, class, c"Invalid focus diagnostic token/event".as_ptr());
        (f.DeleteLocalRef.unwrap())(env, class);
        return std::ptr::null_mut();
    }
    let mut state = [0; 10];
    (f.GetLongArrayRegion.unwrap())(env, token, 0, 10, state.as_mut_ptr());
    let line = focus_diagnostics(&mut state, event, result);
    (f.SetLongArrayRegion.unwrap())(env, token, 0, 10, state.as_ptr());
    line.map_or(std::ptr::null_mut(), |line| {
        crate::platform::jvm::Env(env).string(&line)
    })
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeAudioScheduler_promptFocus(
    env: *mut JNIEnv,
    _: jclass,
    owner: jlongArray,
    event: jint,
    enabled: jboolean,
    held: jboolean,
) -> jint {
    let f = &**env;
    let mut state = [0; 3];
    (f.GetLongArrayRegion.unwrap())(env, owner, 0, 3, state.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return 0;
    }
    let result = prompt_focus(&mut state, event, enabled != 0, held != 0);
    (f.SetLongArrayRegion.unwrap())(env, owner, 0, 3, state.as_ptr());
    result
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeAudioScheduler_create(
    _env: *mut JNIEnv,
    _class: jclass,
    frame_bytes: jint,
) -> jlong {
    Box::into_raw(Box::new(AudioBufferProgress::new(frame_bytes))) as jlong
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeAudioScheduler_destroy(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) {
    if handle != 0 {
        drop(Box::from_raw(handle as *mut AudioBufferProgress));
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeAudioScheduler_reset(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) {
    if handle != 0 {
        (&mut *(handle as *mut AudioBufferProgress)).reset();
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeAudioScheduler_written(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    bytes: jint,
) {
    if handle != 0 {
        (&mut *(handle as *mut AudioBufferProgress)).written(bytes);
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeAudioScheduler_queuedBytes(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    raw_head: jint,
) -> jlong {
    if handle == 0 {
        0
    } else {
        (&mut *(handle as *mut AudioBufferProgress)).queued_bytes(raw_head)
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeAudioScheduler_shouldRebuffer(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    is_media: jboolean,
    playing: jboolean,
    underrun_since_start: jboolean,
    compressed_queue_empty: jboolean,
    raw_head: jint,
    floor_bytes: jlong,
) -> jboolean {
    if handle == 0 {
        return 0;
    }
    (&mut *(handle as *mut AudioBufferProgress)).should_rebuffer(
        is_media != 0,
        playing != 0,
        underrun_since_start != 0,
        compressed_queue_empty != 0,
        raw_head,
        floor_bytes,
    ) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeAudioScheduler_startBytesFor(
    _env: *mut JNIEnv,
    _class: jclass,
    planned_start_bytes: jint,
    actual_capacity_bytes: jint,
    write_chunk_bytes: jint,
) -> jint {
    start_bytes_for(
        planned_start_bytes,
        actual_capacity_bytes,
        write_chunk_bytes,
    )
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeAudioScheduler_configure(
    _: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    planned: jint,
    capacity: jint,
    chunk: jint,
) {
    if handle != 0 {
        (&mut *(handle as *mut AudioBufferProgress)).configure(planned, capacity, chunk);
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeAudioScheduler_outputState(
    _: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    field: jint,
) -> jlong {
    if handle == 0 {
        0
    } else {
        (&*(handle as *const AudioBufferProgress)).output_state(field)
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeAudioScheduler_writeLimit(
    _: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    remaining: jint,
    chunk: jint,
) -> jint {
    if handle == 0 {
        0
    } else {
        (&*(handle as *const AudioBufferProgress)).write_limit(remaining, chunk)
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeAudioScheduler_completedWrite(
    _: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    bytes: jint,
    now: jlong,
) -> jboolean {
    if handle == 0 {
        0
    } else {
        (&mut *(handle as *mut AudioBufferProgress)).completed_write(bytes, now) as jboolean
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeAudioScheduler_playback(
    _: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    playing: jboolean,
) {
    if handle != 0 {
        (&mut *(handle as *mut AudioBufferProgress)).playback(playing != 0);
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeAudioScheduler_retainAfterPause(
    _: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    head: jint,
    now: jlong,
) {
    if handle != 0 {
        (&mut *(handle as *mut AudioBufferProgress)).retain_after_pause(head, now);
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeAudioScheduler_needsRebuffer(
    _: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    media: jboolean,
    underrun: jboolean,
    empty: jboolean,
    head: jint,
) -> jboolean {
    if handle == 0 {
        0
    } else {
        (&mut *(handle as *mut AudioBufferProgress)).needs_rebuffer(
            media != 0,
            underrun != 0,
            empty != 0,
            head,
        ) as jboolean
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeAudioScheduler_waitingForTail(
    _: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    empty: jboolean,
) -> jboolean {
    if handle == 0 {
        0
    } else {
        (&*(handle as *const AudioBufferProgress)).waiting_for_tail(empty != 0) as jboolean
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeAudioScheduler_tailReady(
    _: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    now: jlong,
    wait: jlong,
) -> jboolean {
    if handle == 0 {
        0
    } else {
        (&*(handle as *const AudioBufferProgress)).tail_ready(now, wait) as jboolean
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeAudioScheduler_writeDisposition(
    _: *mut JNIEnv,
    _: jclass,
    count: jint,
    native: jboolean,
) -> jint {
    write_disposition(count, native != 0)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeAudioScheduler_sanitizeDelay(
    _: *mut JNIEnv,
    _: jclass,
    millis: jint,
    mode: jint,
) -> jint {
    sanitize_delay(millis, mode)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeAudioScheduler_bufferPlan(
    env: *mut JNIEnv,
    _: jclass,
    media: jboolean,
    rate: jint,
    channels: jint,
    minimum: jint,
    millis: jint,
) -> jintArray {
    let f = &**env;
    let result = (f.NewIntArray.unwrap())(env, 2);
    if !result.is_null() {
        let plan = buffer_plan(media != 0, rate, channels, minimum, millis);
        let values = [plan.capacity_bytes, plan.start_bytes];
        (f.SetIntArrayRegion.unwrap())(env, result, 0, 2, values.as_ptr());
    }
    result
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeAudioScheduler_navigationRoute(
    _: *mut JNIEnv,
    _: jclass,
    follows: jboolean,
    configured: jint,
    ducking: jboolean,
) -> jint {
    navigation_route(follows != 0, configured, ducking != 0)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeAudioScheduler_focusStep(
    env: *mut JNIEnv,
    _: jclass,
    state: jlongArray,
    event: jint,
    channel: jint,
    enabled: jboolean,
    mute_transient: jboolean,
) -> jintArray {
    let f = &**env;
    let mut token = [0; 6];
    (f.GetLongArrayRegion.unwrap())(env, state, 0, 6, token.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return std::ptr::null_mut();
    }
    let decision = focus_step(
        &mut token,
        event,
        channel,
        enabled != 0,
        mute_transient != 0,
    );
    (f.SetLongArrayRegion.unwrap())(env, state, 0, 6, token.as_ptr());
    let result = (f.NewIntArray.unwrap())(env, 7);
    if !result.is_null() {
        (f.SetIntArrayRegion.unwrap())(env, result, 0, 7, decision.as_ptr());
    }
    result
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeAudioScheduler_mediaFocusHeld(
    env: *mut JNIEnv,
    _: jclass,
    state: jlongArray,
) -> jboolean {
    let f = &**env;
    let mut token = [0; 6];
    (f.GetLongArrayRegion.unwrap())(env, state, 0, 6, token.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return 0;
    }
    focus_holds_media(&token) as jboolean
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn jni_buffer_plan_keeps_capacity_then_start_and_signed_wrapping() {
        unsafe extern "system" fn new_array(_: *mut JNIEnv, length: jint) -> jintArray {
            Box::into_raw(Box::new(vec![0i32; length as usize])).cast()
        }
        unsafe extern "system" fn write_array(
            _: *mut JNIEnv,
            array: jintArray,
            offset: jint,
            length: jint,
            input: *const jint,
        ) {
            let values = &mut *array.cast::<Vec<i32>>();
            values[offset as usize..(offset + length) as usize]
                .copy_from_slice(std::slice::from_raw_parts(input, length as usize));
        }
        unsafe {
            let mut functions: jni_sys::JNINativeInterface_ = std::mem::zeroed();
            functions.NewIntArray = Some(new_array);
            functions.SetIntArrayRegion = Some(write_array);
            let mut env = &functions as JNIEnv;
            for (media, minimum, expected) in [
                (1, 1024, [57600, 19200]),
                (0, 1024, [16384, 4096]),
                (0, 536_870_912, [16384, 536_870_912]),
            ] {
                let result = Java_run_jianyun_coplay_media_NativeAudioScheduler_bufferPlan(
                    &mut env,
                    std::ptr::null_mut(),
                    media,
                    48000,
                    2,
                    minimum,
                    100,
                );
                assert_eq!(*Box::from_raw(result.cast::<Vec<i32>>()), expected);
            }
        }
    }
}
