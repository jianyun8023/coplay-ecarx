//! Wi-Fi Direct channel planning and bounded retries; Kotlin executes SDK calls and guards.

const FIVE_CHANNELS: [i32; 9] = [36, 40, 44, 48, 149, 153, 157, 161, 165];
const FIVE_FREQUENCIES: [i32; 9] = [5180, 5200, 5220, 5240, 5745, 5765, 5785, 5805, 5825];
type RawRequest = (i32, i32);

pub fn valid_channel(channel: i32) -> bool {
    matches!(channel, 0 | -5 | -2)
        || (1..=11).contains(&channel)
        || FIVE_CHANNELS.contains(&channel)
}
pub fn frequency(channel: i32) -> i32 {
    if channel <= 0 {
        0
    } else if channel <= 11 {
        2407 + channel * 5
    } else {
        5000 + channel * 5
    }
}
pub(crate) fn remembered(value: i32) -> Option<RawRequest> {
    if (2412..=2462).contains(&value) && (value - 2412) % 5 == 0 {
        Some((3, value))
    } else if FIVE_FREQUENCIES.contains(&value) {
        Some((2, value))
    } else {
        None
    }
}
fn push_channel(plan: &mut Vec<RawRequest>, request: RawRequest) {
    if !plan.iter().any(|(_, frequency)| *frequency == request.1) {
        plan.push(request);
    }
}

pub(crate) fn plan(
    station: i32,
    preferred_mode: i32,
    preferred_frequency: i32,
    has_preferred_frequency: bool,
    channel: i32,
    band_requests: bool,
    five_ghz: bool,
) -> Vec<RawRequest> {
    if channel > 0 {
        return vec![(5, frequency(channel))];
    }
    if matches!(channel, -5 | -2) {
        let five = channel == -5;
        let aligned = remembered(station).filter(|(_, value)| {
            if five {
                (5150..=5895).contains(value)
            } else {
                (2412..=2484).contains(value)
            }
        });
        let mut result = Vec::new();
        if let Some((_, value)) = aligned {
            result.push((if five { 0 } else { 1 }, value));
        }
        if band_requests {
            result.push((if five { 6 } else { 7 }, 0));
        }
        let fixed: &[i32] = if five {
            &[5180, 5745, 5220, 5785]
        } else {
            &[2437, 2412, 2462]
        };
        for value in fixed {
            push_channel(&mut result, (if five { 2 } else { 3 }, *value));
        }
        return result;
    }
    let aligned_24 = (2412..=2462).contains(&station) && (station - 2412) % 5 == 0;
    let aligned_5 = FIVE_FREQUENCIES.contains(&station);
    let station_on_five = (5150..=5895).contains(&station);
    let preferred = if has_preferred_frequency {
        remembered(preferred_frequency)
    } else {
        None
    }
    .filter(|(_, value)| five_ghz || !(5150..=5895).contains(value));
    let switches = station_on_five
        && preferred.is_some_and(|(_, value)| (5150..=5895).contains(&value) && value != station);
    let mut result = Vec::new();
    if preferred_mode == 4 && !has_preferred_frequency && !station_on_five {
        result.push((4, 0));
    } else if !switches {
        if let Some(value) = preferred {
            push_channel(&mut result, value);
        }
    }
    if aligned_24 {
        push_channel(&mut result, (1, station));
    }
    if aligned_5 {
        push_channel(&mut result, (0, station));
    }
    // Preserve the tested shared-radio order: avoid hopping beside a 5 GHz station.
    let fallback: &[i32] = if aligned_24 || station_on_five {
        &[2437, 2412, 2462, 5180, 5745]
    } else {
        &[5180, 5745, 2437, 2412, 2462]
    };
    for value in fallback {
        if *value < 5000 || five_ghz {
            push_channel(&mut result, (if *value < 5000 { 3 } else { 2 }, *value));
        }
    }
    if switches {
        push_channel(&mut result, preferred.unwrap());
    }
    if !result.iter().any(|(mode, _)| *mode == 4) {
        result.push((4, 0));
    }
    result
}

#[cfg(test)]
fn current(owner: &[i32]) -> Option<RawRequest> {
    if owner[0] == -1 {
        return Some((4, 0));
    }
    let at = 3 + owner[0] as usize * 2;
    Some((*owner.get(at)?, *owner.get(at + 1)?))
}

// 0 preserves the platform failure, 1 adds the selected-channel context, 2 executes the guard/retry.
#[cfg(test)]
fn rejected(owner: &mut [i32], busy: bool, terminal: bool) -> i32 {
    if terminal {
        return 0;
    }
    if busy && owner[1] == 0 {
        owner[1] = 1;
        return 2;
    }
    if owner[0] as usize + 1 < (owner.len() - 3) / 2 {
        owner[0] += 1;
        owner[1] = 0;
        return 2;
    }
    owner[2]
}
#[cfg(test)]
fn compatibility(owner: &mut [i32]) -> i32 {
    if owner[2] != 0 {
        return 1;
    }
    if current(owner).is_some_and(|(mode, _)| mode == 4) {
        return 0;
    }
    owner[0] = -1;
    2
}

#[cfg(test)]
fn hotspot_conflict(sdk: i32, hotspot: bool, busy: bool, reply: i64) -> bool {
    sdk >= 33 && hotspot && busy && reply >= 1000
}

#[cfg(test)]
fn start(
    station: i32,
    preferred_mode: i32,
    preferred_frequency: i32,
    has_preferred_frequency: bool,
    channel: i32,
    band: bool,
    five: bool,
) -> Vec<i32> {
    let mut values = vec![0, 0, (channel != 0) as i32];
    values.extend(
        plan(
            station,
            preferred_mode,
            preferred_frequency,
            has_preferred_frequency,
            channel,
            band,
            five,
        )
        .into_iter()
        .flat_map(|(mode, frequency)| [mode, frequency]),
    );
    values
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum RequestMode {
    AlignedFiveGhz,
    AlignedTwoGhz,
    FixedFiveGhz,
    FixedTwoGhz,
    Compatible,
    Manual,
    BandFiveGhz,
    BandTwoGhz,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Request {
    pub mode: RequestMode,
    pub frequency_mhz: i32,
}
#[derive(Clone, Copy, Debug)]
pub enum ChannelPreference {
    Automatic,
    FiveGhz,
    TwoGhz,
    Fixed(i32),
    Other,
}
#[derive(Clone, Copy, Debug)]
pub struct PlanInput {
    pub station_frequency_mhz: i32,
    pub prefer_compatible: bool,
    pub preferred_frequency_mhz: Option<i32>,
    pub channel: ChannelPreference,
    pub band_requests: bool,
    pub five_ghz: bool,
}
fn named_request((mode, frequency_mhz): RawRequest) -> Request {
    Request {
        mode: match mode {
            0 => RequestMode::AlignedFiveGhz,
            1 => RequestMode::AlignedTwoGhz,
            2 => RequestMode::FixedFiveGhz,
            3 => RequestMode::FixedTwoGhz,
            5 => RequestMode::Manual,
            6 => RequestMode::BandFiveGhz,
            7 => RequestMode::BandTwoGhz,
            _ => RequestMode::Compatible,
        },
        frequency_mhz,
    }
}
pub fn remembered_request(frequency_mhz: i32) -> Option<Request> {
    remembered(frequency_mhz).map(named_request)
}
pub fn channel_plan(input: PlanInput) -> Vec<Request> {
    plan(
        input.station_frequency_mhz,
        if input.prefer_compatible { 4 } else { -1 },
        input.preferred_frequency_mhz.unwrap_or(0),
        input.preferred_frequency_mhz.is_some(),
        match input.channel {
            ChannelPreference::Automatic => 0,
            ChannelPreference::FiveGhz => -5,
            ChannelPreference::TwoGhz => -2,
            ChannelPreference::Fixed(channel) => channel,
            ChannelPreference::Other => -1,
        },
        input.band_requests,
        input.five_ghz,
    )
    .into_iter()
    .map(named_request)
    .collect()
}
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct StartupSnapshot {
    pub cursor: Option<usize>,
    pub busy_retried: bool,
    pub manual: bool,
    pub plan: Vec<Request>,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum RejectionEffect {
    PreserveFailure,
    AddChannelContext,
    Retry,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum CompatibilityEffect {
    PreserveFailure,
    RejectManual,
    RetryCompatible,
}
pub struct Startup {
    snapshot: StartupSnapshot,
}
impl Startup {
    pub fn new(input: PlanInput) -> Self {
        Self {
            snapshot: StartupSnapshot {
                cursor: Some(0),
                busy_retried: false,
                manual: !matches!(input.channel, ChannelPreference::Automatic),
                plan: channel_plan(input),
            },
        }
    }
    pub fn from_snapshot(snapshot: StartupSnapshot) -> Self {
        Self { snapshot }
    }
    pub fn snapshot(&self) -> StartupSnapshot {
        self.snapshot.clone()
    }
    pub fn current(&self) -> Option<Request> {
        match self.snapshot.cursor {
            None => Some(Request {
                mode: RequestMode::Compatible,
                frequency_mhz: 0,
            }),
            Some(index) => self.snapshot.plan.get(index).copied(),
        }
    }
    pub fn rejected(&mut self, busy: bool, terminal: bool) -> RejectionEffect {
        if terminal {
            return RejectionEffect::PreserveFailure;
        }
        if busy && !self.snapshot.busy_retried {
            self.snapshot.busy_retried = true;
            return RejectionEffect::Retry;
        }
        if let Some(index) = self.snapshot.cursor {
            if index + 1 < self.snapshot.plan.len() {
                self.snapshot.cursor = Some(index + 1);
                self.snapshot.busy_retried = false;
                return RejectionEffect::Retry;
            }
        }
        if self.snapshot.manual {
            RejectionEffect::AddChannelContext
        } else {
            RejectionEffect::PreserveFailure
        }
    }
    pub fn compatibility(&mut self) -> CompatibilityEffect {
        if self.snapshot.manual {
            return CompatibilityEffect::RejectManual;
        }
        if self
            .current()
            .is_some_and(|request| request.mode == RequestMode::Compatible)
        {
            return CompatibilityEffect::PreserveFailure;
        }
        self.snapshot.cursor = None;
        CompatibilityEffect::RetryCompatible
    }
}
pub fn requires_hotspot_interlock(
    supported: bool,
    hotspot: bool,
    busy: bool,
    reply_millis: i64,
) -> bool {
    supported && hotspot && busy && reply_millis >= 1000
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn shared_radio_plans_stay_aligned_deduplicate_and_respect_band_only_requests() {
        assert_eq!(
            plan(5200, 2, 5745, true, 0, true, true)
                .iter()
                .map(|(_, f)| *f)
                .collect::<Vec<_>>(),
            [5200, 2437, 2412, 2462, 5180, 5745, 0]
        );
        assert_eq!(
            plan(2412, -1, 0, false, -2, true, true),
            [(1, 2412), (7, 0), (3, 2437), (3, 2462)]
        );
        assert_eq!(plan(0, -1, 0, false, 36, true, false), [(5, 5180)]);
        assert_eq!(
            plan(0, -1, 0, false, 0, false, false),
            [(3, 2437), (3, 2412), (3, 2462), (4, 0)]
        );
    }
    #[test]
    fn busy_budget_is_per_channel_and_uncertain_or_terminal_failures_do_not_advance() {
        let mut owner = vec![0, 0, 0, 2, 5180, 3, 2437, 4, 0];
        assert_eq!(rejected(&mut owner, true, false), 2);
        assert_eq!(current(&owner), Some((2, 5180)));
        assert_eq!(rejected(&mut owner, true, false), 2);
        assert_eq!(current(&owner), Some((3, 2437)));
        assert_eq!(rejected(&mut owner, true, true), 0);
        assert_eq!(current(&owner), Some((3, 2437)));
        assert_eq!(rejected(&mut owner, true, false), 2);
        assert_eq!(current(&owner), Some((3, 2437)));
        assert_eq!(rejected(&mut owner, true, false), 2);
        assert_eq!(current(&owner), Some((4, 0)));
        assert_eq!(compatibility(&mut owner), 0);
        owner[0] = 0;
        assert_eq!(compatibility(&mut owner), 2);
        assert_eq!(current(&owner), Some((4, 0)));
        owner[2] = 1;
        assert_eq!(compatibility(&mut owner), 1);
    }
}
