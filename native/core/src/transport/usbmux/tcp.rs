use super::{segment, TcpControl};
use std::collections::VecDeque;

/// Effects of receiving a packet or committing its acknowledgement.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum TcpEvent {
    None,
    AcknowledgeConnect,
    AcknowledgeData,
    AcknowledgeFin,
    Reset,
    Connected,
    Closed,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum TcpFailure {
    None,
    Reset,
    HostClosed,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct TcpStatus {
    pub connected: bool,
    pub closed: bool,
    pub has_received: bool,
    pub failure: TcpFailure,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum CloseAction {
    Finalize,
    Finish,
    Reset,
}

pub struct PreparedTcpPacket {
    pub source: u16,
    pub destination: u16,
    pub sequence: u32,
    pub acknowledgement: u32,
    pub segment: Vec<u8>,
}

/// Terminal state transferred to the platform after the live owner is retired.
pub struct RetiredTcp {
    pub source: u16,
    pub destination: u16,
    pub sequence: u32,
    pub acknowledgement: u32,
    pub connected: bool,
    pub failure: TcpFailure,
    received: VecDeque<Vec<u8>>,
}

impl RetiredTcp {
    /// Borrow remaining payloads in receive order without exposing the queue container.
    pub fn packets(&self) -> impl Iterator<Item = &[u8]> {
        self.received.iter().map(Vec::as_slice)
    }
}

enum Pending {
    Connect,
    Data(bool),
    Fin,
}
pub struct Tcp {
    source: u16,
    destination: u16,
    sequence: u32,
    ack: u32,
    connected: bool,
    closed: bool,
    failure: TcpFailure,
    received: VecDeque<Vec<u8>>,
    pending: Option<Pending>,
}
impl Tcp {
    pub fn new(source: u16, destination: u16) -> Self {
        Self {
            source,
            destination,
            sequence: 0,
            ack: 0,
            connected: false,
            closed: false,
            failure: TcpFailure::None,
            received: VecDeque::new(),
            pending: None,
        }
    }
    pub fn status(&self) -> TcpStatus {
        TcpStatus {
            connected: self.connected,
            closed: self.closed,
            has_received: !self.received.is_empty(),
            failure: self.failure,
        }
    }
    pub fn control(&self, command: TcpControl) -> Vec<u8> {
        super::control(
            self.source,
            self.destination,
            self.sequence,
            self.ack,
            command,
        )
    }
    pub fn prepare(&self, payload: &[u8]) -> PreparedTcpPacket {
        PreparedTcpPacket {
            source: self.source,
            destination: self.destination,
            sequence: self.sequence,
            acknowledgement: self.ack,
            segment: segment(
                self.source,
                self.destination,
                self.sequence,
                self.ack,
                0x10,
                payload,
            ),
        }
    }
    pub fn sent(&mut self, count: u32) {
        self.sequence = self.sequence.wrapping_add(count);
    }
    pub fn receive(&mut self, flags: u8, sequence: u32, payload: Vec<u8>) -> TcpEvent {
        // Unlike LIVI, our existing implementation gives RST priority over SYN+ACK.
        if flags & 4 != 0 {
            self.failure = TcpFailure::Reset;
            self.closed = true;
            return TcpEvent::Reset;
        }
        if self.closed {
            return TcpEvent::None;
        }
        if flags & 0x12 == 0x12 {
            self.sequence = self.sequence.wrapping_add(1);
            self.ack = sequence.wrapping_add(1);
            self.pending = Some(Pending::Connect);
            return TcpEvent::AcknowledgeConnect;
        }
        if !payload.is_empty() {
            self.ack = self.ack.wrapping_add(payload.len() as u32);
            self.received.push_back(payload);
            self.pending = Some(Pending::Data(flags & 1 != 0));
            return TcpEvent::AcknowledgeData;
        }
        if flags & 1 != 0 {
            self.ack = self.ack.wrapping_add(1);
            self.pending = Some(Pending::Fin);
            return TcpEvent::AcknowledgeFin;
        }
        TcpEvent::None
    }
    pub fn ack_sent(&mut self) -> TcpEvent {
        match self.pending.take() {
            Some(Pending::Connect) if !self.closed => {
                self.connected = true;
                TcpEvent::Connected
            }
            Some(Pending::Data(true)) if !self.closed => {
                self.ack = self.ack.wrapping_add(1);
                self.pending = Some(Pending::Fin);
                TcpEvent::AcknowledgeFin
            }
            Some(Pending::Fin) => {
                self.closed = true;
                TcpEvent::Closed
            }
            _ => TcpEvent::None,
        }
    }
    pub fn recv(&mut self, max: usize) -> Option<Vec<u8>> {
        let Some(mut packet) = self.received.pop_front() else {
            return self.closed.then(Vec::new);
        };
        if packet.len() > max {
            let rest = packet.split_off(max);
            self.received.push_front(rest);
        }
        Some(packet)
    }
    // Kotlin serializes final retirement with writes.
    pub fn close_plan(&mut self, abort: bool) -> CloseAction {
        if self.closed {
            return CloseAction::Finalize;
        }
        self.closed = true;
        if abort {
            CloseAction::Reset
        } else if self.connected {
            CloseAction::Finish
        } else {
            CloseAction::Finalize
        }
    }
    pub fn host_close(&mut self, failed: bool) -> bool {
        if self.closed {
            return false;
        }
        self.closed = true;
        if failed {
            self.failure = TcpFailure::HostClosed;
        }
        true
    }
    pub fn retire(self) -> RetiredTcp {
        RetiredTcp {
            source: self.source,
            destination: self.destination,
            sequence: self.sequence,
            acknowledgement: self.ack,
            connected: self.connected,
            failure: self.failure,
            received: self.received,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn connect_data_and_fin_commit_only_after_their_ack_is_sent() {
        let mut tcp = Tcp::new(1, 62078);
        assert_eq!(
            tcp.receive(0x12, u32::MAX, vec![]),
            TcpEvent::AcknowledgeConnect
        );
        assert!(!tcp.status().connected);
        assert_eq!(tcp.ack, 0);
        assert_eq!(tcp.ack_sent(), TcpEvent::Connected);
        assert!(tcp.status().connected);
        assert_eq!(
            tcp.receive(0x11, 99, vec![1, 2, 3]),
            TcpEvent::AcknowledgeData
        );
        assert_eq!(tcp.ack, 3);
        assert!(tcp.status().has_received);
        assert!(!tcp.status().closed);
        assert_eq!(tcp.ack_sent(), TcpEvent::AcknowledgeFin);
        assert_eq!(tcp.ack, 4);
        assert!(!tcp.status().closed);
        assert_eq!(tcp.ack_sent(), TcpEvent::Closed);
        assert_eq!(tcp.recv(2), Some(vec![1, 2]));
        assert_eq!(tcp.recv(2), Some(vec![3]));
        assert_eq!(tcp.recv(2), Some(vec![]));
        assert!(!tcp.status().has_received);
        assert_eq!(tcp.ack_sent(), TcpEvent::None);
    }

    #[test]
    fn reset_keeps_priority_and_pending_connect_cannot_reopen_a_closed_socket() {
        let mut tcp = Tcp::new(1, 2);
        assert_eq!(tcp.receive(0x12, 5, vec![]), TcpEvent::AcknowledgeConnect);
        assert!(tcp.host_close(true));
        assert_eq!(tcp.status().failure, TcpFailure::HostClosed);
        assert_eq!(tcp.ack_sent(), TcpEvent::None);
        assert_eq!(tcp.receive(0x17, 10, vec![1]), TcpEvent::Reset);
        assert_eq!(tcp.status().failure, TcpFailure::Reset);
        assert!(!tcp.status().connected);
        assert!(!tcp.status().has_received);
        assert_eq!(tcp.receive(0x12, 10, vec![]), TcpEvent::None);
        assert!(!tcp.host_close(true));
    }

    #[test]
    fn standalone_fin_and_close_plans_keep_their_existing_branches() {
        let mut tcp = Tcp::new(1, 2);
        assert_eq!(tcp.receive(0x10, 0, vec![]), TcpEvent::None);
        assert_eq!(tcp.recv(1), None);
        assert_eq!(tcp.receive(0x01, 0, vec![]), TcpEvent::AcknowledgeFin);
        assert_eq!(tcp.ack_sent(), TcpEvent::Closed);
        for (connected, abort, expected) in [
            (false, false, CloseAction::Finalize),
            (true, false, CloseAction::Finish),
            (false, true, CloseAction::Reset),
            (true, true, CloseAction::Reset),
        ] {
            let mut tcp = Tcp::new(1, 2);
            if connected {
                tcp.receive(0x12, 0, vec![]);
                tcp.ack_sent();
            }
            assert_eq!(tcp.close_plan(abort), expected);
            assert_eq!(tcp.close_plan(abort), CloseAction::Finalize);
            assert!(tcp.status().closed);
        }
    }

    #[test]
    fn preparing_data_does_not_commit_sequence_and_success_wraps() {
        let mut tcp = Tcp::new(1, 62078);
        tcp.sent(u32::MAX);
        for _ in 0..2 {
            let packet = tcp.prepare(&[1, 2]);
            assert_eq!(packet.source, 1);
            assert_eq!(packet.destination, 62078);
            assert_eq!(packet.sequence, u32::MAX);
            assert_eq!(packet.acknowledgement, 0);
            let parsed = super::super::parse_tcp(&packet.segment).unwrap();
            assert_eq!(parsed.sequence, u32::MAX);
            assert_eq!(parsed.payload, [1, 2]);
        }
        tcp.sent(2);
        assert_eq!(tcp.prepare(&[]).sequence, 1);
    }
}
