//! Video queue, reference-chain, pacing and codec-result state. The platform serializes this
//! owner with its codec resources and supplies clock observations at the original call sites.

use super::codec_actions::{Action, Outcome};
use super::receiver::FrameProperties;
use crate::media::packet::{self, PacketHandle};
use crate::media::stats::{VideoInputSnapshot, VideoInputStats};
use crate::media::video::flow::{
    frame_overflow, keeps_unused_decoder, keyframe_due, keyframe_request, take_stalled_touch,
    touch_latency, ClusterKeyframeWatch, Configuration, ConfigurationMemory, ReferenceChain,
};
use crate::media::video::pacing::{is_obsolete, BacklogRecovery, OutputTiming};
use std::collections::VecDeque;
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Arc, Mutex};

#[derive(Clone)]
pub enum EventKind {
    RequestKeyframe,
    Report,
    NeedDecoder,
    ReleaseDecoder,
    CodecError,
    InputStalled,
    FirstFrame,
    Log,
    FrameSample,
}

#[derive(Clone)]
pub struct FrameSample {
    pub sampled_at: i64,
    pub decoder_epoch: i64,
}

/// Host events retain their order; frame observations carry typed timestamps and epochs.
#[derive(Clone)]
pub struct Event {
    pub kind: EventKind,
    pub detail: Option<String>,
    pub sample: Option<FrameSample>,
}

impl Event {
    pub fn text(kind: EventKind, detail: Option<String>) -> Event {
        Event {
            kind,
            detail,
            sample: None,
        }
    }
}

const MAX_FRAMES: usize = 60;
const MAX_BYTES: usize = 8 * 1024 * 1024;
const INPUT_STALL_NS: i64 = 500_000_000;
const TOUCH_STALL_KEYFRAME_NS: i64 = 1_500_000_000;
const DECODE_SAMPLES: usize = 1024;

struct Frame {
    handle: PacketHandle,
    size: usize,
    properties: FrameProperties,
    received_ns: i64,
}

/// Detached diagnostic window returned by take_stats; no mutable view into the live owner.
#[derive(Default)]
pub struct Stats {
    pub rendered: i64,
    pub recoveries: i64,
    pub held_samples: i64,
    pub held_max_ns: i64,
    pub codec_errors: i64,
    pub queue_drops: i64,
    pub decode_micros: Vec<i32>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ReleaseReason {
    Normal,
    FailedConfiguration { held: usize },
}

/// Serialized by the host's pipe lock. Queues, retained frames and decoder policy remain private.
/// The host must call destroy to release queued packets before dropping this owner.
pub struct State {
    hevc: bool,
    configuration: ConfigurationMemory,
    /// A surface is available: frames may wait for their configuration to finish.
    accepting: bool,
    /// Nothing is fed: recovery asked Kotlin to release this codec. A retired codec shows nothing more.
    retired: bool,
    /// Receiver configurations not yet completed by the Kotlin worker. Their frames wait in order.
    pending_configs: usize,
    /// Errors from the old codec being replaced must not retire its replacement.
    codec_held: bool,
    need_decoder_sent: bool,
    reference: ReferenceChain,
    frames: VecDeque<Frame>,
    frame_bytes: usize,
    inputs: VecDeque<i32>,
    outputs: VecDeque<Output>,
    destroyed: bool,
    waiting_since_ns: i64,
    timing: OutputTiming,
    backlog: BacklogRecovery,
    frames_since_configure: u32,
    last_keyframe_request_ns: i64,
    cluster_watch: Option<ClusterKeyframeWatch>,
    first_input_logged: bool,
    first_frame_sent: bool,
    sample_next_frame: bool,
    decoder_epoch: i64,
    stats: Stats,
    input_stats: VideoInputStats,
    track_touches: bool,
}

#[derive(Default)]
pub struct Counters {
    live_received: AtomicI64,
    live_rendered: AtomicI64,
    live_decode_ns: AtomicI64,
    live_decode_samples: AtomicI64,
}

pub struct Live {
    pub received: i64,
    pub rendered: i64,
    pub decode_ns: i64,
    pub decode_samples: i64,
}

impl Counters {
    pub fn snapshot(&self) -> Live {
        Live {
            received: self.live_received.load(Ordering::Relaxed),
            rendered: self.live_rendered.load(Ordering::Relaxed),
            decode_ns: self.live_decode_ns.load(Ordering::Relaxed),
            decode_samples: self.live_decode_samples.load(Ordering::Relaxed),
        }
    }
}

pub struct Output {
    pub index: i32,
    pub bytes: i32,
    pub presentation_us: i64,
}

/// Owns the transferred Feed packet references. Execute the batch (including failure cleanup)
/// before discarding it; codec/window identity and stale-commit admission remain with the host.
pub struct Plan {
    pub events: Vec<Event>,
    pub actions: Vec<Action>,
}

type Events = Vec<Event>;

impl State {
    fn request_keyframe(&mut self, now: i64, events: &mut Events) {
        if !keyframe_request(&mut self.last_keyframe_request_ns, now, false) {
            return;
        }
        events.push(Event::text(EventKind::RequestKeyframe, None));
    }

    fn drop_frames(&mut self) {
        for frame in self.frames.drain(..) {
            unsafe { packet::release(frame.handle) };
        }
        self.frame_bytes = 0;
        self.waiting_since_ns = 0;
    }

    /// `VideoDecoder.recover`: drop the chain and wait for a keyframe; the decoder is rebuilt unless it
    /// is unused and [keep_unused].
    fn recover(
        &mut self,
        has_codec: bool,
        reason: &str,
        keep_unused: bool,
        now: i64,
        events: &mut Events,
    ) {
        let keep = keeps_unused_decoder(keep_unused, has_codec, self.frames_since_configure);
        self.stats.recoveries += 1;
        events.push(Event::text(
            EventKind::Log,
            Some(format!("Video recovery: {reason}; waiting for keyframe")),
        ));
        events.push(Event::text(
            EventKind::Report,
            Some(format!(
                "recovery: {reason}; waiting for keyframe{}",
                if keep {
                    "; decoder kept, no frame queued yet"
                } else {
                    ""
                }
            )),
        ));
        if !keep && has_codec && !self.retired && self.pending_configs == 0 {
            self.retired = true;
            events.push(Event::text(EventKind::ReleaseDecoder, None));
        }
        self.drop_frames();
        self.reference.reset();
        self.backlog.reset();
        self.request_keyframe(now, events);
    }

    fn check_idle_nudge(&mut self, has_codec: bool, now: i64, events: &mut Events) {
        if !self.accepting || self.pending_configs != 0 || !self.frames.is_empty() {
            return;
        }
        let retry = if self.track_touches {
            has_codec
                && !self.retired
                && take_stalled_touch(self.last_keyframe_request_ns, now, TOUCH_STALL_KEYFRAME_NS)
        } else {
            keyframe_due(self.last_keyframe_request_ns, now)
                && self
                    .cluster_watch
                    .as_mut()
                    .is_some_and(|watch| watch.take_retry(now))
        };
        if retry {
            self.request_keyframe(now, events);
        }
    }

    fn random_access(&self, frame: &Frame) -> bool {
        if self.hevc {
            frame.properties.hevc_random_access
        } else {
            frame.properties.avc_random_access
        }
    }

    /// Pairs queued frames with free input buffers: the reference chain and backlog checks run here,
    /// the copies in the feeder.
    fn plan_feeds(
        &mut self,
        has_codec: bool,
        now: i64,
        events: &mut Events,
        actions: &mut Vec<Action>,
    ) {
        while has_codec
            && !self.retired
            && self.pending_configs == 0
            && !self.inputs.is_empty()
            && !self.frames.is_empty()
        {
            let front = &self.frames[0];
            let pending = self.frames.len() - 1;
            let newest = (pending > 0).then(|| self.frames.back().unwrap().received_ns);
            if !self.reference.accepts(self.random_access(front)) {
                let frame = self.frames.pop_front().unwrap();
                self.frame_bytes -= frame.size;
                unsafe { packet::release(frame.handle) };
                self.request_keyframe(now, events);
                continue;
            }
            if !self.reference.needs_keyframe()
                && self
                    .backlog
                    .observe(now, front.received_ns, pending, newest)
            {
                self.recover(
                    has_codec,
                    "video backlog kept growing or exceeded hard limit",
                    false,
                    now,
                    events,
                );
                return;
            }
            if self.reference.needs_keyframe()
                && is_obsolete(now, front.received_ns, pending, newest)
            {
                self.drop_frames();
                self.backlog.reset();
                self.request_keyframe(now, events);
                return;
            }
            let frame = self.frames.pop_front().unwrap();
            self.frame_bytes -= frame.size;
            let index = self.inputs.pop_front().unwrap() as usize;
            self.waiting_since_ns = if self.frames.is_empty() { 0 } else { now };
            let presentation_us = self.timing.queued(now);
            self.frames_since_configure += 1;
            self.reference.queued();
            if !self.first_input_logged {
                self.first_input_logged = true;
                events.push(Event::text(
                    EventKind::Log,
                    Some(format!(
                        "video decoder first input annexB={} packet=NativePacket decoder=native",
                        frame.size
                    )),
                ));
            }
            actions.push(Action::Feed {
                index,
                handle: frame.handle,
                size: frame.size,
                presentation_us,
            });
        }
        if has_codec
            && !self.retired
            && self.pending_configs == 0
            && self.inputs.is_empty()
            && !self.frames.is_empty()
        {
            if self.waiting_since_ns == 0 {
                self.waiting_since_ns = now;
            } else if now - self.waiting_since_ns >= INPUT_STALL_NS {
                self.waiting_since_ns = 0;
                events.push(Event::text(EventKind::InputStalled, None));
                self.recover(has_codec, "video decoder input stalled", false, now, events);
            }
        }
    }

    /// Decides how each decoded picture is released: at once, or not shown (retired codec).
    fn plan_outputs(
        &mut self,
        has_codec: bool,
        counters: &Counters,
        now: i64,
        actions: &mut Vec<Action>,
    ) {
        // Release/start-failure cleanup clears the codec before waiting for an active batch.
        // Queued callbacks then belong to teardown, never to a null codec on the next loop.
        if !has_codec {
            return;
        }
        while let Some(output) = self.outputs.pop_front() {
            let index = output.index as usize;
            if self.retired || self.pending_configs != 0 {
                actions.push(Action::Drop { index });
                continue;
            }
            if let Some((latency, held)) = self.timing.latency(output.presentation_us, now) {
                if held {
                    self.stats.held_samples += 1;
                    self.stats.held_max_ns = self.stats.held_max_ns.max(latency);
                } else {
                    if self.stats.decode_micros.len() < DECODE_SAMPLES {
                        self.stats
                            .decode_micros
                            .push((latency / 1000).clamp(0, i32::MAX as i64) as i32);
                    }
                    counters
                        .live_decode_ns
                        .fetch_add(latency, Ordering::Relaxed);
                    counters.live_decode_samples.fetch_add(1, Ordering::Relaxed);
                }
            }
            actions.push(Action::Render {
                index,
                bytes: output.bytes,
            });
        }
    }
}

impl State {
    pub fn new(track_touches: bool, watch_cluster: bool) -> Self {
        Self {
            hevc: false,
            configuration: ConfigurationMemory::default(),
            accepting: false,
            retired: true,
            pending_configs: 0,
            codec_held: false,
            need_decoder_sent: false,
            reference: ReferenceChain::default(),
            frames: VecDeque::new(),
            frame_bytes: 0,
            inputs: VecDeque::new(),
            outputs: VecDeque::new(),
            destroyed: false,
            waiting_since_ns: 0,
            timing: OutputTiming::new(),
            backlog: BacklogRecovery::default(),
            frames_since_configure: 0,
            last_keyframe_request_ns: 0,
            cluster_watch: watch_cluster.then(ClusterKeyframeWatch::default),
            first_input_logged: false,
            first_frame_sent: false,
            sample_next_frame: false,
            decoder_epoch: 0,
            stats: Stats::default(),
            input_stats: VideoInputStats::default(),
            track_touches,
        }
    }

    pub fn destroyed(&self) -> bool {
        self.destroyed
    }

    pub fn keyframe_requested(&mut self, now: i64, force: bool) -> bool {
        keyframe_request(&mut self.last_keyframe_request_ns, now, force)
    }

    pub fn remember_configuration(
        &mut self,
        codec: super::codec::Codec,
        bytes: Vec<u8>,
        has_codec: bool,
    ) -> super::flow::RememberResult {
        self.configuration.remember(codec, bytes, has_codec)
    }

    pub fn last_configuration(&self) -> Option<Configuration<'_>> {
        self.configuration.current()
    }

    pub fn plan(&mut self, has_codec: bool, counters: &Counters, now: i64) -> Plan {
        let mut events = Vec::new();
        let mut actions = Vec::new();
        self.plan_outputs(has_codec, counters, now, &mut actions);
        self.plan_feeds(has_codec, now, &mut events, &mut actions);
        if actions.is_empty() {
            self.check_idle_nudge(has_codec, now, &mut events);
        }
        Plan { events, actions }
    }

    pub fn sample_requested(&self) -> bool {
        self.sample_next_frame
    }

    pub fn sample_next_frame(&mut self) {
        self.sample_next_frame = true;
    }

    /// Commit only the batch whose codec is still current, after the platform reacquires its lock.
    pub fn commit(
        &mut self,
        has_codec: bool,
        counters: &Counters,
        result: Outcome,
        mut sampled_at: Option<i64>,
        now: impl FnOnce() -> i64,
        events: &mut Events,
    ) {
        for bytes in result.rendered {
            self.stats.rendered += 1;
            if let Some(sampled_at) = sampled_at.take() {
                self.sample_next_frame = false;
                events.push(Event {
                    kind: EventKind::FrameSample,
                    detail: None,
                    sample: Some(FrameSample {
                        sampled_at,
                        decoder_epoch: self.decoder_epoch,
                    }),
                });
            }
            counters.live_rendered.fetch_add(1, Ordering::Relaxed);
            if !self.first_frame_sent {
                self.first_frame_sent = true;
                if let Some(watch) = self.cluster_watch.as_mut() {
                    watch.rendered();
                }
                events.push(Event::text(
                    EventKind::FirstFrame,
                    Some(format!("bytes={bytes}")),
                ));
            }
        }
        if let Some(error) = result.failure {
            // Use the same codec-failure path as the asynchronous callback, including Kotlin's
            // existing fallback policy. Do not report a second error if that callback won.
            if !self.retired && !self.codec_held {
                self.retired = true;
                self.stats.codec_errors += 1;
                events.push(Event::text(EventKind::CodecError, Some(error)));
            }
        } else if result.oversized {
            self.recover(
                has_codec,
                "video frame exceeded codec input capacity",
                false,
                now(),
                events,
            );
        }
    }

    pub fn input_available(&mut self, index: i32) {
        self.inputs.push_back(index);
    }

    pub fn output_available(&mut self, output: Output) {
        self.outputs.push_back(output);
    }

    pub fn codec_error(&mut self) -> bool {
        if self.retired || self.codec_held {
            return false;
        }
        self.retired = true;
        self.stats.codec_errors += 1;
        true
    }

    pub fn select_codec(&mut self, hevc: bool) {
        self.hevc = hevc;
    }

    pub fn decoder_started(&mut self, now: impl FnOnce() -> i64) {
        self.retired = false;
        self.codec_held = false;
        self.inputs.clear();
        self.outputs.clear();
        self.frames_since_configure = 0;
        self.first_input_logged = false;
        self.first_frame_sent = false;
        self.decoder_epoch += 1;
        self.need_decoder_sent = false;
        self.timing.reset_slots();
        self.backlog.decoder_started(now());
    }

    pub fn start_failed(&mut self) {
        self.retired = true;
    }

    pub fn discard_codec_buffers(&mut self) {
        self.inputs.clear();
        self.outputs.clear();
    }

    /// Called after the feeder has returned ownership, under the receiver/configuration lock.
    pub fn released(&mut self, reason: ReleaseReason) -> bool {
        // Check after waiting, under the same lock as receiver holds and frame submission.
        if matches!(reason, ReleaseReason::FailedConfiguration { held } if self.pending_configs <= held)
        {
            self.drop_frames();
        }
        self.inputs.clear();
        self.outputs.clear();
        self.retired = false;
        self.first_frame_sent = false;
        self.reference.reset();
        self.codec_held = false;
        self.backlog.reset();
        // A keyframe that arrived while the old decoder was retiring asks for the next one.
        self.need_decoder_sent =
            self.pending_configs == 0 && self.accepting && !self.frames.is_empty();
        self.need_decoder_sent
    }

    pub fn set_accepting(&mut self, accepting: bool, reset_chain: bool, now: impl FnOnce() -> i64) {
        let was_accepting = self.accepting;
        self.accepting = accepting;
        if self.accepting && !was_accepting {
            if let Some(watch) = self.cluster_watch.as_mut() {
                watch.attach(now());
            }
        }
        if reset_chain || !self.accepting {
            self.drop_frames();
            self.reference.reset();
        }
    }

    /// Returns whether completing the last configuration wakes the feeder.
    pub fn hold(&mut self, hold: bool, has_codec: bool, events: &mut Events) -> bool {
        if hold {
            self.pending_configs += 1;
            self.codec_held = true;
            self.drop_frames();
            self.reference.reset();
        } else {
            if self.pending_configs == 0 {
                return false;
            }
            self.pending_configs -= 1;
            if self.pending_configs == 0 {
                self.codec_held = false;
                self.need_decoder_sent = false;
                if !has_codec && !self.retired && self.accepting && !self.frames.is_empty() {
                    self.need_decoder_sent = true;
                    events.push(Event::text(EventKind::NeedDecoder, None));
                }
                return true;
            }
        }
        false
    }

    /// Takes ownership of a native packet. Returns whether newly queued work wakes the feeder.
    /// # Safety
    /// `frame` owns one live packet reference and `size` is within its initialized bytes. This
    /// call consumes that reference on every branch. The host serializes calls with codec changes.
    pub unsafe fn submit(
        &mut self,
        has_codec: bool,
        counters: &Counters,
        frame: PacketHandle,
        size: usize,
        properties: FrameProperties,
        now: i64,
        events: &mut Events,
    ) -> bool {
        if self.destroyed {
            packet::release(frame);
            return false;
        }
        counters.live_received.fetch_add(1, Ordering::Relaxed);
        let touch = if self.track_touches {
            touch_latency(now)
        } else {
            None
        };
        self.input_stats.received(size, now, touch);
        if !self.accepting {
            packet::release(frame);
        } else if !properties.annex_b {
            packet::release(frame);
            self.recover(has_codec, "invalid video access unit", false, now, events);
        // The pending configuration's codec type is not published yet; plan_feeds checks it later.
        } else if self.pending_configs == 0
            && self.reference.needs_keyframe()
            && self.frames.is_empty()
            && !(if self.hevc {
                properties.hevc_random_access
            } else {
                properties.avc_random_access
            })
        {
            // VideoReferenceChain: nothing after a lost reference until a keyframe; no decoder for it either.
            packet::release(frame);
            self.request_keyframe(now, events);
        } else {
            if frame_overflow(
                self.frames.len(),
                self.frame_bytes as i64,
                size as i64,
                MAX_FRAMES as i32,
                MAX_BYTES as i32,
            ) {
                // VideoDecodeQueue's overflow: the chain is gone; an unused decoder survives it.
                self.stats.queue_drops += self.frames.len() as i64;
                self.drop_frames();
                self.recover(has_codec, "video queue overflow", true, now, events);
            }
            if size > MAX_BYTES {
                packet::release(frame);
            } else {
                self.frames.push_back(Frame {
                    handle: frame,
                    size,
                    properties,
                    received_ns: now,
                });
                self.frame_bytes += size;
                if let Some(watch) = self.cluster_watch.as_mut() {
                    watch.received(now);
                }
                if self.pending_configs == 0
                    && !has_codec
                    && !self.retired
                    && !self.need_decoder_sent
                {
                    self.need_decoder_sent = true;
                    events.push(Event::text(EventKind::NeedDecoder, None));
                }
                return true;
            }
        }
        false
    }

    pub fn take_stats(&mut self) -> (Stats, VideoInputSnapshot) {
        let stats = std::mem::take(&mut self.stats);
        (stats, self.input_stats.take())
    }

    pub fn destroy(&mut self) {
        self.drop_frames();
        self.destroyed = true;
    }
}

/// None uses the host packet callback; an empty list disconnects a replaced/closed receiver.
/// Targets retain their own platform lifetime; this owner only decides delivery and packet leases.
pub struct Route<T>(Mutex<Option<Vec<Arc<T>>>>);

impl<T> Route<T> {
    pub fn new() -> Self {
        Self(Mutex::new(None))
    }

    pub fn set_targets(&self, targets: Option<Vec<Arc<T>>>) {
        *self.0.lock().unwrap() = targets;
    }

    /// Returns false without consuming the packet when the host must handle it.
    /// # Safety
    /// `frame` owns one live reference. On true, it is consumed and each target callback owns
    /// one retained reference; on false, the caller still owns it. Callbacks must not reenter
    /// this route (its target lock is held) and must release or transfer their reference once.
    pub unsafe fn deliver(
        &self,
        frame: PacketHandle,
        mut submit: impl FnMut(&T, PacketHandle),
    ) -> bool {
        let targets = self.0.lock().unwrap();
        let Some(targets) = targets.as_ref() else {
            return false;
        };
        for target in targets {
            packet::retain(frame);
            submit(target, frame);
        }
        packet::release(frame);
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::media::packet::Pool;
    use crate::media::video::codec_actions::{execute, CodecIo, FeedResult};

    #[derive(Default)]
    struct Codec {
        inputs: Vec<(usize, i64)>,
        outputs: Vec<(usize, bool)>,
        fail_input: bool,
    }

    impl CodecIo for Codec {
        fn feed(
            &mut self,
            index: usize,
            _: PacketHandle,
            _: usize,
            presentation_us: i64,
        ) -> Result<FeedResult, String> {
            self.inputs.push((index, presentation_us));
            if self.fail_input {
                Err("queueInputBuffer failed status=-10000".into())
            } else {
                Ok(FeedResult::Queued)
            }
        }

        fn output(&mut self, index: usize, render: bool) -> Result<(), String> {
            self.outputs.push((index, render));
            Ok(())
        }

        fn release_packet(&mut self, handle: PacketHandle) {
            unsafe { packet::release(handle) };
        }
    }

    fn frame(pool: &Arc<Pool>) -> PacketHandle {
        let bytes = [0, 0, 0, 1, 0x65, 1];
        let mut packet = pool.take(bytes.len());
        packet.initialize(bytes.len()).copy_from_slice(&bytes);
        packet.into_handle()
    }

    #[test]
    fn newer_configuration_keeps_its_only_hevc_idr_across_old_start_failure() {
        for failed_holds in [0, 1] {
            let pool = Pool::new();
            let counters = Counters::default();
            let mut state = State::new(false, false);
            let mut events = Vec::new();
            state.set_accepting(true, false, || 100);
            for _ in 0..=failed_holds {
                state.hold(true, false, &mut events);
            }
            unsafe {
                state.submit(
                    false,
                    &counters,
                    frame(&pool),
                    6,
                    FrameProperties {
                        annex_b: true,
                        hevc_random_access: true,
                        ..FrameProperties::default()
                    },
                    100,
                    &mut events,
                );
            }
            state.start_failed();
            assert!(!state.released(ReleaseReason::FailedConfiguration { held: failed_holds }));
            assert_eq!(pool.outstanding(), 1);
            if failed_holds == 1 {
                assert!(!state.hold(false, false, &mut events));
            }
            state.select_codec(true);
            state.decoder_started(|| 200);
            assert!(state.hold(false, true, &mut events));
            state.input_available(3);
            let plan = state.plan(true, &counters, 300);
            let mut codec = Codec::default();
            let outcome = execute(&mut codec, plan.actions);
            assert!(outcome.failure.is_none());
            assert_eq!(codec.inputs.len(), 1);
            assert_eq!(codec.inputs[0].0, 3);
            assert_eq!(pool.outstanding(), 0);
        }
    }

    #[test]
    fn batch_timestamps_remain_distinct_and_failed_feed_retires_without_leaking() {
        let pool = Pool::new();
        let counters = Counters::default();
        let mut state = State::new(false, false);
        let mut events = Vec::new();
        state.set_accepting(true, false, || 100);
        state.decoder_started(|| 100);
        for index in 0..2 {
            unsafe {
                state.submit(
                    true,
                    &counters,
                    frame(&pool),
                    6,
                    FrameProperties {
                        annex_b: true,
                        avc_random_access: true,
                        ..FrameProperties::default()
                    },
                    200,
                    &mut events,
                );
            }
            state.input_available(index);
        }
        let plan = state.plan(true, &counters, 1000);
        let times: Vec<_> = plan
            .actions
            .iter()
            .map(|action| match action {
                Action::Feed {
                    presentation_us, ..
                } => *presentation_us,
                _ => panic!("only inputs expected"),
            })
            .collect();
        assert_eq!(times.len(), 2);
        assert!(times[1] > times[0]);
        let mut codec = Codec {
            fail_input: true,
            ..Default::default()
        };
        let outcome = execute(&mut codec, plan.actions);
        assert_eq!(codec.inputs.len(), 1);
        assert_eq!(pool.outstanding(), 0);
        state.commit(
            true,
            &counters,
            outcome,
            None,
            || panic!("not oversized"),
            &mut events,
        );
        assert!(matches!(events.last().unwrap().kind, EventKind::CodecError));
        assert!(!state.codec_error()); // The asynchronous failure cannot report this batch twice.
        assert_eq!(state.take_stats().0.codec_errors, 1);
        assert_eq!(counters.snapshot().rendered, 0);
        state.output_available(Output {
            index: 9,
            bytes: 6,
            presentation_us: times[0],
        });
        let plan = state.plan(true, &counters, 2000);
        assert!(matches!(
            plan.actions.as_slice(),
            [Action::Drop { index: 9 }]
        ));
    }

    #[test]
    fn render_commit_preserves_sample_epoch_first_frame_and_failure_order() {
        let counters = Counters::default();
        let mut state = State::new(false, false);
        state.decoder_started(|| 100);
        state.sample_next_frame();
        let mut events = Vec::new();
        state.commit(
            true,
            &counters,
            Outcome {
                rendered: vec![42],
                failure: Some("releaseOutputBuffer failed status=-10000".into()),
                ..Default::default()
            },
            Some(765),
            || panic!("not oversized"),
            &mut events,
        );
        assert!(matches!(events[0].kind, EventKind::FrameSample));
        let sample = events[0].sample.as_ref().unwrap();
        assert_eq!((sample.sampled_at, sample.decoder_epoch), (765, 1));
        assert!(matches!(events[1].kind, EventKind::FirstFrame));
        assert_eq!(events[1].detail.as_deref(), Some("bytes=42"));
        assert!(matches!(events[2].kind, EventKind::CodecError));
        assert!(!state.sample_requested());
        assert_eq!(counters.snapshot().rendered, 1);
        assert_eq!(state.take_stats().0.rendered, 1);
    }

    #[test]
    fn route_retains_targets_and_releases_each_mirror_or_disconnected_packet() {
        let pool = Pool::new();
        let route = Route::new();
        let target = Arc::new(AtomicI64::new(0));
        let handle = frame(&pool);
        assert!(!unsafe { route.deliver(handle, |_: &AtomicI64, _| panic!("fallback")) });
        assert_eq!(pool.outstanding(), 1);
        route.set_targets(Some(vec![target.clone(), target.clone()]));
        assert_eq!(Arc::strong_count(&target), 3);
        assert!(unsafe {
            route.deliver(handle, |target, handle| {
                target.fetch_add(1, Ordering::Relaxed);
                packet::release(handle);
            })
        });
        assert_eq!(target.load(Ordering::Relaxed), 2);
        assert_eq!(pool.outstanding(), 0);
        route.set_targets(Some(Vec::new()));
        assert_eq!(Arc::strong_count(&target), 1);
        assert!(unsafe { route.deliver(frame(&pool), |_, _| panic!("disconnected")) });
        assert_eq!(pool.outstanding(), 0);

        let counters = Counters::default();
        let mut state = State::new(false, false);
        state.destroy();
        let mut events = Vec::new();
        assert!(!unsafe {
            state.submit(
                false,
                &counters,
                frame(&pool),
                6,
                FrameProperties {
                    annex_b: true,
                    avc_random_access: true,
                    ..FrameProperties::default()
                },
                100,
                &mut events,
            )
        });
        assert_eq!(counters.snapshot().received, 0);
        assert!(events.is_empty());
        assert_eq!(pool.outstanding(), 0);
    }
}
