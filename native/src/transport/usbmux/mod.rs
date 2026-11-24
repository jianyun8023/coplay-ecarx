//! USBMUX/TCP protocol owner over Android-owned USB I/O. Compared with LIVI mux.rs at
//! 6ac88bab7351a39b0cffac20c5dcf92ca848319b; ported from our Kotlin behavior, not its Tokio runtime.
pub mod framer;
pub mod tcp;

const TCP_HEADER: usize = 20;
fn u16_at(bytes: &[u8], at: usize) -> u16 {
    u16::from_be_bytes(bytes[at..at + 2].try_into().unwrap())
}
fn u32_at(bytes: &[u8], at: usize) -> u32 {
    u32::from_be_bytes(bytes[at..at + 4].try_into().unwrap())
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum HandshakeAction {
    Accept,
    DiscardStaleTcp,
    Reject,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum TcpControl {
    Acknowledge,
    Connect,
    Finish,
    Reset,
}

#[derive(Debug, PartialEq, Eq)]
pub struct TcpPacket<'a> {
    pub destination: u16,
    pub flags: u8,
    pub sequence: u32,
    pub acknowledgement: u32,
    pub window: u16,
    pub payload: &'a [u8],
}

pub struct Host {
    sequence: u16,
    acknowledgement: u16,
    next_port: u16,
    stale: u32,
}
impl Host {
    pub fn new() -> Self {
        Self {
            sequence: 0,
            acknowledgement: 0,
            next_port: 1,
            stale: 0,
        }
    }
    pub fn version() -> Vec<u8> {
        let mut bytes = vec![0; 20];
        bytes[4..8].copy_from_slice(&20u32.to_be_bytes());
        bytes[8..12].copy_from_slice(&2u32.to_be_bytes());
        bytes
    }
    // Timeout remains an I/O concern.
    pub fn handshake(&mut self, protocol: i32, length: i32, word: i32) -> HandshakeAction {
        if protocol == 0 && length == 20 && word == 2 {
            return HandshakeAction::Accept;
        }
        if protocol != 6 {
            return HandshakeAction::Reject;
        }
        self.stale += 1;
        if self.stale > 32 {
            HandshakeAction::Reject
        } else {
            HandshakeAction::DiscardStaleTcp
        }
    }
    pub fn frame(&self, protocol: i32, payload: &[u8]) -> Vec<u8> {
        let mut frame = Vec::with_capacity(16 + payload.len());
        frame.extend_from_slice(&protocol.to_be_bytes());
        frame.extend_from_slice(&((16 + payload.len()) as u32).to_be_bytes());
        frame.extend_from_slice(&0xfeedfaceu32.to_be_bytes());
        frame.extend_from_slice(&self.sequence.to_be_bytes());
        frame.extend_from_slice(&self.acknowledgement.to_be_bytes());
        frame.extend_from_slice(payload);
        frame
    }
    pub fn sent(&mut self) {
        self.sequence = self.sequence.wrapping_add(1);
    }
    pub fn received(&mut self, sequence: u16) {
        self.acknowledgement = sequence;
    }
    pub fn port(&mut self, active: &[i32]) -> Option<u16> {
        let active: std::collections::HashSet<i32> = active.iter().copied().collect();
        for _ in 0..65535 {
            let port = self.next_port;
            self.next_port = if port == u16::MAX { 1 } else { port + 1 };
            if !active.contains(&(port as i32)) {
                return Some(port);
            }
        }
        None
    }
}

pub fn segment(
    source: u16,
    destination: u16,
    sequence: u32,
    ack: u32,
    flags: u8,
    payload: &[u8],
) -> Vec<u8> {
    let mut frame = Vec::with_capacity(TCP_HEADER + payload.len());
    frame.extend_from_slice(&source.to_be_bytes());
    frame.extend_from_slice(&destination.to_be_bytes());
    frame.extend_from_slice(&sequence.to_be_bytes());
    frame.extend_from_slice(&ack.to_be_bytes());
    frame.extend_from_slice(&[0x50, flags, 2, 0, 0, 0, 0, 0]);
    frame.extend_from_slice(payload);
    frame
}
pub fn control(
    source: u16,
    destination: u16,
    sequence: u32,
    ack: u32,
    command: TcpControl,
) -> Vec<u8> {
    let flags = match command {
        TcpControl::Connect => 0x02,
        TcpControl::Finish => 0x11,
        TcpControl::Reset => 0x14,
        TcpControl::Acknowledge => 0x10,
    };
    segment(source, destination, sequence, ack, flags, &[])
}
pub fn parse_tcp(frame: &[u8]) -> Result<TcpPacket<'_>, &'static str> {
    if frame.len() < TCP_HEADER {
        return Err("USBMUX TCP frame is shorter than its header");
    }
    let header = ((frame[12] >> 4) as usize) * 4;
    if header < TCP_HEADER || header > frame.len() {
        return Err("Invalid USBMUX TCP header length");
    }
    Ok(TcpPacket {
        destination: u16_at(frame, 2),
        flags: frame[13],
        sequence: u32_at(frame, 4),
        acknowledgement: u32_at(frame, 8),
        window: u16_at(frame, 14),
        payload: &frame[header..],
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tcp_fields_preserve_unsigned_bits_options_and_borrowed_payload() {
        let frame = [
            0x04, 0xd2, 0xf2, 0x7e, 0x89, 0xab, 0xcd, 0xef, 0xfe, 0xdc, 0xba, 0x98, 0x6f, 0xff,
            0xab, 0xcd, 0, 0, 0, 0, 1, 2, 3, 4, 0, 0xff, 42,
        ];
        let packet = parse_tcp(&frame).unwrap();
        assert_eq!(
            packet,
            TcpPacket {
                destination: 62078,
                flags: 0xff,
                sequence: 0x89abcdef,
                acknowledgement: 0xfedcba98,
                window: 0xabcd,
                payload: &[0, 0xff, 42],
            }
        );
        assert_eq!(packet.payload.as_ptr(), frame[24..].as_ptr());
        assert!(parse_tcp(&frame[..24]).unwrap().payload.is_empty());
    }

    #[test]
    fn tcp_header_validation_and_error_messages_are_unchanged() {
        for length in 0..TCP_HEADER {
            assert_eq!(
                parse_tcp(&vec![0; length]),
                Err("USBMUX TCP frame is shorter than its header")
            );
        }
        for header in [0x00, 0x40, 0x60, 0xf0] {
            let mut frame = [0; TCP_HEADER];
            frame[12] = header;
            assert_eq!(parse_tcp(&frame), Err("Invalid USBMUX TCP header length"));
        }
        let mut frame = [0; TCP_HEADER];
        frame[12] = 0x5f;
        assert!(parse_tcp(&frame).unwrap().payload.is_empty());
    }

    #[test]
    fn handshake_retains_the_stale_limit_and_version_acceptance() {
        let mut host = Host::new();
        assert_eq!(host.handshake(1, 20, 2), HandshakeAction::Reject);
        for _ in 0..32 {
            assert_eq!(host.handshake(6, 0, 0), HandshakeAction::DiscardStaleTcp);
        }
        assert_eq!(host.handshake(0, 20, 2), HandshakeAction::Accept);
        assert_eq!(host.handshake(6, 0, 0), HandshakeAction::Reject);
        assert_eq!(host.handshake(0, 19, 2), HandshakeAction::Reject);
        assert_eq!(host.handshake(0, 20, 3), HandshakeAction::Reject);
    }

    #[test]
    fn named_control_actions_keep_the_exact_tcp_bytes() {
        for (command, flags) in [
            (TcpControl::Acknowledge, 0x10),
            (TcpControl::Connect, 0x02),
            (TcpControl::Finish, 0x11),
            (TcpControl::Reset, 0x14),
        ] {
            assert_eq!(
                control(1, 62078, 0x89abcdef, 0xfedcba98, command),
                [
                    0, 1, 0xf2, 0x7e, 0x89, 0xab, 0xcd, 0xef, 0xfe, 0xdc, 0xba, 0x98, 0x50, flags,
                    2, 0, 0, 0, 0, 0,
                ]
            );
        }
    }
}
