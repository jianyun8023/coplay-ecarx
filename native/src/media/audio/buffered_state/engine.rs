//! One media engine's replacement barrier; the host keeps session and transition identities.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Engine {
    Idle,
    Installing,
    Cancelled,
    Retiring,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Eligibility {
    Eligible,
    Retired,
}

#[derive(Debug, PartialEq, Eq)]
pub enum Barrier {
    Unchanged,
    Clear,
    RetirementOnly,
}

#[derive(Debug, PartialEq, Eq)]
pub enum Action {
    None,
    Accept,
    CloseCandidate,
}

pub enum Operation {
    Preflight {
        closed: bool,
        has_retiring_stream: bool,
        cleanup_complete: bool,
    },
    Begin {
        closed: bool,
        has_retiring_stream: bool,
        cleanup_complete: bool,
        has_previous_owner: bool,
        same_owner_session: bool,
    },
    Cancel {
        matches_transition_session: bool,
        has_candidate: bool,
        has_registered_stream: bool,
    },
    Finish {
        close_returned_normally: bool,
        has_retiring_stream: bool,
        cleanup_complete: bool,
        same_transition: bool,
        closed: bool,
    },
    Cleanup {
        same_transition: bool,
        has_retiring_stream: bool,
        cleanup_complete: bool,
    },
}

#[derive(Debug, PartialEq, Eq)]
pub struct EngineStep {
    pub state: Engine,
    pub action: Action,
    pub barrier: Barrier,
    pub old_eligibility: Option<Eligibility>,
}

impl Engine {
    pub fn step(mut self, operation: Operation, eligibility: Eligibility) -> EngineStep {
        let mut action = Action::None;
        let mut barrier = Barrier::Unchanged;
        let mut old_eligibility = None;
        match operation {
            Operation::Preflight {
                closed,
                has_retiring_stream,
                cleanup_complete,
            }
            | Operation::Begin {
                closed,
                has_retiring_stream,
                cleanup_complete,
                ..
            } => {
                // Release even for a request which will subsequently be declined.
                if self == Self::Retiring && has_retiring_stream && cleanup_complete {
                    self = Self::Idle;
                    barrier = Barrier::Clear;
                }
                if !closed && eligibility == Eligibility::Eligible && self == Self::Idle {
                    action = Action::Accept;
                    if let Operation::Begin {
                        has_previous_owner,
                        same_owner_session,
                        ..
                    } = operation
                    {
                        self = Self::Installing;
                        if has_previous_owner && !same_owner_session {
                            old_eligibility = Some(Eligibility::Retired);
                        }
                    }
                }
            }
            Operation::Cancel {
                matches_transition_session,
                has_candidate,
                has_registered_stream,
            } => {
                if matches_transition_session && matches!(self, Self::Installing | Self::Cancelled)
                {
                    self = Self::Cancelled;
                    if has_candidate {
                        action = Action::CloseCandidate;
                    }
                }
                if has_registered_stream && self == Self::Idle {
                    self = Self::Retiring;
                    barrier = Barrier::RetirementOnly;
                }
            }
            Operation::Finish {
                close_returned_normally,
                has_retiring_stream,
                cleanup_complete,
                same_transition,
                closed,
            } => {
                let retired = close_returned_normally && (!has_retiring_stream || cleanup_complete);
                if retired
                    && same_transition
                    && self == Self::Installing
                    && !closed
                    && eligibility == Eligibility::Eligible
                {
                    action = Action::Accept;
                }
                if same_transition && matches!(self, Self::Installing | Self::Cancelled) {
                    self = if retired { Self::Idle } else { Self::Retiring };
                    barrier = if retired {
                        Barrier::Clear
                    } else {
                        Barrier::RetirementOnly
                    };
                }
            }
            Operation::Cleanup {
                same_transition,
                has_retiring_stream,
                cleanup_complete,
            } => {
                if same_transition
                    && has_retiring_stream
                    && cleanup_complete
                    && self == Self::Retiring
                {
                    self = Self::Idle;
                    barrier = Barrier::Clear;
                }
            }
        }
        EngineStep {
            state: self,
            action,
            barrier,
            old_eligibility,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cleanup_after_throw_waits_for_next_preflight_even_if_that_request_is_closed() {
        let installing = Engine::Idle.step(
            Operation::Begin {
                closed: false,
                has_retiring_stream: false,
                cleanup_complete: false,
                has_previous_owner: true,
                same_owner_session: false,
            },
            Eligibility::Eligible,
        );
        assert_eq!(installing.state, Engine::Installing);
        assert_eq!(installing.action, Action::Accept);
        assert_eq!(installing.old_eligibility, Some(Eligibility::Retired));
        let failed = installing.state.step(
            Operation::Finish {
                close_returned_normally: false,
                has_retiring_stream: true,
                cleanup_complete: true,
                same_transition: true,
                closed: false,
            },
            Eligibility::Eligible,
        );
        assert_eq!(failed.state, Engine::Retiring);
        assert_eq!(failed.barrier, Barrier::RetirementOnly);
        assert_eq!(failed.action, Action::None);
        assert_eq!(
            failed.state.step(
                Operation::Preflight {
                    closed: true,
                    has_retiring_stream: true,
                    cleanup_complete: true,
                },
                Eligibility::Retired
            ),
            EngineStep {
                state: Engine::Idle,
                action: Action::None,
                barrier: Barrier::Clear,
                old_eligibility: None,
            }
        );
    }

    #[test]
    fn cancellation_keeps_installing_barrier_and_does_not_revoke_other_sessions_retirement() {
        let cancelled = Engine::Installing.step(
            Operation::Cancel {
                matches_transition_session: true,
                has_candidate: true,
                has_registered_stream: false,
            },
            Eligibility::Eligible,
        );
        assert_eq!(cancelled.state, Engine::Cancelled);
        assert_eq!(cancelled.action, Action::CloseCandidate);
        assert_eq!(cancelled.barrier, Barrier::Unchanged);
        let preflight = cancelled.state.step(
            Operation::Preflight {
                closed: false,
                has_retiring_stream: true,
                cleanup_complete: true,
            },
            Eligibility::Eligible,
        );
        assert_eq!(preflight.state, Engine::Cancelled);
        assert_eq!(preflight.action, Action::None);
        assert_eq!(preflight.barrier, Barrier::Unchanged);
        let finished = cancelled.state.step(
            Operation::Finish {
                close_returned_normally: true,
                has_retiring_stream: true,
                cleanup_complete: true,
                same_transition: true,
                closed: false,
            },
            Eligibility::Eligible,
        );
        assert_eq!(finished.state, Engine::Idle);
        assert_eq!(finished.action, Action::None);
        assert_eq!(finished.barrier, Barrier::Clear);
        for (eligibility, expected) in [
            (Eligibility::Retired, Action::None),
            (Eligibility::Eligible, Action::Accept),
        ] {
            let step = Engine::Idle.step(
                Operation::Preflight {
                    closed: false,
                    has_retiring_stream: false,
                    cleanup_complete: false,
                },
                eligibility,
            );
            assert_eq!(step.action, expected);
        }
    }

    #[test]
    fn absent_retiring_resource_only_counts_as_completed_in_setup() {
        let finished = Engine::Installing.step(
            Operation::Finish {
                close_returned_normally: true,
                has_retiring_stream: false,
                cleanup_complete: false,
                same_transition: true,
                closed: false,
            },
            Eligibility::Eligible,
        );
        assert_eq!(finished.state, Engine::Idle);
        assert_eq!(finished.action, Action::Accept);
        assert_eq!(finished.barrier, Barrier::Clear);
        let preflight = Engine::Retiring.step(
            Operation::Preflight {
                closed: false,
                has_retiring_stream: false,
                cleanup_complete: true,
            },
            Eligibility::Eligible,
        );
        assert_eq!(preflight.state, Engine::Retiring);
        for has_retiring_stream in [false, true] {
            let cleanup = Engine::Retiring.step(
                Operation::Cleanup {
                    same_transition: true,
                    has_retiring_stream,
                    cleanup_complete: true,
                },
                Eligibility::Eligible,
            );
            assert_eq!(
                cleanup.state,
                if has_retiring_stream {
                    Engine::Idle
                } else {
                    Engine::Retiring
                }
            );
        }
    }

    #[test]
    fn stale_finish_does_not_release_the_current_barrier() {
        let finished = Engine::Installing.step(
            Operation::Finish {
                close_returned_normally: true,
                has_retiring_stream: true,
                cleanup_complete: true,
                same_transition: false,
                closed: false,
            },
            Eligibility::Eligible,
        );
        assert_eq!(finished.state, Engine::Installing);
        assert_eq!(finished.action, Action::None);
        assert_eq!(finished.barrier, Barrier::Unchanged);
        let cleanup = Engine::Retiring.step(
            Operation::Cleanup {
                same_transition: false,
                has_retiring_stream: true,
                cleanup_complete: true,
            },
            Eligibility::Eligible,
        );
        assert_eq!(cleanup.state, Engine::Retiring);
        assert_eq!(cleanup.barrier, Barrier::Unchanged);
    }
}
