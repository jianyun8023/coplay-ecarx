//! One CarPlay RTP audio stream (Kotlin's `AudioStream`): a 12-byte RTP header, ciphertext, a
//! 16-byte tag and an 8-byte little-endian nonce per datagram; the header's timestamp and SSRC are
//! the associated data. Datagrams arrive in batches through recvmmsg and are opened in place, so the
//! packet Kotlin receives is the plain RTP packet.

use super::{queue, route};
use crate::media::audio::{
    receiver::{Event, Receiver},
    route::AudioRoute,
};
use crate::media::packet::{PacketWriter, Pool};
use crate::media::stats::{ReceiveStats, VideoInputSnapshot, SESSION_REPORT_INTERVAL_NS};
use crate::media::video::receiver::{
    self as video, Event as VideoEvent, ReceiveError, Receiver as VideoReceiver, HEADER_LEN,
};
use crate::platform::jvm::Env;
use crate::platform::media::stats::{clock, SystemClock};
use crate::platform::stream::{self, recv_exact, Callbacks, Control};
use crate::protocols::crypto::StreamKey;
use jni_sys::{jbyteArray, jclass, jint, jlong, jobject, JNIEnv};
use std::sync::Arc;

const DATAGRAM_BYTES: usize = 4096;
const BATCH: usize = 8;
/// android.os.Process.THREAD_PRIORITY_AUDIO: default-priority audio threads wait behind the head
/// unit's 360° camera (#737).
const THREAD_PRIORITY_AUDIO: jint = -16;

/// The eight input counters occupy slots 4..12 of NativeMedia.pipeTakeStats's JNI output.
pub(super) fn input_stats_values(input: VideoInputSnapshot) -> [i64; 8] {
    [
        input.received,
        input.bytes,
        input.active_max_gap,
        input.idle_gaps,
        input.idle_max_gap,
        input.touch_samples,
        input.touch_total_ns,
        input.touch_max_ns,
    ]
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_startAudio(
    env: *mut JNIEnv,
    _class: jclass,
    fd: jint,
    key: jbyteArray,
    stream_type: jint,
    callbacks: jobject,
    route_handle: jlong,
) -> jlong {
    let e = Env(env);
    let mut key_bytes = [0u8; 32];
    if fd < 0 || e.array_len(key) != 32 || !e.read_array(key, 0, &mut key_bytes) {
        return 0;
    }
    let Some(stream_key) = StreamKey::new(&key_bytes) else {
        return 0;
    };
    let Some(callbacks) = Callbacks::new(e, callbacks) else {
        return 0;
    };
    let Some(route) = route::retain(route_handle) else {
        return 0;
    };
    let capture_wire = route.capture_wire();
    let control = Control::new(fd);
    stream::spawn(
        e,
        "airplay-audio-rx",
        control,
        callbacks,
        move |env, control, callbacks| {
            env.set_thread_priority(THREAD_PRIORITY_AUDIO);
            receive(
                env,
                control,
                callbacks,
                stream_key,
                stream_type,
                route,
                capture_wire,
            )
        },
    )
}

struct Batch {
    packets: Vec<Option<PacketWriter>>,
    iovecs: Vec<libc::iovec>,
    headers: Vec<libc::mmsghdr>,
}

impl Batch {
    fn new() -> Batch {
        Batch {
            packets: (0..BATCH).map(|_| None).collect(),
            iovecs: vec![
                libc::iovec {
                    iov_base: std::ptr::null_mut(),
                    iov_len: 0
                };
                BATCH
            ],
            headers: (0..BATCH).map(|_| unsafe { std::mem::zeroed() }).collect(),
        }
    }

    /// Refills every slot whose packet was handed on, and points the message headers at them.
    fn arm(&mut self, pool: &std::sync::Arc<Pool>) {
        for i in 0..BATCH {
            let packet = self.packets[i].get_or_insert_with(|| pool.writer(DATAGRAM_BYTES));
            self.iovecs[i] = libc::iovec {
                iov_base: packet.as_mut_ptr() as *mut _,
                iov_len: packet.capacity(),
            };
            let header = &mut self.headers[i];
            *header = unsafe { std::mem::zeroed() };
            header.msg_hdr.msg_iov = &mut self.iovecs[i];
            header.msg_hdr.msg_iovlen = 1;
        }
    }

    fn recycle(&mut self) {
        for slot in self.packets.iter_mut() {
            if let Some(packet) = slot.take() {
                packet.recycle();
            }
        }
    }
}

enum Wait {
    Readable,
    Stopped,
    Failed(std::io::Error),
}

fn wait(fd: i32, control: &Control) -> Wait {
    let mut fds = [
        libc::pollfd {
            fd,
            events: libc::POLLIN,
            revents: 0,
        },
        libc::pollfd {
            fd: control.wake_fd(),
            events: libc::POLLIN,
            revents: 0,
        },
    ];
    loop {
        if control.closed() {
            return Wait::Stopped;
        }
        let n = unsafe { libc::poll(fds.as_mut_ptr(), 2, -1) };
        if n < 0 {
            let error = std::io::Error::last_os_error();
            if error.kind() == std::io::ErrorKind::Interrupted {
                continue;
            }
            return Wait::Failed(error);
        }
        if control.closed() || fds[1].revents != 0 {
            return Wait::Stopped;
        }
        if fds[0].revents & (libc::POLLERR | libc::POLLNVAL) != 0
            && fds[0].revents & libc::POLLIN == 0
        {
            return Wait::Failed(std::io::Error::other("socket error"));
        }
        return Wait::Readable;
    }
}

fn receive(
    env: Env,
    control: &Control,
    callbacks: &Callbacks,
    key: StreamKey,
    stream_type: i32,
    route: Arc<AudioRoute>,
    capture_wire: bool,
) {
    let Some(fd) = control.socket() else { return };
    let pool = Pool::new();
    let mut stats = ReceiveStats::new(
        format!("audio type={stream_type}"),
        SESSION_REPORT_INTERVAL_NS,
        SystemClock,
    );
    let extra = |pool: &Pool| format!(" impl=rust pooled={}", pool.outstanding());
    let mut batch = Batch::new();
    let mut receiver = Receiver::new(&key, stream_type, &route, capture_wire);
    let failure: Option<String> = 'receive: loop {
        stats.reading();
        match wait(fd, control) {
            Wait::Readable => {}
            Wait::Stopped => break None,
            Wait::Failed(error) => break Some(format!("IOException: {error}")),
        }
        batch.arm(&pool);
        let count = unsafe {
            libc::recvmmsg(
                fd,
                batch.headers.as_mut_ptr(),
                BATCH as _,
                libc::MSG_DONTWAIT as _,
                std::ptr::null_mut(),
            )
        };
        if count < 0 {
            let error = std::io::Error::last_os_error();
            match error.kind() {
                std::io::ErrorKind::WouldBlock | std::io::ErrorKind::Interrupted => continue,
                // As the Kotlin receiver did, a failed receive is skipped unless the stream is closing.
                _ if control.closed() => break None,
                _ => continue,
            }
        }
        let arrival = clock(libc::CLOCK_MONOTONIC);
        for i in 0..count as usize {
            if i > 0 {
                stats.reading();
            }
            let length = batch.headers[i].msg_len as usize;
            // recvmmsg initialized this prefix and has returned before the writer is consumed.
            let packet = unsafe { batch.packets[i].take().unwrap().finish(length) };
            receiver.process(packet, &mut stats, |event| match event {
                Event::Log { level, message } => callbacks.log(env, level, message),
                Event::Wire {
                    wire,
                    plain,
                    sample,
                    status,
                } => {
                    callbacks.audio_wire(env, wire, plain, sample, status);
                }
                Event::Started(sample) => callbacks.audio_started(env, sample),
                Event::Clock(hz) => callbacks.audio_clock(env, hz),
                Event::Packet(packet) => {
                    let size = packet.size();
                    let sample = packet.sample;
                    callbacks.packet(
                        env,
                        packet.into_handle().as_ptr() as jlong,
                        size,
                        0,
                        sample as i64,
                        arrival,
                    );
                }
                Event::Queue(event) => callbacks.audio_queue_event(env, queue::event_values(event)),
            });
            if let Some(line) = stats.processed(&|| extra(&pool)) {
                callbacks.report(env, &line);
            }
            if control.closed() {
                break 'receive None;
            }
        }
    };
    batch.recycle();
    if let Some(line) = stats.flush(true, &|| extra(&pool)) {
        callbacks.report(env, &line);
    }
    if !control.closed() {
        callbacks.ended(env, failure.as_deref());
    }
}

// Screen receiver: the core owns framing/decryption; this adapter owns FD and callback lifetimes.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_startVideo(
    env: *mut JNIEnv,
    _class: jclass,
    fd: jint,
    key: jbyteArray,
    callbacks: jobject,
    route: jlong,
) -> jlong {
    let e = Env(env);
    let mut key_bytes = [0u8; 32];
    if fd < 0 || e.array_len(key) != 32 || !e.read_array(key, 0, &mut key_bytes) {
        return 0;
    }
    let Some(stream_key) = StreamKey::new(&key_bytes) else {
        return 0;
    };
    let Some(callbacks) = Callbacks::new(e, callbacks) else {
        return 0;
    };
    let control = Control::new(fd);
    #[cfg(target_os = "android")]
    let route = super::vpipe::retain_route(route);
    #[cfg(not(target_os = "android"))]
    let _ = route;
    stream::spawn(
        e,
        "airplay-screen",
        control,
        callbacks,
        move |env, control, callbacks| {
            receive_video(
                env,
                control,
                callbacks,
                stream_key,
                #[cfg(target_os = "android")]
                route,
            )
        },
    )
}

fn receive_video(
    env: Env,
    control: &Control,
    callbacks: &Callbacks,
    key: StreamKey,
    #[cfg(target_os = "android")] route: Option<
        std::sync::Arc<crate::media::video::vpipe::Route<super::vpipe::Pipe>>,
    >,
) {
    let Some(fd) = control.socket() else { return };
    let pool = Pool::new();
    let mut stats = ReceiveStats::new("video".into(), SESSION_REPORT_INTERVAL_NS, SystemClock);
    let extra = |pool: &Pool| format!(" impl=rust pooled={}", pool.outstanding());
    let mut header = [0u8; HEADER_LEN];
    let mut receiver = VideoReceiver::new(key);
    let failure: Option<String> = loop {
        if control.closed() {
            break None;
        }
        stats.reading();
        match recv_exact(fd, header.as_mut_ptr(), HEADER_LEN) {
            Ok(true) => {}
            Ok(false) => break None,
            Err(error) => break Some(format!("IOException: {error}")),
        }
        let Some(body_size) = video::body_size(&header) else {
            break None;
        };
        let mut writer = pool.writer(body_size);
        let packet = match recv_exact(fd, writer.as_mut_ptr(), body_size) {
            // recv_exact returned only after initializing the entire requested body.
            Ok(true) => unsafe { writer.finish(body_size) },
            Ok(false) => {
                writer.recycle();
                break None;
            }
            Err(error) => {
                writer.recycle();
                break Some(format!("IOException: {error}"));
            }
        };
        let arrival = clock(libc::CLOCK_MONOTONIC);
        if let Err(error) = receiver.process(&header, packet, &mut stats, |event| match event {
            VideoEvent::Receiving => callbacks.receiving(env),
            VideoEvent::Log { level, message } => callbacks.log(env, level, message),
            VideoEvent::Frame {
                handle,
                size,
                flags,
                sender,
            } => {
                #[cfg(target_os = "android")]
                let delivered = route.as_ref().is_some_and(|route| unsafe {
                    route.deliver(handle, |target, handle| {
                        super::vpipe::submit(target, handle, size, flags, sender, arrival);
                    })
                });
                #[cfg(not(target_os = "android"))]
                let delivered = false;
                if !delivered {
                    callbacks.packet(env, handle.as_ptr() as jlong, size, flags, sender, arrival);
                }
            }
            VideoEvent::Configuration(bytes) => callbacks.config(env, bytes),
        }) {
            break Some(match error {
                ReceiveError::Authentication => {
                    "AEADBadTagException: video frame did not open".into()
                }
            });
        }
        if let Some(line) = stats.processed(&|| extra(&pool)) {
            callbacks.report(env, &line);
        }
    };
    if let Some(line) = stats.flush(true, &|| extra(&pool)) {
        callbacks.report(env, &line);
    }
    if !control.closed() {
        callbacks.ended(env, failure.as_deref());
    }
}
