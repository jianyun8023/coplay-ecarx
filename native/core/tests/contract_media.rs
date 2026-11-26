mod media {
    struct TestClock;
    impl carplay_core::media::stats::Clock for TestClock {
        fn now_ns(&self) -> i64 {
            100
        }
        fn thread_cpu_ns(&self) -> i64 {
            -1
        }
    }

    fn packet_from(
        pool: &std::sync::Arc<carplay_core::media::packet::Pool>,
        bytes: &[u8],
    ) -> Box<carplay_core::media::packet::Packet> {
        let mut writer = pool.writer(bytes.len());
        unsafe {
            std::ptr::copy_nonoverlapping(
                bytes.as_ptr(),
                writer.spare_capacity_mut().as_mut_ptr().cast::<u8>(),
                bytes.len(),
            );
            writer.finish(bytes.len()).unwrap()
        }
    }

    mod video {
        mod receiver {
            use crate::media::{packet_from, TestClock};
            use carplay_core::media::packet::{self, Pool};
            use carplay_core::media::stats::{ReceiveStats, SESSION_REPORT_INTERVAL_NS};
            use carplay_core::media::video::receiver::{
                body_size, Event, FrameProperties, ReceiveError, Receiver, HEADER_LEN,
            };
            use carplay_core::protocols::crypto::{counter_nonce, StreamKey};

            #[test]
            fn configuration_borrows_and_authenticated_frames_transfer_one_reference() {
                let key = StreamKey::new(&[7; 32]).unwrap();
                let mut receiver = Receiver::new(StreamKey::new(&[7; 32]).unwrap());
                let pool = Pool::new();
                let mut stats =
                    ReceiveStats::new("video".into(), SESSION_REPORT_INTERVAL_NS, TestClock);
                let mut events = Vec::new();
                for (opcode, counter, corrupt) in [
                    (1, 0, false),
                    (0, 0, false),
                    (1, 1, false),
                    (0, 1, true),
                    (0, 1, false),
                ] {
                    let plain = if opcode == 1 {
                        vec![1, 2]
                    } else {
                        vec![0, 0, 0, 2, 0x65, 1]
                    };
                    let mut header = [0; HEADER_LEN];
                    header[4] = opcode;
                    header[..4].copy_from_slice(
                        &((plain.len() + if opcode == 0 { 16 } else { 0 }) as u32).to_le_bytes(),
                    );
                    let mut wire = if opcode == 1 {
                        plain
                    } else {
                        key.seal(counter_nonce(counter), &header, &plain).unwrap()
                    };
                    if corrupt {
                        wire[0] ^= 1;
                    }
                    assert_eq!(body_size(&header), Some(wire.len()));
                    let packet = packet_from(&pool, &wire);
                    let address = packet.bytes().as_ptr();
                    let result =
                        receiver.process(&header, packet, &mut stats, |event| match event {
                            Event::Receiving => events.push("receiving"),
                            Event::Log { .. } => events.push("log"),
                            Event::Configuration(bytes) => {
                                assert_eq!(bytes.as_ptr(), address);
                                assert_eq!(bytes, [1, 2]);
                                assert_eq!(pool.outstanding(), 1);
                                events.push("config");
                            }
                            Event::Frame {
                                handle,
                                size,
                                properties,
                                ..
                            } => {
                                assert_eq!(size, 6);
                                assert_eq!(
                                    properties,
                                    FrameProperties {
                                        annex_b: true,
                                        avc_random_access: true,
                                        hevc_random_access: false
                                    }
                                );
                                unsafe {
                                    assert_eq!(packet::bytes(&handle).as_ptr(), address);
                                    assert_eq!(packet::bytes(&handle), [0, 0, 0, 1, 0x65, 1]);
                                    packet::release(handle);
                                }
                                events.push("frame");
                            }
                        });
                    assert_eq!(
                        result,
                        if corrupt {
                            Err(ReceiveError::Authentication)
                        } else {
                            Ok(())
                        }
                    );
                    assert_eq!(pool.outstanding(), 0);
                }
                assert_eq!(
                    events,
                    ["config", "receiving", "log", "frame", "config", "frame"]
                );
                let mut oversized = [0; HEADER_LEN];
                oversized[..4].copy_from_slice(&(8 * 1024 * 1024u32 + 1).to_le_bytes());
                assert!(body_size(&oversized).is_none());
            }
        }

        mod codec_actions {
            use crate::media::packet_from;
            use carplay_core::media::packet::{self, PacketHandle, Pool};
            use carplay_core::media::video::codec_actions::{execute, Action, CodecIo, FeedResult};
            use carplay_core::media::video::vpipe::{Counters, EventKind, State};

            struct Codec {
                oversized: bool,
                calls: Vec<&'static str>,
            }
            impl CodecIo for Codec {
                fn feed(
                    &mut self,
                    _: usize,
                    handle: PacketHandle,
                    size: usize,
                    _: i64,
                ) -> Result<FeedResult, String> {
                    assert_eq!(unsafe { packet::bytes(&handle) }.len(), size);
                    self.calls.push("feed");
                    if self.oversized {
                        Ok(FeedResult::Oversized)
                    } else {
                        Err("queue failed".into())
                    }
                }
                fn output(&mut self, _: usize, render: bool) -> Result<(), String> {
                    assert!(render);
                    self.calls.push("render");
                    Ok(())
                }
                fn rendered(&mut self) {
                    self.calls.push("observed");
                }
                fn release_packet(&mut self, handle: PacketHandle) {
                    self.calls.push("release");
                    unsafe {
                        packet::release(handle);
                    }
                }
            }

            #[test]
            fn actual_render_precedes_failure_and_all_transferred_packets_are_released() {
                for oversized in [false, true] {
                    let pool = Pool::new();
                    let counters = Counters::default();
                    let mut state = State::new(false, false);
                    state.decoder_started(|| 100);
                    state.sample_next_frame();
                    let mut codec = Codec {
                        oversized,
                        calls: Vec::new(),
                    };
                    let actions = vec![
                        Action::Render {
                            index: 1,
                            bytes: 42,
                        },
                        Action::Feed {
                            index: 2,
                            handle: packet_from(&pool, &[1, 2]).into_handle(),
                            size: 2,
                            presentation_us: 1,
                        },
                        Action::Feed {
                            index: 3,
                            handle: packet_from(&pool, &[3, 4]).into_handle(),
                            size: 2,
                            presentation_us: 2,
                        },
                        Action::Drop { index: 4 },
                    ];
                    let outcome = execute(&mut codec, actions);
                    assert_eq!(
                        codec.calls,
                        ["render", "observed", "feed", "release", "release"]
                    );
                    assert_eq!(pool.outstanding(), 0);
                    assert_eq!(counters.snapshot().rendered, 0);
                    let mut events = Vec::new();
                    state.commit(true, &counters, outcome, Some(765), || 1000, &mut events);
                    assert!(matches!(events[0].kind, EventKind::FrameSample));
                    let sample = events[0].sample.as_ref().unwrap();
                    assert_eq!((sample.sampled_at, sample.decoder_epoch), (765, 1));
                    assert!(matches!(events[1].kind, EventKind::FirstFrame));
                    assert_eq!(counters.snapshot().rendered, 1);
                    let stats = state.take_stats().0;
                    assert_eq!(stats.rendered, 1);
                    assert_eq!(stats.codec_errors, if oversized { 0 } else { 1 });
                    assert_eq!(stats.recoveries, if oversized { 1 } else { 0 });
                }
            }
        }

        mod vpipe {
            use crate::media::packet_from;
            use carplay_core::media::packet::{self, PacketHandle, Pool};
            use carplay_core::media::video::codec_actions::{execute, Action, CodecIo, FeedResult};
            use carplay_core::media::video::receiver::FrameProperties;
            use carplay_core::media::video::vpipe::{Counters, Frame, ReleaseReason, Route, State};
            use std::cell::Cell;
            use std::sync::Arc;

            #[test]
            #[allow(clippy::arc_with_non_send_sync)]
            fn route_fallback_mirrors_and_disconnect_keep_reference_ownership() {
                let pool = Pool::new();
                let route = Route::new();
                let target = Arc::new(Cell::new(0));
                let handle = packet_from(&pool, &[1, 2]).into_handle();
                assert!(!unsafe { route.deliver(handle, |_: &Cell<i32>, _| panic!("fallback")) });
                route.set_targets(Some(vec![target.clone(), target.clone()]));
                assert_eq!(Arc::strong_count(&target), 3);
                assert!(unsafe {
                    route.deliver(handle, |target, packet| {
                        target.set(target.get() + 1);
                        packet::release(packet);
                    })
                });
                assert_eq!(target.get(), 2);
                assert_eq!(pool.outstanding(), 0);
                route.set_targets(Some(Vec::new()));
                assert_eq!(Arc::strong_count(&target), 1);
                assert!(unsafe {
                    route.deliver(packet_from(&pool, &[1]).into_handle(), |_, _| {
                        panic!("disconnected")
                    })
                });
                assert_eq!(pool.outstanding(), 0);
            }

            #[test]
            fn newer_configuration_survives_old_failure_and_batch_pts_stay_distinct() {
                struct Codec(Vec<i64>);
                impl CodecIo for Codec {
                    fn feed(
                        &mut self,
                        _: usize,
                        _: PacketHandle,
                        _: usize,
                        pts: i64,
                    ) -> Result<FeedResult, String> {
                        self.0.push(pts);
                        Ok(FeedResult::Queued)
                    }
                    fn output(&mut self, _: usize, _: bool) -> Result<(), String> {
                        panic!("input only")
                    }
                    fn release_packet(&mut self, handle: PacketHandle) {
                        unsafe {
                            packet::release(handle);
                        }
                    }
                }
                let pool = Pool::new();
                let counters = Counters::default();
                let mut state = State::new(false, false);
                let mut events = Vec::new();
                state.set_accepting(true, false, || 100);
                state.hold(true, false, &mut events);
                state.hold(true, false, &mut events);
                unsafe {
                    state.submit(
                        false,
                        &counters,
                        Frame {
                            handle: packet_from(&pool, &[0, 0, 0, 1, 0x26, 1]).into_handle(),
                            size: 6,
                            properties: FrameProperties {
                                annex_b: true,
                                hevc_random_access: true,
                                ..FrameProperties::default()
                            },
                            received_ns: 100,
                        },
                        &mut events,
                    );
                }
                state.start_failed();
                assert!(!state.released(ReleaseReason::FailedConfiguration { held: 1 }));
                assert_eq!(pool.outstanding(), 1);
                assert!(!state.hold(false, false, &mut events));
                state.select_codec(true);
                state.decoder_started(|| 200);
                assert!(state.hold(false, true, &mut events));
                unsafe {
                    state.submit(
                        true,
                        &counters,
                        Frame {
                            handle: packet_from(&pool, &[0, 0, 0, 1, 0x26, 1]).into_handle(),
                            size: 6,
                            properties: FrameProperties {
                                annex_b: true,
                                hevc_random_access: true,
                                ..FrameProperties::default()
                            },
                            received_ns: 200,
                        },
                        &mut events,
                    );
                }
                state.input_available(3);
                state.input_available(4);
                let plan = state.plan(true, &counters, 1000);
                assert!(plan
                    .actions
                    .iter()
                    .all(|action| matches!(action, Action::Feed { .. })));
                let mut codec = Codec(Vec::new());
                let result = execute(&mut codec, plan.actions);
                assert_eq!(codec.0.len(), 2);
                assert!(codec.0[1] > codec.0[0]);
                state.commit(
                    true,
                    &counters,
                    result,
                    None,
                    || panic!("no recovery"),
                    &mut events,
                );
                assert_eq!(pool.outstanding(), 0);
                state.destroy();
                assert!(state.destroyed());
                assert!(!unsafe {
                    state.submit(
                        false,
                        &counters,
                        Frame {
                            handle: packet_from(&pool, &[1]).into_handle(),
                            size: 1,
                            properties: FrameProperties::default(),
                            received_ns: 300,
                        },
                        &mut events,
                    )
                });
                assert_eq!(pool.outstanding(), 0);
            }
        }

        mod selection {
            use carplay_core::media::video::selection::configuration::*;
            use carplay_core::media::video::selection::{
                probe, probe_due, retry_attempt, retry_commit, select_decoder, software_name,
                DecoderCapabilities,
            };

            #[test]
            fn round_skips_exhausted_hardware_and_commits_only_successful_attempts() {
                let mut state = configuration_create(60, false);
                configuration_begin(
                    &mut state,
                    60,
                    RoundCapabilities {
                        fallback_available: true,
                        fallback_software: true,
                    },
                    28,
                );
                assert_eq!(
                    round_next(&mut state),
                    Some(Attempt {
                        decoder: DecoderChoice::Primary,
                        tuned: true,
                        operating_rate: 60
                    })
                );
                assert_eq!(round_result(&mut state, false), RoundResult::Failed);
                assert!(!state.succeeded);
                configure_event(&mut state, ConfigurationEvent::HardwareFailed(true));
                assert_eq!(
                    round_next(&mut state),
                    Some(Attempt {
                        decoder: DecoderChoice::Fallback,
                        tuned: false,
                        operating_rate: 0
                    })
                );
                assert_eq!(
                    round_result(&mut state, true),
                    RoundResult::OperatingRateRemoved
                );
                assert!(round_next(&mut state).is_none());
                configuration_begin(
                    &mut state,
                    0,
                    RoundCapabilities {
                        fallback_available: true,
                        fallback_software: true,
                    },
                    28,
                );
                assert_eq!(
                    round_next(&mut state).unwrap().decoder,
                    DecoderChoice::Primary
                );
                assert_eq!(
                    round_next(&mut state).unwrap().decoder,
                    DecoderChoice::Primary
                );
                assert!(round_next(&mut state).is_none());
            }

            #[test]
            fn vendor_rejection_render_fact_and_probe_backoff_remain_independent() {
                let mut state = configuration_create(60, false);
                let name = name_capabilities(
                    &"omx.qcom.video.decoder.avc"
                        .encode_utf16()
                        .collect::<Vec<_>>(),
                );
                assert_eq!(
                    format_options(&state, true, true, 30, true, name),
                    FormatOptions {
                        low_latency: true,
                        vendor_parameters: true
                    }
                );
                configure_event(&mut state, ConfigurationEvent::VendorAccepted(true));
                assert_eq!(
                    configure_event(&mut state, ConfigurationEvent::RuntimeVendorRejected),
                    ConfigurationEffect::VendorRejected
                );
                assert_eq!(
                    configure_event(&mut state, ConfigurationEvent::RuntimeVendorRejected),
                    ConfigurationEffect::None
                );
                assert!(!format_options(&state, true, true, 30, true, name).vendor_parameters);
                assert_eq!(
                    configure_event(&mut state, ConfigurationEvent::DisableOperatingRate),
                    ConfigurationEffect::DisabledOperatingRate { previous: 60 }
                );
                configure_event(&mut state, ConfigurationEvent::ActiveRate(30));
                assert_eq!(
                    configure_event(
                        &mut state,
                        ConfigurationEvent::FailureBeforeFirstFrame { codec_failed: true }
                    ),
                    ConfigurationEffect::RetryWithoutOperatingRate
                );
                configure_event(&mut state, ConfigurationEvent::Rendered);
                assert_eq!(
                    configure_event(
                        &mut state,
                        ConfigurationEvent::FailureBeforeFirstFrame { codec_failed: true }
                    ),
                    ConfigurationEffect::None
                );
                for expected in [4000, 8000, 16000, 30000, 30000] {
                    configure_event(&mut state, ConfigurationEvent::ProbeFailed);
                    assert_eq!(state.probe_interval_ms, expected);
                }
                assert!(matches!(
                    software_outcome(&mut state, true, false, false, true),
                    SoftwareOutcome::ResetProbeInterval
                ));
                assert_eq!(state.probe_interval_ms, 2000);
                assert!(matches!(
                    software_outcome(&mut state, true, true, false, false),
                    SoftwareOutcome::ProbeHardware
                ));
            }

            #[test]
            fn decoder_capabilities_alias_exception_and_retry_commit_are_public() {
                let aliases = [
                    DecoderCapabilities {
                        software: false,
                        alias: true,
                    },
                    DecoderCapabilities {
                        software: true,
                        alias: true,
                    },
                ];
                assert_eq!(select_decoder(&aliases, true), -1);
                assert_eq!(default_decoder(&aliases, true, true), 1);
                assert!(software_name(
                    &"c2.android.avc.decoder".encode_utf16().collect::<Vec<_>>()
                ));
                assert_eq!(probe(i64::MAX, 1, false).deadline_ns, i64::MIN + 999_999);
                assert!(probe_due(5, 5));
                let mut token = 0;
                assert_eq!(retry_attempt(token, 3), 1);
                assert_eq!(retry_attempt(token, 3), 1);
                assert_eq!(retry_commit(&mut token), 0);
                assert_eq!(retry_attempt(token, 3), 2);
                assert_eq!(worker_wait(true, i64::MAX - 100, i64::MIN + 100), 5);
                assert_eq!(operating_rate(110, false, 30), 30);
                assert!(!prefers_software(28, true, true));
            }
        }

        mod codec {
            use carplay_core::media::video::codec::{
                avc_parameter_sets, config, hevc_csd, Codec, ConfigurationLayout,
            };

            #[test]
            fn configuration_layout_and_parameter_sets_preserve_protocol_prefixes() {
                assert_eq!(
                    config(b"1234hvcCdataavcC"),
                    ConfigurationLayout {
                        codec: Codec::Hevc,
                        offset: 8
                    }
                );
                assert_eq!(
                    config(&[1, 100, 0, 31, 255, 225, 0, 1, 103]),
                    ConfigurationLayout {
                        codec: Codec::Avc,
                        offset: 0
                    }
                );
                assert_eq!(config(b"avcC").codec, Codec::Hevc);
                assert_eq!(
                    avc_parameter_sets(&[1, 0, 0, 0, 0, 1, 0, 2, 0x67, 1, 1, 0, 1, 0x68]),
                    [vec![0x67, 1], vec![0x68]]
                );
                assert_eq!(
                    avc_parameter_sets(&[1, 0, 0, 0, 0, 1, 0, 2, 0x67, 1]),
                    [vec![], vec![]]
                );
                let mut h = vec![0; 23];
                h[0] = 1;
                h[22] = 1;
                h.extend([32, 0, 2, 0, 2, 0x40, 1, 0, 0]);
                assert_eq!(hevc_csd(&h), [0, 0, 0, 1, 0x40, 1, 0, 0, 0, 1]);
                h.pop();
                assert!(hevc_csd(&h).is_empty());
            }
        }

        mod flow {
            use carplay_core::media::video::codec::Codec;
            use carplay_core::media::video::flow::{
                input_step, InputAction, InputEvent, InputSnapshot, ReferenceChain, RememberResult,
            };

            #[test]
            fn remembered_configuration_moves_original_bytes_and_reports_duplicates_once() {
                let mut memory = carplay_core::media::video::vpipe::State::new(false, false);
                assert!(memory.last_configuration().is_none());
                let bytes = vec![1, 2, 3];
                let address = bytes.as_ptr();
                assert_eq!(
                    memory.remember_configuration(Codec::Avc, bytes, false),
                    RememberResult::Changed
                );
                assert_eq!(memory.last_configuration().unwrap().data.as_ptr(), address);
                assert_eq!(
                    memory.remember_configuration(Codec::Avc, vec![1, 2, 3], true),
                    RememberResult::Duplicate
                );
                assert_eq!(
                    memory.remember_configuration(Codec::Avc, vec![1, 2, 3], true),
                    RememberResult::AlreadyReported
                );
                assert_eq!(memory.last_configuration().unwrap().data.as_ptr(), address);
                assert_eq!(
                    memory.remember_configuration(Codec::Hevc, vec![1, 2, 3], true),
                    RememberResult::Changed
                );
                assert_eq!(memory.last_configuration().unwrap().codec, Codec::Hevc);
            }

            #[test]
            fn input_policy_preserves_order_late_success_and_wrapping_timeout() {
                let mut state = InputSnapshot {
                    action: InputAction::CheckRunning,
                    index: -1,
                    start_ns: i64::MAX - 2,
                    timeout_ns: 5,
                };
                assert_eq!(
                    input_step(&mut state, InputEvent::Poll),
                    InputAction::CheckRunning
                );
                assert_eq!(
                    input_step(&mut state, InputEvent::Running(true)),
                    InputAction::Drain
                );
                assert_eq!(
                    input_step(&mut state, InputEvent::Drained),
                    InputAction::Dequeue
                );
                assert_eq!(
                    input_step(&mut state, InputEvent::Dequeued(-1)),
                    InputAction::ReadClock
                );
                assert_eq!(
                    input_step(&mut state, InputEvent::Clock(i64::MIN + 2)),
                    InputAction::Done
                );
                assert_eq!(state.index, -1);
                assert_eq!(
                    input_step(&mut state, InputEvent::Dequeued(4)),
                    InputAction::Done
                );
                assert_eq!(state.index, 4);
                let mut chain = ReferenceChain::default();
                assert!(!chain.accepts(false));
                assert!(chain.accepts(true));
                assert!(chain.needs_keyframe());
                chain.queued();
                assert!(chain.accepts(false));
                chain.reset();
                assert!(!chain.accepts(false));
            }
        }

        mod pacing {
            use carplay_core::media::video::pacing::{BacklogRecovery, BacklogSnapshot};

            #[test]
            fn snapshot_restores_episode_growth_and_preserves_startup_on_reset() {
                let mut owner = BacklogRecovery::default();
                assert!(!owner.observe(1_000_000_000, 700_000_000, 5, Some(850_000_000)));
                let snapshot = owner.snapshot();
                let mut restored = BacklogRecovery::from_snapshot(snapshot);
                assert!(restored.observe(1_800_000_000, 1_500_000_000, 10, Some(1_700_000_000)));
                assert_eq!(restored.snapshot(), BacklogSnapshot::default());
                owner.decoder_started(i64::MAX);
                let mut restored = BacklogRecovery::from_snapshot(owner.snapshot());
                restored.reset();
                assert_eq!(
                    restored.snapshot().startup_ends_ns,
                    Some(i64::MIN + 2_999_999_999)
                );
                restored.decoder_started(2_000_000_000);
                assert!(!restored.observe(2_100_000_000, 0, 50, Some(2_000_000_000)));
            }
        }
    }

    mod health {
        use carplay_core::media::health::{
            step, AudioPrevious, AudioSample, HealthEvent, HealthSnapshot, Phase, VideoSample,
        };

        #[test]
        fn cumulative_audio_track_reset_and_final_worker_preserve_report_budget() {
            let mut state = HealthSnapshot::default();
            let mut previous = AudioPrevious::default();
            step(&mut state, &mut previous, HealthEvent::WorkerStarted, 100);
            step(&mut state, &mut previous, HealthEvent::WorkerStarted, 100);
            let sample = AudioSample {
                audio_rx: 10,
                underruns: 5,
                decoder_drops: 4,
                rebuffers: 1,
                ..AudioSample::default()
            };
            assert!(step(&mut state, &mut previous, HealthEvent::Audio(sample), 200).is_some());
            assert!(step(&mut state, &mut previous, HealthEvent::Audio(sample), 300).is_none());
            step(&mut state, &mut previous, HealthEvent::TrackChanged, 0);
            assert_eq!(
                previous,
                AudioPrevious {
                    underruns: 0,
                    decoder_drops: 4,
                    rebuffers: 1
                }
            );
            assert!(step(
                &mut state,
                &mut previous,
                HealthEvent::Audio(AudioSample {
                    underruns: 8,
                    ended: true,
                    ..sample
                }),
                400
            )
            .is_none());
            assert_eq!(
                (state.underruns, state.decoder_drops, state.audio_ended),
                (13, 4, 1)
            );
            assert!(step(&mut state, &mut previous, HealthEvent::Close, 500)
                .unwrap()
                .contains("final=false"));
            let line = step(
                &mut state,
                &mut previous,
                HealthEvent::Video(VideoSample {
                    rx: 2,
                    rendered: 1,
                    ended: true,
                    ..VideoSample::default()
                }),
                501,
            )
            .unwrap();
            assert!(line.contains("videoRx=2 videoRendered=1"));
            assert_eq!(state.phase, Phase::Final);
            let snapshot = state;
            assert!(step(&mut state, &mut previous, HealthEvent::WorkerStarted, 600).is_none());
            assert!(step(&mut state, &mut previous, HealthEvent::Summary, 600)
                .unwrap()
                .contains("final=true"));
            assert_eq!(state, snapshot);
        }
    }

    mod output_lease {
        use carplay_core::media::output_lease::{acquire, release, OutputKind};

        #[test]
        fn shared_identity_is_idempotent_isolated_and_only_last_holder_can_stop() {
            let epoch = 9001;
            for kind in [
                OutputKind::Audio,
                OutputKind::Microphone,
                OutputKind::Screen,
            ] {
                acquire(epoch, 1, kind, 100, "media".into());
                acquire(epoch, 1, kind, 100, "media".into());
                acquire(epoch, 2, kind, 100, "media".into());
                assert!(release(epoch + 1, 1, kind, 100, "media".into()));
                assert!(release(epoch, 1, kind, 100, "telephony".into()));
                assert!(!release(epoch, 3, kind, 100, "media".into()));
                assert!(!release(epoch, 1, kind, 100, "media".into()));
                assert!(release(epoch, 2, kind, 100, "media".into()));
                assert!(release(epoch, 2, kind, 100, "media".into()));
            }
        }
    }

    mod audio {
        mod receiver {
            use crate::media::{packet_from, TestClock};
            use carplay_core::media::audio::receiver::{Event, LogLevel, Receiver, WireStatus};
            use carplay_core::media::audio::route::AudioRoute;
            use carplay_core::media::packet::{self, Pool};
            use carplay_core::media::stats::{ReceiveStats, SESSION_REPORT_INTERVAL_NS};
            use carplay_core::protocols::crypto::StreamKey;

            #[test]
            fn authenticated_delivery_is_in_place_and_started_callback_can_retire_route() {
                let key = StreamKey::new(&[7; 32]).unwrap();
                let pool = Pool::new();
                let mut header = [0u8; 12];
                header[4..8].copy_from_slice(&123u32.to_be_bytes());
                let mut wire = header.to_vec();
                wire.extend(key.seal([0; 12], &header[4..], &[1, 2, 3]).unwrap());
                wire.extend([0; 8]);
                for retire in [false, true] {
                    let route = AudioRoute::new(48_000, false);
                    let mut receiver = Receiver::new(&key, 100, &route, true);
                    let mut stats =
                        ReceiveStats::new("audio".into(), SESSION_REPORT_INTERVAL_NS, TestClock);
                    let packet = packet_from(&pool, &wire);
                    let address = packet.bytes().as_ptr();
                    let mut events = Vec::new();
                    receiver.process(packet, &mut stats, |event| match event {
                        Event::Log { level, .. } => {
                            assert_eq!(level, LogLevel::Info);
                            events.push("log");
                        }
                        Event::Wire {
                            wire: captured,
                            plain,
                            sample,
                            status,
                        } => {
                            assert_eq!(captured, wire);
                            assert_eq!(status, WireStatus::Opened);
                            assert_eq!(sample, 123);
                            assert_eq!(plain.unwrap().as_ptr(), address);
                            assert_eq!(&plain.unwrap()[12..], &[1, 2, 3]);
                            events.push("wire");
                        }
                        Event::Started(sample) => {
                            route.anchor(sample, 100);
                            if retire {
                                route.retire();
                            }
                            events.push("start");
                        }
                        Event::Packet(packet) => {
                            assert_eq!(packet.size(), 15);
                            let handle = packet.into_handle();
                            unsafe {
                                assert_eq!(packet::bytes(&handle).as_ptr(), address);
                                packet::release(handle);
                            }
                            events.push("packet");
                        }
                        _ => panic!("unexpected receiver event"),
                    });
                    assert_eq!(
                        events,
                        if retire {
                            vec!["log", "wire", "start"]
                        } else {
                            vec!["log", "wire", "start", "packet"]
                        }
                    );
                    assert_eq!(pool.outstanding(), 0);
                }
            }

            #[test]
            fn invalid_datagrams_report_named_status_and_release_without_delivery() {
                let key = StreamKey::new(&[7; 32]).unwrap();
                let pool = Pool::new();
                let route = AudioRoute::new(48_000, false);
                let mut receiver = Receiver::new(&key, 100, &route, true);
                let mut stats =
                    ReceiveStats::new("audio".into(), SESSION_REPORT_INTERVAL_NS, TestClock);
                for (length, status) in [
                    (4, WireStatus::Short),
                    (36, WireStatus::AuthenticationFailed),
                ] {
                    let mut captured = false;
                    receiver.process(packet_from(&pool, &vec![0; length]), &mut stats, |event| {
                        match event {
                            Event::Wire {
                                status: actual,
                                plain,
                                ..
                            } => {
                                assert_eq!(actual, status);
                                assert!(plain.is_none());
                                captured = true;
                            }
                            Event::Log { level, .. } => assert_eq!(level, LogLevel::Warning),
                            _ => panic!("must not deliver unauthenticated audio"),
                        }
                    });
                    assert!(captured);
                    assert_eq!(pool.outstanding(), 0);
                }
            }
        }

        mod scheduler {
            use carplay_core::media::audio::scheduler::*;

            #[test]
            fn focus_requests_commit_grants_and_apply_channel_priority() {
                let mut state = FocusSnapshot::default();
                let plan = focus_step(
                    &mut state,
                    FocusEvent::Acquire,
                    FocusChannel::Media,
                    true,
                    true,
                );
                assert!(plan.new_request);
                assert_eq!(plan.gain_intent, FocusIntent::Gain);
                assert!(!state.holds_media());
                let denied = focus_step(
                    &mut state,
                    FocusEvent::RequestDenied,
                    FocusChannel::Media,
                    true,
                    true,
                );
                assert_eq!(
                    (denied.media_gain, denied.other_gain),
                    (MediaGain::Mute, MediaGain::Mute)
                );
                focus_step(&mut state, FocusEvent::Gain, FocusChannel::None, true, true);
                assert!(state.holds_media());
                let phone = focus_step(
                    &mut state,
                    FocusEvent::Acquire,
                    FocusChannel::Phone,
                    true,
                    true,
                );
                assert!(phone.abandon && phone.new_request);
                assert_eq!(phone.gain_intent, FocusIntent::Transient);
                focus_step(
                    &mut state,
                    FocusEvent::RequestGranted,
                    FocusChannel::Phone,
                    true,
                    true,
                );
                let assistant = focus_step(
                    &mut state,
                    FocusEvent::Acquire,
                    FocusChannel::Assistant,
                    true,
                    true,
                );
                assert_eq!(assistant.scope, FocusScope::NewOutput);
                let duck = focus_step(
                    &mut state,
                    FocusEvent::DuckingLoss,
                    FocusChannel::None,
                    true,
                    true,
                );
                assert_eq!(
                    (duck.media_gain, duck.other_gain),
                    (MediaGain::Duck, MediaGain::Full)
                );
                let next = focus_step(
                    &mut state,
                    FocusEvent::Release,
                    FocusChannel::Phone,
                    true,
                    true,
                );
                assert_eq!(
                    (next.channel, next.gain_intent),
                    (FocusChannel::Assistant, FocusIntent::MayDuck)
                );
                assert!(
                    focus_step(
                        &mut state,
                        FocusEvent::Close,
                        FocusChannel::None,
                        true,
                        true
                    )
                    .abandon
                );
                assert!(!state.holds_media());
            }

            #[test]
            fn prompt_overlap_wrap_tail_and_diagnostic_saturation_are_named() {
                let mut prompt = PromptSnapshot {
                    audible: i32::MAX,
                    ..PromptSnapshot::default()
                };
                assert_eq!(
                    prompt_focus(&mut prompt, PromptEvent::Audible, true, true),
                    PromptEffect::Acquire
                );
                assert_eq!(prompt.audible, 0);
                prompt_focus(&mut prompt, PromptEvent::Duck, true, true);
                assert_eq!(
                    prompt_focus(&mut prompt, PromptEvent::Unduck, true, true),
                    PromptEffect::Delay { millis: 1000 }
                );
                prompt_focus(&mut prompt, PromptEvent::Audible, true, true);
                assert_eq!(
                    prompt_focus(&mut prompt, PromptEvent::Silent, true, true),
                    PromptEffect::Delay { millis: 400 }
                );
                assert_eq!(
                    prompt_focus(&mut prompt, PromptEvent::Close, true, true),
                    PromptEffect::Close
                );
                assert_eq!(
                    prompt_focus(&mut prompt, PromptEvent::Duck, true, true),
                    PromptEffect::None
                );
                let mut stats = FocusDiagnostics::default();
                stats.requests.calls = i64::MAX;
                for result in [
                    FocusOutcome::Accepted,
                    FocusOutcome::Rejected,
                    FocusOutcome::Error,
                    FocusOutcome::Other,
                ] {
                    assert!(
                        focus_diagnostics(&mut stats, DiagnosticEvent::Request(result)).is_none()
                    );
                }
                assert_eq!(stats.requests.calls, i64::MAX);
                let before = stats;
                assert!(focus_diagnostics(&mut stats, DiagnosticEvent::Snapshot)
                    .unwrap()
                    .contains("granted=1 rejected=1 requestErrors=1 requestOther=1"));
                assert_eq!(stats, before);
            }

            #[test]
            fn output_snapshot_preserves_prebuffer_wrap_and_successful_play_commit() {
                let mut owner = AudioBufferProgress::new(4);
                owner.configure(8192, 4096, 2048);
                assert_eq!(owner.write_limit(9000, 2048), 2048);
                assert!(owner.completed_write(2048, i64::MAX - 2));
                assert!(!owner.output_snapshot().playing);
                owner.playback(true);
                assert_eq!(owner.write_limit(9000, 2048), 9000);
                owner.playback(false);
                owner.retain_after_pause(100, i64::MAX - 2);
                assert_eq!(owner.output_snapshot().prebuffer_bytes, 1648);
                assert!(owner.tail_ready(i64::MIN + 2, 5));
                assert!(!owner.tail_ready(i64::MIN + 2, 6));
                assert_eq!(write_disposition(-1, true), WriteDisposition::Fail);
                assert_eq!(write_disposition(0, true), WriteDisposition::Retry);
                assert_eq!(
                    buffer_plan(false, 48000, 2, 536_870_912, 100).capacity_bytes,
                    16384
                );
                assert!(duck_output_may_notify(false, false, false, false));
                assert!(!duck_output_may_notify(false, true, false, false));
            }
        }

        mod routing {
            use carplay_core::media::audio::routing::{
                channel, speaker, Channel, Content, Routing,
            };

            #[test]
            fn metadata_and_speaker_fallback_preserve_configured_route_identity() {
                let text: Vec<_> = "telephony".encode_utf16().collect();
                let phone = channel(&text, 102, false, 14);
                assert_eq!(
                    phone,
                    Routing {
                        channel: Channel::Phone,
                        content: Content::Speech,
                        stream: 3
                    }
                );
                assert_eq!(speaker(phone).channel, Channel::Media);
                let compatibility: Vec<_> = "compatibility".encode_utf16().collect();
                assert_eq!(
                    channel(&compatibility, 100, true, 14).channel,
                    Channel::Media
                );
                let navigation = channel(&compatibility, 102, false, 14);
                assert_eq!(navigation.stream, 14);
                assert_eq!(speaker(navigation), navigation);
                assert_eq!(channel(&[], 102, false, 7).content, Content::Music);
            }
        }

        use carplay_core::media::audio::queue::AudioPacket;
        use carplay_core::media::packet::Pool;
        use std::sync::Arc;

        fn frame(pool: &Arc<Pool>, sample: u32, arrived_ns: i64) -> AudioPacket {
            let mut writer = pool.writer(13);
            unsafe {
                std::ptr::write_bytes(writer.spare_capacity_mut().as_mut_ptr().cast::<u8>(), 0, 13);
                AudioPacket::from_handle(
                    writer.finish(13).unwrap().into_handle(),
                    sample,
                    arrived_ns,
                )
            }
        }

        mod renderer {
            use carplay_core::media::audio::renderer::{
                Codec, DecodeError, DecodePlan, InputAction, InputPump, InputResult, Processing,
                Renderer, INPUT_TIMEOUT_US,
            };

            #[test]
            fn a_mismatched_result_does_not_advance_the_input_pump() {
                let mut pump = InputPump::new(0);
                assert_eq!(pump.action(), InputAction::CheckRunning);
                pump.advance(InputResult::Dequeued(3));
                assert_eq!(pump.action(), InputAction::CheckRunning);
                assert_eq!(pump.input_index(), -1);
                pump.advance(InputResult::Running(true));
                assert_eq!(pump.action(), InputAction::Drain);
            }

            #[test]
            fn input_pump_preserves_clock_wrap_retry_stop_and_late_success() {
                let start = i64::MAX - 50_000_000;
                let mut pump = InputPump::new(start);
                assert_eq!(INPUT_TIMEOUT_US, 10_000);
                for elapsed in [99_999_999, 100_000_000] {
                    assert_eq!(pump.action(), InputAction::CheckRunning);
                    pump.advance(InputResult::Running(true));
                    assert_eq!(pump.action(), InputAction::Drain);
                    pump.advance(InputResult::Drained);
                    assert_eq!(pump.action(), InputAction::Dequeue);
                    pump.advance(InputResult::Dequeued(-1));
                    assert_eq!(pump.action(), InputAction::ReadClock);
                    pump.advance(InputResult::Clock(start.wrapping_add(elapsed)));
                }
                assert_eq!(pump.action(), InputAction::Done);
                assert_eq!(pump.input_index(), -1);
                pump.advance(InputResult::Running(true));
                assert_eq!(pump.action(), InputAction::Done);
                let mut ready = InputPump::new(0);
                ready.advance(InputResult::Running(true));
                ready.advance(InputResult::Drained);
                ready.advance(InputResult::Dequeued(3));
                assert_eq!(ready.action(), InputAction::Done);
                assert_eq!(ready.input_index(), 3);
                let mut stopped = InputPump::new(0);
                stopped.advance(InputResult::Running(false));
                assert_eq!(stopped.action(), InputAction::Done);
            }

            #[test]
            fn feed_plans_and_sdk_configuration_are_owned_across_host_reentry() {
                let mut aac = Renderer::new(48_000, 7, false, Codec::Aac).unwrap();
                assert_eq!(aac.feed_plan(12, -1).decoder, DecodePlan::EmptyAac);
                let plan = aac.feed_plan(13, -1);
                let configuration = aac.configuration().unwrap();
                let mut pcm = vec![0; 4];
                aac.swap_pcm(&mut pcm);
                assert_eq!(plan.length, 1);
                assert_eq!(
                    plan.decoder,
                    DecodePlan::Sdk {
                        adts: true,
                        rate: 48_000,
                        channels: 7,
                        timestamp: 89_478_485_312
                    }
                );
                assert_eq!(configuration.mime, "audio/mp4a-latm");
                assert!(configuration.adts);
                assert_eq!(configuration.codec_specific_data, [vec![0x11, 0xb8]]);
                assert_eq!(aac.decode(&[1, 2]), Err(DecodeError::SdkDecoderRequired));
                let opus = Renderer::new(44_100, 1, false, Codec::Opus).unwrap();
                assert_eq!(opus.feed_plan(15, 0).decoder, DecodePlan::IncompleteOpus);
                let configuration = opus.configuration().unwrap();
                assert_eq!(configuration.mime, "audio/opus");
                assert!(!configuration.adts);
                assert_eq!(
                    &configuration.codec_specific_data[0][10..16],
                    &[0x38, 1, 0x44, 0xac, 0, 0]
                );
                assert_eq!(
                    configuration.codec_specific_data[1],
                    6_500_000i64.to_le_bytes()
                );
                assert_eq!(
                    configuration.codec_specific_data[2],
                    80_000_000i64.to_le_bytes()
                );
            }

            #[test]
            fn native_decoding_and_processing_reuse_pcm_and_preserve_pre_skip() {
                let mut lpcm = Renderer::new(48_000, 1, false, Codec::Lpcm).unwrap();
                let plan = lpcm.feed_plan(17, 0);
                assert_eq!(plan.decoder, DecodePlan::Native { opus: false });
                assert_eq!(lpcm.decode(&[0x12, 0x34, 0x56, 0x78, 0xff]), Ok(4));
                assert_eq!(&lpcm.pcm()[..4], &[0x34, 0x12, 0x78, 0x56]);
                let mut data = [0xe8, 3, 0xe8, 3, 0xff];
                assert!(lpcm.process(
                    &mut data,
                    Processing {
                        detect_audible: true,
                        attenuate: true,
                        fade_in: true
                    },
                    -20,
                    500
                ));
                assert_eq!(data, [50, 0, 100, 0, 0xff]);
                use carplay_core::media::audio::uplink::{
                    StandaloneEncoder, OPUS_FRAME_SAMPLES, OPUS_PACKET_BYTES,
                };
                let mut encoder = StandaloneEncoder::create(64_000).unwrap();
                let mut opus = Renderer::new(48_000, 1, false, Codec::Opus).unwrap();
                assert!(opus.configuration().is_none());
                let mut packet = [0; OPUS_PACKET_BYTES];
                for expected in [1296, 1920] {
                    let length = encoder.encode(&[1000; OPUS_FRAME_SAMPLES], &mut packet);
                    assert!(length > 0);
                    assert_eq!(opus.decode(&packet[..length as usize]), Ok(expected));
                    assert_eq!(opus.pcm().len(), expected);
                }
            }
        }

        mod aac {
            use carplay_core::media::audio::aac::{
                access_unit_range, audio_specific_config, frequency_index, header,
            };

            #[test]
            fn wire_framing_keeps_golden_bytes_wrapping_and_truncated_access_units() {
                assert_eq!(frequency_index(44_100), 4);
                assert_eq!(frequency_index(-1), 3);
                assert_eq!(audio_specific_config(44_100, 2), [0x12, 0x10]);
                assert_eq!(
                    header(2, 44_100, 2),
                    [0xff, 0xf1, 0x50, 0x80, 1, 0x3f, 0xfc]
                );
                assert_eq!(
                    header(-8, 44_100, 2),
                    [0xff, 0xf1, 0x50, 0xff, 0xff, 0xff, 0xfc]
                );
                assert_eq!(access_unit_range([0, 16, 0, 24], 6), Some(4..6));
                assert_eq!(access_unit_range([0, 17, 0, 24], 8), None);
            }
        }

        mod aaudio {
            use carplay_core::media::audio::aaudio::Output;

            #[test]
            fn identity_write_borrows_input_and_errors_preserve_accepted_head() {
                let mut output = Output::new(1, 48_000);
                assert_eq!((output.frame_bytes(), output.sample_rate()), (2, 48_000));
                let bytes = [1, 0, 2, 0, 3, 0, 4, 0];
                let mut calls = 0;
                assert_eq!(
                    output.write(&bytes, |pcm, frames| {
                        calls += 1;
                        if calls == 1 {
                            assert_eq!(pcm.as_ptr(), bytes.as_ptr());
                            assert_eq!(frames, 4);
                            2
                        } else {
                            0
                        }
                    }),
                    Ok(4)
                );
                assert_eq!(output.frames_read(999), 2);
                assert_eq!(output.write(&bytes[4..], |_, _| -899), Err(-899));
                assert_eq!(output.frames_read(999), 2);
                assert_eq!(output.write(&bytes[4..], |_, frames| frames), Ok(4));
                assert_eq!(output.frames_read(4), 4);
            }

            #[test]
            fn resampling_retains_partial_pcm_and_flush_commits_a_new_input_epoch() {
                let bytes: Vec<_> = (0..100i16).flat_map(i16::to_le_bytes).collect();
                let mut output = Output::new(1, 48_000);
                output.set_gain(0.5);
                output.set_rate(47_520);
                let mut actual = Vec::new();
                let mut calls = 0;
                assert_eq!(
                    output.write(&bytes, |pcm, _| {
                        calls += 1;
                        if calls == 1 {
                            actual.extend_from_slice(&pcm[..100]);
                            50
                        } else {
                            0
                        }
                    }),
                    Ok(200)
                );
                assert_eq!(output.frames_read(1000), 49);
                assert_eq!(output.write(&bytes, |_, _| 0), Ok(0));
                assert_eq!(output.write(&[], |_, _| -899), Err(-899));
                assert_eq!(
                    output.write(&[], |pcm, frames| {
                        actual.extend_from_slice(pcm);
                        frames
                    }),
                    Ok(0)
                );
                let mut reference = Output::new(1, 48_000);
                reference.set_gain(0.5);
                reference.set_rate(47_520);
                let mut expected = Vec::new();
                reference
                    .write(&bytes, |pcm, frames| {
                        expected.extend_from_slice(pcm);
                        frames
                    })
                    .unwrap();
                assert_eq!(actual, expected);
                assert_eq!(output.frames_read(102), 100);
                output.discard_pending();
                assert_eq!(output.frames_read(102), 0);
                assert_eq!(output.write(&bytes, |_, _| 0), Ok(200));
                output.discard_pending();
                assert_eq!(output.write(&[], |_, _| panic!("flushed tail")), Ok(0));
                assert_eq!(output.frames_read(102), 0);
            }
        }

        mod clock_trim {
            use carplay_core::media::audio::clock_trim::{learned_trim, ClockTrim, MAX_TRIM};

            #[test]
            fn calibration_waits_for_head_and_keeps_stale_samples_out_of_rate_updates() {
                let mut trim = ClockTrim::new(48_000, 14_400, -0.0075, true);
                trim.sample(48_000, 1_000_000_000, 0, false, 0.0);
                assert_eq!(trim.last_sample_ns(), 0);
                assert_eq!(trim.rate_due(1_000_000_000), Some(47_640));
                assert_eq!(trim.rate(), 47_640);
                trim.measure_again();
                let mut fixed = ClockTrim::new(48_000, 14_400, 0.0, false);
                fixed.sample(14_400, 0, 0, true, 0.0);
                assert_eq!(fixed.rate_due(0), None);
                fixed.sample(10_080, 300_000_000_000, 0, true, 0.0);
                assert_eq!(fixed.last_sample_ns(), 300_000_000_000);
                assert_eq!(fixed.rate_due(300_000_000_000), Some(47_539));
                assert_eq!(fixed.rate_due(302_000_000_000), None);
                assert_eq!(learned_trim(true, 1.0), MAX_TRIM);
                assert_eq!(learned_trim(true, f64::NAN), MAX_TRIM);
                assert_eq!(learned_trim(true, -1.0), -MAX_TRIM);
                learned_trim(true, 0.0);
            }
        }

        mod echo {
            use carplay_core::media::audio::echo::{
                capture_end, capture_read, CaptureClock, EchoReference,
            };

            #[test]
            fn downmix_and_resumable_capture_clock_preserve_calibration() {
                let mut reference = EchoReference::new(1000, 4);
                let pcm: Vec<_> = [100i16, 300, -200, -400, 600, 800, 1000, 1200, 1400, 1600]
                    .into_iter()
                    .flat_map(i16::to_le_bytes)
                    .collect();
                reference.append(&pcm, 2, Some(0), 0);
                let mut out = [0; 7];
                assert!(reference.read(&mut out, 2_000_000));
                assert_eq!(out, [0, -300, 700, 1100, 1500, 0, 0]);
                reference.reset();
                assert!(!reference.read(&mut out, 0));
                assert_eq!(out, [0; 7]);
                let mut clock = CaptureClock::default();
                capture_read(&mut clock, 48_000, 960, 1_000_000_000, false, 0, 0);
                assert_eq!(capture_end(&clock, 48_000, 480), 970_000_000);
                assert_eq!(capture_end(&clock, 48_000, 1920), 980_000_000);
                let mut restored = CaptureClock {
                    total_samples: clock.total_samples,
                    read_samples: clock.read_samples,
                    read_end_ns: clock.read_end_ns,
                };
                capture_read(
                    &mut restored,
                    48_000,
                    960,
                    2_000_000_000,
                    true,
                    1_000_000_000,
                    1440,
                );
                assert_eq!(capture_end(&restored, 48_000, 960), 1_010_000_000);
            }
        }

        mod capture {
            use carplay_core::media::audio::capture::{
                stats::{Dbfs, Stats, StatsEvent},
                Capture,
            };
            use carplay_core::media::audio::echo::{EchoReference, SharedReference};
            use std::sync::{Arc, Mutex};

            #[test]
            fn fragmented_pcm_and_echo_rebinding_use_the_public_owner() {
                let mut capture = Capture::new(640, 16_000, 1);
                assert_eq!(capture.fill(&[7; 137]), 137);
                assert!(!capture.frame_ready());
                assert_eq!(capture.fill(&[9; 600]), 503);
                assert!(capture.frame_ready());
                assert_eq!(&capture.frame()[..137], &[7; 137]);
                assert_eq!(&capture.frame()[137..], &[9; 503]);
                capture.clear_frame();
                assert_eq!(capture.fill(&[0; 640]), 640);
                let reference: SharedReference =
                    Arc::new(Mutex::new(EchoReference::new(16_000, 640)));
                reference.lock().unwrap().append(&[0; 640], 1, Some(320), 0);
                let weak = Arc::downgrade(&reference);
                capture.rebind_echo(Some(reference));
                assert!(capture.has_echo_reference());
                assert!(capture.enable_echo());
                capture.record_read(320, 10_000_000, false, 0, 0);
                assert!(capture.process_frame_echo(320));
                assert_eq!(capture.frame().len(), 640);
                capture.rebind_echo(Some(Arc::new(Mutex::new(EchoReference::new(8_000, 320)))));
                assert!(weak.upgrade().is_none());
                assert!(!capture.process_frame_echo(320));
                capture.disable_echo();
                assert!(!capture.echo_enabled());
                capture.rebind_echo(None);
                assert!(!capture.has_echo_reference());
                assert!(capture.process_frame_echo(320));
            }

            #[test]
            fn diagnostic_events_resume_and_reset_without_losing_read_or_send_history() {
                let mut stats = Stats::new(0);
                assert!(stats.snapshot(4_999_999_999, false).is_none());
                assert_eq!(stats.snapshot(0, true).unwrap().rms_dbfs, Dbfs::NoSamples);
                stats.event(StatsEvent::ReadStarted, 10_000_000);
                for bytes in [8, 0, -1] {
                    stats.event(StatsEvent::ReadCompleted { bytes }, 15_000_000);
                }
                stats.event(
                    StatsEvent::Encoded {
                        packets: 2,
                        empty: 1,
                    },
                    0,
                );
                stats.event(StatsEvent::Sent, 20_000_000);
                stats.event(StatsEvent::Sent, 50_000_000);
                stats.event(StatsEvent::SendFailed, 0);
                stats.level(&[0, 0, 0, 128, 255, 127, 99]);
                let report = stats.snapshot(5_000_000_000, false).unwrap();
                assert_eq!(
                    (
                        report.read_bytes,
                        report.reads,
                        report.zero_reads,
                        report.read_errors
                    ),
                    (8, 3, 1, 1)
                );
                assert_eq!((report.max_read_ms, report.max_send_gap_ms), (5, 30));
                assert_eq!(
                    (
                        report.encoded,
                        report.encode_empty,
                        report.sent,
                        report.send_errors
                    ),
                    (2, 1, 2, 1)
                );
                assert_eq!(
                    (report.peak, report.peak_dbfs, report.rms_dbfs),
                    (32768, Dbfs::Value(0), Dbfs::Value(-2))
                );
                assert_eq!(
                    (report.zero_sample_percent, report.clipped_samples),
                    (Some(33), 2)
                );
                let mut restored = Stats::from_state(stats.state());
                assert_eq!(restored.snapshot(5_000_000_000, false), Some(report));
                restored.event(StatsEvent::ResetWindow, 100_000_000);
                restored.event(StatsEvent::ReadCompleted { bytes: 2 }, 110_000_000);
                restored.event(StatsEvent::Sent, 120_000_000);
                restored.level(&[0, 0]);
                let report = restored.snapshot(120_000_000, true).unwrap();
                assert_eq!((report.max_read_ms, report.max_send_gap_ms), (100, 70));
                assert_eq!(
                    (report.peak_dbfs, report.rms_dbfs),
                    (Dbfs::Silent, Dbfs::Silent)
                );
                assert_eq!(
                    (report.zero_sample_percent, report.clipped_samples),
                    (Some(100), 0)
                );
            }
        }

        mod queue {
            use super::*;
            use carplay_core::media::audio::queue::{
                QueueEvent, QueueNotification, QueueOwner, QueuePush,
            };
            use carplay_core::media::packet;
            use std::sync::Mutex;

            #[test]
            fn notification_runs_unlocked_and_poll_transfers_exactly_one_reference() {
                let notifications = Arc::new(Mutex::new(Vec::new()));
                let observed = notifications.clone();
                let owner_link = Arc::new(Mutex::new(std::sync::Weak::<QueueOwner>::new()));
                let link = owner_link.clone();
                let queue = QueueOwner::with_notify(48_000, false, move |notification| {
                    let owner = link.lock().unwrap().upgrade().unwrap();
                    let state = owner.lock();
                    assert!(!state.should_wait());
                    observed.lock().unwrap().push(notification);
                });
                *owner_link.lock().unwrap() = Arc::downgrade(&queue);
                let pool = Pool::new();
                assert!(queue.lock().should_wait());
                assert_eq!(
                    queue.push(frame(&pool, 42, 100)),
                    QueuePush {
                        accepted: true,
                        recovered: 0,
                    }
                );
                let packet = queue.lock().poll().unwrap();
                assert_eq!(
                    (packet.sample, packet.arrived_ns, packet.size()),
                    (42, 100, 13)
                );
                assert!(queue.lock().should_wait());
                let retained = packet.into_handle();
                unsafe {
                    packet::retain(retained);
                    packet::release(retained);
                    assert_eq!(packet::size(retained), 13);
                    packet::release(retained);
                }
                assert_eq!(pool.outstanding(), 0);
                assert_eq!(queue.close().received, 1);
                assert!(!queue.lock().should_wait());
                assert!(!queue.push(frame(&pool, 43, 200)).accepted);
                assert_eq!(pool.outstanding(), 0);
                assert_eq!(
                    *notifications.lock().unwrap(),
                    [
                        QueueNotification::PacketAvailable,
                        QueueNotification::Closed,
                    ]
                );
            }

            #[test]
            fn full_queue_events_and_failed_publication_preserve_statistics() {
                let pool = Pool::new();
                let queue = QueueOwner::new(48_000, false);
                for i in 0..192 {
                    assert!(
                        queue
                            .push(frame(&pool, i, 1 + i as i64 * 1_000_000))
                            .accepted
                    );
                }
                assert!(!queue.push(frame(&pool, 192, 192_000_001)).accepted);
                assert_eq!(
                    queue.event(),
                    Some(QueueEvent::Full {
                        count: 1,
                        warned: true
                    })
                );
                assert!(queue.event().is_none());
                for reset in [false, true] {
                    queue.report_stats(|stats| {
                        assert_eq!(
                            (stats.received, stats.dropped, stats.dropped_total),
                            (193, 1, 1)
                        );
                        assert_eq!(stats.max_gap_ms, 1);
                        reset
                    });
                }
                queue.report_stats(|stats| {
                    assert_eq!(
                        (stats.received, stats.dropped, stats.dropped_total),
                        (0, 0, 1)
                    );
                    assert_eq!(stats.last_arrival, 192_000_001);
                    false
                });
                queue.close();
                assert_eq!(pool.outstanding(), 0);
            }

            #[test]
            fn sustained_backlog_recovers_and_arrival_feedback_preserves_rtp_wrap() {
                let pool = Pool::new();
                let queue = QueueOwner::new(48_000, true);
                queue.push(frame(&pool, 0xffff_fc00, 100));
                queue.push(frame(&pool, 0, 200));
                assert_eq!(queue.pending_frames(|_| false), 0);
                assert_eq!(
                    queue.pending_frames(|drops| {
                        assert_eq!(drops, 0);
                        true
                    }),
                    1024
                );
                assert_eq!(queue.arrived_frame_ns(150, 1200, 48_000), 1_024_000.0);
                queue.close();
                let queue = QueueOwner::new(48_000, true);
                for i in 0..151 {
                    assert_eq!(
                        queue.push(frame(&pool, i * 1024, 100_000_000)),
                        QueuePush {
                            accepted: true,
                            recovered: 0,
                        }
                    );
                }
                assert_eq!(
                    queue.push(frame(&pool, 151 * 1024, 1_600_000_000)),
                    QueuePush {
                        accepted: true,
                        recovered: 128,
                    }
                );
                assert_eq!(
                    queue.event(),
                    Some(QueueEvent::Recovered {
                        removed: 128,
                        size: 24
                    })
                );
                assert_eq!(queue.size(), 24);
                assert!(queue.pending_frames(|_| true) <= 24_000);
                queue.close();
                assert_eq!(pool.outstanding(), 0);
            }
        }

        mod packetizer {
            use carplay_core::media::audio::packetizer::{
                advance, frame_millis, opus_clock, plan, PacketCounters, PacketPlan,
            };
            use carplay_core::media::audio::uplink::seal;
            use ring::aead::{LessSafeKey, UnboundKey, CHACHA20_POLY1305};

            #[test]
            fn named_packet_plan_preserves_clock_priority_mtu_and_wrapping_calibration() {
                assert_eq!(
                    plan(true, 48_000, 1, 20, 24_000),
                    PacketPlan {
                        capture_samples: 960,
                        rtp_clock_rate: 24_000,
                        rtp_samples: 480,
                        pcm_bytes: 1920,
                    }
                );
                assert_eq!(
                    plan(false, 24_000, 1, 20, 0),
                    PacketPlan {
                        capture_samples: 480,
                        rtp_clock_rate: 24_000,
                        rtp_samples: 480,
                        pcm_bytes: 960,
                    }
                );
                assert_eq!(
                    plan(false, i32::MAX, 2, 20, 0),
                    PacketPlan {
                        capture_samples: 1,
                        rtp_clock_rate: i32::MAX,
                        rtp_samples: 1,
                        pcm_bytes: 4,
                    }
                );
                for (rate, channels, expected) in [(48_000, 1, 10), (24_000, 1, 20), (48_000, 2, 5)]
                {
                    assert_eq!(frame_millis(rate, channels), expected);
                }
                for (bits, rate) in [
                    (0x7000_0000, 48_000),
                    (0x3000_0000, 24_000),
                    (0x1000_0000, 16_000),
                    (0, 48_000),
                ] {
                    assert_eq!(opus_clock(bits), rate);
                }
            }

            #[test]
            fn sealing_keeps_the_golden_datagram_and_counter_commit_is_explicit() {
                let key: Vec<u8> = (0..32).collect();
                let key = LessSafeKey::new(UnboundKey::new(&CHACHA20_POLY1305, &key).unwrap());
                let mut counters = PacketCounters {
                    sequence: 7,
                    timestamp: 960,
                    nonce: 3,
                };
                let mut packet = vec![0; 12];
                packet.extend_from_slice(&[2, 1, 4, 3]);
                assert!(seal(
                    &key,
                    100,
                    counters.sequence as u16,
                    counters.timestamp as u32,
                    counters.nonce as u64,
                    &mut packet
                ));
                let hex: String = packet.iter().map(|byte| format!("{byte:02x}")).collect();
                assert_eq!(hex, "80640007000003c00000000055727079e7668ab0538bf19d08f4688b9121d2050300000000000000");
                assert_eq!(
                    counters,
                    PacketCounters {
                        sequence: 7,
                        timestamp: 960,
                        nonce: 3
                    }
                );
                advance(&mut counters, 960);
                assert_eq!(
                    counters,
                    PacketCounters {
                        sequence: 8,
                        timestamp: 1920,
                        nonce: 4
                    }
                );
                let mut counters = PacketCounters {
                    sequence: i64::MAX,
                    timestamp: i32::MAX as i64,
                    nonce: i64::MAX,
                };
                advance(&mut counters, 1);
                assert_eq!(
                    counters,
                    PacketCounters {
                        sequence: 0,
                        timestamp: i32::MIN as i64,
                        nonce: i64::MIN
                    }
                );
            }
        }

        mod uplink {
            use carplay_core::media::audio::uplink::{
                capture_recovery, DatagramSink, RecoveryAction, RecoveryEvent, RecoverySnapshot,
                StandaloneEncoder, Uplink, OPUS_FRAME_SAMPLES, OPUS_PACKET_BYTES,
            };

            #[test]
            fn configuration_replacement_commits_only_after_sender_start() {
                use carplay_core::media::audio::uplink::{ConfigDecision::*, UplinkConfigHandoff};
                let mut handoff = UplinkConfigHandoff::new();
                assert_eq!(handoff.decide("a", "K"), ReplaceFreshNonce);
                assert_eq!(handoff.decide("a", "K"), ReplaceFreshNonce);
                handoff.commit("a".into(), "K".into());
                assert_eq!(handoff.decide("b", "K"), ReplaceKeepNonce);
                assert_eq!(handoff.decide("a", "K"), Reuse);
                assert_eq!(handoff.decide("b", "K2"), ReplaceFreshNonce);
                handoff.commit("b".into(), "K".into());
                assert_eq!(handoff.decide("b", "K"), Reuse);
            }

            struct Sink {
                packets: Vec<Vec<u8>>,
                result: i32,
            }
            impl DatagramSink for Sink {
                fn send(&mut self, packet: &[u8]) -> i32 {
                    self.packets.push(packet.to_vec());
                    self.result
                }
            }

            #[test]
            fn standalone_encoding_keeps_fixed_frame_bounds_and_invalid_input_does_not_advance() {
                assert!(StandaloneEncoder::create(0).is_none());
                assert!(StandaloneEncoder::create(-1).is_none());
                let mut encoder = StandaloneEncoder::create(64_000).unwrap();
                let mut reference = StandaloneEncoder::create(64_000).unwrap();
                let pcm = [1000; OPUS_FRAME_SAMPLES];
                let mut output = [0; OPUS_PACKET_BYTES];
                let mut expected = [0; OPUS_PACKET_BYTES];
                for _ in 0..2 {
                    assert_eq!(encoder.encode(&pcm[..959], &mut output), -1);
                    let length = encoder.encode(&pcm, &mut output);
                    assert!((1..=1275).contains(&length));
                    assert_eq!(length, reference.encode(&pcm, &mut expected));
                    assert_eq!(&output[..length as usize], &expected[..length as usize]);
                }
            }

            #[test]
            fn uplink_validates_before_open_and_consumes_nonce_before_failed_send() {
                assert!(Uplink::new::<Sink>(&[0; 31], 96, 0, 480, 7, || panic!(
                    "invalid key must not open a datagram"
                ))
                .is_none());
                assert!(Uplink::new::<Sink>(&[0; 32], 96, 64_000, 960, 7, || None).is_none());
                let (mut uplink, mut sink) = Uplink::new(&[0; 32], 96, 0, 480, 7, || {
                    Some(Sink {
                        packets: Vec::new(),
                        result: -55,
                    })
                })
                .unwrap();
                assert_eq!(uplink.send(&[1, 2, 3, 4], &mut sink), -55);
                assert_eq!(uplink.nonce(), 8);
                sink.result = 1;
                assert_eq!(uplink.send(&[1, 2, 3, 4], &mut sink), 1);
                assert_eq!(&sink.packets[0][2..8], &[0; 6]);
                assert_eq!(&sink.packets[1][2..8], &[0, 1, 0, 0, 1, 224]);
                for (packet, counter) in sink.packets.iter().zip([7u64, 8]) {
                    assert_eq!(&packet[packet.len() - 8..], &counter.to_le_bytes());
                }
                let (mut replacement, _) =
                    Uplink::new(&[0; 32], 96, 0, 480, uplink.nonce(), || {
                        Some(Sink {
                            packets: Vec::new(),
                            result: 1,
                        })
                    })
                    .unwrap();
                assert_eq!(replacement.send(&[1, 2], &mut sink), 1);
                assert_eq!(replacement.nonce(), 10);
                assert_eq!(&sink.packets[2][2..8], &[0; 6]);
            }

            #[test]
            fn recovery_snapshots_preserve_independent_attempts_and_wrapped_deadlines() {
                let mut state = RecoverySnapshot {
                    error_restarts: 0,
                    no_audio_attempts: 0,
                    last_audio_ns: i64::MAX - 100,
                };
                for _ in 0..2 {
                    assert_eq!(
                        capture_recovery(&mut state, RecoveryEvent::ReadError, 0, 1),
                        RecoveryAction::Restart { attempt: 1 }
                    );
                }
                assert_eq!(state.error_restarts, 0);
                assert_eq!(
                    capture_recovery(&mut state, RecoveryEvent::RestartSucceeded, 0, 1),
                    RecoveryAction::Committed { attempt: 1 }
                );
                let now = state.last_audio_ns.wrapping_add(1_000_000);
                assert_eq!(
                    capture_recovery(&mut state, RecoveryEvent::NoAudio, now, 1),
                    RecoveryAction::Restart { attempt: 1 }
                );
                assert_eq!(state.last_audio_ns, now);
                assert_eq!(
                    capture_recovery(&mut state, RecoveryEvent::NoAudio, now, 1),
                    RecoveryAction::None
                );
                assert_eq!(
                    capture_recovery(&mut state, RecoveryEvent::Ignored, 0, 0),
                    RecoveryAction::None
                );
                capture_recovery(&mut state, RecoveryEvent::AudioReceived, 17, 0);
                assert_eq!(
                    (
                        state.error_restarts,
                        state.no_audio_attempts,
                        state.last_audio_ns
                    ),
                    (1, 1, 17)
                );
            }
        }

        mod buffered_engine {
            use carplay_core::media::audio::buffered_state::engine::{
                Action, Barrier, Eligibility, Engine, EngineStep, Operation,
            };

            #[test]
            fn cancellation_and_stale_completion_cannot_release_another_transition() {
                let begun = Engine::Idle.step(
                    Operation::Begin {
                        closed: false,
                        has_retiring_stream: true,
                        cleanup_complete: false,
                        has_previous_owner: true,
                        same_owner_session: false,
                    },
                    Eligibility::Eligible,
                );
                assert_eq!(
                    begun,
                    EngineStep {
                        state: Engine::Installing,
                        action: Action::Accept,
                        barrier: Barrier::Unchanged,
                        old_eligibility: Some(Eligibility::Retired),
                    }
                );
                let cancelled = begun.state.step(
                    Operation::Cancel {
                        matches_transition_session: true,
                        has_candidate: true,
                        has_registered_stream: true,
                    },
                    Eligibility::Eligible,
                );
                assert_eq!(cancelled.state, Engine::Cancelled);
                assert_eq!(cancelled.action, Action::CloseCandidate);
                assert_eq!(cancelled.barrier, Barrier::Unchanged);
                for same_transition in [false, true] {
                    let finished = cancelled.state.step(
                        Operation::Finish {
                            close_returned_normally: true,
                            has_retiring_stream: true,
                            cleanup_complete: true,
                            same_transition,
                            closed: false,
                        },
                        Eligibility::Eligible,
                    );
                    assert_eq!(finished.action, Action::None);
                    assert_eq!(
                        finished.state,
                        if same_transition {
                            Engine::Idle
                        } else {
                            Engine::Cancelled
                        }
                    );
                    assert_eq!(
                        finished.barrier,
                        if same_transition {
                            Barrier::Clear
                        } else {
                            Barrier::Unchanged
                        }
                    );
                }
                assert_eq!(
                    Engine::Idle
                        .step(
                            Operation::Preflight {
                                closed: false,
                                has_retiring_stream: false,
                                cleanup_complete: false,
                            },
                            Eligibility::Retired
                        )
                        .action,
                    Action::None
                );
            }

            #[test]
            fn failed_close_requires_cleanup_and_even_rejected_preflight_can_clear_the_barrier() {
                let failed = Engine::Installing.step(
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
                for (same_transition, has_retiring_stream, expected) in [
                    (false, true, Engine::Retiring),
                    (true, false, Engine::Retiring),
                    (true, true, Engine::Idle),
                ] {
                    let cleaned = failed.state.step(
                        Operation::Cleanup {
                            same_transition,
                            has_retiring_stream,
                            cleanup_complete: true,
                        },
                        Eligibility::Eligible,
                    );
                    assert_eq!(cleaned.state, expected);
                }
                let rejected = failed.state.step(
                    Operation::Preflight {
                        closed: true,
                        has_retiring_stream: true,
                        cleanup_complete: true,
                    },
                    Eligibility::Retired,
                );
                assert_eq!(rejected.state, Engine::Idle);
                assert_eq!(rejected.action, Action::None);
                assert_eq!(rejected.barrier, Barrier::Clear);
            }
        }

        mod buffered {
            use super::*;
            use carplay_core::media::audio::buffered::{
                anchor_reply, control_plan, feedback_reply, frame_length, open_packet, ControlPlan,
                OpenedFrame,
            };
            use carplay_core::media::audio::buffered_state::{BufferedAudio, Control};
            use carplay_core::media::packet;
            use carplay_core::protocols::{bplist::Value, crypto::StreamKey};

            #[test]
            fn control_plans_preserve_full_timestamps_and_reply_schema() {
                for timestamp in [i64::MIN, -1, 0, i64::MAX] {
                    assert_eq!(
                        control_plan("SETRATE", Some(timestamp), Some(1.0), None),
                        ControlPlan::SetRate {
                            timestamp: Some(timestamp),
                            rate: 1
                        }
                    );
                    assert_eq!(
                        control_plan("FLUSHBUFFERED", None, None, Some(timestamp)),
                        ControlPlan::Flush { timestamp }
                    );
                }
                assert_eq!(
                    control_plan("SETRATE", None, Some(f64::NAN), None),
                    ControlPlan::Noop
                );
                assert_eq!(
                    control_plan("SETRATE", None, Some(-0.0), None),
                    ControlPlan::SetRate {
                        timestamp: None,
                        rate: 0
                    }
                );
                assert_eq!(
                    control_plan("GETANCHOR", None, None, None),
                    ControlPlan::Anchor
                );
                let Value::Dict(fields) = anchor_reply(u32::MAX, 2_208_988_799, 1) else {
                    panic!("anchor dictionary")
                };
                assert_eq!(fields[0].1, Value::Int(u32::MAX as u64));
                assert_eq!(fields[1].1, Value::Int(u64::MAX));
                assert_eq!(fields[2].1, Value::Null);
                for (position, count) in [(-1, 2), (0, 6)] {
                    let Value::Dict(fields) = feedback_reply(103, 48_000, position, 10) else {
                        panic!("feedback dictionary")
                    };
                    assert_eq!(fields.len(), count);
                }
            }

            #[test]
            fn buffered_wire_opens_in_place_and_rejects_authentication_failures() {
                assert!(frame_length(37u16.to_be_bytes()).is_err());
                let length = frame_length(38u16.to_be_bytes()).unwrap();
                assert_eq!((length.wire, length.payload), (38, 36));
                let key = StreamKey::new(&[7; 32]).unwrap();
                let pool = Pool::new();
                let nonce = [0, 0, 0, 0, 1, 2, 3, 4, 5, 6, 7, 8];
                let header = [0x80, 0x60, 0, 1, 0xff, 0xff, 0xfc, 0, 9, 8, 7, 6];
                for plaintext in [b"".as_slice(), b"aac".as_slice()] {
                    for corrupt in [false, true] {
                        let mut wire = header.to_vec();
                        wire.extend(key.seal(nonce, &header[4..], plaintext).unwrap());
                        wire.extend_from_slice(&nonce[4..]);
                        if corrupt {
                            wire[12] ^= 1;
                        }
                        let mut writer = pool.writer(wire.len());
                        let mut packet = unsafe {
                            std::ptr::copy_nonoverlapping(
                                wire.as_ptr(),
                                writer.spare_capacity_mut().as_mut_ptr().cast::<u8>(),
                                wire.len(),
                            );
                            writer.finish(wire.len()).unwrap()
                        };
                        let address = packet.bytes().as_ptr();
                        let result = open_packet(&key, &mut packet);
                        if corrupt {
                            assert!(result.is_none());
                        } else {
                            assert_eq!(packet.bytes().as_ptr(), address);
                            assert_eq!(&packet.bytes()[12..], plaintext);
                            if plaintext.is_empty() {
                                assert!(matches!(result, Some(OpenedFrame::Empty)));
                            } else {
                                assert!(matches!(
                                    result,
                                    Some(OpenedFrame::Audio {
                                        timestamp: 0xffff_fc00
                                    })
                                ));
                            }
                        }
                        packet.recycle();
                    }
                }
                assert_eq!(pool.outstanding(), 0);
            }

            #[test]
            fn feed_commit_rejects_reentrant_flush_and_close_without_losing_the_borrow() {
                let pool = Pool::new();
                let mut stream = BufferedAudio::new(48_000);
                for i in 0..3 {
                    stream.push(frame(&pool, i * 1024, 0));
                }
                assert_eq!(stream.queued_seconds(), 0);
                assert!(!stream.full(13));
                let ntp = (3_999_999_999i128 << 32) + 0xf000_0000;
                let snapshot = stream.control(
                    Control::SetRate {
                        timestamp: Some(0),
                        rate: 1,
                        ntp,
                    },
                    0,
                );
                assert_eq!(snapshot.ntp, ntp + ((400i128 << 32) / 1000));
                assert_eq!(snapshot.position, Some(0));
                assert_eq!(snapshot.rate, 1);
                assert!(!snapshot.stop);
                let plan = stream.next(0).unwrap();
                assert_eq!(plan.sample, 0);
                assert!(plan.start);
                assert!(
                    stream
                        .control(
                            Control::Flush {
                                timestamp: Some(2048)
                            },
                            0
                        )
                        .stop
                );
                assert!(!stream.commit(plan.generation));
                assert!(!stream.accepts(1024));
                assert!(stream.accepts(2048));
                stream.close();
                assert!(stream.is_closed());
                assert!(!stream.commit(plan.generation));
                assert_eq!(pool.outstanding(), 1);
                unsafe {
                    assert_eq!(packet::size(plan.packet), 13);
                    packet::release(plan.packet);
                }
                assert_eq!(pool.outstanding(), 0);
            }

            #[test]
            fn pause_restores_preload_and_the_feed_deadline_tracks_committed_samples() {
                let pool = Pool::new();
                let mut stream = BufferedAudio::new(48_000);
                for i in 0..100 {
                    stream.push(frame(&pool, 1000 + i * 1024, 0));
                }
                stream.control(
                    Control::SetRate {
                        timestamp: Some(1000),
                        rate: 1,
                        ntp: 0,
                    },
                    0,
                );
                let mut fed = 0;
                while let Some(plan) = stream.next(0) {
                    assert!(stream.commit(plan.generation));
                    unsafe {
                        packet::release(plan.packet);
                    }
                    fed += 1;
                }
                assert_eq!(fed, 47);
                let paused = stream.control(
                    Control::SetRate {
                        timestamp: None,
                        rate: 0,
                        ntp: 0,
                    },
                    0,
                );
                assert!(paused.stop);
                assert_eq!(paused.position, Some(1000));
                assert!(stream.next(0).is_none());
                stream.control(
                    Control::SetRate {
                        timestamp: None,
                        rate: 1,
                        ntp: 0,
                    },
                    0,
                );
                let plan = stream.next(0).unwrap();
                assert_eq!(plan.sample, 1000);
                assert!(plan.start);
                assert!(stream.commit(plan.generation));
                unsafe {
                    packet::release(plan.packet);
                }
                assert_eq!(
                    stream.control(Control::Feedback, 422_000_000).position,
                    Some(2056)
                );
                assert_eq!(
                    stream.control(Control::Anchor, 422_000_000).position,
                    Some(1000)
                );
                stream.close();
                assert_eq!(pool.outstanding(), 0);
            }
        }

        mod route {
            use super::*;
            use carplay_core::media::audio::queue::QueueOwner;
            use carplay_core::media::audio::route::{
                negotiated_format, AudioEncoding, AudioFormat, AudioRoute, Delivery, Feedback,
            };
            use carplay_core::protocols::bplist::Value;

            #[test]
            fn detach_recovers_but_retirement_permanently_stops_delivery() {
                let pool = Pool::new();
                let route = AudioRoute::new(48_000, true);
                assert!(!route.capture_wire());
                let queue = QueueOwner::new(48_000, false);
                route.set_queue(Some(queue.clone()));
                assert!(matches!(
                    route.deliver(frame(&pool, 0, 0)),
                    Delivery::Queued(_)
                ));
                assert_eq!(queue.size(), 1);
                route.set_queue(None);
                assert!(matches!(
                    route.deliver(frame(&pool, 1, 1)),
                    Delivery::Callback(_)
                ));
                route.retire();
                route.set_queue(Some(queue.clone()));
                assert!(matches!(
                    route.deliver(frame(&pool, 2, 2)),
                    Delivery::Closed
                ));
                route.close();
                assert!(route.closed());
                queue.close();
                let wiretap = AudioRoute::new(48_000, false);
                assert!(wiretap.capture_wire());
                wiretap.set_queue(Some(queue));
                assert!(matches!(
                    wiretap.deliver(frame(&pool, 3, 3)),
                    Delivery::Callback(_)
                ));
                assert_eq!(pool.outstanding(), 0);
            }

            #[test]
            fn feedback_uses_named_values_and_retains_anchor_placeholders() {
                let route = AudioRoute::new(16_000, true);
                assert!(!route.feedback_entry(100, 0, 0).anchored);
                assert!(route.feedback(0, 0).is_none());
                route.observe(u32::MAX, 0);
                route.observe(16, 1);
                route.observe(u32::MAX, 2);
                assert_eq!(
                    route.feedback(1617, 1000),
                    Some(Feedback {
                        received: 16,
                        ahead_ms: 100,
                        overrun: true,
                        max_ahead_ms: 100,
                        overrun_samples: 1,
                        overrun_span_ms: 0,
                        receive_age_ms: 0,
                    })
                );
                assert!(route.feedback(1617, 2000).is_none());
                route.anchor(100, 0);
                assert_eq!(route.sample_time(1_000_000_000, 100), Some(14_500));
                let entry = route.feedback_entry(100, 1_000_000_000, 100);
                assert!(entry.anchored);
                let Value::Dict(fields) = entry.value else {
                    panic!("feedback dictionary")
                };
                for name in ["streamConnectionID", "timestamp"] {
                    assert!(fields.iter().any(|(key, value)| {
                        *key == name.encode_utf16().collect::<Vec<_>>() && *value == Value::Null
                    }));
                }
                route.close();
                assert!(route.feedback(1617, 20_000_000_000).is_none());
            }

            #[test]
            fn negotiation_preserves_codec_priority_and_independent_rtp_rate() {
                assert_eq!(
                    negotiated_format(0x1080_0000),
                    AudioFormat {
                        encoding: AudioEncoding::Opus,
                        sample_rate: 48_000,
                        channels: 1,
                        clock_rate: 16_000,
                    }
                );
                assert_eq!(negotiated_format(0x7000_0000).clock_rate, 48_000);
                assert_eq!(
                    negotiated_format(0x00c0_0000),
                    AudioFormat {
                        encoding: AudioEncoding::Aac,
                        sample_rate: 48_000,
                        channels: 2,
                        clock_rate: 48_000,
                    }
                );
                assert_eq!(negotiated_format(4).sample_rate, 8000);
                assert_eq!(
                    negotiated_format(12),
                    AudioFormat {
                        encoding: AudioEncoding::Pcm,
                        sample_rate: 44_100,
                        channels: 2,
                        clock_rate: 44_100,
                    }
                );
            }
        }
    }

    mod packet {
        use carplay_core::media::packet::{self, PacketHandle, Pool};

        #[test]
        fn initialized_prefix_survives_host_roundtrip_and_last_release_reuses_storage() {
            let pool = Pool::new();
            let mut writer = pool.writer(64);
            let address = writer.spare_capacity_mut().as_mut_ptr().cast::<u8>();
            assert_eq!(writer.spare_capacity_mut().len(), 64);
            let mut packet = unsafe {
                std::ptr::copy_nonoverlapping([1, 2, 3, 4].as_ptr(), address, 4);
                writer.finish(4).unwrap()
            };
            packet.bytes_mut()[0] = 9;
            packet.truncate(3);
            packet.truncate(64);
            assert_eq!(packet.bytes(), [9, 2, 3]);
            let handle = packet.into_handle();
            unsafe {
                let restored = PacketHandle::from_non_null(handle.non_null());
                packet::retain(restored);
                packet::release(handle);
                assert_eq!(pool.outstanding(), 1);
                assert_eq!(packet::size(restored), 3);
                assert_eq!(packet::bytes(&restored), [9, 2, 3]);
                packet::release(restored);
            }
            assert_eq!(pool.outstanding(), 0);
            let mut reused = pool.writer(2);
            assert_eq!(
                reused.spare_capacity_mut().as_mut_ptr().cast::<u8>(),
                address
            );
            assert_eq!(reused.spare_capacity_mut().len(), 2);
            reused.recycle();
            assert_eq!(pool.outstanding(), 0);
        }

        #[test]
        fn empty_commit_and_null_handle_keep_their_lifetime_contract() {
            let pool = Pool::new();
            let packet = unsafe { pool.writer(0).finish(0).unwrap() };
            assert!(packet.bytes().is_empty());
            packet.recycle();
            assert_eq!(pool.outstanding(), 0);
            unsafe {
                let null = PacketHandle::from_non_null(None);
                assert!(null.non_null().is_none());
                packet::retain(null);
                assert_eq!(packet::size(null), 0);
                packet::release(null);
            }
        }

        #[test]
        fn reused_storage_cannot_publish_beyond_the_writer_bound() {
            let pool = Pool::new();
            let mut writer = pool.writer(64);
            unsafe {
                std::ptr::write_bytes(writer.spare_capacity_mut().as_mut_ptr().cast::<u8>(), 0, 64);
                writer.finish(64).unwrap().recycle();
                assert!(pool.writer(2).finish(3).is_none());
            }
            assert_eq!(pool.outstanding(), 0);
        }
    }

    mod stats {
        use carplay_core::media::stats::{
            Clock, ReceiveStats, VideoInputSnapshot, VideoInputStats, ANOMALY_MIN_INTERVAL_NS,
            SESSION_REPORT_INTERVAL_NS,
        };
        use std::cell::Cell;

        struct TestClock<'a>(&'a Cell<i64>);

        impl Clock for TestClock<'_> {
            fn now_ns(&self) -> i64 {
                self.0.get()
            }
            fn thread_cpu_ns(&self) -> i64 {
                -1
            }
        }

        #[test]
        fn reporting_preserves_wrap_gaps_and_lazy_extra_callback() {
            let now = Cell::new(0);
            let extra_calls = Cell::new(0);
            let extra = || {
                extra_calls.set(extra_calls.get() + 1);
                " adapter=test".into()
            };
            let mut stats =
                ReceiveStats::new("audio".into(), SESSION_REPORT_INTERVAL_NS, TestClock(&now));
            for sequence in [65535, 0, 2, 0] {
                stats.reading();
                stats.received(12, Some(sequence), None);
                assert!(stats.processed(&extra).is_none());
            }
            assert_eq!(extra_calls.get(), 0);
            now.set(ANOMALY_MIN_INTERVAL_NS);
            stats.decrypted(10_000, 24);
            assert_eq!(stats.now(), now.get());
            let report = stats.processed(&extra).unwrap();
            assert!(report.contains("packets=4 bytes=48"));
            assert!(report.contains("seqForwardGaps=1 lateOrDuplicate=1"));
            assert!(report.contains("decryptAvgUs=10"));
            assert!(report.ends_with(" adapter=test"));
            assert_eq!(extra_calls.get(), 1);
            assert!(stats
                .flush(true, &extra)
                .unwrap()
                .contains("packets=0 bytes=0"));
        }

        #[test]
        fn named_video_window_drains_counters_but_preserves_arrival_history() {
            let mut stats = VideoInputStats::default();
            stats.received(100, 1_000_000_000, Some(20_000_000));
            stats.received(200, 1_030_000_000, Some(-1));
            assert_eq!(
                stats.take(),
                VideoInputSnapshot {
                    received: 2,
                    bytes: 300,
                    active_max_gap: 30_000_000,
                    idle_gaps: 0,
                    idle_max_gap: 0,
                    touch_samples: 1,
                    touch_total_ns: 20_000_000,
                    touch_max_ns: 20_000_000,
                }
            );
            stats.received(50, 3_530_000_000, None);
            assert_eq!(
                stats.take(),
                VideoInputSnapshot {
                    received: 1,
                    bytes: 50,
                    idle_gaps: 1,
                    idle_max_gap: 2_500_000_000,
                    ..VideoInputSnapshot::default()
                }
            );
            assert_eq!(stats.take(), VideoInputSnapshot::default());
        }
    }
}
