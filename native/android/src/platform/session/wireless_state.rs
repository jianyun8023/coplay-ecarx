use carplay_core::session::wireless_state::{
    Decision, DecisionResult, Event, Handoff, HandoffTimeout, Lifecycle, RunSnapshot, RunState,
};
use jni_sys::{jclass, jint, jlong, JNIEnv};

trait RunToken: Sized {
    fn decode(token: i64) -> Option<Self>;
    fn encode(&self, accepted: bool) -> i64;
}
impl RunToken for RunState {
    fn decode(token: i64) -> Option<Self> {
        if token < 0 || token & !0xfff != 0 {
            return None;
        }
        Some(Self::from_snapshot(RunSnapshot {
            lifecycle: match token & 3 {
                0 => Lifecycle::Running,
                1 => Lifecycle::Retired,
                2 => Lifecycle::Closing,
                _ => Lifecycle::Closed,
            },
            handoff: match (token >> 2) & 3 {
                0 => Handoff::Bootstrap,
                1 => Handoff::Pending,
                2 => Handoff::BluetoothFallback,
                _ => Handoff::TunnelActive,
            },
            tunnel_ready: token & 0x10 != 0,
            failed_once: token & 0x20 != 0,
            bootstrap_dispatched: token & 0x40 != 0,
            tunnel_start: token & 0x80 != 0,
            stable_frame: token & 0x200 != 0,
            reachable: token & 0x400 != 0,
            first_tcp_sample: token & 0x800 != 0,
        }))
    }
    fn encode(&self, accepted: bool) -> i64 {
        let snapshot = self.snapshot();
        snapshot.lifecycle as i64
            | ((snapshot.handoff as i64) << 2)
            | ((snapshot.tunnel_ready as i64) << 4)
            | ((snapshot.failed_once as i64) << 5)
            | ((accepted as i64) << 8)
            | ((snapshot.bootstrap_dispatched as i64) * 0x40)
            | ((snapshot.tunnel_start as i64) * 0x80)
            | ((snapshot.stable_frame as i64) * 0x200)
            | ((snapshot.reachable as i64) * 0x400)
            | ((snapshot.first_tcp_sample as i64) * 0x800)
    }
}

pub(super) fn decision(token: i64, operation: i32, facts: i32) -> i32 {
    let Some(state) = RunState::decode(token) else {
        return -1;
    };
    let decision = match operation {
        0 => Decision::HandoffTimerDue,
        1 => Decision::HandoffTimeout {
            has_session: facts & 1 != 0,
            rendered: facts & 2 != 0,
        },
        2 => Decision::CanExpireBootstrap {
            same_attempt: facts & 1 != 0,
            has_tunnel: facts & 2 != 0,
            has_session: facts & 4 != 0,
        },
        3 => Decision::KeepBluetoothControl {
            has_session: facts & 1 != 0,
            rendered: facts & 2 != 0,
        },
        4 => Decision::CanDispatchStartSession {
            same_attempt: facts & 1 != 0,
        },
        5 => Decision::HandoffStarted {
            has_tunnel: facts & 1 != 0,
            has_session: facts & 2 != 0,
        },
        _ => return -1,
    };
    match state.decide(decision) {
        DecisionResult::Allowed(allowed) => allowed as i32,
        DecisionResult::HandoffTimeout(timeout) => match timeout {
            HandoffTimeout::None => 0,
            HandoffTimeout::KeepBluetooth => 1,
            HandoffTimeout::Fail => 2,
        },
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_wirelessRunCreate(
    _env: *mut JNIEnv,
    _class: jclass,
) -> jlong {
    RunState::default().encode(false)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_wirelessRunQuery(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    field: jint,
) -> jint {
    let Some(state) = RunState::decode(token) else {
        return -1;
    };
    let state = state.snapshot();
    match field {
        0 => state.lifecycle as i32,
        1 => state.handoff as i32,
        2 => state.tunnel_ready as i32,
        3 => state.failed_once as i32,
        4 => (state.lifecycle == Lifecycle::Running) as i32,
        5 => (state.handoff != Handoff::Bootstrap) as i32,
        6 => matches!(
            state.handoff,
            Handoff::BluetoothFallback | Handoff::TunnelActive
        ) as i32,
        7 => (token & 0x100 != 0) as i32,
        8 => state.bootstrap_dispatched as i32,
        9 => state.tunnel_start as i32,
        10 => state.stable_frame as i32,
        11 => state.reachable as i32,
        12 => state.first_tcp_sample as i32,
        _ => -1,
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_wirelessRunTransition(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    event: jint,
) -> jlong {
    let Some(mut state) = RunState::decode(token) else {
        return -1;
    };
    let event = match event {
        1 => Event::Request,
        2 => Event::TunnelReady,
        3 => Event::Promote,
        4 => Event::Fallback,
        5 => Event::Fail,
        6 => Event::Retire,
        7 => Event::BeginClose,
        8 => Event::FinishClose,
        9 => Event::BootstrapDispatched,
        10 => Event::TunnelStart,
        11 => Event::StableFrame,
        12 => Event::Reachable,
        13 => Event::FirstTcpSample,
        _ => return -1,
    };
    let accepted = state.transition(event);
    state.encode(accepted)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_primitive_jni_contract_rejects_invalid_tokens_and_preserves_every_snapshot() {
        unsafe {
            let env = std::ptr::null_mut();
            let class = std::ptr::null_mut();
            assert_eq!(
                Java_run_jianyun_coplay_airplay_NativeMedia_wirelessRunCreate(env, class),
                0
            );
            for bits in 0..64 {
                for accepted in [0, 0x100] {
                    let token = bits | accepted;
                    assert_eq!(
                        RunState::decode(token).unwrap().encode(accepted != 0),
                        token
                    );
                    for field in 0..8 {
                        assert!(
                            Java_run_jianyun_coplay_airplay_NativeMedia_wirelessRunQuery(
                                env, class, token, field
                            ) >= 0
                        );
                    }
                    for event in 1..9 {
                        assert!(
                            Java_run_jianyun_coplay_airplay_NativeMedia_wirelessRunTransition(
                                env, class, token, event
                            ) >= 0
                        );
                    }
                }
            }
            for token in [-1, 0x1000, 0x2000, i64::MAX] {
                assert_eq!(
                    Java_run_jianyun_coplay_airplay_NativeMedia_wirelessRunQuery(
                        env, class, token, 0
                    ),
                    -1
                );
                assert_eq!(
                    Java_run_jianyun_coplay_airplay_NativeMedia_wirelessRunTransition(
                        env, class, token, 1
                    ),
                    -1
                );
            }
            assert_eq!(
                Java_run_jianyun_coplay_airplay_NativeMedia_wirelessRunQuery(env, class, 0, 13),
                -1
            );
            assert_eq!(
                Java_run_jianyun_coplay_airplay_NativeMedia_wirelessRunTransition(env, class, 0, 0),
                -1
            );
        }
    }
}
