//! NativeWiredStack's integer ABI. Decode facts once here, call the named core API, then encode
//! results for the existing Kotlin contract. No resource ownership or session policy lives here.

use carplay_core::session::wired_stack::{
    self, CarKitErrorAction, CarKitRejection, CatchAction, ControlOutcome, ControlTerminal,
    FinallyAction, GateFacts, TeardownFacts, WiredAction,
};
use jni_sys::{jboolean, jclass, jint, jlong, JNIEnv};

#[no_mangle]
pub extern "system" fn Java_run_jianyun_coplay_orchestration_NativeWiredStack_carkitErrorAction(
    _: *mut JNIEnv,
    _: jclass,
    has_saved: jboolean,
    rejection: jint,
) -> jint {
    let rejection = match rejection {
        1 => CarKitRejection::InvalidPairRecord,
        2 => CarKitRejection::InvalidHostId,
        _ => CarKitRejection::Other,
    };
    match wired_stack::carkit_error_action(has_saved != 0, rejection) {
        CarKitErrorAction::RetryPairing => 1,
        CarKitErrorAction::Rethrow => 0,
    }
}

#[no_mangle]
pub extern "system" fn Java_run_jianyun_coplay_orchestration_NativeWiredStack_terminalOutcome(
    _: *mut JNIEnv,
    _: jclass,
    terminal: jint,
) -> jint {
    let terminal = match terminal {
        0 => ControlTerminal::ChannelClosed,
        1 => ControlTerminal::TimedOut,
        _ => ControlTerminal::Other,
    };
    match wired_stack::terminal_outcome(terminal) {
        ControlOutcome::ChannelFailed => 1,
        ControlOutcome::EndedNormally => 0,
    }
}

#[no_mangle]
pub extern "system" fn Java_run_jianyun_coplay_orchestration_NativeWiredStack_advance(
    _: *mut JNIEnv,
    _: jclass,
    action: jint,
    approved: jint,
) -> jint {
    let action = match action {
        0 => WiredAction::Begin,
        1 => WiredAction::OpenMux,
        2 => WiredAction::AdoptMux,
        3 => WiredAction::LoadPair,
        4 => WiredAction::OpenCarKit,
        5 => WiredAction::OpenCsm,
        6 => WiredAction::AttachVpn,
        7 => WiredAction::BuildEndpoint,
        8 => WiredAction::RunControl,
        9 => WiredAction::Done,
        10 => WiredAction::AbortCloseMux,
        11 => WiredAction::AbortCloseCsm,
        12 => WiredAction::AbortDetachVpn,
        // Preserve the existing inert/stop result for unknown action codes.
        _ => WiredAction::Done,
    };
    let facts = GateFacts {
        approved: approved != 0,
    };
    match wired_stack::advance(action, facts) {
        WiredAction::Begin => 0,
        WiredAction::OpenMux => 1,
        WiredAction::AdoptMux => 2,
        WiredAction::LoadPair => 3,
        WiredAction::OpenCarKit => 4,
        WiredAction::OpenCsm => 5,
        WiredAction::AttachVpn => 6,
        WiredAction::BuildEndpoint => 7,
        WiredAction::RunControl => 8,
        WiredAction::Done => 9,
        WiredAction::AbortCloseMux => 10,
        WiredAction::AbortCloseCsm => 11,
        WiredAction::AbortDetachVpn => 12,
    }
}

#[no_mangle]
pub extern "system" fn Java_run_jianyun_coplay_orchestration_NativeWiredStack_teardownPlan(
    _: *mut JNIEnv,
    _: jclass,
    phase: jint,
    facts: jint,
) -> jlong {
    let facts = TeardownFacts {
        stale: facts & 1 != 0,
        ncm_owned_locally: facts & 2 != 0,
        usb_owned_locally: facts & 4 != 0,
    };
    let actions: Vec<jlong> = match phase {
        0 => wired_stack::catch_plan(facts)
            .into_iter()
            .map(|action| match action {
                CatchAction::CloseCsm => 0,
                CatchAction::CloseMux => 1,
                CatchAction::CloseNcm => 2,
                CatchAction::DetachVpn => 3,
            })
            .collect(),
        1 => wired_stack::finally_plan(facts)
            .into_iter()
            .map(|action| match action {
                FinallyAction::TerminateWatchdog => 4,
                FinallyAction::CloseOwnedIfStale => 5,
                FinallyAction::CloseUsbSession => 6,
                FinallyAction::CloseNcm => 7,
            })
            .collect(),
        // Unknown phases have always produced an empty plan.
        _ => return 0,
    };
    // Kotlin expects ordered nibbles (action + 1, zero = end). Core plans have at most four actions.
    actions
        .into_iter()
        .enumerate()
        .fold(0, |packed, (i, action)| packed | ((action + 1) << (4 * i)))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::ptr::null_mut;

    #[test]
    fn bring_up_integer_contract_preserves_every_stage_and_nonzero_approval() {
        for (action, accepted, rejected) in [
            (0, 1, 9),
            (1, 2, 2),
            (2, 3, 10),
            (3, 4, 4),
            (4, 5, 5),
            (5, 6, 11),
            (6, 7, 12),
            (7, 8, 8),
            (8, 9, 9),
            (9, 9, 9),
            (10, 9, 9),
            (11, 9, 9),
            (12, 9, 9),
            (-1, 9, 9),
            (999, 9, 9),
            (i32::MIN, 9, 9),
            (i32::MAX, 9, 9),
        ] {
            for approved in [0, 1, -1, 2, i32::MIN, i32::MAX] {
                assert_eq!(
                    Java_run_jianyun_coplay_orchestration_NativeWiredStack_advance(
                        null_mut(),
                        null_mut(),
                        action,
                        approved,
                    ),
                    if approved == 0 { rejected } else { accepted },
                    "action={action}, approved={approved}",
                );
            }
        }
    }

    #[test]
    fn retry_and_terminal_integer_contracts_preserve_unknown_values() {
        for saved in [0, 1, 2, u8::MAX] {
            for (rejection, retry_if_saved) in [
                (0, 0),
                (1, 1),
                (2, 1),
                (-1, 0),
                (99, 0),
                (i32::MIN, 0),
                (i32::MAX, 0),
            ] {
                assert_eq!(
                    Java_run_jianyun_coplay_orchestration_NativeWiredStack_carkitErrorAction(
                        null_mut(),
                        null_mut(),
                        saved,
                        rejection,
                    ),
                    if saved == 0 { 0 } else { retry_if_saved },
                );
            }
        }
        for (terminal, expected) in [
            (0, 1),
            (1, 0),
            (-1, 0),
            (99, 0),
            (i32::MIN, 0),
            (i32::MAX, 0),
        ] {
            assert_eq!(
                Java_run_jianyun_coplay_orchestration_NativeWiredStack_terminalOutcome(
                    null_mut(),
                    null_mut(),
                    terminal,
                ),
                expected,
            );
        }
    }

    #[test]
    fn packed_plans_preserve_all_fact_combinations_and_unknown_phases() {
        // Golden nibble layouts from the existing Kotlin contract, in execution order (low first).
        for (facts, catch, finally) in [
            (0, 0x421, 0x5),
            (1, 0x421, 0x65),
            (2, 0x321, 0x85),
            (3, 0x321, 0x865),
            (4, 0x421, 0x75),
            (5, 0x421, 0x765),
            (6, 0x321, 0x875),
            (7, 0x321, 0x8765),
        ] {
            // Bits outside the three established facts remain ignored, including the sign bit.
            for extra in [0, 8, i32::MIN, !7] {
                for (phase, expected) in [(0, catch), (1, finally), (-1, 0), (2, 0), (i32::MAX, 0)]
                {
                    assert_eq!(
                        Java_run_jianyun_coplay_orchestration_NativeWiredStack_teardownPlan(
                            null_mut(),
                            null_mut(),
                            phase,
                            facts | extra,
                        ),
                        expected,
                        "phase={phase}, facts={facts}, extra={extra}",
                    );
                }
            }
        }
    }
}
