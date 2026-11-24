mod transport {
    mod ncm {
        use carplay_media::transport::ncm::bulk_io::{
            read_bulk, write_ntb, BulkOutcome, WriteOutcome,
        };
        use carplay_media::transport::ncm::{ntb16_build, ntb16_parse};
        use std::cell::Cell;

        #[test]
        fn closed_before_submission_does_not_call_io_or_consume_a_sequence() {
            assert_eq!(
                read_bulk(&mut [0; 64], || true, |_| panic!("IN after close")),
                Ok(None)
            );
            for opened in [false, true] {
                let mut sequence = 21;
                let mut block = ntb16_build(&[1; 20], sequence, 512).unwrap();
                assert_eq!(
                    write_ntb(
                        &mut block,
                        &mut sequence,
                        opened,
                        || true,
                        |_, _| panic!("OUT after close"),
                    ),
                    Ok(WriteOutcome::Closed)
                );
                assert_eq!(sequence, 21);
            }
        }

        #[test]
        fn close_during_io_wins_over_completion_and_failure() {
            for completion in [
                BulkOutcome::Completed { bytes: 1 },
                BulkOutcome::Interrupted,
                BulkOutcome::TimedOut {
                    message: "timeout".into(),
                },
                BulkOutcome::Failed {
                    message: "disconnected".into(),
                },
            ] {
                let closed = Cell::new(false);
                let mut completion = Some(completion);
                assert_eq!(
                    read_bulk(
                        &mut [0; 64],
                        || closed.get(),
                        |_| {
                            closed.set(true);
                            completion.take().expect("no retry after close")
                        },
                    ),
                    Ok(None)
                );
            }
            for opened in [false, true] {
                for completion in [
                    BulkOutcome::Completed { bytes: 48 },
                    BulkOutcome::Completed { bytes: 1 },
                    BulkOutcome::Interrupted,
                    BulkOutcome::TimedOut {
                        message: "timeout".into(),
                    },
                    BulkOutcome::Failed {
                        message: "disconnected".into(),
                    },
                ] {
                    let closed = Cell::new(false);
                    let mut sequence = u16::MAX;
                    let mut block = ntb16_build(&[1; 20], sequence, 512).unwrap();
                    assert_eq!(
                        write_ntb(
                            &mut block,
                            &mut sequence,
                            opened,
                            || closed.get(),
                            |_, _| {
                                closed.set(true);
                                completion
                            },
                        ),
                        Ok(WriteOutcome::Closed)
                    );
                    assert_eq!(sequence, 0);
                }
            }
        }

        #[test]
        fn interrupted_out_is_not_replayed_and_the_next_frame_uses_the_next_sequence() {
            for opened in [false, true] {
                let mut sequence = u16::MAX;
                let mut submitted = Vec::new();
                for frame_id in [1, 2] {
                    let frame = [frame_id; 20];
                    let mut block = ntb16_build(&frame, sequence, 512).unwrap();
                    let outcome = write_ntb(
                        &mut block,
                        &mut sequence,
                        opened,
                        || false,
                        |block, timeout| {
                            assert_eq!(timeout, if opened { 2_000 } else { 20 });
                            assert_eq!(ntb16_parse(block), vec![frame.as_slice()]);
                            submitted.push(u16::from_le_bytes(block[6..8].try_into().unwrap()));
                            if frame_id == 1 {
                                BulkOutcome::Interrupted
                            } else {
                                BulkOutcome::Completed { bytes: block.len() }
                            }
                        },
                    );
                    assert_eq!(
                        outcome,
                        Ok(if frame_id == 1 {
                            WriteOutcome::Dropped
                        } else {
                            WriteOutcome::Sent
                        })
                    );
                }
                assert_eq!(submitted, [u16::MAX, 0]);
                assert_eq!(sequence, 1);
            }
        }

        #[test]
        fn out_short_completions_and_failures_preserve_startup_and_open_policy() {
            for opened in [false, true] {
                for (completion, expected) in [
                    (BulkOutcome::Completed { bytes: 48 }, Ok(WriteOutcome::Sent)),
                    (
                        BulkOutcome::Completed { bytes: 0 },
                        if opened {
                            Err("NCM write transferred 0 of 48 bytes".into())
                        } else {
                            Ok(WriteOutcome::Dropped)
                        },
                    ),
                    (
                        BulkOutcome::Completed { bytes: 1 },
                        Err("NCM write transferred 1 of 48 bytes".into()),
                    ),
                    (
                        BulkOutcome::TimedOut {
                            message: "timeout".into(),
                        },
                        if opened {
                            Err("NCM bulk-out failed: timeout".into())
                        } else {
                            Ok(WriteOutcome::Dropped)
                        },
                    ),
                    (
                        BulkOutcome::Failed {
                            message: "disconnected".into(),
                        },
                        if opened {
                            Err("NCM bulk-out failed: disconnected".into())
                        } else {
                            Ok(WriteOutcome::Dropped)
                        },
                    ),
                ] {
                    let mut sequence = 17;
                    let mut block = ntb16_build(&[1; 20], sequence, 512).unwrap();
                    let mut calls = 0;
                    assert_eq!(
                        write_ntb(
                            &mut block,
                            &mut sequence,
                            opened,
                            || false,
                            |_, _| {
                                calls += 1;
                                completion
                            },
                        ),
                        expected
                    );
                    assert_eq!(calls, 1);
                    assert_eq!(sequence, 18);
                }
            }
        }

        #[test]
        fn in_retries_only_interruption_and_timeout_and_delivers_only_completed_bytes() {
            let mut completions = [
                BulkOutcome::Interrupted,
                BulkOutcome::TimedOut {
                    message: "timeout".into(),
                },
                BulkOutcome::Completed { bytes: 2 },
            ]
            .into_iter();
            let mut buffer = [0; 64];
            let mut calls = 0;
            let count = read_bulk(
                &mut buffer,
                || false,
                |buffer| {
                    calls += 1;
                    let completion = completions.next().expect("no extra read");
                    buffer.fill(0xaa);
                    if matches!(completion, BulkOutcome::Completed { .. }) {
                        buffer[..2].copy_from_slice(&[0x12, 0x34]);
                    }
                    completion
                },
            )
            .unwrap()
            .unwrap();
            assert_eq!(calls, 3);
            assert_eq!(&buffer[..count], &[0x12, 0x34]);

            let mut calls = 0;
            assert_eq!(
                read_bulk(
                    &mut buffer,
                    || false,
                    |_| {
                        calls += 1;
                        BulkOutcome::Failed {
                            message: "disconnected".into(),
                        }
                    },
                ),
                Err("disconnected".into())
            );
            assert_eq!(calls, 1);
        }
    }

    mod usbmux {
        use carplay_media::transport::usbmux::framer::{Framer, Read};
        use carplay_media::transport::usbmux::tcp::{CloseAction, Tcp, TcpEvent, TcpFailure};
        use carplay_media::transport::usbmux::{
            control, parse_tcp, segment, HandshakeAction, Host, TcpControl,
        };

        #[test]
        fn host_wire_sequence_ports_and_handshake_are_public_contracts() {
            let mut host = Host::new();
            assert_eq!(
                Host::version(),
                [0, 0, 0, 0, 0, 0, 0, 20, 0, 0, 0, 2, 0, 0, 0, 0, 0, 0, 0, 0,]
            );
            for _ in 0..32 {
                assert_eq!(host.handshake(6, 0, 0), HandshakeAction::DiscardStaleTcp);
            }
            assert_eq!(host.handshake(6, 0, 0), HandshakeAction::Reject);
            assert_eq!(host.handshake(0, 20, 2), HandshakeAction::Accept);
            assert_eq!(host.port(&[1, 2]), Some(3));
            let payload = control(3, 62078, 0, 0, TcpControl::Connect);
            let first = host.frame(6, &payload);
            assert_eq!(
                host.frame(6, &payload),
                first,
                "prepare does not commit a send"
            );
            host.sent();
            host.received(42);
            let next = host.frame(6, &payload);
            assert_eq!(&next[12..16], &[0, 1, 0, 42]);
            let mut framer = Framer::new();
            framer.append(&next);
            let Read::Frame(frame) = framer.take() else {
                panic!("expected mux frame")
            };
            assert_eq!(
                (
                    frame.protocol,
                    frame.length,
                    frame.word as u32,
                    frame.sequence
                ),
                (6, 36, 0xfeedface, 1)
            );
            let tcp = parse_tcp(&frame.payload).unwrap();
            assert_eq!(tcp.destination, 62078);
            assert_eq!(tcp.flags, 2);
            assert!(tcp.payload.is_empty());
            assert_eq!(framer.buffered(), 0);
        }

        #[test]
        fn framer_preserves_payload_across_every_split_and_optional_padding() {
            let payload = segment(62078, 1, 7, 1, 0x10, &[0x80, 0xff, 42]);
            let mut wire = Host::version();
            wire.extend_from_slice(&[0; 4]);
            let mut reply = Host::new().frame(6, &payload);
            reply[8..12].copy_from_slice(&0xfacefaceu32.to_be_bytes());
            wire.extend_from_slice(&reply);
            for split in 0..=wire.len() {
                let mut framer = Framer::new();
                let mut frames = Vec::new();
                let mut reports = 0;
                for chunk in [&wire[..split], &wire[split..]] {
                    framer.append(chunk);
                    loop {
                        match framer.take() {
                            Read::More => break,
                            Read::Frame(frame) => frames.push(frame),
                            Read::Report(_) => reports += 1,
                            Read::Rejected(_, reason) => panic!("split {split}: {reason}"),
                        }
                    }
                }
                assert_eq!(frames.len(), 2, "split {split}");
                assert_eq!(frames[1].payload, payload);
                assert_eq!(reports, 1);
                assert_eq!(framer.buffered(), 0);
            }
            let mut framer = Framer::new();
            framer.append(&[0; 16]);
            assert!(matches!(framer.take(), Read::Rejected(0, _)));
        }

        #[test]
        fn tcp_ack_commit_and_retirement_preserve_remaining_payload_order() {
            let mut tcp = Tcp::new(1, 62078);
            assert_eq!(tcp.recv(1), None);
            assert_eq!(
                tcp.receive(0x12, u32::MAX, Vec::new()),
                TcpEvent::AcknowledgeConnect
            );
            assert!(!tcp.status().connected);
            assert_eq!(tcp.ack_sent(), TcpEvent::Connected);
            assert_eq!(
                tcp.receive(0x10, 0, vec![1, 2, 3]),
                TcpEvent::AcknowledgeData
            );
            assert_eq!(tcp.ack_sent(), TcpEvent::None);
            assert_eq!(tcp.receive(0x11, 3, vec![4, 5]), TcpEvent::AcknowledgeData);
            assert_eq!(tcp.ack_sent(), TcpEvent::AcknowledgeFin);
            assert!(!tcp.status().closed);
            assert_eq!(tcp.ack_sent(), TcpEvent::Closed);
            assert_eq!(tcp.recv(2), Some(vec![1, 2]));
            let retired = tcp.retire();
            assert_eq!((retired.source, retired.destination), (1, 62078));
            assert_eq!((retired.sequence, retired.acknowledgement), (1, 6));
            assert!(retired.connected);
            assert_eq!(retired.failure, TcpFailure::None);
            assert_eq!(
                retired.packets().collect::<Vec<_>>(),
                [&[3][..], &[4, 5][..]]
            );
        }

        #[test]
        fn tcp_send_preparation_is_borrowed_wire_and_commits_only_on_success() {
            let mut tcp = Tcp::new(1, 62078);
            tcp.sent(u32::MAX);
            for _ in 0..2 {
                let prepared = tcp.prepare(&[1, 2]);
                assert_eq!((prepared.source, prepared.destination), (1, 62078));
                assert_eq!((prepared.sequence, prepared.acknowledgement), (u32::MAX, 0));
                let packet = parse_tcp(&prepared.segment).unwrap();
                assert_eq!(packet.sequence, u32::MAX);
                assert_eq!(packet.payload, [1, 2]);
                assert_eq!(packet.payload.as_ptr(), prepared.segment[20..].as_ptr());
            }
            tcp.sent(2);
            assert_eq!(
                parse_tcp(&tcp.control(TcpControl::Finish))
                    .unwrap()
                    .sequence,
                1
            );
            for (command, flags) in [
                (TcpControl::Acknowledge, 0x10),
                (TcpControl::Connect, 0x02),
                (TcpControl::Finish, 0x11),
                (TcpControl::Reset, 0x14),
            ] {
                assert_eq!(parse_tcp(&tcp.control(command)).unwrap().flags, flags);
            }
            assert!(parse_tcp(&[0; 19]).is_err());
        }

        #[test]
        fn close_and_reset_do_not_reopen_pending_connections() {
            let mut tcp = Tcp::new(1, 62078);
            assert_eq!(
                tcp.receive(0x12, 5, Vec::new()),
                TcpEvent::AcknowledgeConnect
            );
            assert!(tcp.host_close(true));
            assert_eq!(tcp.ack_sent(), TcpEvent::None);
            assert_eq!(tcp.status().failure, TcpFailure::HostClosed);
            assert!(!tcp.status().connected);
            assert_eq!(tcp.receive(0x17, 10, vec![1]), TcpEvent::Reset);
            assert_eq!(tcp.status().failure, TcpFailure::Reset);
            assert!(!tcp.status().has_received);
            assert_eq!(tcp.recv(1), Some(Vec::new()));
            assert_eq!(tcp.close_plan(false), CloseAction::Finalize);
            for (connected, abort, expected) in [
                (false, false, CloseAction::Finalize),
                (true, false, CloseAction::Finish),
                (false, true, CloseAction::Reset),
            ] {
                let mut tcp = Tcp::new(1, 62078);
                if connected {
                    tcp.receive(0x12, 0, Vec::new());
                    tcp.ack_sent();
                }
                assert_eq!(tcp.close_plan(abort), expected);
                assert_eq!(tcp.close_plan(abort), CloseAction::Finalize);
            }
        }
    }

    mod ncm_fixture {
        use carplay_media::transport::ncm::{
            ethernet_frame, ipv6_payload, ipv6_payload_with_empty, ntb16_build, ntb16_parse,
            ntb16_parse_origin, ConnectionAttempt, Traffic, TrafficCounters,
        };

        #[test]
        fn host_wire_entrypoints_preserve_range_origin_and_empty_payload_semantics() {
            let payload = [1; 20];
            let mut block = ntb16_build(&payload, 12, 512).unwrap();
            assert_eq!(ntb16_parse_origin(&block, false), ntb16_parse(&block));
            block[10..12].copy_from_slice(&0u16.to_le_bytes());
            assert!(ntb16_parse_origin(&block, false).is_empty());
            assert_eq!(ntb16_parse_origin(&block, true), vec![payload.as_slice()]);

            let source = [1, 2, 3, 4, 5, 6];
            let empty = ethernet_frame(&source, &[7; 6], &[]);
            assert!(ipv6_payload(&empty).is_none());
            assert_eq!(
                ipv6_payload_with_empty(&empty, true),
                Some((source, &[][..]))
            );
            assert!(ipv6_payload_with_empty(&empty[..13], true).is_none());
            let frame = ethernet_frame(&source, &[7; 6], &payload);
            let (mac, decoded) = ipv6_payload_with_empty(&frame, true).unwrap();
            assert_eq!(mac, source);
            assert_eq!(decoded, payload);
            assert_eq!(decoded.as_ptr(), frame[14..].as_ptr());
        }

        #[test]
        fn traffic_snapshot_restores_named_values_and_deferred_clock_commit() {
            let mut ipv6 = [0; 60];
            ipv6[0] = 0x60;
            ipv6[6] = 6;
            ipv6[42..44].copy_from_slice(&62078u16.to_be_bytes());
            ipv6[53] = 2;
            let frame = ethernet_frame(&[1; 6], &[2; 6], &ipv6);
            let mut traffic = Traffic::default();
            let port = traffic.receive_header(&frame).unwrap();
            assert_eq!(port, 62078);
            assert_eq!(
                traffic.attempts().collect::<Vec<_>>(),
                [ConnectionAttempt {
                    port,
                    count: 1,
                    last_syn_ns: None,
                }]
            );
            assert!(!traffic.attempt_since(port, 0));
            traffic.record_time(port, i64::MIN);
            traffic.sent();
            let mut restored =
                Traffic::from_snapshot(traffic.counters(), traffic.attempts()).unwrap();
            assert_eq!(
                restored.counters(),
                TrafficCounters {
                    from_iphone: 1,
                    ipv6: 1,
                    ipv4: 0,
                    to_iphone: 1,
                }
            );
            assert_eq!(
                restored.attempts().collect::<Vec<_>>(),
                traffic.attempts().collect::<Vec<_>>()
            );
            assert!(restored.attempt_since(port, i64::MAX));
            assert_eq!(restored.summary(Some(port)), traffic.summary(Some(port)));
            restored.received(&frame, 123);
            assert_eq!(
                restored.attempts().next().unwrap(),
                ConnectionAttempt {
                    port,
                    count: 2,
                    last_syn_ns: Some(123),
                }
            );
        }

        #[test]
        fn traffic_restore_bounds_ports_without_exposing_internal_containers() {
            let attempts: Vec<_> = (0..8)
                .map(|port| ConnectionAttempt {
                    port,
                    count: u32::MAX,
                    last_syn_ns: Some(port as i64),
                })
                .collect();
            let traffic =
                Traffic::from_snapshot(TrafficCounters::default(), attempts.clone()).unwrap();
            assert_eq!(traffic.attempts().collect::<Vec<_>>(), attempts);
            assert!(Traffic::from_snapshot(TrafficCounters::default(), [attempts[0]; 2]).is_none());
            let extra = ConnectionAttempt {
                port: 8,
                count: 1,
                last_syn_ns: None,
            };
            assert!(Traffic::from_snapshot(
                TrafficCounters::default(),
                attempts.into_iter().chain([extra]),
            )
            .is_none());
        }

        #[test]
        fn traffic_counter_and_attempt_wrapping_survive_snapshot_roundtrip() {
            let mut traffic = Traffic::from_snapshot(
                TrafficCounters {
                    from_iphone: u64::MAX,
                    ipv6: u64::MAX,
                    ipv4: 0,
                    to_iphone: u64::MAX,
                },
                [ConnectionAttempt {
                    port: 80,
                    count: u32::MAX,
                    last_syn_ns: None,
                }],
            )
            .unwrap();
            let mut ipv6 = [0; 60];
            ipv6[0] = 0x60;
            ipv6[6] = 6;
            ipv6[42..44].copy_from_slice(&80u16.to_be_bytes());
            ipv6[53] = 2;
            traffic.received(&ethernet_frame(&[1; 6], &[2; 6], &ipv6), 17);
            traffic.sent();
            assert_eq!(traffic.counters(), TrafficCounters::default());
            assert_eq!(
                traffic.attempts().next().unwrap(),
                ConnectionAttempt {
                    port: 80,
                    count: 0,
                    last_syn_ns: Some(17),
                }
            );
        }
    }

    mod lockdown {
        use carplay_media::transport::lockdown::flow::{
            pair_record, service_step, Effect, Pair, PairError, PairEvent, PairSnapshot, PairStage,
            ServiceEffect, ServiceInput, ServiceRejection, ServiceStage,
        };
        use carplay_media::transport::lockdown::xml::{self, Event, Fault, Lexer, Token};
        use carplay_media::transport::lockdown::{
            channel_step, frame, frame_length, remaining, text, timeout, ChannelOperation,
            ChannelResult, ChannelSnapshot, ChannelState, Text, Value,
        };

        struct Tokens(std::vec::IntoIter<Result<Token, Fault>>);

        impl Lexer for Tokens {
            fn next(&mut self, _tag: bool) -> Result<Token, Fault> {
                self.0.next().expect("unexpected lexer read")
            }

            fn integer(&mut self, value: &[u16]) -> Result<Option<i64>, Fault> {
                Ok(String::from_utf16_lossy(value).parse().ok())
            }

            fn data(&mut self, value: &[u16]) -> Result<Text, Fault> {
                Ok(value.to_vec())
            }
        }

        fn token(event: Event, name: &str, value: Option<&str>) -> Result<Token, Fault> {
            Ok(Token {
                event,
                name: text(name),
                value: value.map(text),
                blank: false,
            })
        }

        fn snapshot(stage: PairStage) -> PairSnapshot {
            PairSnapshot {
                stage,
                deadline: 10_000_000_000,
                attempt: 0,
                retry_millis: 0,
                last_sleep_millis: 0,
                label: text("CoPlay"),
                system_buid: text("buid"),
                key: None,
                wifi: None,
                record: None,
                response: None,
            }
        }

        #[test]
        fn values_encode_without_exposing_parser_or_platform_layouts() {
            let value = Value::Dict(vec![
                (text("text"), Value::Text(vec![38, 60, 0xd800])),
                (text("integer"), Value::Int(-42)),
                (text("boolean"), Value::Bool(true)),
                (text("data"), Value::Data(vec![1, 2, 3])),
            ]);
            let encoded = xml::encode(&value).unwrap_or_else(|_| panic!("encode failed"));
            let mut escaped = text("&amp;&lt;");
            escaped.push(0xd800);
            assert!(encoded.windows(escaped.len()).any(|w| w == escaped));
            let readable = String::from_utf16_lossy(&encoded);
            assert!(readable.contains("<integer>-42</integer>"));
            assert!(readable.contains("<true/>"));
            assert!(readable.contains("<data>AQID</data>"));
        }

        #[test]
        fn lexer_contract_parses_values_and_keeps_source_failures_distinct() {
            let mut lexer = Tokens(
                vec![
                    token(Event::StartElement, "plist", None),
                    token(Event::StartElement, "dict", None),
                    token(Event::StartElement, "key", None),
                    token(Event::Text, "", Some("Port")),
                    token(Event::EndElement, "key", None),
                    token(Event::StartElement, "integer", None),
                    token(Event::Text, "", Some("62078")),
                    token(Event::EndElement, "integer", None),
                    token(Event::EndElement, "dict", None),
                    token(Event::EndElement, "plist", None),
                    token(Event::EndDocument, "", None),
                ]
                .into_iter(),
            );
            let Value::Dict(items) =
                xml::parse(&mut lexer).unwrap_or_else(|_| panic!("parse failed"))
            else {
                panic!("expected dictionary")
            };
            assert_eq!(items.len(), 1);
            assert_eq!(items[0].0, text("Port"));
            assert!(matches!(items[0].1, Value::Int(62078)));
            assert!(lexer.0.next().is_none());

            let mut lexer = Tokens(vec![Err(Fault::Source)].into_iter());
            assert!(matches!(xml::parse(&mut lexer), Err(Fault::Source)));
            let mut lexer = Tokens(vec![token(Event::EndDocument, "", None)].into_iter());
            assert!(matches!(
                xml::parse(&mut lexer),
                Err(Fault::Protocol(message)) if message == text("Lockdown plist root must be <plist>")
            ));
        }

        #[test]
        fn channel_close_and_detach_preserve_the_first_terminal_state() {
            for operation in [ChannelOperation::Close, ChannelOperation::Detach] {
                let update = channel_step(
                    ChannelSnapshot {
                        maximum: 4096,
                        state: ChannelState::Open,
                    },
                    operation,
                );
                let next = update.next.expect("open channel transitions");
                assert_eq!(next.maximum, 4096);
                match update.result {
                    ChannelResult::Close(true) => assert_eq!(next.state, ChannelState::Closed),
                    ChannelResult::Detach(ChannelState::Open) => {
                        assert_eq!(next.state, ChannelState::Detached);
                    }
                    _ => panic!("unexpected channel action"),
                }
                for operation in [
                    ChannelOperation::Maximum,
                    ChannelOperation::Close,
                    ChannelOperation::Detach,
                ] {
                    let update = channel_step(
                        ChannelSnapshot {
                            maximum: next.maximum,
                            state: next.state,
                        },
                        operation,
                    );
                    assert!(update.next.is_none());
                    assert!(
                        matches!(
                            update.result,
                            ChannelResult::Maximum(0) | ChannelResult::Close(false)
                        ) || update.result == ChannelResult::Detach(next.state)
                    );
                }
            }
            let update = channel_step(
                ChannelSnapshot {
                    maximum: 4096,
                    state: ChannelState::Open,
                },
                ChannelOperation::Maximum,
            );
            assert_eq!(update.result, ChannelResult::Maximum(4096));
            assert!(update.next.is_none());
        }

        #[test]
        fn framing_and_deadlines_keep_bounds_rounding_and_wrapping() {
            assert_eq!(frame(vec![1, 2, 3], 3).unwrap(), [0, 0, 0, 3, 1, 2, 3]);
            assert_eq!(frame_length([0, 0, 0, 3], 3), Ok(3));
            assert!(frame(Vec::new(), 3).is_err());
            assert!(frame(vec![0; 4], 3).is_err());
            assert!(frame_length([0; 4], 3).is_err());
            assert!(frame_length([0, 0, 0, 4], 3).is_err());
            assert!(timeout(1).is_ok());
            assert!(timeout(300_000).is_ok());
            assert!(timeout(0).is_err());
            assert!(timeout(300_001).is_err());
            assert_eq!(remaining(1_000_001, 0), Some(2));
            assert_eq!(remaining(1, 1), None);
            assert_eq!(remaining(i64::MIN, i64::MAX), Some(1));
        }

        #[test]
        fn pairing_runs_named_actions_and_restores_the_same_snapshot() {
            let mut pair = Pair::from_snapshot(snapshot(PairStage::BeforeConnect));
            assert!(matches!(pair.step(PairEvent::Continue, 0), Effect::Check));
            assert!(matches!(
                pair.step(PairEvent::CancellationChecked { cancelled: false }, 0),
                Effect::Connect(5000)
            ));
            assert!(matches!(
                pair.step(PairEvent::EffectCompleted, 0),
                Effect::Check
            ));
            for (key, response) in [
                ("UntrustedHostBUID", Value::Dict(Vec::new())),
                (
                    "DevicePublicKey",
                    Value::Dict(vec![(text("Value"), Value::Data(vec![1, 2]))]),
                ),
                (
                    "WiFiAddress",
                    Value::Dict(vec![(text("Value"), Value::Text(text("wifi")))]),
                ),
            ] {
                let Effect::Request(Value::Dict(fields), 5000, false) =
                    pair.step(PairEvent::CancellationChecked { cancelled: false }, 0)
                else {
                    panic!("expected bounded request")
                };
                assert!(fields.iter().any(|(name, value)| name == &text("Key")
                    && matches!(value, Value::Text(value) if *value == text(key))));
                let mut state = pair.into_snapshot();
                state.response = Some(response);
                pair = Pair::from_snapshot(state);
                assert!(matches!(pair.step(PairEvent::Response, 0), Effect::Check));
                let effect = pair.step(PairEvent::CancellationChecked { cancelled: false }, 0);
                match key {
                    "UntrustedHostBUID" => {
                        assert!(matches!(effect, Effect::LogSet));
                        assert!(matches!(
                            pair.step(PairEvent::EffectCompleted, 0),
                            Effect::Check
                        ));
                    }
                    "DevicePublicKey" => assert!(matches!(effect, Effect::Check)),
                    _ => assert!(
                        matches!(effect, Effect::Generate(key, wifi) if key == [1, 2] && wifi == text("wifi"))
                    ),
                }
            }
            let mut state = pair.into_snapshot();
            state.record = Some(pair_record(
                vec![1],
                vec![2],
                text("host"),
                vec![3],
                text("buid"),
            ));
            pair = Pair::from_snapshot(state);
            assert!(matches!(
                pair.step(PairEvent::GeneratedRecord, 0),
                Effect::LogPrepared
            ));
            assert!(matches!(
                pair.step(PairEvent::EffectCompleted, 0),
                Effect::Check
            ));
            assert!(matches!(
                pair.step(PairEvent::CancellationChecked { cancelled: false }, 0),
                Effect::LogAttempt(1)
            ));
            assert!(matches!(
                pair.step(PairEvent::EffectCompleted, 0),
                Effect::Request(_, 10_000, true)
            ));
            let mut state = pair.into_snapshot();
            state.response = Some(Value::Dict(vec![(text("EscrowBag"), Value::Data(vec![9]))]));
            pair = Pair::from_snapshot(state);
            assert!(matches!(pair.step(PairEvent::Response, 0), Effect::Check));
            assert!(
                matches!(pair.step(PairEvent::CancellationChecked { cancelled: false }, 0), Effect::Done(Some(bag)) if bag == [9])
            );
            assert_eq!(pair.into_snapshot().attempt, 1);
        }

        #[test]
        fn pairing_trust_wait_and_named_failures_keep_their_policy() {
            let mut state = snapshot(PairStage::PairResponse);
            state.response = Some(Value::Dict(vec![(
                text("Error"),
                Value::Text(text("PairingDialogResponsePending")),
            )]));
            let mut pair = Pair::from_snapshot(state);
            assert!(matches!(
                pair.step(PairEvent::CancellationChecked { cancelled: false }, 0),
                Effect::Trust
            ));
            assert!(matches!(
                pair.step(PairEvent::EffectCompleted, 0),
                Effect::Check
            ));
            for _ in 0..10 {
                assert!(matches!(
                    pair.step(PairEvent::CancellationChecked { cancelled: false }, 0),
                    Effect::Sleep(100)
                ));
                assert!(matches!(
                    pair.step(PairEvent::EffectCompleted, 0),
                    Effect::Check
                ));
            }
            assert_eq!(pair.into_snapshot().stage, PairStage::BeforeAttempt);
            for (event, expected) in [
                (
                    PairEvent::CancellationChecked { cancelled: true },
                    PairError::Cancelled,
                ),
                (PairEvent::SleepInterrupted, PairError::Cancelled),
                (PairEvent::ResponseTimedOut, PairError::TimedOut),
            ] {
                let mut pair = Pair::from_snapshot(snapshot(PairStage::BeforeConnect));
                assert!(
                    matches!(pair.step(event, 0), Effect::Error(reason, _) if reason == expected)
                );
            }
            let mut pair = Pair::from_snapshot(snapshot(PairStage::BeforeConnect));
            assert!(matches!(
                pair.step(
                    PairEvent::CancellationChecked { cancelled: false },
                    10_000_000_000
                ),
                Effect::Error(PairError::TimedOut, _)
            ));
            for (code, expected) in [
                ("UserDeniedPairing", PairError::UserDenied),
                ("PasswordProtected", PairError::PasswordProtected),
                ("UnknownError", PairError::Remote),
            ] {
                let mut state = snapshot(PairStage::PairResponse);
                state.response = Some(Value::Dict(vec![(text("Error"), Value::Text(text(code)))]));
                let mut pair = Pair::from_snapshot(state);
                assert!(
                    matches!(pair.step(PairEvent::CancellationChecked { cancelled: false }, 0), Effect::Error(reason, message) if reason == expected && message == text(code))
                );
            }
        }

        #[test]
        fn service_actions_require_session_tls_and_preserve_structured_rejections() {
            let (stage, effect) = service_step(ServiceInput::ConnectLockdown);
            assert_eq!(stage, ServiceStage::StartSession);
            assert!(matches!(
                effect,
                ServiceEffect::Connect {
                    port: 62078,
                    timeout: 5000
                }
            ));
            let (stage, effect) = service_step(ServiceInput::StartSession {
                label: text("CoPlay"),
                host_id: text("host"),
                system_buid: text("buid"),
            });
            assert_eq!(stage, ServiceStage::SessionResponse);
            assert!(matches!(
                effect,
                ServiceEffect::Request(Value::Dict(_), 5000)
            ));
            for enabled in [false, true] {
                let (stage, effect) = service_step(ServiceInput::SessionResponse(Value::Dict(
                    vec![(text("EnableSessionSSL"), Value::Bool(enabled))],
                )));
                assert_eq!(stage, ServiceStage::StartService);
                if enabled {
                    assert!(matches!(effect, ServiceEffect::EnableTls(5000)));
                } else {
                    assert!(matches!(
                        effect,
                        ServiceEffect::Error(ServiceRejection::Other, _)
                    ));
                }
            }
            let (stage, effect) = service_step(ServiceInput::StartService(text("CarKit")));
            assert_eq!(stage, ServiceStage::ServiceResponse);
            assert!(matches!(
                effect,
                ServiceEffect::Request(Value::Dict(_), 5000)
            ));
            for tls in [false, true] {
                let (stage, effect) =
                    service_step(ServiceInput::ServiceResponse(Value::Dict(vec![
                        (text("Port"), Value::Int(1234)),
                        (text("EnableServiceSSL"), Value::Bool(tls)),
                    ])));
                assert_eq!(stage, ServiceStage::Done);
                assert!(
                    matches!(effect, ServiceEffect::OpenService { port: 1234, timeout: 5000, tls: actual } if actual == tls)
                );
            }
            for (code, reason) in [
                ("InvalidPairRecord", ServiceRejection::InvalidPairRecord),
                ("InvalidHostID", ServiceRejection::InvalidHostId),
                ("Unknown", ServiceRejection::Other),
            ] {
                let (_, effect) = service_step(ServiceInput::ServiceResponse(Value::Dict(vec![(
                    text("Error"),
                    Value::Text(text(code)),
                )])));
                assert!(matches!(effect, ServiceEffect::Error(actual, _) if actual == reason));
            }
            for port in [0, 65536] {
                let (_, effect) = service_step(ServiceInput::ServiceResponse(Value::Dict(vec![(
                    text("Port"),
                    Value::Int(port),
                )])));
                assert!(matches!(
                    effect,
                    ServiceEffect::Error(ServiceRejection::Other, _)
                ));
            }
            let (stage, effect) = service_step(ServiceInput::Done);
            assert_eq!(stage, ServiceStage::Finished);
            assert!(matches!(effect, ServiceEffect::Done));
        }
    }
}
