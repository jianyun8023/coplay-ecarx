//! CarPlay timing packets and the complete NtpClock sample/offset owner.
//! Compared with LIVI 6ac88bab7351a39b0cffac20c5dcf92ca848319b timing.rs/timing_sync.rs;
//! ported from our Kotlin contract: signed NTP values, Long wrapping and Java rounding stay intact.

pub const PACKET_BYTES: usize = 32;
const TWO32: f64 = 4_294_967_296.0;

pub struct TimingClock {
    offset_ns: i64,
    delays: [f64; 8],
    delay_index: usize,
    pick_left: u32,
    pick_rtt: f64,
    pick_offset: f64,
    pending: Option<i128>,
    synced: bool,
}

/// Platform-neutral filter state; adapters serialize floating-point bits and signed NTP values.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct TimingSnapshot {
    pub offset_ns: i64,
    pub delays: [f64; 8],
    pub delay_index: usize,
    pub pick_left: u32,
    pub pick_rtt: f64,
    pub pick_offset: f64,
    pub pending: Option<i128>,
    pub synced: bool,
}

impl TimingClock {
    pub fn new(mono: i64, wall_millis: i64) -> Self {
        let seconds = wall_millis as f64 / 1000.0 + 2_208_988_800.0;
        let whole = seconds.floor() as i64;
        let fraction = ((seconds - whole as f64) * TWO32).floor() as i64;
        let ntp = (((whole as i128) << 32) | fraction as i128) as u64;
        let wall_ns = ((ntp as u128 * 1_000_000_000) >> 32) as i64;
        Self {
            offset_ns: wall_ns.wrapping_sub(mono),
            delays: [f64::INFINITY; 8],
            delay_index: 0,
            pick_left: 2,
            pick_rtt: f64::INFINITY,
            pick_offset: 0.0,
            pending: None,
            synced: false,
        }
    }

    pub fn synced_ntp(&self, mono: i64) -> i128 {
        ntp_from_nanos(mono.wrapping_add(self.offset_ns))
    }

    pub fn request(&mut self, mono: i64) -> [u8; PACKET_BYTES] {
        let mut packet = header(210);
        let t1 = self.synced_ntp(mono);
        self.pending = Some(t1);
        packet[24..32].copy_from_slice(&(t1 as u64).to_be_bytes());
        packet
    }

    pub fn reply(
        &self,
        request: &[u8; PACKET_BYTES],
        receive_ns: i64,
        send_ns: i64,
    ) -> [u8; PACKET_BYTES] {
        let mut packet = header(211);
        packet[8..16].copy_from_slice(&request[24..32]);
        packet[16..24].copy_from_slice(&(self.synced_ntp(receive_ns) as u64).to_be_bytes());
        packet[24..32].copy_from_slice(&(self.synced_ntp(send_ns) as u64).to_be_bytes());
        packet
    }

    pub fn sample(&mut self, response: &[u8; PACKET_BYTES], mono: i64) {
        let t4 = self.synced_ntp(mono);
        let read = |at| u64::from_be_bytes(response[at..at + 8].try_into().unwrap()) as i128;
        let (t1, t2, t3) = (read(8), read(16), read(24));
        if self.pending != Some(t1) {
            return;
        }
        self.pending = None;
        // Kotlin combines exact BigInteger differences before converting once to Double.
        let offset = ((t2 - t1) + (t3 - t4)) as f64 * 0.5 / TWO32;
        let rtt = ((t4 - t1) - (t3 - t2)) as f64 / TWO32;
        if rtt < 0.0 {
            return;
        }
        if rtt < self.pick_rtt {
            self.pick_rtt = rtt;
            self.pick_offset = offset;
        }
        self.pick_left -= 1;
        if self.pick_left > 0 {
            return;
        }
        let (rtt, offset) = (self.pick_rtt, self.pick_offset);
        self.pick_left = 2;
        self.pick_rtt = f64::INFINITY;
        let use_sample = self.delays.iter().all(|&delay| rtt <= delay);
        self.delays[self.delay_index] = rtt;
        self.delay_index = (self.delay_index + 1) % self.delays.len();
        if use_sample {
            let stepping = !self.synced || offset.abs() > 0.128;
            let applied = if stepping { offset } else { offset / 8.0 };
            self.offset_ns = self.offset_ns.wrapping_add(java_round(applied * 1e9));
            if stepping {
                self.delays.fill(f64::INFINITY);
                self.delay_index = 0;
                self.pending = None;
                self.synced = true;
            }
        }
    }

    pub fn snapshot(&self) -> TimingSnapshot {
        TimingSnapshot {
            offset_ns: self.offset_ns,
            delays: self.delays,
            delay_index: self.delay_index,
            pick_left: self.pick_left,
            pick_rtt: self.pick_rtt,
            pick_offset: self.pick_offset,
            pending: self.pending,
            synced: self.synced,
        }
    }

    pub fn restore(state: TimingSnapshot) -> Option<Self> {
        if state.delay_index >= 8 || !(1..=2).contains(&state.pick_left) {
            return None;
        }
        Some(Self {
            offset_ns: state.offset_ns,
            delays: state.delays,
            delay_index: state.delay_index,
            pick_left: state.pick_left,
            pick_rtt: state.pick_rtt,
            pick_offset: state.pick_offset,
            pending: state.pending,
            synced: state.synced,
        })
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum TimingAction {
    Ignore,
    Reply,
    Sample,
}

pub fn action(message: &[u8], from_peer: bool) -> TimingAction {
    if message.len() < PACKET_BYTES {
        return TimingAction::Ignore;
    }
    match message[1] {
        210 => TimingAction::Reply,
        211 if from_peer => TimingAction::Sample,
        _ => TimingAction::Ignore,
    }
}

fn header(kind: u8) -> [u8; PACKET_BYTES] {
    let mut packet = [0; PACKET_BYTES];
    packet[0..4].copy_from_slice(&[0x80, kind, 0, 7]);
    packet
}

fn ntp_from_nanos(ns: i64) -> i128 {
    ((ns.div_euclid(1_000_000_000) as i128) << 32)
        | ((ns.rem_euclid(1_000_000_000) as i128) << 32) / 1_000_000_000
}

fn java_round(value: f64) -> i64 {
    let floor = value.floor();
    (if value - floor >= 0.5 {
        floor + 1.0
    } else {
        floor
    }) as i64
}

#[cfg(test)]
mod tests {
    use super::*;

    fn answer(request: &[u8; 32], skew: i128) -> [u8; 32] {
        let mut packet = header(211);
        let t1 = u64::from_be_bytes(request[24..32].try_into().unwrap());
        packet[8..16].copy_from_slice(&t1.to_be_bytes());
        let peer = (t1 as i128 + skew + (1i128 << 31)) as u64;
        packet[16..24].copy_from_slice(&peer.to_be_bytes());
        packet[24..32].copy_from_slice(&peer.to_be_bytes());
        packet
    }

    #[test]
    fn golden_packets_and_peer_policy() {
        let mut clock = TimingClock::new(0, 0);
        let request = clock.request(0);
        assert_eq!(&request[0..4], &[0x80, 210, 0, 7]);
        assert_eq!(&request[24..32], &0x83aa_7e80_0000_0000u64.to_be_bytes());
        let reply = clock.reply(&request, 0, 1_000_000_000);
        assert_eq!(&reply[0..4], &[0x80, 211, 0, 7]);
        assert_eq!(&reply[8..16], &request[24..32]);
        assert_eq!(action(&request, false), TimingAction::Reply);
        assert_eq!(action(&reply, false), TimingAction::Ignore);
        assert_eq!(action(&reply, true), TimingAction::Sample);
        assert_eq!(action(&reply[..31], true), TimingAction::Ignore);
    }

    #[test]
    fn matching_two_sample_step_then_slew_and_delay_rejection() {
        let mut clock = TimingClock::new(0, 0);
        for now in [0, 10_000_000_000] {
            let request = clock.request(now);
            clock.sample(&answer(&request, 5i128 << 32), now + 1_000_000_000);
        }
        assert!(clock.synced);
        assert_eq!(clock.offset_ns, 2_208_988_805_000_000_000);
        for now in [20_000_000_000, 30_000_000_000] {
            let request = clock.request(now);
            clock.sample(&answer(&request, 1i128 << 28), now + 1_000_000_000);
        }
        assert_eq!(clock.offset_ns, 2_208_988_805_007_812_500);
        let before = clock.offset_ns;
        for now in [40_000_000_000, 50_000_000_000] {
            let request = clock.request(now);
            clock.sample(&answer(&request, 20i128 << 32), now + 2_000_000_000);
        }
        assert_eq!(clock.offset_ns, before);
    }

    #[test]
    fn stale_negative_and_duplicate_samples_do_not_count() {
        let mut clock = TimingClock::new(0, 0);
        let old = clock.request(0);
        let current = clock.request(1_000_000_000);
        clock.sample(&answer(&old, 5i128 << 32), 2_000_000_000);
        assert_eq!(clock.pick_left, 2);
        let mut negative = answer(&current, 0);
        let t2 = u64::from_be_bytes(negative[16..24].try_into().unwrap());
        negative[24..32].copy_from_slice(&(t2 + (10u64 << 32)).to_be_bytes());
        clock.sample(&negative, 2_000_000_000);
        assert_eq!(clock.pick_left, 2);
        clock.sample(&answer(&current, 5i128 << 32), 2_000_000_000);
        assert_eq!(clock.pick_left, 2);
        assert!(clock.pending.is_none());
    }

    #[test]
    fn signed_time_wrapping_and_java_rounding_survive_the_value_token() {
        for wall in [i64::MIN, -1, 0, 1, 1_700_000_000_123, i64::MAX] {
            for mono in [i64::MIN, -1, 0, i64::MAX] {
                let mut clock = TimingClock::new(mono, wall);
                clock.request(mono);
                let restored = TimingClock::restore(clock.snapshot()).unwrap();
                assert_eq!(restored.snapshot(), clock.snapshot());
                assert_eq!(restored.synced_ntp(mono), clock.synced_ntp(mono));
            }
        }
        assert_eq!(ntp_from_nanos(-1), -5);
        assert_eq!(java_round(-0.5), 0);
        assert_eq!(java_round(0.49999999999999994), 0);
        assert_eq!(java_round(f64::INFINITY), i64::MAX);
        assert_eq!(java_round(f64::NAN), 0);
    }
}
