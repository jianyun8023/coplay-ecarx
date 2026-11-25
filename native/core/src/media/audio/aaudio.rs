//! PCM gain, resampling and input-frame playback accounting for an audio renderer's output.
//! AAudio resources and JNI live in `platform::media::aaudio`.
//!
//! Two things AudioTrack does and AAudio does not are done here: the focus ducking volume becomes a
//! PCM gain, and the music clock trim (`setPlaybackRate`) becomes linear-interpolation resampling. The
//! playback head is reported in the renderer's own (input) frames, so its buffer accounting is unchanged.

use std::collections::VecDeque;

/// Resamples by `in_rate / out_rate` with linear interpolation; the position carries across blocks.
struct Resampler {
    channels: usize,
    /// Input frames advanced per output frame: playback rate / nominal rate.
    step: f64,
    position: f64,
    last: Vec<i16>,
}

impl Resampler {
    fn new(channels: usize) -> Resampler {
        Resampler {
            channels,
            step: 1.0,
            position: 0.0,
            last: vec![0; channels],
        }
    }

    fn set_step(&mut self, step: f64) {
        self.step = step.clamp(0.9, 1.1);
    }

    fn is_identity(&self) -> bool {
        self.step == 1.0 && self.position == 0.0
    }

    /// Keeps the block's last frame while unresampled, so a later rate change starts without a click.
    fn remember(&mut self, input: &[i16]) {
        let frames = input.len() / self.channels;
        if frames > 0 {
            self.last
                .copy_from_slice(&input[(frames - 1) * self.channels..frames * self.channels]);
        }
    }

    /// Appends the resampled frames of `input` (interleaved) to `out`.
    fn process(&mut self, input: &[i16], out: &mut Vec<i16>) {
        let frames = input.len() / self.channels;
        if frames == 0 {
            return;
        }
        // Position 0 is the last frame of the previous block; 1 is the first frame of this one.
        let sample = |frame: isize, channel: usize, last: &[i16]| -> f32 {
            if frame < 0 {
                last[channel] as f32
            } else {
                input[frame as usize * self.channels + channel] as f32
            }
        };
        while self.position < frames as f64 {
            let base = self.position.floor();
            let fraction = (self.position - base) as f32;
            let index = base as isize - 1;
            for channel in 0..self.channels {
                let a = sample(index, channel, &self.last);
                let b = sample(index + 1, channel, &self.last);
                out.push(
                    (a + (b - a) * fraction)
                        .round()
                        .clamp(i16::MIN as f32, i16::MAX as f32) as i16,
                );
            }
            self.position += self.step;
        }
        self.position -= frames as f64;
        self.last
            .copy_from_slice(&input[(frames - 1) * self.channels..frames * self.channels]);
    }
}

/// Immutable per-block conversion: newly queued PCM must never reinterpret old playback.
#[derive(Default)]
struct PlaybackHead {
    spans: VecDeque<(i64, i64, i64, i64)>, // output start/end, input start/end
    input_frames: i64,
    output_frames: i64,
    submitted_frames: i64,
    played: i64,
}

impl PlaybackHead {
    /// Mapping segments kept before coalescing. A head that advances reclaims spans in `read`,
    /// so steady state stays far below this; the limit only bounds a stalled head fed by
    /// successful writes, where nothing would otherwise be reclaimed.
    const SPAN_LIMIT: usize = 1024;

    fn accept(&mut self, input: i64, output: i64) {
        let input_end = self.input_frames + input;
        let output_end = self.output_frames + output;
        self.spans
            .push_back((self.output_frames, output_end, self.input_frames, input_end));
        self.input_frames = input_end;
        self.output_frames = output_end;
        // Coalesce the newest adjacent spans into their combined range. A merged range never
        // marks anything played — `played` still only advances through `read` — and the mapping
        // stays exact while the merged segments are collinear; a rate change between them only
        // smooths the played-position estimate inside this already-stalled region.
        while self.spans.len() > Self::SPAN_LIMIT {
            let Some(second) = self.spans.pop_back() else {
                break;
            };
            let Some(first) = self.spans.pop_back() else {
                self.spans.push_back(second);
                break;
            };
            debug_assert_eq!(first.1, second.0);
            self.spans.push_back((first.0, second.1, first.2, second.3));
        }
    }

    fn read(&mut self, hardware: i64) -> i64 {
        // AAudio can advance through silence on underrun. Pending software PCM is not played.
        let read = hardware.max(0).min(self.submitted_frames);
        while let Some(&(start, end, input_start, input_end)) = self.spans.front() {
            if read < start {
                break;
            }
            let mapped = if read >= end {
                input_end
            } else {
                // Widen before multiplying: 48 kHz sessions can overflow i64 in under 18 hours.
                input_start
                    + (((read - start) as i128 * (input_end - input_start) as i128)
                        / (end - start) as i128) as i64
            };
            self.played = self.played.max(mapped);
            if read < end {
                break;
            }
            self.spans.pop_front();
        }
        self.played
    }

    fn flush(&mut self) {
        // AAudio's hardware counters survive flush. Drop the unsubmitted software tail,
        // and begin a new input epoch at the end of all previously submitted PCM.
        self.spans.clear();
        self.input_frames = 0;
        self.output_frames = self.submitted_frames;
        self.played = 0;
    }
}

pub struct Output {
    channels: usize,
    sample_rate: i32,
    gain: f32,
    resampler: Resampler,
    scratch: Vec<i16>,
    resampled: Vec<i16>,
    pending_offset: usize,
    head: PlaybackHead,
}

impl Output {
    /// The host validates mono/stereo PCM16 and a positive sample rate before opening its stream.
    pub fn new(channels: usize, sample_rate: i32) -> Self {
        Self {
            channels,
            sample_rate,
            gain: 1.0,
            resampler: Resampler::new(channels),
            scratch: Vec::new(),
            resampled: Vec::new(),
            pending_offset: 0,
            head: PlaybackHead::default(),
        }
    }

    pub fn frame_bytes(&self) -> usize {
        2 * self.channels
    }

    pub fn sample_rate(&self) -> i32 {
        self.sample_rate
    }

    pub fn frames_read(&mut self, hardware: i64) -> i64 {
        self.head.read(hardware)
    }

    pub fn set_gain(&mut self, gain: f32) {
        self.gain = gain.clamp(0.0, 1.0);
    }

    pub fn set_rate(&mut self, rate: i32) {
        self.resampler
            .set_step(rate as f64 / self.sample_rate as f64);
    }

    /// Returns false on backpressure; the pending PCM and resampler state belong to this worker.
    fn drain(&mut self, write: &mut impl FnMut(&[u8], i32) -> i32) -> Result<bool, i32> {
        while self.pending_offset < self.resampled.len() {
            let remaining = (self.resampled.len() - self.pending_offset) / self.channels;
            let result = write(
                // The initialized i16 storage is borrowed only for this synchronous write.
                unsafe {
                    std::slice::from_raw_parts(
                        self.resampled
                            .as_ptr()
                            .add(self.pending_offset)
                            .cast::<u8>(),
                        remaining * self.channels * 2,
                    )
                },
                remaining as i32,
            );
            if result < 0 {
                return Err(result);
            }
            if result == 0 {
                return Ok(false);
            }
            self.pending_offset += result as usize * self.channels;
            self.head.submitted_frames += result as i64;
        }
        self.resampled.clear();
        self.pending_offset = 0;
        Ok(true)
    }

    /// Offers interleaved PCM16 to a synchronous writer. The slice is valid only during the
    /// callback; return accepted frames (at most the offered count), zero for backpressure, or
    /// a negative hardware error. The identity path borrows the original input without copying.
    /// Transformed input is consumed once and its unsubmitted tail is retained across calls.
    pub fn write(
        &mut self,
        bytes: &[u8],
        mut write: impl FnMut(&[u8], i32) -> i32,
    ) -> Result<usize, i32> {
        if !self.drain(&mut write)? || bytes.is_empty() {
            return Ok(0);
        }
        let frame_bytes = 2 * self.channels;
        let frames = bytes.len() / frame_bytes;
        if self.gain >= 1.0 && self.resampler.is_identity() {
            let mut written = 0;
            while written < frames {
                let result = write(
                    &bytes[written * frame_bytes..frames * frame_bytes],
                    (frames - written) as i32,
                );
                if result < 0 {
                    return Err(result);
                }
                if result == 0 {
                    break;
                }
                written += result as usize;
                self.head.accept(result as i64, result as i64);
                self.head.submitted_frames += result as i64;
            }
            if written > 0 {
                let mut tail = [0i16; 2];
                for (channel, sample) in tail[..self.channels].iter_mut().enumerate() {
                    let at = (written - 1) * frame_bytes + channel * 2;
                    *sample = i16::from_le_bytes([bytes[at], bytes[at + 1]]);
                }
                self.resampler.remember(&tail[..self.channels]);
            }
            return Ok(written * frame_bytes);
        }
        self.scratch.clear();
        self.scratch.extend(
            bytes
                .chunks_exact(2)
                .map(|s| i16::from_le_bytes([s[0], s[1]])),
        );
        if self.gain < 1.0 {
            for sample in &mut self.scratch {
                *sample = (*sample as f32 * self.gain) as i16;
            }
        }
        if self.resampler.is_identity() {
            self.resampler.remember(&self.scratch);
            std::mem::swap(&mut self.scratch, &mut self.resampled);
        } else {
            self.resampler.process(&self.scratch, &mut self.resampled);
        }
        self.head
            .accept(frames as i64, (self.resampled.len() / self.channels) as i64);
        // Consume the input once; a partial write retains output, never reprocesses input.
        self.drain(&mut write)?;
        Ok(bytes.len())
    }

    /// Commit a successful hardware flush. A failed hardware flush must leave this state intact.
    pub fn discard_pending(&mut self) {
        self.head.flush();
        self.resampled.clear();
        self.pending_offset = 0;
        let step = self.resampler.step;
        self.resampler = Resampler::new(self.channels);
        self.resampler.set_step(step);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn renderer(channels: usize, gain: f32, step: f64) -> Output {
        let mut out = Output::new(channels, 48000);
        out.set_gain(gain);
        out.resampler.set_step(step);
        out
    }

    #[test]
    fn resampled_writes_do_not_look_like_a_hardware_wrap_to_the_scheduler() {
        use crate::media::audio::scheduler::AudioBufferProgress;
        let mut out = renderer(2, 1.0, 1.0);
        let mut scheduler = AudioBufferProgress::new(4);
        let first = vec![0; 14800 * 4];
        scheduler.written(out.write(&first, |_, frames| frames).unwrap() as i32);
        assert_eq!(scheduler.queued_bytes(out.head.read(10000) as i32), 19200);
        out.set_rate(47952);
        let next = vec![0; 1024 * 4];
        scheduler.written(out.write(&next, |_, frames| frames).unwrap() as i32);
        assert_eq!(out.head.output_frames, 14800 + 1026);
        for _ in 0..3 {
            assert_eq!(out.head.read(10000), 10000);
            assert_eq!(scheduler.queued_bytes(out.head.read(10000) as i32), 23296);
        }
        for rate in [48048.0, 47952.0, 48000.0] {
            out.resampler.set_step(rate / 48000.0);
            scheduler.written(out.write(&next, |_, frames| frames).unwrap() as i32);
            assert_eq!(out.head.read(10000), 10000);
        }
        assert_eq!(
            scheduler.queued_bytes(out.head.read(10000) as i32),
            23296 + 3 * 4096
        );
        assert_eq!(
            scheduler.queued_bytes(out.head.read(out.head.submitted_frames) as i32),
            0
        );
        let hardware_epoch = out.head.submitted_frames;
        out.discard_pending();
        scheduler.reset();
        assert_eq!(out.head.read(hardware_epoch), 0);
        scheduler.written(out.write(&next, |_, frames| frames).unwrap() as i32);
        assert_eq!(
            scheduler.queued_bytes(out.head.read(hardware_epoch) as i32),
            4096
        );
        assert_eq!(
            scheduler.queued_bytes(out.head.read(out.head.submitted_frames) as i32),
            0
        );
    }

    #[test]
    fn queued_rate_changes_never_reinterpret_already_played_frames() {
        let mut head = PlaybackHead::default();
        head.accept(14800, 14800);
        head.submitted_frames = 14800;
        assert_eq!(head.read(10000), 10000);
        head.accept(1024, 1026);
        head.submitted_frames += 1026;
        assert_eq!(head.read(10000), 10000);
        assert_eq!(head.read(14800 + 513), 14800 + 512);
        head.accept(1024, 1022);
        head.submitted_frames += 1022;
        assert_eq!(head.read(14800 + 1026 + 511), 14800 + 1024 + 512);
        assert_eq!(head.read(head.submitted_frames), 14800 + 2048);
        assert!(head.spans.is_empty());
    }

    /// The issue #110 probe as a persistent regression: playback started, the hardware head
    /// pinned at zero, and every platform write succeeding. The span structure must stay bounded
    /// without ever marking the stalled PCM played, and a recovered head must still map exactly.
    #[test]
    fn stalled_head_with_continued_writes_stays_bounded_and_never_fakes_played() {
        let mut out = renderer(2, 1.0, 1.0);
        let block = vec![0u8; 4096]; // 1024 stereo frames, the issue's probe block
        for _ in 0..16 {
            out.write(&block, |_, frames| frames).unwrap();
        }
        assert_eq!(out.head.read(0), 0);
        for _ in 0..100_000 {
            out.write(&block, |_, frames| frames).unwrap();
            out.head.read(0);
        }
        assert!(
            out.head.spans.len() <= PlaybackHead::SPAN_LIMIT,
            "spans={}",
            out.head.spans.len()
        );
        assert_eq!(out.head.played, 0);
        assert_eq!(
            out.head.read(out.head.submitted_frames),
            out.head.input_frames
        );
        assert!(out.head.spans.is_empty());
    }

    #[test]
    fn stalled_head_stays_bounded_across_rate_changes_and_recovers_exactly() {
        let mut out = renderer(2, 1.0, 1.0);
        let block = vec![0u8; 4096];
        for _ in 0..50_000 {
            out.resampler.set_step(48048.0 / 48000.0);
            out.write(&block, |_, frames| frames).unwrap();
            out.resampler.set_step(47952.0 / 48000.0);
            out.write(&block, |_, frames| frames).unwrap();
            out.head.read(0);
        }
        assert!(
            out.head.spans.len() <= PlaybackHead::SPAN_LIMIT,
            "spans={}",
            out.head.spans.len()
        );
        assert_eq!(out.head.played, 0);
        assert_eq!(
            out.head.read(out.head.submitted_frames),
            out.head.input_frames
        );
    }

    #[test]
    fn long_sessions_widen_multiplication_and_only_wrap_at_jni_boundary() {
        let mut head = PlaybackHead::default();
        let count = 10_000_000_000;
        head.accept(count, count + 1000);
        head.submitted_frames = count + 1000;
        assert_eq!(head.read(5_000_000_500), 5_000_000_000);
        assert_eq!(head.read(count + 1000), count);
        assert_eq!(head.played as i32, count as i32);
    }

    #[test]
    fn partial_submission_and_flush_do_not_leave_a_phantom_output_tail() {
        let mut out = renderer(1, 0.2, 0.99);
        let bytes = vec![0; 200];
        let mut calls = 0;
        assert_eq!(
            out.write(&bytes, |_, _| {
                calls += 1;
                if calls == 1 {
                    50
                } else {
                    0
                }
            }),
            Ok(200)
        );
        assert_eq!(out.head.read(50), 49);
        assert_eq!(out.head.read(1000), 49); // pending tail has not reached AAudio
        assert_eq!(out.write(&[], |_, frames| frames), Ok(0));
        assert_eq!(out.head.read(102), 100);
        assert_eq!(out.head.read(50), 100); // stale platform observation is not a wrap
        assert!(out.head.spans.is_empty());
        out.discard_pending();
        assert_eq!(out.head.read(102), 0);
        assert_eq!(out.write(&bytes, |_, _| 0), Ok(200));
        out.discard_pending(); // all of this block was still in software
        assert_eq!(out.head.read(102), 0);
        assert_eq!(out.write(&bytes, |_, frames| frames), Ok(200));
        assert_eq!(out.head.read(out.head.submitted_frames), 100);
    }

    #[test]
    fn partial_and_zero_writes_keep_pcm_and_advance_input_only_once() {
        for channels in [1, 2] {
            for step in [1.0, 0.99, 1.01] {
                let bytes: Vec<u8> = (0..100 * channels)
                    .flat_map(|n| (n as i16 * 50).to_le_bytes())
                    .collect();
                let mut reference = renderer(channels, 0.2, step);
                let mut expected = Vec::new();
                let all = |data: &[u8], frames: i32| {
                    expected.extend_from_slice(unsafe {
                        std::slice::from_raw_parts(
                            data.as_ptr() as *const i16,
                            frames as usize * channels,
                        )
                    });
                    frames
                };
                assert_eq!(reference.write(&bytes, all), Ok(bytes.len()));
                let mut out = renderer(channels, 0.2, step);
                let mut actual = Vec::new();
                let mut calls = 0;
                assert_eq!(
                    out.write(&bytes, |data, _frames| {
                        calls += 1;
                        if calls > 1 {
                            return 0;
                        }
                        actual.extend_from_slice(unsafe {
                            std::slice::from_raw_parts(data.as_ptr() as *const i16, 50 * channels)
                        });
                        50
                    }),
                    Ok(bytes.len())
                );
                assert_eq!(out.head.input_frames, 100);
                assert_eq!(out.head.output_frames, reference.head.output_frames);
                let position = out.resampler.position;
                assert_eq!(out.write(&bytes, |_, _| 0), Ok(0));
                assert_eq!(out.head.input_frames, 100);
                assert_eq!(out.resampler.position, position);
                assert_eq!(
                    out.write(&[], |data, frames| {
                        actual.extend_from_slice(unsafe {
                            std::slice::from_raw_parts(
                                data.as_ptr() as *const i16,
                                frames as usize * channels,
                            )
                        });
                        frames
                    }),
                    Ok(0)
                );
                assert_eq!(actual, expected);
                assert_eq!(out.head.input_frames, 100);
                assert!(out.resampled.is_empty());
                assert_eq!(out.resampler.last, reference.resampler.last);
            }
        }
    }

    #[test]
    fn fast_path_remembers_only_written_input_and_propagates_errors() {
        let mut out = renderer(1, 1.0, 1.0);
        let bytes: Vec<u8> = [10i16, 20, 30, 40]
            .into_iter()
            .flat_map(i16::to_le_bytes)
            .collect();
        let mut calls = 0;
        assert_eq!(
            out.write(&bytes, |_, _| {
                calls += 1;
                if calls == 1 {
                    2
                } else {
                    0
                }
            }),
            Ok(4)
        );
        assert_eq!(out.resampler.last, [20]);
        assert_eq!((out.head.input_frames, out.head.output_frames), (2, 2));
        assert_eq!(out.write(&bytes[4..], |_, _| -899), Err(-899));
        assert_eq!((out.head.input_frames, out.head.output_frames), (2, 2));
        assert_eq!(out.write(&bytes[4..], |_, frames| frames), Ok(4));
        assert_eq!(out.resampler.last, [40]);
        assert_eq!((out.head.input_frames, out.head.output_frames), (4, 4));
    }

    #[test]
    fn pending_error_is_reported_without_accepting_more_input_and_flush_discards_tail() {
        let mut out = renderer(1, 0.2, 0.99);
        let bytes = [1u8, 0, 2, 0, 3, 0, 4, 0];
        assert_eq!(out.write(&bytes, |_, _| 0), Ok(bytes.len()));
        let generated = out.head.output_frames;
        assert_eq!(out.write(&bytes, |_, _| -899), Err(-899));
        assert_eq!(
            (out.head.input_frames, out.head.output_frames),
            (4, generated)
        );
        out.discard_pending();
        assert!(out.resampled.is_empty());
        assert_eq!(out.pending_offset, 0);
        assert_eq!(out.resampler.position, 0.0);
        assert_eq!(out.resampler.last, [0]);
        assert_eq!(out.resampler.step, 0.99);
        assert_eq!(
            out.write(&[], |_, _| panic!("flushed PCM must not be written")),
            Ok(0)
        );
    }

    #[test]
    fn unit_step_is_a_one_block_delay_free_copy_and_faster_play_takes_fewer_frames() {
        let mut same = Resampler::new(1);
        assert!(same.is_identity());
        let mut faster = Resampler::new(1);
        faster.set_step(1.01);
        let input: Vec<i16> = (0..1000).map(|n| n as i16).collect();
        let mut out = Vec::new();
        for chunk in input.chunks(100) {
            faster.process(chunk, &mut out);
        }
        // 1000 input frames at 1.01x play as about 990 output frames.
        assert!((985..=995).contains(&out.len()), "{}", out.len());
        // Monotone ramp stays monotone and within the input's range.
        assert!(out.windows(2).all(|w| w[0] <= w[1]));
        let _ = same.process(&input, &mut Vec::new());
    }
}
