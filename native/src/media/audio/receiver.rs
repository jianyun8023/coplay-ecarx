//! RTP audio packet validation, decryption and delivery policy. The platform owns the socket,
//! batch I/O and synchronous event delivery to the host.

use super::{
    queue::{AudioPacket, QueueEvent},
    route::{AudioRoute, Delivery},
};
use crate::media::packet::Packet;
use crate::media::stats::{Clock, ReceiveStats};
use crate::protocols::crypto::{StreamKey, TAG_LEN};

const RTP_HEADER_LEN: usize = 12;
const NONCE_LEN: usize = 8;
const TAIL_LEN: usize = TAG_LEN + NONCE_LEN;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum LogLevel {
    Info,
    Warning,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum WireStatus {
    Opened,
    Short,
    AuthenticationFailed,
}

/// Events are consumed synchronously; borrowed wire/plain bytes do not outlive the callback.
pub enum Event<'a> {
    Log {
        level: LogLevel,
        message: &'a str,
    },
    Wire {
        wire: &'a [u8],
        plain: Option<&'a [u8]>,
        sample: u32,
        status: WireStatus,
    },
    Started(i32),
    Clock(i32),
    Packet(AudioPacket),
    Queue(QueueEvent),
}

pub struct Receiver<'a> {
    key: &'a StreamKey,
    stream_type: i32,
    route: &'a AudioRoute,
    capture_wire: bool,
    received: u64,
    decrypted: u64,
    failures: u64,
}

impl<'a> Receiver<'a> {
    pub fn new(
        key: &'a StreamKey,
        stream_type: i32,
        route: &'a AudioRoute,
        capture_wire: bool,
    ) -> Self {
        Self {
            key,
            stream_type,
            route,
            capture_wire,
            received: 0,
            decrypted: 0,
            failures: 0,
        }
    }

    pub fn process<C: Clock>(
        &mut self,
        mut packet: Box<Packet>,
        stats: &mut ReceiveStats<C>,
        mut emit: impl FnMut(Event<'_>),
    ) {
        let length = packet.len();
        let stream_type = self.stream_type;
        let key = self.key;
        let route = self.route;
        let capture_wire = self.capture_wire;
        let wire = packet.bytes();
        let captured = capture_wire.then(|| wire.to_vec());
        let has_header = length >= RTP_HEADER_LEN;
        stats.received(
            length,
            has_header.then(|| u16::from_be_bytes([wire[2], wire[3]])),
            has_header.then(|| u32::from_be_bytes([wire[4], wire[5], wire[6], wire[7]])),
        );
        self.received += 1;
        if length < RTP_HEADER_LEN + TAIL_LEN {
            if self.received == 1 {
                emit(Event::Log {
                    level: LogLevel::Warning,
                    message: &format!(
                        "audio stream type={stream_type} short packet bytes={length}"
                    ),
                });
            }
            if let Some(wire) = &captured {
                emit(Event::Wire {
                    wire,
                    plain: None,
                    sample: 0,
                    status: WireStatus::Short,
                });
            }
            packet.recycle();
        } else {
            let sample = u32::from_be_bytes([wire[4], wire[5], wire[6], wire[7]]);
            let mut nonce = [0u8; 12];
            nonce[4..].copy_from_slice(&wire[length - NONCE_LEN..]);
            let mut aad = [0u8; 8];
            aad.copy_from_slice(&wire[4..RTP_HEADER_LEN]);
            let started = stats.now();
            let opened = key.open(
                nonce,
                &aad,
                &mut packet.bytes_mut()[RTP_HEADER_LEN..length - NONCE_LEN],
            );
            match opened {
                Some(plain) => {
                    stats.decrypted(stats.now() - started, length - RTP_HEADER_LEN - NONCE_LEN);
                    packet.truncate(RTP_HEADER_LEN + plain);
                    self.decrypted += 1;
                    if self.decrypted == 1 {
                        emit(Event::Log {
                            level: LogLevel::Info,
                            message: &format!(
                                "audio stream type={stream_type} packet=1 sample={} wireBytes={length} payloadBytes={plain} impl=rust",
                                sample as i32),
                        });
                    }
                    if let Some(wire) = &captured {
                        emit(Event::Wire {
                            wire,
                            plain: Some(packet.bytes()),
                            sample,
                            status: WireStatus::Opened,
                        });
                    }
                    if route.closed() {
                        packet.recycle();
                    } else {
                        if self.decrypted == 1 {
                            emit(Event::Started(sample as i32));
                        }
                        if let Some(hz) = route.observe(sample, stats.now()) {
                            emit(Event::Clock(hz));
                        }
                        let packet = AudioPacket {
                            handle: packet.into_handle(),
                            sample,
                            arrived_ns: stats.now(),
                        };
                        match route.deliver(packet) {
                            Delivery::Callback(packet) => emit(Event::Packet(packet)),
                            Delivery::Queued(queue) => {
                                while let Some(event) = queue.event() {
                                    emit(Event::Queue(event));
                                }
                            }
                            Delivery::Closed => {}
                        }
                    }
                }
                None => {
                    self.failures += 1;
                    if self.failures == 1 {
                        emit(Event::Log {
                            level: LogLevel::Warning,
                            message: &format!(
                                "audio stream type={stream_type} first decrypt failure bytes={length} (tag mismatch)"),
                        });
                    }
                    if let Some(wire) = &captured {
                        emit(Event::Wire {
                            wire,
                            plain: None,
                            sample,
                            status: WireStatus::AuthenticationFailed,
                        });
                    }
                    packet.recycle();
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::media::packet::Pool;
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
    fn wire_start_and_delivery_callbacks_keep_their_order_and_reentrant_route_effects() {
        let key = StreamKey::new(&[7; 32]).unwrap();
        let pool = Pool::new();
        let sample = 123u32;
        let mut header = [0u8; RTP_HEADER_LEN];
        header[4..8].copy_from_slice(&sample.to_be_bytes());
        let mut wire = header.to_vec();
        wire.extend(key.seal([0; 12], &header[4..], &[1, 2, 3]).unwrap());
        wire.extend([0; NONCE_LEN]);

        for retire_at_start in [false, true] {
            let route = AudioRoute::new(48_000, false);
            let mut receiver = Receiver::new(&key, 100, &route, true);
            let mut stats = ReceiveStats::new(
                "audio type=100".into(),
                SESSION_REPORT_INTERVAL_NS,
                TestClock(Cell::new(100)),
            );
            let mut packet = pool.take(wire.len());
            packet.initialize(wire.len()).copy_from_slice(&wire);
            let mut events = Vec::new();
            receiver.process(packet, &mut stats, |event| match event {
                Event::Log { level, .. } => {
                    assert_eq!(level, LogLevel::Info);
                    events.push("log");
                }
                Event::Wire {
                    wire: captured,
                    plain,
                    sample: actual,
                    status,
                } => {
                    assert_eq!(captured, wire);
                    assert_eq!(actual, sample);
                    assert_eq!(status, WireStatus::Opened);
                    assert_eq!(&plain.unwrap()[RTP_HEADER_LEN..], &[1, 2, 3]);
                    events.push("wire");
                }
                Event::Started(actual) => {
                    assert_eq!(actual, sample as i32);
                    assert!(route.feedback(sample, 100).is_none());
                    route.anchor(actual, 100);
                    if retire_at_start {
                        route.retire();
                    }
                    events.push("start");
                }
                Event::Packet(packet) => {
                    assert_eq!(packet.sample, sample);
                    assert_eq!(packet.size(), RTP_HEADER_LEN + 3);
                    assert!(route.feedback(sample, 110).is_some());
                    assert_eq!(route.sample_time(100, 0), Some(sample as i64));
                    events.push("packet");
                }
                _ => panic!("unexpected receiver event"),
            });
            assert_eq!(
                events,
                if retire_at_start {
                    vec!["log", "wire", "start"]
                } else {
                    vec!["log", "wire", "start", "packet"]
                }
            );
            assert_eq!(pool.outstanding(), 0);
        }
    }

    #[test]
    fn short_and_unauthenticated_datagrams_are_captured_and_recycled_without_delivery() {
        let key = StreamKey::new(&[7; 32]).unwrap();
        let pool = Pool::new();
        let route = AudioRoute::new(48_000, false);
        let mut receiver = Receiver::new(&key, 100, &route, true);
        let mut stats = ReceiveStats::new(
            "audio type=100".into(),
            SESSION_REPORT_INTERVAL_NS,
            TestClock(Cell::new(100)),
        );
        for (length, expected_status, logs) in [
            (4, WireStatus::Short, 1),
            (36, WireStatus::AuthenticationFailed, 1),
            (36, WireStatus::AuthenticationFailed, 0),
        ] {
            let mut packet = pool.take(length);
            packet.initialize(length);
            let mut logged = 0;
            let mut captured = 0;
            receiver.process(packet, &mut stats, |event| match event {
                Event::Log { level, .. } => {
                    assert_eq!(level, LogLevel::Warning);
                    logged += 1;
                }
                Event::Wire {
                    wire,
                    plain,
                    sample,
                    status,
                } => {
                    assert_eq!(wire, vec![0; length]);
                    assert!(plain.is_none());
                    assert_eq!(sample, 0);
                    assert_eq!(status, expected_status);
                    captured += 1;
                }
                _ => panic!("invalid datagram must not reach the route"),
            });
            assert_eq!((logged, captured), (logs, 1));
            assert_eq!(pool.outstanding(), 0);
        }
    }
}
