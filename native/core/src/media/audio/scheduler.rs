pub fn duck_output_may_notify(
    ducked: bool,
    session_closing: bool,
    released_current: bool,
    owner_present: bool,
) -> bool {
    ducked || released_current || (!session_closing && !owner_present)
}

pub fn start_bytes_for(
    planned_start_bytes: i32,
    actual_capacity_bytes: i32,
    write_chunk_bytes: i32,
) -> i32 {
    if actual_capacity_bytes <= 0 {
        return planned_start_bytes;
    }
    planned_start_bytes
        .min(actual_capacity_bytes.wrapping_sub(write_chunk_bytes))
        .max(write_chunk_bytes)
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct OutputSnapshot {
    pub playing: bool,
    pub prebuffer_bytes: i32,
    pub start_bytes: i32,
    pub last_write_ns: i64,
}

pub struct AudioBufferProgress {
    frame_bytes: i64,
    written_bytes: i64,
    played_frames: i64,
    last_head: i64,
    playing: bool,
    prebuffer_bytes: i32,
    start_bytes: i32,
    last_write_ns: i64,
}

impl AudioBufferProgress {
    pub fn new(frame_bytes: i32) -> AudioBufferProgress {
        AudioBufferProgress {
            frame_bytes: frame_bytes as i64,
            written_bytes: 0,
            played_frames: 0,
            last_head: 0,
            playing: false,
            prebuffer_bytes: 0,
            start_bytes: 0,
            last_write_ns: 0,
        }
    }

    pub fn reset(&mut self) {
        self.written_bytes = 0;
        self.played_frames = 0;
        self.last_head = 0;
        self.playing = false;
        self.prebuffer_bytes = 0;
    }

    pub fn written(&mut self, bytes: i32) {
        self.written_bytes += bytes as i64;
    }

    pub fn configure(&mut self, planned: i32, capacity: i32, chunk: i32) {
        self.start_bytes = start_bytes_for(planned, capacity, chunk);
    }

    pub fn output_snapshot(&self) -> OutputSnapshot {
        OutputSnapshot {
            playing: self.playing,
            prebuffer_bytes: self.prebuffer_bytes,
            start_bytes: self.start_bytes,
            last_write_ns: self.last_write_ns,
        }
    }

    pub fn write_limit(&self, remaining: i32, chunk: i32) -> i32 {
        if self.playing {
            remaining
        } else {
            remaining.min(chunk)
        }
    }

    pub fn completed_write(&mut self, bytes: i32, now: i64) -> bool {
        self.written(bytes);
        self.last_write_ns = now;
        if self.playing {
            return false;
        }
        self.prebuffer_bytes = self.prebuffer_bytes.wrapping_add(bytes);
        self.prebuffer_bytes >= self.start_bytes
    }

    pub fn playback(&mut self, playing: bool) {
        self.playing = playing;
    }

    pub fn retain_after_pause(&mut self, head: i32, now: i64) {
        self.prebuffer_bytes = self.queued_bytes(head).min(self.start_bytes as i64) as i32;
        self.last_write_ns = now;
    }

    pub fn needs_rebuffer(
        &mut self,
        media: bool,
        underrun: bool,
        queue_empty: bool,
        head: i32,
    ) -> bool {
        self.should_rebuffer(
            media,
            self.playing,
            underrun,
            queue_empty,
            head,
            self.start_bytes as i64 / 2,
        )
    }

    pub fn waiting_for_tail(&self, queue_empty: bool) -> bool {
        !self.playing && self.prebuffer_bytes > 0 && queue_empty
    }

    pub fn tail_ready(&self, now: i64, wait: i64) -> bool {
        now.wrapping_sub(self.last_write_ns) >= wait
    }

    pub fn queued_bytes(&mut self, raw_head: i32) -> i64 {
        let head = raw_head as u32 as i64;
        self.played_frames += (head - self.last_head) & 0xffff_ffff;
        self.last_head = head;
        (self.written_bytes - self.played_frames * self.frame_bytes).max(0)
    }

    pub fn should_rebuffer(
        &mut self,
        is_media: bool,
        playing: bool,
        underrun_since_start: bool,
        compressed_queue_empty: bool,
        raw_head: i32,
        floor_bytes: i64,
    ) -> bool {
        is_media
            && playing
            && underrun_since_start
            && compressed_queue_empty
            && self.queued_bytes(raw_head) <= floor_bytes
    }
}

pub fn sanitize_delay(millis: i32, wireless: bool) -> i32 {
    let accepted = if wireless {
        matches!(millis, 300 | 500 | 1000)
    } else {
        matches!(
            millis,
            50 | 100 | 150 | 200 | 300 | 400 | 500 | 600 | 700 | 800 | 900 | 1000
        )
    };
    if accepted {
        millis
    } else {
        300
    }
}

#[derive(Debug, PartialEq, Eq)]
pub struct BufferPlan {
    pub capacity_bytes: i32,
    pub start_bytes: i32,
}

pub fn buffer_plan(media: bool, rate: i32, channels: i32, minimum: i32, millis: i32) -> BufferPlan {
    let low_capacity = minimum.wrapping_mul(4).max(16384);
    let low_start = minimum.max(4096);
    if !media {
        return BufferPlan {
            capacity_bytes: low_capacity,
            start_bytes: low_start,
        };
    }
    let bytes_per_second = rate as i64 * channels.clamp(1, 2) as i64 * 2;
    let millis = sanitize_delay(millis, false) as i64;
    let start = (bytes_per_second * millis / 1000) as i32;
    let capacity = (bytes_per_second * (millis + 200) / 1000) as i32;
    BufferPlan {
        capacity_bytes: capacity.max(low_capacity),
        start_bytes: start.max(low_start),
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum WriteDisposition {
    Written,
    StopError,
    Retry,
    StopEmpty,
    Fail,
}

pub fn write_disposition(count: i32, native: bool) -> WriteDisposition {
    match (count.cmp(&0), native) {
        (std::cmp::Ordering::Less, true) => WriteDisposition::Fail,
        (std::cmp::Ordering::Less, false) => WriteDisposition::StopError,
        (std::cmp::Ordering::Equal, true) => WriteDisposition::Retry,
        (std::cmp::Ordering::Equal, false) => WriteDisposition::StopEmpty,
        _ => WriteDisposition::Written,
    }
}

pub fn navigation_route(follows: bool, configured: i32, ducking: bool) -> i32 {
    if !follows {
        configured
    } else if ducking {
        0
    } else {
        3
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum FocusChannel {
    #[default]
    None,
    Media,
    Phone,
    Assistant,
    Other(i32),
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum FocusIntent {
    #[default]
    None,
    Gain,
    Transient,
    MayDuck,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct FocusSnapshot {
    pub media: i32,
    pub phone: i32,
    pub assistant: i32,
    pub held_channel: FocusChannel,
    pub granted: bool,
    pub media_gain: MediaGain,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum MediaGain {
    #[default]
    Full,
    Duck,
    Mute,
    Suspended,
}

impl FocusSnapshot {
    fn primary_channel(&self) -> FocusChannel {
        if self.phone > 0 {
            FocusChannel::Phone
        } else if self.assistant > 0 {
            FocusChannel::Assistant
        } else if self.media > 0 {
            FocusChannel::Media
        } else {
            FocusChannel::None
        }
    }
    pub fn holds_media(&self) -> bool {
        self.held_channel == FocusChannel::Media && self.granted
    }
    pub fn media_suspended(&self) -> bool {
        self.media_gain == MediaGain::Suspended
    }
    fn count(&mut self, channel: FocusChannel) -> Option<&mut i32> {
        match channel {
            FocusChannel::Media => Some(&mut self.media),
            FocusChannel::Phone => Some(&mut self.phone),
            FocusChannel::Assistant => Some(&mut self.assistant),
            _ => None,
        }
    }
    fn media_target(&self) -> MediaGain {
        if self.granted || self.media_suspended() {
            self.media_gain
        } else {
            MediaGain::Mute
        }
    }
    fn other_target(&self) -> MediaGain {
        if self.granted {
            MediaGain::Full
        } else {
            MediaGain::Mute
        }
    }
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum FocusEvent {
    Acquire,
    Release,
    DuckingLoss,
    TransientLoss,
    Gain,
    RequestGranted,
    RequestDenied,
    Close,
    PermanentLoss,
    MediaPlaybackResumed,
    MediaOutputStatus,
    SessionReset,
    SuspendMedia,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum FocusScope {
    #[default]
    Nothing,
    NewOutput,
    AllOutputs,
    SuspendMedia,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct FocusDecision {
    pub abandon: bool,
    pub new_request: bool,
    pub channel: FocusChannel,
    pub gain_intent: FocusIntent,
    pub media_gain: MediaGain,
    pub other_gain: MediaGain,
    pub scope: FocusScope,
}

fn suspend_media(state: &mut FocusSnapshot, decision: &mut FocusDecision) {
    state.media = 0;
    state.media_gain = MediaGain::Suspended;
    if state.held_channel == FocusChannel::Media {
        state.held_channel = FocusChannel::None;
        state.granted = false;
        decision.abandon = true;
    }
    decision.media_gain = MediaGain::Suspended;
    decision.scope = FocusScope::SuspendMedia;
}

pub fn focus_step(
    state: &mut FocusSnapshot,
    event: FocusEvent,
    channel: FocusChannel,
    enabled: bool,
    mute_transient: bool,
) -> FocusDecision {
    let mut decision = FocusDecision::default();
    match event {
        FocusEvent::Acquire | FocusEvent::Release => {
            if !enabled {
                return decision;
            }
            if channel == FocusChannel::Media && state.media_suspended() {
                if event == FocusEvent::Acquire {
                    decision.media_gain = MediaGain::Suspended;
                    decision.scope = FocusScope::NewOutput;
                }
                return decision;
            }
            {
                let Some(count) = state.count(channel) else {
                    return decision;
                };
                if event == FocusEvent::Acquire {
                    *count += 1
                } else {
                    *count = (*count - 1).max(0)
                }
            }
            let primary = state.primary_channel();
            if primary == FocusChannel::None {
                decision.abandon = state.held_channel != FocusChannel::None;
                state.held_channel = FocusChannel::None;
                state.granted = true;
                if !state.media_suspended() {
                    state.media_gain = MediaGain::Full;
                }
            } else if state.held_channel == primary && state.granted {
                if event == FocusEvent::Acquire {
                    decision.media_gain = state.media_target();
                    decision.other_gain = state.other_target();
                    decision.scope = FocusScope::NewOutput;
                }
            } else {
                decision.abandon = state.held_channel != FocusChannel::None;
                decision.new_request = true;
                decision.channel = primary;
                decision.gain_intent = match primary {
                    FocusChannel::Media => FocusIntent::Gain,
                    FocusChannel::Phone => FocusIntent::Transient,
                    FocusChannel::Assistant => FocusIntent::MayDuck,
                    _ => FocusIntent::None,
                };
            }
        }
        FocusEvent::DuckingLoss | FocusEvent::TransientLoss | FocusEvent::Gain => {
            match event {
                FocusEvent::Gain => {
                    state.granted = true;
                    if !state.media_suspended() {
                        state.media_gain = MediaGain::Full;
                    }
                }
                _ if state.media_suspended() => return decision,
                FocusEvent::DuckingLoss => state.media_gain = MediaGain::Duck,
                FocusEvent::TransientLoss if mute_transient => state.media_gain = MediaGain::Mute,
                _ => return decision,
            }
            decision.media_gain = state.media_target();
            decision.other_gain = state.other_target();
            decision.scope = FocusScope::AllOutputs;
        }
        FocusEvent::RequestGranted | FocusEvent::RequestDenied => {
            if !matches!(
                channel,
                FocusChannel::Media | FocusChannel::Phone | FocusChannel::Assistant
            ) {
                return decision;
            }
            state.held_channel = channel;
            state.granted = event == FocusEvent::RequestGranted;
            if !state.media_suspended() {
                state.media_gain = MediaGain::Full;
            }
            decision.media_gain = state.media_target();
            decision.other_gain = state.other_target();
            decision.scope = FocusScope::AllOutputs;
        }
        FocusEvent::Close => {
            state.media = 0;
            state.phone = 0;
            state.assistant = 0;
            state.media_gain = MediaGain::Full;
            if state.held_channel != FocusChannel::None {
                state.held_channel = FocusChannel::None;
                state.granted = true;
                decision.abandon = true;
            }
        }
        FocusEvent::PermanentLoss => {
            if channel == FocusChannel::Media && state.media > 0 {
                suspend_media(state, &mut decision);
            }
        }
        FocusEvent::SuspendMedia => suspend_media(state, &mut decision),
        FocusEvent::MediaPlaybackResumed | FocusEvent::SessionReset => {
            if state.media_suspended() {
                state.media_gain = MediaGain::Full;
            }
        }
        FocusEvent::MediaOutputStatus => decision.media_gain = state.media_target(),
    }
    decision
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct PromptSnapshot {
    pub ducked: bool,
    pub audible: i32,
    pub closed: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PromptEvent {
    Duck,
    Unduck,
    Audible,
    Silent,
    Close,
    DuckTimeout,
    AudioTimeout,
    MixedAudioTimeout,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PromptEffect {
    None,
    Acquire,
    Close,
    Delay { millis: i32 },
}

pub fn prompt_focus(
    state: &mut PromptSnapshot,
    event: PromptEvent,
    enabled: bool,
    held: bool,
) -> PromptEffect {
    match event {
        PromptEvent::Duck if !state.closed && enabled => {
            state.ducked = true;
            PromptEffect::Acquire
        }
        PromptEvent::Unduck => {
            state.ducked = false;
            if !state.closed && held && state.audible == 0 {
                PromptEffect::Delay { millis: 1_000 }
            } else {
                PromptEffect::None
            }
        }
        PromptEvent::Audible | PromptEvent::Silent => {
            state.audible = state
                .audible
                .wrapping_add(if event == PromptEvent::Audible { 1 } else { -1 })
                .max(0);
            if state.closed || !enabled {
                PromptEffect::None
            } else if event == PromptEvent::Audible {
                PromptEffect::Acquire
            } else if state.audible == 0 && !state.ducked && held {
                PromptEffect::Delay { millis: 400 }
            } else {
                PromptEffect::None
            }
        }
        PromptEvent::Close if !state.closed => {
            state.closed = true;
            PromptEffect::Close
        }
        PromptEvent::DuckTimeout => PromptEffect::Delay {
            millis: if state.audible > 0 { 60_000 } else { 30_000 },
        },
        PromptEvent::AudioTimeout => PromptEffect::Delay { millis: 60_000 },
        PromptEvent::MixedAudioTimeout => PromptEffect::Delay { millis: 30_000 },
        _ => PromptEffect::None,
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct FocusOutcomes {
    pub calls: i64,
    pub accepted: i64,
    pub rejected: i64,
    pub errors: i64,
    pub other: i64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct FocusDiagnostics {
    pub requests: FocusOutcomes,
    pub abandons: FocusOutcomes,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum FocusOutcome {
    Accepted,
    Rejected,
    Error,
    Other,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DiagnosticEvent {
    Snapshot,
    Request(FocusOutcome),
    Abandon(FocusOutcome),
}

pub fn focus_diagnostics(state: &mut FocusDiagnostics, event: DiagnosticEvent) -> Option<String> {
    let (counts, outcome) = match event {
        DiagnosticEvent::Snapshot => {
            let r = state.requests;
            let a = state.abandons;
            return Some(format!("requests={} granted={} rejected={} requestErrors={} requestOther={} abandonCalls={} abandonAccepted={} abandonRejected={} abandonErrors={} abandonOther={}",
                r.calls, r.accepted, r.rejected, r.errors, r.other,
                a.calls, a.accepted, a.rejected, a.errors, a.other));
        }
        DiagnosticEvent::Request(outcome) => (&mut state.requests, outcome),
        DiagnosticEvent::Abandon(outcome) => (&mut state.abandons, outcome),
    };
    counts.calls = counts.calls.saturating_add(1);
    let count = match outcome {
        FocusOutcome::Accepted => &mut counts.accepted,
        FocusOutcome::Rejected => &mut counts.rejected,
        FocusOutcome::Error => &mut counts.errors,
        FocusOutcome::Other => &mut counts.other,
    };
    *count = count.saturating_add(1);
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    fn step(state: &mut FocusSnapshot, event: FocusEvent, channel: FocusChannel) -> FocusDecision {
        focus_step(state, event, channel, true, true)
    }

    fn holding(channel: FocusChannel) -> FocusSnapshot {
        let mut state = FocusSnapshot::default();
        step(&mut state, FocusEvent::Acquire, FocusChannel::Media);
        step(&mut state, FocusEvent::RequestGranted, FocusChannel::Media);
        if channel != FocusChannel::Media {
            step(&mut state, FocusEvent::Acquire, channel);
            step(&mut state, FocusEvent::RequestGranted, channel);
        }
        state
    }

    #[test]
    fn permanent_loss_on_phone_request_is_noop_and_phone_stays_full() {
        for channel in [
            FocusChannel::Phone,
            FocusChannel::Assistant,
            FocusChannel::None,
            FocusChannel::Other(7),
        ] {
            let mut state = holding(FocusChannel::Phone);
            let before = state;
            let decision = step(&mut state, FocusEvent::PermanentLoss, channel);
            assert_eq!(decision, FocusDecision::default());
            assert_eq!(state, before);
            let output = step(&mut state, FocusEvent::Acquire, FocusChannel::Phone);
            assert_eq!(output.other_gain, MediaGain::Full);
            assert_eq!(output.scope, FocusScope::NewOutput);
        }
    }

    #[test]
    fn phone_release_after_lost_phone_request_requests_media() {
        let mut state = holding(FocusChannel::Phone);
        step(&mut state, FocusEvent::PermanentLoss, FocusChannel::Phone);
        let release = step(&mut state, FocusEvent::Release, FocusChannel::Phone);
        assert!(release.abandon && release.new_request);
        assert_eq!(
            (release.channel, release.gain_intent),
            (FocusChannel::Media, FocusIntent::Gain)
        );
        let granted = step(&mut state, FocusEvent::RequestGranted, FocusChannel::Media);
        assert_eq!(granted.media_gain, MediaGain::Full);
        assert!(state.holds_media() && !state.media_suspended());
    }

    #[test]
    fn permanent_loss_on_media_suspends() {
        let mut state = holding(FocusChannel::Media);
        let decision = step(&mut state, FocusEvent::PermanentLoss, FocusChannel::Media);
        assert!(decision.abandon && !decision.new_request);
        assert_eq!(decision.media_gain, MediaGain::Suspended);
        assert_eq!(decision.scope, FocusScope::SuspendMedia);
        assert_eq!(state.media, 0);
        assert!(state.media_suspended() && !state.holds_media());
        let mut idle = FocusSnapshot::default();
        assert_eq!(
            step(&mut idle, FocusEvent::PermanentLoss, FocusChannel::Media),
            FocusDecision::default()
        );
        assert!(!idle.media_suspended());
    }

    #[test]
    fn session_reset_clears_suspended_without_abandon() {
        let mut state = holding(FocusChannel::Media);
        step(&mut state, FocusEvent::PermanentLoss, FocusChannel::Media);
        let suspended = state;
        assert_eq!(
            step(&mut state, FocusEvent::SessionReset, FocusChannel::None),
            FocusDecision::default()
        );
        assert_eq!(
            state,
            FocusSnapshot {
                media_gain: MediaGain::Full,
                ..suspended
            }
        );
        let acquire = step(&mut state, FocusEvent::Acquire, FocusChannel::Media);
        assert!(acquire.new_request && !acquire.abandon);
        let mut ducked = holding(FocusChannel::Media);
        step(&mut ducked, FocusEvent::DuckingLoss, FocusChannel::None);
        let before = ducked;
        step(&mut ducked, FocusEvent::SessionReset, FocusChannel::None);
        assert_eq!(ducked, before);
    }

    #[test]
    fn suspend_media_command_suspends_without_media_count() {
        let mut idle = FocusSnapshot::default();
        let decision = step(&mut idle, FocusEvent::SuspendMedia, FocusChannel::None);
        assert_eq!(
            (decision.media_gain, decision.scope, decision.abandon),
            (MediaGain::Suspended, FocusScope::SuspendMedia, false)
        );
        assert!(idle.media_suspended());
        let acquire = step(&mut idle, FocusEvent::Acquire, FocusChannel::Media);
        assert_eq!(
            (acquire.media_gain, acquire.scope, acquire.new_request),
            (MediaGain::Suspended, FocusScope::NewOutput, false)
        );
        let mut held = holding(FocusChannel::Media);
        let decision = step(&mut held, FocusEvent::SuspendMedia, FocusChannel::None);
        assert!(decision.abandon && held.media_suspended() && !held.holds_media());
        step(
            &mut held,
            FocusEvent::MediaPlaybackResumed,
            FocusChannel::None,
        );
        assert!(!held.media_suspended());
    }

    #[test]
    fn request_denied_only_mutes() {
        let mut state = FocusSnapshot::default();
        step(&mut state, FocusEvent::Acquire, FocusChannel::Media);
        let denied = step(&mut state, FocusEvent::RequestDenied, FocusChannel::Media);
        assert_eq!(
            (denied.media_gain, denied.other_gain, denied.scope),
            (MediaGain::Mute, MediaGain::Mute, FocusScope::AllOutputs)
        );
        assert!(!denied.abandon && !state.media_suspended());
        assert_eq!(state.media, 1);
    }
}
