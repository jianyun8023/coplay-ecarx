//! Downlink codec dispatch, PCM storage and processing. The output worker owns this state.
use crate::media::audio::pcm::{self, VoiceFilter, DEFAULT_CUTOFF_HZ};
use libopus_sys::{opus_decode, opus_decoder_create, opus_decoder_destroy, OpusDecoder, OPUS_OK};

const OPUS_PRE_SKIP: usize = 312;
pub const INPUT_TIMEOUT_US: i64 = 10_000;

pub struct InputPump {
    state: crate::media::video::flow::InputSnapshot,
}
#[derive(Debug, PartialEq)]
pub enum InputAction {
    CheckRunning,
    Drain,
    Dequeue,
    ReadClock,
    Done,
}
impl InputPump {
    pub fn new(start: i64) -> Self {
        Self {
            state: crate::media::video::flow::InputSnapshot {
                action: crate::media::video::flow::InputAction::CheckRunning,
                index: -1,
                start_ns: start,
                timeout_ns: 100_000_000,
            },
        }
    }
    pub fn action(&self) -> InputAction {
        match self.state.action {
            crate::media::video::flow::InputAction::CheckRunning => InputAction::CheckRunning,
            crate::media::video::flow::InputAction::Drain => InputAction::Drain,
            crate::media::video::flow::InputAction::Dequeue => InputAction::Dequeue,
            crate::media::video::flow::InputAction::ReadClock => InputAction::ReadClock,
            _ => InputAction::Done,
        }
    }
    /// Report the result of the current action; completion is terminal. A result that does not
    /// answer the pending action is ignored so the caller cannot skip a stage by sending a
    /// different result type.
    pub fn advance(&mut self, result: InputResult) {
        use crate::media::video::flow::InputEvent;
        let event = match (self.action(), result) {
            (InputAction::CheckRunning, InputResult::Running(running)) => {
                InputEvent::Running(running)
            }
            (InputAction::Drain, InputResult::Drained) => InputEvent::Drained,
            (InputAction::Dequeue, InputResult::Dequeued(index)) => {
                InputEvent::Dequeued(index as i64)
            }
            (InputAction::ReadClock, InputResult::Clock(now)) => InputEvent::Clock(now),
            _ => return,
        };
        crate::media::video::flow::input_step(&mut self.state, event);
    }
    pub fn input_index(&self) -> i32 {
        self.state.index as i32
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum InputResult {
    Running(bool),
    Drained,
    Dequeued(i32),
    Clock(i64),
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Codec {
    Lpcm,
    Aac,
    Opus,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct Processing {
    pub detect_audible: bool,
    pub attenuate: bool,
    pub fade_in: bool,
}

pub struct DecoderConfiguration {
    pub mime: &'static str,
    pub adts: bool,
    pub codec_specific_data: Vec<Vec<u8>>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct FeedPlan {
    pub length: i32,
    pub decoder: DecodePlan,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum DecodePlan {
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

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum DecodeError {
    InvalidPacket,
    SdkDecoderRequired,
}

#[derive(Clone, Copy, PartialEq)]
enum Backend {
    Lpcm,
    Aac,
    Opus,
    SdkOpus,
}
pub struct Renderer {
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
    pub fn new(rate: i32, wire_channels: i32, voice_filter: bool, codec: Codec) -> Option<Self> {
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
                Codec::Lpcm => Backend::Lpcm,
                Codec::Aac => Backend::Aac,
                Codec::Opus => Backend::SdkOpus,
            },
            opus: None,
            pre_skip_left: 0,
            decoded: Vec::new(),
            pcm: vec![0; 64 * 1024],
        };
        if codec == Codec::Opus {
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
    pub fn configuration(&self) -> Option<DecoderConfiguration> {
        match self.backend {
            Backend::Aac => Some(DecoderConfiguration {
                mime: "audio/mp4a-latm",
                adts: true,
                codec_specific_data: vec![super::aac::audio_specific_config(
                    self.sample_rate,
                    self.wire_channels,
                )
                .to_vec()],
            }),
            Backend::SdkOpus => {
                let mut head = vec![0; 19];
                head[..8].copy_from_slice(b"OpusHead");
                head[8] = 1;
                head[9] = self.wire_channels as u8;
                head[10..12].copy_from_slice(&312u16.to_le_bytes());
                head[12..16].copy_from_slice(&self.sample_rate.to_le_bytes());
                Some(DecoderConfiguration {
                    mime: "audio/opus",
                    adts: false,
                    codec_specific_data: vec![
                        head,
                        6_500_000i64.to_le_bytes().to_vec(),
                        80_000_000i64.to_le_bytes().to_vec(),
                    ],
                })
            }
            _ => None,
        }
    }
    /// Return an owned decision so no renderer borrow crosses a synchronous host callback.
    pub fn feed_plan(&self, size: i32, sample: i32) -> FeedPlan {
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
    pub fn process(
        &mut self,
        data: &mut [u8],
        processing: Processing,
        attenuation_db: i32,
        peak: i32,
    ) -> bool {
        if let Some(filter) = self.filter.as_mut() {
            filter.process(data);
        }
        let audible = processing.detect_audible && pcm::is_audible(data, peak);
        if processing.attenuate {
            pcm::attenuate(data, attenuation_db);
        }
        if processing.fade_in {
            pcm::fade_in(data, self.sample_rate);
        }
        audible
    }
    /// Borrow the reusable PCM storage. End this borrow before a synchronous host callback;
    /// any raw view made by the platform must not outlive that callback or overlap another borrow.
    pub fn pcm(&mut self) -> &mut [u8] {
        &mut self.pcm
    }
    /// Resize the existing PCM allocation for an SDK copy; the caller releases the SDK buffer
    /// before emitting PCM, and must end this borrow before invoking a reentrant host callback.
    pub fn output_buffer(&mut self, size: usize) -> &mut [u8] {
        self.pcm.resize(size, 0);
        &mut self.pcm
    }
    pub fn decode(&mut self, source: &[u8]) -> Result<usize, DecodeError> {
        if self.backend == Backend::Lpcm {
            self.pcm.resize(source.len(), 0);
            return Ok(pcm::copy_swapped(source, &mut self.pcm));
        }
        let Some(decoder) = self.opus else {
            return Err(DecodeError::SdkDecoderRequired);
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
            return Err(DecodeError::InvalidPacket);
        }
        let frames = frames as usize;
        let skip = self.pre_skip_left.min(frames);
        self.pre_skip_left -= skip;
        let decoded = &self.decoded[skip * self.channels..frames * self.channels];
        self.pcm.resize(decoded.len() * 2, 0);
        for (dst, sample) in self.pcm.chunks_exact_mut(2).zip(decoded) {
            dst.copy_from_slice(&sample.to_le_bytes());
        }
        Ok(self.pcm.len())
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
        pump.advance(InputResult::Running(true));
        assert_eq!(pump.action(), InputAction::Drain);
        pump.advance(InputResult::Drained);
        assert_eq!(pump.action(), InputAction::Dequeue);
        pump.advance(InputResult::Dequeued(-1));
        assert_eq!(pump.action(), InputAction::ReadClock);
        pump.advance(InputResult::Clock(start.wrapping_add(99_999_999)));
        assert_eq!(pump.action(), InputAction::CheckRunning);
        pump.advance(InputResult::Running(true));
        pump.advance(InputResult::Drained);
        pump.advance(InputResult::Dequeued(-1));
        pump.advance(InputResult::Clock(start.wrapping_add(100_000_000)));
        assert_eq!(pump.action(), InputAction::Done);
        assert_eq!(pump.input_index(), -1);

        let mut stopped = InputPump::new(0);
        stopped.advance(InputResult::Running(false));
        assert_eq!(stopped.action(), InputAction::Done);
        assert_eq!(stopped.input_index(), -1);

        let mut ready = InputPump::new(0);
        ready.advance(InputResult::Running(true));
        ready.advance(InputResult::Drained);
        ready.advance(InputResult::Dequeued(3));
        assert_eq!(ready.action(), InputAction::Done);
        assert_eq!(ready.input_index(), 3);
    }
    #[test]
    fn feed_plan_preserves_short_packets_sdk_parameters_and_unsigned_timestamp() {
        let aac = Renderer::new(48000, 7, false, Codec::Aac).unwrap();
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
            let opus = Renderer::new(rate, 2, false, Codec::Opus).unwrap();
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
        let lpcm = Renderer::new(48000, 2, false, Codec::Lpcm).unwrap();
        assert!(matches!(
            lpcm.feed_plan(12, 0).decoder,
            DecodePlan::Native { opus: false }
        ));
    }
    #[test]
    fn pcm_detection_precedes_attenuation_and_fade_without_changing_the_odd_tail() {
        let mut state = Renderer::new(48000, 1, false, Codec::Lpcm).unwrap();
        let mut data = vec![0xe8, 0x03, 0xe8, 0x03, 0xff];
        assert!(state.process(
            &mut data,
            Processing {
                detect_audible: true,
                attenuate: true,
                fade_in: true
            },
            -20,
            500
        ));
        assert_eq!(data, [50, 0, 100, 0, 0xff]);
        assert!(!state.process(
            &mut data,
            Processing {
                detect_audible: true,
                ..Processing::default()
            },
            0,
            500
        ));
    }
    #[test]
    fn lpcm_buffer_grows_and_keeps_odd_tail_out_of_the_written_length() {
        let mut state = Renderer::new(48000, 2, false, Codec::Lpcm).unwrap();
        let mut source = vec![0; 100001];
        source[0..4].copy_from_slice(&[0x12, 0x34, 0x56, 0x78]);
        assert_eq!(state.decode(&source), Ok(100000));
        assert_eq!(&state.pcm[..4], &[0x34, 0x12, 0x78, 0x56]);
        assert_eq!(state.decode(&[1, 2]), Ok(2));
        assert_eq!(state.pcm, [2, 1]);
    }
    #[test]
    fn sdk_capability_plan_preserves_aac_and_unsupported_native_opus_configuration() {
        let aac = Renderer::new(44100, 2, false, Codec::Aac)
            .unwrap()
            .configuration()
            .unwrap();
        assert_eq!(aac.mime, "audio/mp4a-latm");
        assert!(aac.adts);
        assert_eq!(aac.codec_specific_data, [vec![0x12, 0x10]]);
        assert!(Renderer::new(48000, 1, false, Codec::Opus)
            .unwrap()
            .configuration()
            .is_none());
        let opus = Renderer::new(44100, 1, false, Codec::Opus)
            .unwrap()
            .configuration()
            .unwrap();
        assert_eq!(opus.mime, "audio/opus");
        assert!(!opus.adts);
        assert_eq!(opus.codec_specific_data[0].len(), 19);
        assert_eq!(
            &opus.codec_specific_data[0][10..16],
            &[0x38, 1, 0x44, 0xac, 0, 0]
        );
        assert_eq!(opus.codec_specific_data[1], 6_500_000i64.to_le_bytes());
    }
}
