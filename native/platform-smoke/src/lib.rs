//! Host adapters consuming the public core contracts, without Android or Java resources.

use carplay_core::media::audio::uplink::DatagramSink;
use carplay_core::media::stats::Clock;
use carplay_core::transport::ncm::bulk_io::BulkOutcome;
use std::collections::VecDeque;
use std::io::{self, Cursor, Read, Write};
use std::net::{Ipv4Addr, SocketAddr, UdpSocket};
use std::time::{Duration, Instant};

/// Monotonic nanoseconds relative to this adapter's creation, not a wall-clock epoch.
pub struct HostClock {
    origin: Instant,
}

impl Default for HostClock {
    fn default() -> Self {
        Self {
            origin: Instant::now(),
        }
    }
}

impl Clock for HostClock {
    fn now_ns(&self) -> i64 {
        self.origin.elapsed().as_nanos() as i64
    }

    fn thread_cpu_ns(&self) -> i64 {
        // std has no calling-thread CPU clock; elapsed wall time is not a substitute.
        -1
    }
}

/// Both endpoints are bound to IPv4 loopback; no external destination is accepted.
pub struct LoopbackDatagram {
    socket: UdpSocket,
    destination: SocketAddr,
}

impl LoopbackDatagram {
    pub fn pair() -> io::Result<(Self, UdpSocket)> {
        let receiver = UdpSocket::bind((Ipv4Addr::LOCALHOST, 0))?;
        receiver.set_read_timeout(Some(Duration::from_secs(1)))?;
        let socket = UdpSocket::bind((Ipv4Addr::LOCALHOST, 0))?;
        socket.set_write_timeout(Some(Duration::from_secs(1)))?;
        let destination = receiver.local_addr()?;
        Ok((
            Self {
                socket,
                destination,
            },
            receiver,
        ))
    }
}

impl DatagramSink for LoopbackDatagram {
    fn send(&mut self, packet: &[u8]) -> i32 {
        match self.socket.send_to(packet, self.destination) {
            Ok(_) => 1,
            Err(error) => -error.raw_os_error().unwrap_or(1),
        }
    }
}

/// A finite in-memory completion source. Errors have unknown progress, just as native bulk I/O.
/// The queue describes platform completions; retry/drop/close policy stays in the core.
pub struct MemoryBulk {
    data: Cursor<Vec<u8>>,
    completions: VecDeque<io::Result<usize>>,
}

impl MemoryBulk {
    pub fn new(data: Vec<u8>, completions: impl IntoIterator<Item = io::Result<usize>>) -> Self {
        Self {
            data: Cursor::new(data),
            completions: completions.into_iter().collect(),
        }
    }

    fn next_count(&mut self, capacity: usize) -> io::Result<usize> {
        let count = self
            .completions
            .pop_front()
            .unwrap_or_else(|| Err(io::Error::from(io::ErrorKind::UnexpectedEof)))?;
        if count > capacity {
            return Err(io::Error::new(
                io::ErrorKind::InvalidData,
                "completion exceeds transfer buffer",
            ));
        }
        Ok(count)
    }

    pub fn receive(&mut self, buffer: &mut [u8]) -> BulkOutcome {
        let result = self.next_count(buffer.len()).and_then(|count| {
            self.data.read_exact(&mut buffer[..count])?;
            Ok(count)
        });
        bulk_outcome(result)
    }

    pub fn send(&mut self, buffer: &[u8]) -> BulkOutcome {
        let result = self.next_count(buffer.len()).and_then(|count| {
            self.data.write_all(&buffer[..count])?;
            Ok(count)
        });
        bulk_outcome(result)
    }

    pub fn into_bytes(self) -> Vec<u8> {
        self.data.into_inner()
    }
}

fn bulk_outcome(result: io::Result<usize>) -> BulkOutcome {
    match result {
        Ok(bytes) => BulkOutcome::Completed { bytes },
        Err(error) if error.kind() == io::ErrorKind::Interrupted => BulkOutcome::Interrupted,
        Err(error) if error.kind() == io::ErrorKind::TimedOut => BulkOutcome::TimedOut {
            message: error.to_string(),
        },
        Err(error) => BulkOutcome::Failed {
            message: error.to_string(),
        },
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use carplay_core::media::audio::uplink::Uplink;
    use carplay_core::media::stats::{ReceiveStats, SESSION_REPORT_INTERVAL_NS};
    use carplay_core::protocols::crypto::{counter_nonce, StreamKey};
    use carplay_core::session::control_deadline::Deadline;
    use carplay_core::transport::ncm::bulk_io::{read_bulk, write_ntb, WriteOutcome};
    use carplay_core::transport::ncm::{ntb16_build, ntb16_parse};
    use std::cell::Cell;

    struct ReplayClock<'a> {
        now: &'a Cell<i64>,
        cpu: &'a Cell<i64>,
    }

    impl Clock for ReplayClock<'_> {
        fn now_ns(&self) -> i64 {
            self.now.get()
        }

        fn thread_cpu_ns(&self) -> i64 {
            self.cpu.get()
        }
    }

    #[test]
    fn host_clock_feeds_core_and_preserves_unknown_thread_cpu() {
        let clock = HostClock::default();
        let before = clock.now_ns();
        assert!(before >= 0);
        assert!(clock.now_ns() >= before);
        assert_eq!(clock.thread_cpu_ns(), -1);
        let mut stats = ReceiveStats::new("host".into(), SESSION_REPORT_INTERVAL_NS, clock);
        stats.reading();
        stats.received(4, Some(0), Some(0));
        let report = stats.flush(true, &String::new).unwrap();
        assert!(report.contains("packets=1 bytes=4"));
        assert!(!report.contains("threadCpuMs="));
    }

    #[test]
    fn replay_clock_drives_core_timing_gaps_and_cpu_availability() {
        for cpu_available in [false, true] {
            let now = Cell::new(1_000_000_000);
            let cpu = Cell::new(if cpu_available { 10_000_000 } else { -1 });
            let clock = ReplayClock {
                now: &now,
                cpu: &cpu,
            };
            let mut stats = ReceiveStats::new("replay".into(), 1_000_000_000, clock);
            stats.reading();
            now.set(1_300_000_000);
            stats.received(4, Some(0), Some(0));
            now.set(1_300_100_000);
            assert!(stats.processed(&String::new).is_none());
            stats.reading();
            now.set(1_600_100_000);
            stats.received(4, Some(2), Some(960));
            now.set(2_000_000_000);
            cpu.set(if cpu_available { 17_000_000 } else { -1 });
            let report = stats.processed(&String::new).unwrap();
            for expected in [
                "packets=2 bytes=8",
                "readMaxMs=300",
                "processMaxUs=399900",
                "seqForwardGaps=1",
                "windowMs=1000",
                "readsOver250Ms=2",
                "seqGapAfterReadOver250Ms=1",
                "seqMissingAfterReadOver250Ms=1",
            ] {
                assert!(report.contains(expected), "{report}");
            }
            assert_eq!(report.contains("threadCpuMs=7"), cpu_available);
            if !cpu_available {
                assert!(!report.contains("threadCpuMs="));
            }
        }
    }

    fn receive_rtp(receiver: &UdpSocket, sequence: u16, timestamp: u32, nonce: u64, pcm: &[u8]) {
        let mut packet = [0; 2048];
        let (size, peer) = receiver.recv_from(&mut packet).unwrap();
        assert!(peer.ip().is_loopback());
        assert_eq!(size, 12 + pcm.len() + 16 + 8);
        // These are RTP wire fields, not a core state token's representation.
        assert_eq!(&packet[..2], &[0x80, 96]);
        assert_eq!(
            u16::from_be_bytes(packet[2..4].try_into().unwrap()),
            sequence
        );
        assert_eq!(
            u32::from_be_bytes(packet[4..8].try_into().unwrap()),
            timestamp
        );
        assert_eq!(&packet[8..12], &[0; 4]);
        assert_eq!(&packet[size - 8..size], &nonce.to_le_bytes());
        let aad: [u8; 8] = packet[4..12].try_into().unwrap();
        let key = StreamKey::new(&[0x42; 32]).unwrap();
        let length = key
            .open(counter_nonce(nonce), &aad, &mut packet[12..size - 8])
            .expect("core-generated RTP must authenticate");
        assert_eq!(&packet[12..12 + length], pcm);
    }

    #[test]
    fn loopback_delivers_core_rtp_sequence_timestamp_and_pcm() {
        let (datagram, receiver) = LoopbackDatagram::pair().unwrap();
        let (mut uplink, mut datagram) =
            Uplink::new(&[0x42; 32], 96, 0, 480, 7, || Some(datagram)).unwrap();
        for sequence in 0..2 {
            assert_eq!(uplink.send(&[0x34, 0x12, 0xcd, 0xab], &mut datagram), 1);
            receive_rtp(
                &receiver,
                sequence,
                u32::from(sequence) * 480,
                7 + u64::from(sequence),
                &[0x12, 0x34, 0xab, 0xcd],
            );
        }
        assert_eq!(uplink.nonce(), 9);
    }

    #[test]
    fn real_udp_failure_consumes_counters_and_replacement_resumes_nonce() {
        let (datagram, receiver) = LoopbackDatagram::pair().unwrap();
        // An oversized IPv4 datagram fails locally on Linux/macOS, without external traffic.
        let error = datagram
            .socket
            .send_to(&[0; 65_536], datagram.destination)
            .unwrap_err();
        let expected = -error.raw_os_error().unwrap_or(1);
        assert!(expected < 0);
        let (mut uplink, mut datagram) =
            Uplink::new(&[0x42; 32], 96, 0, 480, 7, || Some(datagram)).unwrap();
        assert_eq!(uplink.send(&[0; 65_536], &mut datagram), expected);
        assert_eq!(uplink.nonce(), 8);
        assert_eq!(uplink.send(&[1, 2], &mut datagram), 1);
        receive_rtp(&receiver, 1, 480, 8, &[2, 1]);
        let nonce = uplink.nonce();
        drop(uplink);
        let (mut replacement, mut datagram) =
            Uplink::new(&[0x42; 32], 96, 0, 480, nonce, || Some(datagram)).unwrap();
        assert_eq!(replacement.send(&[3, 4], &mut datagram), 1);
        receive_rtp(&receiver, 0, 0, 9, &[4, 3]);
        assert_eq!(replacement.nonce(), 10);
    }

    #[test]
    fn encoder_failure_sends_nothing_and_does_not_consume_nonce() {
        let (datagram, receiver) = LoopbackDatagram::pair().unwrap();
        let (mut uplink, mut datagram) =
            Uplink::new(&[0x42; 32], 96, 48_000, 960, 7, || Some(datagram)).unwrap();
        assert_eq!(uplink.send(&[0; 1918], &mut datagram), -1);
        assert_eq!(uplink.nonce(), 7);
        let error = receiver.recv_from(&mut [0; 2048]).unwrap_err();
        assert!(matches!(
            error.kind(),
            io::ErrorKind::WouldBlock | io::ErrorKind::TimedOut
        ));
    }

    #[test]
    fn memory_bulk_retries_interruption_and_timeout_then_delivers_core_ntb() {
        let frame = [0x5a; 64];
        let block = ntb16_build(&frame, 12, 512).unwrap();
        let mut source = MemoryBulk::new(
            block.clone(),
            [
                Err(io::ErrorKind::Interrupted.into()),
                Err(io::ErrorKind::TimedOut.into()),
                Ok(block.len()),
            ],
        );
        let mut buffer = [0; 512];
        let mut calls = 0;
        let received = read_bulk(
            &mut buffer,
            || false,
            |buffer| {
                calls += 1;
                source.receive(buffer)
            },
        );
        assert_eq!(received, Ok(Some(block.len())));
        assert_eq!(calls, 3);
        assert_eq!(ntb16_parse(&buffer[..block.len()]), vec![frame.as_slice()]);
    }

    #[test]
    fn memory_bulk_rejects_invalid_counts_and_reports_failures() {
        let mut buffer = [0; 2];
        let mut source = MemoryBulk::new(vec![1, 2, 3], [Ok(3), Ok(2)]);
        assert_eq!(
            read_bulk(&mut buffer, || false, |buffer| source.receive(buffer)),
            Err("completion exceeds transfer buffer".into())
        );
        assert_eq!(buffer, [0; 2]);
        assert_eq!(
            source.receive(&mut buffer),
            BulkOutcome::Completed { bytes: 2 }
        );
        assert_eq!(buffer, [1, 2]);
        let mut source = MemoryBulk::new(
            vec![],
            [Err(io::Error::new(
                io::ErrorKind::BrokenPipe,
                "disconnected",
            ))],
        );
        assert_eq!(
            read_bulk(&mut buffer, || false, |buffer| source.receive(buffer)),
            Err("disconnected".into())
        );
    }

    #[test]
    fn memory_bulk_close_wins_before_and_after_every_read_completion() {
        let mut buffer = [0; 4];
        assert_eq!(
            read_bulk(&mut buffer, || true, |_| panic!("closed before submission")),
            Ok(None)
        );
        for completion in [
            Ok(4),
            Err(io::ErrorKind::Interrupted.into()),
            Err(io::ErrorKind::TimedOut.into()),
            Err(io::ErrorKind::BrokenPipe.into()),
        ] {
            let closed = Cell::new(false);
            let mut source = MemoryBulk::new(vec![1, 2, 3, 4], [completion]);
            let mut calls = 0;
            assert_eq!(
                read_bulk(
                    &mut buffer,
                    || closed.get(),
                    |buffer| {
                        calls += 1;
                        let result = source.receive(buffer);
                        closed.set(true);
                        result
                    },
                ),
                Ok(None)
            );
            assert_eq!(calls, 1);
        }
    }

    #[test]
    fn memory_bulk_write_preserves_startup_drop_timeout_and_sequence_policy() {
        for opened in [false, true] {
            for failure in [
                None,
                Some(io::ErrorKind::Interrupted),
                Some(io::ErrorKind::TimedOut),
            ] {
                let mut sequence = u16::MAX;
                let mut block = ntb16_build(&[1, 2, 3, 4], sequence, 512).unwrap();
                let completion = match failure {
                    Some(kind) => Err(io::Error::new(kind, "memory completion")),
                    None => Ok(block.len()),
                };
                let mut source = MemoryBulk::new(vec![], [completion]);
                let mut calls = 0;
                let result = write_ntb(
                    &mut block,
                    &mut sequence,
                    opened,
                    || false,
                    |block, timeout| {
                        calls += 1;
                        assert_eq!(timeout, if opened { 2000 } else { 20 });
                        source.send(block)
                    },
                );
                let expected = match failure {
                    None => Ok(WriteOutcome::Sent),
                    Some(io::ErrorKind::TimedOut) if opened => {
                        Err("NCM bulk-out failed: memory completion".into())
                    }
                    _ => Ok(WriteOutcome::Dropped),
                };
                assert_eq!(result, expected);
                assert_eq!(sequence, 0);
                assert_eq!(calls, 1);
                if failure.is_none() {
                    assert_eq!(source.into_bytes(), block);
                } else {
                    assert!(source.into_bytes().is_empty());
                }
            }
        }
    }

    #[test]
    fn memory_bulk_write_close_prevents_admission_or_supersedes_completion() {
        for already_closed in [true, false] {
            let closed = Cell::new(already_closed);
            let mut sequence = 7;
            let mut block = ntb16_build(&[1, 2, 3, 4], sequence, 512).unwrap();
            let mut source = MemoryBulk::new(vec![], [Ok(block.len())]);
            let mut calls = 0;
            assert_eq!(
                write_ntb(
                    &mut block,
                    &mut sequence,
                    true,
                    || closed.get(),
                    |block, _| {
                        calls += 1;
                        let result = source.send(block);
                        closed.set(true);
                        result
                    },
                ),
                Ok(WriteOutcome::Closed)
            );
            assert_eq!(calls, usize::from(!already_closed));
            assert_eq!(sequence, if already_closed { 7 } else { 8 });
            assert_eq!(source.into_bytes().is_empty(), already_closed);
        }
    }

    #[test]
    fn named_session_authentication_action_ends_the_handshake_clock_budget() {
        let now = Cell::new(1_000_000_000);
        let cpu = Cell::new(-1);
        let clock = ReplayClock {
            now: &now,
            cpu: &cpu,
        };
        let handshake = Deadline::Budgeted {
            started: clock.now_ns(),
            timeout: i64::MAX,
        };
        assert!(handshake.needs_clock());
        now.set(60_999_999_999);
        assert_eq!(handshake.remaining(clock.now_ns()), 1);
        now.set(61_000_000_000);
        assert_eq!(handshake.remaining(clock.now_ns()), 0);
        let drive = handshake.authenticated();
        assert_eq!(drive, Deadline::AuthenticatedUnlimited);
        assert!(!drive.needs_clock());
        assert_eq!(drive.remaining(0), 30_000);
    }
}
