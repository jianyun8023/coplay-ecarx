//! AAudio resources and JNI for Kotlin's `NativeAudioOut`.
//! AAudio exists from API 26 and gained usage and content type in API 28, so it is opened with dlopen.

use crate::platform::jvm::Env;
use carplay_core::media::audio::aaudio;
use jni_sys::{jclass, jfloat, jint, jlong, jobject, JNIEnv};
use std::ffi::c_void;
use std::sync::OnceLock;

type Stream = c_void;
type Builder = c_void;

#[allow(non_snake_case)]
struct Api {
    createStreamBuilder: unsafe extern "C" fn(*mut *mut Builder) -> i32,
    builder_setSampleRate: unsafe extern "C" fn(*mut Builder, i32),
    builder_setChannelCount: unsafe extern "C" fn(*mut Builder, i32),
    builder_setFormat: unsafe extern "C" fn(*mut Builder, i32),
    builder_setDirection: unsafe extern "C" fn(*mut Builder, i32),
    builder_setSharingMode: unsafe extern "C" fn(*mut Builder, i32),
    builder_setPerformanceMode: unsafe extern "C" fn(*mut Builder, i32),
    builder_setBufferCapacityInFrames: unsafe extern "C" fn(*mut Builder, i32),
    builder_setUsage: unsafe extern "C" fn(*mut Builder, i32),
    builder_setContentType: unsafe extern "C" fn(*mut Builder, i32),
    builder_openStream: unsafe extern "C" fn(*mut Builder, *mut *mut Stream) -> i32,
    builder_delete: unsafe extern "C" fn(*mut Builder) -> i32,
    stream_close: unsafe extern "C" fn(*mut Stream) -> i32,
    stream_requestStart: unsafe extern "C" fn(*mut Stream) -> i32,
    stream_requestPause: unsafe extern "C" fn(*mut Stream) -> i32,
    stream_requestFlush: unsafe extern "C" fn(*mut Stream) -> i32,
    stream_write: unsafe extern "C" fn(*mut Stream, *const c_void, i32, i64) -> i32,
    stream_setBufferSizeInFrames: unsafe extern "C" fn(*mut Stream, i32) -> i32,
    stream_getBufferSizeInFrames: unsafe extern "C" fn(*mut Stream) -> i32,
    stream_getXRunCount: unsafe extern "C" fn(*mut Stream) -> i32,
    stream_getFramesRead: unsafe extern "C" fn(*mut Stream) -> i64,
    stream_getState: unsafe extern "C" fn(*mut Stream) -> i32,
    stream_getSampleRate: unsafe extern "C" fn(*mut Stream) -> i32,
    stream_getDeviceId: unsafe extern "C" fn(*mut Stream) -> i32,
}

// The `load!` macro transmutes each symbol into its `Api` field's `unsafe extern "C" fn`
// type, so the destination type is carried by the struct field rather than written inline
// at every call site. That inference is deliberate; keep the lint off for this block only.
#[allow(clippy::missing_transmute_annotations)]
fn api() -> Option<&'static Api> {
    static API: OnceLock<Option<Api>> = OnceLock::new();
    API.get_or_init(|| unsafe {
        let library = libc::dlopen(c"libaaudio.so".as_ptr(), libc::RTLD_NOW);
        if library.is_null() {
            return None;
        }
        macro_rules! load {
            ($name:literal) => {{
                let symbol = libc::dlsym(library, concat!($name, "\0").as_ptr() as *const _);
                if symbol.is_null() {
                    return None;
                }
                std::mem::transmute::<*mut c_void, _>(symbol)
            }};
        }
        Some(Api {
            createStreamBuilder: load!("AAudio_createStreamBuilder"),
            builder_setSampleRate: load!("AAudioStreamBuilder_setSampleRate"),
            builder_setChannelCount: load!("AAudioStreamBuilder_setChannelCount"),
            builder_setFormat: load!("AAudioStreamBuilder_setFormat"),
            builder_setDirection: load!("AAudioStreamBuilder_setDirection"),
            builder_setSharingMode: load!("AAudioStreamBuilder_setSharingMode"),
            builder_setPerformanceMode: load!("AAudioStreamBuilder_setPerformanceMode"),
            builder_setBufferCapacityInFrames: load!(
                "AAudioStreamBuilder_setBufferCapacityInFrames"
            ),
            builder_setUsage: load!("AAudioStreamBuilder_setUsage"),
            builder_setContentType: load!("AAudioStreamBuilder_setContentType"),
            builder_openStream: load!("AAudioStreamBuilder_openStream"),
            builder_delete: load!("AAudioStreamBuilder_delete"),
            stream_close: load!("AAudioStream_close"),
            stream_requestStart: load!("AAudioStream_requestStart"),
            stream_requestPause: load!("AAudioStream_requestPause"),
            stream_requestFlush: load!("AAudioStream_requestFlush"),
            stream_write: load!("AAudioStream_write"),
            stream_setBufferSizeInFrames: load!("AAudioStream_setBufferSizeInFrames"),
            stream_getBufferSizeInFrames: load!("AAudioStream_getBufferSizeInFrames"),
            stream_getXRunCount: load!("AAudioStream_getXRunCount"),
            stream_getFramesRead: load!("AAudioStream_getFramesRead"),
            stream_getState: load!("AAudioStream_getState"),
            stream_getSampleRate: load!("AAudioStream_getSampleRate"),
            stream_getDeviceId: load!("AAudioStream_getDeviceId"),
        })
    })
    .as_ref()
}

const DIRECTION_OUTPUT: i32 = 0;
const FORMAT_PCM_I16: i32 = 1;
const SHARING_MODE_SHARED: i32 = 1;
const PERFORMANCE_MODE_NONE: i32 = 10;
/// Requests a blocking write; API 28's legacy AudioTrack backend ignores the timeout duration.
const WRITE_TIMEOUT_NS: i64 = 1_000_000_000;

struct Output {
    stream: *mut Stream,
    core: aaudio::Output,
}

// NativeAudioOut's worker is the sole caller; focus callbacks only publish a Kotlin volatile gain.
unsafe fn output<'a>(handle: jlong) -> &'a mut Output {
    &mut *(handle as *mut Output)
}

/// An output stream for 16-bit PCM, or 0 when AAudio cannot open it (the renderer then uses AudioTrack).
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_outOpen(
    _env: *mut JNIEnv,
    _class: jclass,
    sample_rate: jint,
    channels: jint,
    usage: jint,
    content_type: jint,
    capacity_frames: jint,
) -> jlong {
    let Some(api) = api() else { return 0 };
    if !(1..=2).contains(&channels) {
        return 0;
    }
    let mut builder: *mut Builder = std::ptr::null_mut();
    if (api.createStreamBuilder)(&mut builder) != 0 || builder.is_null() {
        return 0;
    }
    (api.builder_setDirection)(builder, DIRECTION_OUTPUT);
    (api.builder_setSampleRate)(builder, sample_rate);
    (api.builder_setChannelCount)(builder, channels);
    (api.builder_setFormat)(builder, FORMAT_PCM_I16);
    (api.builder_setSharingMode)(builder, SHARING_MODE_SHARED);
    (api.builder_setPerformanceMode)(builder, PERFORMANCE_MODE_NONE);
    (api.builder_setBufferCapacityInFrames)(builder, capacity_frames);
    (api.builder_setUsage)(builder, usage);
    (api.builder_setContentType)(builder, content_type);
    let mut stream: *mut Stream = std::ptr::null_mut();
    let opened = (api.builder_openStream)(builder, &mut stream);
    (api.builder_delete)(builder);
    if opened != 0 || stream.is_null() {
        return 0;
    }
    if (api.stream_getSampleRate)(stream) != sample_rate {
        (api.stream_close)(stream);
        return 0;
    }
    (api.stream_setBufferSizeInFrames)(stream, capacity_frames);
    Box::into_raw(Box::new(Output {
        stream,
        core: aaudio::Output::new(channels as usize, sample_rate),
    })) as jlong
}

/// Writes `length` bytes of the direct `buffer` from `offset`, blocking like AudioTrack's blocking
/// write. Returns input bytes consumed (possibly buffered), or a terminal AAudio error.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_outWrite(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    buffer: jobject,
    offset: jint,
    length: jint,
) -> jint {
    let Some(api) = api() else { return -1 };
    let out = output(handle);
    let Some((address, capacity)) = Env(env).direct_buffer(buffer) else {
        return -1;
    };
    let frame_bytes = out.core.frame_bytes();
    let length = (length.max(0) as usize / frame_bytes) * frame_bytes;
    if offset < 0 || offset as usize + length > capacity {
        return -1;
    }
    let bytes = std::slice::from_raw_parts(address.add(offset as usize), length);
    let stream = out.stream;
    out.core
        .write(bytes, |data, frames| {
            (api.stream_write)(stream, data.as_ptr().cast(), frames, WRITE_TIMEOUT_NS)
        })
        .map(|count| count as jint)
        .unwrap_or_else(|error| error)
}

/// Frames played, in the renderer's input frames (AudioTrack.getPlaybackHeadPosition), as an int.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_outFramesRead(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) -> jint {
    let Some(api) = api() else { return 0 };
    let out = output(handle);
    let read = (api.stream_getFramesRead)(out.stream).max(0);
    out.core.frames_read(read) as jint
}

/// Underruns, buffer size in frames, state: the AudioTrack figures the renderer reports.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_outQuery(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    what: jint,
) -> jint {
    let Some(api) = api() else { return -1 };
    let out = output(handle);
    match what {
        0 => (api.stream_getXRunCount)(out.stream),
        1 => (api.stream_getBufferSizeInFrames)(out.stream),
        2 => (api.stream_getState)(out.stream),
        3 => out.core.sample_rate(),
        4 => (api.stream_getDeviceId)(out.stream),
        _ => -1,
    }
}

/// 0 start, 1 pause, 2 flush. Returns the AAudio result.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_outControl(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    what: jint,
) -> jint {
    let Some(api) = api() else { return -1 };
    let out = output(handle);
    match what {
        0 => (api.stream_requestStart)(out.stream),
        1 => (api.stream_requestPause)(out.stream),
        2 => {
            let result = (api.stream_requestFlush)(out.stream);
            if result == 0 {
                out.core.discard_pending();
            }
            result
        }
        _ => -1,
    }
}

/// The focus ducking volume, applied to the PCM.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_outSetGain(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    gain: jfloat,
) {
    output(handle).core.set_gain(gain);
}

/// AudioTrack.setPlaybackRate: plays at `rate` Hz worth of input per second by resampling.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_outSetRate(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    rate: jint,
) -> jint {
    let out = output(handle);
    if rate <= 0 {
        return -1;
    }
    out.core.set_rate(rate);
    0
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_outClose(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) {
    if handle == 0 {
        return;
    }
    let out = Box::from_raw(handle as *mut Output);
    if let Some(api) = api() {
        (api.stream_close)(out.stream);
    }
}
