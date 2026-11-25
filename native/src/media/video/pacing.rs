//! Decode latency tracking and recovery from a growing input backlog.

const OUTPUT_SLOTS: usize = 64;

#[derive(Clone, Copy, Default)]
struct OutputSlot {
    presentation_us: i64,
    queued_ns: i64,
}

pub struct OutputTiming {
    slots: [OutputSlot; OUTPUT_SLOTS],
    next: usize,
    last_presentation_us: i64,
    last_queued_ns: i64,
    resumed_at_ns: i64,
}

impl OutputTiming {
    pub fn reset_slots(&mut self) {
        self.slots.fill(OutputSlot::default());
    }

    pub fn new() -> Self {
        Self {
            slots: [OutputSlot::default(); OUTPUT_SLOTS],
            next: 0,
            last_presentation_us: 0,
            last_queued_ns: 0,
            resumed_at_ns: 0,
        }
    }

    pub fn queued(&mut self, now: i64) -> i64 {
        // MediaCodec requires a distinct timestamp for every input frame. The feeder samples
        // `now` once per batch, and even separate batches can land in the same microsecond.
        // Keep the real queue time for latency measurements; only the codec timestamp advances.
        let presentation_us = (now / 1000).max(self.last_presentation_us + 1);
        self.last_presentation_us = presentation_us;
        if self.last_queued_ns != 0 && now.wrapping_sub(self.last_queued_ns) > 500_000_000 {
            self.resumed_at_ns = now;
        }
        self.last_queued_ns = now;
        self.slots[self.next] = OutputSlot {
            presentation_us,
            queued_ns: now,
        };
        self.next = (self.next + 1) % OUTPUT_SLOTS;
        presentation_us
    }

    pub fn latency(&self, presentation_us: i64, now: i64) -> Option<(i64, bool)> {
        self.slots
            .iter()
            .find(|slot| slot.presentation_us == presentation_us && slot.queued_ns > 0)
            .map(|slot| {
                (
                    now.wrapping_sub(slot.queued_ns),
                    slot.queued_ns < self.resumed_at_ns,
                )
            })
    }
}

#[derive(Default)]
pub struct BacklogRecovery {
    startup_ends_ns: Option<i64>,
    episode_start_ns: Option<i64>,
    initial_span_ns: i64,
    initial_pending_frames: i32,
    last_observed_ns: Option<i64>,
}

const SOFT_AGE_NS: i64 = 250_000_000;
const SOFT_SPAN_NS: i64 = 100_000_000;
const LOW_AGE_NS: i64 = 150_000_000;
const LOW_SPAN_NS: i64 = 50_000_000;
const HARD_AGE_NS: i64 = 1_500_000_000;
const GRACE_NS: i64 = 750_000_000;
const SPAN_GROWTH_NS: i64 = 100_000_000;
const FRAME_GROWTH: i32 = 4;
const STARTUP_GRACE_NS: i64 = 3_000_000_000;

/// Persisted backlog policy facts, including absent clocks across reset/wrap.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct BacklogSnapshot {
    pub startup_ends_ns: Option<i64>,
    pub episode_start_ns: Option<i64>,
    pub initial_span_ns: i64,
    pub initial_pending_frames: i32,
    pub last_observed_ns: Option<i64>,
}

impl BacklogRecovery {
    pub fn snapshot(&self) -> BacklogSnapshot {
        BacklogSnapshot {
            startup_ends_ns: self.startup_ends_ns,
            episode_start_ns: self.episode_start_ns,
            initial_span_ns: self.initial_span_ns,
            initial_pending_frames: self.initial_pending_frames,
            last_observed_ns: self.last_observed_ns,
        }
    }

    pub fn from_snapshot(snapshot: BacklogSnapshot) -> Self {
        Self {
            startup_ends_ns: snapshot.startup_ends_ns,
            episode_start_ns: snapshot.episode_start_ns,
            initial_span_ns: snapshot.initial_span_ns,
            initial_pending_frames: snapshot.initial_pending_frames,
            last_observed_ns: snapshot.last_observed_ns,
        }
    }
}

impl BacklogRecovery {
    pub fn reset(&mut self) {
        self.episode_start_ns = None;
        self.initial_span_ns = 0;
        self.initial_pending_frames = 0;
        self.last_observed_ns = None;
    }

    pub fn decoder_started(&mut self, now_ns: i64) {
        self.reset();
        self.startup_ends_ns = Some(now_ns.wrapping_add(STARTUP_GRACE_NS));
    }

    /// True when the backlog behind the current frame calls for recovery.
    pub fn observe(
        &mut self,
        now_ns: i64,
        current_received_ns: i64,
        pending_frames: usize,
        newest_pending_received_ns: Option<i64>,
    ) -> bool {
        if let Some(ends) = self.startup_ends_ns {
            if now_ns < ends {
                self.reset();
                return false;
            }
            self.startup_ends_ns = None;
        }
        let Some(newest) = newest_pending_received_ns else {
            self.reset();
            return false;
        };
        if pending_frames == 0
            || current_received_ns > now_ns
            || newest > now_ns
            || newest < current_received_ns
            || self.last_observed_ns.is_some_and(|last| now_ns < last)
        {
            self.reset();
            return false;
        }
        self.last_observed_ns = Some(now_ns);
        let age = now_ns.wrapping_sub(current_received_ns);
        let span = newest.wrapping_sub(current_received_ns);
        if age <= LOW_AGE_NS || span <= LOW_SPAN_NS {
            self.reset();
            return false;
        }
        if age >= HARD_AGE_NS && span >= SOFT_SPAN_NS {
            self.reset();
            return true;
        }
        if age <= SOFT_AGE_NS || span < SOFT_SPAN_NS {
            return false;
        }
        let Some(start) = self.episode_start_ns else {
            self.episode_start_ns = Some(now_ns);
            self.initial_span_ns = span;
            self.initial_pending_frames = pending_frames as i32;
            return false;
        };
        let growing = span.wrapping_sub(self.initial_span_ns) >= SPAN_GROWTH_NS
            || (pending_frames as i32).wrapping_sub(self.initial_pending_frames) >= FRAME_GROWTH;
        if now_ns.wrapping_sub(start) >= GRACE_NS && growing {
            self.reset();
            return true;
        }
        false
    }
}

/// `VideoRecoveryFrameAge.isObsolete`: a keyframe that waited 1.5 s with a newer frame 100 ms later
/// behind it is not worth decoding.
pub fn is_obsolete(
    now_ns: i64,
    received_ns: i64,
    pending_frames: usize,
    newest_pending_received_ns: Option<i64>,
) -> bool {
    now_ns >= received_ns
        && now_ns.wrapping_sub(received_ns) >= 1_500_000_000
        && pending_frames > 0
        && newest_pending_received_ns.is_some_and(|newest| {
            newest <= now_ns && newest.wrapping_sub(received_ns) >= 100_000_000
        })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn decode_latency_tracks_frames_held_across_a_gap() {
        let mut timing = OutputTiming::new();
        let first = timing.queued(1_000_000_000);
        let resumed = timing.queued(1_600_000_000);
        assert_eq!(
            timing.latency(first, 1_605_000_000),
            Some((605_000_000, true))
        );
        assert_eq!(
            timing.latency(resumed, 1_605_000_000),
            Some((5_000_000, false))
        );
        assert_eq!(timing.latency(0, 1_605_000_000), None);
        timing.reset_slots();
        assert_eq!(timing.latency(resumed, 1_605_000_000), None);
    }

    #[test]
    fn batched_frames_have_distinct_codec_timestamps() {
        let mut timing = OutputTiming::new();
        // The feeder takes one clock sample for a batch, including after an animation backs up.
        let timestamps: Vec<_> = (0..60).map(|_| timing.queued(1_000_000_000)).collect();
        assert!(timestamps.windows(2).all(|pair| pair[0] < pair[1]));
        for timestamp in timestamps {
            assert_eq!(
                timing.latency(timestamp, 1_005_000_000),
                Some((5_000_000, false))
            );
        }
        assert_eq!(timing.queued(1_016_666_000), 1_016_666);
    }

    #[test]
    fn submicrosecond_batches_keep_separate_latency_samples() {
        let mut timing = OutputTiming::new();
        let first = timing.queued(1_000_000_100);
        let second = timing.queued(1_000_000_900);
        assert!(second > first);
        assert_eq!(timing.latency(first, 1_000_001_000), Some((900, false)));
        assert_eq!(timing.latency(second, 1_000_001_000), Some((100, false)));
    }

    #[test]
    fn timestamp_sequence_survives_slot_wrap_and_decoder_reset() {
        let mut timing = OutputTiming::new();
        let mut previous = timing.queued(1_000_000_000);
        for _ in 0..OUTPUT_SLOTS * 2 {
            let next = timing.queued(1_000_000_000);
            assert!(next > previous);
            previous = next;
        }
        timing.reset_slots();
        assert_eq!(timing.latency(previous, 1_000_001_000), None);
        assert!(timing.queued(1_000_000_000) > previous);
    }

    #[test]
    fn a_growing_backlog_recovers_after_the_grace_and_a_new_decoder_waits() {
        let mut backlog = BacklogRecovery::default();
        assert!(!backlog.observe(1_000_000_000, 700_000_000, 5, Some(850_000_000)));
        assert!(backlog.observe(1_800_000_000, 1_500_000_000, 10, Some(1_700_000_000)));
        backlog.decoder_started(2_000_000_000);
        assert!(!backlog.observe(2_100_000_000, 0, 50, Some(2_000_000_000)));
    }
}

#[cfg(test)]
mod contracts {
    use super::*;
    #[test]
    fn backlog_state_preserves_the_wrapping_clock() {
        let mut recovery = BacklogRecovery::default();
        recovery.decoder_started(i64::MAX);
        let mut restored = BacklogRecovery::from_snapshot(recovery.snapshot());
        recovery.reset();
        restored.reset();
        assert_eq!(recovery.snapshot(), restored.snapshot());
        assert_eq!(recovery.startup_ends_ns, Some(i64::MIN + 2_999_999_999));
    }
}
