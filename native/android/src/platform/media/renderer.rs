use super::members::Members;
use super::stats::clock;
use carplay_core::media::audio::renderer::{
    Codec, DecodeError, DecodePlan, DecoderConfiguration, InputAction, InputPump, InputResult,
    Processing, Renderer, INPUT_TIMEOUT_US,
};
use carplay_core::media::packet;
use jni_sys::*;
use std::ffi::CStr;
use std::ptr::{null, null_mut};

struct PlatformRenderer {
    core: Renderer,
    members: Members,
}

unsafe fn with_renderer<T>(handle: jlong, action: impl FnOnce(&mut Renderer) -> T) -> T {
    action(unsafe { &mut (*(handle as *mut PlatformRenderer)).core })
}

unsafe fn with_pcm_buffer<T>(handle: jlong, action: impl FnOnce(&mut Vec<u8>) -> T) -> T {
    let mut pcm = Vec::new();
    unsafe { with_renderer(handle, |renderer| renderer.swap_pcm(&mut pcm)) };
    let result = action(&mut pcm);
    unsafe { with_renderer(handle, |renderer| renderer.swap_pcm(&mut pcm)) };
    result
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_pcmCreate(
    _: *mut JNIEnv,
    _: jclass,
    rate: jint,
    channels: jint,
    voice_filter: jboolean,
    codec: jint,
) -> jlong {
    let codec = match codec {
        0 => Codec::Lpcm,
        1 => Codec::Aac,
        2 => Codec::Opus,
        _ => return 0,
    };
    Renderer::new(rate, channels, voice_filter != 0, codec)
        .map(|s| {
            Box::into_raw(Box::new(PlatformRenderer {
                core: s,
                members: Members::default(),
            })) as jlong
        })
        .unwrap_or(0)
}
#[no_mangle]
#[deny(unsafe_op_in_unsafe_fn)]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_pcmDestroy(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
) {
    if handle != 0 {
        let mut renderer = unsafe { Box::from_raw(handle as *mut PlatformRenderer) };
        unsafe { renderer.members.clear(env) };
    }
}
#[no_mangle]
#[deny(unsafe_op_in_unsafe_fn)]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_pcmProcess(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    buffer: jobject,
    length: jint,
    flags: jint,
    attenuation_db: jint,
    peak: jint,
) -> jint {
    if handle == 0 || length < 0 {
        return -1;
    }
    let Some((address, capacity)) = crate::platform::jvm::Env(env).direct_buffer(buffer) else {
        return -1;
    };
    if length as usize > capacity {
        return -1;
    }
    let data = unsafe { std::slice::from_raw_parts_mut(address, length as usize) };
    unsafe {
        with_renderer(handle, |renderer| {
            renderer.process(
                data,
                Processing {
                    detect_audible: flags & 1 != 0,
                    attenuate: flags & 2 != 0,
                    fade_in: flags & 4 != 0,
                },
                attenuation_db,
                peak,
            ) as jint
        })
    }
}

#[derive(Clone, Copy)]
struct SdkEnv(*mut JNIEnv, *mut Members);
impl SdkEnv {
    unsafe fn ok(&self) -> Option<()> {
        (((**self.0).ExceptionCheck.unwrap())(self.0) == 0).then_some(())
    }
    unsafe fn method(
        &self,
        class: jclass,
        (name, signature): (&'static CStr, &'static CStr),
    ) -> Option<jmethodID> {
        if !self.1.is_null() {
            return (*self.1).method(self.0, class, (name, signature));
        }
        let method =
            ((**self.0).GetMethodID.unwrap())(self.0, class, name.as_ptr(), signature.as_ptr());
        self.ok()?;
        (!method.is_null()).then_some(method)
    }
    unsafe fn bytes(&self, bytes: &[u8]) -> Option<jbyteArray> {
        let f = &**self.0;
        let array = (f.NewByteArray.unwrap())(self.0, bytes.len() as i32);
        if array.is_null() {
            return None;
        }
        (f.SetByteArrayRegion.unwrap())(
            self.0,
            array,
            0,
            bytes.len() as i32,
            bytes.as_ptr().cast(),
        );
        self.ok()?;
        Some(array)
    }
}
#[derive(Clone, Copy)]
struct Payload {
    packet: jlong,
    offset: jint,
    length: jint,
}

#[derive(Clone, Copy)]
struct Decoder {
    codec: jobject,
    host: jobject,
}

unsafe fn write_input(
    e: SdkEnv,
    adts: bool,
    payload: Payload,
    target: jobject,
    position: jint,
    rate: jint,
    channels: jint,
) -> jint {
    let env = e.0;
    if payload.packet == 0
        || payload.offset < 0
        || payload.length < 0
        || position < 0
        || target.is_null()
    {
        return -1;
    }
    let handle = super::packet::from_jni(payload.packet);
    let source = packet::bytes(&handle);
    let (offset, length) = (payload.offset as usize, payload.length as usize);
    let position = position as usize;
    let Some(bytes) = source.get(offset..offset + length) else {
        return -1;
    };
    let header_bytes = if adts { 7 } else { 0 };
    let total = header_bytes + length;
    let f = &**env;
    let write = || -> Option<jint> {
        let class = (f.GetObjectClass.unwrap())(env, target);
        e.ok()?;
        let readonly = e.method(
            class,
            jni_member!(method, "java/nio/Buffer", c"isReadOnly", c"()Z"),
        )?;
        if (f.CallBooleanMethodA.unwrap())(env, target, readonly, std::ptr::null()) != 0 {
            return None;
        }
        e.ok()?;
        if let Some((address, capacity)) = crate::platform::jvm::Env(env).direct_buffer(target) {
            if position > capacity || total > capacity - position {
                return None;
            }
            let out = std::slice::from_raw_parts_mut(address.add(position), total);
            if adts {
                out[..7].copy_from_slice(&carplay_core::media::audio::aac::header(
                    length as i32,
                    rate,
                    channels,
                ));
            }
            out[header_bytes..].copy_from_slice(bytes);
        } else {
            let capacity = e.method(
                class,
                jni_member!(method, "java/nio/Buffer", c"capacity", c"()I"),
            )?;
            let capacity =
                (f.CallIntMethodA.unwrap())(env, target, capacity, std::ptr::null()) as usize;
            e.ok()?;
            if position > capacity || total > capacity - position {
                return None;
            }
            let array = e.method(
                class,
                jni_member!(method, "java/nio/ByteBuffer", c"array", c"()[B"),
            )?;
            let array = (f.CallObjectMethodA.unwrap())(env, target, array, std::ptr::null());
            e.ok()?;
            let base = e.method(
                class,
                jni_member!(method, "java/nio/ByteBuffer", c"arrayOffset", c"()I"),
            )?;
            let base = (f.CallIntMethodA.unwrap())(env, target, base, std::ptr::null());
            e.ok()?;
            let start = base.checked_add(position as i32).filter(|_| base >= 0)?;
            let payload_start = start.checked_add(header_bytes as i32)?;
            if adts {
                (f.SetByteArrayRegion.unwrap())(
                    env,
                    array,
                    start,
                    7,
                    carplay_core::media::audio::aac::header(length as i32, rate, channels)
                        .as_ptr()
                        .cast(),
                );
                e.ok()?;
            }
            (f.SetByteArrayRegion.unwrap())(
                env,
                array,
                payload_start,
                length as i32,
                bytes.as_ptr().cast(),
            );
            e.ok()?;
        }
        Some(total as jint)
    };
    write().unwrap_or(-1)
}

unsafe fn feed_decoder(
    e: SdkEnv,
    adts: bool,
    payload: Payload,
    rate: jint,
    channels: jint,
    time_us: jlong,
    decoder: Decoder,
) {
    let env = e.0;
    let Decoder { codec, host } = decoder;
    if codec.is_null() || host.is_null() {
        return;
    }
    let f = &**env;
    if (f.PushLocalFrame.unwrap())(env, 24) < 0 {
        return;
    }
    let feed = || -> Option<()> {
        let host_class = (f.GetObjectClass.unwrap())(env, host);
        e.ok()?;
        let running = e.method(
            host_class,
            jni_member!(
                method,
                "run/jianyun/coplay/media/AudioRenderer",
                c"aacInputRunning",
                c"()Z"
            ),
        )?;
        let drain = e.method(
            host_class,
            jni_member!(
                method,
                "run/jianyun/coplay/media/AudioRenderer",
                c"drainCodec",
                c"(Landroid/media/MediaCodec;)V"
            ),
        )?;
        let result = e.method(
            host_class,
            jni_member!(
                method,
                "run/jianyun/coplay/media/AudioRenderer",
                c"decoderInputResult",
                c"(II)V"
            ),
        )?;
        let codec_class = (f.GetObjectClass.unwrap())(env, codec);
        e.ok()?;
        let dequeue = e.method(
            codec_class,
            jni_member!(
                method,
                "android/media/MediaCodec",
                c"dequeueInputBuffer",
                c"(J)I"
            ),
        )?;
        let input = e.method(
            codec_class,
            jni_member!(
                method,
                "android/media/MediaCodec",
                c"getInputBuffer",
                c"(I)Ljava/nio/ByteBuffer;"
            ),
        )?;
        let queue = e.method(
            codec_class,
            jni_member!(
                method,
                "android/media/MediaCodec",
                c"queueInputBuffer",
                c"(IIIJI)V"
            ),
        )?;
        let start = clock(libc::CLOCK_MONOTONIC);
        e.ok()?;
        let mut pump = InputPump::new(start);
        let codec_arg = [jvalue { l: codec }];
        let dequeue_arg = [jvalue {
            j: INPUT_TIMEOUT_US,
        }];
        loop {
            let value = match pump.action() {
                InputAction::CheckRunning => InputResult::Running(
                    (f.CallBooleanMethodA.unwrap())(env, host, running, std::ptr::null()) != 0,
                ),
                InputAction::Drain => {
                    (f.CallVoidMethodA.unwrap())(env, host, drain, codec_arg.as_ptr());
                    InputResult::Drained
                }
                InputAction::Dequeue => InputResult::Dequeued((f.CallIntMethodA.unwrap())(
                    env,
                    codec,
                    dequeue,
                    dequeue_arg.as_ptr(),
                )),
                InputAction::ReadClock => InputResult::Clock(clock(libc::CLOCK_MONOTONIC)),
                InputAction::Done => break,
            };
            e.ok()?;
            pump.advance(value);
        }
        let total = payload.length.checked_add(if adts { 7 } else { 0 })?;
        let index = pump.input_index();
        if index < 0 {
            (f.CallVoidMethodA.unwrap())(
                env,
                host,
                result,
                [jvalue { i: 1 }, jvalue { i: total }].as_ptr(),
            );
            return e.ok();
        }
        let buffer =
            (f.CallObjectMethodA.unwrap())(env, codec, input, [jvalue { i: index }].as_ptr());
        e.ok()?;
        if buffer.is_null() {
            return Some(());
        }
        let buffer_class = (f.GetObjectClass.unwrap())(env, buffer);
        e.ok()?;
        let clear = e.method(
            buffer_class,
            jni_member!(method, "java/nio/Buffer", c"clear", c"()Ljava/nio/Buffer;"),
        )?;
        (f.CallObjectMethodA.unwrap())(env, buffer, clear, std::ptr::null());
        e.ok()?;
        let capacity = e.method(
            buffer_class,
            jni_member!(method, "java/nio/Buffer", c"capacity", c"()I"),
        )?;
        let capacity = (f.CallIntMethodA.unwrap())(env, buffer, capacity, std::ptr::null());
        e.ok()?;
        let fits = total <= capacity;
        if fits {
            let written = write_input(e, adts, payload, buffer, 0, rate, channels);
            e.ok()?;
            if written != total {
                let error =
                    (f.FindClass.unwrap())(env, c"java/lang/IllegalStateException".as_ptr());
                e.ok()?;
                (f.ThrowNew.unwrap())(env, error, c"AAC decoder input write failed".as_ptr());
                return None;
            }
            let position = e.method(
                buffer_class,
                jni_member!(
                    method,
                    "java/nio/Buffer",
                    c"position",
                    c"(I)Ljava/nio/Buffer;"
                ),
            )?;
            (f.CallObjectMethodA.unwrap())(env, buffer, position, [jvalue { i: total }].as_ptr());
            e.ok()?;
        }
        (f.CallVoidMethodA.unwrap())(
            env,
            codec,
            queue,
            [
                jvalue { i: index },
                jvalue { i: 0 },
                jvalue {
                    i: if fits { total } else { 0 },
                },
                jvalue {
                    j: if fits { time_us } else { 0 },
                },
                jvalue { i: 0 },
            ]
            .as_ptr(),
        );
        e.ok()?;
        (f.CallVoidMethodA.unwrap())(
            env,
            host,
            result,
            [
                jvalue {
                    i: if fits { 2 } else { 3 },
                },
                jvalue { i: total },
            ]
            .as_ptr(),
        );
        e.ok()?;
        (f.CallVoidMethodA.unwrap())(env, host, drain, codec_arg.as_ptr());
        e.ok()
    };
    feed();
    (f.PopLocalFrame.unwrap())(env, null_mut());
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeAac_writeDecoderInputNative(
    env: *mut JNIEnv,
    _: jclass,
    packet: jlong,
    offset: jint,
    length: jint,
    target: jobject,
    position: jint,
    rate: jint,
    channels: jint,
) -> jint {
    write_input(
        SdkEnv(env, null_mut()),
        true,
        Payload {
            packet,
            offset,
            length,
        },
        target,
        position,
        rate,
        channels,
    )
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeAac_feedDecoderNative(
    env: *mut JNIEnv,
    _: jclass,
    packet: jlong,
    offset: jint,
    length: jint,
    rate: jint,
    channels: jint,
    time_us: jlong,
    codec: jobject,
    host: jobject,
) {
    feed_decoder(
        SdkEnv(env, null_mut()),
        true,
        Payload {
            packet,
            offset,
            length,
        },
        rate,
        channels,
        time_us,
        Decoder { codec, host },
    )
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_pcmConfiguration(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
) -> jobjectArray {
    if handle == 0 {
        return null_mut();
    }
    let Some(DecoderConfiguration {
        mime,
        adts,
        codec_specific_data: csd,
    }) = with_renderer(handle, |renderer| renderer.configuration())
    else {
        return null_mut();
    };
    let e = SdkEnv(env, null_mut());
    let f = &**env;
    if (f.PushLocalFrame.unwrap())(env, 16) < 0 {
        return null_mut();
    }
    let build = || -> Option<jobjectArray> {
        let object = (f.FindClass.unwrap())(env, c"java/lang/Object".as_ptr());
        e.ok()?;
        let result = (f.NewObjectArray.unwrap())(env, 3, object, null_mut());
        e.ok()?;
        let mime: Vec<u16> = mime.encode_utf16().collect();
        let mime = (f.NewString.unwrap())(env, mime.as_ptr(), mime.len() as i32);
        e.ok()?;
        (f.SetObjectArrayElement.unwrap())(env, result, 0, mime);
        e.ok()?;
        let boolean = (f.FindClass.unwrap())(env, c"java/lang/Boolean".as_ptr());
        e.ok()?;
        let value_of = (jni_platform_lookup!("java/lang/Boolean", f.GetStaticMethodID.unwrap()))(
            env,
            boolean,
            c"valueOf".as_ptr(),
            c"(Z)Ljava/lang/Boolean;".as_ptr(),
        );
        e.ok()?;
        let flag = (f.CallStaticObjectMethodA.unwrap())(
            env,
            boolean,
            value_of,
            [jvalue { z: adts as u8 }].as_ptr(),
        );
        e.ok()?;
        (f.SetObjectArrayElement.unwrap())(env, result, 1, flag);
        e.ok()?;
        let bytes = (f.FindClass.unwrap())(env, c"[B".as_ptr());
        e.ok()?;
        let configs = (f.NewObjectArray.unwrap())(env, csd.len() as i32, bytes, null_mut());
        e.ok()?;
        for (i, bytes) in csd.iter().enumerate() {
            let bytes = e.bytes(bytes)?;
            (f.SetObjectArrayElement.unwrap())(env, configs, i as i32, bytes);
            e.ok()?;
            (f.DeleteLocalRef.unwrap())(env, bytes);
        }
        (f.SetObjectArrayElement.unwrap())(env, result, 2, configs);
        e.ok()?;
        Some(result)
    };
    let result = build().unwrap_or(null_mut());
    (f.PopLocalFrame.unwrap())(env, result)
}

#[deny(unsafe_op_in_unsafe_fn)]
unsafe fn emit_pcm(
    env: *mut JNIEnv,
    host: jobject,
    write: jmethodID,
    pcm: &mut [u8],
) -> Option<()> {
    let length = i32::try_from(pcm.len()).ok()?;
    let f = unsafe { &**env };
    let buffer = unsafe {
        (f.NewDirectByteBuffer.unwrap())(env, pcm.as_mut_ptr().cast(), i64::from(length))
    };
    if buffer.is_null() {
        return None;
    }
    unsafe {
        (f.CallVoidMethodA.unwrap())(
            env,
            host,
            write,
            [jvalue { l: buffer }, jvalue { i: length }].as_ptr(),
        );
        SdkEnv(env, null_mut()).ok()
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_pcmFeed(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    packet: jlong,
    size: jint,
    sample: jint,
    codec: jobject,
    host: jobject,
) {
    if handle == 0 || packet == 0 || host.is_null() {
        return;
    }
    let e = SdkEnv(env, &raw mut (*(handle as *mut PlatformRenderer)).members);
    let f = &**env;
    if (f.PushLocalFrame.unwrap())(env, 16) < 0 {
        return;
    }
    let feed = || -> Option<()> {
        let plan = with_renderer(handle, |renderer| renderer.feed_plan(size, sample));
        let class = (f.GetObjectClass.unwrap())(env, host);
        e.ok()?;
        let result = e.method(
            class,
            jni_member!(
                method,
                "run/jianyun/coplay/media/AudioRenderer",
                c"pcmInputResult",
                c"(III)V"
            ),
        )?;
        let write = e.method(
            class,
            jni_member!(
                method,
                "run/jianyun/coplay/media/AudioRenderer",
                c"writePcm",
                c"(Ljava/nio/ByteBuffer;I)V"
            ),
        )?;
        let length = plan.length;
        let event = |event, value| -> Option<()> {
            (f.CallVoidMethodA.unwrap())(
                env,
                host,
                result,
                [
                    jvalue { i: event },
                    jvalue { i: length },
                    jvalue { i: value },
                ]
                .as_ptr(),
            );
            e.ok()
        };
        if matches!(plan.decoder, DecodePlan::IncompleteOpus) {
            return event(3, 0);
        }
        if matches!(
            plan.decoder,
            DecodePlan::EmptyAac | DecodePlan::Sdk { adts: true, .. }
        ) {
            if matches!(plan.decoder, DecodePlan::EmptyAac) {
                return Some(());
            }
            event(0, 0)?;
        }
        if let DecodePlan::Sdk {
            adts,
            rate,
            channels,
            timestamp,
        } = plan.decoder
        {
            if codec.is_null() {
                return event(1, 0);
            }
            event(2, 0)?;
            feed_decoder(
                e,
                adts,
                Payload {
                    packet,
                    offset: 12,
                    length,
                },
                rate,
                channels,
                timestamp,
                Decoder { codec, host },
            );
            return e.ok();
        }
        if matches!(plan.decoder, DecodePlan::Native { opus: true }) {
            event(2, 0)?;
        }
        let packet = super::packet::from_jni(packet);
        let Some(payload) = packet::bytes(&packet).get(12..12 + length as usize) else {
            return Some(());
        };
        let bytes = match with_renderer(handle, |renderer| renderer.decode(payload)) {
            Ok(bytes) => bytes as i32,
            Err(DecodeError::InvalidPacket) => -1,
            Err(DecodeError::SdkDecoderRequired) => -100,
        };
        with_pcm_buffer(handle, |pcm| {
            if matches!(plan.decoder, DecodePlan::Native { opus: true }) {
                event(4, bytes)?;
            }
            if bytes > 0 {
                emit_pcm(env, host, write, pcm.get_mut(..bytes as usize)?)?;
            }
            Some(())
        })
    };
    feed();
    (f.PopLocalFrame.unwrap())(env, null_mut());
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_pcmDrain(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    codec: jobject,
    info: jobject,
    host: jobject,
) {
    if handle == 0 || codec.is_null() || info.is_null() || host.is_null() {
        return;
    }
    let e = SdkEnv(env, &raw mut (*(handle as *mut PlatformRenderer)).members);
    let f = &**env;
    if (f.PushLocalFrame.unwrap())(env, 24) < 0 {
        return;
    }
    let drain = || -> Option<()> {
        let class = (f.GetObjectClass.unwrap())(env, host);
        e.ok()?;
        let running = e.method(
            class,
            jni_member!(
                method,
                "run/jianyun/coplay/media/AudioRenderer",
                c"decoderOutputRunning",
                c"()Z"
            ),
        )?;
        let format = e.method(
            class,
            jni_member!(
                method,
                "run/jianyun/coplay/media/AudioRenderer",
                c"decoderOutputFormat",
                c"(Landroid/media/MediaCodec;)V"
            ),
        )?;
        let output_size = e.method(
            class,
            jni_member!(
                method,
                "run/jianyun/coplay/media/AudioRenderer",
                c"decoderOutputSize",
                c"(I)V"
            ),
        )?;
        let write = e.method(
            class,
            jni_member!(
                method,
                "run/jianyun/coplay/media/AudioRenderer",
                c"writePcm",
                c"(Ljava/nio/ByteBuffer;I)V"
            ),
        )?;
        let class = (f.GetObjectClass.unwrap())(env, codec);
        e.ok()?;
        let dequeue = e.method(
            class,
            jni_member!(
                method,
                "android/media/MediaCodec",
                c"dequeueOutputBuffer",
                c"(Landroid/media/MediaCodec$BufferInfo;J)I"
            ),
        )?;
        let output = e.method(
            class,
            jni_member!(
                method,
                "android/media/MediaCodec",
                c"getOutputBuffer",
                c"(I)Ljava/nio/ByteBuffer;"
            ),
        )?;
        let release = e.method(
            class,
            jni_member!(
                method,
                "android/media/MediaCodec",
                c"releaseOutputBuffer",
                c"(IZ)V"
            ),
        )?;
        let class = (f.GetObjectClass.unwrap())(env, info);
        e.ok()?;
        let size_field = (*e.1).field(
            env,
            class,
            jni_member!(field, "android/media/MediaCodec$BufferInfo", c"size", c"I"),
        )?;
        e.ok()?;
        let offset_field = (*e.1).field(
            env,
            class,
            jni_member!(
                field,
                "android/media/MediaCodec$BufferInfo",
                c"offset",
                c"I"
            ),
        )?;
        e.ok()?;
        let flags_field = (*e.1).field(
            env,
            class,
            jni_member!(field, "android/media/MediaCodec$BufferInfo", c"flags", c"I"),
        )?;
        e.ok()?;
        loop {
            let active = (f.CallBooleanMethodA.unwrap())(env, host, running, null());
            e.ok()?;
            if active == 0 {
                return Some(());
            }
            if (f.PushLocalFrame.unwrap())(env, 16) < 0 {
                return None;
            }
            let step = || -> Option<bool> {
                let index = (f.CallIntMethodA.unwrap())(
                    env,
                    codec,
                    dequeue,
                    [jvalue { l: info }, jvalue { j: 0 }].as_ptr(),
                );
                e.ok()?;
                if index == -2 {
                    (f.CallVoidMethodA.unwrap())(env, host, format, [jvalue { l: codec }].as_ptr());
                    e.ok()?;
                    return Some(true);
                }
                if index < 0 {
                    return Some(false);
                }
                let size = (f.GetIntField.unwrap())(env, info, size_field);
                if size > 0 {
                    (f.CallVoidMethodA.unwrap())(
                        env,
                        host,
                        output_size,
                        [jvalue { i: size }].as_ptr(),
                    );
                    e.ok()?;
                }
                with_pcm_buffer(handle, |pcm| {
                    let copied = (|| -> Option<bool> {
                        if size <= 0 {
                            return Some(false);
                        }
                        let buffer = (f.CallObjectMethodA.unwrap())(
                            env,
                            codec,
                            output,
                            [jvalue { i: index }].as_ptr(),
                        );
                        e.ok()?;
                        if buffer.is_null() {
                            return Some(false);
                        }
                        let class = (f.GetObjectClass.unwrap())(env, buffer);
                        e.ok()?;
                        let position = e.method(
                            class,
                            jni_member!(
                                method,
                                "java/nio/Buffer",
                                c"position",
                                c"(I)Ljava/nio/Buffer;"
                            ),
                        )?;
                        let limit = e.method(
                            class,
                            jni_member!(
                                method,
                                "java/nio/Buffer",
                                c"limit",
                                c"(I)Ljava/nio/Buffer;"
                            ),
                        )?;
                        let offset = (f.GetIntField.unwrap())(env, info, offset_field);
                        let Some(end) = offset.checked_add(size).filter(|_| offset >= 0) else {
                            return Some(false);
                        };
                        (f.CallObjectMethodA.unwrap())(
                            env,
                            buffer,
                            position,
                            [jvalue { i: offset }].as_ptr(),
                        );
                        e.ok()?;
                        (f.CallObjectMethodA.unwrap())(
                            env,
                            buffer,
                            limit,
                            [jvalue { i: end }].as_ptr(),
                        );
                        e.ok()?;
                        if let Some((source, capacity)) =
                            crate::platform::jvm::Env(env).direct_buffer(buffer)
                        {
                            if end as usize > capacity {
                                return Some(false);
                            }
                            pcm.resize(size as usize, 0);
                            std::ptr::copy_nonoverlapping(
                                source.add(offset as usize),
                                pcm.as_mut_ptr(),
                                size as usize,
                            );
                            (f.CallObjectMethodA.unwrap())(
                                env,
                                buffer,
                                position,
                                [jvalue { i: end }].as_ptr(),
                            );
                            e.ok()?;
                        } else {
                            let bytes = (f.NewByteArray.unwrap())(env, size);
                            e.ok()?;
                            let get = e.method(
                                class,
                                jni_member!(
                                    method,
                                    "java/nio/ByteBuffer",
                                    c"get",
                                    c"([B)Ljava/nio/ByteBuffer;"
                                ),
                            )?;
                            (f.CallObjectMethodA.unwrap())(
                                env,
                                buffer,
                                get,
                                [jvalue { l: bytes }].as_ptr(),
                            );
                            e.ok()?;
                            pcm.resize(size as usize, 0);
                            (f.GetByteArrayRegion.unwrap())(
                                env,
                                bytes,
                                0,
                                size,
                                pcm.as_mut_ptr().cast(),
                            );
                            e.ok()?;
                        }
                        Some(true)
                    })();
                    let failure = (f.ExceptionOccurred.unwrap())(env);
                    if !failure.is_null() {
                        (f.ExceptionClear.unwrap())(env);
                    }
                    (f.CallVoidMethodA.unwrap())(
                        env,
                        codec,
                        release,
                        [jvalue { i: index }, jvalue { z: 0 }].as_ptr(),
                    );
                    e.ok()?;
                    if !failure.is_null() {
                        (f.Throw.unwrap())(env, failure);
                        return None;
                    }
                    if copied? {
                        emit_pcm(env, host, write, pcm)?;
                    }
                    Some((f.GetIntField.unwrap())(env, info, flags_field) & 4 == 0)
                })
            };
            let next = step();
            (f.PopLocalFrame.unwrap())(env, null_mut());
            if !next? {
                return Some(());
            }
        }
    };
    drain();
    (f.PopLocalFrame.unwrap())(env, null_mut());
}
