mod media {
    mod audio {
        use carplay_media::media::audio::queue::AudioPacket;
        use carplay_media::media::packet::Pool;
        use std::sync::Arc;

        fn frame(pool: &Arc<Pool>, sample: u32, arrived_ns: i64) -> AudioPacket {
            let mut writer = pool.writer(13);
            unsafe {
                std::ptr::write_bytes(writer.as_mut_ptr(), 0, 13);
                AudioPacket::from_handle(writer.finish(13).into_handle(), sample, arrived_ns)
            }
        }

        mod renderer {
            use carplay_media::media::audio::renderer::{
                Codec, DecodeError, DecodePlan, InputAction, InputPump, InputResult, Processing,
                Renderer, INPUT_TIMEOUT_US,
            };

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
                aac.output_buffer(4).copy_from_slice(&[0; 4]); // No plan/config borrow pins the owner.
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
                use carplay_media::media::audio::uplink::{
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
            use carplay_media::media::audio::aac::{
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
            use carplay_media::media::audio::aaudio::Output;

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
            use carplay_media::media::audio::clock_trim::{learned_trim, ClockTrim, MAX_TRIM};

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
            use carplay_media::media::audio::echo::{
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
            use carplay_media::media::audio::capture::{
                stats::{Dbfs, Stats, StatsEvent},
                Capture,
            };
            use carplay_media::media::audio::echo::{EchoReference, SharedReference};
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
                assert!(capture.enable_echo()); // Links and runs the real Speex owner.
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
                stats.level(&[0, 0, 0, 128, 255, 127, 99]); // Ignore an incomplete sample.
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
            use carplay_media::media::audio::queue::{
                QueueEvent, QueueNotification, QueueOwner, QueuePush,
            };
            use carplay_media::media::packet;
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
            use carplay_media::media::audio::packetizer::{
                advance, frame_millis, opus_clock, plan, PacketCounters, PacketPlan,
            };
            use carplay_media::media::audio::uplink::seal;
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
            use carplay_media::media::audio::uplink::{
                capture_recovery, DatagramSink, RecoveryAction, RecoveryEvent, RecoverySnapshot,
                StandaloneEncoder, Uplink, OPUS_FRAME_SAMPLES, OPUS_PACKET_BYTES,
            };

            #[test]
            fn configuration_replacement_commits_only_after_sender_start() {
                use carplay_media::media::audio::uplink::{ConfigDecision::*, UplinkConfigHandoff};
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
            use carplay_media::media::audio::buffered_state::engine::{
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
            use carplay_media::media::audio::buffered::{
                anchor_reply, control_plan, feedback_reply, frame_length, open_packet, ControlPlan,
                OpenedFrame,
            };
            use carplay_media::media::audio::buffered_state::{BufferedAudio, Control};
            use carplay_media::media::packet;
            use carplay_media::protocols::{bplist::Value, crypto::StreamKey};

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
                                writer.as_mut_ptr(),
                                wire.len(),
                            );
                            writer.finish(wire.len())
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
            use carplay_media::media::audio::queue::QueueOwner;
            use carplay_media::media::audio::route::{
                negotiated_format, AudioEncoding, AudioFormat, AudioRoute, Delivery, Feedback,
            };
            use carplay_media::protocols::bplist::Value;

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
        use carplay_media::media::packet::{self, PacketHandle, Pool};

        #[test]
        fn initialized_prefix_survives_host_roundtrip_and_last_release_reuses_storage() {
            let pool = Pool::new();
            let mut writer = pool.writer(64);
            let address = writer.as_mut_ptr();
            assert_eq!(writer.capacity(), 64);
            let mut packet = unsafe {
                std::ptr::copy_nonoverlapping([1, 2, 3, 4].as_ptr(), address, 4);
                writer.finish(4)
            };
            packet.bytes_mut()[0] = 9;
            packet.truncate(3);
            packet.truncate(64);
            assert_eq!(packet.bytes(), [9, 2, 3]);
            let handle = packet.into_handle();
            unsafe {
                let restored = PacketHandle::from_ptr(handle.as_ptr());
                packet::retain(restored);
                packet::release(handle);
                assert_eq!(pool.outstanding(), 1);
                assert_eq!(packet::size(restored), 3);
                assert_eq!(packet::bytes(restored), [9, 2, 3]);
                packet::release(restored);
            }
            assert_eq!(pool.outstanding(), 0);
            let mut reused = pool.writer(2);
            assert_eq!(reused.as_mut_ptr(), address);
            assert_eq!(reused.capacity(), 2);
            reused.recycle();
            assert_eq!(pool.outstanding(), 0);
        }

        #[test]
        fn empty_commit_and_null_handle_keep_their_lifetime_contract() {
            let pool = Pool::new();
            let packet = unsafe { pool.writer(0).finish(0) };
            assert!(packet.bytes().is_empty());
            packet.recycle();
            assert_eq!(pool.outstanding(), 0);
            unsafe {
                let null = PacketHandle::from_ptr(std::ptr::null_mut());
                assert!(null.as_ptr().is_null());
                packet::retain(null);
                assert_eq!(packet::size(null), 0);
                packet::release(null);
            }
        }

        #[test]
        #[should_panic(expected = "packet write exceeds its capacity")]
        fn reused_storage_cannot_publish_beyond_the_writer_bound() {
            let pool = Pool::new();
            let mut writer = pool.writer(64);
            unsafe {
                std::ptr::write_bytes(writer.as_mut_ptr(), 0, 64);
                writer.finish(64).recycle();
                pool.writer(2).finish(3);
            }
        }
    }

    mod stats {
        use carplay_media::media::stats::{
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
