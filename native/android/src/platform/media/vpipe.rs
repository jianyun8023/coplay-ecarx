//! One screen stream's decode loop (driven by Kotlin's `VideoDecoder`): frames from the receiver go
//! into an NDK MediaCodec running in async mode, and decoded pictures are released to the surface,
//! paced as `VideoDecoder` paces them. Nothing polls the codec.
//!
//! The codec's callbacks run on the same looper as the codec itself, so a codec call made from a
//! callback waits on its own thread forever. Callbacks and the receiver therefore only queue work;
//! one feeder thread per pipe makes every input and output call, outside the lock.
//!
//! Kotlin keeps the decisions: which decoder and format to try, where the codec renders, when to
//! rebuild it. This side runs the frames: the reference chain (no frame before a keyframe), the input
//! backlog, pacing, and the counters. It asks Kotlin for a decoder, a keyframe or a rebuild through
//! events, which a per-pipe thread delivers, so MediaCodec's own callback thread never calls Java.

use crate::platform::jvm::{Attached, Env};
use crate::platform::media::stats::clock;
use crate::platform::ndk::*;
use carplay_core::media::packet::{self, PacketHandle};
use carplay_core::media::video::codec::Codec;
use carplay_core::media::video::codec_actions::{execute, CodecIo, FeedResult};
use carplay_core::media::video::flow::touch_latency;
use carplay_core::media::video::flow::RememberResult;
use carplay_core::media::video::vpipe::{
    Counters, Event, EventKind, Output, Plan, ReleaseReason, Route, State,
};
use jni_sys::{
    jboolean, jbyteArray, jclass, jint, jintArray, jlong, jlongArray, jmethodID, jobject,
    jobjectArray, jstring, jvalue, JNIEnv,
};
use std::collections::VecDeque;
use std::ffi::{c_char, c_void, CStr, CString};
use std::sync::{Arc, Condvar, Mutex};

struct Inner {
    state: State,
    codec: *mut AMediaCodec,
    window: *mut ANativeWindow,
    /// The feeder is using the codec outside the lock; a release waits for it.
    busy: bool,
    report_vendor_format: bool,
    requested_size: (i32, i32),
}

// The codec and window pointers are only used under the lock or by the control thread that owns them.
unsafe impl Send for Inner {}

pub(super) struct Pipe {
    inner: Mutex<Inner>,
    /// Wakes the feeder (work queued) and a release waiting for the feeder.
    work: Condvar,
    events: Mutex<(VecDeque<Event>, bool)>,
    wake: Condvar,
    counters: Counters,
}

impl Pipe {
    fn post(&self, kind: EventKind, detail: Option<String>) {
        self.post_all(vec![Event::text(kind, detail)]);
    }

    fn post_all(&self, list: Vec<Event>) {
        if list.is_empty() {
            return;
        }
        let mut events = self.events.lock().unwrap();
        events.0.extend(list);
        self.wake.notify_one();
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_pipeRequestKeyframe(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    now: jlong,
    force: jboolean,
) -> jboolean {
    pipe(handle)
        .inner
        .lock()
        .unwrap()
        .state
        .keyframe_requested(now, force != 0) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_pipeRememberConfiguration(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    codec: jint,
    data: jbyteArray,
    has_codec: jboolean,
) -> jint {
    let e = Env(env);
    let mut bytes = vec![0; e.array_len(data)];
    e.read_array(data, 0, &mut bytes);
    let codec = match codec as u8 {
        0 => Codec::Avc,
        1 => Codec::Hevc,
        other => Codec::Other(other),
    };
    match pipe(handle)
        .inner
        .lock()
        .unwrap()
        .state
        .remember_configuration(codec, bytes, has_codec != 0)
    {
        RememberResult::Changed => 0,
        RememberResult::Duplicate => 1,
        RememberResult::AlreadyReported => 2,
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_pipeLastConfiguration(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) -> jbyteArray {
    match pipe(handle)
        .inner
        .lock()
        .unwrap()
        .state
        .last_configuration()
    {
        Some(configuration) => {
            let mut bytes = Vec::with_capacity(configuration.data.len() + 1);
            bytes.push(match configuration.codec {
                Codec::Avc => 0,
                Codec::Hevc => 1,
                Codec::Other(other) => other,
            });
            bytes.extend(configuration.data);
            Env(env).byte_array(&bytes)
        }
        None => std::ptr::null_mut(),
    }
}

/// The feeder: waits for queued work, plans it under the lock, and makes the codec calls outside it.
fn run_feeder(pipe: Arc<Pipe>) {
    let mut guard = pipe.inner.lock().unwrap();
    loop {
        if guard.state.destroyed() {
            break;
        }
        let now = clock(libc::CLOCK_MONOTONIC);
        let has_codec = !guard.codec.is_null();
        let Plan {
            mut events,
            actions,
        } = guard.state.plan(has_codec, &pipe.counters, now);
        if actions.is_empty() {
            if !events.is_empty() {
                drop(guard);
                pipe.post_all(events);
                guard = pipe.inner.lock().unwrap();
                continue;
            }
            // Woken by queued work; the timeout also checks video recovery deadlines.
            guard = pipe
                .work
                .wait_timeout(guard, std::time::Duration::from_millis(100))
                .unwrap()
                .0;
            continue;
        }
        let codec = guard.codec;
        let mut codec_io = NdkCodec {
            codec,
            sample_requested: guard.state.sample_requested(),
            sampled_at: None,
        };
        guard.busy = true;
        drop(guard);
        let result = execute(&mut codec_io, actions);
        guard = pipe.inner.lock().unwrap();
        guard.busy = false;
        pipe.work.notify_all();
        if guard.codec == codec {
            let has_codec = !guard.codec.is_null();
            guard.state.commit(
                has_codec,
                &pipe.counters,
                result,
                codec_io.sampled_at,
                || clock(libc::CLOCK_MONOTONIC),
                &mut events,
            );
        }
        if !events.is_empty() {
            drop(guard);
            pipe.post_all(events);
            guard = pipe.inner.lock().unwrap();
        }
    }
    drop(guard);
}

/// NDK calls stay outside the pipe lock. A failed batch is retired before another is planned.
struct NdkCodec {
    codec: *mut AMediaCodec,
    sample_requested: bool,
    sampled_at: Option<i64>,
}

impl CodecIo for NdkCodec {
    fn feed(
        &mut self,
        index: usize,
        handle: PacketHandle,
        size: usize,
        presentation_us: i64,
    ) -> Result<FeedResult, String> {
        unsafe {
            let mut capacity = 0;
            let input = AMediaCodec_getInputBuffer(self.codec, index, &mut capacity);
            if input.is_null() {
                return Err("getInputBuffer returned null".into());
            }
            let oversized = size > capacity;
            if !oversized {
                std::ptr::copy_nonoverlapping(packet::bytes(handle).as_ptr(), input, size);
            }
            let status = AMediaCodec_queueInputBuffer(
                self.codec,
                index,
                0,
                if oversized { 0 } else { size },
                if oversized { 0 } else { presentation_us as u64 },
                0,
            );
            if status != AMEDIA_OK {
                return Err(status_text("queueInputBuffer", status));
            }
            Ok(if oversized {
                FeedResult::Oversized
            } else {
                FeedResult::Queued
            })
        }
    }

    fn output(&mut self, index: usize, render: bool) -> Result<(), String> {
        let status = unsafe { AMediaCodec_releaseOutputBuffer(self.codec, index, render) };
        if status == AMEDIA_OK {
            Ok(())
        } else {
            Err(status_text("releaseOutputBuffer", status))
        }
    }

    fn release_packet(&mut self, handle: PacketHandle) {
        unsafe { packet::release(handle) };
    }

    fn rendered(&mut self) {
        if self.sample_requested && self.sampled_at.is_none() {
            self.sampled_at = Some(clock(libc::CLOCK_BOOTTIME) / 1_000_000);
        }
    }
}

unsafe fn pipe<'a>(handle: jlong) -> &'a Arc<Pipe> {
    &*(handle as *const Arc<Pipe>)
}

pub(super) unsafe fn retain_route(handle: jlong) -> Option<Arc<Route<Pipe>>> {
    (handle != 0).then(|| (&*(handle as *const Arc<Route<Pipe>>)).clone())
}

#[no_mangle]
pub extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_videoRouteCreate(
    _env: *mut JNIEnv,
    _class: jclass,
) -> jlong {
    Box::into_raw(Box::new(Arc::new(Route::<Pipe>::new()))) as jlong
}

/// The caller transfers separately retained references, never the worker's original pipe handles.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_videoRouteSetTargets(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    targets: jlongArray,
) {
    let count = ((**env).GetArrayLength.unwrap())(env, targets) as usize;
    let mut handles = vec![0; count];
    ((**env).GetLongArrayRegion.unwrap())(env, targets, 0, count as i32, handles.as_mut_ptr());
    let fallback = handles.contains(&0);
    let pipes: Vec<_> = handles
        .into_iter()
        .filter(|h| *h != 0)
        .map(|h| *Box::from_raw(h as *mut Arc<Pipe>))
        .collect();
    (&*(handle as *const Arc<Route<Pipe>>)).set_targets(if fallback { None } else { Some(pipes) });
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_videoRouteDestroy(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) {
    let route = Box::from_raw(handle as *mut Arc<Route<Pipe>>);
    route.set_targets(Some(Vec::new()));
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_pipeRetain(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) -> jlong {
    Box::into_raw(Box::new(pipe(handle).clone())) as jlong
}

#[no_mangle]
pub extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_videoTouchSent(
    _env: *mut JNIEnv,
    _class: jclass,
    sent_at: jlong,
) {
    carplay_core::media::video::flow::touch_sent(sent_at);
}

#[no_mangle]
pub extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_videoTouchFrame(
    _env: *mut JNIEnv,
    _class: jclass,
    now: jlong,
) -> jlong {
    touch_latency(now).unwrap_or(-1)
}

unsafe extern "C" fn on_input(codec: *mut AMediaCodec, user: *mut c_void, index: i32) {
    let pipe = &*(user as *const Pipe);
    let mut inner = pipe.inner.lock().unwrap();
    if inner.codec != codec {
        return;
    }
    inner.state.input_available(index);
    pipe.work.notify_all();
}

unsafe extern "C" fn on_output(
    codec: *mut AMediaCodec,
    user: *mut c_void,
    index: i32,
    info: *mut AMediaCodecBufferInfo,
) {
    let pipe = &*(user as *const Pipe);
    let mut inner = pipe.inner.lock().unwrap();
    if inner.codec != codec {
        return;
    }
    inner.state.output_available(Output {
        index,
        bytes: (*info).size,
        presentation_us: (*info).presentation_time_us,
    });
    pipe.work.notify_all();
}

fn format_int(format: *mut AMediaFormat, key: &CStr) -> String {
    let mut value = 0i32;
    if unsafe { AMediaFormat_getInt32(format, key.as_ptr(), &mut value) } {
        value.to_string()
    } else {
        "null".into()
    }
}

unsafe extern "C" fn on_format(
    codec: *mut AMediaCodec,
    user: *mut c_void,
    format: *mut AMediaFormat,
) {
    let pipe = &*(user as *const Pipe);
    if format.is_null() {
        return;
    }
    let (vendor, (width, height)) = {
        let inner = pipe.inner.lock().unwrap();
        if inner.codec != codec {
            AMediaFormat_delete(format);
            return;
        }
        (inner.report_vendor_format, inner.requested_size)
    };
    let f = |key: &CStr| format_int(format, key);
    let mut events = Vec::new();
    if vendor {
        events.push(Event::text(EventKind::Report, Some(format!(
            "QTI driver-reported output format vendor.qti-ext-dec-low-latency.enable={} \
             vendor.qti-ext-dec-picture-order.enable={}; effectiveness=unverified (reported values may be stale; \
             unreported is not unsupported)",
            f(c"vendor.qti-ext-dec-low-latency.enable").replace("null", "unreported"),
            f(c"vendor.qti-ext-dec-picture-order.enable").replace("null", "unreported")))));
    }
    events.push(Event::text(EventKind::Report, Some(format!(
        "output format requested={width}x{height} coded={}x{} crop={},{},{},{} stride={} slice={} color={}/{}/{}",
        f(KEY_WIDTH), f(KEY_HEIGHT), f(c"crop-left"), f(c"crop-top"), f(c"crop-right"), f(c"crop-bottom"),
        f(c"stride"), f(c"slice-height"), f(c"color-standard"), f(c"color-range"), f(c"color-transfer")))));
    pipe.post_all(events);
    // AOSP builds this format copy specifically for the client and never frees it; the callback
    // owns it and must release it on every path.
    AMediaFormat_delete(format);
}

unsafe extern "C" fn on_error(
    codec: *mut AMediaCodec,
    user: *mut c_void,
    error: media_status_t,
    action: i32,
    detail: *const c_char,
) {
    let pipe = &*(user as *const Pipe);
    {
        let mut inner = pipe.inner.lock().unwrap();
        if inner.codec != codec || !inner.state.codec_error() {
            return;
        }
    }
    let text = if detail.is_null() {
        String::new()
    } else {
        CStr::from_ptr(detail).to_string_lossy().into_owned()
    };
    pipe.post(
        EventKind::CodecError,
        Some(format!("error={error} action={action} {text}")),
    );
}

/// Delivers events to Kotlin in order on an attached thread, until the pipe is destroyed.
fn run_events(
    pipe: Arc<Pipe>,
    callbacks: jobject,
    on_event: jmethodID,
    ready: std::sync::mpsc::SyncSender<bool>,
) {
    let Some(attached) = Attached::current("carplay-video-events") else {
        // Creator still owns the global reference until attachment succeeds.
        let _ = ready.send(false);
        return;
    };
    if ready.send(true).is_err() {
        attached.env.delete_global(callbacks);
        return;
    }
    let env = attached.env;
    loop {
        let next = {
            let mut events = pipe.events.lock().unwrap();
            loop {
                if let Some(event) = events.0.pop_front() {
                    break Some(event);
                }
                if events.1 {
                    break None;
                }
                events = pipe.wake.wait(events).unwrap();
            }
        };
        let Event {
            kind,
            detail,
            sample,
        } = match next {
            Some(event) => event,
            None => break,
        };
        let kind = match kind {
            EventKind::RequestKeyframe => 1,
            EventKind::Report => 2,
            EventKind::NeedDecoder => 3,
            EventKind::ReleaseDecoder => 4,
            EventKind::CodecError => 5,
            EventKind::InputStalled => 6,
            EventKind::FirstFrame => 7,
            EventKind::Log => 8,
            EventKind::FrameSample => 9,
        };
        let numbers = sample
            .map(|sample| [sample.sampled_at, sample.decoder_epoch])
            .unwrap_or([0, 0]);
        let text = detail
            .map(|d| env.string(&d))
            .unwrap_or(std::ptr::null_mut());
        env.call_void(
            callbacks,
            on_event,
            &[
                jvalue { i: kind },
                jvalue { l: text },
                jvalue { j: numbers[0] },
                jvalue { j: numbers[1] },
            ],
        );
        env.delete_local(text);
    }
    env.delete_global(callbacks);
}

/// A pipe for one screen stream.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_pipeCreate(
    env: *mut JNIEnv,
    _class: jclass,
    callbacks: jobject,
    track_touches: jboolean,
    watch_cluster: jboolean,
) -> jlong {
    let e = Env(env);
    if set_async_notify_callback().is_none() {
        return 0;
    }
    let class = e.object_class(callbacks);
    let on_event = e.method(class, "onEvent", "(ILjava/lang/String;JJ)V");
    e.delete_local(class);
    if on_event.is_null() {
        return 0;
    }
    let pipe = Arc::new(Pipe {
        inner: Mutex::new(Inner {
            // Held until Kotlin has a configuration: frames before it have nothing to decode with.
            codec: std::ptr::null_mut(),
            window: std::ptr::null_mut(),
            state: State::new(track_touches != 0, watch_cluster != 0),
            busy: false,
            report_vendor_format: false,
            requested_size: (0, 0),
        }),
        work: Condvar::new(),
        events: Mutex::new((VecDeque::new(), false)),
        wake: Condvar::new(),
        counters: Counters::default(),
    });
    let global = e.new_global(callbacks) as usize;
    if global == 0 {
        e.clear_exception();
        return 0;
    }
    let thread_pipe = pipe.clone();
    let mid = on_event as usize;
    let (ready_tx, ready_rx) = std::sync::mpsc::sync_channel(0);
    let event_thread = match std::thread::Builder::new()
        .name("carplay-video-events".into())
        .spawn(move || run_events(thread_pipe, global as jobject, mid as jmethodID, ready_tx))
    {
        Ok(thread) => thread,
        Err(_) => {
            e.delete_global(global as jobject);
            return 0;
        }
    };
    if ready_rx.recv() != Ok(true) {
        let _ = event_thread.join();
        e.delete_global(global as jobject);
        return 0;
    }
    let feeder = pipe.clone();
    if std::thread::Builder::new()
        .name("carplay-video-feed".into())
        .spawn(move || run_feeder(feeder))
        .is_err()
    {
        pipe.events.lock().unwrap().1 = true;
        pipe.wake.notify_one();
        let _ = event_thread.join();
        return 0;
    }
    Box::into_raw(Box::new(pipe)) as jlong
}

fn status_text(phase: &str, status: media_status_t) -> String {
    format!("{phase} failed status={status}")
}

/// Creates (by `name`, or the platform's decoder for `mime`), configures and starts a decoder that
/// renders to `surface`. 0 on success, or -1 create / -2 configure / -3 start / -4 async, with the
/// detail in `detail_out[0]`. Integer keys come from Kotlin's format policy.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_pipeConfigure(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    name: jstring,
    mime: jstring,
    width: jint,
    height: jint,
    keys: jobjectArray,
    values: jintArray,
    csd0: jbyteArray,
    csd1: jbyteArray,
    surface: jobject,
    hevc: jboolean,
    report_vendor_format: jboolean,
    detail_out: jobjectArray,
) -> jint {
    let e = Env(env);
    let f = &**env;
    let pipe = pipe(handle);
    // A create failure must still let the next keyframe retry with the configured codec's type.
    pipe.inner.lock().unwrap().state.select_codec(hevc != 0);
    // `Ok(None)` means the caller passed no string; `Err(())` means a present string failed to
    // convert (allocation), which must not be treated as "not specified".
    let string = |s: jstring| -> Result<Option<CString>, ()> {
        if s.is_null() {
            return Ok(None);
        }
        let chars = (f.GetStringUTFChars.unwrap())(env, s, std::ptr::null_mut());
        if chars.is_null() {
            e.clear_exception();
            return Err(());
        }
        let owned = CStr::from_ptr(chars).to_owned();
        (f.ReleaseStringUTFChars.unwrap())(env, s, chars);
        Ok(Some(owned))
    };
    let set_detail = |text: String| {
        let value = e.string(&text);
        if value.is_null() {
            e.clear_exception();
            return;
        }
        (f.SetObjectArrayElement.unwrap())(env, detail_out, 0, value);
        e.delete_local(value);
    };
    let mime_c = match string(mime) {
        Ok(Some(mime)) => mime,
        Ok(None) | Err(()) => return -1,
    };
    let codec = match string(name) {
        Ok(Some(name)) => AMediaCodec_createCodecByName(name.as_ptr()),
        Ok(None) => AMediaCodec_createDecoderByType(mime_c.as_ptr()),
        Err(()) => {
            set_detail("codec name conversion failed".into());
            return -1;
        }
    };
    if codec.is_null() {
        set_detail("create returned null".into());
        return -1;
    }
    let mut name_ptr: *mut c_char = std::ptr::null_mut();
    if AMediaCodec_getName(codec, &mut name_ptr) == AMEDIA_OK && !name_ptr.is_null() {
        set_detail(CStr::from_ptr(name_ptr).to_string_lossy().into_owned());
        AMediaCodec_releaseName(codec, name_ptr);
    }
    let format = AMediaFormat_new();
    AMediaFormat_setString(format, KEY_MIME.as_ptr(), mime_c.as_ptr());
    AMediaFormat_setInt32(format, KEY_WIDTH.as_ptr(), width);
    AMediaFormat_setInt32(format, KEY_HEIGHT.as_ptr(), height);
    let count = if keys.is_null() {
        0
    } else {
        (f.GetArrayLength.unwrap())(env, keys)
    };
    let mut ints = vec![0i32; count as usize];
    if count > 0 {
        (f.GetIntArrayRegion.unwrap())(env, values, 0, count, ints.as_mut_ptr());
    }
    for (i, value) in ints.iter().enumerate() {
        let key = (f.GetObjectArrayElement.unwrap())(env, keys, i as i32);
        match string(key) {
            Ok(Some(key_name)) => AMediaFormat_setInt32(format, key_name.as_ptr(), *value),
            Ok(None) => {}
            Err(()) => {
                // A present key that failed to convert would silently drop a requested parameter.
                e.delete_local(key);
                AMediaCodec_delete(codec);
                AMediaFormat_delete(format);
                set_detail("format key conversion failed".into());
                return -2;
            }
        }
        e.delete_local(key);
    }
    for (key, data) in [(c"csd-0", csd0), (c"csd-1", csd1)] {
        if data.is_null() {
            continue;
        }
        let mut bytes = vec![0u8; e.array_len(data)];
        e.read_array(data, 0, &mut bytes);
        AMediaFormat_setBuffer(
            format,
            key.as_ptr(),
            bytes.as_ptr() as *const c_void,
            bytes.len(),
        );
    }
    let window = ANativeWindow_fromSurface(env, surface);
    let user = Arc::as_ptr(pipe) as *mut c_void;
    let callback = AMediaCodecOnAsyncNotifyCallback {
        on_input,
        on_output,
        on_format,
        on_error,
    };
    let async_status = set_async_notify_callback()
        .map(|set| set(codec, callback, user))
        .unwrap_or(-1);
    let fail = |code: jint, text: String| -> jint {
        AMediaCodec_delete(codec);
        AMediaFormat_delete(format);
        if !window.is_null() {
            ANativeWindow_release(window);
        }
        set_detail(text);
        code
    };
    if async_status != AMEDIA_OK {
        return fail(-4, status_text("async callback", async_status));
    }
    if window.is_null() {
        return fail(-2, "surface has no window".into());
    }
    {
        // Callbacks may come as soon as the codec starts; they find it under the lock.
        let mut inner = pipe.inner.lock().unwrap();
        inner.codec = codec;
        inner.report_vendor_format = report_vendor_format != 0;
        inner.requested_size = (width, height);
        inner.state.decoder_started(|| clock(libc::CLOCK_MONOTONIC));
    }
    let configured = AMediaCodec_configure(codec, format, window, std::ptr::null_mut(), 0);
    AMediaFormat_delete(format);
    let started = if configured == AMEDIA_OK {
        AMediaCodec_start(codec)
    } else {
        configured
    };
    if started != AMEDIA_OK {
        {
            let mut inner = pipe.inner.lock().unwrap();
            inner.codec = std::ptr::null_mut();
            inner.state.start_failed();
            // A vendor may have delivered callbacks before start returned an error.
            // Do not delete a codec while its feeder still owns an in-flight call.
            while inner.busy {
                inner = pipe.work.wait(inner).unwrap();
            }
            inner.state.discard_codec_buffers();
        }
        AMediaCodec_delete(codec);
        ANativeWindow_release(window);
        set_detail(status_text(
            if configured != AMEDIA_OK {
                "configure"
            } else {
                "start"
            },
            started,
        ));
        return if configured != AMEDIA_OK { -2 } else { -3 };
    }
    let previous = std::mem::replace(&mut pipe.inner.lock().unwrap().window, window);
    if !previous.is_null() {
        ANativeWindow_release(previous);
    }
    0
}

/// Stops and frees the decoder, if any. The pipe keeps its frames' policy (a keyframe is needed next).
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_pipeRelease(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    failed_config_holds: jint,
) {
    let pipe = pipe(handle);
    let codec = {
        let mut inner = pipe.inner.lock().unwrap();
        let codec = std::mem::replace(&mut inner.codec, std::ptr::null_mut());
        let window = std::mem::replace(&mut inner.window, std::ptr::null_mut());
        // The feeder may be mid-call on this codec; it rechecks the codec once it holds the lock again.
        while inner.busy {
            inner = pipe.work.wait(inner).unwrap();
        }
        let ask = inner.state.released(if failed_config_holds < 0 {
            ReleaseReason::Normal
        } else {
            ReleaseReason::FailedConfiguration {
                held: failed_config_holds as usize,
            }
        });
        (codec, window, ask)
    };
    let (codec, window, ask) = (codec.0, codec.1, codec.2);
    if ask {
        pipe.post(EventKind::NeedDecoder, None);
    }
    if !codec.is_null() {
        AMediaCodec_stop(codec);
        AMediaCodec_delete(codec);
    }
    if !window.is_null() {
        ANativeWindow_release(window);
    }
}

/// Moves the running decoder to `surface`. 0 on success.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_pipeSetSurface(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    surface: jobject,
) -> jint {
    let pipe = pipe(handle);
    let codec = pipe.inner.lock().unwrap().codec;
    if codec.is_null() {
        return 0;
    }
    let window = ANativeWindow_fromSurface(env, surface);
    if window.is_null() {
        return -1;
    }
    let status = AMediaCodec_setOutputSurface(codec, window);
    if status != AMEDIA_OK {
        ANativeWindow_release(window);
        return status;
    }
    let previous = {
        let mut inner = pipe.inner.lock().unwrap();
        std::mem::replace(&mut inner.window, window)
    };
    if !previous.is_null() {
        ANativeWindow_release(previous);
    }
    0
}

/// Whether frames are kept for a decoder (a surface is available); a change resets
/// the reference chain, as a new configuration or surface does in `VideoDecoder`.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_pipeSetAccepting(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    accepting: jboolean,
    reset_chain: jboolean,
) {
    let mut inner = pipe(handle).inner.lock().unwrap();
    inner
        .state
        .set_accepting(accepting != 0, reset_chain != 0, || {
            clock(libc::CLOCK_MONOTONIC)
        });
}

/// Begin on the receiver before its next frame; complete once on the worker for each configuration.
/// An older configure/start must not release frames belonging to a newer, still pending configuration.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_pipeHold(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    hold: jboolean,
) {
    let pipe = pipe(handle);
    let mut events = Vec::new();
    {
        let mut inner = pipe.inner.lock().unwrap();
        let has_codec = !inner.codec.is_null();
        if inner.state.hold(hold != 0, has_codec, &mut events) {
            pipe.work.notify_all();
        }
    }
    pipe.post_all(events);
}

/// Takes ownership of a frame from the receiver.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_pipeSubmit(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    frame: jlong,
    size: jint,
    flags: jint,
    sender_nanos: jlong,
    arrival_nanos: jlong,
) {
    let frame = PacketHandle::from_ptr(frame as *mut _);
    if size < 0 || size as usize > packet::size(frame) {
        packet::release(frame);
        return;
    }
    submit(
        pipe(handle),
        frame,
        size as usize,
        super::receiver::frame_properties(flags),
        sender_nanos,
        arrival_nanos,
    );
}

pub(super) unsafe fn submit(
    pipe: &Pipe,
    frame: PacketHandle,
    size: usize,
    properties: carplay_core::media::video::receiver::FrameProperties,
    _sender_nanos: i64,
    _arrival_nanos: i64,
) {
    let now = clock(libc::CLOCK_MONOTONIC);
    let mut events = Vec::new();
    {
        let mut inner = pipe.inner.lock().unwrap();
        let has_codec = !inner.codec.is_null();
        if inner.state.submit(
            has_codec,
            &pipe.counters,
            frame,
            size,
            properties,
            now,
            &mut events,
        ) {
            pipe.work.notify_all();
        }
    }
    pipe.post_all(events);
}

/// Live counters for the FPS overlay: received, rendered, decode ns, decode samples.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_pipeLive(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    out: jlongArray,
) {
    let pipe = pipe(handle);
    let live = pipe.counters.snapshot();
    let values = [
        live.received,
        live.rendered,
        live.decode_ns,
        live.decode_samples,
    ];
    ((**env).SetLongArrayRegion.unwrap())(env, out, 0, 4, values.as_ptr());
}

/// Moves the five-second stats into Kotlin's `VideoStats`: `out` gets rendered, recoveries,
/// held samples and held max; `decode` the decode times in microseconds. Returns their count.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_pipeTakeStats(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    out: jlongArray,
    decode: jintArray,
) -> jint {
    let (stats, input) = {
        let mut inner = pipe(handle).inner.lock().unwrap();
        inner.state.take_stats()
    };
    let mut values = vec![
        stats.rendered,
        stats.recoveries,
        stats.held_samples,
        stats.held_max_ns,
    ];
    values.extend(super::receiver::input_stats_values(input));
    values.extend([stats.codec_errors, stats.queue_drops]);
    ((**env).SetLongArrayRegion.unwrap())(env, out, 0, values.len() as i32, values.as_ptr());
    let count = stats
        .decode_micros
        .len()
        .min(((**env).GetArrayLength.unwrap())(env, decode) as usize);
    ((**env).SetIntArrayRegion.unwrap())(
        env,
        decode,
        0,
        count as i32,
        stats.decode_micros.as_ptr(),
    );
    count as jint
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_pipeSampleNextFrame(
    _env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
) {
    pipe(handle).inner.lock().unwrap().state.sample_next_frame();
}

/// Releases the decoder and every queued frame, and ends the event thread; the handle is gone.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_pipeDestroy(
    env: *mut JNIEnv,
    class: jclass,
    handle: jlong,
) {
    if handle == 0 {
        return;
    }
    Java_run_jianyun_coplay_airplay_NativeMedia_pipeRelease(env, class, handle, -1);
    let pipe = Box::from_raw(handle as *mut Arc<Pipe>);
    {
        let mut inner = pipe.inner.lock().unwrap();
        inner.state.destroy();
        pipe.work.notify_all();
    }
    let mut events = pipe.events.lock().unwrap();
    events.1 = true;
    pipe.wake.notify_one();
}
