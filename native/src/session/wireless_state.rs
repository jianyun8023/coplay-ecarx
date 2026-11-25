//! One wireless run's lifecycle and transport handoff. The token is a value, not a pointer:
//! closed runs still accept their first late failure without retaining native heap state.

#[derive(Clone, Copy, Default, PartialEq, Debug)]
#[repr(u8)]
pub enum Lifecycle {
    #[default]
    Running,
    Retired,
    Closing,
    Closed,
}

#[derive(Clone, Copy, Default, PartialEq, Debug)]
#[repr(u8)]
pub enum Handoff {
    #[default]
    Bootstrap,
    Pending,
    BluetoothFallback,
    TunnelActive,
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct RunSnapshot {
    pub lifecycle: Lifecycle,
    pub handoff: Handoff,
    pub tunnel_ready: bool,
    pub failed_once: bool,
    pub bootstrap_dispatched: bool,
    pub tunnel_start: bool,
    pub stable_frame: bool,
    pub reachable: bool,
    pub first_tcp_sample: bool,
}

#[derive(Default)]
pub struct RunState {
    lifecycle: Lifecycle,
    handoff: Handoff,
    tunnel_ready: bool,
    failed_once: bool,
    signals: u16,
}

pub enum Event {
    Request,
    TunnelReady,
    Promote,
    Fallback,
    Fail,
    Retire,
    BeginClose,
    FinishClose,
    BootstrapDispatched,
    TunnelStart,
    StableFrame,
    Reachable,
    FirstTcpSample,
}

impl RunState {
    pub fn snapshot(&self) -> RunSnapshot {
        RunSnapshot {
            lifecycle: self.lifecycle,
            handoff: self.handoff,
            tunnel_ready: self.tunnel_ready,
            failed_once: self.failed_once,
            bootstrap_dispatched: self.signals & 0x40 != 0,
            tunnel_start: self.signals & 0x80 != 0,
            stable_frame: self.signals & 0x200 != 0,
            reachable: self.signals & 0x400 != 0,
            first_tcp_sample: self.signals & 0x800 != 0,
        }
    }

    pub fn from_snapshot(snapshot: RunSnapshot) -> Self {
        Self {
            lifecycle: snapshot.lifecycle,
            handoff: snapshot.handoff,
            tunnel_ready: snapshot.tunnel_ready,
            failed_once: snapshot.failed_once,
            signals: ((snapshot.bootstrap_dispatched as u16) * 0x40)
                | ((snapshot.tunnel_start as u16) * 0x80)
                | ((snapshot.stable_frame as u16) * 0x200)
                | ((snapshot.reachable as u16) * 0x400)
                | ((snapshot.first_tcp_sample as u16) * 0x800),
        }
    }

    pub fn decide(&self, decision: Decision) -> DecisionResult {
        let running = self.lifecycle == Lifecycle::Running;
        let requested = self.handoff != Handoff::Bootstrap;
        let active = matches!(
            self.handoff,
            Handoff::BluetoothFallback | Handoff::TunnelActive
        );
        DecisionResult::Allowed(match decision {
            Decision::HandoffTimerDue => running && requested && !active,
            Decision::HandoffTimeout {
                has_session,
                rendered,
            } => {
                return DecisionResult::HandoffTimeout(
                    if !running || !requested || active || self.tunnel_ready {
                        HandoffTimeout::None
                    } else if has_session && rendered {
                        HandoffTimeout::KeepBluetooth
                    } else {
                        HandoffTimeout::Fail
                    },
                )
            }
            Decision::CanExpireBootstrap {
                same_attempt,
                has_tunnel,
                has_session,
            } => {
                running
                    && self.signals & 0x40 == 0
                    && !active
                    && !requested
                    && same_attempt
                    && !has_tunnel
                    && !has_session
            }
            Decision::KeepBluetoothControl {
                has_session,
                rendered,
            } => running && has_session && rendered,
            Decision::CanDispatchStartSession { same_attempt } => running && same_attempt,
            Decision::HandoffStarted {
                has_tunnel,
                has_session,
            } => self.signals & 0x40 != 0 || active || requested || has_tunnel || has_session,
        })
    }

    pub fn transition(&mut self, event: Event) -> bool {
        let running = self.lifecycle == Lifecycle::Running;
        match event {
            Event::Request if running && self.handoff == Handoff::Bootstrap => {
                self.handoff = Handoff::Pending
            }
            Event::TunnelReady if running => self.tunnel_ready = true,
            Event::Promote
                if running
                    && self.tunnel_ready
                    && matches!(self.handoff, Handoff::Pending | Handoff::BluetoothFallback) =>
            {
                self.handoff = Handoff::TunnelActive;
            }
            Event::Fallback
                if running && self.handoff == Handoff::Pending && !self.tunnel_ready =>
            {
                self.handoff = Handoff::BluetoothFallback;
            }
            Event::Fail if !self.failed_once => {
                self.failed_once = true;
                if running {
                    self.lifecycle = Lifecycle::Retired;
                }
            }
            Event::Retire => {
                if running {
                    self.lifecycle = Lifecycle::Retired;
                }
            }
            Event::BeginClose
                if !matches!(self.lifecycle, Lifecycle::Closing | Lifecycle::Closed) =>
            {
                self.lifecycle = Lifecycle::Closing
            }
            Event::FinishClose if self.lifecycle == Lifecycle::Closing => {
                self.lifecycle = Lifecycle::Closed
            }
            Event::BootstrapDispatched => self.signals |= 0x40,
            Event::TunnelStart if self.signals & 0x80 == 0 => self.signals |= 0x80,
            Event::StableFrame if self.signals & 0x200 == 0 => self.signals |= 0x200,
            Event::Reachable => self.signals |= 0x400,
            Event::FirstTcpSample if self.signals & 0x800 == 0 => self.signals |= 0x800,
            _ => return false,
        }
        true
    }

    #[cfg(test)]
    fn encode(&self, accepted: bool) -> i64 {
        self.lifecycle as i64
            | ((self.handoff as i64) << 2)
            | ((self.tunnel_ready as i64) << 4)
            | ((self.failed_once as i64) << 5)
            | self.signals as i64
            | ((accepted as i64) << 8)
    }

    #[cfg(test)]
    fn decode(token: i64) -> Option<Self> {
        if token < 0 || token & !0xfff != 0 {
            return None;
        }
        Some(Self {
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
            signals: (token & 0xec0) as u16,
        })
    }
}

#[derive(Clone, Copy, Debug)]
pub enum Decision {
    HandoffTimerDue,
    HandoffTimeout {
        has_session: bool,
        rendered: bool,
    },
    CanExpireBootstrap {
        same_attempt: bool,
        has_tunnel: bool,
        has_session: bool,
    },
    KeepBluetoothControl {
        has_session: bool,
        rendered: bool,
    },
    CanDispatchStartSession {
        same_attempt: bool,
    },
    HandoffStarted {
        has_tunnel: bool,
        has_session: bool,
    },
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum HandoffTimeout {
    None,
    KeepBluetooth,
    Fail,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum DecisionResult {
    Allowed(bool),
    HandoffTimeout(HandoffTimeout),
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tunnel_readiness_and_handoff_order_promote_once() {
        for tunnel_first in [false, true] {
            let mut state = RunState::default();
            if tunnel_first {
                assert!(state.transition(Event::TunnelReady));
                assert!(!state.transition(Event::Promote));
                assert!(state.transition(Event::Request));
            } else {
                assert!(state.transition(Event::Request));
                assert!(!state.transition(Event::Promote));
                assert!(state.transition(Event::TunnelReady));
            }
            assert!(state.transition(Event::Promote));
            assert!(!state.transition(Event::Promote));
            assert!(!state.transition(Event::Request));
            assert!(!state.transition(Event::Fallback));
            assert_eq!(state.handoff, Handoff::TunnelActive);
        }
    }

    #[test]
    fn bluetooth_fallback_is_preserved_until_the_tunnel_really_takes_over() {
        let mut state = RunState::default();
        assert!(!state.transition(Event::Fallback));
        assert!(state.transition(Event::Request));
        assert!(state.transition(Event::Fallback));
        assert_eq!(state.handoff, Handoff::BluetoothFallback);
        assert!(!state.transition(Event::Fallback));
        assert!(state.transition(Event::TunnelReady));
        assert!(state.transition(Event::Promote));
        assert_eq!(state.handoff, Handoff::TunnelActive);
    }

    #[test]
    fn retiring_and_closing_do_not_consume_the_first_shared_service_failure() {
        for lifecycle in [
            Lifecycle::Running,
            Lifecycle::Retired,
            Lifecycle::Closing,
            Lifecycle::Closed,
        ] {
            let mut state = RunState {
                lifecycle,
                ..Default::default()
            };
            assert!(state.transition(Event::Fail));
            assert_eq!(
                state.lifecycle,
                if lifecycle == Lifecycle::Running {
                    Lifecycle::Retired
                } else {
                    lifecycle
                }
            );
            assert!(!state.transition(Event::Fail));
            assert!(!state.transition(Event::Request));
            assert!(!state.transition(Event::TunnelReady));
            assert!(!state.transition(Event::Promote));
            assert!(!state.transition(Event::Fallback));
        }
    }

    #[test]
    fn close_is_ordered_and_terminal_without_a_resource_handle() {
        let mut state = RunState::default();
        assert!(!state.transition(Event::FinishClose));
        assert!(state.transition(Event::BeginClose));
        assert!(!state.transition(Event::BeginClose));
        assert!(state.transition(Event::FinishClose));
        let mut restored = RunState::decode(state.encode(true)).unwrap();
        assert!(restored.transition(Event::Fail));
        assert!(restored.transition(Event::Retire));
        assert_eq!(restored.lifecycle, Lifecycle::Closed);
        assert!(!restored.transition(Event::BeginClose));
        assert!(!restored.transition(Event::FinishClose));
    }
}
