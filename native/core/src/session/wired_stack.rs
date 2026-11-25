//! Wired bring-up control policy.
//!
//! The platform performs USBMUX, Lockdown pairing, CarKit, iAP2 CSM and NCM/VPN I/O. This owner
//! decides retry outcomes, startup order and release plans using platform-independent values.

/// Platform classification of a CarKit-service open failure.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum CarKitRejection {
    InvalidPairRecord,
    InvalidHostId,
    Other,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum CarKitErrorAction {
    /// Clear the saved record and pair again; a fresh pairing cannot take this branch.
    RetryPairing,
    Rethrow,
}

/// Only an invalid saved record is retried, so a rejected saved record never loops.
pub fn carkit_error_action(has_saved: bool, rejection: CarKitRejection) -> CarKitErrorAction {
    let rejected = matches!(
        rejection,
        CarKitRejection::InvalidPairRecord | CarKitRejection::InvalidHostId
    );
    if has_saved && rejected {
        CarKitErrorAction::RetryPairing
    } else {
        CarKitErrorAction::Rethrow
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ControlTerminal {
    ChannelClosed,
    TimedOut,
    Other,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ControlOutcome {
    ChannelFailed,
    EndedNormally,
}

/// A closed channel is a failure; a timeout is a normal end, not an NCM/AirPlay verdict.
pub fn terminal_outcome(terminal: ControlTerminal) -> ControlOutcome {
    match terminal {
        ControlTerminal::ChannelClosed => ControlOutcome::ChannelFailed,
        ControlTerminal::TimedOut | ControlTerminal::Other => ControlOutcome::EndedNormally,
    }
}

/// Startup stages and their cleanup/terminal actions. The platform executes one I/O block per
/// action and reports its gate facts; action identity does not encode execution order.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum WiredAction {
    Begin,
    OpenMux,
    AdoptMux,
    LoadPair,
    OpenCarKit,
    OpenCsm,
    AttachVpn,
    BuildEndpoint,
    RunControl,
    Done,
    AbortCloseMux,
    AbortCloseCsm,
    AbortDetachVpn,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct GateFacts {
    /// Result of the current begin/adoption/current-run gate, already evaluated by the platform.
    /// Stages without a gate ignore this fact.
    pub approved: bool,
}

/// The wired bring-up order and its three cleanup abort branches live here.
pub fn advance(action: WiredAction, facts: GateFacts) -> WiredAction {
    use WiredAction::*;
    match action {
        Begin => {
            if facts.approved {
                OpenMux
            } else {
                Done
            }
        }
        OpenMux => AdoptMux,
        AdoptMux => {
            if facts.approved {
                LoadPair
            } else {
                AbortCloseMux
            }
        }
        LoadPair => OpenCarKit,
        OpenCarKit => OpenCsm,
        OpenCsm => {
            if facts.approved {
                AttachVpn
            } else {
                AbortCloseCsm
            }
        }
        AttachVpn => {
            if facts.approved {
                BuildEndpoint
            } else {
                AbortDetachVpn
            }
        }
        BuildEndpoint => RunControl,
        RunControl | Done | AbortCloseMux | AbortCloseCsm | AbortDetachVpn => Done,
    }
}

/// Resource ownership/current-run facts; resource objects remain with the platform.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct TeardownFacts {
    pub stale: bool,
    pub ncm_owned_locally: bool,
    pub usb_owned_locally: bool,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum CatchAction {
    CloseCsm,
    CloseMux,
    CloseNcm,
    DetachVpn,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum FinallyAction {
    TerminateWatchdog,
    CloseOwnedIfStale,
    CloseUsbSession,
    CloseNcm,
}

/// Stop control and USBMUX before releasing NCM or detaching VPN.
pub fn catch_plan(facts: TeardownFacts) -> [CatchAction; 3] {
    [
        CatchAction::CloseCsm,
        CatchAction::CloseMux,
        if facts.ncm_owned_locally {
            CatchAction::CloseNcm
        } else {
            CatchAction::DetachVpn
        },
    ]
}

/// Terminate this run's watchdog before releasing its remaining resources in ownership order.
pub fn finally_plan(facts: TeardownFacts) -> Vec<FinallyAction> {
    let mut plan = vec![FinallyAction::TerminateWatchdog];
    if facts.stale {
        plan.push(FinallyAction::CloseOwnedIfStale);
    }
    if facts.usb_owned_locally {
        plan.push(FinallyAction::CloseUsbSession);
    }
    if facts.ncm_owned_locally {
        plan.push(FinallyAction::CloseNcm);
    }
    plan
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_a_saved_record_rejected_as_invalid_pair_or_host_id_retries() {
        for (saved, rejection, expected) in [
            (
                true,
                CarKitRejection::InvalidPairRecord,
                CarKitErrorAction::RetryPairing,
            ),
            (
                true,
                CarKitRejection::InvalidHostId,
                CarKitErrorAction::RetryPairing,
            ),
            (true, CarKitRejection::Other, CarKitErrorAction::Rethrow),
            (
                false,
                CarKitRejection::InvalidPairRecord,
                CarKitErrorAction::Rethrow,
            ),
            (
                false,
                CarKitRejection::InvalidHostId,
                CarKitErrorAction::Rethrow,
            ),
            (false, CarKitRejection::Other, CarKitErrorAction::Rethrow),
        ] {
            assert_eq!(carkit_error_action(saved, rejection), expected);
        }
    }

    #[test]
    fn a_closed_channel_is_a_failure_but_a_timeout_is_a_normal_end() {
        assert_eq!(
            terminal_outcome(ControlTerminal::ChannelClosed),
            ControlOutcome::ChannelFailed
        );
        assert_eq!(
            terminal_outcome(ControlTerminal::TimedOut),
            ControlOutcome::EndedNormally
        );
        assert_eq!(
            terminal_outcome(ControlTerminal::Other),
            ControlOutcome::EndedNormally
        );
    }

    #[test]
    fn bring_up_order_and_abort_branches_are_the_cores_decision() {
        use WiredAction::*;
        // Each row is (completed stage, approved next action, rejected next action).
        for (action, approved, rejected) in [
            (Begin, OpenMux, Done),
            (OpenMux, AdoptMux, AdoptMux),
            (AdoptMux, LoadPair, AbortCloseMux),
            (LoadPair, OpenCarKit, OpenCarKit),
            (OpenCarKit, OpenCsm, OpenCsm),
            (OpenCsm, AttachVpn, AbortCloseCsm),
            (AttachVpn, BuildEndpoint, AbortDetachVpn),
            (BuildEndpoint, RunControl, RunControl),
            (RunControl, Done, Done),
            (Done, Done, Done),
            (AbortCloseMux, Done, Done),
            (AbortCloseCsm, Done, Done),
            (AbortDetachVpn, Done, Done),
        ] {
            assert_eq!(advance(action, GateFacts { approved: true }), approved);
            assert_eq!(advance(action, GateFacts { approved: false }), rejected);
        }
    }

    #[test]
    fn teardown_plan_orders_release_and_reflects_ownership_facts() {
        for stale in [false, true] {
            for ncm_owned_locally in [false, true] {
                for usb_owned_locally in [false, true] {
                    let facts = TeardownFacts {
                        stale,
                        ncm_owned_locally,
                        usb_owned_locally,
                    };
                    assert_eq!(
                        catch_plan(facts),
                        [
                            CatchAction::CloseCsm,
                            CatchAction::CloseMux,
                            if ncm_owned_locally {
                                CatchAction::CloseNcm
                            } else {
                                CatchAction::DetachVpn
                            },
                        ]
                    );
                    let expected = match (stale, usb_owned_locally, ncm_owned_locally) {
                        (false, false, false) => vec![FinallyAction::TerminateWatchdog],
                        (true, false, false) => vec![
                            FinallyAction::TerminateWatchdog,
                            FinallyAction::CloseOwnedIfStale,
                        ],
                        (false, true, false) => vec![
                            FinallyAction::TerminateWatchdog,
                            FinallyAction::CloseUsbSession,
                        ],
                        (false, false, true) => {
                            vec![FinallyAction::TerminateWatchdog, FinallyAction::CloseNcm]
                        }
                        (true, true, false) => vec![
                            FinallyAction::TerminateWatchdog,
                            FinallyAction::CloseOwnedIfStale,
                            FinallyAction::CloseUsbSession,
                        ],
                        (true, false, true) => vec![
                            FinallyAction::TerminateWatchdog,
                            FinallyAction::CloseOwnedIfStale,
                            FinallyAction::CloseNcm,
                        ],
                        (false, true, true) => vec![
                            FinallyAction::TerminateWatchdog,
                            FinallyAction::CloseUsbSession,
                            FinallyAction::CloseNcm,
                        ],
                        (true, true, true) => vec![
                            FinallyAction::TerminateWatchdog,
                            FinallyAction::CloseOwnedIfStale,
                            FinallyAction::CloseUsbSession,
                            FinallyAction::CloseNcm,
                        ],
                    };
                    assert_eq!(finally_plan(facts), expected);
                }
            }
        }
    }
}
