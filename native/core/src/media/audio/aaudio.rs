use std::collections::VecDeque;
use std::f64::consts::PI;
use std::sync::OnceLock;

const TAPS: usize = 128;
const DELAY: usize = TAPS / 2;
const PHASES: usize = 128;
const CUTOFF: f64 = 0.944;

fn kernels() -> &'static [[f32; TAPS]] {
    static TABLE: OnceLock<Vec<[f32; TAPS]>> = OnceLock::new();
    TABLE.get_or_init(|| {
        (0..=PHASES)
            .map(|phase| {
                let fraction = phase as f64 / PHASES as f64;
                let mut row = [0.0; TAPS];
                for (tap, weight) in row.iter_mut().enumerate() {
                    let x = PI * (tap as f64 - (DELAY - 1) as f64 - fraction);
                    let angle = x / DELAY as f64;
                    let window = 0.42 + 0.5 * angle.cos() + 0.08 * (2.0 * angle).cos();
                    let lowpass = if x == 0.0 {
                        CUTOFF
                    } else {
                        (CUTOFF * x).sin() / x
                    };
                    *weight = (lowpass * window) as f32;
                }
                let sum = row.iter().sum::<f32>();
                row.map(|weight| weight / sum)
            })
            .collect()
    })
}

struct Resampler {
    channels: usize,
    step: f64,
    position: f64,
    active: bool,
    history: Vec<i16>,
}

impl Resampler {
    fn new(channels: usize) -> Resampler {
        Resampler {
            channels,
            step: 1.0,
            position: 0.0,
            active: false,
            history: Vec::with_capacity((TAPS - 1) * channels),
        }
    }

    fn set_step(&mut self, step: f64) {
        self.step = step.clamp(0.9, 1.1);
    }

    fn is_identity(&self) -> bool {
        self.step == 1.0 && !self.active
    }

    fn remember(&mut self, input: impl ExactSizeIterator<Item = i16>) {
        let limit = (TAPS - 1) * self.channels;
        let skip = input.len().saturating_sub(limit);
        let tail = input.skip(skip);
        let drop = (self.history.len() + tail.len()).saturating_sub(limit);
        self.history.drain(..drop);
        self.history.extend(tail);
    }

    fn process(&mut self, input: &[i16], out: &mut Vec<i16>) {
        let frames = input.len() / self.channels;
        if frames == 0 {
            return;
        }
        let prefix = (TAPS - 1) * self.channels;
        if !self.active {
            if !self.history.is_empty() {
                self.position = DELAY as f64;
            }
            let padding = prefix - self.history.len();
            self.history.resize(prefix, 0);
            self.history.rotate_right(padding);
            self.active = true;
        }
        let input = &input[..frames * self.channels];
        self.history.extend_from_slice(input);
        if self.history.iter().all(|&s| s == 0) {
            let mut count = 0;
            while self.position < frames as f64 {
                self.position += self.step;
                count += self.channels;
            }
            out.resize(out.len() + count, 0);
            self.position -= frames as f64;
            self.history.truncate(prefix);
            return;
        }
        let table = kernels();
        while self.position < frames as f64 {
            let base = self.position as usize;
            let phase = (self.position - base as f64) * PHASES as f64;
            let index = phase as usize;
            let mix = (phase - index as f64) as f32;
            let start = base * self.channels;
            let window = &self.history[start..start + TAPS * self.channels];
            let a = &table[index];
            let b = &table[index + 1];
            let mut left = 0.0;
            let mut right = 0.0;
            for (tap, frame) in window.chunks_exact(self.channels).enumerate() {
                let weight = a[tap] + (b[tap] - a[tap]) * mix;
                left += weight * frame[0] as f32;
                if self.channels == 2 {
                    right += weight * frame[1] as f32;
                }
            }
            out.push(left.round() as i16);
            if self.channels == 2 {
                out.push(right.round() as i16);
            }
            self.position += self.step;
        }
        self.position -= frames as f64;
        self.history.copy_within(input.len().., 0);
        self.history.truncate(prefix);
    }
}

#[derive(Default)]
struct PlaybackHead {
    spans: VecDeque<(i64, i64, i64, i64)>,
    input_frames: i64,
    output_frames: i64,
    submitted_frames: i64,
    played: i64,
}

impl PlaybackHead {
    const SPAN_LIMIT: usize = 1024;

    fn accept(&mut self, input: i64, output: i64) {
        let input_end = self.input_frames + input;
        let output_end = self.output_frames + output;
        self.spans
            .push_back((self.output_frames, output_end, self.input_frames, input_end));
        self.input_frames = input_end;
        self.output_frames = output_end;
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
        let read = hardware.max(0).min(self.submitted_frames);
        while let Some(&(start, end, input_start, input_end)) = self.spans.front() {
            if read < start {
                break;
            }
            let mapped = if read >= end {
                input_end
            } else {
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

    fn drain(&mut self, write: &mut impl FnMut(&[u8], i32) -> i32) -> Result<bool, i32> {
        while self.pending_offset < self.resampled.len() {
            let remaining = (self.resampled.len() - self.pending_offset) / self.channels;
            let result = write(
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
                let end = written + result as usize;
                self.resampler.remember(
                    bytes[written * frame_bytes..end * frame_bytes]
                        .chunks_exact(2)
                        .map(|s| i16::from_le_bytes([s[0], s[1]])),
                );
                written = end;
                self.head.accept(result as i64, result as i64);
                self.head.submitted_frames += result as i64;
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
            self.resampler.remember(self.scratch.iter().copied());
            std::mem::swap(&mut self.scratch, &mut self.resampled);
        } else {
            self.resampler.process(&self.scratch, &mut self.resampled);
        }
        self.head
            .accept(frames as i64, (self.resampled.len() / self.channels) as i64);
        self.drain(&mut write)?;
        Ok(bytes.len())
    }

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
    fn trim_preserves_the_music_band_and_rejects_nyquist_images() {
        for row in kernels() {
            for (hz, rate) in [
                (0, 48000),
                (10000, 48000),
                (18000, 48000),
                (20000, 48000),
                (20000, 44100),
                (23640, 48000),
            ] {
                let w = 2.0 * PI * hz as f64 / rate as f64;
                let (mut re, mut im) = (0.0, 0.0);
                for (tap, weight) in row.iter().enumerate() {
                    let (sin, cos) = (w * tap as f64).sin_cos();
                    re += *weight as f64 * cos;
                    im += *weight as f64 * sin;
                }
                let gain = re.hypot(im);
                if hz == 23640 {
                    assert!(gain < 0.001, "stopband {gain}");
                } else {
                    assert!((gain - 1.0).abs() < 0.003, "{hz} Hz at {rate}: {gain}");
                }
            }
        }
    }

    #[test]
    fn direct_to_trim_and_back_keeps_the_sample_timeline_across_short_writes() {
        let mut output = renderer(2, 1.0, 1.0);
        let mut actual = Vec::new();
        let mut start = 0;
        let mut position = 0.0_f64;
        let mut expected = Vec::new();
        for (rate, frames) in [
            (48000, 113),
            (48000, 90),
            (47969, 11),
            (47969, 75),
            (48002, 1024),
            (48000, 512),
            (47280, 63),
            (48720, 200),
        ] {
            output.set_rate(rate);
            let bytes: Vec<_> = (start..start + frames)
                .flat_map(|i| [10 * i as i16, 0])
                .flat_map(i16::to_le_bytes)
                .collect();
            output
                .write(&bytes, |pcm, n| {
                    for pair in pcm.chunks_exact(4) {
                        actual.push(i16::from_le_bytes([pair[0], pair[1]]));
                        assert_eq!(&pair[2..], &[0, 0]);
                    }
                    n
                })
                .unwrap();
            start += frames;
            let end = if start <= 203 { start } else { start - DELAY };
            while position < end as f64 {
                expected.push((10.0 * position).round() as i16);
                position += rate as f64 / 48000.0;
            }
        }
        assert_eq!(actual.len(), expected.len());
        for (index, (a, b)) in actual.iter().zip(expected).enumerate() {
            assert!(a.abs_diff(b) <= 1, "frame {index}: {a} vs {b}");
        }
        output.discard_pending();
        let silence = [0; 1024];
        output
            .write(&silence, |pcm, n| {
                assert!(pcm.iter().all(|&byte| byte == 0));
                n
            })
            .unwrap();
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
        let generated = ((1024 - DELAY) as f64 / 0.999).ceil() as i64;
        assert_eq!(out.head.output_frames, 14800 + generated);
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

    #[test]
    fn stalled_head_with_continued_writes_stays_bounded_and_never_fakes_played() {
        let mut out = renderer(2, 1.0, 1.0);
        let block = vec![0u8; 4096];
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
        assert_eq!(out.head.read(1000), 49);
        assert_eq!(out.write(&[], |_, frames| frames), Ok(0));
        assert_eq!(out.head.read(102), 100);
        assert_eq!(out.head.read(50), 100);
        assert!(out.head.spans.is_empty());
        out.discard_pending();
        assert_eq!(out.head.read(102), 0);
        assert_eq!(out.write(&bytes, |_, _| 0), Ok(200));
        out.discard_pending();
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
                assert_eq!(out.resampler.history, reference.resampler.history);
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
        assert_eq!(out.resampler.history, [10, 20]);
        assert_eq!((out.head.input_frames, out.head.output_frames), (2, 2));
        assert_eq!(out.write(&bytes[4..], |_, _| -899), Err(-899));
        assert_eq!((out.head.input_frames, out.head.output_frames), (2, 2));
        assert_eq!(out.write(&bytes[4..], |_, frames| frames), Ok(4));
        assert_eq!(out.resampler.history, [10, 20, 30, 40]);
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
        assert!(out.resampler.history.is_empty());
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
        assert!((985..=995).contains(&out.len()), "{}", out.len());
        assert!(out.windows(2).all(|w| w[0] <= w[1]));
        same.process(&input, &mut Vec::new());
    }
}
