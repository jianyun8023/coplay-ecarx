//! Per-press disposition and independent Siri time-window rules.
//! Key identity and callback execution stay with the caller; these are values, never references.

pub const REPEAT_GAP_MILLIS: i64 = 400;
pub const MIN_DOUBLE_PRESS_GAP_MILLIS: i64 = 180;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PressDisposition {
    Pass,
    Consume,
}

#[derive(Debug, PartialEq, Eq)]
pub enum PressDecision {
    Pass,
    Consume,
    Decide,
}

pub fn press_decision(
    recorded: Option<PressDisposition>,
    down: bool,
    first: bool,
) -> PressDecision {
    if !down || recorded.is_some() {
        if recorded == Some(PressDisposition::Consume) {
            PressDecision::Consume
        } else {
            PressDecision::Pass
        }
    } else if first {
        PressDecision::Decide
    } else {
        PressDecision::Pass
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum SiriOutcome {
    #[default]
    Ignored,
    Consumed,
    DoublePress,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct SiriSnapshot {
    pub last_press_millis: Option<i64>,
    pub outcome: SiriOutcome,
}

pub enum SiriEvent {
    SinglePress,
    DoublePress { maximum_gap_millis: i64 },
    Reset,
}

#[derive(Debug, PartialEq, Eq)]
pub enum SiriError {
    InvalidMaximumGap,
}

pub fn siri_step(
    snapshot: SiriSnapshot,
    event: SiriEvent,
    now: i64,
) -> Result<SiriSnapshot, SiriError> {
    let last = snapshot.last_press_millis;
    Ok(match event {
        SiriEvent::SinglePress => {
            let opens = last.is_none_or(|last| now.wrapping_sub(last) >= REPEAT_GAP_MILLIS);
            SiriSnapshot {
                last_press_millis: Some(now),
                outcome: if opens {
                    SiriOutcome::Consumed
                } else {
                    SiriOutcome::Ignored
                },
            }
        }
        SiriEvent::DoublePress { maximum_gap_millis } => {
            if maximum_gap_millis < MIN_DOUBLE_PRESS_GAP_MILLIS {
                return Err(SiriError::InvalidMaximumGap);
            }
            let gap = last.map(|last| now.wrapping_sub(last));
            match gap {
                None => SiriSnapshot {
                    last_press_millis: Some(now),
                    outcome: SiriOutcome::Ignored,
                },
                Some(gap) if gap <= 0 || gap > maximum_gap_millis => SiriSnapshot {
                    last_press_millis: Some(now),
                    outcome: SiriOutcome::Ignored,
                },
                Some(gap) if gap < MIN_DOUBLE_PRESS_GAP_MILLIS => SiriSnapshot {
                    last_press_millis: Some(now),
                    outcome: SiriOutcome::Consumed,
                },
                Some(_) => SiriSnapshot {
                    last_press_millis: None,
                    outcome: SiriOutcome::DoublePress,
                },
            }
        }
        SiriEvent::Reset => SiriSnapshot::default(),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn press_records_pass_and_consume_separately_from_absence() {
        assert_eq!(press_decision(None, true, true), PressDecision::Decide);
        assert_eq!(press_decision(None, true, false), PressDecision::Pass);
        assert_eq!(
            press_decision(Some(PressDisposition::Pass), true, true),
            PressDecision::Pass
        );
        assert_eq!(
            press_decision(Some(PressDisposition::Consume), true, false),
            PressDecision::Consume
        );
        assert_eq!(
            press_decision(Some(PressDisposition::Consume), false, false),
            PressDecision::Consume
        );
        assert_eq!(press_decision(None, false, true), PressDecision::Pass);
    }

    #[test]
    fn siri_uses_shared_wrapping_clock_and_rejects_invalid_interval() {
        let first = siri_step(
            SiriSnapshot::default(),
            SiriEvent::SinglePress,
            i64::MAX - 89,
        )
        .unwrap();
        let repeat = siri_step(
            first,
            SiriEvent::DoublePress {
                maximum_gap_millis: 600,
            },
            i64::MIN + 89,
        )
        .unwrap();
        assert_eq!(repeat.outcome, SiriOutcome::Consumed);
        assert_eq!(
            siri_step(
                repeat,
                SiriEvent::DoublePress {
                    maximum_gap_millis: 600
                },
                i64::MIN + 269
            )
            .unwrap(),
            SiriSnapshot {
                last_press_millis: None,
                outcome: SiriOutcome::DoublePress
            }
        );
        assert_eq!(
            siri_step(
                first,
                SiriEvent::DoublePress {
                    maximum_gap_millis: 179
                },
                0
            ),
            Err(SiriError::InvalidMaximumGap)
        );
    }
}
