use carplay_core::media::audio::scheduler::{self, *};

fn focus_channel(raw: i32) -> FocusChannel {
    match raw {
        0 => FocusChannel::None,
        1 => FocusChannel::Media,
        2 => FocusChannel::Phone,
        3 => FocusChannel::Assistant,
        other => FocusChannel::Other(other),
    }
}

fn channel_code(channel: FocusChannel) -> i32 {
    match channel {
        FocusChannel::None => 0,
        FocusChannel::Media => 1,
        FocusChannel::Phone => 2,
        FocusChannel::Assistant => 3,
        FocusChannel::Other(other) => other,
    }
}

fn gain_code(gain: MediaGain) -> i32 {
    match gain {
        MediaGain::Full => 0,
        MediaGain::Duck => 1,
        MediaGain::Mute => 2,
        MediaGain::Suspended => 3,
    }
}

fn focus_snapshot(token: &[i64; 6]) -> FocusSnapshot {
    FocusSnapshot {
        media: token[0] as i32,
        phone: token[1] as i32,
        assistant: token[2] as i32,
        held_channel: focus_channel(token[3] as i32),
        granted: token[4] != 0,
        media_gain: match token[5] {
            1 => MediaGain::Duck,
            2 => MediaGain::Mute,
            3 => MediaGain::Suspended,
            _ => MediaGain::Full,
        },
    }
}

fn focus_event(code: i32) -> Option<FocusEvent> {
    Some(match code {
        1 => FocusEvent::Acquire,
        2 => FocusEvent::Release,
        3 => FocusEvent::DuckingLoss,
        4 => FocusEvent::TransientLoss,
        5 => FocusEvent::Gain,
        6 => FocusEvent::RequestGranted,
        7 => FocusEvent::RequestDenied,
        8 => FocusEvent::Close,
        9 => FocusEvent::PermanentLoss,
        10 => FocusEvent::MediaPlaybackResumed,
        11 => FocusEvent::MediaOutputStatus,
        12 => FocusEvent::SessionReset,
        13 => FocusEvent::SuspendMedia,
        _ => return None,
    })
}

fn focus_step(
    token: &mut [i64; 6],
    event: i32,
    channel: i32,
    enabled: bool,
    mute_transient: bool,
) -> [i32; 7] {
    let mut state = focus_snapshot(token);
    let decision = focus_event(event).map_or_else(FocusDecision::default, |event| {
        scheduler::focus_step(
            &mut state,
            event,
            focus_channel(channel),
            enabled,
            mute_transient,
        )
    });
    *token = [
        state.media as i64,
        state.phone as i64,
        state.assistant as i64,
        channel_code(state.held_channel) as i64,
        state.granted as i64,
        gain_code(state.media_gain) as i64,
    ];
    [
        decision.abandon as i32,
        decision.new_request as i32,
        channel_code(decision.channel),
        match decision.gain_intent {
            FocusIntent::None => 0,
            FocusIntent::Gain => 1,
            FocusIntent::Transient => 2,
            FocusIntent::MayDuck => 3,
        },
        gain_code(decision.media_gain),
        gain_code(decision.other_gain),
        match decision.scope {
            FocusScope::Nothing => 0,
            FocusScope::NewOutput => 1,
            FocusScope::AllOutputs => 2,
            FocusScope::SuspendMedia => 3,
        },
    ]
}

fn focus_holds_media(token: &[i64; 6]) -> bool {
    focus_snapshot(token).holds_media()
}

fn prompt_focus(token: &mut [i64; 3], event: i32, enabled: bool, held: bool) -> i32 {
    let event = match event {
        0 => PromptEvent::Duck,
        1 => PromptEvent::Unduck,
        2 => PromptEvent::Audible,
        3 => PromptEvent::Silent,
        4 => PromptEvent::Close,
        5 => PromptEvent::DuckTimeout,
        6 => PromptEvent::AudioTimeout,
        7 => PromptEvent::MixedAudioTimeout,
        _ => return 0,
    };
    let mut state = PromptSnapshot {
        ducked: token[0] != 0,
        audible: token[1] as i32,
        closed: token[2] != 0,
    };
    let effect = scheduler::prompt_focus(&mut state, event, enabled, held);
    *token = [
        state.ducked as i64,
        state.audible as i64,
        state.closed as i64,
    ];
    match effect {
        PromptEffect::None => 0,
        PromptEffect::Acquire | PromptEffect::Close => 1,
        PromptEffect::Delay { millis } => millis,
    }
}

fn focus_diagnostics(token: &mut [i64; 10], event: i32, result: i32) -> Option<String> {
    let mut state = FocusDiagnostics {
        requests: FocusOutcomes {
            calls: token[0],
            accepted: token[1],
            rejected: token[2],
            errors: token[3],
            other: token[4],
        },
        abandons: FocusOutcomes {
            calls: token[5],
            accepted: token[6],
            rejected: token[7],
            errors: token[8],
            other: token[9],
        },
    };
    let result = match result {
        1 => FocusOutcome::Accepted,
        0 => FocusOutcome::Rejected,
        i32::MIN => FocusOutcome::Error,
        _ => FocusOutcome::Other,
    };
    let event = match event {
        0 => DiagnosticEvent::Snapshot,
        1 => DiagnosticEvent::Request(result),
        _ => DiagnosticEvent::Abandon(result),
    };
    let line = scheduler::focus_diagnostics(&mut state, event);
    let r = state.requests;
    let a = state.abandons;
    *token = [
        r.calls, r.accepted, r.rejected, r.errors, r.other, a.calls, a.accepted, a.rejected,
        a.errors, a.other,
    ];
    line
}

fn write_disposition(count: i32, native: bool) -> i32 {
    match scheduler::write_disposition(count, native) {
        WriteDisposition::Written => 0,
        WriteDisposition::StopError => 1,
        WriteDisposition::Retry => 2,
        WriteDisposition::StopEmpty => 3,
        WriteDisposition::Fail => 4,
    }
}

fn sanitize_delay(millis: i32, mode: i32) -> i32 {
    scheduler::sanitize_delay(millis, mode == 1)
}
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
        {
            let state = (&*(handle as *const AudioBufferProgress)).output_snapshot();
            match field {
                0 => state.playing as i64,
                1 => state.prebuffer_bytes as i64,
                2 => state.start_bytes as i64,
                3 => state.last_write_ns,
                _ => 0,
            }
        }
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

#[cfg(test)]
mod policy_contract_tests {
    use super::*;

    #[test]
    fn shared_output_duck_uses_actual_release_and_preserves_ownerless_commands() {
        assert!(duck_output_may_notify(true, false, false, true));
        assert!(!duck_output_may_notify(false, false, false, true));
        assert!(duck_output_may_notify(false, false, true, false));
        assert!(duck_output_may_notify(false, false, false, false));
        assert!(!duck_output_may_notify(false, true, false, true));
        assert!(!duck_output_may_notify(false, true, false, false));
        assert!(duck_output_may_notify(false, true, true, false));
    }

    #[test]
    fn focus_diagnostics_separates_platform_outcomes_and_keeps_snapshots_read_only() {
        let mut state = [0; 10];
        for result in [1, 0, i32::MIN, 2] {
            focus_diagnostics(&mut state, 1, result);
        }
        for result in [1, 0, i32::MIN, -1] {
            focus_diagnostics(&mut state, 2, result);
        }
        assert_eq!(state, [4, 1, 1, 1, 1, 4, 1, 1, 1, 1]);
        let before = state;
        let snapshot = focus_diagnostics(&mut state, 0, 0).unwrap();
        assert!(snapshot.contains(
            "abandonCalls=4 abandonAccepted=1 abandonRejected=1 abandonErrors=1 abandonOther=1"
        ));
        assert_eq!(state, before);
    }

    #[test]
    fn prompt_focus_tracks_duck_and_overlapping_audio_until_silence_or_close() {
        let mut state = [0; 3];
        assert_eq!(prompt_focus(&mut state, 0, false, false), 0);
        assert_eq!(prompt_focus(&mut state, 0, true, false), 1);
        assert_eq!(prompt_focus(&mut state, 5, true, false), 30_000);
        assert_eq!(prompt_focus(&mut state, 2, true, false), 1);
        assert_eq!(prompt_focus(&mut state, 2, true, true), 1);
        assert_eq!(prompt_focus(&mut state, 5, true, true), 60_000);
        assert_eq!(prompt_focus(&mut state, 6, true, true), 60_000);
        assert_eq!(prompt_focus(&mut state, 7, true, true), 30_000);
        assert_eq!(prompt_focus(&mut state, 1, true, true), 0);
        assert_eq!(prompt_focus(&mut state, 3, true, true), 0);
        assert_eq!(prompt_focus(&mut state, 3, true, true), 400);
        assert_eq!(prompt_focus(&mut state, 1, true, true), 1_000);
        assert_eq!(prompt_focus(&mut state, 1, true, false), 0);
        assert_eq!(prompt_focus(&mut state, 4, true, true), 1);
        assert_eq!(prompt_focus(&mut state, 4, true, true), 0);
        assert_eq!(prompt_focus(&mut state, 2, true, false), 0);
        assert_eq!(prompt_focus(&mut state, 0, true, false), 0);
    }

    #[test]
    fn queued_bytes_follows_the_unsigned_head_forward_without_flushing() {
        let mut progress = AudioBufferProgress::new(4);
        progress.written(4000);
        assert_eq!(progress.queued_bytes(100), 4000 - 100 * 4);
        assert_eq!(progress.queued_bytes(200), 4000 - 200 * 4);
        assert_eq!(progress.queued_bytes(-4), 0);
    }

    #[test]
    fn rebuffer_needs_media_playing_underrun_empty_queue_and_the_floor() {
        let mut progress = AudioBufferProgress::new(4);
        progress.written(1000);
        assert!(!progress.should_rebuffer(true, false, true, true, 0, 0));
        assert!(!progress.should_rebuffer(false, true, true, true, 0, 0));
        assert!(progress.should_rebuffer(true, true, true, true, 0, 1000));
        assert!(!progress.should_rebuffer(true, true, false, true, 0, 1000));
        assert!(!progress.should_rebuffer(true, true, true, false, 0, 1000));
    }

    #[test]
    fn wrap_and_reset_rebase_the_playing_head() {
        let mut progress = AudioBufferProgress::new(1);
        for _ in 0..3 {
            progress.written(2_000_000_000);
        }
        let near_top = progress.queued_bytes(-256);
        let wrapped = progress.queued_bytes(256);
        assert_eq!(wrapped, near_top - 512);
        progress.reset();
        assert_eq!(progress.queued_bytes(256), 0);
        assert!(!progress.should_rebuffer(true, true, true, true, 256, -1));
    }

    #[test]
    fn start_level_is_kept_below_the_granted_capacity() {
        assert_eq!(start_bytes_for(8192, 0, 2048), 8192);
        assert_eq!(start_bytes_for(8192, 4096, 2048), 2048);
        assert_eq!(start_bytes_for(4096, 6144, 2048), 4096);
        assert_eq!(start_bytes_for(1024, 2048, 2048), 2048);
    }

    #[test]
    fn capacity_calibration_keeps_signed_int_wrapping() {
        assert_eq!(start_bytes_for(i32::MAX, 1, i32::MIN), -2_147_483_647);
        assert_eq!(
            buffer_plan(false, 48000, 2, 536_870_912, 100),
            BufferPlan {
                capacity_bytes: 16384,
                start_bytes: 536_870_912,
            }
        );
    }

    #[test]
    fn prebuffer_and_tail_keep_int_and_long_wrapping() {
        let mut owner = AudioBufferProgress::new(4);
        owner.configure(i32::MAX, 0, 2048);
        assert!(owner.completed_write(i32::MAX, i64::MAX - 2));
        assert!(!owner.tail_ready(i64::MIN + 2, 6));
        assert!(owner.tail_ready(i64::MIN + 2, 5));
        assert!(!owner.completed_write(1, i64::MIN + 2));
        assert_eq!(
            owner.output_snapshot().prebuffer_bytes as i64,
            i32::MIN as i64
        );
        assert!(!owner.waiting_for_tail(true));
    }

    #[test]
    fn prompt_overlap_count_keeps_signed_int_wrapping() {
        let mut state = [0, i32::MAX as i64, 0];
        assert_eq!(prompt_focus(&mut state, 2, true, true), 1);
        assert_eq!(state[1], 0);
        state[1] = i32::MIN as i64;
        assert_eq!(prompt_focus(&mut state, 3, true, true), 0);
        assert_eq!(state[1], i32::MAX as i64);
    }

    #[test]
    fn output_schedule_commits_platform_actions_and_keeps_paused_pcm_for_tail_playback() {
        let mut owner = AudioBufferProgress::new(4);
        owner.configure(8192, 4096, 2048);
        assert_eq!(owner.write_limit(9000, 2048), 2048);
        assert!(!owner.completed_write(1024, 10));
        assert!(owner.completed_write(1024, 20));
        assert_eq!(owner.output_snapshot().playing as i64, 0);
        owner.playback(true);
        assert_eq!(owner.write_limit(9000, 2048), 9000);
        assert!(!owner.waiting_for_tail(true));
        owner.playback(false);
        owner.retain_after_pause(100, 30);
        assert_eq!(owner.output_snapshot().prebuffer_bytes as i64, 1648);
        assert!(owner.waiting_for_tail(true));
        assert!(!owner.tail_ready(500_000_029, 500_000_000));
        assert!(owner.tail_ready(500_000_030, 500_000_000));
        owner.reset();
        assert!(!owner.waiting_for_tail(true));
        assert_eq!(owner.output_snapshot().start_bytes as i64, 2048);
    }

    #[test]
    fn buffer_calibration_and_write_actions_keep_existing_platform_choices() {
        assert_eq!(
            buffer_plan(true, 48000, 2, 1024, 100),
            BufferPlan {
                capacity_bytes: 57600,
                start_bytes: 19200,
            }
        );
        assert_eq!(
            buffer_plan(false, 48000, 2, 1024, 100),
            BufferPlan {
                capacity_bytes: 16384,
                start_bytes: 4096,
            }
        );
        assert_eq!(sanitize_delay(100, 1), 300);
        assert_eq!(sanitize_delay(100, 2), 100);
        assert_eq!(write_disposition(0, true), 2);
        assert_eq!(write_disposition(-6, true), 4);
        assert_eq!(write_disposition(0, false), 3);
        assert_eq!(navigation_route(false, 10, true), 10);
        assert_eq!(navigation_route(true, 10, true), 0);
        assert_eq!(navigation_route(true, 10, false), 3);
    }

    #[test]
    fn focus_priority_asks_phone_above_assistant_above_media_with_their_gain_intents() {
        let mut state = [0; 6];
        assert_eq!(
            focus_step(&mut state, 1, 1, true, true),
            [0, 1, 1, 1, 0, 0, 0]
        );
        assert_eq!(
            focus_step(&mut state, 6, 1, true, true),
            [0, 0, 0, 0, 0, 0, 2]
        );
        assert_eq!(
            focus_step(&mut state, 1, 2, true, true),
            [1, 1, 2, 2, 0, 0, 0]
        );
        assert_eq!(
            focus_step(&mut state, 6, 2, true, true),
            [0, 0, 0, 0, 0, 0, 2]
        );
        assert_eq!(
            focus_step(&mut state, 1, 3, true, true),
            [0, 0, 0, 0, 0, 0, 1]
        );
        assert_eq!(
            focus_step(&mut state, 2, 3, true, true),
            [0, 0, 0, 0, 0, 0, 0]
        );
        assert_eq!(
            focus_step(&mut state, 2, 2, true, true),
            [1, 1, 1, 1, 0, 0, 0]
        );
        assert_eq!(
            focus_step(&mut state, 6, 1, true, true),
            [0, 0, 0, 0, 0, 0, 2]
        );
        assert_eq!(
            focus_step(&mut state, 1, 3, true, true),
            [1, 1, 3, 3, 0, 0, 0]
        );
        assert_eq!(
            focus_step(&mut state, 6, 3, true, true),
            [0, 0, 0, 0, 0, 0, 2]
        );
        assert_eq!(
            focus_step(&mut state, 2, 3, true, true),
            [1, 1, 1, 1, 0, 0, 0]
        );
        assert_eq!(
            focus_step(&mut state, 6, 1, true, true),
            [0, 0, 0, 0, 0, 0, 2]
        );
        assert_eq!(
            focus_step(&mut state, 1, 1, true, true),
            [0, 0, 0, 0, 0, 0, 1]
        );
    }

    #[test]
    fn focus_gain_targets_duck_only_media_and_mute_everything_when_denied() {
        let mut state = [0; 6];
        focus_step(&mut state, 1, 1, true, true);
        focus_step(&mut state, 6, 1, true, true);
        assert_eq!(
            focus_step(&mut state, 3, 0, true, true),
            [0, 0, 0, 0, 1, 0, 2]
        );
        assert_eq!(
            focus_step(&mut state, 3, 0, true, true),
            [0, 0, 0, 0, 1, 0, 2]
        );
        assert_eq!(
            focus_step(&mut state, 4, 0, true, true),
            [0, 0, 0, 0, 2, 0, 2]
        );
        assert_eq!(
            focus_step(&mut state, 4, 0, true, true),
            [0, 0, 0, 0, 2, 0, 2]
        );
        assert_eq!(
            focus_step(&mut state, 5, 0, true, true),
            [0, 0, 0, 0, 0, 0, 2]
        );
        assert_eq!(
            focus_step(&mut state, 4, 0, true, false),
            [0, 0, 0, 0, 0, 0, 0]
        );
        assert_eq!(
            focus_step(&mut state, 5, 0, true, true),
            [0, 0, 0, 0, 0, 0, 2]
        );
        let mut denied = [0; 6];
        focus_step(&mut denied, 1, 1, true, true);
        assert_eq!(
            focus_step(&mut denied, 7, 1, true, true),
            [0, 0, 0, 0, 2, 2, 2]
        );
        assert_eq!(
            focus_step(&mut denied, 1, 1, true, true),
            [1, 1, 1, 1, 0, 0, 0]
        );
        focus_step(&mut denied, 7, 1, true, true);
        assert_eq!(
            focus_step(&mut denied, 5, 0, true, true),
            [0, 0, 0, 0, 0, 0, 2]
        );
    }

    #[test]
    fn focus_release_and_close_abandon_the_held_request() {
        let mut state = [0; 6];
        assert_eq!(
            focus_step(&mut state, 8, 0, true, true),
            [0, 0, 0, 0, 0, 0, 0]
        );
        focus_step(&mut state, 1, 1, true, true);
        focus_step(&mut state, 6, 1, true, true);
        assert_eq!(
            focus_step(&mut state, 2, 1, true, true),
            [1, 0, 0, 0, 0, 0, 0]
        );
        assert!(!focus_holds_media(&state));
        focus_step(&mut state, 1, 1, true, true);
        focus_step(&mut state, 6, 1, true, true);
        assert_eq!(
            focus_step(&mut state, 8, 0, true, true),
            [1, 0, 0, 0, 0, 0, 0]
        );
        assert!(!focus_holds_media(&state));
    }

    #[test]
    fn focus_records_only_the_reported_grant_facts() {
        let mut state = [0; 6];
        focus_step(&mut state, 1, 1, true, true);
        assert!(!focus_holds_media(&state));
        focus_step(&mut state, 6, 1, true, true);
        assert!(focus_holds_media(&state));
        focus_step(&mut state, 7, 1, true, true);
        assert!(!focus_holds_media(&state));
        focus_step(&mut state, 5, 0, true, true);
        assert!(focus_holds_media(&state));
        let mut phone = [0; 6];
        focus_step(&mut phone, 1, 2, true, true);
        focus_step(&mut phone, 6, 2, true, true);
        assert!(!focus_holds_media(&phone));
    }

    #[test]
    fn permanent_loss_retires_media_focus_until_playback_resumes() {
        let mut state = [0; 6];
        focus_step(&mut state, 1, 1, true, false);
        focus_step(&mut state, 6, 1, true, false);
        let held = state;
        for channel in [0, 2, 3, 4] {
            assert_eq!(focus_step(&mut state, 9, channel, true, false), [0; 7]);
            assert_eq!(state, held);
        }
        assert_eq!(
            focus_step(&mut state, 9, 1, true, false),
            [1, 0, 0, 0, 3, 0, 3]
        );
        assert!(!focus_holds_media(&state));
        assert_eq!(focus_step(&mut state, 11, 0, true, false)[4], 3);
        assert_eq!(
            focus_step(&mut state, 1, 1, true, false),
            [0, 0, 0, 0, 3, 0, 1]
        );
        assert_eq!(
            focus_step(&mut state, 1, 2, true, false),
            [0, 1, 2, 2, 0, 0, 0]
        );
        focus_step(&mut state, 6, 2, true, false);
        assert_eq!(
            focus_step(&mut state, 2, 2, true, false),
            [1, 0, 0, 0, 0, 0, 0]
        );
        assert_eq!(focus_step(&mut state, 11, 0, true, false)[4], 3);
        assert_eq!(focus_step(&mut state, 10, 0, true, false), [0; 7]);
        assert_eq!(focus_step(&mut state, 11, 0, true, false)[4], 0);
        assert_eq!(
            focus_step(&mut state, 1, 1, true, false),
            [0, 1, 1, 1, 0, 0, 0]
        );
    }

    #[test]
    fn session_reset_clears_suspension_without_touching_counts_or_requests() {
        let mut state = [0; 6];
        focus_step(&mut state, 1, 1, true, false);
        focus_step(&mut state, 6, 1, true, false);
        focus_step(&mut state, 1, 2, true, false);
        focus_step(&mut state, 6, 2, true, false);
        assert_eq!(focus_step(&mut state, 9, 2, true, false), [0; 7]);
        assert_eq!(state, [1, 1, 0, 2, 1, 0]);
        assert_eq!(
            focus_step(&mut state, 2, 2, true, false),
            [1, 1, 1, 1, 0, 0, 0]
        );
        focus_step(&mut state, 6, 1, true, false);
        assert_eq!(
            focus_step(&mut state, 9, 1, true, false),
            [1, 0, 0, 0, 3, 0, 3]
        );
        let suspended = state;
        assert_eq!(focus_step(&mut state, 12, 0, true, false), [0; 7]);
        assert_eq!(
            state,
            [
                suspended[0],
                suspended[1],
                suspended[2],
                suspended[3],
                suspended[4],
                0
            ]
        );
        assert_eq!(focus_step(&mut state, 11, 0, true, false)[4], 2);
        assert_eq!(
            focus_step(&mut state, 1, 1, true, false),
            [0, 1, 1, 1, 0, 0, 0]
        );
    }

    #[test]
    fn focus_never_lets_navigation_or_unknown_channels_enter() {
        let mut state = [0; 6];
        assert_eq!(
            focus_step(&mut state, 1, 0, true, true),
            [0, 0, 0, 0, 0, 0, 0]
        );
        assert_eq!(
            focus_step(&mut state, 1, 4, true, true),
            [0, 0, 0, 0, 0, 0, 0]
        );
        assert_eq!(
            focus_step(&mut state, 2, 0, true, true),
            [0, 0, 0, 0, 0, 0, 0]
        );
        assert_eq!(
            focus_step(&mut state, 6, 0, true, true),
            [0, 0, 0, 0, 0, 0, 0]
        );
        assert_eq!(state, [0; 6]);
        assert_eq!(
            focus_step(&mut state, 1, 1, false, true),
            [0, 0, 0, 0, 0, 0, 0]
        );
        assert_eq!(state, [0; 6]);
    }

    #[test]
    fn focus_event_codes_round_trip_and_unknown_codes_are_inert() {
        assert_eq!(focus_event(1), Some(FocusEvent::Acquire));
        assert_eq!(focus_event(2), Some(FocusEvent::Release));
        assert_eq!(focus_event(3), Some(FocusEvent::DuckingLoss));
        assert_eq!(focus_event(4), Some(FocusEvent::TransientLoss));
        assert_eq!(focus_event(5), Some(FocusEvent::Gain));
        assert_eq!(focus_event(6), Some(FocusEvent::RequestGranted));
        assert_eq!(focus_event(7), Some(FocusEvent::RequestDenied));
        assert_eq!(focus_event(8), Some(FocusEvent::Close));
        assert_eq!(focus_event(9), Some(FocusEvent::PermanentLoss));
        assert_eq!(focus_event(10), Some(FocusEvent::MediaPlaybackResumed));
        assert_eq!(focus_event(11), Some(FocusEvent::MediaOutputStatus));
        assert_eq!(focus_event(12), Some(FocusEvent::SessionReset));
        assert_eq!(focus_event(13), Some(FocusEvent::SuspendMedia));
        let mut idle = [0i64; 6];
        assert_eq!(
            focus_step(&mut idle, 13, 0, true, true),
            [0, 0, 0, 0, 3, 0, 3]
        );
        assert_eq!(idle, [0, 0, 0, 0, 0, 3]);
        assert_eq!(
            focus_step(&mut idle, 1, 1, true, true),
            [0, 0, 0, 0, 3, 0, 1]
        );
        assert_eq!(focus_step(&mut idle, 10, 0, true, true), [0; 7]);
        assert_eq!(focus_step(&mut idle, 11, 0, true, true)[4], 2);
        assert_eq!(focus_event(0), None);
        assert_eq!(focus_event(99), None);
        let mut token = [0i64; 6];
        token[0] = 2;
        let before = token;
        assert_eq!(
            focus_step(&mut token, 99, 1, true, true),
            [0, 0, 0, 0, 0, 0, 0]
        );
        assert_eq!(token, before);
    }
}
