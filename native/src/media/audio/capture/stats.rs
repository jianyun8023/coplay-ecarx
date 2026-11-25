//! Capture diagnostics and resumable counters; no PCM survives a level scan.
/// The host persists this snapshot between calls; array slots and floating-point bit encoding
/// belong to its adapter. `Stats` remains the sole owner of updates and report-window decisions.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct StatsState {
    pub window_start_ns: i64,
    pub read_start_ns: i64,
    pub read_bytes: i64,
    pub reads: i64,
    pub zero_reads: i64,
    pub read_errors: i64,
    pub max_read_ns: i64,
    pub encoded: i64,
    pub encode_empty: i64,
    pub sent: i64,
    pub send_errors: i64,
    pub last_sent_ns: i64,
    pub max_send_gap_ns: i64,
    pub peak: i64,
    pub samples: i64,
    pub square_sum: f64,
    pub zero_samples: i64,
    pub clipped_samples: i64,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum StatsEvent {
    ReadStarted,
    ReadCompleted { bytes: i64 },
    Encoded { packets: i64, empty: i64 },
    Sent,
    SendFailed,
    ResetWindow,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Dbfs {
    NoSamples,
    Silent,
    Value(i64),
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct StatsReport {
    pub read_bytes: i64,
    pub reads: i64,
    pub zero_reads: i64,
    pub read_errors: i64,
    pub max_read_ms: i64,
    pub encoded: i64,
    pub encode_empty: i64,
    pub sent: i64,
    pub send_errors: i64,
    pub max_send_gap_ms: i64,
    pub peak: i64,
    pub peak_dbfs: Dbfs,
    pub rms_dbfs: Dbfs,
    pub zero_sample_percent: Option<i64>,
    pub clipped_samples: i64,
}

pub struct Stats(StatsState);

impl Stats {
    pub fn new(now: i64) -> Self {
        Self(StatsState {
            window_start_ns: now,
            read_start_ns: now,
            read_bytes: 0,
            reads: 0,
            zero_reads: 0,
            read_errors: 0,
            max_read_ns: 0,
            encoded: 0,
            encode_empty: 0,
            sent: 0,
            send_errors: 0,
            last_sent_ns: i64::MIN,
            max_send_gap_ns: 0,
            peak: 0,
            samples: 0,
            square_sum: 0.0,
            zero_samples: 0,
            clipped_samples: 0,
        })
    }

    pub fn from_state(state: StatsState) -> Self {
        Self(state)
    }

    pub fn state(&self) -> StatsState {
        self.0
    }

    pub fn event(&mut self, event: StatsEvent, now: i64) {
        let s = &mut self.0;
        match event {
            StatsEvent::ReadStarted => s.read_start_ns = now,
            StatsEvent::ReadCompleted { bytes: value } => {
                s.reads = s.reads.wrapping_add(1);
                s.max_read_ns = s.max_read_ns.max(now.wrapping_sub(s.read_start_ns).max(0));
                if value > 0 {
                    s.read_bytes = s.read_bytes.wrapping_add(value);
                } else if value == 0 {
                    s.zero_reads = s.zero_reads.wrapping_add(1);
                } else {
                    s.read_errors = s.read_errors.wrapping_add(1);
                }
            }
            StatsEvent::Encoded {
                packets: value,
                empty: extra,
            } => {
                s.encoded = s.encoded.wrapping_add(value.max(0));
                s.encode_empty = s.encode_empty.wrapping_add(extra.max(0));
            }
            StatsEvent::Sent => {
                if s.last_sent_ns != i64::MIN {
                    s.max_send_gap_ns = s
                        .max_send_gap_ns
                        .max(now.wrapping_sub(s.last_sent_ns).max(0));
                }
                s.last_sent_ns = now;
                s.sent = s.sent.wrapping_add(1);
            }
            StatsEvent::SendFailed => s.send_errors = s.send_errors.wrapping_add(1),
            StatsEvent::ResetWindow => {
                let (read_start, last_sent) = (s.read_start_ns, s.last_sent_ns);
                *self = Self::new(now);
                self.0.read_start_ns = read_start;
                self.0.last_sent_ns = last_sent;
            }
        }
    }

    pub fn level(&mut self, pcm: &[u8]) {
        let s = &mut self.0;
        let mut squares = s.square_sum;
        for pair in pcm.chunks_exact(2) {
            let sample = i16::from_le_bytes([pair[0], pair[1]]) as i32;
            s.peak = s.peak.max(sample.abs() as i64);
            s.samples = s.samples.wrapping_add(1);
            squares += (sample as f64) * (sample as f64);
            if sample == 0 {
                s.zero_samples = s.zero_samples.wrapping_add(1);
            }
            if sample == i16::MIN as i32 || sample == i16::MAX as i32 {
                s.clipped_samples = s.clipped_samples.wrapping_add(1);
            }
        }
        s.square_sum = squares;
    }

    pub fn snapshot(&mut self, now: i64, ended: bool) -> Option<StatsReport> {
        if !ended && now.wrapping_sub(self.0.window_start_ns) < 5_000_000_000 {
            return None;
        }
        let s = self.0;
        let squares = s.square_sum;
        let rms = if s.samples == 0 {
            Dbfs::NoSamples
        } else if squares == 0.0 {
            Dbfs::Silent
        } else {
            Dbfs::Value(
                (10.0 * (squares / s.samples as f64 / (32768.0 * 32768.0)).log10() + 0.5).floor()
                    as i64,
            )
        };
        let out = StatsReport {
            read_bytes: s.read_bytes,
            reads: s.reads,
            zero_reads: s.zero_reads,
            read_errors: s.read_errors,
            max_read_ms: s.max_read_ns / 1_000_000,
            encoded: s.encoded,
            encode_empty: s.encode_empty,
            sent: s.sent,
            send_errors: s.send_errors,
            max_send_gap_ms: s.max_send_gap_ns / 1_000_000,
            peak: s.peak,
            peak_dbfs: peak_dbfs(s.peak),
            rms_dbfs: rms,
            zero_sample_percent: if s.samples == 0 {
                None
            } else {
                Some(s.zero_samples.wrapping_mul(100) / s.samples)
            },
            clipped_samples: s.clipped_samples,
        };
        Some(out)
    }
}

pub fn peak_dbfs(peak: i64) -> Dbfs {
    if peak <= 0 {
        Dbfs::Silent
    } else {
        Dbfs::Value((20.0 * (peak as f64 / 32768.0).log10() + 0.5).floor() as i64)
    }
}
