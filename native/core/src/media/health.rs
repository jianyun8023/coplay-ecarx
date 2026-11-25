//! Session diagnostics; no playback decisions or retained platform resources.

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum Phase {
    #[default]
    Running,
    Closing,
    Final,
}

/// Named persistence snapshot. The platform alone owns its serialized representation.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct HealthSnapshot {
    pub audio_rx: i64,
    pub audio_queue_drops: i64,
    pub underruns: i64,
    pub write_errors: i64,
    pub zero_writes: i64,
    pub partial_writes: i64,
    pub decoder_drops: i64,
    pub rebuffers: i64,
    pub video_rx: i64,
    pub video_rendered: i64,
    pub video_recoveries: i64,
    pub video_codec_errors: i64,
    pub video_queue_drops: i64,
    pub audio_ended: i64,
    pub video_ended: i64,
    pub written_frames: i64,
    pub last_report: i64,
    pub last_anomaly: i64,
    pub phase: Phase,
    pub active: i64,
    pub dirty: bool,
    pub anomaly_seen: bool,
    pub initialized: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct AudioPrevious {
    pub underruns: i64,
    pub decoder_drops: i64,
    pub rebuffers: i64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct AudioSample {
    pub audio_rx: i64,
    pub audio_queue_drops: i64,
    pub underruns: i64,
    pub write_errors: i64,
    pub zero_writes: i64,
    pub partial_writes: i64,
    pub decoder_drops: i64,
    pub rebuffers: i64,
    pub written_frames: i64,
    pub ended: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct VideoSample {
    pub rx: i64,
    pub rendered: i64,
    pub recoveries: i64,
    pub codec_errors: i64,
    pub queue_drops: i64,
    pub ended: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum HealthEvent {
    WorkerStarted,
    Audio(AudioSample),
    Video(VideoSample),
    Close,
    Summary,
    TrackChanged,
}

const INTERVAL_MS: i64 = 60_000;

fn summary(s: &HealthSnapshot) -> String {
    format!("Media health totals audioRx={} audioQueueDrops={} underruns={} writeErrors={} zeroWrites={} partialWrites={} decoderDrops={} rebuffers={} videoRx={} videoRendered={} videoRecoveries={} videoCodecErrors={} videoQueueDrops={} audioEnded={} videoEnded={} writtenFrames={} pendingWorkers={} closing={} final={}",
        s.audio_rx, s.audio_queue_drops, s.underruns, s.write_errors, s.zero_writes, s.partial_writes, s.decoder_drops, s.rebuffers, s.video_rx, s.video_rendered, s.video_recoveries, s.video_codec_errors, s.video_queue_drops, s.audio_ended, s.video_ended, s.written_frames,
        s.active, s.phase != Phase::Running, s.phase == Phase::Final)
}

pub fn step(
    s: &mut HealthSnapshot,
    previous: &mut AudioPrevious,
    event: HealthEvent,
    now: i64,
) -> Option<String> {
    if event == HealthEvent::Summary {
        return Some(summary(s));
    }
    if s.phase == Phase::Final {
        return None;
    }
    // The output track has its own underrun origin; decoder drops/rebuffers belong to the renderer.
    if event == HealthEvent::TrackChanged {
        previous.underruns = 0;
        return None;
    }
    if !s.initialized {
        s.initialized = true;
        s.last_report = now;
    }
    let mut delta = [0i64; 16];
    let mut ended = false;
    match event {
        HealthEvent::WorkerStarted => {
            s.active += 1;
            return None;
        }
        HealthEvent::Audio(v) => {
            delta[0] = v.audio_rx;
            delta[1] = v.audio_queue_drops;
            delta[2] = v.underruns;
            delta[3] = v.write_errors;
            delta[4] = v.zero_writes;
            delta[5] = v.partial_writes;
            delta[2] = if v.underruns >= previous.underruns {
                v.underruns - previous.underruns
            } else {
                v.underruns
            };
            previous.underruns = v.underruns;
            delta[6] = if v.decoder_drops >= previous.decoder_drops {
                v.decoder_drops - previous.decoder_drops
            } else {
                v.decoder_drops
            };
            previous.decoder_drops = v.decoder_drops;
            delta[7] = if v.rebuffers >= previous.rebuffers {
                v.rebuffers - previous.rebuffers
            } else {
                v.rebuffers
            };
            previous.rebuffers = v.rebuffers;
            delta[15] = v.written_frames;
            ended = v.ended;
            delta[13] = ended as i64;
        }
        HealthEvent::Video(v) => {
            delta[8] = v.rx;
            delta[9] = v.rendered;
            delta[10] = v.recoveries;
            delta[11] = v.codec_errors;
            delta[12] = v.queue_drops;
            ended = v.ended;
            delta[14] = ended as i64;
        }
        HealthEvent::Close => {
            if s.phase != Phase::Running {
                return None;
            }
            s.phase = Phase::Closing;
        }
        HealthEvent::Summary | HealthEvent::TrackChanged => unreachable!(),
    }
    if ended {
        s.active = (s.active - 1).max(0);
    }
    s.audio_rx = s.audio_rx.saturating_add(delta[0].max(0));
    s.audio_queue_drops = s.audio_queue_drops.saturating_add(delta[1].max(0));
    s.underruns = s.underruns.saturating_add(delta[2].max(0));
    s.write_errors = s.write_errors.saturating_add(delta[3].max(0));
    s.zero_writes = s.zero_writes.saturating_add(delta[4].max(0));
    s.partial_writes = s.partial_writes.saturating_add(delta[5].max(0));
    s.decoder_drops = s.decoder_drops.saturating_add(delta[6].max(0));
    s.rebuffers = s.rebuffers.saturating_add(delta[7].max(0));
    s.video_rx = s.video_rx.saturating_add(delta[8].max(0));
    s.video_rendered = s.video_rendered.saturating_add(delta[9].max(0));
    s.video_recoveries = s.video_recoveries.saturating_add(delta[10].max(0));
    s.video_codec_errors = s.video_codec_errors.saturating_add(delta[11].max(0));
    s.video_queue_drops = s.video_queue_drops.saturating_add(delta[12].max(0));
    s.audio_ended = s.audio_ended.saturating_add(delta[13].max(0));
    s.video_ended = s.video_ended.saturating_add(delta[14].max(0));
    s.written_frames = s.written_frames.saturating_add(delta[15].max(0));
    let anomaly = [1, 2, 3, 4, 6, 7, 10, 11, 12].iter().any(|&i| delta[i] > 0);
    let first_anomaly = anomaly && !s.anomaly_seen;
    if delta.iter().any(|&v| v > 0) {
        s.dirty = true;
    }
    let final_sample = s.phase == Phase::Closing && s.active == 0;
    if final_sample {
        s.phase = Phase::Final;
    }
    // Normal and repeated-anomaly output share a one-minute budget. The first anomaly is immediate.
    if event == HealthEvent::Close
        || final_sample
        || first_anomaly
        || (s.dirty && now - s.last_report >= INTERVAL_MS)
    {
        if anomaly {
            s.anomaly_seen = true;
            s.last_anomaly = now;
        }
        s.last_report = now;
        s.dirty = false;
        return Some(summary(s));
    }
    None
}
