//! Bluetooth profile-guard *decisions*.
//!
//! `CarBluetoothProfileGuard` is dominated by Android adapter/profile verbs, broadcasts, retry
//! threads and its persisted journal. Only the policy shell is pure: which yield to arm, the
//! adapter delay, whether a pause is ours, the restore phase, the recovery gate and the
//! boot-radio / adapter-ready predicates. That shell lives here — the same "decisions in Rust,
//! verbs in Kotlin" split used by `session::connection_recovery`. Android keeps every SDK call.

const ADAPTER_SECONDS_MIN: i32 = 1;
const ADAPTER_SECONDS_MAX: i32 = 10;
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum AdapterState {
    Off,
    TurningOn,
    On,
    Other,
}

/// Yield decision, encoded as the same integers the Kotlin facade switches on.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum YieldMode {
    /// Media-only yield, but CarPlay audio is routed through car Bluetooth, so nothing to do.
    SkipMediaUsesCarAudio = 0,
    /// Neither media-only nor adapter-off is enabled, so the head unit keeps its Bluetooth.
    SkipAdapterOff = 1,
    /// Media-only yield: drop the phone's A2DP_SINK policy only.
    ArmMediaOnly = 2,
    /// Adapter-off fallback: switch the head unit radio off after the configured delay.
    ArmAdapter = 3,
}

pub fn yield_mode(media_only: bool, adapter_enabled: bool, media_audio_allowed: bool) -> YieldMode {
    if media_only && !media_audio_allowed {
        return YieldMode::SkipMediaUsesCarAudio;
    }
    let adapter_mode = !media_only && adapter_enabled;
    if !adapter_mode && !media_only {
        return YieldMode::SkipAdapterOff;
    }
    if media_only {
        YieldMode::ArmMediaOnly
    } else {
        YieldMode::ArmAdapter
    }
}

pub fn clamp_adapter_seconds(raw: i32) -> i32 {
    raw.clamp(ADAPTER_SECONDS_MIN, ADAPTER_SECONDS_MAX)
}

/// Milliseconds before an adapter-off arm fires. Media-only applies immediately.
pub fn arm_delay_ms(mode: YieldMode, adapter_delay_seconds: i32) -> i64 {
    match mode {
        YieldMode::ArmAdapter => clamp_adapter_seconds(adapter_delay_seconds) as i64 * 1_000,
        _ => 0,
    }
}

/// True while the head unit's radio is off because this app turned it off for adapter mode.
pub fn paused_by_us(applied: bool, applied_mode_is_adapter: bool, adapter_off: bool) -> bool {
    applied && applied_mode_is_adapter && adapter_off
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum RestorePhase {
    Settled = 0,
    Interrupted = 1,
    Superseded = 2,
}

pub fn restore_phase(ownership_matches: bool, returned: bool) -> RestorePhase {
    if !ownership_matches {
        RestorePhase::Superseded
    } else if returned {
        RestorePhase::Settled
    } else {
        RestorePhase::Interrupted
    }
}

/// Observe an OEM-enabled radio from OFF only during the early boot window and not our own pause.
pub fn should_passively_observe_boot_radio(
    early_boot: bool,
    initial_state: AdapterState,
    owned_pause: bool,
) -> bool {
    early_boot && !owned_pause && initial_state == AdapterState::Off
}

/// Startup recovery gate: a journal exists, no live session owns it, and no attempt is in flight.
pub fn should_attempt_recovery(applied: bool, has_session: bool, recovery_pending: bool) -> bool {
    applied && !has_session && !recovery_pending
}

/// A radio that is not ON/TURNING_ON and not being passively observed must be rejected at once.
pub fn reject_adapter_ready(
    owned_pause: bool,
    initial_state: AdapterState,
    observe_boot_radio: bool,
) -> bool {
    !owned_pause
        && initial_state != AdapterState::On
        && initial_state != AdapterState::TurningOn
        && !observe_boot_radio
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn yield_mode_prefers_media_audio_skip_then_adapter_off_then_arm() {
        // Media-only but CarPlay uses car Bluetooth audio: skip even if adapter-off were also on.
        assert_eq!(
            yield_mode(true, true, false),
            YieldMode::SkipMediaUsesCarAudio
        );
        // Neither mode enabled (media-only off, adapter-off off): nothing to do.
        assert_eq!(yield_mode(false, false, true), YieldMode::SkipAdapterOff);
        // Media-only, CarPlay audio not on car BT: arm media-only.
        assert_eq!(yield_mode(true, false, true), YieldMode::ArmMediaOnly);
        // Adapter-off enabled and not media-only: arm adapter mode.
        assert_eq!(yield_mode(false, true, true), YieldMode::ArmAdapter);
        // adapterEnabled is ignored while media-only holds.
        assert_eq!(yield_mode(true, true, true), YieldMode::ArmMediaOnly);
    }

    #[test]
    fn arm_delay_is_zero_for_media_and_clamped_seconds_for_adapter() {
        for raw in [i32::MIN, 0, 1, 3, 10, 11, i32::MAX] {
            assert_eq!(arm_delay_ms(YieldMode::ArmMediaOnly, raw), 0);
            assert_eq!(arm_delay_ms(YieldMode::SkipAdapterOff, raw), 0);
            let clamped = raw.clamp(1, 10) as i64 * 1000;
            assert_eq!(arm_delay_ms(YieldMode::ArmAdapter, raw), clamped);
        }
        assert_eq!(arm_delay_ms(YieldMode::ArmAdapter, 3), 3000);
    }

    #[test]
    fn paused_by_us_requires_applied_adapter_mode_and_off_radio() {
        assert!(paused_by_us(true, true, true));
        assert!(!paused_by_us(false, true, true));
        assert!(!paused_by_us(true, false, true));
        assert!(!paused_by_us(true, true, false));
    }

    #[test]
    fn restore_phase_prefers_superseded_then_settled_then_interrupted() {
        assert_eq!(restore_phase(false, true), RestorePhase::Superseded);
        assert_eq!(restore_phase(false, false), RestorePhase::Superseded);
        assert_eq!(restore_phase(true, true), RestorePhase::Settled);
        assert_eq!(restore_phase(true, false), RestorePhase::Interrupted);
    }

    #[test]
    fn boot_radio_observation_needs_early_boot_off_radio_and_not_our_pause() {
        assert!(should_passively_observe_boot_radio(
            true,
            AdapterState::Off,
            false
        ));
        assert!(!should_passively_observe_boot_radio(
            false,
            AdapterState::Off,
            false
        ));
        assert!(!should_passively_observe_boot_radio(
            true,
            AdapterState::Off,
            true
        ));
        assert!(!should_passively_observe_boot_radio(
            true,
            AdapterState::On,
            false
        ));
        assert!(!should_passively_observe_boot_radio(
            true,
            AdapterState::TurningOn,
            false
        ));
    }

    #[test]
    fn recovery_gate_needs_journal_no_session_and_no_pending_attempt() {
        assert!(should_attempt_recovery(true, false, false));
        assert!(!should_attempt_recovery(false, false, false));
        assert!(!should_attempt_recovery(true, true, false));
        assert!(!should_attempt_recovery(true, false, true));
    }

    #[test]
    fn adapter_ready_rejects_only_when_not_ours_not_on_and_not_observed() {
        assert!(reject_adapter_ready(false, AdapterState::Off, false));
        assert!(!reject_adapter_ready(true, AdapterState::Off, false)); // owned pause may enable
        assert!(!reject_adapter_ready(false, AdapterState::On, false));
        assert!(!reject_adapter_ready(false, AdapterState::TurningOn, false));
        assert!(!reject_adapter_ready(false, AdapterState::Off, true)); // passively observed
        assert!(reject_adapter_ready(false, AdapterState::Other, false)); // TURNING_OFF
    }
}
