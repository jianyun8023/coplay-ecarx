//! Apple `$PASCD` layout and speed batches. The platform supplies Formatter output.

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Gear {
    Park,
    Reverse,
    Neutral,
    Drive,
}

pub struct FormattedSpeedSample<'a> {
    pub offset_seconds: &'a str,
    pub meters_per_second: &'a str,
}

pub fn pascd_encode(
    gear: Gear,
    start_time: &str,
    samples: &[FormattedSpeedSample<'_>],
) -> Option<String> {
    if samples.is_empty() {
        return None;
    }
    let gear = match gear {
        Gear::Park => 'P',
        Gear::Reverse => 'R',
        Gear::Neutral => 'N',
        Gear::Drive => 'D',
    };
    let mut body = format!("PASCD,{start_time},C,{gear},0,{}", samples.len());
    for sample in samples {
        body.push(',');
        body.push_str(sample.offset_seconds);
        body.push(',');
        body.push_str(sample.meters_per_second);
    }
    let checksum = body.bytes().fold(0u8, |acc, byte| acc ^ byte);
    Some(format!("${body}*{checksum:02X}\r\n"))
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SpeedSample {
    pub elapsed_millis: i64,
    pub meters_per_second: f64,
}

/// Owned value for one gear segment. `None` is unknown gear; an empty sample list is known gear.
/// This is the state itself, restored from platform storage without a second owner or registry.
#[derive(Debug, Clone, PartialEq)]
pub struct SpeedSnapshot {
    pub gear: Gear,
    pub samples: Vec<SpeedSample>,
}

/// A gear transition discards the previous segment: PASCD has one gear for its entire batch.
pub fn speed_gear(state: Option<SpeedSnapshot>, gear: Option<Gear>) -> Option<SpeedSnapshot> {
    let gear = gear?;
    match state {
        Some(state) if state.gear == gear => Some(state),
        _ => Some(SpeedSnapshot {
            gear,
            samples: Vec::new(),
        }),
    }
}

pub fn speed_sample(state: Option<SpeedSnapshot>, sample: SpeedSample) -> Option<SpeedSnapshot> {
    let mut state = state?;
    if sample.elapsed_millis < 0
        || !sample.meters_per_second.is_finite()
        || !(0.0..=125.0).contains(&sample.meters_per_second)
        || state
            .samples
            .last()
            .is_some_and(|last| sample.elapsed_millis < last.elapsed_millis)
    {
        state.samples.clear();
        return Some(state);
    }
    // Keep a bounded latest batch if the control consumer stalls. 512 worst-width timestamp /
    // speed pairs still fit well below an iAP2 parameter's 65,531-byte payload budget.
    if state.samples.len() >= 512 {
        state.samples.remove(0);
    }
    state.samples.push(sample);
    Some(state)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pinned_head_unit_layout_and_checksum_match() {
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
    }

    #[test]
    fn platform_formatted_values_are_preserved_and_empty_batches_rejected() {
        let samples = [
            FormattedSpeedSample {
                offset_seconds: "-0.00",
                meters_per_second: "-0.000",
            },
            FormattedSpeedSample {
                offset_seconds: "1.01",
                meters_per_second: "Infinity",
            },
        ];
        assert!(pascd_encode(Gear::Drive, "1.000", &samples)
            .unwrap()
            .starts_with("$PASCD,1.000,C,D,0,2,-0.00,-0.000,1.01,Infinity*"));
        assert!(pascd_encode(Gear::Park, "1.000", &[]).is_none());
    }

    #[test]
    fn speed_batches_preserve_meters_per_second_and_do_not_mix_gears() {
        let first = SpeedSample {
            elapsed_millis: 1000,
            meters_per_second: 10.0,
        };
        let second = SpeedSample {
            elapsed_millis: 1250,
            meters_per_second: 0.0,
        };
        assert!(speed_sample(None, first).is_none());
        let drive = speed_sample(speed_gear(None, Some(Gear::Drive)), first);
        let drive = speed_sample(drive, second).unwrap();
        assert_eq!(drive.samples, [first, second]);
        assert_eq!(
            speed_gear(Some(drive.clone()), Some(Gear::Drive)),
            Some(drive.clone())
        );
        assert!(speed_gear(Some(drive.clone()), Some(Gear::Reverse))
            .unwrap()
            .samples
            .is_empty());
        assert!(speed_gear(Some(drive), None).is_none());
    }

    #[test]
    fn invalid_speed_or_clock_clears_pending_samples_without_inventing_zero() {
        let state = speed_sample(
            speed_gear(None, Some(Gear::Park)),
            SpeedSample {
                elapsed_millis: 2000,
                meters_per_second: 0.0,
            },
        );
        for value in [f64::NAN, f64::INFINITY, -0.1, 125.1] {
            let next = speed_sample(
                state.clone(),
                SpeedSample {
                    elapsed_millis: 2100,
                    meters_per_second: value,
                },
            )
            .unwrap();
            assert_eq!(next.gear, Gear::Park);
            assert!(next.samples.is_empty());
        }
        for time in [1999, -1] {
            assert!(speed_sample(
                state.clone(),
                SpeedSample {
                    elapsed_millis: time,
                    meters_per_second: 1.0
                }
            )
            .unwrap()
            .samples
            .is_empty());
        }
        let max = SpeedSample {
            elapsed_millis: 0,
            meters_per_second: 125.0,
        };
        assert_eq!(
            speed_sample(speed_gear(None, Some(Gear::Neutral)), max)
                .unwrap()
                .samples,
            [max]
        );
    }

    #[test]
    fn stalled_consumer_retains_only_a_wire_sized_latest_batch() {
        let mut state = speed_gear(None, Some(Gear::Drive));
        for time in 0..1024 {
            state = speed_sample(
                state,
                SpeedSample {
                    elapsed_millis: time,
                    meters_per_second: 125.0,
                },
            );
        }
        let snapshot = state.unwrap();
        assert_eq!(snapshot.samples.len(), 512);
        assert_eq!(snapshot.samples[0].elapsed_millis, 512);
        assert_eq!(snapshot.samples[511].elapsed_millis, 1023);
    }
}
