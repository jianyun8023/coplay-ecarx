use carplay_core::session::wireless_recovery::{
    classify_failure, Attempt, AttemptEvent, AttemptFailure, AttemptSnapshot, Budget, BudgetEvent,
    BudgetSnapshot, FailureClass, FailureFacts, RetryAction, Stage,
};
use jni_sys::{jclass, jint, jlong, JNIEnv};

trait RecoveryToken: Sized {
    fn decode(token: i64) -> Option<Self>;
    fn encode(self) -> i64;
}
impl RecoveryToken for Budget {
    fn decode(token: i64) -> Option<Self> {
        if token < 0 || token & !0x3ff737 != 0 || ((token >> 8) & 7) > 4 || token >> 12 > 800 {
            return None;
        }
        Some(Self::from_snapshot(BudgetSnapshot {
            connect_retried: token & 1 != 0,
            bootstrap_retried: token & 2 != 0,
            fallback_used: token & 4 != 0,
            attempt: ((token >> 8) & 7) as u8,
            action: match (token >> 4) & 3 {
                1 => RetryAction::RetryConnect,
                2 => RetryAction::Fallback,
                3 => RetryAction::RetryBootstrap,
                _ => RetryAction::None,
            },
            remaining_millis: (token >> 12) as u16,
        }))
    }
    fn encode(self) -> i64 {
        let snapshot = self.snapshot();
        snapshot.connect_retried as i64
            | ((snapshot.bootstrap_retried as i64) << 1)
            | ((snapshot.fallback_used as i64) << 2)
            | ((snapshot.action as i64) << 4)
            | ((snapshot.attempt as i64) << 8)
            | ((snapshot.remaining_millis as i64) << 12)
    }
}
impl RecoveryToken for Attempt {
    fn decode(token: i64) -> Option<Self> {
        if !(0..=31).contains(&token) {
            return None;
        }
        Some(Self::from_snapshot(AttemptSnapshot {
            valid: token & 1 != 0,
            stage: match (token >> 1) & 3 {
                1 => Stage::Csm,
                2 => Stage::Bootstrap,
                3 => Stage::Control,
                _ => Stage::Connect,
            },
            timed_out: token & 8 != 0,
            timeout_link: token & 16 != 0,
        }))
    }
    fn encode(self) -> i64 {
        let snapshot = self.snapshot();
        snapshot.valid as i64
            | ((snapshot.stage as i64) << 1)
            | ((snapshot.timed_out as i64) << 3)
            | ((snapshot.timeout_link as i64) << 4)
    }
}
fn failure_facts(bits: i32) -> FailureFacts {
    FailureFacts {
        top_error: bits & (1 << 0) != 0,
        top_bootstrap: bits & (1 << 1) != 0,
        top_cancel: bits & (1 << 2) != 0,
        top_io: bits & (1 << 3) != 0,
        security: bits & (1 << 4) != 0,
        mfi_rejected: bits & (1 << 5) != 0,
        radio_off: bits & (1 << 6) != 0,
        identification: bits & (1 << 7) != 0,
        mfi_terminal: bits & (1 << 8) != 0,
        no_paired: bits & (1 << 9) != 0,
        any_error: bits & (1 << 10) != 0,
        argument: bits & (1 << 11) != 0,
        state: bits & (1 << 12) != 0,
        interrupted: bits & (1 << 13) != 0,
        interrupted_io: bits & (1 << 14) != 0,
        cancel: bits & (1 << 15) != 0,
        startup: bits & (1 << 16) != 0,
        connection: bits & (1 << 17) != 0,
        mfi_retry: bits & (1 << 18) != 0,
        mfi: bits & (1 << 19) != 0,
        chosen_unpaired: bits & (1 << 20) != 0,
        not_chosen: bits & (1 << 21) != 0,
        unavailable: bits & (1 << 22) != 0,
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeWirelessRecovery_budgetCreate(
    _env: *mut JNIEnv,
    _class: jclass,
) -> jlong {
    Budget::default().encode()
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeWirelessRecovery_budgetAdvance(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    stage: jint,
) -> jlong {
    let Some(mut budget) = Budget::decode(token) else {
        return -1;
    };
    let event = match stage {
        -2 => BudgetEvent::BackoffElapsed,
        -1 => BudgetEvent::BeginAttempt,
        0 => BudgetEvent::Failed(Stage::Connect),
        1 => BudgetEvent::Failed(Stage::Csm),
        2 => BudgetEvent::Failed(Stage::Bootstrap),
        3 => BudgetEvent::Failed(Stage::Control),
        _ => return -1,
    };
    if budget.apply(event) {
        budget.encode()
    } else {
        -1
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeWirelessRecovery_budgetQuery(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    field: jint,
) -> jint {
    Budget::decode(token)
        .map(|budget| match field {
            0 => budget.snapshot().attempt as i32,
            1 => budget.snapshot().action as i32,
            2 => budget.snapshot().fallback_used as i32,
            3 => budget.delay_millis(),
            4 => budget.poll_millis(),
            _ => -1,
        })
        .unwrap_or(-1)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeWirelessRecovery_attemptCreate(
    _env: *mut JNIEnv,
    _class: jclass,
) -> jlong {
    Attempt::new().encode()
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeWirelessRecovery_attemptUpdate(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    event: jint,
    phase: jint,
) -> jlong {
    let Some(mut attempt) = Attempt::decode(token) else {
        return -1;
    };
    let event = match event {
        0 => AttemptEvent::Invalidate,
        1 => AttemptEvent::TimedOut { link: phase == 0 },
        2 => AttemptEvent::Enter(Stage::Connect),
        3 => AttemptEvent::Enter(Stage::Csm),
        4 => AttemptEvent::Enter(Stage::Bootstrap),
        5 => AttemptEvent::Enter(Stage::Control),
        _ => return -1,
    };
    attempt.apply(event);
    attempt.encode()
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeWirelessRecovery_attemptQuery(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    field: jint,
) -> jint {
    Attempt::decode(token)
        .map(|attempt| match field {
            0 => attempt.snapshot().valid as i32,
            1 => attempt.snapshot().stage as i32,
            _ => -1,
        })
        .unwrap_or(-1)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeWirelessRecovery_classify(
    _env: *mut JNIEnv,
    _class: jclass,
    facts: jint,
) -> jint {
    match classify_failure(failure_facts(facts)) {
        FailureClass::Ordinary => 0,
        FailureClass::UserAction => 1,
        FailureClass::Retryable => 2,
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeWirelessRecovery_attemptFailure(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    facts: jint,
) -> jint {
    Attempt::decode(token)
        .map(
            |attempt| match attempt.failure_reason(failure_facts(facts)) {
                AttemptFailure::Original => 0,
                AttemptFailure::BootstrapTimeout => 1,
                AttemptFailure::Csm => 2,
                AttemptFailure::Bootstrap => 3,
                AttemptFailure::LinkTimeout => 4,
            },
        )
        .unwrap_or(-1)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn primitive_jni_tokens_reject_invalid_values_without_retaining_native_allocations() {
        unsafe {
            let env = std::ptr::null_mut();
            let class = std::ptr::null_mut();
            assert_eq!(
                Java_run_jianyun_coplay_orchestration_NativeWirelessRecovery_budgetCreate(
                    env, class
                ),
                0
            );
            assert_eq!(
                Java_run_jianyun_coplay_orchestration_NativeWirelessRecovery_attemptCreate(
                    env, class
                ),
                1
            );
            for token in 0..32 {
                assert_eq!(Attempt::decode(token).unwrap().encode(), token);
                for event in 0..6 {
                    assert!((0..32).contains(
                        &Java_run_jianyun_coplay_orchestration_NativeWirelessRecovery_attemptUpdate(
                            env, class, token, event, 0
                        )
                    ));
                }
            }
            for number in 0..5 {
                for flags in 0..8 {
                    for action in 0..4 {
                        let token = number << 8 | action << 4 | flags;
                        assert_eq!(Budget::decode(token).unwrap().encode(), token);
                        for field in 0..4 {
                            assert!(Java_run_jianyun_coplay_orchestration_NativeWirelessRecovery_budgetQuery(env, class, token, field) >= 0);
                        }
                    }
                }
            }
            for token in [-1, 32, i64::MAX] {
                assert_eq!(
                    Java_run_jianyun_coplay_orchestration_NativeWirelessRecovery_attemptUpdate(
                        env, class, token, 0, 0
                    ),
                    -1
                );
                assert_eq!(
                    Java_run_jianyun_coplay_orchestration_NativeWirelessRecovery_attemptFailure(
                        env, class, token, 0
                    ),
                    -1
                );
            }
            for token in [-1, 8, 64, 2048, i64::MAX] {
                assert_eq!(
                    Java_run_jianyun_coplay_orchestration_NativeWirelessRecovery_budgetAdvance(
                        env, class, token, 0
                    ),
                    -1
                );
            }
            assert_eq!(
                Java_run_jianyun_coplay_orchestration_NativeWirelessRecovery_budgetQuery(
                    env, class, 0, 5
                ),
                -1
            );
            assert_eq!(
                Java_run_jianyun_coplay_orchestration_NativeWirelessRecovery_attemptQuery(
                    env, class, 1, 2
                ),
                -1
            );
        }
    }
}
