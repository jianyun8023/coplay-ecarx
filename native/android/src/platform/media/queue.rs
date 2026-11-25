//! Queue waits, JNI handles and Java array publication; queue state stays in the audio owner.
use crate::platform::jvm::Env;
use carplay_core::media::audio::queue::{
    AudioPacket, QueueEvent, QueueNotification, QueueOwner, QueueStats,
};
use carplay_core::media::packet::{Packet, PacketHandle};
use jni_sys::{jboolean, jclass, jint, jlong, jlongArray, JNIEnv};
use std::sync::{Arc, Condvar};

struct QueueHandle {
    core: Arc<QueueOwner>,
    ready: Arc<Condvar>,
}

impl QueueHandle {
    fn new(clock_rate: i64, media: bool) -> Arc<Self> {
        let ready = Arc::new(Condvar::new());
        let notify = ready.clone();
        Arc::new(Self {
            core: QueueOwner::with_notify(
                clock_rate,
                media,
                move |notification| match notification {
                    QueueNotification::PacketAvailable => notify.notify_one(),
                    QueueNotification::Closed => notify.notify_all(),
                },
            ),
            ready,
        })
    }

    fn poll(&self, timeout_ms: i64) -> Option<AudioPacket> {
        let state = self.core.lock();
        let mut state = if timeout_ms > 0 && state.should_wait() {
            self.ready
                .wait_timeout_while(
                    state,
                    std::time::Duration::from_millis(timeout_ms as u64),
                    |state| state.should_wait(),
                )
                .unwrap()
                .0
        } else {
            state
        };
        state.poll()
    }
}

pub(super) fn event_values(event: QueueEvent) -> [i64; 3] {
    match event {
        QueueEvent::Recovered { removed, size } => [1, removed, size],
        QueueEvent::Full { count, warned } => [2, count, i64::from(warned)],
    }
}

fn stats_values(stats: QueueStats) -> [i64; 5] {
    [
        stats.received as i64,
        stats.dropped as i64,
        stats.dropped_total as i64,
        stats.last_arrival,
        stats.max_gap_ms,
    ]
}

/// The caller must own a queue reference for the duration of the borrow.
unsafe fn owner<'a>(handle: jlong) -> Option<&'a QueueHandle> {
    (handle != 0).then(|| &*(handle as *const QueueHandle))
}

/// A retained reference transferred by Kotlin's lifetime monitor (also consumed by a route).
pub(super) unsafe fn consume_reference(handle: jlong) -> Option<Arc<QueueOwner>> {
    // Routes retain the same core and its notification callback, without depending on the waiter.
    (handle != 0).then(|| Arc::from_raw(handle as *const QueueHandle).core.clone())
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_audioQueueCreate(
    _env: *mut JNIEnv,
    _class: jclass,
    clock_rate: jint,
    media: jboolean,
) -> jlong {
    if clock_rate <= 0 {
        return 0;
    }
    Arc::into_raw(QueueHandle::new(clock_rate as i64, media != 0)) as jlong
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_audioQueueRetain(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) -> jlong {
    if handle != 0 {
        Arc::increment_strong_count(handle as *const QueueHandle);
    }
    handle
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_audioQueueRelease(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) {
    drop(consume_reference(handle));
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_audioQueuePush(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    packet: jlong,
    sample: jint,
    arrived_ns: jlong,
) -> jint {
    if packet == 0 {
        return 0;
    }
    let packet = AudioPacket::from_handle(
        PacketHandle::from_ptr(packet as *mut Packet),
        sample as u32,
        arrived_ns,
    );
    let Some(owner) = owner(handle) else { return 0 };
    let result = owner.core.push(packet);
    ((result.recovered as i32) << 1) | result.accepted as i32
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_audioQueuePoll(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    out: jlongArray,
    timeout_ms: jlong,
) -> jlong {
    let len = Env(env).array_len(out);
    if len < 2 {
        return 0;
    }
    let Some(owner) = owner(handle) else { return 0 };
    let Some(packet) = owner.poll(timeout_ms) else {
        return 0;
    };
    let values = [
        packet.sample as i64,
        packet.arrived_ns,
        packet.size() as i64,
    ];
    ((**env).SetLongArrayRegion.unwrap())(env, out, 0, len.min(3) as i32, values.as_ptr());
    if ((**env).ExceptionCheck.unwrap())(env) != 0 {
        return 0;
    }
    packet.into_handle().as_ptr() as jlong
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_audioQueueEvent(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    out: jlongArray,
) -> jboolean {
    if Env(env).array_len(out) < 3 {
        return 0;
    }
    let Some(event) = owner(handle).and_then(|o| o.core.event()) else {
        return 0;
    };
    let values = event_values(event);
    ((**env).SetLongArrayRegion.unwrap())(env, out, 0, 3, values.as_ptr());
    (((**env).ExceptionCheck.unwrap())(env) == 0) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_audioQueueStats(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    out: jlongArray,
    reset: jboolean,
) {
    if Env(env).array_len(out) < 5 {
        return;
    }
    let Some(owner) = owner(handle) else { return };
    owner.core.report_stats(|state| {
        let values = stats_values(state);
        ((**env).SetLongArrayRegion.unwrap())(env, out, 0, 5, values.as_ptr());
        ((**env).ExceptionCheck.unwrap())(env) == 0 && reset != 0
    });
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_audioQueueSize(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) -> jint {
    owner(handle).map_or(0, |o| o.core.size() as jint)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_audioQueuePending(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    dropped: jlongArray,
) -> jlong {
    let Some(owner) = owner(handle) else { return 0 };
    owner.core.pending_frames(|dropped_total| {
        if !dropped.is_null() && Env(env).array_len(dropped) >= 1 {
            let value = dropped_total as i64;
            ((**env).SetLongArrayRegion.unwrap())(env, dropped, 0, 1, &value);
            if ((**env).ExceptionCheck.unwrap())(env) != 0 {
                return false;
            }
        }
        true
    })
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_audioQueueArrivals(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    since_ns: jlong,
    now_ns: jlong,
    sample_rate: jint,
) -> f64 {
    if sample_rate <= 0 {
        return 0.0;
    }
    owner(handle).map_or(0.0, |o| {
        o.core
            .arrived_frame_ns(since_ns, now_ns, sample_rate as i64)
    })
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_audioQueueDestroy(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    stats: jlongArray,
) {
    if let Some(owner) = consume_reference(handle) {
        let row = stats_values(owner.close());
        if !stats.is_null() && Env(env).array_len(stats) >= 5 {
            ((**env).SetLongArrayRegion.unwrap())(env, stats, 0, 5, row.as_ptr());
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use carplay_core::media::audio::route::{AudioRoute, Delivery};
    use carplay_core::media::packet::{self, Pool};
    use std::sync::mpsc;
    use std::time::Duration;

    fn frame(pool: &Arc<Pool>, sample: u32, arrived_ns: i64) -> AudioPacket {
        let mut writer = pool.writer(13);
        unsafe {
            std::ptr::write_bytes(writer.as_mut_ptr(), 0, 13);
            AudioPacket::from_handle(writer.finish(13).into_handle(), sample, arrived_ns)
        }
    }

    #[test]
    fn close_wakes_all_waiters_and_retains_the_core_until_the_workers_return() {
        let queue = QueueHandle::new(48_000, true);
        let weak = Arc::downgrade(&queue.core);
        let (ready_tx, ready_rx) = mpsc::channel();
        let (done_tx, done_rx) = mpsc::channel();
        let mut workers = Vec::new();
        for _ in 0..2 {
            let reader = queue.clone();
            let ready = ready_tx.clone();
            let done = done_tx.clone();
            workers.push(std::thread::spawn(move || {
                let state = reader.core.lock();
                // Signal while holding the predicate's lock: close cannot acquire it until
                // this worker atomically releases it to wait, so the test cannot miss the wake.
                ready.send(()).unwrap();
                let (mut state, timeout) = reader
                    .ready
                    .wait_timeout_while(state, Duration::from_secs(60), |s| s.should_wait())
                    .unwrap();
                assert!(!timeout.timed_out());
                assert!(state.poll().is_none());
                drop(state);
                assert!(reader.poll(60_000).is_none());
                done.send(()).unwrap();
            }));
        }
        for _ in 0..2 {
            ready_rx.recv_timeout(Duration::from_secs(5)).unwrap();
        }
        assert_eq!(stats_values(queue.core.close()), [0; 5]);
        drop(queue);
        for _ in 0..2 {
            done_rx.recv_timeout(Duration::from_secs(5)).unwrap();
        }
        for worker in workers {
            worker.join().unwrap();
        }
        assert!(weak.upgrade().is_none());
    }

    #[test]
    fn retained_route_push_wakes_the_platform_waiter_and_close_rejects_late_packets() {
        let pool = Pool::new();
        let queue = QueueHandle::new(48_000, false);
        let weak_core = Arc::downgrade(&queue.core);
        let weak_ready = Arc::downgrade(&queue.ready);
        let route = AudioRoute::new(48_000, true);
        let handle = Arc::into_raw(queue.clone()) as jlong;
        route.set_queue(unsafe { consume_reference(handle) });
        let reader = queue.clone();
        let (ready_tx, ready_rx) = mpsc::channel();
        let (done_tx, done_rx) = mpsc::channel();
        let worker = std::thread::spawn(move || {
            let state = reader.core.lock();
            ready_tx.send(()).unwrap();
            let (mut state, timeout) = reader
                .ready
                .wait_timeout_while(state, Duration::from_secs(60), |s| s.should_wait())
                .unwrap();
            assert!(!timeout.timed_out());
            let packet = state.poll().unwrap();
            assert_eq!(
                (packet.sample, packet.arrived_ns, packet.size()),
                (7, 20_000_000, 13)
            );
            drop(packet);
            done_tx.send(()).unwrap();
        });
        ready_rx.recv_timeout(Duration::from_secs(5)).unwrap();
        assert!(matches!(
            route.deliver(frame(&pool, 7, 20_000_000)),
            Delivery::Queued(_)
        ));
        done_rx.recv_timeout(Duration::from_secs(5)).unwrap();
        worker.join().unwrap();
        assert_eq!(pool.outstanding(), 0);
        assert!(queue.poll(0).is_none());
        assert!(queue.poll(-1).is_none());
        assert!(queue.poll(1).is_none());
        assert_eq!(stats_values(queue.core.close()), [1, 0, 0, 20_000_000, 0]);
        drop(queue);
        assert!(weak_core.upgrade().is_some());
        assert!(weak_ready.upgrade().is_some());
        assert!(matches!(
            route.deliver(frame(&pool, 8, 30_000_000)),
            Delivery::Queued(_)
        ));
        assert_eq!(pool.outstanding(), 0);
        route.set_queue(None);
        assert!(weak_core.upgrade().is_none());
        assert!(weak_ready.upgrade().is_none());
    }

    #[test]
    fn jni_events_poll_stats_and_close_preserve_the_java_array_layouts() {
        use super::{
            Java_run_jianyun_coplay_airplay_NativeMedia_audioQueueCreate as create,
            Java_run_jianyun_coplay_airplay_NativeMedia_audioQueueDestroy as destroy,
            Java_run_jianyun_coplay_airplay_NativeMedia_audioQueueEvent as event,
            Java_run_jianyun_coplay_airplay_NativeMedia_audioQueuePoll as poll,
            Java_run_jianyun_coplay_airplay_NativeMedia_audioQueuePush as push,
            Java_run_jianyun_coplay_airplay_NativeMedia_audioQueueRelease as release,
            Java_run_jianyun_coplay_airplay_NativeMedia_audioQueueRetain as retain,
            Java_run_jianyun_coplay_airplay_NativeMedia_audioQueueStats as stats,
        };
        unsafe extern "system" fn array_len(_env: *mut JNIEnv, array: jni_sys::jarray) -> jint {
            (*(array as *const Vec<i64>)).len() as jint
        }
        unsafe extern "system" fn write_array(
            _env: *mut JNIEnv,
            array: jlongArray,
            offset: jint,
            length: jint,
            input: *const i64,
        ) {
            let values = &mut *(array as *mut Vec<i64>);
            values[offset as usize..(offset + length) as usize]
                .copy_from_slice(std::slice::from_raw_parts(input, length as usize));
        }
        unsafe extern "system" fn exception_check(_env: *mut JNIEnv) -> jboolean {
            0
        }
        let pool = Pool::new();
        unsafe {
            let mut functions: jni_sys::JNINativeInterface_ = std::mem::zeroed();
            functions.GetArrayLength = Some(array_len);
            functions.SetLongArrayRegion = Some(write_array);
            functions.ExceptionCheck = Some(exception_check);
            let mut env = &functions as JNIEnv;
            let class = std::ptr::null_mut();
            let mut row = vec![-99i64; 6];
            let out = &mut row as *mut Vec<i64> as jlongArray;
            let queue = create(&mut env, class, 48_000, 1);
            for i in 0..151 {
                let packet = frame(&pool, i * 1024, 100_000_000);
                assert_eq!(
                    push(
                        &mut env,
                        class,
                        queue,
                        packet.into_handle().as_ptr() as jlong,
                        (i * 1024) as jint,
                        100_000_000
                    ),
                    1
                );
            }
            let packet = frame(&pool, 151 * 1024, 1_600_000_000);
            assert_eq!(
                push(
                    &mut env,
                    class,
                    queue,
                    packet.into_handle().as_ptr() as jlong,
                    151 * 1024,
                    1_600_000_000
                ),
                257
            );
            assert_eq!(event(&mut env, class, queue, out), 1);
            assert_eq!(row, [1, 128, 24, -99, -99, -99]);
            assert_eq!(event(&mut env, class, queue, out), 0);
            stats(&mut env, class, queue, out, 0);
            assert_eq!(row, [152, 128, 128, 1_600_000_000, 1500, -99]);

            let consumer = retain(&mut env, class, queue);
            let mut short = vec![-99i64; 2];
            let short_out = &mut short as *mut Vec<i64> as jlongArray;
            let packet = poll(&mut env, class, consumer, short_out, 60_000);
            assert_ne!(packet, 0);
            assert_eq!(short, [128 * 1024, 100_000_000]);
            packet::release(PacketHandle::from_ptr(packet as *mut Packet));
            row.fill(-99);
            let packet = poll(&mut env, class, consumer, out, 0);
            assert_ne!(packet, 0);
            assert_eq!(row, [129 * 1024, 100_000_000, 13, -99, -99, -99]);
            packet::release(PacketHandle::from_ptr(packet as *mut Packet));
            stats(&mut env, class, queue, out, 1);
            assert_eq!(row, [152, 128, 128, 1_600_000_000, 1500, -99]);
            destroy(&mut env, class, queue, out);
            assert_eq!(row, [0, 0, 128, 1_600_000_000, 0, -99]);
            assert!(owner(consumer).unwrap().poll(60_000).is_none());
            release(&mut env, class, consumer);
            assert_eq!(pool.outstanding(), 0);

            let queue = create(&mut env, class, 48_000, 0);
            for i in 0..198 {
                owner(queue).unwrap().core.push(frame(&pool, i, 10_000_000));
            }
            // A short array must not consume the pending event.
            assert_eq!(event(&mut env, class, queue, short_out), 0);
            for count in 1..=5 {
                row.fill(-99);
                assert_eq!(event(&mut env, class, queue, out), 1);
                assert_eq!(row, [2, count, (count == 1) as i64, -99, -99, -99]);
            }
            assert_eq!(event(&mut env, class, queue, out), 0);
            while owner(queue).unwrap().poll(0).is_some() {}
            for i in 0..193 {
                owner(queue).unwrap().core.push(frame(&pool, i, 30_000_000));
            }
            assert_eq!(event(&mut env, class, queue, out), 1);
            assert_eq!(row, [2, 0, 1, -99, -99, -99]);
            destroy(&mut env, class, queue, out);
            assert_eq!(row, [391, 7, 7, 30_000_000, 20, -99]);
            assert_eq!(pool.outstanding(), 0);
        }
    }
}
