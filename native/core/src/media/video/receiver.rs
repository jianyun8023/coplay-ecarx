//! Screen framing, authenticated frame counters and Annex B delivery. The platform performs
//! socket reads and consumes events synchronously, preserving configuration/frame ordering.

use crate::media::packet::{Packet, PacketHandle};
use crate::media::stats::{Clock, ReceiveStats};
use crate::media::video::annexb;
use crate::protocols::crypto::{counter_nonce, StreamKey, TAG_LEN};

pub const HEADER_LEN: usize = 128;
const OPCODE_OFFSET: usize = 4;
const OP_VIDEO_FRAME: u8 = 0;
const OP_VIDEO_CONFIG: u8 = 1;
const MAX_BODY: usize = 8 * 1024 * 1024;

pub fn body_size(header: &[u8; HEADER_LEN]) -> Option<usize> {
    let size = u32::from_le_bytes(header[0..4].try_into().unwrap()) as usize;
    (size <= MAX_BODY).then_some(size)
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum LogLevel {
    Info,
}

/// Parsing facts carried independently of the platform callback's bit encoding.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct FrameProperties {
    pub annex_b: bool,
    pub avc_random_access: bool,
    pub hevc_random_access: bool,
}

/// Frame transfers one packet reference to the synchronous consumer, which must release or
/// transfer it exactly once. Configuration and log bytes are borrowed only for the callback.
pub enum Event<'a> {
    Receiving,
    Log {
        level: LogLevel,
        message: &'a str,
    },
    Frame {
        handle: PacketHandle,
        size: usize,
        properties: FrameProperties,
        sender: i64,
    },
    Configuration(&'a [u8]),
}

#[derive(Debug, PartialEq, Eq)]
pub enum ReceiveError {
    Authentication,
}

pub struct Receiver {
    key: StreamKey,
    counter: u64,
    first_frame: bool,
}

impl Receiver {
    pub fn new(key: StreamKey) -> Self {
        Self {
            key,
            counter: 0,
            first_frame: true,
        }
    }

    pub fn process<C: Clock>(
        &mut self,
        header: &[u8; HEADER_LEN],
        mut packet: Box<Packet>,
        stats: &mut ReceiveStats<C>,
        mut emit: impl FnMut(Event<'_>),
    ) -> Result<(), ReceiveError> {
        let body_size = packet.len();
        stats.received(HEADER_LEN + body_size, None, None);
        match header[OPCODE_OFFSET] {
            OP_VIDEO_FRAME if body_size >= TAG_LEN => {
                let started = stats.now();
                let opened = self
                    .key
                    .open(counter_nonce(self.counter), header, packet.bytes_mut());
                stats.decrypted(stats.now() - started, body_size);
                let Some(plain) = opened else {
                    packet.recycle();
                    return Err(ReceiveError::Authentication);
                };
                self.counter += 1;
                packet.truncate(plain);
                let mut properties = FrameProperties::default();
                if annexb::to_annex_b_in_place(packet.bytes_mut()) {
                    let flags = annexb::random_access_flags(packet.bytes());
                    properties = FrameProperties {
                        annex_b: true,
                        avc_random_access: flags & annexb::FLAG_RANDOM_ACCESS_H264 != 0,
                        hevc_random_access: flags & annexb::FLAG_RANDOM_ACCESS_H265 != 0,
                    };
                }
                if self.first_frame {
                    self.first_frame = false;
                    emit(Event::Receiving);
                    let head: String = packet
                        .bytes()
                        .iter()
                        .take(16)
                        .map(|b| format!("{b:02x}"))
                        .collect();
                    emit(Event::Log { level: LogLevel::Info, message: &format!(
                        "video first decrypted frame sealed={body_size} plain={plain} head={head} chacha=ring impl=rust") });
                }
                let size = packet.len();
                let handle = packet.into_handle();
                let sender = annexb::sender_nanos(header);
                emit(Event::Frame {
                    handle,
                    size,
                    properties,
                    sender,
                });
            }
            OP_VIDEO_CONFIG => {
                emit(Event::Configuration(packet.bytes()));
                packet.recycle();
            }
            _ => packet.recycle(),
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::media::packet::{self, Pool};
    use crate::media::stats::SESSION_REPORT_INTERVAL_NS;
    use std::cell::Cell;

    struct TestClock(Cell<i64>);

    impl Clock for TestClock {
        fn now_ns(&self) -> i64 {
            let now = self.0.get();
            self.0.set(now + 1);
            now
        }

        fn thread_cpu_ns(&self) -> i64 {
            -1
        }
    }

    #[test]
    fn configurations_do_not_advance_nonce_and_callbacks_precede_packet_recycling() {
        let key = StreamKey::new(&[7; 32]).unwrap();
        let mut receiver = Receiver::new(StreamKey::new(&[7; 32]).unwrap());
        let pool = Pool::new();
        let mut stats = ReceiveStats::new(
            "video".into(),
            SESSION_REPORT_INTERVAL_NS,
            TestClock(Cell::new(100)),
        );
        let mut events = Vec::new();
        for (opcode, counter) in [(1, 0), (0, 0), (1, 1), (0, 1), (0, 2)] {
            let mut header = [0; HEADER_LEN];
            header[OPCODE_OFFSET] = opcode;
            let plain = if opcode == 1 {
                vec![1, 2]
            } else {
                vec![0, 0, 0, 2, 0x65, 1]
            };
            let size = plain.len() + if opcode == 0 { TAG_LEN } else { 0 };
            header[..4].copy_from_slice(&(size as u32).to_le_bytes());
            let mut wire = if opcode == 1 {
                plain
            } else {
                key.seal(counter_nonce(counter), &header, &plain).unwrap()
            };
            if counter == 2 {
                wire[0] ^= 1;
            }
            let mut packet = pool.take(size);
            packet.initialize(size).copy_from_slice(&wire);
            let result = receiver.process(&header, packet, &mut stats, |event| match event {
                Event::Receiving => events.push("receiving"),
                Event::Log { level, message } => {
                    assert_eq!(level, LogLevel::Info);
                    assert!(message.contains("head=000000016501"));
                    events.push("log");
                }
                Event::Configuration(bytes) => {
                    assert_eq!(bytes, [1, 2]);
                    assert_eq!(pool.outstanding(), 1);
                    events.push("configuration");
                }
                Event::Frame {
                    handle,
                    size,
                    properties,
                    ..
                } => {
                    assert_eq!(size, 6);
                    assert_eq!(
                        properties,
                        FrameProperties {
                            annex_b: true,
                            avc_random_access: true,
                            hevc_random_access: false
                        }
                    );
                    unsafe {
                        assert_eq!(packet::bytes(handle), [0, 0, 0, 1, 0x65, 1]);
                        packet::release(handle);
                    }
                    events.push("frame");
                }
            });
            if counter == 2 {
                assert!(matches!(result, Err(ReceiveError::Authentication)));
            } else {
                assert!(result.is_ok());
            }
            assert_eq!(pool.outstanding(), 0);
        }
        assert_eq!(
            events,
            [
                "configuration",
                "receiving",
                "log",
                "frame",
                "configuration",
                "frame"
            ]
        );
    }
}
