//! The existing DIM MQTT wire contract. Socket ownership and cancellation stay with the host.
pub mod observer;
pub mod projection;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct HealthSnapshot {
    pub connect_attempts: i64,
    pub connections: i64,
    pub connect_failures: i64,
    pub publish_attempts: i64,
    pub pubacks: i64,
    pub publish_failures: i64,
    pub puback_timeouts: i64,
    pub subacks: i64,
    pub subscriptions_accepted: i64,
    pub subscriptions_rejected: i64,
    pub unexpected_disconnects: i64,
    pub socket_timeouts: i64,
}

pub enum HealthEvent {
    ConnectAttempt,
    Connected,
    ConnectFailed,
    PublishAttempt,
    Puback,
    PublishFailed,
    PubackTimeout,
    UnexpectedDisconnect,
    SocketTimeout,
}

impl HealthSnapshot {
    pub fn record(&mut self, event: HealthEvent) {
        let counter = match event {
            HealthEvent::ConnectAttempt => &mut self.connect_attempts,
            HealthEvent::Connected => &mut self.connections,
            HealthEvent::ConnectFailed => &mut self.connect_failures,
            HealthEvent::PublishAttempt => &mut self.publish_attempts,
            HealthEvent::Puback => &mut self.pubacks,
            HealthEvent::PublishFailed => &mut self.publish_failures,
            HealthEvent::PubackTimeout => &mut self.puback_timeouts,
            HealthEvent::UnexpectedDisconnect => &mut self.unexpected_disconnects,
            HealthEvent::SocketTimeout => &mut self.socket_timeouts,
        };
        *counter = counter.saturating_add(1);
    }
    pub fn subscribed(&mut self, accepted: usize) {
        self.subacks = self.subacks.saturating_add(1);
        self.subscriptions_accepted = self.subscriptions_accepted.saturating_add(accepted as i64);
        self.subscriptions_rejected = self
            .subscriptions_rejected
            .saturating_add((observer::TOPICS.len() - accepted) as i64);
    }
    pub fn report(&self) -> String {
        format!("connectAttempts={} connections={} reconnects={} connectFailures={} publishAttempts={} pubacks={} publishFailures={} pubackTimeouts={} subacks={} subscriptionsAccepted={} subscriptionsRejected={} unexpectedDisconnects={} socketTimeouts={}",
            self.connect_attempts, self.connections, self.connections.saturating_sub(1).max(0),
            self.connect_failures, self.publish_attempts, self.pubacks, self.publish_failures,
            self.puback_timeouts, self.subacks, self.subscriptions_accepted,
            self.subscriptions_rejected, self.unexpected_disconnects, self.socket_timeouts)
    }
}

pub fn frame(kind: u8, body: &[u8]) -> Vec<u8> {
    let mut out = vec![kind];
    let mut remaining = body.len();
    loop {
        let digit = (remaining % 128) as u8;
        remaining /= 128;
        out.push(digit | if remaining > 0 { 0x80 } else { 0 });
        if remaining == 0 {
            break;
        }
    }
    out.extend_from_slice(body);
    out
}

pub fn string(out: &mut Vec<u8>, bytes: &[u8]) {
    out.extend_from_slice(&(bytes.len() as u16).to_be_bytes());
    out.extend_from_slice(bytes);
}

pub fn connect(client: &[u8]) -> Vec<u8> {
    let mut body = b"\0\x04MQTT\x04\x02\0\0".to_vec();
    string(&mut body, client);
    frame(0x10, &body)
}

pub fn publish(id: i32, topic: &[u8], payload: &[u8]) -> Vec<u8> {
    let mut body = Vec::new();
    string(&mut body, topic);
    body.extend_from_slice(&(id as u16).to_be_bytes());
    body.extend_from_slice(payload);
    frame(0x32, &body)
}

pub fn escape(value: &[u16]) -> Vec<u16> {
    let mut out = Vec::with_capacity(value.len());
    for &ch in value {
        match ch {
            34 | 92 => {
                out.push(92);
                out.push(ch);
            }
            0..=31 => out.push(32),
            _ => out.push(ch),
        }
    }
    out
}

// Preserve the old reader's three-byte remaining-length limit and caller-provided body limit.
pub fn length_digit(
    length: &mut usize,
    multiplier: &mut usize,
    digit: u8,
    maximum: usize,
) -> Option<bool> {
    *length += (digit & 127) as usize * *multiplier;
    if *length > maximum {
        return None;
    }
    if digit & 128 == 0 {
        return Some(true);
    }
    *multiplier *= 128;
    (*multiplier < 128 * 128 * 128).then_some(false)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn health_keeps_ack_timeouts_distinct_and_accumulates_reconnect_subscriptions() {
        let mut health = HealthSnapshot::default();
        assert!(health.report().contains("connections=0 reconnects=0"));
        use HealthEvent::*;
        for event in [
            ConnectAttempt,
            ConnectFailed,
            ConnectAttempt,
            Connected,
            PublishAttempt,
            PublishFailed,
            PublishAttempt,
            PubackTimeout,
            PublishFailed,
            PublishAttempt,
            Puback,
            UnexpectedDisconnect,
            SocketTimeout,
            ConnectAttempt,
            Connected,
        ] {
            health.record(event);
        }
        health.subscribed(10);
        health.subscribed(12);
        assert_eq!(health.connect_attempts, 3);
        assert_eq!(health.puback_timeouts, 1);
        let summary = health.report();
        assert!(summary.contains("connections=2 reconnects=1 connectFailures=1"));
        assert!(summary.contains("publishFailures=2 pubackTimeouts=1"));
        assert!(summary.contains("subscriptionsAccepted=22 subscriptionsRejected=2"));
    }
    #[test]
    fn fixed_peer_packets_and_boundaries() {
        assert_eq!(connect(b"id"), b"\x10\x0e\0\x04MQTT\x04\x02\0\0\0\x02id");
        assert_eq!(publish(0x1234, b"a", b"{}"), b"\x32\x07\0\x01a\x12\x34{}");
        for size in [0, 127, 128, 16383, 16384, 2097151] {
            let wire = frame(0x30, &vec![7; size]);
            let (mut n, mut m) = (0, 1);
            for &digit in &wire[1..] {
                if length_digit(&mut n, &mut m, digit, size).unwrap() {
                    break;
                }
            }
            assert_eq!(n, size);
        }
        let (mut n, mut m) = (0, 1);
        assert_eq!(length_digit(&mut n, &mut m, 3, 2), None);
        let (mut n, mut m) = (0, 1);
        for _ in 0..2 {
            assert_eq!(length_digit(&mut n, &mut m, 128, usize::MAX), Some(false));
        }
        assert_eq!(length_digit(&mut n, &mut m, 128, usize::MAX), None);
    }
    #[test]
    fn escaping_keeps_utf16_including_unpaired_surrogates() {
        assert_eq!(
            escape(&[34, 92, 0, 10, 13, 31, 32, 0xd800]),
            [92, 34, 92, 92, 32, 32, 32, 32, 32, 0xd800]
        );
    }
}
