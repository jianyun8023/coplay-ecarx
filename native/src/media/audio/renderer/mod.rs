//! Downlink codec dispatch, PCM storage and processing. The output worker owns this state.
use crate::media::audio::pcm::{self, VoiceFilter, DEFAULT_CUTOFF_HZ};
use libopus_sys::{opus_decode, opus_decoder_create, opus_decoder_destroy, OpusDecoder, OPUS_OK};

const OPUS_PRE_SKIP: usize = 312;
const DETECT_AUDIBLE: i32 = 1;
const ATTENUATE: i32 = 2;
const FADE_IN: i32 = 4;
pub(crate) const INPUT_TIMEOUT_US: i64 = 10_000;

pub(crate) struct InputPump {
    state: [i64; 4],
}
#[derive(Debug, PartialEq)]
pub(crate) enum InputAction {
    CheckRunning,
    Drain,
    Dequeue,
    ReadClock,
    Done,
}
impl InputPump {
    pub(crate) fn new(start: i64) -> Self {
        Self {
            state: [0, -1, start, 100_000_000],
        }
    }
    pub(crate) fn action(&self) -> InputAction {
        match self.state[0] {
            0 => InputAction::CheckRunning,
            1 => InputAction::Drain,
            2 => InputAction::Dequeue,
            3 => InputAction::ReadClock,
            _ => InputAction::Done,
        }
    }
    pub(crate) fn advance(&mut self, value: i64) {
        let event = match self.action() {
            InputAction::CheckRunning => 1,
            InputAction::Drain => 2,
            InputAction::Dequeue => 3,
            InputAction::ReadClock => 4,
            InputAction::Done => return,
        };
        crate::media::video::flow::input_step(&mut self.state, event, value);
    }
    pub(crate) fn input_index(&self) -> i32 {
        self.state[1] as i32
    }
}

pub(crate) struct FeedPlan {
    pub(crate) length: i32,
    pub(crate) decoder: DecodePlan,
}
pub(crate) enum DecodePlan {
    EmptyAac,
    IncompleteOpus,
    Sdk {
        adts: bool,
        rate: i32,
        channels: i32,
        timestamp: i64,
    },
    Native {
        opus: bool,
    },
}

#[derive(Clone, Copy, PartialEq)]
enum Backend {
    Lpcm,
    Aac,
    Opus,
    SdkOpus,
}
pub(crate) struct Renderer {
    sample_rate: i32,
    wire_channels: i32,
    channels: usize,
    filter: Option<VoiceFilter>,
    backend: Backend,
    opus: Option<*mut OpusDecoder>,
    pre_skip_left: usize,
    decoded: Vec<i16>,
    pcm: Vec<u8>,
}
impl Renderer {
    pub(crate) fn new(
        rate: i32,
        wire_channels: i32,
        voice_filter: bool,
        codec: i32,
    ) -> Option<Self> {
        if rate <= 0 {
            return None;
        }
        let channels = wire_channels.clamp(1, 2) as usize;
        let mut state = Self {
            sample_rate: rate,
            wire_channels,
            channels,
            filter: voice_filter.then(|| VoiceFilter::new(rate, channels, DEFAULT_CUTOFF_HZ)),
            backend: match codec {
                0 => Backend::Lpcm,
                1 => Backend::Aac,
                2 => Backend::SdkOpus,
                _ => return None,
            },
            opus: None,
            pre_skip_left: 0,
            decoded: Vec::new(),
            pcm: vec![0; 64 * 1024],
        };
        if codec == 2 {
            let mut error = 0;
            let decoder = unsafe { opus_decoder_create(rate, channels as i32, &mut error) };
            if !decoder.is_null() && error == OPUS_OK as i32 {
                state.backend = Backend::Opus;
                state.opus = Some(decoder);
                state.pre_skip_left = OPUS_PRE_SKIP * rate as usize / 48_000;
                state.decoded = vec![0; rate as usize * 120 / 1000 * channels];
            } else if !decoder.is_null() {
                unsafe { opus_decoder_destroy(decoder) };
            }
        }
        Some(state)
    }
    pub(crate) fn configuration(&self) -> Option<(&'static str, bool, Vec<Vec<u8>>)> {
        match self.backend {
            Backend::Aac => Some((
                "audio/mp4a-latm",
                true,
                vec![
                    super::aac::audio_specific_config(self.sample_rate, self.wire_channels)
                        .to_vec(),
                ],
            )),
            Backend::SdkOpus => {
                let mut head = vec![0; 19];
                head[..8].copy_from_slice(b"OpusHead");
                head[8] = 1;
                head[9] = self.wire_channels as u8;
                head[10..12].copy_from_slice(&312u16.to_le_bytes());
                head[12..16].copy_from_slice(&self.sample_rate.to_le_bytes());
                Some((
                    "audio/opus",
                    false,
                    vec![
                        head,
                        6_500_000i64.to_le_bytes().to_vec(),
                        80_000_000i64.to_le_bytes().to_vec(),
                    ],
                ))
            }
            _ => None,
        }
    }
    // Return an owned decision so no renderer borrow crosses a synchronous host callback.
    pub(crate) fn feed_plan(&self, size: i32, sample: i32) -> FeedPlan {
        let length = size.saturating_sub(12).max(0);
        let decoder = match self.backend {
            Backend::Opus | Backend::SdkOpus if length < 4 => DecodePlan::IncompleteOpus,
            Backend::Aac if length == 0 => DecodePlan::EmptyAac,
            Backend::Aac | Backend::SdkOpus => DecodePlan::Sdk {
                adts: self.backend == Backend::Aac,
                rate: self.sample_rate,
                channels: self.wire_channels,
                timestamp: (sample as u32 as i64) * 1_000_000 / self.sample_rate as i64,
            },
            Backend::Lpcm | Backend::Opus => DecodePlan::Native {
                opus: self.backend == Backend::Opus,
            },
        };
        FeedPlan { length, decoder }
    }
    pub(crate) fn process(
        &mut self,
        data: &mut [u8],
        flags: i32,
        attenuation_db: i32,
        peak: i32,
    ) -> bool {
        if let Some(filter) = self.filter.as_mut() {
            filter.process(data);
        }
        let audible = flags & DETECT_AUDIBLE != 0 && pcm::is_audible(data, peak);
        if flags & ATTENUATE != 0 {
            pcm::attenuate(data, attenuation_db);
        }
        if flags & FADE_IN != 0 {
            pcm::fade_in(data, self.sample_rate);
        }
        audible
    }
    pub(crate) fn pcm(&mut self) -> &mut [u8] {
        &mut self.pcm
    }
    pub(crate) fn output_buffer(&mut self, size: usize) -> &mut [u8] {
        self.pcm.resize(size, 0);
        &mut self.pcm
    }
    pub(crate) fn decode(&mut self, source: &[u8]) -> i32 {
        if self.backend == Backend::Lpcm {
            self.pcm.resize(source.len(), 0);
            return pcm::copy_swapped(source, &mut self.pcm) as i32;
        }
        let Some(decoder) = self.opus else {
            return -100;
        };
        let frames = unsafe {
            opus_decode(
                decoder,
                source.as_ptr(),
                source.len() as i32,
                self.decoded.as_mut_ptr(),
                (self.decoded.len() / self.channels) as i32,
                0,
            )
        };
        if frames < 0 {
            return -1;
        }
        let frames = frames as usize;
        let skip = self.pre_skip_left.min(frames);
        self.pre_skip_left -= skip;
        let decoded = &self.decoded[skip * self.channels..frames * self.channels];
        self.pcm.resize(decoded.len() * 2, 0);
        for (dst, sample) in self.pcm.chunks_exact_mut(2).zip(decoded) {
            dst.copy_from_slice(&sample.to_le_bytes());
        }
        self.pcm.len() as i32
    }
}
impl Drop for Renderer {
    fn drop(&mut self) {
        if let Some(opus) = self.opus {
            unsafe { opus_decoder_destroy(opus) };
        }
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn input_pump_preserves_retry_order_stop_and_wrapping_budget() {
        let start = i64::MAX - 50_000_000;
        let mut pump = InputPump::new(start);
        assert_eq!(INPUT_TIMEOUT_US, 10_000);
        assert_eq!(pump.action(), InputAction::CheckRunning);
        pump.advance(1);
        assert_eq!(pump.action(), InputAction::Drain);
        pump.advance(0);
        assert_eq!(pump.action(), InputAction::Dequeue);
        pump.advance(-1);
        assert_eq!(pump.action(), InputAction::ReadClock);
        pump.advance(start.wrapping_add(99_999_999));
        assert_eq!(pump.action(), InputAction::CheckRunning);
        pump.advance(1);
        pump.advance(0);
        pump.advance(-1);
        pump.advance(start.wrapping_add(100_000_000));
        assert_eq!(pump.action(), InputAction::Done);
        assert_eq!(pump.input_index(), -1);

        let mut stopped = InputPump::new(0);
        stopped.advance(0);
        assert_eq!(stopped.action(), InputAction::Done);
        assert_eq!(stopped.input_index(), -1);

        let mut ready = InputPump::new(0);
        ready.advance(1);
        ready.advance(0);
        ready.advance(3);
        assert_eq!(ready.action(), InputAction::Done);
        assert_eq!(ready.input_index(), 3);
    }
    #[test]
    fn feed_plan_preserves_short_packets_sdk_parameters_and_unsigned_timestamp() {
        let aac = Renderer::new(48000, 7, false, 1).unwrap();
        for size in [i32::MIN, 0, 12] {
            let plan = aac.feed_plan(size, -1);
            assert_eq!(plan.length, 0);
            assert!(matches!(plan.decoder, DecodePlan::EmptyAac));
        }
        let plan = aac.feed_plan(13, -1);
        assert_eq!(plan.length, 1);
        assert!(matches!(
            plan.decoder,
            DecodePlan::Sdk {
                adts: true,
                rate: 48000,
                channels: 7,
                timestamp: 89_478_485_312,
            }
        ));
        for rate in [44100, 48000] {
            let opus = Renderer::new(rate, 2, false, 2).unwrap();
            assert!(matches!(
                opus.feed_plan(15, 0).decoder,
                DecodePlan::IncompleteOpus
            ));
            let plan = opus.feed_plan(16, -1);
            assert_eq!(plan.length, 4);
            if rate == 44100 {
                assert!(matches!(
                    plan.decoder,
                    DecodePlan::Sdk {
                        adts: false,
                        rate: 44100,
                        channels: 2,
                        timestamp: 97_391_548_639,
                    }
                ));
            } else {
                assert!(matches!(plan.decoder, DecodePlan::Native { opus: true }));
            }
        }
        let lpcm = Renderer::new(48000, 2, false, 0).unwrap();
        assert!(matches!(
            lpcm.feed_plan(12, 0).decoder,
            DecodePlan::Native { opus: false }
        ));
    }
    #[test]
    fn pcm_detection_precedes_attenuation_and_fade_without_changing_the_odd_tail() {
        let mut state = Renderer::new(48000, 1, false, 0).unwrap();
        let mut data = vec![0xe8, 0x03, 0xe8, 0x03, 0xff];
        assert!(state.process(&mut data, DETECT_AUDIBLE | ATTENUATE | FADE_IN, -20, 500));
        assert_eq!(data, [50, 0, 100, 0, 0xff]);
        assert!(!state.process(&mut data, DETECT_AUDIBLE, 0, 500));
    }
    #[test]
    fn lpcm_buffer_grows_and_keeps_odd_tail_out_of_the_written_length() {
        let mut state = Renderer::new(48000, 2, false, 0).unwrap();
        let mut source = vec![0; 100001];
        source[0..4].copy_from_slice(&[0x12, 0x34, 0x56, 0x78]);
        assert_eq!(state.decode(&source), 100000);
        assert_eq!(&state.pcm[..4], &[0x34, 0x12, 0x78, 0x56]);
        assert_eq!(state.decode(&[1, 2]), 2);
        assert_eq!(state.pcm, [2, 1]);
    }
    #[test]
    fn sdk_capability_plan_preserves_aac_and_unsupported_native_opus_configuration() {
        let aac = Renderer::new(44100, 2, false, 1)
            .unwrap()
            .configuration()
            .unwrap();
        assert_eq!(aac.0, "audio/mp4a-latm");
        assert!(aac.1);
        assert_eq!(aac.2, [vec![0x12, 0x10]]);
        assert!(Renderer::new(48000, 1, false, 2)
            .unwrap()
            .configuration()
            .is_none());
        let opus = Renderer::new(44100, 1, false, 2)
            .unwrap()
            .configuration()
            .unwrap();
        assert_eq!(opus.0, "audio/opus");
        assert!(!opus.1);
        assert_eq!(opus.2[0].len(), 19);
        assert_eq!(&opus.2[0][10..16], &[0x38, 1, 0x44, 0xac, 0, 0]);
        assert_eq!(opus.2[1], 6_500_000i64.to_le_bytes());
    }
}
