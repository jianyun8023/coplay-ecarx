mod session {
    mod controller {
        use carplay_core::session::controller::dashboard::{
            Dashboard, DashboardDecision, DashboardEvent,
        };
        use carplay_core::session::controller::{
            wireless_close_plan, ControllerState, Decision, Event, EventResult, KeyEventCode,
            Phase, Proof, ProofEvent, TeardownAction, Vpn, VpnAttach, VpnEffect, VpnEvent,
            WirelessCloseAction,
        };

        #[test]
        fn generations_wrap_and_closed_state_rejects_startup_but_accepts_cleanup() {
            let mut snapshot = ControllerState::new(true, true).snapshot();
            snapshot.wireless_generation = i32::MAX;
            let mut state = ControllerState::from_snapshot(snapshot);
            assert_eq!(
                state.apply(Event::BeginWireless),
                EventResult::Generation(i32::MIN)
            );
            assert_eq!(state.snapshot().phase, Phase::Wireless);
            assert!(state.permits(Decision::CanStartWireless {
                expected: Some(i32::MIN as i64),
                previous_failed: false
            }));
            assert!(!state.permits(Decision::CanStartWireless {
                expected: Some(i32::MAX as i64),
                previous_failed: false
            }));
            assert_eq!(state.apply(Event::BeginClose), EventResult::Accepted(true));
            let closed = state.snapshot();
            assert_eq!(state.apply(Event::BeginMfi), EventResult::Accepted(false));
            assert_eq!(state.snapshot(), closed);
            assert_eq!(
                state.apply(Event::InvalidateWireless),
                EventResult::Generation(i32::MIN + 1)
            );
            assert_eq!(
                state.teardown_plan(),
                vec![
                    TeardownAction::CloseWirelessStack,
                    TeardownAction::CloseWifiScanPause,
                    TeardownAction::CloseMux,
                    TeardownAction::CloseMfi,
                    TeardownAction::CloseLocation
                ]
            );
            assert!(
                !wireless_close_plan(false).contains(&WirelessCloseAction::ClearIapTunnelHandler)
            );
            assert!(wireless_close_plan(true).contains(&WirelessCloseAction::ClearIapTunnelHandler));
        }

        #[test]
        fn grant_snapshot_preserves_utf16_and_only_reset_releases_claims() {
            let mut state = ControllerState::new(false, false);
            let key = vec![0, 0xd800, 0xffff, 0xdc00];
            assert!(state.key(KeyEventCode::ClaimPlatformGrant, key.clone()));
            assert!(state.key(KeyEventCode::PlatformGrantStarted, key.clone()));
            let mut state = ControllerState::from_snapshot(state.snapshot());
            assert!(!state.key(KeyEventCode::ClaimPlatformGrant, key.clone()));
            assert!(state.key(KeyEventCode::GrantPending, key.clone()));
            state.key(KeyEventCode::PlatformGrantFinished, key.clone());
            assert!(!state.key(KeyEventCode::GrantPending, key.clone()));
            assert!(!state.key(KeyEventCode::ClaimPlatformGrant, key.clone()));
            state.apply(Event::ResetIphoneDiscovery);
            assert!(state.key(KeyEventCode::ClaimPlatformGrant, key));
        }

        #[test]
        fn vpn_and_connection_proof_keep_independent_generations() {
            let mut vpn = Vpn::new();
            assert_eq!(
                vpn.apply(VpnEvent::PrepareAttach, 0, true),
                VpnEffect::Prepare(VpnAttach::Attach)
            );
            assert_eq!(
                vpn.apply(VpnEvent::BeginAttach, 0, true),
                VpnEffect::Generation(1)
            );
            let mut restored = Vpn::from_snapshot(vpn.snapshot());
            assert_eq!(
                restored.apply(VpnEvent::Current, 1, false),
                VpnEffect::Matches(false)
            );
            assert_eq!(
                restored.apply(VpnEvent::Release, 0, false),
                VpnEffect::Generation(2)
            );
            assert!(!restored.snapshot().active);
            let mut proof = Proof::new();
            proof.event(ProofEvent::Begin, 10, false);
            proof.event(ProofEvent::Activate, 10, false);
            assert!(!proof.event(ProofEvent::Authenticated, 9, false));
            assert!(!proof.event(ProofEvent::Authenticated, 10, false));
            let mut proof = Proof::from_snapshot(proof.snapshot());
            assert!(proof.event(ProofEvent::Rendered, 10, true));
            assert!(!proof.event(ProofEvent::Rendered, 10, true));
            assert_eq!(vpn.snapshot().generation, 1);
        }

        #[test]
        fn dashboard_failed_selection_pause_and_route_epoch_survive_snapshot() {
            let url: Vec<u16> = "maps:/car/instrumentcluster/map".encode_utf16().collect();
            let mut state = Dashboard::new(Some(url.clone()));
            state.apply(DashboardEvent::SetPhysicalVisible {
                visible: true,
                closed: false,
            });
            assert_eq!(state.route(true, 1, Some(&url), false), Some(1));
            state.apply(DashboardEvent::CommitSelection {
                url: Some(vec![42]),
                sent: false,
                current: true,
            });
            assert_eq!(state.accepted_url(), Some(url.as_slice()));
            state.apply(DashboardEvent::CommitVisibility { shown: false });
            let mut state = Dashboard::from_snapshot(state.snapshot());
            assert!(!state.permits(DashboardDecision::Selection { same_stream: true }));
            assert_eq!(state.route(true, 1, Some(&url), false), None);
            assert_eq!(state.route(false, 1, Some(&url), false), Some(2));
            let mut snapshot = state.snapshot();
            snapshot.epoch = i32::MAX;
            state = Dashboard::from_snapshot(snapshot);
            state.apply(DashboardEvent::CommitRestore {
                sent: true,
                current: true,
                stream: 1,
            });
            assert_eq!(state.snapshot().epoch, i32::MIN);
            state.apply(DashboardEvent::Close);
            assert_eq!(state.route(false, 1, Some(&url), false), None);
        }
    }

    mod wireless_state {
        use carplay_core::session::wireless_state::{
            Decision, DecisionResult, Event, Handoff, HandoffTimeout, Lifecycle, RunState,
        };

        #[test]
        fn handoff_keeps_bluetooth_until_tunnel_readiness_and_promotes_once() {
            let mut state = RunState::default();
            assert!(state.transition(Event::Request));
            assert_eq!(
                state.decide(Decision::HandoffTimeout {
                    has_session: true,
                    rendered: true
                }),
                DecisionResult::HandoffTimeout(HandoffTimeout::KeepBluetooth)
            );
            assert!(state.transition(Event::Fallback));
            let mut state = RunState::from_snapshot(state.snapshot());
            assert_eq!(state.snapshot().handoff, Handoff::BluetoothFallback);
            assert!(!state.transition(Event::Promote));
            assert!(state.transition(Event::TunnelReady));
            assert!(state.transition(Event::Promote));
            assert!(!state.transition(Event::Promote));
            assert_eq!(state.snapshot().handoff, Handoff::TunnelActive);
        }

        #[test]
        fn closed_runs_accept_one_late_failure_and_preserve_one_shot_signals() {
            let mut state = RunState::default();
            for event in [
                Event::TunnelStart,
                Event::StableFrame,
                Event::FirstTcpSample,
            ] {
                assert!(state.transition(event));
            }
            assert!(state.transition(Event::BeginClose));
            assert!(state.transition(Event::FinishClose));
            let mut state = RunState::from_snapshot(state.snapshot());
            assert!(state.transition(Event::Fail));
            assert!(!state.transition(Event::Fail));
            assert!(!state.transition(Event::StableFrame));
            assert!(!state.transition(Event::FirstTcpSample));
            assert_eq!(state.snapshot().lifecycle, Lifecycle::Closed);
            assert!(state.snapshot().tunnel_start);
        }
    }

    mod wireless_recovery {
        use carplay_core::session::wireless_recovery::{
            classify_failure, Attempt, AttemptEvent, AttemptFailure, Budget, BudgetEvent,
            FailureClass, FailureFacts, RetryAction, Stage,
        };

        #[test]
        fn run_budget_is_shared_across_csm_bootstrap_and_preserves_relative_waits() {
            let mut budget = Budget::default();
            for (stage, action, delay) in [
                (Stage::Connect, RetryAction::RetryConnect, 400),
                (Stage::Csm, RetryAction::RetryBootstrap, 800),
                (Stage::Connect, RetryAction::Fallback, 0),
                (Stage::Bootstrap, RetryAction::None, 0),
            ] {
                assert!(budget.apply(BudgetEvent::BeginAttempt));
                assert!(budget.apply(BudgetEvent::Failed(stage)));
                assert_eq!(budget.snapshot().action, action);
                assert_eq!(budget.delay_millis(), delay);
                let remaining = budget.snapshot().remaining_millis;
                budget.apply(BudgetEvent::BackoffElapsed);
                assert_eq!(
                    budget.snapshot().remaining_millis,
                    remaining.saturating_sub(100)
                );
                budget = Budget::from_snapshot(budget.snapshot());
            }
            assert!(!budget.apply(BudgetEvent::BeginAttempt));
            assert_eq!(budget.snapshot().attempt, 4);
            assert!(budget.snapshot().fallback_used);
        }

        #[test]
        fn timeout_does_not_hide_terminal_causes_or_revalidate_an_attempt() {
            let mut attempt = Attempt::new();
            attempt.apply(AttemptEvent::Enter(Stage::Csm));
            let io = FailureFacts {
                top_io: true,
                ..Default::default()
            };
            assert_eq!(attempt.failure_reason(io), AttemptFailure::Csm);
            attempt.apply(AttemptEvent::TimedOut { link: true });
            let mut attempt = Attempt::from_snapshot(attempt.snapshot());
            attempt.apply(AttemptEvent::TimedOut { link: false });
            attempt.apply(AttemptEvent::Enter(Stage::Control));
            assert!(!attempt.snapshot().valid);
            assert!(attempt.snapshot().timeout_link);
            assert_eq!(attempt.failure_reason(io), AttemptFailure::LinkTimeout);
            let security = FailureFacts {
                security: true,
                ..io
            };
            assert_eq!(classify_failure(security), FailureClass::UserAction);
            assert_eq!(attempt.failure_reason(security), AttemptFailure::Original);
            let interrupted = FailureFacts {
                interrupted_io: true,
                ..io
            };
            assert_eq!(classify_failure(interrupted), FailureClass::Ordinary);
            assert_eq!(
                attempt.failure_reason(interrupted),
                AttemptFailure::Original
            );
        }
    }

    mod connection_recovery {
        use carplay_core::session::connection_recovery::*;

        #[test]
        fn trust_and_reset_precede_startup_retry_and_retain_terminal_failure() {
            let mut facts = FailureFacts {
                startup: Some(StartupFailure::FirstTcpTimeout),
                ..Default::default()
            };
            assert_eq!(
                recovery_decision(facts).action,
                RecoveryAction::StartupRetry
            );
            facts.retry_forbidden = true;
            assert_eq!(recovery_decision(facts).action, RecoveryAction::UserAction);
            facts.wifi_reset = true;
            assert_eq!(
                recovery_decision(facts),
                RecoveryDecision {
                    action: RecoveryAction::WifiReset,
                    requires_user_action: true
                }
            );
            facts.usb_pairing = true;
            assert_eq!(recovery_decision(facts).action, RecoveryAction::UsbPairing);
            assert_eq!(
                retain_menu_failure(true, true),
                MenuFailureDecision {
                    replace: false,
                    stop: true
                }
            );
            assert_eq!(
                select_menu_exit(MenuExitFacts {
                    has_failure: true,
                    manual: true,
                    handshake: true,
                    recovery_pending: true,
                    has_controller: true,
                    ..Default::default()
                }),
                MenuExit::ReplayFailure
            );
            assert_eq!(
                select_menu_exit(MenuExitFacts {
                    has_failure: true,
                    wifi_reset: true,
                    reconnect: true,
                    has_controller: true,
                    ..Default::default()
                }),
                MenuExit::Restart
            );
        }

        #[test]
        fn retry_budget_wraps_and_resets_remain_independent() {
            let mut state = RetryState::from_snapshot(RetrySnapshot {
                attempts: i32::MAX,
                startup_retries: 0,
                result: RetryResult::Ordinary,
            });
            state.apply(RetryEvent::ScheduleOrdinary);
            assert_eq!(state.snapshot().attempts, i32::MIN);
            assert_eq!(state.delay_millis(), Some(30_000));
            for delay in [2_000, 4_000, 8_000, 16_000, 30_000] {
                state.apply(RetryEvent::ScheduleStartup);
                assert_eq!(state.delay_millis(), Some(delay));
                state = RetryState::from_snapshot(state.snapshot());
            }
            let attempts = state.snapshot().attempts;
            state.apply(RetryEvent::ScheduleStartup);
            assert_eq!(state.delay_millis(), None);
            assert_eq!(state.snapshot().attempts, attempts);
            state.apply(RetryEvent::ResetAttempts);
            assert_eq!(state.snapshot().startup_retries, 5);
            state.apply(RetryEvent::ResetStartup);
            assert_eq!(state.snapshot().attempts, 0);
            assert_eq!(state.snapshot().startup_retries, 0);
        }

        #[test]
        fn control_loss_and_failure_generations_survive_roundtrip_independently() {
            let before = ControlSnapshot {
                reports: u32::MAX,
                lost: true,
            };
            let mut control = ControlRecovery::from_snapshot(before);
            control.apply(ControlEvent::Running);
            assert_eq!(control.snapshot().reports, 0);
            assert!(control.recovered_since(before));
            control.apply(ControlEvent::Lost);
            assert!(!control.recovered_since(before));
            let mut failure = FailureState::from_snapshot(FailureSnapshot {
                startup_generation: -1,
                stopped: false,
                duplicate: false,
            });
            failure.apply(FailureEvent::Startup(-1));
            assert!(failure.snapshot().duplicate);
            let mut usb = None;
            for generation in [i32::MIN, -1, 0, i32::MAX] {
                failure.apply(FailureEvent::Startup(generation));
                failure.apply(FailureEvent::Stop);
                failure = FailureState::from_snapshot(failure.snapshot());
                failure.apply(FailureEvent::Resume);
                failure.apply(FailureEvent::Startup(generation));
                assert!(failure.snapshot().duplicate);
                update_usb_stop(&mut usb, UsbStopEvent::Stop(generation));
                assert!(usb_stopped_matches(usb, generation));
                update_usb_stop(&mut usb, UsbStopEvent::Clear);
                assert!(!usb_stopped_matches(usb, generation));
            }
        }

        #[test]
        fn retained_handshake_consumes_once_and_usb_waits_keep_relative_budgets() {
            let kept = RetainedHandshake::None.apply(HandshakeEvent::Keep);
            let consumed = kept.apply(HandshakeEvent::Failed);
            assert_eq!(consumed, RetainedHandshake::Consumed);
            assert_eq!(
                consumed.apply(HandshakeEvent::Failed),
                RetainedHandshake::None
            );
            let waiting = UsbState::Idle.apply(UsbEvent::Waiting);
            assert_eq!(waiting.delay_millis(true), Some(10_000));
            assert_eq!(waiting.delay_millis(false), None);
            assert_eq!(
                waiting.apply(UsbEvent::Failed).delay_millis(true),
                Some(2_000)
            );
            assert_eq!(select_usb_fallback(true, true, true), UsbFallback::Defer);
            assert_eq!(select_usb_fallback(false, true, true), UsbFallback::Restart);
        }
    }

    mod bt_profile_guard {
        use carplay_core::session::bt_profile_guard::{
            arm_delay_ms, reject_adapter_ready, restore_phase, should_passively_observe_boot_radio,
            yield_mode, AdapterState, RestorePhase, YieldMode,
        };
        #[test]
        fn named_radio_capabilities_keep_yield_restore_and_boot_observation_policy() {
            assert_eq!(
                yield_mode(true, true, false),
                YieldMode::SkipMediaUsesCarAudio
            );
            assert_eq!(arm_delay_ms(YieldMode::ArmAdapter, 99), 10_000);
            assert_eq!(restore_phase(false, true), RestorePhase::Superseded);
            assert!(should_passively_observe_boot_radio(
                true,
                AdapterState::Off,
                false
            ));
            assert!(!reject_adapter_ready(false, AdapterState::TurningOn, false));
            assert!(reject_adapter_ready(false, AdapterState::Other, false));
        }
    }

    mod watchdog {
        use carplay_core::session::watchdog::{
            phase_budget, start_again, Event, Kind, Phase, StartAgain, TimerDecision, Watchdog,
        };
        #[test]
        fn wired_timer_checks_generation_and_holds_only_once() {
            let mut state = Watchdog::new(Kind::WiredStart, 0, 30_000);
            let arm = state.apply(Event::FirstStart).arm.unwrap();
            assert_eq!(arm.delay_millis, 30_000);
            assert_eq!(
                state
                    .apply(Event::CheckTimer {
                        generation: arm.generation - 1
                    })
                    .timer_check,
                Some(TimerDecision::Ignore)
            );
            assert_eq!(
                state
                    .apply(Event::CheckTimer {
                        generation: arm.generation
                    })
                    .timer_check,
                Some(TimerDecision::CheckSecondRequest)
            );
            let held = state.apply(Event::ResolveTimer {
                can_send_second_request: true,
            });
            assert!(held.hold);
            assert_eq!(held.arm.unwrap().delay_millis, 15_000);
            state = Watchdog::from_snapshot(state.snapshot());
            assert_eq!(
                state
                    .apply(Event::CheckTimer {
                        generation: held.arm.unwrap().generation
                    })
                    .timer_check,
                Some(TimerDecision::Expire)
            );
            assert!(
                state
                    .apply(Event::ResolveTimer {
                        can_send_second_request: false
                    })
                    .timeout
            );
            assert!(state.finished());
            assert!(!state.apply(Event::FirstStart).accepted);
        }
        #[test]
        fn checkpoint_commit_precedes_timer_and_stale_timer_cannot_finish() {
            let mut state = Watchdog::new(Kind::Bootstrap, 1_000_000, 0);
            let checkpoint = state.apply(Event::Checkpoint {
                phase: Phase::RfcommConnected,
                at_nanos: 3_000_000,
            });
            assert!(checkpoint.progress);
            assert_eq!(checkpoint.elapsed_millis, 2);
            assert!(
                state
                    .apply(Event::Checkpoint {
                        phase: Phase::RfcommConnected,
                        at_nanos: 4_000_000
                    })
                    .duplicate
            );
            let arm = state
                .apply(Event::ScheduleCheckpoint {
                    phase: Phase::RfcommConnected,
                })
                .arm
                .unwrap();
            assert_eq!(arm.delay_millis, phase_budget(Phase::CsmEstablished));
            assert!(
                !state
                    .apply(Event::BootstrapTimer {
                        generation: arm.generation - 1
                    })
                    .timeout
            );
            let stalled = state.apply(Event::BootstrapTimer {
                generation: arm.generation,
            });
            assert!(stalled.timeout);
            assert_eq!(stalled.reached, Some(Phase::RfcommConnected));
            assert_eq!(stalled.missing, Some(Phase::CsmEstablished));
            assert_eq!(stalled.at_nanos, 3_000_000);
            assert!(state.finished());
        }
        #[test]
        fn first_tcp_acceptance_and_success_commit_preserve_reentrant_order() {
            let mut state = Watchdog::new(Kind::FirstTcp, 0, 30_000);
            assert!(state.apply(Event::StartSent { at_nanos: 10 }).progress);
            let accepted = state.apply(Event::Accepted {
                at_nanos: 20,
                current: true,
            });
            assert!(accepted.first_accept && accepted.cancel);
            assert!(state.apply(Event::ArmFirstTcp).arm.is_none());
            assert!(state.apply(Event::BeginSuccess).log_success);
            state.apply(Event::CommitSuccess);
            assert!(!state.apply(Event::BeginSuccess).log_success);
            assert!(!state.apply(Event::FirstTcpTimer).timeout);
            assert_eq!(
                start_again(2_000_000_000, 0, Some(0), false, false),
                StartAgain::Send
            );
            assert_eq!(
                start_again(2_000_000_000, 1, Some(0), false, false),
                StartAgain::Stop
            );
        }
    }
    mod control_deadline {
        use carplay_core::session::control_deadline::Deadline;
        #[test]
        fn authentication_removes_only_unlimited_clock_and_finite_deadlines_round_up() {
            let handshake = Deadline::Budgeted {
                started: 0,
                timeout: i64::MAX,
            };
            assert!(handshake.needs_clock());
            assert_eq!(handshake.remaining(59_999_999_999), 1);
            assert_eq!(handshake.remaining(60_000_000_000), 0);
            let drive = handshake.authenticated();
            assert!(!drive.needs_clock());
            assert_eq!(drive.remaining(i64::MIN), 30_000);
            let finite = Deadline::Budgeted {
                started: i64::MAX - 10,
                timeout: 1,
            };
            assert_eq!(finite.authenticated(), finite);
            assert_eq!(finite.remaining(i64::MIN + 10), 1);
            assert_eq!(finite.remaining(i64::MIN + 999_989), 0);
        }
    }

    mod airplay {
        use carplay_core::session::airplay::{
            select_teardown_types, AcceptedStream, Capabilities, Event, NavigationEffect,
            NavigationEvent, Route, Session, StreamAction, TeardownStream,
        };
        #[test]
        fn stream_generations_cipher_and_navigation_keep_commit_order() {
            let mut state = Session::new(Capabilities {
                main_buffered: true,
                ..Default::default()
            });
            assert_eq!(state.accept_stream(110), AcceptedStream::MainLease);
            assert_eq!(state.accept_stream(111), AcceptedStream::ClusterGeneration);
            assert_eq!(state.snapshot().cluster_stream, 1);
            assert_eq!(state.plan_stream(103), StreamAction::BufferedAudio);
            assert!(!state.enable_cipher_after_response(false));
            assert!(state.enable_cipher_after_response(true));
            state = Session::from_snapshot(state.snapshot());
            assert!(!state.enable_cipher_after_response(true));
            assert_eq!(
                state.navigate(NavigationEvent::Begin {
                    request: Some(i64::MIN)
                }),
                NavigationEffect::Claimed
            );
            assert_eq!(
                state.navigate(NavigationEvent::Begin { request: Some(2) }),
                NavigationEffect::Coalesced
            );
            assert_eq!(state.snapshot().navigation_request, Some(i64::MIN));
            state.apply(Event::Close);
            assert_eq!(
                state.navigate(NavigationEvent::Release),
                NavigationEffect::Released { write: false }
            );
            assert!(!state.main_live());
            assert!(state.plan_teardown(None).cluster);
        }
        #[test]
        fn night_ack_is_consumed_once_and_stream_filter_preserves_control_channel() {
            let mut state = Session::new(Capabilities::default());
            state.apply(Event::NextEventSequence);
            state.apply(Event::NightRequest(true));
            assert_eq!(state.take_night_response(0), None);
            assert_eq!(state.take_night_response(1), Some(true));
            assert_eq!(state.take_night_response(1), None);
            assert_eq!(state.plan_stream(103), StreamAction::RejectBuffered);
            assert_eq!(state.request_route("POST", "/COMMAND", 0), Route::Command);
            assert_eq!(
                select_teardown_types(&[
                    TeardownStream {
                        stream_type: 130,
                        id: Some(3)
                    },
                    TeardownStream {
                        stream_type: 130,
                        id: Some(1)
                    },
                    TeardownStream {
                        stream_type: 110,
                        id: None
                    }
                ]),
                Some(vec![130, 110])
            );
            assert_eq!(select_teardown_types(&[]), None);
        }
        mod cluster_content {
            use carplay_core::session::airplay::cluster_content::{Event, State};
            #[test]
            fn partial_show_invalidates_delivery_but_preserves_retained_selection() {
                let url = vec![0, 0xd800, 0xffff];
                let state = State::new(Some(url.clone()))
                    .apply(Event::Accepted {
                        stream: 1,
                        initial: Some(vec![42]),
                    })
                    .state;
                assert_eq!(
                    state.clone().apply(Event::Reapply).send_url,
                    Some(url.clone())
                );
                let partial = state.apply(Event::CommitShow {
                    stream: 1,
                    expected: 1,
                    url: Some(url.clone()),
                    closed: false,
                    ui_sent: true,
                    frame_sent: false,
                });
                assert!(!partial.accepted);
                assert!(partial.rotate_route_token);
                assert_eq!(partial.state.route(false, 1).unwrap().displayed, None);
                let restored = State::from_snapshot(partial.state.snapshot())
                    .apply(Event::Clear)
                    .state
                    .apply(Event::Accepted {
                        stream: 2,
                        initial: None,
                    })
                    .state;
                assert_eq!(restored.apply(Event::Reapply).send_url, Some(url));
            }
            #[test]
            fn late_success_cannot_commit_to_replacement_and_stop_keeps_identity() {
                let state = State::new(Some(vec![42]))
                    .apply(Event::Accepted {
                        stream: 2,
                        initial: Some(vec![42]),
                    })
                    .state;
                let stopped = state.apply(Event::CommitStop {
                    expected: 2,
                    closed: false,
                    sent: true,
                });
                assert!(stopped.accepted);
                assert!(!stopped.rotate_route_token);
                assert_eq!(
                    stopped.state.route(false, 2).unwrap().displayed,
                    Some([42].as_slice())
                );
                let late = stopped.state.apply(Event::CommitShow {
                    stream: 2,
                    expected: 1,
                    url: Some(vec![43]),
                    closed: false,
                    ui_sent: true,
                    frame_sent: true,
                });
                assert!(!late.accepted);
                assert!(late.rotate_route_token);
                assert!(!late.state.snapshot().content.unwrap().shown);
            }
        }
    }

    mod iap2_handshake {
        use carplay_core::session::iap2_handshake::{
            Event, Handshake, HandshakeSnapshot, Kind, MessageAction, Setup, StartAgain, WifiPlan,
            WirelessStage,
        };
        #[test]
        fn wired_setup_and_second_start_preserve_the_existing_order() {
            let mut state = Handshake::new(Kind::Wired);
            assert_eq!(state.on_message(0x4300), MessageAction::ControlNotReady);
            assert!(state.apply(Event::Authenticated));
            assert!(matches!(
                state.snapshot(),
                HandshakeSnapshot::Wired {
                    setup: Setup::Power,
                    ..
                }
            ));
            assert!(state.apply(Event::PowerSent));
            assert!(state.apply(Event::Subscribed));
            assert_eq!(state.on_message(0x4300), MessageAction::CarplayAvailable);
            assert!(state.apply(Event::StartSent));
            assert!(state.needs_start_again());
            assert!(!state.start_again(StartAgain::Wait));
            assert_eq!(state.bound_poll(30_000), 500);
            state = Handshake::from_snapshot(state.snapshot());
            state.apply(Event::BeginIteration);
            assert_eq!(state.bound_poll(30_000), 30_000);
            assert!(state.start_again(StartAgain::Send));
            state.apply(Event::StartSent);
            assert!(!state.needs_start_again());
            assert!(matches!(
                state.snapshot(),
                HandshakeSnapshot::Wired { starts: 2, .. }
            ));
        }
        #[test]
        fn wireless_wifi_budget_changes_at_transport_without_regressing_stage() {
            let mut state = Handshake::new(Kind::Wireless);
            state.apply(Event::Authenticated);
            state.apply(Event::Subscribed);
            for _ in 0..5 {
                assert_eq!(state.wifi_plan(), WifiPlan::BeforeTransport);
                state.apply(Event::WifiSent(WifiPlan::BeforeTransport));
            }
            assert_eq!(state.wifi_plan(), WifiPlan::None);
            state.apply(Event::TransportReceived);
            state.apply(Event::TransportParsed);
            for _ in 0..2 {
                assert_eq!(state.wifi_plan(), WifiPlan::AfterTransport);
                state.apply(Event::WifiSent(WifiPlan::AfterTransport));
            }
            state = Handshake::from_snapshot(state.snapshot());
            state.apply(Event::StartSent);
            state.apply(Event::TransportParsed);
            assert_eq!(state.wifi_plan(), WifiPlan::None);
            assert!(matches!(
                state.snapshot(),
                HandshakeSnapshot::Wireless {
                    stage: WirelessStage::PostTransportWifi,
                    wifi: 7,
                    ..
                }
            ));
        }
        #[test]
        fn identification_retries_once_and_authentication_accepts_success_without_extra_ordering() {
            let mut state = Handshake::new(Kind::Identification);
            assert_eq!(
                state.on_message(0x1d00),
                MessageAction::IdentificationUnexpected
            );
            state.apply(Event::LinkReady);
            assert_eq!(state.on_message(0x1d00), MessageAction::IdentificationInfo);
            assert!(state.rejected(Some(vec![0x4300])));
            state = Handshake::from_snapshot(state.snapshot());
            assert!(!state.rejected(Some(vec![0x4301])));
            assert_eq!(state.omitted(), Some([0x4300].as_slice()));
            assert_eq!(
                state.on_message(0x1d02),
                MessageAction::IdentificationAccepted
            );
            let mut authentication = Handshake::new(Kind::Authentication);
            assert_eq!(
                authentication.on_message(0xaa05),
                MessageAction::MfiAccepted
            );
            assert!(matches!(
                authentication.snapshot(),
                HandshakeSnapshot::Authentication { accepted: true }
            ));
        }

        mod deadlines_and_rejection {
            use carplay_core::session::iap2_handshake::{
                inspect_rejection, omittable_messages, Deadline, DeadlineClock, DeadlineEffect,
                DeadlineKind, KeepAlivePlan, OmissionFacts, RejectionParameter, TransportWait,
            };
            #[test]
            fn deadline_kinds_preserve_distinct_wrapping_and_unlimited_clock_rules() {
                let mut identification = Deadline::new(DeadlineKind::Identification, 20);
                identification.start(i64::MAX - 10);
                assert_eq!(
                    identification.remaining_at(i64::MAX - 10),
                    DeadlineEffect::Remaining(20)
                );
                let mut authentication = Deadline::new(DeadlineKind::Authentication, 20);
                authentication.start(-1);
                assert_eq!(
                    authentication.snapshot().clock,
                    DeadlineClock::Started {
                        deadline_nanos: i64::MAX
                    }
                );
                assert_eq!(
                    authentication.remaining_at(-1),
                    DeadlineEffect::Remaining(0)
                );
                let mut wireless = Deadline::new(DeadlineKind::Wireless, 20);
                wireless.start(-1);
                assert_eq!(wireless.remaining_at(-1), DeadlineEffect::Remaining(20));
                let unlimited = Deadline::new(DeadlineKind::Wireless, i64::MAX);
                assert!(!unlimited.needs_start());
                assert_eq!(unlimited.next(), DeadlineEffect::Remaining(300_000));
            }
            #[test]
            fn live_extension_survives_reentrant_false_and_transport_progress_ends_wait() {
                let mut deadline = Deadline::new(DeadlineKind::Wireless, 1);
                deadline.start(0);
                assert_eq!(
                    deadline.remaining_at(1_000_000),
                    DeadlineEffect::KeepAlive(KeepAlivePlan::Expired)
                );
                assert_eq!(deadline.keep(KeepAlivePlan::Expired, true), 300_000);
                deadline = Deadline::from_snapshot(deadline.snapshot());
                assert_eq!(deadline.keep(KeepAlivePlan::Expired, false), 0);
                assert_eq!(
                    deadline.next(),
                    DeadlineEffect::KeepAlive(KeepAlivePlan::Extended)
                );
                let wait = TransportWait::new(2, i64::MAX - 10);
                assert_eq!(wait.bound(30_000, 0, false, i64::MAX - 10), 2);
                assert!(wait.expired(0, false, (i64::MAX - 10).wrapping_add(2_000_000)));
                assert!(!wait.needs_clock(1, false));
                assert!(!wait.needs_clock(0, true));
            }
            #[test]
            fn rejected_messages_preserve_duplicates_and_separate_malformed_and_omitted_counts() {
                let long = vec![0; 64];
                let metadata = inspect_rejection(&[
                    RejectionParameter {
                        id: 6,
                        payload: &[0x43, 0, 0x43, 0],
                    },
                    RejectionParameter {
                        id: 6,
                        payload: &[0x43],
                    },
                    RejectionParameter {
                        id: 6,
                        payload: &long,
                    },
                    RejectionParameter {
                        id: 7,
                        payload: &[],
                    },
                ]);
                assert_eq!(metadata.parameters, vec![6, 7]);
                let sent = metadata.sent.unwrap();
                assert_eq!(sent.occurrences, 3);
                assert_eq!(sent.malformed_payloads, 1);
                assert_eq!(sent.omitted_messages, 2);
                assert_eq!(&sent.messages[..2], &[0x4300, 0x4300]);
                assert_eq!(metadata.received.unwrap().empty_payloads, 1);
                assert_eq!(
                    omittable_messages(&[6], &[0x4300, 0x4300], OmissionFacts::default()),
                    Some(vec![0x4300])
                );
                assert_eq!(
                    omittable_messages(&[6], &[0xaa00], OmissionFacts::default()),
                    None
                );
                assert_eq!(
                    omittable_messages(
                        &[6],
                        &[0x4300],
                        OmissionFacts {
                            malformed_payloads: true,
                            omitted_messages: false
                        }
                    ),
                    None
                );
            }
        }
    }
    mod wired_stack {
        use carplay_core::session::wired_stack::*;
        #[test]
        fn bringup_abort_and_cleanup_plans_keep_ownership_order() {
            assert_eq!(
                advance(WiredAction::AdoptMux, GateFacts { approved: false }),
                WiredAction::AbortCloseMux
            );
            assert_eq!(
                advance(WiredAction::OpenCsm, GateFacts { approved: false }),
                WiredAction::AbortCloseCsm
            );
            assert_eq!(
                advance(WiredAction::AttachVpn, GateFacts { approved: false }),
                WiredAction::AbortDetachVpn
            );
            let facts = TeardownFacts {
                stale: true,
                ncm_owned_locally: false,
                usb_owned_locally: true,
            };
            assert_eq!(
                catch_plan(facts),
                [
                    CatchAction::CloseCsm,
                    CatchAction::CloseMux,
                    CatchAction::DetachVpn
                ]
            );
            assert_eq!(
                finally_plan(facts),
                vec![
                    FinallyAction::TerminateWatchdog,
                    FinallyAction::CloseOwnedIfStale,
                    FinallyAction::CloseUsbSession
                ]
            );
        }
        #[test]
        fn saved_pair_rejection_retries_once_and_timeout_is_a_normal_terminal() {
            assert_eq!(
                carkit_error_action(true, CarKitRejection::InvalidHostId),
                CarKitErrorAction::RetryPairing
            );
            assert_eq!(
                carkit_error_action(false, CarKitRejection::InvalidHostId),
                CarKitErrorAction::Rethrow
            );
            assert_eq!(
                terminal_outcome(ControlTerminal::TimedOut),
                ControlOutcome::EndedNormally
            );
            assert_eq!(
                terminal_outcome(ControlTerminal::ChannelClosed),
                ControlOutcome::ChannelFailed
            );
        }
    }

    mod hotspot_recovery {
        use carplay_core::session::hotspot_recovery::{
            return_wait, Outage, OutageEvent, OutageSnapshot, Readiness,
        };
        #[test]
        fn confirmed_sample_fast_path_is_lost_after_any_address_change() {
            let mut state = Readiness::new(0, 1000);
            assert!(!state.sample(true, false, false, true));
            assert!(state.sample(true, true, true, true));
            state = Readiness::from_snapshot(state.snapshot());
            assert!(!state.sample(false, true, false, false));
            assert!(!state.sample(true, false, false, true));
            assert!(!state.sample(true, true, true, true));
            assert!(state.sample(true, true, true, true));
            assert!(state.expired(1000));
            assert_eq!(state.poll_millis(1000), 1);
        }
        #[test]
        fn outage_lifetime_and_wait_budget_preserve_clock_rollback() {
            let mut outage = Outage::from_snapshot(OutageSnapshot { marked_at: 0 });
            assert!(!outage.apply(OutageEvent::WithinBudget, 1, 10));
            outage.apply(OutageEvent::Mark, 0, 10);
            outage = Outage::from_snapshot(outage.snapshot());
            assert!(outage.apply(OutageEvent::WithinBudget, 0, 10));
            assert!(!outage.apply(OutageEvent::WithinBudget, 11, 10));
            outage.apply(OutageEvent::Clear, 0, 10);
            assert!(!outage.apply(OutageEvent::WithinBudget, 1, 10));
            assert_eq!(return_wait(i64::MAX, 1000, i64::MIN), 500);
        }
    }
    mod network_address {
        use carplay_core::session::network_address::*;
        #[test]
        fn typed_address_capabilities_keep_family_preference_and_bonjour_order() {
            let facts = [
                AddressFacts {
                    ipv6: true,
                    ipv6_link_local: true,
                    ..Default::default()
                },
                AddressFacts {
                    ipv4_usable: true,
                    ipv4: true,
                    ..Default::default()
                },
                AddressFacts {
                    ipv6: true,
                    ipv6_link_local: true,
                    ipv6_scoped: true,
                    ..Default::default()
                },
            ];
            assert_eq!(select_address(&facts, Selection::Default, false), Some(1));
            assert_eq!(
                select_address(&facts, Selection::PreferIpv6, false),
                Some(0)
            );
            assert_eq!(select_address(&facts, Selection::OnlyIpv6, true), Some(2));
            assert_eq!(select_address(&facts, Selection::Bonjour, false), Some(0));
            assert_eq!(
                address_readiness(true, &facts[..2]),
                Readiness::WaitForScopedIpv6
            );
            assert_eq!(address_readiness(true, &facts), Readiness::Ready);
            assert_eq!(family_flip(true, false), FlipGate::FamilyNotReachable);
            let deadline = AddressDeadline {
                started: i64::MAX - 2,
                deadline: (i64::MAX - 2).wrapping_add(1000),
            };
            assert_eq!(deadline.elapsed(deadline.deadline), 1000);
            assert_eq!(deadline.poll(deadline.started), 250);
        }
    }
    mod p2p_startup {
        use carplay_core::session::p2p_startup::*;
        fn input() -> PlanInput {
            PlanInput {
                station_frequency_mhz: 5200,
                prefer_compatible: false,
                preferred_frequency_mhz: Some(5745),
                channel: ChannelPreference::Automatic,
                band_requests: true,
                five_ghz: true,
            }
        }
        #[test]
        fn shared_radio_plan_deduplicates_and_defers_the_five_ghz_hop() {
            let plan = channel_plan(input());
            assert_eq!(
                plan.iter()
                    .map(|request| request.frequency_mhz)
                    .collect::<Vec<_>>(),
                vec![5200, 2437, 2412, 2462, 5180, 5745, 0]
            );
            assert_eq!(plan[0].mode, RequestMode::AlignedFiveGhz);
            assert_eq!(remembered_request(2413), None);
            let plan = channel_plan(PlanInput {
                channel: ChannelPreference::Fixed(36),
                five_ghz: false,
                ..input()
            });
            assert_eq!(
                plan,
                vec![Request {
                    mode: RequestMode::Manual,
                    frequency_mhz: 5180
                }]
            );
        }
        #[test]
        fn busy_retry_is_per_request_and_terminal_outcomes_never_advance() {
            let mut state = Startup::new(input());
            let first = state.current();
            assert_eq!(state.rejected(true, false), RejectionEffect::Retry);
            assert_eq!(state.current(), first);
            state = Startup::from_snapshot(state.snapshot());
            assert_eq!(state.rejected(true, true), RejectionEffect::PreserveFailure);
            assert_eq!(state.current(), first);
            assert_eq!(state.rejected(true, false), RejectionEffect::Retry);
            assert_ne!(state.current(), first);
            assert_eq!(state.compatibility(), CompatibilityEffect::RetryCompatible);
            assert_eq!(state.current().unwrap().mode, RequestMode::Compatible);
            assert_eq!(state.compatibility(), CompatibilityEffect::PreserveFailure);
        }
    }

    mod report_subscription {
        use carplay_core::session::report_subscription::{ReportKind, Subscription};
        #[test]
        fn location_attempt_and_vehicle_success_commits_keep_distinct_intervals() {
            let mut location = Subscription::new(ReportKind::Location);
            location.start(true);
            location.mark(123);
            assert!(!location.due(1_000_000_122));
            assert!(location.due(1_000_000_123));
            assert_eq!(location.timeout(5_000, 400_000_123), 600);
            assert!(location.first_sent());
            location = Subscription::from_snapshot(location.snapshot());
            assert!(!location.first_sent());
            location.stop();
            assert!(!location.active());
            assert_eq!(location.snapshot().last_report_at_nanos, 123);
            assert!(location.first_sent());
            let mut vehicle = Subscription::new(ReportKind::Vehicle);
            vehicle.start(true);
            assert_eq!(vehicle.snapshot().last_report_at_nanos, 0);
            vehicle.mark(123);
            assert!(!vehicle.due(30_000_000_122));
            assert!(vehicle.due(30_000_000_123));
            assert_eq!(vehicle.timeout(50_000, i64::MIN), 30_000);
        }
        #[test]
        fn snapshot_preserves_all_timestamp_bits_and_due_does_not_resample_active() {
            let mut state = Subscription::new(ReportKind::Location);
            state.start(true);
            state.mark(i64::MAX - 500_000_000);
            let mut state = Subscription::from_snapshot(state.snapshot());
            state.stop();
            assert!(state.due(i64::MIN + 500_000_000));
            assert_eq!(state.timeout(-4, 0), -4);
            for now in [i64::MIN, -1, 0, i64::MAX] {
                state.mark(now);
                assert_eq!(
                    Subscription::from_snapshot(state.snapshot())
                        .snapshot()
                        .last_report_at_nanos,
                    now
                );
            }
        }
    }

    mod playback {
        use carplay_core::protocols::iap2_body::encode_parameter_list;
        use carplay_core::session::playback::{
            auto_play_policy, AutoPlay, AutoPlayAction, AutoPlayEvent, AutoPlaySnapshot,
            GlanceSong, Navigation, NowPlaying, RendererPlayback,
        };
        fn update(group: u16, fields: &[(u16, Vec<u8>)]) -> Vec<u8> {
            encode_parameter_list(&[(group, encode_parameter_list(fields).unwrap())]).unwrap()
        }
        fn text(bytes: &[u8]) -> Option<Vec<u16>> {
            Some(String::from_utf8_lossy(bytes).encode_utf16().collect())
        }
        #[test]
        fn now_playing_preserves_malformed_fields_and_embedded_nuls() {
            let mut state = NowPlaying::default();
            assert!(state.accept(
                0x5001,
                &update(0, &[(1, b"song\0".to_vec()), (4, vec![0, 0, 0, 7])]),
                text
            ));
            assert!(!state.accept(
                0x5001,
                &update(
                    0,
                    &[(1, b"bad".to_vec()), (1, b"other\0".to_vec()), (4, vec![9])]
                ),
                text
            ));
            state = NowPlaying::from_snapshot(state.snapshot());
            assert_eq!(state.snapshot().duration_millis, Some(7));
            assert!(state.accept(0x5001, &update(0, &[(1, b"A\0B\0".to_vec())]), text));
            assert_eq!(state.snapshot().title, Some(vec![65, 0, 66]));
            assert!(state.clear(true));
            assert!(!state.clear(true));
        }
        #[test]
        fn glance_keeps_seeking_playback_and_blank_title_forgets_artist() {
            let mut glance = GlanceSong::default();
            let mut now = NowPlaying::default();
            let body = update(0, &[(1, b"song\0".to_vec()), (12, b"artist\0".to_vec())]);
            glance.accept(0x5001, &body, text);
            now.accept(0x5001, &body, text);
            let playing = update(1, &[(0, vec![3])]);
            glance.accept(0x5001, &playing, text);
            now.accept(0x5001, &playing, text);
            assert!(glance.snapshot().playing);
            assert!(!now.snapshot().playing);
            glance = GlanceSong::from_snapshot(glance.snapshot());
            glance.accept(
                0x5001,
                &update(0, &[(1, b"  \0".to_vec()), (12, b"ignored\0".to_vec())]),
                text,
            );
            assert_eq!(glance.snapshot().artist, None);
        }
        #[test]
        fn navigation_expiry_releases_activity_but_closed_renderer_cannot_return() {
            let mut state = Navigation::new();
            let first = state.open();
            let second = state.open();
            state.report_playback(RendererPlayback {
                id: first,
                stream: Some(14),
                now: 0,
                buffered: 500,
                tail: 900,
                priority: false,
            });
            state.report_playback(RendererPlayback {
                id: second,
                stream: None,
                now: 0,
                buffered: 0,
                tail: 900,
                priority: true,
            });
            assert!(state.activity(899).priority);
            assert!(!state.activity(900).priority);
            assert_eq!(state.activity(900).route, Some(14));
            state = Navigation::from_snapshot(state.state_snapshot());
            assert!(!state.activity(1400).active);
            assert!(state.contains(first));
            state.close(first);
            state.report_playback(RendererPlayback {
                id: first,
                stream: Some(14),
                now: 1400,
                buffered: 500,
                tail: 900,
                priority: false,
            });
            assert!(!state.activity(1400).active);
        }
        #[test]
        fn auto_play_waits_five_relative_deferrals_then_sends_or_gives_up() {
            let policy = auto_play_policy();
            assert_eq!(
                (
                    policy.maximum_checks,
                    policy.initial_millis,
                    policy.retry_millis
                ),
                (5, 3000, 2000)
            );
            let mut state = AutoPlay::from_snapshot(AutoPlaySnapshot {
                checks: 0,
                action: AutoPlayAction::Wait,
            });
            for check in 1..=5 {
                state.apply(AutoPlayEvent::BluetoothOn, true);
                assert_eq!(
                    state.snapshot(),
                    AutoPlaySnapshot {
                        checks: check,
                        action: AutoPlayAction::Wait
                    }
                );
            }
            let mut off = AutoPlay::from_snapshot(state.snapshot());
            off.apply(AutoPlayEvent::BluetoothOff, true);
            assert_eq!(off.snapshot().action, AutoPlayAction::Send);
            state.apply(AutoPlayEvent::BluetoothOn, true);
            assert_eq!(state.snapshot().action, AutoPlayAction::GiveUp);
            state = AutoPlay::from_snapshot(AutoPlaySnapshot {
                checks: i32::MAX,
                action: AutoPlayAction::Wait,
            });
            state.apply(AutoPlayEvent::BluetoothOn, true);
            assert_eq!(state.snapshot().checks, i32::MIN);
        }
        mod artwork_recovery {
            use carplay_core::session::playback::artwork_recovery::*;
            fn track() -> Metadata {
                Metadata::from_snapshot(MetadataSnapshot {
                    playing: true,
                    artwork_transfer_id: Some(1),
                    duration_millis: Some(180_000),
                    elapsed_millis: Some(40_000),
                    ..Default::default()
                })
            }
            #[test]
            fn recovery_spends_one_attempt_and_reentrant_pause_invalidates_the_token() {
                let mut state = Recovery::default();
                assert!(state.prepare_phase(RecoveryPhase::Schedule, 0, track(), false));
                assert!(state.complete_phase(Some(RecoveryPhase::Schedule), 0, true));
                let stale = state.generation();
                let mut paused = track().snapshot();
                paused.playing = false;
                assert!(!state.prepare_phase(
                    RecoveryPhase::Schedule,
                    0,
                    Metadata::from_snapshot(paused),
                    false
                ));
                assert!(!state.complete_phase(Some(RecoveryPhase::Begin), stale, true));
                assert_eq!(
                    state.events().collect::<Vec<_>>(),
                    vec![RecoveryEvent::Paused]
                );
                state = Recovery::from_snapshot(state.snapshot());
                assert_eq!(state.events().count(), 1);
                state.acknowledge_events();
                assert_eq!(state.events().count(), 0);
                assert!(state.prepare_phase(RecoveryPhase::Schedule, 0, track(), false));
                assert!(state.complete_phase(Some(RecoveryPhase::Schedule), 0, true));
                let token = state.generation();
                assert!(state.prepare_phase(RecoveryPhase::Begin, token, track(), false));
                assert!(state.complete_phase(Some(RecoveryPhase::Begin), token, true));
                assert!(state.prepare_phase(RecoveryPhase::Send, token, track(), false));
                assert!(state.complete_phase(Some(RecoveryPhase::Send), token, true));
                state.finished(token);
                assert!(!state.prepare_phase(RecoveryPhase::Schedule, 0, track(), false));
                let mut next = track().snapshot();
                next.elapsed_millis = Some(1_000);
                assert!(state.prepare_phase(
                    RecoveryPhase::Schedule,
                    0,
                    Metadata::from_snapshot(next),
                    false
                ));
            }
            #[test]
            fn color_suppression_and_generation_wrapping_survive_snapshot_restore() {
                let mut snapshot = Recovery::default().snapshot();
                snapshot.generation = i64::MAX;
                let mut state = Recovery::from_snapshot(snapshot);
                assert!(state.prepare_phase(RecoveryPhase::Schedule, 0, track(), false));
                assert!(state.complete_phase(Some(RecoveryPhase::Schedule), 0, true));
                assert_eq!(state.generation(), i64::MIN);
                assert!(!state.prepare_phase(RecoveryPhase::Begin, i64::MIN, track(), true));
                assert!(!state.scheduled());
                assert_eq!(
                    state.events().collect::<Vec<_>>(),
                    vec![RecoveryEvent::ColorAvailable]
                );
                assert_eq!(
                    Recovery::from_snapshot(state.snapshot()).snapshot(),
                    state.snapshot()
                );
            }
        }
        mod publication {
            use carplay_core::session::playback::artwork_recovery::{Metadata, MetadataSnapshot};
            use carplay_core::session::playback::publication::*;
            fn decision(plan: PublicationPlan) -> (bool, bool, bool) {
                (plan.acquire, plan.publish, plan.playing())
            }
            #[test]
            fn publication_only_commits_after_success_and_transfer_ids_do_not_republish() {
                let normal = PublicationHold::Normal;
                let mut state = Publication::default();
                let mut info = MetadataSnapshot {
                    playing: true,
                    artwork_transfer_id: Some(1),
                    ..Default::default()
                };
                let plan = |state: &Publication,
                            info: &MetadataSnapshot,
                            artwork: Option<&[u16]>,
                            selected| {
                    decision(state.plan(
                        &Metadata::from_snapshot(info.clone()),
                        artwork,
                        selected,
                        normal,
                    ))
                };
                assert_eq!(plan(&state, &info, None, false), (true, true, true));
                assert_eq!(plan(&state, &info, None, false), (true, true, true));
                state.commit(Metadata::from_snapshot(info.clone()), None);
                info.artwork_transfer_id = Some(2);
                assert_eq!(plan(&state, &info, None, false), (false, false, true));
                assert_eq!(plan(&state, &info, None, true), (true, false, true));
                let artwork = vec![0xd800, 0, 65];
                assert!(plan(&state, &info, Some(&artwork), false).1);
                state.commit(Metadata::from_snapshot(info.clone()), Some(artwork.clone()));
                state = Publication::from_snapshot(state.snapshot());
                assert!(!plan(&state, &info, Some(&artwork), false).1);
                info.elapsed_millis = Some(i64::MIN);
                assert!(plan(&state, &info, Some(&artwork), false).1);
            }
            #[test]
            fn hold_masks_playing_and_only_selection_acquires() {
                let info = MetadataSnapshot {
                    playing: true,
                    source_app: Some("music".encode_utf16().collect()),
                    ..Default::default()
                };
                let mut state = Publication::default();
                let held = state.plan(
                    &Metadata::from_snapshot(info.clone()),
                    None,
                    false,
                    PublicationHold::Hold,
                );
                let mut masked = info.clone();
                masked.playing = false;
                assert_eq!(held.metadata.snapshot(), masked);
                assert_eq!(decision(held.clone()), (false, true, false));
                state.commit(held.metadata, None);
                assert_eq!(
                    decision(state.plan(
                        &Metadata::from_snapshot(info.clone()),
                        None,
                        true,
                        PublicationHold::Hold
                    )),
                    (true, false, false)
                );
                assert_eq!(
                    decision(state.plan(
                        &Metadata::from_snapshot(info),
                        None,
                        false,
                        PublicationHold::Normal
                    )),
                    (true, true, true)
                );
            }
        }

        mod artwork_queue {
            use carplay_core::session::playback::artwork_queue::*;
            #[test]
            fn sha256_is_content_identity_and_pending_requests_are_bounded() {
                assert_eq!(
                    content_hash(b"abc").bytes(),
                    &[
                        0xba, 0x78, 0x16, 0xbf, 0x8f, 0x01, 0xcf, 0xea, 0x41, 0x41, 0x40, 0xde,
                        0x5d, 0xae, 0x22, 0x23, 0xb0, 0x03, 0x61, 0xa3, 0x96, 0x17, 0x7a, 0x9c,
                        0xb4, 0x10, 0xff, 0x61, 0xf2, 0x00, 0x15, 0xad
                    ]
                );
                let mut state = ArtworkQueue::default();
                let ArtworkEffect::Activated { session } = state.apply(ArtworkEvent::Activate)
                else {
                    panic!("activation");
                };
                for transfer_id in 0..5 {
                    state.apply(ArtworkEvent::Enqueue {
                        session,
                        transfer_id,
                        hash: content_hash(&[transfer_id]),
                    });
                }
                assert_eq!(state.retention().pending_versions, vec![2, 3, 4, 5]);
                state = ArtworkQueue::from_snapshot(state.state_snapshot());
                assert_eq!(
                    state.apply(ArtworkEvent::TakeRequest),
                    ArtworkEffect::Decode {
                        session,
                        transfer_id: 1,
                        version: 2
                    }
                );
                state.apply(ArtworkEvent::Complete {
                    version: 2,
                    decoded: true,
                });
                state.apply(ArtworkEvent::Enqueue {
                    session,
                    transfer_id: 7,
                    hash: content_hash(&[1]),
                });
                assert_eq!(state.retention().cached_images, vec![2]);
                assert_eq!(
                    state.apply(ArtworkEvent::TakeReady),
                    ArtworkEffect::Ready {
                        transfer_id: 1,
                        version: 2,
                        image: Some(2)
                    }
                );
                assert_eq!(
                    state.apply(ArtworkEvent::TakeReady),
                    ArtworkEffect::Ready {
                        transfer_id: 7,
                        version: 6,
                        image: Some(2)
                    }
                );
            }
            #[test]
            fn stale_completion_is_consumed_and_decode_failure_never_enters_the_cache() {
                let mut state = ArtworkQueue::default();
                let ArtworkEffect::Activated { session } = state.apply(ArtworkEvent::Activate)
                else {
                    panic!("activation");
                };
                state.apply(ArtworkEvent::Enqueue {
                    session,
                    transfer_id: 4,
                    hash: content_hash(b"one"),
                });
                state.apply(ArtworkEvent::TakeRequest);
                state.apply(ArtworkEvent::Enqueue {
                    session,
                    transfer_id: 4,
                    hash: content_hash(b"two"),
                });
                assert_eq!(
                    state.apply(ArtworkEvent::Complete {
                        version: 1,
                        decoded: true
                    }),
                    ArtworkEffect::None
                );
                assert_eq!(
                    state.apply(ArtworkEvent::Current {
                        session,
                        transfer_id: 4,
                        version: 1
                    }),
                    ArtworkEffect::Current(false)
                );
                state.apply(ArtworkEvent::TakeRequest);
                assert_eq!(
                    state.apply(ArtworkEvent::Complete {
                        version: 2,
                        decoded: false
                    }),
                    ArtworkEffect::Completed {
                        disposition: Completion::Failed,
                        image: None
                    }
                );
                assert!(state.retention().cached_images.is_empty());
                assert_eq!(
                    state.apply(ArtworkEvent::TakeReady),
                    ArtworkEffect::Ready {
                        transfer_id: 4,
                        version: 2,
                        image: None
                    }
                );
                state.apply(ArtworkEvent::Enqueue {
                    session,
                    transfer_id: 4,
                    hash: content_hash(b"three"),
                });
                state.apply(ArtworkEvent::TakeRequest);
                state.apply(ArtworkEvent::Activate);
                assert_eq!(
                    state.apply(ArtworkEvent::Complete {
                        version: 3,
                        decoded: true
                    }),
                    ArtworkEffect::None
                );
            }
            #[test]
            fn cache_eviction_preserves_four_live_images_and_wrapping_versions() {
                let mut state = ArtworkQueue::default();
                let ArtworkEffect::Activated { session } = state.apply(ArtworkEvent::Activate)
                else {
                    panic!("activation");
                };
                for transfer_id in 0..5 {
                    state.apply(ArtworkEvent::Enqueue {
                        session,
                        transfer_id,
                        hash: content_hash(&[transfer_id]),
                    });
                    let ArtworkEffect::Decode { version, .. } =
                        state.apply(ArtworkEvent::TakeRequest)
                    else {
                        panic!("decode");
                    };
                    state.apply(ArtworkEvent::Complete {
                        version,
                        decoded: true,
                    });
                }
                assert_eq!(state.retention().cached_images, vec![2, 3, 4, 5]);
                assert_eq!(state.retention().ready.len(), 4);
                let mut snapshot = state.state_snapshot();
                snapshot.session = i64::MAX;
                snapshot.version = i64::MAX;
                state = ArtworkQueue::from_snapshot(snapshot);
                assert_eq!(
                    state.apply(ArtworkEvent::Activate),
                    ArtworkEffect::Activated { session: i64::MIN }
                );
                assert_eq!(
                    state.apply(ArtworkEvent::Enqueue {
                        session: i64::MIN,
                        transfer_id: 255,
                        hash: content_hash(b"last")
                    }),
                    ArtworkEffect::Queued { version: i64::MIN }
                );
                assert_eq!(
                    state.apply(ArtworkEvent::Current {
                        session: i64::MIN,
                        transfer_id: 255,
                        version: i64::MIN
                    }),
                    ArtworkEffect::Current(true)
                );
            }
        }
    }
}
