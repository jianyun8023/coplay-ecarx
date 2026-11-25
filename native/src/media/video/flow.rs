//! Decode-chain policy shared with the Android SDK adapter. The media queue, its backlog and
//! reference chains live in the native vpipe; Kotlin only carries control jobs in a mailbox.
use super::codec::Codec;
use std::sync::atomic::{AtomicI64, Ordering};

static PENDING_TOUCH_NS: AtomicI64 = AtomicI64::new(0);
pub fn touch_sent(sent_at: i64) {
    let _ = PENDING_TOUCH_NS.compare_exchange(0, sent_at, Ordering::Relaxed, Ordering::Relaxed);
}
pub fn touch_latency(now: i64) -> Option<i64> {
    let sent = PENDING_TOUCH_NS.swap(0, Ordering::Relaxed);
    (sent != 0).then_some(now.wrapping_sub(sent))
}
pub fn take_stalled_touch(last_keyframe: i64, now: i64, timeout_ns: i64) -> bool {
    if !keyframe_due(last_keyframe, now) {
        return false;
    }
    let sent = PENDING_TOUCH_NS.load(Ordering::Relaxed);
    if sent == 0 || now.wrapping_sub(sent) < timeout_ns {
        return false;
    }
    PENDING_TOUCH_NS
        .compare_exchange(sent, 0, Ordering::Relaxed, Ordering::Relaxed)
        .is_ok()
}
const FIRST_FRAME_RETRY_NS: i64 = 2_000_000_000;
const CLUSTER_IDLE_NS: i64 = 4_000_000_000;
const ACTIVE_FRAME_GAP_NS: i64 = 1_250_000_000;
const ACTIVE_FRAME_SPAN_NS: i64 = 1_000_000_000;

#[derive(Default)]
pub struct ClusterKeyframeWatch {
    attached: Option<i64>,
    rendered: bool,
    activity_start: Option<i64>,
    last_frame: Option<i64>,
    idle_probe_armed: bool,
}

impl ClusterKeyframeWatch {
    pub fn attach(&mut self, now: i64) {
        *self = Self {
            attached: Some(now),
            ..Self::default()
        };
    }

    pub fn rendered(&mut self) {
        self.attached = None;
        self.rendered = true;
    }

    pub fn received(&mut self, now: i64) {
        if !self.rendered {
            return;
        }
        if self
            .last_frame
            .is_none_or(|last| now.wrapping_sub(last) > ACTIVE_FRAME_GAP_NS)
        {
            self.activity_start = Some(now);
        }
        self.last_frame = Some(now);
        self.idle_probe_armed |= self
            .activity_start
            .is_some_and(|start| now.wrapping_sub(start) >= ACTIVE_FRAME_SPAN_NS);
    }

    pub fn take_retry(&mut self, now: i64) -> bool {
        if self
            .attached
            .is_some_and(|attached| now.wrapping_sub(attached) >= FIRST_FRAME_RETRY_NS)
        {
            self.attached = None;
            return true;
        }
        if self.idle_probe_armed
            && self
                .last_frame
                .is_some_and(|last| now.wrapping_sub(last) >= CLUSTER_IDLE_NS)
        {
            // A single keyframe reply must not rearm the probe on a static map.
            self.last_frame = None;
            self.activity_start = None;
            self.idle_probe_armed = false;
            return true;
        }
        false
    }
}
pub fn keyframe_due(last: i64, now: i64) -> bool {
    last == 0 || now.wrapping_sub(last) >= 1_000_000_000
}
pub fn keeps_unused_decoder(requested: bool, has_codec: bool, queued_frames: u32) -> bool {
    requested && has_codec && queued_frames == 0
}
pub fn keyframe_request(last: &mut i64, now: i64, force: bool) -> bool {
    if !force && !keyframe_due(*last, now) {
        return false;
    }
    *last = now;
    true
}

#[derive(Default)]
pub(crate) struct ConfigurationMemory {
    value: Option<(Codec, Vec<u8>)>,
    duplicate_logged: bool,
}

#[derive(Debug, PartialEq, Eq)]
pub struct Configuration<'a> {
    pub codec: Codec,
    pub data: &'a [u8],
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RememberResult {
    Changed,
    Duplicate,
    AlreadyReported,
}

impl ConfigurationMemory {
    pub(crate) fn remember(
        &mut self,
        codec: Codec,
        data: Vec<u8>,
        has_codec: bool,
    ) -> RememberResult {
        if has_codec
            && self
                .value
                .as_ref()
                .is_some_and(|(previous, bytes)| *previous == codec && *bytes == data)
        {
            if self.duplicate_logged {
                return RememberResult::AlreadyReported;
            }
            self.duplicate_logged = true;
            return RememberResult::Duplicate;
        }
        self.value = Some((codec, data));
        self.duplicate_logged = false;
        RememberResult::Changed
    }
    pub(crate) fn current(&self) -> Option<Configuration<'_>> {
        self.value.as_ref().map(|(codec, data)| Configuration {
            codec: *codec,
            data,
        })
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum InputAction {
    CheckRunning,
    Drain,
    Dequeue,
    ReadClock,
    Done,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum InputEvent {
    Poll,
    Running(bool),
    Drained,
    Dequeued(i64),
    Clock(i64),
}

/// The platform persists this snapshot; InputPump retains the same policy for audio.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct InputSnapshot {
    pub action: InputAction,
    pub index: i64,
    pub start_ns: i64,
    pub timeout_ns: i64,
}

pub fn input_step(state: &mut InputSnapshot, event: InputEvent) -> InputAction {
    match event {
        InputEvent::Poll => {}
        InputEvent::Running(running) => {
            state.action = if running {
                InputAction::Drain
            } else {
                InputAction::Done
            }
        }
        InputEvent::Drained => state.action = InputAction::Dequeue,
        InputEvent::Dequeued(index) => {
            if index >= 0 {
                state.index = index;
                state.action = InputAction::Done;
            } else {
                state.action = InputAction::ReadClock;
            }
        }
        InputEvent::Clock(now) => {
            state.action = if now.wrapping_sub(state.start_ns) >= state.timeout_ns {
                InputAction::Done
            } else {
                InputAction::CheckRunning
            };
        }
    }
    state.action
}

pub fn frame_overflow(
    frames: usize,
    bytes: i64,
    incoming: i64,
    max_frames: i32,
    max_bytes: i32,
) -> bool {
    frames as i64 >= max_frames as i64 || bytes.wrapping_add(incoming) > max_bytes as i64
}

pub struct ReferenceChain {
    needs_keyframe: bool,
}
impl Default for ReferenceChain {
    fn default() -> Self {
        Self {
            needs_keyframe: true,
        }
    }
}
impl ReferenceChain {
    pub fn reset(&mut self) {
        self.needs_keyframe = true;
    }
    pub fn queued(&mut self) {
        self.needs_keyframe = false;
    }
    pub fn needs_keyframe(&self) -> bool {
        self.needs_keyframe
    }
    pub fn accepts(&self, random_access: bool) -> bool {
        !self.needs_keyframe || random_access
    }
}

#[cfg(test)]
mod contracts {
    use super::*;
    #[test]
    fn reference_is_accepted_only_after_input_queued() {
        let mut c = ReferenceChain::default();
        assert!(!c.accepts(false));
        assert!(c.accepts(true));
        assert!(c.needs_keyframe());
        c.queued();
        assert!(c.accepts(false));
        c.reset();
        assert!(!c.accepts(false));
    }
    #[test]
    fn sdk_input_budget_keeps_drain_dequeue_clock_order_and_accepts_late_success() {
        let mut v = InputSnapshot {
            action: InputAction::CheckRunning,
            index: -1,
            start_ns: 0,
            timeout_ns: 100,
        };
        assert_eq!(
            input_step(&mut v, InputEvent::Running(true)),
            InputAction::Drain
        );
        assert_eq!(
            input_step(&mut v, InputEvent::Drained),
            InputAction::Dequeue
        );
        assert_eq!(
            input_step(&mut v, InputEvent::Dequeued(-1)),
            InputAction::ReadClock
        );
        assert_eq!(
            input_step(&mut v, InputEvent::Clock(260)),
            InputAction::Done
        );
        assert_eq!(v.index, -1);
        let mut v = InputSnapshot {
            action: InputAction::CheckRunning,
            index: -1,
            start_ns: 0,
            timeout_ns: 100,
        };
        input_step(&mut v, InputEvent::Running(true));
        input_step(&mut v, InputEvent::Drained);
        assert_eq!(
            input_step(&mut v, InputEvent::Dequeued(4)),
            InputAction::Done
        );
        assert_eq!(v.index, 4);
        assert!(!keyframe_due(i64::MAX - 100, i64::MIN + 100));
        assert!(keyframe_due(i64::MAX - 100, i64::MIN + 1_000_000_000));
    }
    #[test]
    fn forced_refresh_and_automatic_recovery_share_request_deadline() {
        let mut last = 0;
        assert!(keyframe_request(&mut last, 100, true));
        assert!(!keyframe_request(&mut last, 200, false));
        assert!(keyframe_request(&mut last, 300, true));
        assert!(!keyframe_request(&mut last, 1_000_000_200, false));
        assert!(keyframe_request(&mut last, 1_000_000_300, false));
        assert!(!keyframe_request(&mut last, 1_000_000_301, false));
    }
    #[test]
    fn recovery_keeps_only_an_existing_unused_decoder_when_requested() {
        assert!(keeps_unused_decoder(true, true, 0));
        assert!(!keeps_unused_decoder(false, true, 0));
        assert!(!keeps_unused_decoder(true, false, 0));
        assert!(!keeps_unused_decoder(true, true, 1));
    }
    #[test]
    fn remembered_configuration_keeps_duplicate_diagnostic_once_per_change() {
        let mut memory = ConfigurationMemory::default();
        assert!(memory.current().is_none());
        assert_eq!(
            memory.remember(Codec::Avc, vec![1, 2], false),
            RememberResult::Changed
        );
        assert_eq!(
            memory.remember(Codec::Avc, vec![1, 2], true),
            RememberResult::Duplicate
        );
        assert_eq!(
            memory.remember(Codec::Avc, vec![1, 2], true),
            RememberResult::AlreadyReported
        );
        assert_eq!(
            memory.remember(Codec::Avc, vec![1, 2], false),
            RememberResult::Changed
        );
        assert_eq!(
            memory.remember(Codec::Hevc, vec![1, 2], true),
            RememberResult::Changed
        );
        assert_eq!(
            memory.current(),
            Some(Configuration {
                codec: Codec::Hevc,
                data: &[1, 2]
            })
        );
    }
    #[test]
    fn stalled_touch_fires_once_after_timeout_and_is_cleared_by_a_frame() {
        PENDING_TOUCH_NS.store(0, Ordering::Relaxed);
        assert!(!take_stalled_touch(0, 5_000_000_000, 1_500_000_000));
        touch_sent(1_000);
        assert!(!take_stalled_touch(0, 1_500_000_999, 1_500_000_000));
        assert!(!take_stalled_touch(
            1_000_001_000,
            1_500_001_000,
            1_500_000_000
        ));
        assert!(take_stalled_touch(
            1_000_001_000,
            2_000_001_000,
            1_500_000_000
        ));
        assert!(!take_stalled_touch(0, 3_000_000_000, 1_500_000_000));
        touch_sent(2_000);
        assert!(touch_latency(2_500).is_some());
        assert!(!take_stalled_touch(0, 10_000_000_000, 1_500_000_000));
    }
    #[test]
    fn cluster_retries_once_while_waiting_for_the_first_frame() {
        let mut watch = ClusterKeyframeWatch::default();
        assert!(!watch.take_retry(FIRST_FRAME_RETRY_NS));
        watch.attach(100);
        assert!(!watch.take_retry(99 + FIRST_FRAME_RETRY_NS));
        assert!(watch.take_retry(100 + FIRST_FRAME_RETRY_NS));
        assert!(!watch.take_retry(100 + 2 * FIRST_FRAME_RETRY_NS));
        watch.attach(5_000_000_000);
        watch.rendered();
        assert!(!watch.take_retry(5_000_000_000 + FIRST_FRAME_RETRY_NS));
    }

    #[test]
    fn cluster_static_map_does_not_rearm_the_idle_probe() {
        let mut watch = ClusterKeyframeWatch::default();
        watch.attach(0);
        watch.rendered();
        watch.received(1_000);
        assert!(!watch.take_retry(CLUSTER_IDLE_NS + 1_000));
        watch.received(5_000_000_000);
        watch.received(5_500_000_000);
        watch.received(6_000_000_000);
        assert!(!watch.take_retry(9_999_999_999));
        assert!(watch.take_retry(10_000_000_000));
        watch.received(10_100_000_000);
        assert!(!watch.take_retry(14_100_000_000));
        watch.received(15_000_000_000);
        watch.received(15_500_000_000);
        watch.received(16_000_000_000);
        assert!(watch.take_retry(20_000_000_000));
    }
}
