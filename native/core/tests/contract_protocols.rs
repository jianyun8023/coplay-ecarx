mod protocols {
    fn transcript(text: &str) -> std::collections::BTreeMap<&str, Vec<u8>> {
        text.lines()
            .filter_map(|line| {
                let line = line.trim();
                if line.starts_with('#') || line.is_empty() {
                    return None;
                }
                let (key, hex) = line.split_once('=')?;
                Some((
                    key,
                    hex.as_bytes()
                        .chunks_exact(2)
                        .map(|pair| {
                            u8::from_str_radix(std::str::from_utf8(pair).unwrap(), 16).unwrap()
                        })
                        .collect(),
                ))
            })
            .collect()
    }

    mod timing {
        use carplay_core::protocols::timing::{action, TimingAction, TimingClock};

        #[test]
        fn snapshots_preserve_signed_time_and_wrapping_and_wire_actions() {
            for wall in [i64::MIN, -1, 0, 1_700_000_000_123, i64::MAX] {
                for mono in [i64::MIN, -1, 0, i64::MAX] {
                    let mut clock = TimingClock::new(mono, wall);
                    let request = clock.request(mono);
                    let restored = TimingClock::restore(clock.snapshot()).unwrap();
                    assert_eq!(restored.snapshot(), clock.snapshot());
                    assert_eq!(restored.synced_ntp(mono), clock.synced_ntp(mono));
                    assert_eq!(action(&request, false), TimingAction::Reply);
                    let reply = restored.reply(&request, mono, mono.wrapping_add(1));
                    assert_eq!(&reply[8..16], &request[24..32]);
                    assert_eq!(action(&reply, true), TimingAction::Sample);
                    assert_eq!(action(&reply, false), TimingAction::Ignore);
                    assert_eq!(action(&reply[..31], true), TimingAction::Ignore);
                }
            }
            let mut clock = TimingClock::new(0, 0);
            assert_eq!(
                &clock.request(0)[24..],
                &0x83aa_7e80_0000_0000u64.to_be_bytes()
            );
            let mut invalid = clock.snapshot();
            invalid.delay_index = 8;
            assert!(TimingClock::restore(invalid).is_none());
        }

        #[test]
        fn two_sample_window_steps_then_slews_and_rejects_duplicate_and_slower_samples() {
            let mut clock = TimingClock::new(0, 0);
            let initial = clock.snapshot().offset_ns;
            for (times, skew, latency) in [
                ([0, 10_000_000_000], 5i128 << 32, 1_000_000_000),
                ([20_000_000_000, 30_000_000_000], 1i128 << 28, 1_000_000_000),
                (
                    [40_000_000_000, 50_000_000_000],
                    20i128 << 32,
                    2_000_000_000,
                ),
            ] {
                for now in times {
                    let request = clock.request(now);
                    let mut response = clock.reply(&request, now, now);
                    let sent = u64::from_be_bytes(request[24..].try_into().unwrap());
                    let peer = (sent as i128 + skew + (1i128 << 31)) as u64;
                    response[16..24].copy_from_slice(&peer.to_be_bytes());
                    response[24..].copy_from_slice(&peer.to_be_bytes());
                    clock.sample(&response, now + latency);
                    let once = clock.snapshot();
                    clock.sample(&response, now + latency);
                    assert_eq!(clock.snapshot(), once);
                }
                let expected = if times[0] == 0 {
                    initial + 5_000_000_000
                } else {
                    initial + 5_007_812_500
                };
                assert_eq!(clock.snapshot().offset_ns, expected);
            }
        }
    }

    mod mqtt {
        use carplay_core::protocols::mqtt::observer::{self, ObserverSnapshot, Topic};
        use carplay_core::protocols::mqtt::projection::{Projection, Target, Update};
        use carplay_core::protocols::mqtt::{self, HealthEvent, HealthSnapshot};

        #[test]
        fn publication_state_commits_only_after_ack_and_ids_wrap() {
            let mut owner = Projection::new();
            assert_eq!(owner.update(false), Update::Unchanged);
            assert_eq!(owner.update(true), Update::Enqueue);
            assert_eq!(owner.update(true), Update::Coalesced);
            assert_eq!(owner.plan(), Some(Target::Navigation));
            owner = Projection::restore(owner.snapshot());
            assert_eq!(owner.snapshot().published, None);
            assert_eq!(owner.update(true), Update::Enqueue);
            assert_eq!(owner.plan().unwrap().wire_name(), "carPlayNavigation");
            owner.commit(true);
            assert_eq!(owner.update(true), Update::Unchanged);
            assert_eq!(owner.update(false), Update::Enqueue);
            assert_eq!(owner.plan(), Some(Target::None));
            owner.commit(false);
            for id in 1..=65535 {
                assert_eq!(owner.packet_id(), id);
            }
            assert_eq!(owner.packet_id(), 1);
            let mut health = HealthSnapshot::default();
            health.record(HealthEvent::Connected);
            health.record(HealthEvent::Connected);
            health.record(HealthEvent::PubackTimeout);
            health.subscribed(10);
            assert!(health.report().contains("connections=2 reconnects=1"));
            assert_eq!(
                (health.puback_timeouts, health.subscriptions_rejected),
                (1, 2)
            );
        }

        #[test]
        fn observer_has_named_topics_counters_and_privacy_filtered_summaries() {
            let mut state = ObserverSnapshot::default();
            let first = "naviEvent=firstFrameReady destinationPresent=true";
            let ongoing = "naviEvent=ongoingNavi destinationPresent=true";
            assert!(observer::observe(
                &mut state,
                Topic::OngoingEvent,
                None,
                first,
                false,
                0,
                false,
                ""
            )
            .is_some());
            assert!(observer::observe(
                &mut state,
                Topic::OngoingEvent,
                Some(first),
                ongoing,
                false,
                1,
                false,
                ""
            )
            .is_none());
            assert_eq!(state.topic(Topic::OngoingEvent).count, 2);
            assert!(observer::observe(
                &mut state,
                Topic::OngoingEvent,
                Some(ongoing),
                ongoing,
                true,
                2,
                false,
                ""
            )
            .is_some());
            assert!(state.ongoing_event.retained);
            let summary = observer::summary(
                Topic::NextTurn,
                |_| Some("private-address".encode_utf16().collect()),
                -1,
                0,
            );
            assert!(!summary.contains("private-address"));
            let ack = observer::suback(&[0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 128]).unwrap();
            assert_eq!(ack.accepted, 11);
            assert_eq!(ack.denied, Topic::Eta.name());
            let mut body = Vec::new();
            mqtt::string(&mut body, Topic::Distance.name().as_bytes());
            body.extend_from_slice(b"{}");
            let message = observer::publication(0x31, &body).unwrap().unwrap();
            assert_eq!(message.topic, Topic::Distance);
            assert!(message.retained);
            assert_eq!(message.payload, b"{}");
            assert!(matches!(
                observer::publication(0x32, &body),
                Err(observer::Error::UnexpectedPacket)
            ));
        }

        #[test]
        fn mqtt_wire_lengths_and_packets_keep_existing_limits() {
            assert_eq!(
                mqtt::connect(b"id"),
                b"\x10\x0e\0\x04MQTT\x04\x02\0\0\0\x02id"
            );
            assert_eq!(
                mqtt::publish(0x1234, b"a", b"{}"),
                b"\x32\x07\0\x01a\x12\x34{}"
            );
            let (mut length, mut multiplier) = (0, 1);
            assert_eq!(
                mqtt::length_digit(&mut length, &mut multiplier, 128, usize::MAX),
                Some(false)
            );
            assert_eq!(
                mqtt::length_digit(&mut length, &mut multiplier, 128, usize::MAX),
                Some(false)
            );
            assert_eq!(
                mqtt::length_digit(&mut length, &mut multiplier, 128, usize::MAX),
                None
            );
        }
    }

    mod data_stream {
        use carplay_core::protocols::crypto::StreamKey;
        use carplay_core::protocols::data_stream::{Error, Event, Mode, Owner};

        #[test]
        fn real_encrypted_iap_frame_is_delivered_and_closed_connection_is_ignored() {
            let mut owner = Owner::new(Mode::Iap);
            let connection = owner.begin();
            let mut package = vec![0; 35];
            package[..4].copy_from_slice(&35u32.to_be_bytes());
            package[16..20].copy_from_slice(b"comm");
            package[32..].copy_from_slice(b"iap");
            let header = 35u16.to_le_bytes();
            let sealed = StreamKey::new(&[1; 32])
                .unwrap()
                .seal([0; 12], &header, &package)
                .unwrap();
            let frame = [header.as_slice(), &sealed].concat();
            owner.append(connection, &frame[..10]);
            assert!(owner.next(connection, &[1; 32], &[]).unwrap().is_none());
            owner.append(connection, &frame[10..]);
            let Some(Event::Iap(data)) = owner.next(connection, &[1; 32], &[]).unwrap() else {
                panic!("iap")
            };
            assert_eq!(data, b"iap");
            owner.end(connection);
            owner.append(connection, &frame);
            assert!(owner.next(connection, &[], &[]).unwrap().is_none());
            let mut settings = Owner::new(Mode::Settings);
            let connection = settings.begin();
            settings.append(connection, &frame);
            assert!(matches!(
                settings.next(connection, &[], &[]),
                Err(Error::Key)
            ));
        }
    }

    mod iap2_file_transfer {
        use carplay_core::protocols::iap2_file_transfer::{Append, Completion, Receiver};

        #[test]
        fn short_headers_are_rejected_and_uncommitted_allocations_do_not_share_a_slot() {
            let mut receiver = Receiver::new(100);
            // Truncated header: the length argument alone does not bound header indices.
            let short = receiver.accept(&[7, 4], 12);
            assert_eq!(short.replies, [[7, 2]]);
            assert!(short.allocate.is_none());

            let setup7 = [7, 4, 0, 0, 0, 0, 0, 0, 0, 4, 0, 2];
            let setup8 = [8, 4, 0, 0, 0, 0, 0, 0, 0, 4, 0, 2];
            let first = receiver.accept(&setup7, 12).allocate.unwrap();
            let second = receiver.accept(&setup8, 12).allocate.unwrap();
            assert_ne!(first.slot(), second.slot());

            // `clear` invalidates the earlier view; a late commit must not resurrect it.
            receiver.clear();
            receiver.allocated(second);
            assert!(receiver.snapshot().pending.is_empty());
        }

        fn setup(id: u8, size: u64) -> [u8; 12] {
            let mut header = [0u8; 12];
            header[0] = id;
            header[1] = 4;
            header[2..10].copy_from_slice(&size.to_be_bytes());
            header[10..12].copy_from_slice(&2u16.to_be_bytes());
            header
        }

        #[test]
        fn a_stale_allocation_cannot_commit_a_later_reservation() {
            let mut receiver = Receiver::new(100);
            let stale = receiver.accept(&setup(7, 4), 12).allocate.unwrap();
            let slot = stale.slot();
            receiver.clear();
            let fresh = receiver.accept(&setup(8, 4), 12).allocate.unwrap();
            assert_eq!(fresh.slot(), slot); // the slot number is reused
            receiver.allocated(stale); // stale identity: ignored
            assert!(receiver.snapshot().pending.is_empty());
            receiver.allocated(fresh);
            assert_eq!(receiver.snapshot().pending.len(), 1);
        }

        #[test]
        fn cancelling_returns_the_slot_and_a_repeat_id_replaces_its_reservation() {
            let mut receiver = Receiver::new(100);
            let first = receiver.accept(&setup(9, 4), 12).allocate.unwrap();
            let slot = first.slot();
            receiver.cancelled(first);
            let again = receiver.accept(&setup(10, 4), 12).allocate.unwrap();
            assert_eq!(again.slot(), slot);

            let replaced = receiver.accept(&setup(10, 4), 12);
            assert_eq!(replaced.retired, [slot]);
        }

        #[test]
        fn a_cancel_drops_an_uncommitted_reservation() {
            let mut receiver = Receiver::new(100);
            let allocation = receiver.accept(&setup(11, 4), 12).allocate.unwrap();
            let slot = allocation.slot();
            assert_eq!(receiver.accept(&[11, 2], 2).retired, [slot]);
            receiver.allocated(allocation); // cancelled: must not resurrect
            assert!(receiver.snapshot().pending.is_empty());
        }

        #[test]
        fn an_exhausted_slot_pool_returns_only_a_rejection() {
            let mut receiver = Receiver::new(100);
            let mut held = Vec::new();
            for id in 0..4u8 {
                held.push(receiver.accept(&setup(id, 4), 12).allocate.unwrap());
            }
            let rejected = receiver.accept(&setup(9, 4), 12);
            assert_eq!(rejected.replies, [[9, 2]]);
            assert!(rejected.allocate.is_none());
            for allocation in held {
                receiver.cancelled(allocation);
            }
        }

        #[test]
        fn allocation_commit_and_transfer_snapshots_preserve_partial_progress() {
            let mut receiver = Receiver::new(100);
            let setup = [7, 4, 0, 0, 0, 0, 0, 0, 0, 3, 0, 2];
            let outcome = receiver.accept(&setup, 12);
            assert_eq!(outcome.replies, [[7, 1]]);
            assert!(receiver.snapshot().pending.is_empty());
            let allocation = outcome.allocate.unwrap();
            assert_eq!((allocation.slot(), allocation.capacity()), (0, 3));
            receiver.allocated(allocation);
            receiver = Receiver::restore(receiver.snapshot());
            let outcome = receiver.accept(&[7, 0], 5);
            assert_eq!(
                outcome.append,
                Some(Append {
                    slot: 0,
                    offset: 0,
                    count: 3
                })
            );
            assert_eq!(
                outcome.completed,
                Some(Completion {
                    id: 7,
                    slot: Some(0)
                })
            );
            assert_eq!(outcome.replies, [[7, 5]]);
            assert!(receiver.snapshot().pending.is_empty());
            let allocation = receiver.accept(&setup, 12).allocate.unwrap();
            receiver.allocated(allocation);
            let replacement = receiver.accept(&setup, 12);
            assert_eq!(replacement.retired, [0]);
            assert!(replacement.allocate.is_some()); // uncommitted: must not resurrect the old ID
            assert!(receiver.snapshot().pending.is_empty());
            receiver.clear();
            assert_eq!(receiver.snapshot().maximum, 100);
        }
    }

    mod iap_stream_queue {
        use carplay_core::protocols::iap_stream_queue::{Offer, Queue};

        #[test]
        fn named_snapshot_preserves_split_order_limit_and_terminal_states() {
            let mut queue = Queue::default();
            assert_eq!(
                queue.offer(5, 8),
                Offer::Store {
                    grow: false,
                    slot: 0
                }
            );
            queue.pushed(5, false);
            queue.pushed(7, false);
            queue.popped(5, 8);
            queue.prepend_tail(3, 8);
            let state = queue.snapshot();
            assert_eq!((state.head, state.count, state.bytes), (0, 2, 10));
            queue = Queue::restore(state);
            assert_eq!(queue.offer(1_048_567, 8), Offer::Limit);
            assert!(queue.snapshot().failed);
            assert_eq!(queue.snapshot().bytes, 10);
            assert!(queue.close());
            assert!(queue.snapshot().closed);
            assert!(!queue.close());
            assert!(!queue.fail());
        }
    }

    mod iap2_body {
        use carplay_core::protocols::iap2_body::*;

        #[test]
        fn wire_payloads_and_schema_errors_preserve_order() {
            let parameters = vec![(7, vec![1, 2]), (7, vec![])];
            assert_eq!(
                parse_parameter_list(&encode_parameter_list(&parameters).unwrap()).unwrap(),
                parameters
            );
            let specs = [FieldSpec {
                id: 1,
                kind: Some(2),
                required: true,
                repeated: false,
            }];
            assert_eq!(
                validate_builder(&[Field { id: 9, kind: 2 }], &specs),
                Some(SchemaError::UnknownField { entry_index: 0 })
            );
            assert_eq!(
                validate_builder(&[Field { id: 1, kind: 3 }], &specs),
                Some(SchemaError::TypeMismatch { entry_index: 0 })
            );
            assert_eq!(
                validate_builder(
                    &[Field { id: 1, kind: 2 }, Field { id: 1, kind: 3 }],
                    &specs
                ),
                Some(SchemaError::RepeatedField { entry_index: 0 })
            );
            assert_eq!(
                validate_builder(&[], &specs),
                Some(SchemaError::MissingRequired { spec_index: 0 })
            );
        }
    }

    mod iap2_csm {
        use carplay_core::protocols::iap2_csm::{encode, split, Framer};

        #[test]
        fn fragmented_wire_resynchronizes_and_retains_numeric_message_ids() {
            let wire = encode(false, 65535, &[1, 2, 3]).unwrap();
            assert_eq!(split(&wire, 2).unwrap().concat(), wire);
            let mut framer = Framer::default();
            assert!(framer.offer(&[0, 1]).is_empty());
            let messages: Vec<_> = wire
                .chunks(2)
                .flat_map(|chunk| framer.offer(chunk))
                .collect();
            assert_eq!(messages, vec![(65535, vec![1, 2, 3])]);
        }
    }

    mod iap2_wire {
        use carplay_core::protocols::iap2_wire::{encode_scalar, read_scalar, width};

        #[test]
        fn signed_scalars_and_boolean_wire_modes_are_unchanged() {
            assert_eq!(width(3), Some(2));
            assert_eq!(read_scalar(3, &encode_scalar(3, -32768).unwrap()), -32768);
            assert_eq!(read_scalar(6, &[255; 8]), -1);
            assert_eq!(read_scalar(7, &[2]), 1);
            assert_eq!(read_scalar(8, &[2]), 0);
            assert!(encode_scalar(0, 256).is_err());
        }
    }

    mod iap2_link {
        use carplay_core::protocols::iap2_link::*;

        #[test]
        fn link_queries_drains_and_failures_hide_internal_queues() {
            let mut engine = Engine::new(Config {
                outgoing: 30,
                outgoing_delta: 0,
                acknowledgement_ms: 500,
                zero_acknowledgements: false,
                control_version: 1,
                queued_packets: 64,
                out_of_order_packets: 64,
                output_bytes: 1_048_576,
                events: 256,
            });
            assert_eq!(engine.state(), State::Idle);
            assert!(!engine.writable());
            let sync = engine.synchronization().clone();
            assert_eq!(Synchronization::decode(&sync.encode()), Some(sync));
            engine.start(false, 10);
            assert_eq!(engine.take_output(), [255, 85, 2, 0, 238, 16]);
            assert!(engine.take_output().is_empty());
            assert_eq!(engine.next_deadline(), Some(1010));
            assert_eq!(
                engine.send_session(-1, &vec![0; 65526], 0),
                Err(SendError::InvalidSession)
            );
            engine.feed(&[0; 6], 11);
            assert_eq!(engine.state(), State::Dead);
            assert_eq!(
                engine.poll_event(),
                Some(Event::Dead(Some(LinkFailure::MissingMarker)))
            );
            assert_eq!(engine.poll_event(), None);
            engine.end();
            assert_eq!(engine.next_deadline(), None);
        }
    }

    mod airplay {
        use carplay_core::protocols::airplay::{control, setup};
        use carplay_core::protocols::bplist::Value;

        #[test]
        fn info_configuration_uses_named_display_facts_and_lazy_features() {
            use carplay_core::protocols::airplay::info::*;
            let mut config = Configuration {
                main: Display {
                    width: 1920,
                    height: 1080,
                    width_mm: None,
                    height_mm: None,
                    fps: 30,
                    input: 0,
                    view: Some(Insets {
                        top: 1,
                        bottom: 2,
                        left: 3,
                        right: 4,
                    }),
                    safe: None,
                    draw_outside: None,
                    url: None,
                    features: None,
                    areas: Some(vec![Area {
                        width: 1280,
                        height: 720,
                        x: 0,
                        y: 0,
                        dock: None,
                    }]),
                    initial: 0,
                    corner_masks: None,
                    disable_safe: false,
                },
                cluster: None,
                disable_audio: false,
                rate: 48000,
                microphone: true,
                buffered: true,
                opus_input: true,
                speech_restricted: false,
                call_rate: false,
                hevc: false,
                video: false,
                allowed: true,
                icons: vec![],
                hid: vec![],
                source_version: vec![],
                model: vec![],
                manufacturer: vec![],
                device_id: vec![],
                bt_mac: vec![],
                device_name: vec![],
                right_hand_drive: false,
                oem_label: vec![],
            };
            assert!(matches!(
                build(&config, |_| panic!("disabled video")),
                Ok(Value::Dict(_))
            ));
            config.video = true;
            assert_eq!(
                build(&config, |legacy| {
                    assert_eq!(legacy, features(false));
                    Err("platform conversion")
                }),
                Err("platform conversion")
            );
            assert!(buffered_enabled(true, false));
            assert!(!buffered_enabled(true, true));
            assert!(matches!(view_area(1, 2), Value::Dict(_)));
        }

        #[test]
        fn video_availability_restores_named_state_and_commits_publication() {
            use carplay_core::protocols::airplay::video::*;
            let mut state = Availability::default();
            assert_eq!(
                state.apply(AvailabilityEvent::Desired(true)),
                AvailabilityAction::Pending
            );
            assert_eq!(
                state.apply(AvailabilityEvent::Enabled(true)),
                AvailabilityAction::Pending
            );
            assert_eq!(
                state.apply(AvailabilityEvent::Ready(true)),
                AvailabilityAction::Publish(true)
            );
            state = Availability::restore(state.snapshot());
            assert_eq!(
                state.apply(AvailabilityEvent::Published(true)),
                AvailabilityAction::Unchanged
            );
            assert_eq!(
                state.apply(AvailabilityEvent::Ready(false)),
                AvailabilityAction::Pending
            );
            assert_eq!(state.snapshot().published, None);
            assert_eq!(
                state.apply(AvailabilityEvent::Ready(true)),
                AvailabilityAction::Publish(true)
            );
            assert!(playable_url(
                &"app+1://open".encode_utf16().collect::<Vec<_>>(),
                true
            ));
            assert!(!playable_url(
                &"skd://protected".encode_utf16().collect::<Vec<_>>(),
                true
            ));
            let message = Value::Dict(vec![(
                "item".encode_utf16().collect(),
                Value::Dict(vec![
                    (
                        "Content-Location".encode_utf16().collect(),
                        Value::String("https://video".encode_utf16().collect()),
                    ),
                    (
                        "Start-Position-Seconds".encode_utf16().collect(),
                        Value::Double(1.25),
                    ),
                ]),
            )]);
            let request = play(&message, false).unwrap();
            assert_eq!(request.start_millis, 1250);
            assert_eq!(request.uuid, Value::Null);
            let reply = playback_info(
                Value::Int(1),
                Value::Null,
                Some(PlayerSnapshot {
                    prepared: true,
                    playing: true,
                    position: 1.0,
                    duration: 10.0,
                    buffered: 5.0,
                }),
            );
            assert!(matches!(reply, Value::Dict(_)));
        }

        #[test]
        fn probe_line_and_retry_have_named_results_and_bounded_attempts() {
            use carplay_core::protocols::airplay::bonjour::*;
            let mut line = ProbeLine::new();
            for byte in b"HTTP/1.1 200 OK\r" {
                assert_eq!(line.feed(ProbeInput::Byte(*byte)), Ok(ProbeRead::Pending));
            }
            assert_eq!(
                line.feed(ProbeInput::EndOfLine),
                Ok(ProbeRead::Complete(Some(b"HTTP/1.1 200 OK".to_vec())))
            );
            assert_eq!(
                line.feed(ProbeInput::EndOfStream),
                Ok(ProbeRead::Complete(None))
            );
            assert_eq!(
                line.feed(ProbeInput::EndOfLine),
                Ok(ProbeRead::Complete(Some(vec![])))
            );
            let mut retry = ProbeRetry::default();
            for attempt in 1..=7 {
                assert_eq!(
                    retry.advance(ProbeEvent::Advance, false),
                    ProbeAction::Attempt(attempt)
                );
                retry = ProbeRetry::restore(retry.snapshot()).unwrap();
                assert_eq!(
                    retry.advance(ProbeEvent::Failed, false),
                    if attempt < 7 {
                        ProbeAction::Wait { millis: 1500 }
                    } else {
                        ProbeAction::Stop
                    }
                );
            }
            assert_eq!(retry.advance(ProbeEvent::Advance, false), ProbeAction::Stop);
            assert_eq!(retry.advance(ProbeEvent::Failed, true), ProbeAction::Cancel);
            assert!(ProbeRetry::restore(ProbeRetrySnapshot { attempts: 8 }).is_none());
            let request = connect_probe(ConnectProbe {
                host: "[fe80::1%eth0]".encode_utf16().collect(),
                port: 7000,
                version: "1".encode_utf16().collect(),
                device: "AA:BB".encode_utf16().collect(),
            })
            .unwrap();
            assert!(String::from_utf16(&request)
                .unwrap()
                .contains("Host: [fe80::1]:7000\r\n"));
        }

        #[test]
        fn control_uses_named_commands_and_interpretation() {
            let kind = "duckAudio".encode_utf16().collect::<Vec<_>>();
            assert_eq!(
                control::interpret(&kind, &Value::Dict(vec![])),
                control::Interpretation {
                    noisy: true,
                    duck: Some(true),
                    ui: control::UiRequest::None,
                    navigation_entity: None,
                }
            );
            assert_eq!(
                control::siri_sequence(),
                [control::SiriAction::Request, control::SiriAction::Release]
            );
            let header = control::command(control::Command::Header {
                sequence: 7,
                size: 2,
                stream: Some(-1),
            });
            assert_eq!(header, Value::String(concat!("POST /command RTSP/1.0\r\nX-Apple-StreamID: -1\r\n",
                "Content-Type: application/x-apple-binary-plist\r\nContent-Length: 2\r\nCSeq: 7\r\n\r\n")
                .encode_utf16().collect()));
            assert!(control::keep_alive_supported(&Value::Int(1)));
            assert!(!control::keep_alive_supported(&Value::Int32(1)));
            assert_eq!(control::remote_stream(Some(3), false), None);
        }

        #[test]
        fn setup_microphone_and_unsigned_connection_are_named() {
            assert!(matches!(setup::envelope(true), setup::Envelope::Streams));
            assert!(matches!(setup::envelope(false), setup::Envelope::Peer));
            assert!(
                setup::microphone_plan("default", 100, true, 0, 0, Some(123), Some(false))
                    .is_none()
            );
            let plan = setup::microphone_plan(
                "telephony",
                100,
                true,
                0x10000000,
                960,
                Some(123),
                Some(false),
            )
            .unwrap();
            assert_eq!(plan.port, 123);
            assert!(plan.wait_downlink);
            assert!(plan.bitrate.is_some());
            assert_eq!(
                setup::long_connection(-1),
                setup::ConnectionSlot::UnsignedDecimal(u64::MAX)
            );
            assert_eq!(
                setup::int_connection(-1),
                setup::ConnectionSlot::UnsignedDecimal(u32::MAX as u64)
            );
            assert_eq!(
                setup::unsigned_decimal_string(u64::MAX),
                "18446744073709551615"
            );
            assert_ne!(
                setup::data_stream_key(&[1; 32], "2", setup::INPUT_KEY_LABEL),
                setup::data_stream_key(&[1; 32], "2", setup::OUTPUT_KEY_LABEL)
            );
            let Value::Dict(fields) = setup::buffered_reply(1000) else {
                panic!("reply dict")
            };
            assert_eq!(fields[1].1, Value::Int32(1000));
            assert!(setup::buffered_optional_int_valid(false, None, 4));
            assert!(!setup::buffered_optional_int_valid(true, None, 4));
        }
    }

    mod bplist {
        use carplay_core::protocols::bplist::{decode, encode, Value};

        #[test]
        fn named_wire_values_round_trip_and_depth_is_bounded() {
            let value = Value::Dict(vec![(
                "数据".encode_utf16().collect(),
                Value::Array(vec![
                    Value::Bool(true),
                    Value::Int(u64::MAX),
                    Value::Data(vec![0, 255]),
                    Value::String(vec![0xd800]),
                ]),
            )]);
            assert_eq!(decode(&encode(&value).unwrap()), Ok(value));
            assert!(decode(b"bplist00").is_err());
            let mut deep = Value::Bool(false);
            for _ in 0..33 {
                deep = Value::Array(vec![deep]);
            }
            assert!(decode(&encode(&deep).unwrap()).is_err());
        }
    }

    mod control_cipher {
        use carplay_core::protocols::control_cipher::{ControlCipher, Error};

        #[test]
        fn complete_frames_commit_before_later_authentication_failure() {
            let mut sender = ControlCipher::new(&[7; 32], &[7; 32]);
            let mut receiver = ControlCipher::new(&[7; 32], &[7; 32]);
            let first = sender.encrypt(b"first").unwrap().wire;
            let second = sender.encrypt(b"second").unwrap().wire;
            let mut corrupt = second.clone();
            *corrupt.last_mut().unwrap() ^= 1;
            assert!(matches!(
                receiver.decrypt(&[first, corrupt].concat()),
                Err(Error::AuthFailed)
            ));
            let decrypted = receiver.decrypt(&second).unwrap();
            assert_eq!(decrypted.data, b"second");
            assert_eq!(decrypted.consumed, second.len());
        }

        #[test]
        fn incomplete_frames_defer_key_validation_and_preserve_suffix() {
            let mut invalid = ControlCipher::new(&[], &[]);
            assert_eq!(invalid.decrypt(&[1, 0, 7]).unwrap().consumed, 0);
            assert!(matches!(invalid.decrypt(&[0; 18]), Err(Error::InvalidKey)));
            let mut sender = ControlCipher::new(&[8; 32], &[8; 32]);
            let mut receiver = ControlCipher::new(&[8; 32], &[8; 32]);
            let wire = sender.encrypt(&[]).unwrap().wire;
            let decrypted = receiver
                .decrypt(&[wire.as_slice(), &[1, 0, 9]].concat())
                .unwrap();
            assert!(decrypted.data.is_empty());
            assert_eq!(decrypted.consumed, wire.len());
        }
    }

    mod rtsp {
        use carplay_core::protocols::control_cipher::{ControlCipher, Error};
        use carplay_core::protocols::rtsp::{parse, response, Input, MAX_HEADER_BYTES};

        #[test]
        fn delivery_failure_retains_complete_requests_until_the_whole_result_exists() {
            let first = b"POST /one RTSP/1.0\r\nContent-Length: 2\r\n\r\nab";
            let mut input = Input::default();
            input
                .receive(&[first.as_slice(), b"GET /two"].concat(), None)
                .unwrap();
            assert_eq!(
                input.deliver::<()>(|requests| {
                    assert_eq!(requests.len(), 1);
                    assert_eq!(requests[0].body, b"ab");
                    None
                }),
                Ok(None)
            );
            input.receive(b" RTSP/1.0\r\n\r\n", None).unwrap();
            assert_eq!(
                input.deliver(|requests| Some(
                    requests
                        .iter()
                        .map(|request| request.path.clone())
                        .collect::<Vec<_>>()
                )),
                Ok(Some(vec!["/one".into(), "/two".into()]))
            );
            assert_eq!(input.deliver(|requests| Some(requests.len())), Ok(Some(0)));
            input
                .receive(&vec![b'x'; MAX_HEADER_BYTES + 1], None)
                .unwrap();
            let failure = input.deliver::<()>(|_| panic!("parse failure must skip materializer"));
            assert!(failure.is_err());
            assert_eq!(
                input.deliver::<()>(|_| panic!("retained invalid input")),
                failure
            );
        }

        #[test]
        fn encrypted_residue_and_stateless_suffix_remain_owned_by_the_reader() {
            let wire = b"OPTIONS * RTSP/1.0\r\n\r\n";
            let mut sender = ControlCipher::new(&[9; 32], &[9; 32]);
            let mut receiver = ControlCipher::new(&[9; 32], &[9; 32]);
            let encrypted = sender.encrypt(wire).unwrap().wire;
            let mut input = Input::default();
            input.receive(&encrypted[..5], Some(&mut receiver)).unwrap();
            assert_eq!(input.pending_encrypted_len(), 5);
            input.receive(&encrypted[5..], Some(&mut receiver)).unwrap();
            assert_eq!(input.pending_encrypted_len(), 0);
            assert_eq!(
                input.deliver(|requests| Some(requests[0].method.clone())),
                Ok(Some("OPTIONS".into()))
            );
            let mut bad = sender.encrypt(wire).unwrap().wire;
            *bad.last_mut().unwrap() ^= 1;
            assert_eq!(
                input.receive(&bad, Some(&mut receiver)),
                Err(Error::AuthFailed)
            );
            assert_eq!(input.pending_encrypted_len(), bad.len());
            let bytes = [wire.as_slice(), b"GET /unfinished"].concat();
            assert_eq!(parse(&bytes).unwrap().rest, b"GET /unfinished");
            assert_eq!(
                response("RTSP/1.0", 200, None, Some("4"), vec![], b"ok"),
                b"RTSP/1.0 200 OK\r\nCSeq: 4\r\nContent-Length: 2\r\n\r\nok"
            );
        }
    }

    mod auth_setup {
        use carplay_core::protocols::auth_setup::{Certificates, Challenge, Error, Sap, Start};
        use carplay_core::protocols::crypto::KeyPair;

        #[test]
        fn malformed_start_skips_entropy_and_random_failure_precedes_agreement() {
            for body in [vec![], vec![1; 32], vec![0; 33], vec![1; 34]] {
                assert!(matches!(
                    Sap::start(&|_| panic!("entropy"), &body),
                    Ok(Start::Ignored)
                ));
            }
            let mut request = [0; 33];
            request[0] = 1;
            assert!(matches!(
                Sap::start(&|_| false, &request),
                Err(Error::Random)
            ));
            assert!(matches!(
                Sap::start(
                    &|buffer| {
                        buffer.fill(1);
                        true
                    },
                    &request
                ),
                Err(Error::Agreement)
            ));
        }

        #[test]
        fn certificate_and_signing_capabilities_keep_wire_order() {
            let peer = KeyPair::x25519([2; 32]).public;
            let public = KeyPair::x25519([1; 32]).public;
            let request = [&[1][..], &peer].concat();
            let Start::Ready(sap) = Sap::start(
                &|buffer| {
                    buffer.fill(1);
                    true
                },
                &request,
            )
            .unwrap() else {
                panic!("ready")
            };
            assert_eq!(
                sap.challenge(Challenge::BaaTranscript),
                [&public[..], &peer].concat()
            );
            assert_eq!(sap.challenge(Challenge::MfiSha1).len(), 20);
            assert_eq!(sap.challenge(Challenge::MfiSha256).len(), 32);
            // Certificate bytes are supplied after signing, matching platform callback order.
            let signature = sap.encrypt(b"signed challenge".to_vec());
            let mfi = sap.response(
                Certificates::Mfi {
                    certificate: b"leaf",
                },
                signature,
            );
            assert_eq!(&mfi.wire[..32], public);
            assert_eq!(&mfi.wire[32..40], b"\0\0\0\x04leaf");
            assert_eq!(&mfi.wire[40..44], &16u32.to_be_bytes());
            let baa = sap.response(
                Certificates::Baa {
                    leaf: b"leaf",
                    intermediate: b"issuer",
                },
                sap.encrypt(b"signed challenge".to_vec()),
            );
            assert_eq!(&baa.wire[..mfi.wire.len()], mfi.wire);
            assert_eq!(
                &baa.wire[mfi.wire.len()..],
                b"\0\0\0\x0d\xe1\x44baIC\x76issuer"
            );
        }
    }

    mod pair_setup {
        use carplay_core::protocols::pair_setup::{PairSetup, Step};

        #[test]
        fn transcript_suspends_for_persistence_before_completing() {
            let fixture = super::transcript(include_str!(
                "../../../shared/src/test/resources/pair-setup-transcript.properties"
            ));
            let mut owner = PairSetup::new(
                fixture["accessory_seed"].clone(),
                fixture["accessory_public"].clone(),
                fixture["accessory_id"].clone(),
            );
            let calls = std::cell::Cell::new(0);
            let Step::Reply(m2) = owner.handle(
                &|buffer| {
                    calls.set(calls.get() + 1);
                    buffer.copy_from_slice(
                        &fixture[match calls.get() {
                            1 => "srp_salt",
                            2 => "srp_b_private",
                            _ => panic!("extra entropy"),
                        }],
                    );
                    true
                },
                &fixture["m1_request"],
            ) else {
                panic!("M2 reply")
            };
            assert_eq!(calls.get(), 2);
            assert_eq!(m2, fixture["expected_m2"]);
            let Step::Reply(m4) = owner.handle(&|_| panic!("M3 entropy"), &fixture["m3_request"])
            else {
                panic!("M4 reply")
            };
            assert_eq!(m4, fixture["expected_m4"]);
            let Step::Save(failed) =
                owner.handle(&|_| panic!("M5 entropy"), &fixture["m5_request"])
            else {
                panic!("save")
            };
            assert_eq!(failed.save_failed(), [6, 1, 5, 7, 1, 2]);
            assert!(!owner.complete());
            let Step::Save(enrollment) =
                owner.handle(&|_| panic!("M5 entropy"), &fixture["m5_request"])
            else {
                panic!("save")
            };
            assert_eq!(enrollment.controller_id, fixture["controller_id"]);
            assert_eq!(enrollment.controller_key, fixture["controller_public"]);
            assert!(!owner.complete());
            // A reentrant M1 may replace the challenge while this request is being saved.
            assert!(matches!(
                owner.handle(
                    &|buffer| {
                        buffer.fill(9);
                        true
                    },
                    &fixture["m1_request"]
                ),
                Step::Reply(_)
            ));
            assert_eq!(owner.saved(enrollment), fixture["expected_m6"]);
            assert!(owner.complete());
        }

        #[test]
        fn salt_failure_precedes_private_entropy_and_other_steps_are_lazy() {
            let mut owner = PairSetup::new(vec![1; 32], vec![2; 32], b"id".to_vec());
            for (request, state) in [(&[][..], 0), (&[6, 1, 3][..], 4), (&[6, 1, 5][..], 6)] {
                let Step::Reply(reply) = owner.handle(&|_| panic!("unexpected entropy"), request)
                else {
                    panic!("reply")
                };
                assert_eq!(reply, [6, 1, state, 7, 1, 2]);
            }
            let calls = std::cell::Cell::new(0);
            let Step::Reply(reply) = owner.handle(
                &|buffer| {
                    calls.set(calls.get() + 1);
                    assert_eq!(buffer.len(), 16);
                    false
                },
                &[6, 1, 1],
            ) else {
                panic!("reply")
            };
            assert_eq!(calls.get(), 1);
            assert_eq!(reply, [6, 1, 1, 7, 1, 2]);
            assert!(!owner.complete());
        }
    }

    mod pair_verify {
        use carplay_core::protocols::pair_verify::{ControlKeys, PairVerify};

        #[test]
        fn transcript_verifies_and_failed_restart_retains_named_keys() {
            let fixture = super::transcript(include_str!(
                "../../../shared/src/test/resources/pair-verify-transcript.properties"
            ));
            let mut owner = PairVerify::new(
                fixture["accessory_seed"].clone(),
                fixture["accessory_id"].clone(),
            );
            assert!(!owner.verified());
            assert!(owner.shared_secret().is_none());
            let m2 = owner.handle(
                &|buffer| {
                    buffer.copy_from_slice(&fixture["ephemeral_scalar"]);
                    true
                },
                &fixture["m1_request"],
                |_| panic!("M1 lookup"),
            );
            assert_eq!(m2, fixture["expected_m2"]);
            let secret = *owner.shared_secret().unwrap();
            let m4 = owner.handle(&|_| panic!("M3 entropy"), &fixture["m3_request"], |id| {
                assert_eq!(id, fixture["controller_id"]);
                Some(fixture["controller_public"].clone())
            });
            assert_eq!(m4, fixture["expected_m4"]);
            let keys = ControlKeys {
                read: fixture["control_read_key"].as_slice().try_into().unwrap(),
                write: fixture["control_write_key"].as_slice().try_into().unwrap(),
            };
            assert!(owner.verified());
            assert_eq!(owner.control_keys(), Some(&keys));
            assert_eq!(
                owner.controller_id(),
                Some(fixture["controller_id"].as_slice())
            );
            assert_eq!(
                owner.handle(&|_| false, &fixture["m1_request"], |_| None),
                [6, 1, 1, 7, 1, 2]
            );
            assert_eq!(owner.shared_secret(), Some(&secret));
            assert_eq!(owner.control_keys(), Some(&keys));
            assert!(owner.verified());
        }

        #[test]
        fn malformed_requests_short_circuit_entropy_and_lookup() {
            let mut owner = PairVerify::new(vec![5; 31], b"accessory".to_vec());
            for (request, state) in [
                (&[][..], 0),
                (&[6, 1, 1][..], 2),
                (&[6, 1, 3][..], 4),
                (&[6, 1, 3, 5, 0][..], 4),
            ] {
                assert_eq!(
                    owner.handle(&|_| panic!("unexpected entropy"), request, |_| panic!(
                        "unexpected lookup"
                    )),
                    [6, 1, state, 7, 1, 2]
                );
            }
            let calls = std::cell::Cell::new(0);
            assert_eq!(
                owner.handle(
                    &|buffer| {
                        calls.set(calls.get() + 1);
                        buffer.fill(1);
                        true
                    },
                    &[6, 1, 1, 3, 0],
                    |_| panic!("invalid peer lookup")
                ),
                [6, 1, 1, 7, 1, 2]
            );
            assert_eq!(calls.get(), 1);
            assert!(!owner.verified());
        }
    }

    mod crypto {
        use carplay_core::protocols::crypto::{
            controller_public_key, derive, ecdsa_der_to_raw, ecdsa_raw_to_der, ed25519_sign,
            ed25519_verify, random32, x25519_shared, KeyPair, SecureRandom, Sha512, SignatureError,
            StreamKey, TAG_LEN,
        };
        use std::cell::Cell;

        #[test]
        fn entropy_is_injected_once_and_partial_failure_is_discarded() {
            let calls = Cell::new(0);
            let fill = |buffer: &mut [u8]| {
                calls.set(calls.get() + 1);
                buffer.fill(42);
                true
            };
            let random: SecureRandom<'_> = &fill;
            assert_eq!(random32(random), Some([42; 32]));
            assert_eq!(calls.get(), 1);
            assert_eq!(
                random32(&|buffer| {
                    buffer[0] = 99;
                    false
                }),
                None
            );
        }

        #[test]
        fn named_keys_agree_and_verify_without_exposing_crypto_implementation() {
            let left = KeyPair::x25519([1; 32]);
            let right = KeyPair::x25519([2; 32]);
            assert_eq!(
                x25519_shared(left.private, right.public),
                x25519_shared(right.private, left.public)
            );
            assert_eq!(x25519_shared(left.private, [0; 32]), None);
            let signer = KeyPair::ed25519([3; 32]).unwrap();
            let signed = ed25519_sign(&signer.private, b"contract");
            let key = controller_public_key(&signer.public).unwrap();
            assert!(ed25519_verify(key, b"contract", &signed));
            assert!(!ed25519_verify(key, b"changed", &signed));
        }

        #[test]
        fn stream_open_is_in_place_and_authentication_failure_wipes_plaintext() {
            let key = StreamKey::new(&[7; 32]).unwrap();
            let mut sealed = key
                .seal_owned([0; 12], b"header", b"payload".to_vec())
                .unwrap();
            assert_eq!(sealed.len(), 7 + TAG_LEN);
            let pointer = sealed.as_ptr();
            assert_eq!(key.open([0; 12], b"header", &mut sealed), Some(7));
            assert_eq!(sealed.as_ptr(), pointer);
            assert_eq!(&sealed[..7], b"payload");
            let mut damaged = key.seal([1; 12], b"header", b"payload").unwrap();
            damaged[0] ^= 1;
            assert_eq!(key.open([1; 12], b"header", &mut damaged), None);
            assert_eq!(&damaged[..7], &[0; 7]);
            assert!(StreamKey::new(&[0; 31]).is_none());
        }

        #[test]
        fn hash_derivation_and_signature_conversion_keep_named_results() {
            let mut parts = Sha512::new();
            parts.update(b"ab");
            parts.update(b"c");
            let mut whole = Sha512::new();
            whole.update(b"abc");
            assert_eq!(parts.finish(), whole.finish());
            let mut short = [0; 32];
            let mut long = [0; 64];
            derive(b"input", b"salt", b"info", &mut short);
            derive(b"input", b"salt", b"info", &mut long);
            assert_eq!(short, long[..32]);
            let raw = [0x80; 64];
            assert_eq!(ecdsa_der_to_raw(&ecdsa_raw_to_der(&raw).unwrap()), Ok(raw));
            assert_eq!(ecdsa_raw_to_der(&[0; 63]), Err(SignatureError::RawSize));
        }
    }
}
