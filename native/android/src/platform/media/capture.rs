use super::members::Members;
use super::stats::clock;
use super::uplink::{Destination, Sender};
use crate::platform::jvm::Env;
use carplay_core::media::audio::{
    capture::{stats, Capture as CaptureState},
    echo,
    uplink::{ConfigDecision, UplinkConfigHandoff},
};
use jni_sys::{
    jboolean, jbyteArray, jclass, jint, jlong, jlongArray, jobject, jstring, JNIEnv, JNI_ABORT,
};
use std::ptr::null_mut;

struct Capture {
    sender: Sender,
    core: CaptureState,
    source: jobject,
    members: Members,
}

unsafe fn state<'a>(handle: jlong) -> &'a mut Capture {
    &mut *(handle as *mut Capture)
}

const STATS_SLOTS: usize = 18;

unsafe fn load_stats(env: *mut JNIEnv, owner: jlongArray) -> Option<stats::Stats> {
    let mut values = [0; STATS_SLOTS];
    ((**env).GetLongArrayRegion.unwrap())(env, owner, 0, STATS_SLOTS as i32, values.as_mut_ptr());
    (((**env).ExceptionCheck.unwrap())(env) == 0).then_some(stats::Stats::from_state(
        stats::StatsState {
            window_start_ns: values[0],
            read_start_ns: values[1],
            read_bytes: values[2],
            reads: values[3],
            zero_reads: values[4],
            read_errors: values[5],
            max_read_ns: values[6],
            encoded: values[7],
            encode_empty: values[8],
            sent: values[9],
            send_errors: values[10],
            last_sent_ns: values[11],
            max_send_gap_ns: values[12],
            peak: values[13],
            samples: values[14],
            square_sum: f64::from_bits(values[15] as u64),
            zero_samples: values[16],
            clipped_samples: values[17],
        },
    ))
}

unsafe fn save_stats(env: *mut JNIEnv, owner: jlongArray, stats: &stats::Stats) {
    let values = stats_values(stats.state());
    ((**env).SetLongArrayRegion.unwrap())(env, owner, 0, STATS_SLOTS as i32, values.as_ptr());
}

fn stats_values(state: stats::StatsState) -> [i64; STATS_SLOTS] {
    [
        state.window_start_ns,
        state.read_start_ns,
        state.read_bytes,
        state.reads,
        state.zero_reads,
        state.read_errors,
        state.max_read_ns,
        state.encoded,
        state.encode_empty,
        state.sent,
        state.send_errors,
        state.last_sent_ns,
        state.max_send_gap_ns,
        state.peak,
        state.samples,
        state.square_sum.to_bits() as i64,
        state.zero_samples,
        state.clipped_samples,
    ]
}

fn dbfs_value(value: stats::Dbfs) -> i64 {
    match value {
        stats::Dbfs::NoSamples => i64::MIN,
        stats::Dbfs::Silent => i64::MIN + 1,
        stats::Dbfs::Value(value) => value,
    }
}

unsafe fn longs(env: *mut JNIEnv, values: &[i64]) -> jlongArray {
    let result = ((**env).NewLongArray.unwrap())(env, values.len() as i32);
    if !result.is_null() {
        ((**env).SetLongArrayRegion.unwrap())(env, result, 0, values.len() as i32, values.as_ptr());
    }
    result
}

unsafe fn refresh(env: *mut JNIEnv, capture: &mut Capture, source: jobject) -> bool {
    let f = &**env;
    if capture.core.has_echo_reference()
        && (f.IsSameObject.unwrap())(env, source, capture.source) != 0
    {
        return true;
    }
    let mut next = None;
    let mut identity = null_mut();
    if !source.is_null() {
        let class = (f.GetObjectClass.unwrap())(env, source);
        let retain = jni_member!(
            method,
            "run/jianyun/coplay/media/EchoReference",
            c"retainForNativeCapture",
            c"()J",
            f.GetMethodID.unwrap(),
            env,
            class
        );
        if retain.is_null() {
            (f.DeleteLocalRef.unwrap())(env, class);
            return false;
        }
        let handle = (f.CallLongMethodA.unwrap())(env, source, retain, std::ptr::null());
        (f.DeleteLocalRef.unwrap())(env, class);
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            return false;
        }
        if handle != 0 {
            next = Some(*Box::from_raw(handle as *mut echo::SharedReference));
            identity = (f.NewGlobalRef.unwrap())(env, source);
            if identity.is_null() {
                return false;
            }
        }
    }
    Env(env).delete_global(capture.source);
    capture.source = identity;
    capture.core.rebind_echo(next);
    true
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeMicrophone_create(
    env: *mut JNIEnv,
    _: jclass,
    key: jbyteArray,
    payload_type: jint,
    address: jbyteArray,
    scope: jint,
    port: jint,
    bitrate: jint,
    samples_per_packet: jint,
    frame_bytes: jint,
    rate: jint,
    channels: jint,
    seed_nonce: jlong,
) -> jlong {
    let e = Env(env);
    if frame_bytes <= 0
        || frame_bytes % 2 != 0
        || rate <= 0
        || channels <= 0
        || e.array_len(key) != 32
    {
        return 0;
    }
    let mut key_bytes = [0; 32];
    let mut address_bytes = vec![0; e.array_len(address)];
    if !e.read_array(key, 0, &mut key_bytes) || !e.read_array(address, 0, &mut address_bytes) {
        return 0;
    }
    let Some(sender) = Sender::new(
        &key_bytes,
        payload_type,
        Destination {
            address: &address_bytes,
            scope_id: scope,
            port,
        },
        bitrate,
        samples_per_packet,
        seed_nonce as u64,
    ) else {
        return 0;
    };
    Box::into_raw(Box::new(Capture {
        sender,
        core: CaptureState::new(frame_bytes as usize, rate, channels),
        source: null_mut(),
        members: Members::default(),
    })) as jlong
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeMicrophone_enableEcho(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    source: jobject,
) -> jboolean {
    if handle == 0 {
        return 0;
    }
    let capture = state(handle);
    if !refresh(env, capture, source) {
        return 0;
    }
    capture.core.enable_echo() as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeMicrophone_disableEcho(
    _: *mut JNIEnv,
    _: jclass,
    handle: jlong,
) {
    if handle != 0 {
        state(handle).core.disable_echo();
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeMicrophone_feed(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    input: jbyteArray,
    count: jint,
    now: jlong,
    stamped: jboolean,
    timestamp: jlong,
    frame_position: jlong,
    host: jobject,
    stats_owner: jlongArray,
) -> jint {
    let f = &**env;
    if handle == 0 || count <= 0 || count > (f.GetArrayLength.unwrap())(env, input) {
        return -1;
    }
    let Some(mut stats) = load_stats(env, stats_owner) else {
        return -1;
    };
    let capture = state(handle);
    capture
        .core
        .record_read(count / 2, now, stamped != 0, timestamp, frame_position);
    let class = (f.GetObjectClass.unwrap())(env, host);
    let Some((running, source, restore)) = (|| {
        Some((
            capture.members.method(
                env,
                class,
                jni_member!(
                    method,
                    "run/jianyun/coplay/media/MicrophoneUplink",
                    c"captureRunning",
                    c"()Z"
                ),
            )?,
            capture.members.method(
                env,
                class,
                jni_member!(
                    method,
                    "run/jianyun/coplay/media/MicrophoneUplink",
                    c"captureEchoSource",
                    c"()Lrun/jianyun/coplay/media/EchoReference;"
                ),
            )?,
            capture.members.method(
                env,
                class,
                jni_member!(
                    method,
                    "run/jianyun/coplay/media/MicrophoneUplink",
                    c"restorePlatformEchoCancellation",
                    c"()V"
                ),
            )?,
        ))
    })() else {
        return -1;
    };
    let bytes = (f.GetByteArrayElements.unwrap())(env, input, null_mut());
    if bytes.is_null() {
        return -1;
    }
    let input_bytes = std::slice::from_raw_parts(bytes.cast::<u8>(), count as usize);
    let mut offset = 0;
    let mut result = 0;
    while offset < input_bytes.len() {
        if (f.CallBooleanMethodA.unwrap())(env, host, running, std::ptr::null()) == 0
            || (f.ExceptionCheck.unwrap())(env) != 0
        {
            break;
        }
        offset += capture.core.fill(&input_bytes[offset..]);
        if !capture.core.frame_ready() {
            continue;
        }
        if capture.core.echo_enabled() {
            let current = (f.CallObjectMethodA.unwrap())(env, host, source, std::ptr::null());
            if (f.ExceptionCheck.unwrap())(env) != 0 {
                break;
            }
            let refreshed = refresh(env, capture, current);
            Env(env).delete_local(current);
            if !refreshed {
                break;
            }
            if !capture.core.process_frame_echo(offset as i32 / 2) {
                capture.core.disable_echo();
                (f.CallVoidMethodA.unwrap())(env, host, restore, std::ptr::null());
                if (f.ExceptionCheck.unwrap())(env) != 0 {
                    break;
                }
            }
        }
        stats.level(capture.core.frame());
        let sent = capture.sender.send(capture.core.frame());
        if sent >= 0 {
            stats.event(
                stats::StatsEvent::Encoded {
                    packets: sent as i64,
                    empty: (sent == 0) as i64,
                },
                0,
            );
            for _ in 0..sent {
                let now = clock(libc::CLOCK_MONOTONIC);
                stats.event(stats::StatsEvent::Sent, now);
            }
        } else if sent == -1 {
            stats.event(
                stats::StatsEvent::Encoded {
                    packets: 0,
                    empty: 1,
                },
                0,
            );
        } else {
            stats.event(
                stats::StatsEvent::Encoded {
                    packets: 1,
                    empty: 0,
                },
                0,
            );
            stats.event(stats::StatsEvent::SendFailed, 0);
            result = sent;
        }
        capture.core.clear_frame();
        if result < 0 {
            break;
        }
    }
    (f.ReleaseByteArrayElements.unwrap())(env, input, bytes, JNI_ABORT);
    let failure = (f.ExceptionOccurred.unwrap())(env);
    if !failure.is_null() {
        (f.ExceptionClear.unwrap())(env);
    }
    save_stats(env, stats_owner, &stats);
    if !failure.is_null() {
        (f.Throw.unwrap())(env, failure);
        (f.DeleteLocalRef.unwrap())(env, failure);
    }
    (f.DeleteLocalRef.unwrap())(env, class);
    result
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeMicrophone_close(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
) {
    if handle != 0 {
        let mut capture = Box::from_raw(handle as *mut Capture);
        capture.members.clear(env);
        Env(env).delete_global(capture.source);
        drop(capture);
    }
}

unsafe fn read_utf16(env: *mut JNIEnv, s: jstring) -> Option<String> {
    if s.is_null() {
        return Some(String::new());
    }
    let f = &**env;
    let length = (f.GetStringLength.unwrap())(env, s);
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return None;
    }
    let mut units = vec![0u16; length.max(0) as usize];
    if length > 0 {
        (f.GetStringRegion.unwrap())(env, s, 0, length, units.as_mut_ptr());
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            return None;
        }
    }
    Some(String::from_utf16_lossy(&units))
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeMicrophone_uplinkConfigCreate(
    _env: *mut JNIEnv,
    _: jclass,
) -> jlong {
    Box::into_raw(Box::new(UplinkConfigHandoff::new())) as jlong
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeMicrophone_uplinkConfigDecide(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    fingerprint: jstring,
    key_fingerprint: jstring,
) -> jint {
    if handle == 0 {
        return 1;
    }
    let (Some(fp), Some(kfp)) = (
        read_utf16(env, fingerprint),
        read_utf16(env, key_fingerprint),
    ) else {
        return 1;
    };
    let handoff = &*(handle as *const UplinkConfigHandoff);
    match handoff.decide(&fp, &kfp) {
        ConfigDecision::Reuse => 0,
        ConfigDecision::ReplaceFreshNonce => 1,
        ConfigDecision::ReplaceKeepNonce => 2,
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeMicrophone_uplinkConfigCommit(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    fingerprint: jstring,
    key_fingerprint: jstring,
) {
    if handle == 0 {
        return;
    }
    let (Some(fp), Some(kfp)) = (
        read_utf16(env, fingerprint),
        read_utf16(env, key_fingerprint),
    ) else {
        return;
    };
    let handoff = &mut *(handle as *mut UplinkConfigHandoff);
    handoff.commit(fp, kfp);
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeMicrophone_uplinkNonce(
    _env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
) -> jlong {
    if handle == 0 {
        return 0;
    }
    (*(handle as *const Capture)).sender.nonce() as jlong
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeMicrophone_uplinkConfigDestroy(
    _env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
) {
    if handle != 0 {
        drop(Box::from_raw(handle as *mut UplinkConfigHandoff));
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeCaptureStats_create(
    env: *mut JNIEnv,
    _: jclass,
    now: jlong,
) -> jlongArray {
    longs(env, &stats_values(stats::Stats::new(now).state()))
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeCaptureStats_event(
    env: *mut JNIEnv,
    _: jclass,
    owner: jlongArray,
    event: jint,
    value: jlong,
    extra: jlong,
    now: jlong,
) {
    if let Some(mut stats) = load_stats(env, owner) {
        let event = match event {
            0 => stats::StatsEvent::ReadStarted,
            1 => stats::StatsEvent::ReadCompleted { bytes: value },
            2 => stats::StatsEvent::Encoded {
                packets: value,
                empty: extra,
            },
            3 => stats::StatsEvent::Sent,
            4 => stats::StatsEvent::SendFailed,
            5 => stats::StatsEvent::ResetWindow,
            _ => {
                save_stats(env, owner, &stats);
                return;
            }
        };
        stats.event(event, now);
        save_stats(env, owner, &stats);
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeCaptureStats_level(
    env: *mut JNIEnv,
    _: jclass,
    owner: jlongArray,
    pcm: jbyteArray,
) {
    let Some(mut stats) = load_stats(env, owner) else {
        return;
    };
    let f = &**env;
    let length = (f.GetArrayLength.unwrap())(env, pcm) as usize;
    let bytes = (f.GetByteArrayElements.unwrap())(env, pcm, null_mut());
    if bytes.is_null() {
        return;
    }
    stats.level(std::slice::from_raw_parts(bytes.cast::<u8>(), length));
    (f.ReleaseByteArrayElements.unwrap())(env, pcm, bytes, JNI_ABORT);
    save_stats(env, owner, &stats);
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeCaptureStats_snapshot(
    env: *mut JNIEnv,
    _: jclass,
    owner: jlongArray,
    now: jlong,
    ended: jboolean,
) -> jlongArray {
    let Some(mut stats) = load_stats(env, owner) else {
        return null_mut();
    };
    let Some(snapshot) = stats.snapshot(now, ended != 0) else {
        return null_mut();
    };
    let result = longs(
        env,
        &[
            snapshot.read_bytes,
            snapshot.reads,
            snapshot.zero_reads,
            snapshot.read_errors,
            snapshot.max_read_ms,
            snapshot.encoded,
            snapshot.encode_empty,
            snapshot.sent,
            snapshot.send_errors,
            snapshot.max_send_gap_ms,
            snapshot.peak,
            dbfs_value(snapshot.peak_dbfs),
            dbfs_value(snapshot.rms_dbfs),
            snapshot.zero_sample_percent.unwrap_or(-1),
            snapshot.clipped_samples,
        ],
    );
    if !result.is_null() {
        save_stats(env, owner, &stats);
    }
    result
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeCaptureStats_peakDbfs(
    _: *mut JNIEnv,
    _: jclass,
    peak: jint,
) -> jlong {
    dbfs_value(stats::peak_dbfs(peak as i64))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::{Arc, Mutex};

    struct Source {
        reference: Option<echo::SharedReference>,
        retains: usize,
        global_refs: usize,
        fail_global: bool,
    }
    impl Source {
        fn new(value: i16, rate: i32) -> Box<Self> {
            let mut reference = echo::EchoReference::new(rate, 32_000);
            let pcm: Vec<u8> = (0..32_000).flat_map(|_| value.to_le_bytes()).collect();
            reference.append(&pcm, 1, Some(16_000), 0);
            Box::new(Self {
                reference: Some(Arc::new(Mutex::new(reference))),
                retains: 0,
                global_refs: 0,
                fail_global: false,
            })
        }
        fn object(&mut self) -> jobject {
            (self as *mut Self).cast()
        }
    }

    #[test]
    fn source_identity_retains_closed_tail_retries_closed_candidates_and_releases_old_rings() {
        unsafe extern "system" fn class(_: *mut JNIEnv, _: jobject) -> jclass {
            1usize as jclass
        }
        unsafe extern "system" fn method(
            _: *mut JNIEnv,
            _: jclass,
            _: *const std::ffi::c_char,
            _: *const std::ffi::c_char,
        ) -> jni_sys::jmethodID {
            1usize as jni_sys::jmethodID
        }
        unsafe extern "system" fn retain(
            _: *mut JNIEnv,
            source: jobject,
            _: jni_sys::jmethodID,
            _: *const jni_sys::jvalue,
        ) -> jlong {
            let source = &mut *source.cast::<Source>();
            source.retains += 1;
            source
                .reference
                .as_ref()
                .map(|r| Box::into_raw(Box::new(r.clone())) as jlong)
                .unwrap_or(0)
        }
        unsafe extern "system" fn same(_: *mut JNIEnv, a: jobject, b: jobject) -> jboolean {
            (a == b) as jboolean
        }
        unsafe extern "system" fn global(_: *mut JNIEnv, a: jobject) -> jobject {
            let source = &mut *a.cast::<Source>();
            if source.fail_global {
                return null_mut();
            }
            source.global_refs += 1;
            a
        }
        unsafe extern "system" fn delete_global(_: *mut JNIEnv, a: jobject) {
            (*a.cast::<Source>()).global_refs -= 1;
        }
        unsafe extern "system" fn delete(_: *mut JNIEnv, _: jobject) {}
        unsafe extern "system" fn ok(_: *mut JNIEnv) -> jboolean {
            0
        }
        let mut functions = jni_sys::JNINativeInterface_ {
            GetMethodID: Some(method),
            ..unsafe { std::mem::zeroed() }
        };
        functions.GetObjectClass = Some(class);
        functions.CallLongMethodA = Some(retain);
        functions.IsSameObject = Some(same);
        functions.NewGlobalRef = Some(global);
        functions.DeleteGlobalRef = Some(delete_global);
        functions.DeleteLocalRef = Some(delete);
        functions.ExceptionCheck = Some(ok);
        let mut env: JNIEnv = &functions;
        let mut capture = Capture {
            sender: Sender::new(
                &[0; 32],
                100,
                Destination {
                    address: &[127, 0, 0, 1],
                    scope_id: 0,
                    port: 9,
                },
                0,
                320,
                0,
            )
            .unwrap(),
            core: CaptureState::new(640, 16_000, 1),
            source: null_mut(),
            members: Members::default(),
        };
        capture.core.record_read(0, -10_000_000, false, 0, 0);
        let mut first = Source::new(111, 16_000);
        let first_weak = Arc::downgrade(first.reference.as_ref().unwrap());
        unsafe {
            assert!(refresh(&mut env, &mut capture, first.object()));
        }
        assert!(capture.core.process_frame_echo(0));
        first.reference = None;
        unsafe {
            assert!(refresh(&mut env, &mut capture, first.object()));
        }
        assert_eq!(first.retains, 1);
        assert!(capture.core.process_frame_echo(0));
        assert!(first_weak.upgrade().is_some());

        let mut second = Source::new(222, 16_000);
        second.fail_global = true;
        unsafe {
            assert!(!refresh(&mut env, &mut capture, second.object()));
        }
        assert!(first_weak.upgrade().is_some());
        assert_eq!(first.global_refs, 1);
        assert_eq!(second.global_refs, 0);
        assert_eq!(Arc::strong_count(second.reference.as_ref().unwrap()), 1);
        second.fail_global = false;
        unsafe {
            assert!(refresh(&mut env, &mut capture, second.object()));
        }
        assert!(first_weak.upgrade().is_none());
        assert_eq!(first.global_refs, 0);
        assert_eq!(second.global_refs, 1);
        assert!(capture.core.process_frame_echo(0));
        unsafe {
            assert!(refresh(&mut env, &mut capture, null_mut()));
        }
        assert_eq!(Arc::strong_count(second.reference.as_ref().unwrap()), 1);
        assert!(capture.core.process_frame_echo(0));

        let mut closed = Source::new(333, 16_000);
        closed.reference = None;
        for _ in 0..2 {
            unsafe {
                assert!(refresh(&mut env, &mut capture, closed.object()));
            }
        }
        assert_eq!(closed.retains, 2);
        assert!(!capture.core.has_echo_reference() && capture.source.is_null());
        assert!(capture.core.process_frame_echo(0));

        let mut recovered = Source::new(444, 16_000);
        unsafe {
            assert!(refresh(&mut env, &mut capture, recovered.object()));
        }
        assert!(capture.core.process_frame_echo(0));
        let mut incompatible = Source::new(555, 8_000);
        unsafe {
            assert!(refresh(&mut env, &mut capture, incompatible.object()));
        }
        assert_eq!(Arc::strong_count(recovered.reference.as_ref().unwrap()), 1);
        assert!(!capture.core.process_frame_echo(0));
        unsafe {
            Java_run_jianyun_coplay_media_NativeMicrophone_close(
                &mut env,
                null_mut(),
                Box::into_raw(Box::new(capture)) as jlong,
            );
        }
        assert_eq!(incompatible.global_refs, 0);
        assert_eq!(
            Arc::strong_count(incompatible.reference.as_ref().unwrap()),
            1
        );
    }
}
