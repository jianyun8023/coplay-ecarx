//! The audio renderer's platform-output buffer accounting (Kotlin's old `AudioBufferProgress`):
//! it tracks the unsigned AudioTrack/AAudio head across wrap without flushing queued sound, and
//! decides the music rebuffer. Kotlin still performs the writes and owns the platform output.

pub fn duck_output_may_notify(
    ducked: bool,
    session_closing: bool,
    released_current: bool,
    owner_present: bool,
) -> bool {
    ducked || released_current || (!session_closing && !owner_present)
}

/// The device may grant a smaller track than requested; the start level must stay inside it.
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

    /// A freshly built output starts from zero without releasing the native owner.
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

    /// Applied only after the platform play/pause action succeeds.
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

    /// Bytes written but not yet played. `raw_head` is the platform's unsigned 32-bit position.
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

// ---- Audio focus policy ----
// The platform persists snapshots and reports actual grant/listener facts; plans do not grant focus.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum FocusChannel {
    #[default]
    None,
    Media,
    Phone,
    Assistant,
    /// An unrecognized channel restored by the platform; it cannot acquire focus.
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

/// Per-channel output counts, the channel of the request Kotlin still holds (0 none), the reported
/// grant fact and the media gain level. This is the business view of the six-word JNI token.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct FocusSnapshot {
    pub media: i32,
    pub phone: i32,
    pub assistant: i32,
    pub held_channel: FocusChannel,
    pub granted: bool,
    pub media_gain: MediaGain,
}

/// Gain levels returned to the platform: full volume, duck to 0.2 or mute.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum MediaGain {
    #[default]
    Full,
    Duck,
    Mute,
}

impl FocusSnapshot {
    /// Phone outranks assistant outranks media.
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
    /// CarPlay music holds granted focus now, so the car's audio controller already plays Android.
    pub fn holds_media(&self) -> bool {
        self.held_channel == FocusChannel::Media && self.granted
    }
    fn count(&mut self, channel: FocusChannel) -> Option<&mut i32> {
        match channel {
            FocusChannel::Media => Some(&mut self.media),
            FocusChannel::Phone => Some(&mut self.phone),
            FocusChannel::Assistant => Some(&mut self.assistant),
            _ => None,
        }
    }
    /// A rejected request silences every channel; an ordinary duck lowers only media.
    fn media_target(&self) -> MediaGain {
        if self.granted {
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

/// One reported focus fact. The numeric codes exist only at the JNI boundary.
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
}

/// Outputs a plan's gains apply to.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum FocusScope {
    #[default]
    Nothing,
    NewOutput,
    AllOutputs,
}

/// One platform action plan. A new request's gains arrive with the reported result, never the plan.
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

/// The focus policy itself, expressed over named state, events and actions. A new request's gains
/// arrive with the reported result, never with the plan.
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
                state.media_gain = MediaGain::Full;
            } else if state.held_channel == primary && state.granted {
                // The held request already covers the primary channel; a new output only joins it.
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
                FocusEvent::DuckingLoss => state.media_gain = MediaGain::Duck,
                FocusEvent::TransientLoss if mute_transient => state.media_gain = MediaGain::Mute,
                FocusEvent::TransientLoss => return decision,
                _ => {
                    state.granted = true;
                    state.media_gain = MediaGain::Full;
                }
            }
            // Kotlin skips only successfully applied gains; unchanged targets may need a retry.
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
            state.media_gain = MediaGain::Full;
            decision.media_gain = state.media_target();
            decision.other_gain = state.other_target();
            decision.scope = FocusScope::AllOutputs;
        }
        FocusEvent::Close => {
            state.media = 0;
            state.phone = 0;
            state.assistant = 0;
            if state.held_channel != FocusChannel::None {
                state.held_channel = FocusChannel::None;
                state.granted = true;
                state.media_gain = MediaGain::Full;
                decision.abandon = true;
            }
        }
    }
    decision
}

/// Persisted navigation prompt facts. No platform request or runnable is retained here.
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
