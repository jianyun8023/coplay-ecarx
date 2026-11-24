//! Vehicle contracts consumed through the same public API as a future platform crate.

mod vehicle {
    mod p_v3 {
        use carplay_media::vehicle::vehicle_speed::{
            pascd_encode, speed_gear, speed_sample, FormattedSpeedSample, Gear, SpeedSample,
            SpeedSnapshot,
        };
        use carplay_media::vehicle::vehicle_status::VehicleStatus;
        use carplay_media::vehicle::wheel_keys::{
            press_decision, siri_step, PressDecision, PressDisposition, SiriError, SiriEvent,
            SiriOutcome, SiriSnapshot, MIN_DOUBLE_PRESS_GAP_MILLIS, REPEAT_GAP_MILLIS,
        };

        #[test]
        fn speed_snapshots_preserve_gear_clock_precision_and_sample_validation() {
            let first = SpeedSample {
                elapsed_millis: (1i64 << 53) + 1,
                meters_per_second: -0.0,
            };
            assert!(speed_sample(None, first).is_none());
            for gear in [Gear::Park, Gear::Reverse, Gear::Neutral, Gear::Drive] {
                let state = speed_sample(speed_gear(None, Some(gear)), first).unwrap();
                assert_eq!(state.gear, gear);
                assert_eq!(state.samples[0].elapsed_millis, first.elapsed_millis);
                assert!(state.samples[0].meters_per_second.is_sign_negative());
                assert_eq!(
                    speed_gear(Some(state.clone()), Some(gear)),
                    Some(state.clone())
                );
                for other in [Gear::Park, Gear::Reverse, Gear::Neutral, Gear::Drive] {
                    if other != gear {
                        assert!(speed_gear(Some(state.clone()), Some(other))
                            .unwrap()
                            .samples
                            .is_empty());
                    }
                }
                for speed in [f64::NAN, f64::INFINITY, -0.1, 125.1] {
                    let next = speed_sample(
                        Some(state.clone()),
                        SpeedSample {
                            elapsed_millis: first.elapsed_millis + 1,
                            meters_per_second: speed,
                        },
                    )
                    .unwrap();
                    assert_eq!(next.gear, gear);
                    assert!(next.samples.is_empty());
                }
                for elapsed_millis in [-1, first.elapsed_millis - 1] {
                    assert!(speed_sample(
                        Some(state.clone()),
                        SpeedSample {
                            elapsed_millis,
                            meters_per_second: 1.0,
                        }
                    )
                    .unwrap()
                    .samples
                    .is_empty());
                }
                assert!(speed_gear(Some(state), None).is_none());
            }
        }

        #[test]
        fn speed_snapshot_restores_one_bounded_segment_and_preserves_pascd_formatting() {
            let mut state = Some(SpeedSnapshot {
                gear: Gear::Drive,
                samples: Vec::new(),
            });
            for elapsed_millis in 0..1024 {
                state = speed_sample(
                    state,
                    SpeedSample {
                        elapsed_millis,
                        meters_per_second: 125.0,
                    },
                );
            }
            let state = state.unwrap();
            assert_eq!(state.samples.len(), 512);
            assert_eq!(
                (
                    state.samples[0].elapsed_millis,
                    state.samples[511].elapsed_millis
                ),
                (512, 1023)
            );
            let samples = [
                FormattedSpeedSample {
                    offset_seconds: "0.00",
                    meters_per_second: "0.000",
                },
                FormattedSpeedSample {
                    offset_seconds: "0.16",
                    meters_per_second: "0.000",
                },
            ];
            assert_eq!(
                pascd_encode(Gear::Park, "17877.092", &samples).unwrap(),
                "$PASCD,17877.092,C,P,0,2,0.00,0.000,0.16,0.000*54\r\n"
            );
            let formatted = [FormattedSpeedSample {
                offset_seconds: "-0.00",
                meters_per_second: "Infinity",
            }];
            assert!(pascd_encode(Gear::Reverse, "1.000", &formatted)
                .unwrap()
                .starts_with("$PASCD,1.000,C,R,0,1,-0.00,Infinity*"));
            assert!(pascd_encode(Gear::Neutral, "1.000", &[]).is_none());
        }

        #[test]
        fn wheel_press_disposition_distinguishes_absent_pass_and_consumed() {
            assert_eq!(press_decision(None, true, true), PressDecision::Decide);
            assert_eq!(press_decision(None, true, false), PressDecision::Pass);
            assert_eq!(press_decision(None, false, true), PressDecision::Pass);
            assert_eq!(
                press_decision(Some(PressDisposition::Pass), true, true),
                PressDecision::Pass
            );
            for down in [true, false] {
                assert_eq!(
                    press_decision(Some(PressDisposition::Consume), down, false),
                    PressDecision::Consume
                );
            }
        }

        #[test]
        fn siri_snapshots_preserve_shared_clock_boundaries_reset_and_failed_step() {
            assert_eq!((REPEAT_GAP_MILLIS, MIN_DOUBLE_PRESS_GAP_MILLIS), (400, 180));
            let first = siri_step(SiriSnapshot::default(), SiriEvent::SinglePress, 1000).unwrap();
            assert_eq!(first.outcome, SiriOutcome::Consumed);
            let rejected = siri_step(first, SiriEvent::SinglePress, 1399).unwrap();
            assert_eq!(rejected.last_press_millis, Some(1399));
            assert_eq!(rejected.outcome, SiriOutcome::Ignored);
            assert_eq!(
                siri_step(rejected, SiriEvent::SinglePress, 1799)
                    .unwrap()
                    .outcome,
                SiriOutcome::Consumed
            );
            for (gap, outcome) in [
                (0, SiriOutcome::Ignored),
                (179, SiriOutcome::Consumed),
                (180, SiriOutcome::DoublePress),
                (600, SiriOutcome::DoublePress),
                (601, SiriOutcome::Ignored),
            ] {
                let next = siri_step(
                    first,
                    SiriEvent::DoublePress {
                        maximum_gap_millis: 600,
                    },
                    1000 + gap,
                )
                .unwrap();
                assert_eq!(next.outcome, outcome);
                assert_eq!(
                    next.last_press_millis,
                    if outcome == SiriOutcome::DoublePress {
                        None
                    } else {
                        Some(1000 + gap)
                    }
                );
            }
            assert_eq!(
                siri_step(
                    first,
                    SiriEvent::DoublePress {
                        maximum_gap_millis: 179
                    },
                    1180
                ),
                Err(SiriError::InvalidMaximumGap)
            );
            assert_eq!(first.last_press_millis, Some(1000));
            let wrapped = SiriSnapshot {
                last_press_millis: Some(i64::MAX - 89),
                outcome: SiriOutcome::Consumed,
            };
            assert_eq!(
                siri_step(
                    wrapped,
                    SiriEvent::DoublePress {
                        maximum_gap_millis: 600
                    },
                    i64::MIN + 90
                )
                .unwrap()
                .outcome,
                SiriOutcome::DoublePress
            );
            assert_eq!(
                siri_step(first, SiriEvent::Reset, 0).unwrap(),
                SiriSnapshot::default()
            );
        }

        #[test]
        fn vehicle_status_distinguishes_missing_energy_from_zero_and_rejects_overflow() {
            let mut status = VehicleStatus {
                range_km: 36,
                range_warning: false,
                battery_percent: 51.0,
                current_charge_wh: None,
                max_charge_wh: None,
                max_range_km: 600,
                charging: true,
            };
            let payload = status.payload().unwrap();
            assert_eq!(
                payload,
                [
                    0, 6, 0, 3, 0, 36, 0, 5, 0, 6, 0, 0, 6, 0, 11, 0, 36, 0, 5, 0, 15, 0, 0, 8, 0,
                    24, 0, 0, 0xc7, 0x38, 0, 5, 0, 25, 1, 0, 6, 0, 30, 2, 0x58,
                ]
            );
            status.current_charge_wh = Some(0);
            assert_eq!(status.payload().unwrap().len(), payload.len() + 16);
            status.max_charge_wh = Some(u32::MAX as i64 + 1);
            assert!(status.payload().is_none());
            status.max_charge_wh = None;
            status.battery_percent = f64::NAN;
            assert!(status.payload().is_none());
        }
    }

    mod p_v2 {
        use carplay_media::vehicle::{hud, location, route_guidance};

        #[test]
        fn hud_publication_commits_preserve_utf16_and_cleanup_facts() {
            let mut hud = hud::Hud::default();
            assert_eq!(hud.intent(false, true), hud::MapIntent::NoRoute);
            assert!(hud.cruise(true, true));
            assert_eq!(hud.option(99, true), None);
            hud.start_guidance(true, false);
            assert_eq!(hud.intent(false, true), hud::MapIntent::Shown);
            hud.visibility(false);
            assert_eq!(hud.intent(false, true), hud::MapIntent::Hidden);
            hud.idle_visibility(true);
            assert!(!hud.presentation_snapshot().visible);
            let guidance = hud::Guidance {
                turn_id: 1,
                distance_to_next_meters: 12,
                distance_to_destination_meters: 1000,
                eta_remaining_seconds: 99,
                driving_direction: 2,
                status: 3,
                mute_state: 4,
                day_night_mode: 5,
                road: vec![0x8def, 0xd800, 0x540d],
            };
            hud.commit_guidance(Some(guidance.clone()));
            assert_eq!(hud.applied_guidance(), Some(&guidance));
            hud.commit_destination(Some(vec![0x7ec8, 0xd800]));
            assert_eq!(hud.destination(), Some([0x7ec8, 0xd800].as_slice()));
            let mut facts = hud.presentation_snapshot();
            facts.hud_active = true;
            facts.output_touched = true;
            hud.restore_presentation(facts);
            assert_eq!(
                hud.stop_plan(true, true, false),
                hud::StopPlan {
                    needed: true,
                    sdk: true,
                    card: true,
                    arrows: false,
                }
            );
            assert_eq!(hud.refresh(true), hud::Refresh::Current);
            for _ in 0..3 {
                hud.refresh(false);
            }
            assert_eq!(hud.refresh(false), hud::Refresh::Forced);
            hud.stopped();
            assert!(hud.applied_guidance().is_none());
            assert!(!hud.presentation_snapshot().hud_active);
            assert!(hud.presentation_snapshot().output_touched);
        }

        #[test]
        fn hud_retries_and_lane_cache_use_named_plans() {
            let mut hud = hud::Hud::default();
            let mut facts = hud.presentation_snapshot();
            facts.release_stale = true;
            hud.restore_presentation(facts);
            assert_eq!(hud.due(true, false), 0);
            assert_eq!(hud.due(true, true), 2);
            assert!(hud.finished(true, 2, false));
            assert!(hud.presentation_snapshot().release_stale);
            hud.start_guidance(true, false);
            assert_eq!(hud.due(true, true), 0);
            hud.accept_presentation(true);
            assert!(!hud.presentation_snapshot().release_stale);
            assert_eq!(hud.due(false, true), 2);
            assert_eq!(hud.presentation_snapshot().attempts, 0);
            hud.finished(false, 2, false);
            assert_eq!(hud.presentation_snapshot().attempts, 1);
            let mut facts = hud.presentation_snapshot();
            facts.attempts = 30;
            facts.countdown = 0;
            facts.hud_active = true;
            hud.restore_presentation(facts);
            assert_eq!(hud.due(false, true), 10);
            let lanes = vec![hud::Lane {
                number: 1,
                icon_id: 42,
            }];
            for index in 1..40 {
                hud.cache(index, Some(lanes.clone()), 1, 1);
            }
            assert_eq!(hud.cached_lane_indices().len(), 32);
            assert!(hud.cached_lane_indices().contains(&1));
            assert_eq!(
                hud.lanes(false, Some(1), None, Some(1), Some(true)),
                hud::LanePlan::Publish(lanes.clone())
            );
            assert_eq!(hud.selected_lanes(), Some(lanes.as_slice()));
            assert!(hud.applied_lanes().is_none());
            hud.commit_lanes(Some(lanes.clone()));
            assert_eq!(
                hud.lanes(false, Some(1), None, Some(1), Some(true)),
                hud::LanePlan::Unchanged
            );
            assert_eq!(
                hud.lanes(false, Some(1), Some(false), Some(1), Some(true)),
                hud::LanePlan::Clear
            );
            hud.discard_lanes_before(39);
            assert_eq!(hud.cached_lane_indices(), [39]);
            assert!(hud.clear_lanes(false));
            assert_eq!(hud.applied_lanes(), Some(lanes.as_slice()));
            hud.commit_lanes(None);
            hud.clear_cache(true);
            assert!(hud.cached_lane_indices().is_empty());
        }

        #[test]
        fn location_measurements_and_formatted_sentences_have_named_fields() {
            let plan = location::prepare(location::LocationFix {
                latitude: 89.99999999,
                longitude: -179.99999999,
                altitude: Some(-0.0),
                bearing: Some(f64::NAN),
                speed: Some(f64::MAX),
                accuracy: Some(0.1),
            });
            assert_eq!(
                plan.latitude,
                location::Coordinate {
                    degrees: 90.0,
                    minutes: 0.0
                }
            );
            assert_eq!(
                plan.longitude,
                location::Coordinate {
                    degrees: 180.0,
                    minutes: 0.0
                }
            );
            assert!(plan.north && !plan.east);
            assert!(plan.altitude.is_sign_negative());
            assert_eq!(plan.hdop, 0.5);
            assert!(plan.knots.is_infinite());
            assert_eq!(plan.course, None);
            let sentence = location::frame(location::FormattedLocation {
                time: "120405.00",
                date: "051025",
                latitude_degrees: "52",
                latitude_minutes: "31.2005",
                longitude_degrees: "013",
                longitude_minutes: "24.2972",
                hdop: "2.4",
                altitude: "34.6",
                knots: "27.02",
                course: "271.50",
                north: true,
                east: true,
            });
            assert_eq!(sentence, "$GPGGA,120405.00,5231.2005,N,01324.2972,E,1,08,2.4,34.6,M,0.0,M,,*69\r\n$GPRMC,120405.00,A,5231.2005,N,01324.2972,E,27.02,271.50,051025,,*0C\r\n");
        }

        // Build protocol bytes locally; the public owner parses them, without importing source.
        fn fields(values: &[(u16, &[u8])]) -> Vec<u8> {
            values
                .iter()
                .flat_map(|(id, value)| {
                    let mut bytes = ((value.len() + 4) as u16).to_be_bytes().to_vec();
                    bytes.extend(id.to_be_bytes());
                    bytes.extend(*value);
                    bytes
                })
                .collect()
        }

        #[test]
        fn lane_updates_distinguish_clear_from_malformed_and_preserve_order() {
            use route_guidance::{lane_update, Lane, LaneUpdate};
            let lane = fields(&[
                (0, &[0, 2]),
                (1, &[2]),
                (2, &(-90i16).to_be_bytes()),
                (2, &1000i16.to_be_bytes()),
                (2, &[0, 0]),
                (3, &(-1000i16).to_be_bytes()),
            ]);
            let body = fields(&[(0, &[0, 42]), (1, &[0, 21]), (2, &lane)]);
            assert_eq!(
                lane_update(&body),
                Some(LaneUpdate::Lanes {
                    index: 21,
                    lanes: vec![Lane {
                        index: 2,
                        status: 2,
                        highlight: None,
                        angles: vec![-90, 0]
                    }],
                })
            );
            let bad = [lane, fields(&[(2, &[0])])].concat();
            assert_eq!(
                lane_update(&fields(&[(0, &[0, 42]), (1, &[0, 21]), (2, &bad)])),
                None
            );
            assert_eq!(lane_update(&[]), Some(LaneUpdate::Clear));
            assert_eq!(lane_update(&body[..body.len() - 1]), None);
        }

        #[test]
        fn route_snapshot_preserves_expiry_eta_and_phone_diagnostics() {
            use route_guidance::{Change, RouteGuidance};
            let mut route = RouteGuidance::new(30_000_000_000, 3_000_000_000, false);
            assert_eq!(
                route.accept(
                    0x5202,
                    &fields(&[(1, &[0, 7]), (3, &[2]), (4, b" Road\0")]),
                    0,
                    100,
                    false
                ),
                Change::None
            );
            assert_eq!(
                route.accept(
                    0x5201,
                    &fields(&[
                        (1, &[1]),
                        (0x0d, &[0, 7]),
                        (0x0a, &[0, 0, 1, 94]),
                        (4, b"Destination\0"),
                        (6, &60i64.to_be_bytes()),
                        (7, &[0, 0, 3, 232]),
                        (0x10, &[0, 9]),
                        (0x12, &[1]),
                    ]),
                    0,
                    100,
                    false
                ),
                Change::Guidance
            );
            let guidance = route.current(0, false, true).unwrap();
            assert_eq!(
                (guidance.kind, guidance.distance, guidance.road),
                (2, 350, "Road")
            );
            assert_eq!(
                (guidance.remaining_seconds, guidance.arrival),
                (Some(60), Some(160))
            );
            let snapshot = route.snapshot();
            assert_eq!(snapshot.index, 7);
            assert!(snapshot.announced);
            assert_eq!(snapshot.destination, "Destination");
            assert_eq!(
                (snapshot.lane_index, snapshot.lane_showing),
                (Some(9), Some(true))
            );
            assert_eq!(snapshot.remaining_meters, Some(1000));
            assert_eq!(route.phone_age_ms(1_000_000), 1);
            assert!(route.expired(30_000_000_000, false));
            assert!(route.current(30_000_000_000, true, true).is_some());
            assert_eq!(
                route.accept(0x5201, &[0, 3, 0, 1], 30_000_000_000, 0, true),
                Change::None
            );
            assert_eq!(route.snapshot().input_state, None);
            assert!(route.clear("test"));
            assert_eq!(route.snapshot().phone_state, Some(1));
            assert_eq!(route.snapshot().index, -1);
            assert!(route.current(0, true, false).is_none());
            assert!(route.diagnostic_state(0, true).contains("reason=test"));
        }
    }

    mod p_v1 {
        use carplay_media::vehicle::touch_slots::{assign_report, TouchSlots};
        use carplay_media::vehicle::{cluster_arrow, day_night, hid, identification, lane_icon};

        #[test]
        fn conversion_tables_preserve_unknown_and_oem_variants() {
            assert_eq!(cluster_arrow::amap_to_ecarx(11, 3), 123);
            assert_eq!(cluster_arrow::ecarx_to_amap(112), 12);
            assert_eq!(cluster_arrow::apple_to_amap(8, 1), 4);
            assert_eq!(cluster_arrow::arrow_id(8, 0), 105);
            assert_eq!(cluster_arrow::arrow_id(99, 0), 0);
            assert_eq!(day_night::from_adaptapi_day_night(2), Some(true));
            assert_eq!(day_night::from_amap_state(30), Some(false));
            assert_eq!(day_night::from_twilight_property(2), None);
            assert_eq!(lane_icon::for_lane(0, &[], Some(-90)), Some(1));
            assert_eq!(lane_icon::for_lane(2, &[-180, -90, 0], Some(-90)), Some(72));
            assert_eq!(lane_icon::for_lane(3, &[0], None), None);
        }

        #[test]
        fn hid_reports_and_descriptors_keep_the_wire_contract() {
            assert_eq!(hid::index_report(257), [1]);
            assert_eq!(hid::index_press_release(5), [5, 0]);
            assert_eq!(
                hid::knob_report(true, false, true, -200, 128, -1),
                [5, 129, 127, 255]
            );
            assert_eq!(
                hid::touch_report(&[hid::Contact {
                    id: 1,
                    x: 65536.5,
                    y: -1.0,
                    down: true
                }]),
                [0, 0, 0, 0, 0, 0, 1, 1, 1, 0, 0, 0]
            );
            assert_eq!(hid::descriptor(0, 1920, 1080).unwrap().len(), 109);
            for (kind, length) in [(1, 70), (2, 40), (3, 57)] {
                assert_eq!(hid::descriptor(kind, 0, 0).unwrap().len(), length);
            }
            assert!(hid::descriptor(4, 0, 0).is_none());
        }

        #[test]
        fn touch_slots_keep_identity_and_release_at_the_last_position() {
            let mut slots = TouchSlots::new(2);
            let first = hid::Contact {
                id: 7,
                x: 0.5,
                y: 0.25,
                down: true,
            };
            let second = hid::Contact {
                id: 9,
                x: 0.25,
                y: 0.5,
                down: true,
            };
            assert_eq!(
                assign_report(&mut slots, &[first, second], 100.0, 100.0),
                [0, 1, 50, 0, 25, 0, 1, 1, 25, 0, 50, 0]
            );
            assert_eq!(
                assign_report(&mut slots, &[second], 100.0, 100.0),
                [0, 0, 50, 0, 25, 0, 1, 1, 25, 0, 50, 0]
            );
            assert_eq!(
                assign_report(&mut slots, &[first, second], 100.0, 100.0),
                [0, 1, 50, 0, 25, 0, 1, 1, 25, 0, 50, 0]
            );
            assert_eq!(
                assign_report(&mut slots, &[], 100.0, 100.0),
                [0, 0, 50, 0, 25, 0, 1, 0, 25, 0, 50, 0]
            );
        }

        #[test]
        fn identification_groups_preserve_platform_encoded_names_and_connectors() {
            assert_eq!(
                identification::group20(b"T\0", &[1, 4]),
                [
                    0, 6, 0, 0, 0, 3, 0, 6, 0, 1, b'T', 0, 0, 5, 0, 2, 2, 0, 6, 0, 6, b'T', 0, 0,
                    6, 0, 8, b'T', 0, 0, 5, 0, 11, 1, 0, 5, 0, 11, 4
                ]
            );
            assert_eq!(
                identification::group21(b"T\0"),
                [
                    0, 6, 0, 0, 0, 4, 0, 6, 0, 1, b'T', 0, 0, 4, 0, 3, 0, 4, 0, 6, 0, 4, 0, 11, 0,
                    4, 0, 15, 0, 4, 0, 21, 0, 4, 0, 30
                ]
            );
        }
    }
}
