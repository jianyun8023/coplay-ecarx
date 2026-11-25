//! Compressed audio ownership, sustained RTP backlog recovery and arrival-weighted clock input.
use crate::media::packet::{self, PacketHandle};
use std::collections::VecDeque;
use std::sync::{Mutex, MutexGuard};

pub struct AudioPacket {
    pub(crate) handle: PacketHandle,
    pub sample: u32,
    pub arrived_ns: i64,
}

impl AudioPacket {
    /// Takes one retained packet reference; dropping this value releases that reference.
    ///
    /// # Safety
    /// `handle` must be non-null and own a live reference transferred exclusively to this
    /// value. The caller must not release that reference or mutate its packet afterward.
    pub unsafe fn from_handle(handle: PacketHandle, sample: u32, arrived_ns: i64) -> Self {
        Self {
            handle,
            sample,
            arrived_ns,
        }
    }

    pub fn size(&self) -> usize {
        unsafe { packet::size(self.handle) }
    }
    /// Retains a new reference which the caller must release exactly once.
    pub(crate) fn share(&self) -> PacketHandle {
        unsafe {
            packet::retain(self.handle);
        }
        self.handle
    }
    /// Transfers this owned reference without retaining or releasing it.
    pub fn into_handle(self) -> PacketHandle {
        let handle = self.handle;
        std::mem::forget(self);
        handle
    }
}

impl Drop for AudioPacket {
    fn drop(&mut self) {
        unsafe {
            packet::release(self.handle);
        }
    }
}

pub struct AudioQueue {
    packets: VecDeque<AudioPacket>,
    clock_rate: i64,
    media: bool,
    newest: u32,
    congestion_since: Option<i64>,
    recovering: bool,
}

impl AudioQueue {
    pub fn new(clock_rate: i64, media: bool) -> Self {
        Self {
            packets: Default::default(),
            clock_rate,
            media,
            newest: 0,
            congestion_since: None,
            recovering: false,
        }
    }

    pub fn pending_frames(&self) -> i64 {
        if !self.media {
            return 0;
        }
        self.packets
            .front()
            .map(|p| self.newest.wrapping_sub(p.sample) as i64)
            .filter(|&frames| frames <= self.clock_rate * 16)
            .unwrap_or(0)
    }

    fn recover(&mut self, now_ns: i64) -> usize {
        let delay_ns = self.pending_frames() * 1_000_000_000 / self.clock_rate;
        if !self.recovering {
            if delay_ns <= 1_500_000_000 {
                self.congestion_since = None;
                return 0;
            }
            let Some(since) = self.congestion_since else {
                self.congestion_since = Some(now_ns);
                return 0;
            };
            if now_ns - since < 1_500_000_000 {
                return 0;
            }
            self.recovering = true;
        }
        if delay_ns <= 200_000_000 {
            self.recovering = false;
            self.congestion_since = None;
            return 0;
        }
        let mut removed = 0;
        while !self.packets.is_empty()
            && self.pending_frames() * 1_000_000_000 / self.clock_rate > 500_000_000
        {
            self.packets.pop_front();
            removed += 1;
        }
        removed
    }

    /// Consumes the packet on every path. Returns (accepted, recovered stale packets).
    pub fn push(&mut self, packet: AudioPacket) -> (bool, usize) {
        self.newest = packet.sample;
        let removed = if self.media {
            self.recover(packet.arrived_ns)
        } else {
            0
        };
        if self.packets.len() >= 192 {
            return (false, removed);
        }
        self.packets.push_back(packet);
        (true, removed)
    }

    pub fn arrived_frame_ns(&self, since_ns: i64, now_ns: i64, sample_rate: i64) -> f64 {
        let mut frame_ns = 0.0;
        let mut previous = None;
        for packet in &self.packets {
            if let Some(previous) = previous {
                let frames = packet.sample.wrapping_sub(previous) as i64;
                if packet.arrived_ns > since_ns && frames <= self.clock_rate {
                    frame_ns += frames as f64 * sample_rate as f64 / self.clock_rate as f64
                        * (now_ns - packet.arrived_ns) as f64;
                }
            }
            previous = Some(packet.sample);
        }
        frame_ns
    }
}

/// One queue shared by its producer, route and worker. Notifications run after releasing the
/// queue lock; the platform coordinates waiting and keeps the worker's retained reference alive.
pub struct QueueOwner {
    state: Mutex<QueueState>,
    notify: Box<dyn Fn(QueueNotification) + Send + Sync>,
}

#[derive(Debug, PartialEq, Eq)]
pub enum QueueNotification {
    PacketAvailable,
    Closed,
}

#[derive(Debug, PartialEq, Eq)]
pub enum QueueEvent {
    Recovered { removed: i64, size: i64 },
    Full { count: i64, warned: bool },
}

pub struct QueueState {
    queue: AudioQueue,
    closed: bool,
    received: i32,
    dropped: i32,
    dropped_total: i32,
    last_arrival: i64,
    max_gap_ms: i64,
    recovery_reports: i32,
    full_reports: i32,
    full_logged: bool,
    events: VecDeque<QueueEvent>,
}

impl QueueState {
    pub fn should_wait(&self) -> bool {
        !self.closed && self.queue.packets.is_empty()
    }

    /// Non-blocking dequeue, with the empty-queue transition under the caller's queue lock.
    pub fn poll(&mut self) -> Option<AudioPacket> {
        let packet = self.queue.packets.pop_front();
        if packet.is_some() && self.queue.packets.is_empty() {
            self.full_logged = false;
        }
        packet
    }
}

/// Admission and stale packet recovery from one enqueue attempt.
#[derive(Debug, PartialEq, Eq)]
pub struct QueuePush {
    pub accepted: bool,
    pub recovered: usize,
}

/// A snapshot taken under the queue lock, also used for the final close statistics.
#[derive(Debug, PartialEq, Eq)]
pub struct QueueStats {
    pub received: i32,
    pub dropped: i32,
    pub dropped_total: i32,
    pub last_arrival: i64,
    pub max_gap_ms: i64,
}

impl QueueOwner {
    pub fn new(clock_rate: i64, media: bool) -> std::sync::Arc<Self> {
        Self::with_notify(clock_rate, media, |_| {})
    }

    pub fn with_notify(
        clock_rate: i64,
        media: bool,
        notify: impl Fn(QueueNotification) + Send + Sync + 'static,
    ) -> std::sync::Arc<Self> {
        std::sync::Arc::new(Self {
            state: Mutex::new(QueueState {
                queue: AudioQueue::new(clock_rate, media),
                closed: false,
                received: 0,
                dropped: 0,
                dropped_total: 0,
                last_arrival: 0,
                max_gap_ms: 0,
                recovery_reports: 0,
                full_reports: 0,
                full_logged: false,
                events: VecDeque::new(),
            }),
            notify: Box::new(notify),
        })
    }

    /// Consumes the packet, including after close and when the bounded queue is full.
    pub fn push(&self, packet: AudioPacket) -> QueuePush {
        let mut state = self.state.lock().unwrap();
        if state.closed {
            return QueuePush {
                accepted: false,
                recovered: 0,
            };
        }
        state.received = state.received.wrapping_add(1);
        if state.last_arrival != 0 {
            state.max_gap_ms = state
                .max_gap_ms
                .max(packet.arrived_ns.wrapping_sub(state.last_arrival) / 1_000_000);
        }
        state.last_arrival = packet.arrived_ns;
        let result = state.queue.push(packet);
        let dropped = (result.1 as i32).wrapping_add((!result.0) as i32);
        state.dropped = state.dropped.wrapping_add(dropped);
        state.dropped_total = state.dropped_total.wrapping_add(dropped);
        if result.1 != 0 && state.recovery_reports < 5 {
            state.recovery_reports += 1;
            let size = state.queue.packets.len() as i64;
            state.events.push_back(QueueEvent::Recovered {
                removed: result.1 as i64,
                size,
            });
        }
        if !result.0 {
            let warn = !state.full_logged;
            state.full_logged = true;
            let count = if state.full_reports < 5 {
                state.full_reports += 1;
                state.full_reports
            } else {
                0
            };
            if warn || count != 0 {
                state.events.push_back(QueueEvent::Full {
                    count: count as i64,
                    warned: warn,
                });
            }
        }
        drop(state);
        if result.0 {
            (self.notify)(QueueNotification::PacketAvailable);
        }
        QueuePush {
            accepted: result.0,
            recovered: result.1,
        }
    }

    pub fn event(&self) -> Option<QueueEvent> {
        self.state.lock().unwrap().events.pop_front()
    }

    /// The platform must carry this same guard through its wait and the final dequeue.
    pub fn lock(&self) -> MutexGuard<'_, QueueState> {
        self.state.lock().unwrap()
    }

    /// Reset only after a successful publication, without releasing the lock between the two.
    pub fn report_stats(&self, report: impl FnOnce(QueueStats) -> bool) {
        let mut state = self.state.lock().unwrap();
        let snapshot = QueueStats {
            received: state.received,
            dropped: state.dropped,
            dropped_total: state.dropped_total,
            last_arrival: state.last_arrival,
            max_gap_ms: state.max_gap_ms,
        };
        if report(snapshot) {
            state.received = 0;
            state.dropped = 0;
            state.max_gap_ms = 0;
        }
    }

    pub fn size(&self) -> usize {
        self.state.lock().unwrap().queue.packets.len()
    }

    /// Publish the drop count and read the backlog under the same queue lock.
    pub fn pending_frames(&self, report_dropped: impl FnOnce(i32) -> bool) -> i64 {
        let state = self.state.lock().unwrap();
        if !report_dropped(state.dropped_total) {
            return 0;
        }
        state.queue.pending_frames()
    }

    pub fn arrived_frame_ns(&self, since_ns: i64, now_ns: i64, sample_rate: i64) -> f64 {
        self.state
            .lock()
            .unwrap()
            .queue
            .arrived_frame_ns(since_ns, now_ns, sample_rate)
    }

    pub fn close(&self) -> QueueStats {
        let mut state = self.state.lock().unwrap();
        state.closed = true;
        let snapshot = QueueStats {
            received: state.received,
            dropped: state.dropped,
            dropped_total: state.dropped_total,
            last_arrival: state.last_arrival,
            max_gap_ms: state.max_gap_ms,
        };
        state.queue.packets.clear();
        drop(state);
        (self.notify)(QueueNotification::Closed);
        snapshot
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn frame(pool: &std::sync::Arc<packet::Pool>, sample: u32, arrived_ns: i64) -> AudioPacket {
        let mut packet = pool.take(13);
        packet.initialize(13);
        AudioPacket {
            handle: packet.into_handle(),
            sample,
            arrived_ns,
        }
    }

    #[test]
    fn publication_failure_preserves_stats_and_keeps_the_queue_locked() {
        let pool = packet::Pool::new();
        let owner = QueueOwner::new(48_000, true);
        owner.push(frame(&pool, 0, 10_000_000));
        owner.push(frame(&pool, 1024, 30_000_000));
        owner.report_stats(|stats| {
            assert!(owner.state.try_lock().is_err());
            assert_eq!((stats.received, stats.max_gap_ms), (2, 20));
            false
        });
        assert_eq!(
            owner.pending_frames(|_| {
                assert!(owner.state.try_lock().is_err());
                false
            }),
            0
        );
        assert_eq!(owner.pending_frames(|_| true), 1024);
        owner.report_stats(|stats| {
            assert_eq!((stats.received, stats.max_gap_ms), (2, 20));
            true
        });
        owner.report_stats(|stats| {
            assert_eq!((stats.received, stats.dropped, stats.max_gap_ms), (0, 0, 0));
            assert_eq!((stats.dropped_total, stats.last_arrival), (0, 30_000_000));
            false
        });
        assert_eq!(owner.size(), 2);
        owner.close();
        assert_eq!(pool.outstanding(), 0);
    }

    #[test]
    fn input_statistics_close_cutoff_and_late_packet_release_have_one_rust_owner() {
        let pool = packet::Pool::new();
        let queue = QueueOwner::new(48_000, false);
        for (sample, arrived) in [(1, 10_000_000), (2, 5_000_000), (3, 25_000_000)] {
            assert_eq!(
                queue.push(frame(&pool, sample, arrived)),
                QueuePush {
                    accepted: true,
                    recovered: 0
                }
            );
        }
        let expected = QueueStats {
            received: 3,
            dropped: 0,
            dropped_total: 0,
            last_arrival: 25_000_000,
            max_gap_ms: 20,
        };
        assert_eq!(queue.close(), expected);
        assert_eq!(pool.outstanding(), 0);
        assert_eq!(
            queue.push(frame(&pool, 4, 30_000_000)),
            QueuePush {
                accepted: false,
                recovered: 0
            }
        );
        assert_eq!(pool.outstanding(), 0);
        assert_eq!(queue.close(), expected);
    }

    #[test]
    fn a_short_wifi_burst_stays_intact_but_sustained_decoder_backpressure_recovers() {
        let pool = packet::Pool::new();
        let mut queue = AudioQueue::new(48_000, true);
        for i in 0..151 {
            assert_eq!(queue.push(frame(&pool, i * 1024, 100_000_000)), (true, 0));
        }
        assert_eq!(
            queue.push(frame(&pool, 151 * 1024, 1_600_000_000)),
            (true, 128)
        );
        assert_eq!(queue.packets.len(), 24);
        assert!(queue.pending_frames() <= 24_000);
        // Stay in recovery until the live edge is reached, without another grace period.
        assert!(queue.push(frame(&pool, 180 * 1024, 1_610_000_000)).1 > 0);
        drop(queue);
        assert_eq!(pool.outstanding(), 0);
    }

    #[test]
    fn the_packet_budget_drops_newest_without_leaking_and_navigation_never_skips_old_audio() {
        let pool = packet::Pool::new();
        let mut queue = AudioQueue::new(48_000, false);
        for i in 0..192 {
            assert!(
                queue
                    .push(frame(&pool, i * 48_000, i as i64 * 1_000_000_000))
                    .0
            );
        }
        assert_eq!(
            queue.push(frame(&pool, 192 * 48_000, 200_000_000_000)),
            (false, 0)
        );
        assert_eq!(queue.packets.front().unwrap().sample, 0);
        assert_eq!(pool.outstanding(), 192);
        drop(queue);
        assert_eq!(pool.outstanding(), 0);
    }

    #[test]
    fn rtp_wrap_restart_and_arrival_weighted_sampling_use_the_original_clock_domain() {
        let pool = packet::Pool::new();
        let mut queue = AudioQueue::new(48_000, true);
        queue.push(frame(&pool, 0xffff_fc00, 100));
        queue.push(frame(&pool, 0, 200));
        assert_eq!(queue.pending_frames(), 1024);
        assert_eq!(queue.arrived_frame_ns(150, 1200, 48_000), 1_024_000.0);
        queue.push(frame(&pool, 48_000 * 20, 300));
        assert_eq!(queue.pending_frames(), 0);
        assert_eq!(queue.arrived_frame_ns(150, 1200, 48_000), 1_024_000.0);
    }
}
