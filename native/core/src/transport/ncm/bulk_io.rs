//! Local bulk completion policy. The platform submits transfers, waits and handles cancellation;
//! callbacks report normalized completions and whether close won.
//!
//! The callers live in the platform NCM data plane (`platform::transport::ncm_engine`), which is
//! compiled only on Android/Linux; the module stays unconditional so its tests keep running on the
//! host, where the non-test lib build has no caller.
#![allow(dead_code)]

const WRITE_TIMEOUT_MS: u32 = 2_000;
/// Preserve startup's short NAK window and drop policy until the first accepted OUT frame.
const NOT_READY_WRITE_TIMEOUT_MS: u32 = 20;

/// Platform-normalized completion. Only Completed carries a known transferred byte count;
/// interruption/failure leaves progress unknown, never implicitly zero. Messages are diagnostic
/// text from the platform, not inputs to policy classification.
#[derive(Debug, PartialEq, Eq)]
pub enum BulkOutcome {
    Completed { bytes: usize },
    Interrupted,
    TimedOut { message: String },
    Failed { message: String },
}

/// None means close won. Interruption/timeout request another IN, not a replay of lost bytes.
/// Failed completions provide no valid byte count, so never feed that buffer to the reassembler.
/// The platform supplies a completed byte count bounded by `buffer.len()`.
pub fn read_bulk(
    buffer: &mut [u8],
    mut closed: impl FnMut() -> bool,
    mut transfer: impl FnMut(&mut [u8]) -> BulkOutcome,
) -> Result<Option<usize>, String> {
    loop {
        if closed() {
            return Ok(None);
        }
        let result = transfer(buffer);
        if closed() {
            return Ok(None);
        }
        match result {
            BulkOutcome::Completed { bytes } => return Ok(Some(bytes)),
            BulkOutcome::Interrupted | BulkOutcome::TimedOut { .. } => continue,
            BulkOutcome::Failed { message } => return Err(message),
        }
    }
}

/// An admitted OUT is sent in full, dropped without replay, or superseded by close.
#[derive(Debug, PartialEq, Eq)]
pub enum WriteOutcome {
    Sent,
    Dropped,
    Closed,
}

/// `block` was built with `*sequence`. Admit it once, consuming exactly one wrapping sequence.
/// Interruption abandons this NTB in both phases: progress is unknown (待平台确认),
/// so replaying this block or reusing its sequence for the next frame risks duplicate delivery.
/// Dropping may lose a frame; sequence gaps at the peer can reflect that loss, not extra increments.
/// Close is checked before admission and after completion, including errors. An already admitted
/// platform transfer may finish during stop; these checks do not promise atomic cancellation.
pub fn write_ntb(
    block: &mut [u8],
    sequence: &mut u16,
    opened: bool,
    mut closed: impl FnMut() -> bool,
    transfer: impl FnOnce(&mut [u8], u32) -> BulkOutcome,
) -> Result<WriteOutcome, String> {
    if closed() {
        return Ok(WriteOutcome::Closed);
    }
    *sequence = sequence.wrapping_add(1);
    let timeout = if opened {
        WRITE_TIMEOUT_MS
    } else {
        NOT_READY_WRITE_TIMEOUT_MS
    };
    let result = transfer(block, timeout);
    if closed() {
        return Ok(WriteOutcome::Closed);
    }
    match result {
        BulkOutcome::Completed { bytes } if bytes == block.len() => Ok(WriteOutcome::Sent),
        BulkOutcome::Completed { bytes: 0 } if !opened => Ok(WriteOutcome::Dropped),
        BulkOutcome::Completed { bytes } => Err(format!(
            "NCM write transferred {bytes} of {} bytes",
            block.len()
        )),
        BulkOutcome::Interrupted => Ok(WriteOutcome::Dropped),
        // Preserve startup's catch-all drop. A failed transfer has unknown progress; the IN/host
        // teardown paths still detect disconnects, without replaying this OUT.
        BulkOutcome::TimedOut { message } | BulkOutcome::Failed { message } => {
            if opened {
                Err(format!("NCM bulk-out failed: {message}"))
            } else {
                Ok(WriteOutcome::Dropped)
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::transport::ncm::{ntb16_build, ntb16_parse};
    use std::cell::Cell;

    #[test]
    fn interrupted_out_drops_without_replay_or_extra_sequence_advances_in_both_phases() {
        for initially_opened in [false, true] {
            let mut opened = initially_opened;
            let mut sequence = u16::MAX - 1;
            let mut submitted = Vec::new();
            // Re-enter with the NEXT frame after each drop; this is deliberately not an NTB retry.
            for frame_id in 0..4 {
                let frame = [frame_id; 20];
                let mut block = ntb16_build(&frame, sequence, 512).unwrap();
                let outcome = write_ntb(
                    &mut block,
                    &mut sequence,
                    opened,
                    || false,
                    |block, timeout| {
                        assert_eq!(timeout, if opened { 2_000 } else { 20 });
                        submitted.push(u16::from_le_bytes(block[6..8].try_into().unwrap()));
                        assert_eq!(ntb16_parse(block), vec![frame.as_slice()]);
                        if frame_id < 2 {
                            BulkOutcome::Interrupted
                        } else {
                            BulkOutcome::Completed { bytes: block.len() }
                        }
                    },
                )
                .unwrap();
                if frame_id < 2 {
                    assert_eq!(outcome, WriteOutcome::Dropped);
                    assert_eq!(opened, initially_opened);
                } else {
                    assert_eq!(outcome, WriteOutcome::Sent);
                    opened = true;
                }
            }
            assert_eq!(submitted, [u16::MAX - 1, u16::MAX, 0, 1]);
            assert_eq!(sequence, 2);
        }
    }

    #[test]
    fn timeout_and_other_out_failures_keep_their_phase_policy() {
        for opened in [false, true] {
            for completion in [
                BulkOutcome::TimedOut {
                    message: "deadline expired".into(),
                },
                BulkOutcome::Failed {
                    message: "transfer failed".into(),
                },
            ] {
                let message = match &completion {
                    BulkOutcome::TimedOut { message } | BulkOutcome::Failed { message } => {
                        message.clone()
                    }
                    _ => unreachable!(),
                };
                let mut sequence = 17;
                let mut block = ntb16_build(&[1; 20], sequence, 512).unwrap();
                let mut calls = 0;
                let result = write_ntb(
                    &mut block,
                    &mut sequence,
                    opened,
                    || false,
                    |_, timeout| {
                        calls += 1;
                        assert_eq!(timeout, if opened { 2_000 } else { 20 });
                        completion
                    },
                );
                if opened {
                    assert_eq!(result, Err(format!("NCM bulk-out failed: {message}")));
                } else {
                    assert_eq!(result, Ok(WriteOutcome::Dropped));
                }
                assert_eq!(calls, 1, "opened={opened}, message={message}");
                assert_eq!(sequence, 18);
            }
        }
    }

    #[test]
    fn zero_short_and_complete_out_transfers_keep_their_phase_policy() {
        for opened in [false, true] {
            for sent in [0, 1, 48] {
                let mut sequence = 0;
                let mut block = ntb16_build(&[1; 20], sequence, 512).unwrap();
                assert_eq!(block.len(), 48);
                let result = write_ntb(
                    &mut block,
                    &mut sequence,
                    opened,
                    || false,
                    |_, _| BulkOutcome::Completed { bytes: sent },
                );
                let expected = match sent {
                    48 => Ok(WriteOutcome::Sent),
                    0 if !opened => Ok(WriteOutcome::Dropped),
                    _ => Err(format!("NCM write transferred {sent} of 48 bytes")),
                };
                assert_eq!(result, expected);
                assert_eq!(sequence, 1);
            }
        }
    }

    #[test]
    fn close_before_out_submission_preserves_sequence_and_never_calls_bulk() {
        for opened in [false, true] {
            let mut sequence = 21;
            let mut block = ntb16_build(&[1; 20], sequence, 512).unwrap();
            assert_eq!(
                write_ntb(
                    &mut block,
                    &mut sequence,
                    opened,
                    || true,
                    |_, _| panic!("no submission after close"),
                ),
                Ok(WriteOutcome::Closed)
            );
            assert_eq!(sequence, 21);
        }
    }

    #[test]
    fn close_during_out_wins_over_every_completion_and_prevents_the_next_submission() {
        for opened in [false, true] {
            for completion in [
                BulkOutcome::Completed { bytes: 48 },
                BulkOutcome::Completed { bytes: 0 },
                BulkOutcome::Completed { bytes: 1 },
                BulkOutcome::Interrupted,
                BulkOutcome::TimedOut {
                    message: "deadline expired".into(),
                },
                BulkOutcome::Failed {
                    message: "transfer failed".into(),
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
                assert_eq!(sequence, 0, "the in-flight NTB consumed its sequence once");
                let mut next = ntb16_build(&[2; 20], sequence, 512).unwrap();
                assert_eq!(
                    write_ntb(
                        &mut next,
                        &mut sequence,
                        opened,
                        || closed.get(),
                        |_, _| panic!("no retry or next-frame submission after close"),
                    ),
                    Ok(WriteOutcome::Closed)
                );
                assert_eq!(sequence, 0);
            }
        }
    }

    #[test]
    fn in_interrupted_and_timeout_read_again_without_delivering_failed_buffer_contents() {
        let mut buffer = [0; 64];
        let mut completions = [
            BulkOutcome::Interrupted,
            BulkOutcome::TimedOut {
                message: "deadline expired".into(),
            },
            BulkOutcome::Interrupted,
            BulkOutcome::Completed { bytes: 2 },
        ]
        .into_iter();
        let mut calls = 0;
        let count = read_bulk(
            &mut buffer,
            || false,
            |buffer| {
                calls += 1;
                let result = completions.next().expect("unexpected extra IN");
                if matches!(result, BulkOutcome::Completed { .. }) {
                    buffer[..2].copy_from_slice(&[0x12, 0x34]);
                } else {
                    buffer.fill(0xaa); // Failure does not make these bytes a valid completion.
                }
                result
            },
        )
        .unwrap()
        .unwrap();
        assert_eq!(calls, 4);
        assert_eq!(&buffer[..count], &[0x12, 0x34]);
        assert!(completions.next().is_none());
    }

    #[test]
    fn in_failure_preserves_the_platform_message_and_ends_without_retry() {
        let mut calls = 0;
        let error = read_bulk(
            &mut [0; 64],
            || false,
            |_| {
                calls += 1;
                BulkOutcome::Failed {
                    message: "transfer failed".into(),
                }
            },
        )
        .unwrap_err();
        assert_eq!(error, "transfer failed");
        assert_eq!(calls, 1);
    }

    #[test]
    fn close_before_or_during_in_stops_without_retry_or_delivery() {
        assert_eq!(
            read_bulk(&mut [0; 64], || true, |_| panic!("IN after close")).unwrap(),
            None
        );
        for completion in [
            BulkOutcome::Completed { bytes: 0 },
            BulkOutcome::Completed { bytes: 2 },
            BulkOutcome::Interrupted,
            BulkOutcome::TimedOut {
                message: "deadline expired".into(),
            },
            BulkOutcome::Failed {
                message: "transfer failed".into(),
            },
        ] {
            let closed = Cell::new(false);
            let mut calls = 0;
            let mut completion = Some(completion);
            assert_eq!(
                read_bulk(
                    &mut [0; 64],
                    || closed.get(),
                    |_| {
                        calls += 1;
                        closed.set(true);
                        completion.take().expect("no second IN after close")
                    },
                )
                .unwrap(),
                None
            );
            assert_eq!(calls, 1);
        }
    }

    #[test]
    fn close_between_in_error_and_retry_is_checked_before_submitting_again() {
        for completion in [
            BulkOutcome::Interrupted,
            BulkOutcome::TimedOut {
                message: "deadline expired".into(),
            },
        ] {
            let mut checks = 0;
            let mut calls = 0;
            let mut completion = Some(completion);
            assert_eq!(
                read_bulk(
                    &mut [0; 64],
                    || {
                        checks += 1;
                        checks == 3 // Open before and after the first call; closed before retry.
                    },
                    |_| {
                        calls += 1;
                        completion.take().expect("no second IN after close")
                    },
                )
                .unwrap(),
                None
            );
            assert_eq!(calls, 1);
        }
    }
}
