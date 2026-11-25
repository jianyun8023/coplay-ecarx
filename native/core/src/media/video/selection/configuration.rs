//! One stream's decoder degradation policy; the platform persists snapshots and executes attempts.

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct RoundCapabilities {
    pub fallback_available: bool,
    pub fallback_software: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct ConfigurationSnapshot {
    pub requested_rate: i32,
    pub active_rate: i32,
    pub vendor_active: bool,
    pub vendor_refused: bool,
    pub hardware_failed: bool,
    pub probe_interval_ms: i64,
    pub attempt_index: i64,
    pub round_rate: i32,
    pub sdk: i32,
    pub candidate_rate: i32,
    pub succeeded: bool,
    pub rendered: bool,
    pub capabilities: RoundCapabilities,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DecoderChoice {
    Primary,
    Fallback,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Attempt {
    pub decoder: DecoderChoice,
    pub tuned: bool,
    pub operating_rate: i32,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RoundResult {
    Failed,
    Configured,
    OperatingRateRemoved,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ConfigurationEvent {
    BeginPass,
    ActiveRate(i32),
    RuntimeVendorRejected,
    DisableOperatingRate,
    HardwareFailed(bool),
    VendorAccepted(bool),
    ProbeFailed,
    FailureBeforeFirstFrame { codec_failed: bool },
    Released,
    Rendered,
    ResetRendered,
    VendorRejected { attempted: bool },
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ConfigurationEffect {
    None,
    VendorRejected,
    DisabledOperatingRate { previous: i32 },
    RetryWithoutOperatingRate,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct NameCapabilities {
    pub vendor_parameters: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct FormatOptions {
    pub low_latency: bool,
    pub vendor_parameters: bool,
}

fn attempts(rate: i32, software: bool) -> Vec<Attempt> {
    let mut out = Vec::new();
    if rate > 0 {
        out.push(Attempt {
            decoder: DecoderChoice::Primary,
            tuned: true,
            operating_rate: rate,
        });
    }
    out.extend([
        Attempt {
            decoder: DecoderChoice::Primary,
            tuned: true,
            operating_rate: 0,
        },
        Attempt {
            decoder: DecoderChoice::Primary,
            tuned: false,
            operating_rate: 0,
        },
    ]);
    if software {
        out.push(Attempt {
            decoder: DecoderChoice::Fallback,
            tuned: false,
            operating_rate: 0,
        });
    }
    out
}
pub fn round_next(v: &mut ConfigurationSnapshot) -> Option<Attempt> {
    if v.succeeded {
        return None;
    }
    let list = attempts(v.round_rate as i32, v.capabilities.fallback_available);
    while (v.attempt_index as usize) < list.len() {
        let index = v.attempt_index as usize;
        v.attempt_index += 1;
        let candidate = list[index];
        let name = candidate.decoder;
        let software = name == DecoderChoice::Fallback && v.capabilities.fallback_software;
        if (name == DecoderChoice::Primary && v.hardware_failed)
            || (v.sdk < 29 && !v.hardware_failed && software)
        {
            continue;
        }
        v.candidate_rate = candidate.operating_rate;
        return Some(candidate);
    }
    None
}
pub fn round_result(v: &mut ConfigurationSnapshot, success: bool) -> RoundResult {
    if !success {
        return RoundResult::Failed;
    }
    v.succeeded = true;
    if v.round_rate > 0 && v.candidate_rate == 0 {
        RoundResult::OperatingRateRemoved
    } else {
        RoundResult::Configured
    }
}
pub fn name_capabilities(name: &[u16]) -> NameCapabilities {
    let starts = |prefix: &[u8]| {
        name.iter()
            .take(prefix.len())
            .copied()
            .eq(prefix.iter().copied().map(u16::from))
    };
    NameCapabilities {
        vendor_parameters: starts(b"c2.qti.") || starts(b"omx.qcom."),
    }
}
pub fn configure_event(
    v: &mut ConfigurationSnapshot,
    event: ConfigurationEvent,
) -> ConfigurationEffect {
    match event {
        ConfigurationEvent::BeginPass => v.hardware_failed = false,
        ConfigurationEvent::ActiveRate(rate) => v.active_rate = rate,
        ConfigurationEvent::RuntimeVendorRejected => {
            if v.vendor_active && !v.vendor_refused {
                v.vendor_refused = true;
                return ConfigurationEffect::VendorRejected;
            }
        }
        ConfigurationEvent::DisableOperatingRate => {
            let previous = v.requested_rate;
            v.requested_rate = 0;
            return ConfigurationEffect::DisabledOperatingRate { previous };
        }
        ConfigurationEvent::HardwareFailed(failed) => v.hardware_failed = failed,
        ConfigurationEvent::VendorAccepted(accepted) => v.vendor_active = accepted,
        ConfigurationEvent::ProbeFailed => {
            v.probe_interval_ms = super::probe(0, v.probe_interval_ms, true).interval_ms
        }
        ConfigurationEvent::FailureBeforeFirstFrame { codec_failed } => {
            if v.active_rate > 0 && codec_failed && !v.rendered {
                return ConfigurationEffect::RetryWithoutOperatingRate;
            }
        }
        ConfigurationEvent::Released => {
            v.active_rate = 0;
            v.vendor_active = false;
        }
        ConfigurationEvent::Rendered => v.rendered = true,
        ConfigurationEvent::ResetRendered => v.rendered = false,
        ConfigurationEvent::VendorRejected { attempted } => {
            if attempted {
                v.vendor_refused = true;
                return ConfigurationEffect::VendorRejected;
            }
        }
    }
    ConfigurationEffect::None
}

pub fn operating_rate(stream_type: i32, labelled: bool, frame_rate: i32) -> i32 {
    if stream_type == 110 && !labelled && frame_rate > 0 {
        frame_rate
    } else {
        0
    }
}

pub fn worker_wait(drains: bool, last: i64, now: i64) -> i64 {
    if drains && last != 0 && now.wrapping_sub(last) < 500_000_000 {
        5
    } else {
        50
    }
}

pub fn prefers_software(sdk: i32, hevc: bool, requested: bool) -> bool {
    sdk >= 29 && hevc && requested
}

pub fn default_decoder(
    decoders: &[super::DecoderCapabilities],
    software: bool,
    hardware_failed: bool,
) -> i32 {
    if software {
        if let Some(index) = decoders.iter().position(|decoder| decoder.software) {
            return index as i32;
        }
    }
    if hardware_failed {
        -1
    } else {
        super::select_decoder(decoders, false)
    }
}

pub enum SoftwareOutcome {
    Keep,
    ResetProbeInterval,
    ProbeHardware,
}

pub fn software_outcome(
    v: &mut ConfigurationSnapshot,
    hardware: bool,
    software: bool,
    preferred: bool,
    same_hardware: bool,
) -> SoftwareOutcome {
    if !hardware || !software || preferred {
        if hardware && same_hardware {
            v.probe_interval_ms = 2_000;
            SoftwareOutcome::ResetProbeInterval
        } else {
            SoftwareOutcome::Keep
        }
    } else {
        SoftwareOutcome::ProbeHardware
    }
}

pub fn configuration_create(rate: i32, vendor_refused: bool) -> ConfigurationSnapshot {
    ConfigurationSnapshot {
        requested_rate: rate,
        vendor_refused,
        probe_interval_ms: 2_000,
        ..ConfigurationSnapshot::default()
    }
}

pub fn configuration_begin(
    v: &mut ConfigurationSnapshot,
    rate: i32,
    capabilities: RoundCapabilities,
    sdk: i32,
) {
    v.hardware_failed = false;
    v.attempt_index = 0;
    v.round_rate = rate;
    v.capabilities = capabilities;
    v.sdk = sdk;
    v.candidate_rate = 0;
    v.succeeded = false;
}

pub fn format_options(
    v: &ConfigurationSnapshot,
    tuned: bool,
    vendor_requested: bool,
    sdk: i32,
    advertised_low_latency: bool,
    name: NameCapabilities,
) -> FormatOptions {
    FormatOptions {
        low_latency: tuned && sdk >= 30 && advertised_low_latency,
        vendor_parameters: tuned && vendor_requested && !v.vendor_refused && name.vendor_parameters,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn attempts_keep_rate_first_and_software_last() {
        let list = attempts(30, true);
        assert_eq!(list.len(), 4);
        assert_eq!(
            list[0],
            Attempt {
                decoder: DecoderChoice::Primary,
                tuned: true,
                operating_rate: 30
            }
        );
        assert_eq!(
            list[1],
            Attempt {
                decoder: DecoderChoice::Primary,
                tuned: true,
                operating_rate: 0
            }
        );
        assert_eq!(
            list[2],
            Attempt {
                decoder: DecoderChoice::Primary,
                tuned: false,
                operating_rate: 0
            }
        );
        assert_eq!(
            list[3],
            Attempt {
                decoder: DecoderChoice::Fallback,
                tuned: false,
                operating_rate: 0
            }
        );
        assert_eq!(attempts(-1, false).len(), 2);
    }
}
