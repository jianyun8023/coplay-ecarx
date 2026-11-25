//! Execution results, not planned output, determine render success. This small adapter boundary is
//! host-testable without linking Android's codec libraries.

use crate::media::packet::PacketHandle;

pub enum Action {
    Feed {
        index: usize,
        handle: PacketHandle,
        size: usize,
        presentation_us: i64,
    },
    Render {
        index: usize,
        bytes: i32,
    },
    Drop {
        index: usize,
    },
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum FeedResult {
    Queued,
    Oversized,
}

/// The platform executes each operation synchronously; it owns codec buffer identities.
/// feed borrows the packet; release_packet must release the transferred reference exactly once.
pub trait CodecIo {
    /// Oversized means the codec buffer was returned empty because the packet exceeded capacity.
    fn feed(
        &mut self,
        index: usize,
        handle: PacketHandle,
        size: usize,
        presentation_us: i64,
    ) -> Result<FeedResult, String>;
    fn output(&mut self, index: usize, render: bool) -> Result<(), String>;
    fn rendered(&mut self) {}
    fn release_packet(&mut self, handle: PacketHandle);
}

#[derive(Default)]
pub struct Outcome {
    pub(crate) rendered: Vec<i32>,
    pub(crate) oversized: bool,
    pub(crate) failure: Option<String>,
}

/// Consumes the planned batch. After an error/oversize no later codec buffer is touched, but
/// every transferred packet is released, including packets in the unexecuted tail.
pub fn execute(codec: &mut impl CodecIo, actions: Vec<Action>) -> Outcome {
    let mut outcome = Outcome::default();
    for action in actions {
        // Once an operation fails, buffer ownership/state is uncertain. Leave remaining codec
        // buffers to codec teardown, but release every packet transferred into this batch.
        if outcome.failure.is_some() || outcome.oversized {
            if let Action::Feed { handle, .. } = action {
                codec.release_packet(handle);
            }
            continue;
        }
        let result = match action {
            Action::Feed {
                index,
                handle,
                size,
                presentation_us,
            } => {
                let result = codec.feed(index, handle, size, presentation_us);
                codec.release_packet(handle);
                result.map(|result| outcome.oversized = result == FeedResult::Oversized)
            }
            Action::Render { index, bytes } => codec.output(index, true).map(|()| {
                codec.rendered();
                outcome.rendered.push(bytes);
            }),
            Action::Drop { index } => codec.output(index, false),
        };
        if let Err(error) = result {
            outcome.failure = Some(error);
        }
    }
    outcome
}

#[cfg(test)]
mod tests {
    use super::*;

    #[derive(Default)]
    struct FakeCodec {
        calls: Vec<String>,
        released: Vec<PacketHandle>,
        fail_at: Option<usize>,
        oversized: bool,
        rendered_at_calls: Vec<usize>,
    }
    impl FakeCodec {
        fn call(&mut self, name: String) -> Result<(), String> {
            self.calls.push(name);
            if self.fail_at == Some(self.calls.len()) {
                Err("injected status=-10000".into())
            } else {
                Ok(())
            }
        }
    }
    impl CodecIo for FakeCodec {
        fn feed(
            &mut self,
            index: usize,
            _: PacketHandle,
            _: usize,
            _: i64,
        ) -> Result<FeedResult, String> {
            self.call(format!("feed:{index}"))?;
            Ok(if self.oversized {
                FeedResult::Oversized
            } else {
                FeedResult::Queued
            })
        }
        fn output(&mut self, index: usize, render: bool) -> Result<(), String> {
            self.call(format!("output:{index}:{render}"))
        }
        fn release_packet(&mut self, handle: PacketHandle) {
            self.released.push(handle);
        }
        fn rendered(&mut self) {
            self.rendered_at_calls.push(self.calls.len());
        }
    }
    fn feed(id: usize) -> Action {
        Action::Feed {
            index: 0,
            handle: PacketHandle(id as *mut _),
            size: 32,
            presentation_us: 1,
        }
    }
    fn render() -> Action {
        Action::Render {
            index: 1,
            bytes: 42,
        }
    }

    #[test]
    fn render_observation_precedes_the_rest_of_the_batch() {
        let mut codec = FakeCodec::default();
        execute(
            &mut codec,
            vec![Action::Drop { index: 2 }, render(), feed(10)],
        );
        assert_eq!(codec.rendered_at_calls, [2]);
        assert_eq!(codec.calls.len(), 3);
    }

    #[test]
    fn failed_queue_stops_batch_and_releases_all_packets() {
        let mut codec = FakeCodec {
            fail_at: Some(1),
            ..Default::default()
        };
        let result = execute(&mut codec, vec![feed(10), feed(11), render()]);
        assert_eq!(codec.calls, ["feed:0"]);
        assert_eq!(
            codec.released,
            [PacketHandle(10 as *mut _), PacketHandle(11 as *mut _)]
        );
        assert!(result.failure.is_some());
        assert!(result.rendered.is_empty());
    }

    #[test]
    fn failed_release_does_not_count_a_render() {
        let mut codec = FakeCodec {
            fail_at: Some(1),
            ..Default::default()
        };
        let result = execute(&mut codec, vec![render(), feed(12)]);
        assert!(result.failure.is_some());
        assert!(result.rendered.is_empty());
        assert_eq!(codec.calls.len(), 1);
        assert_eq!(codec.released, [PacketHandle(12 as *mut _)]);
    }

    #[test]
    fn failed_drop_is_reported_without_rendering() {
        let mut codec = FakeCodec {
            fail_at: Some(1),
            ..Default::default()
        };
        let result = execute(&mut codec, vec![Action::Drop { index: 4 }]);
        assert_eq!(codec.calls, ["output:4:false"]);
        assert!(result.failure.is_some());
        assert!(result.rendered.is_empty());
    }

    #[test]
    fn success_before_later_failure_is_counted() {
        let mut codec = FakeCodec {
            fail_at: Some(3),
            ..Default::default()
        };
        let result = execute(
            &mut codec,
            vec![Action::Drop { index: 2 }, render(), render()],
        );
        assert_eq!(result.rendered, [42]);
        assert!(result.failure.is_some());
    }

    #[test]
    fn oversized_frame_does_not_feed_dependents_or_leak_packets() {
        let mut codec = FakeCodec {
            oversized: true,
            ..Default::default()
        };
        let result = execute(&mut codec, vec![feed(10), feed(11)]);
        assert!(result.oversized);
        assert!(result.failure.is_none());
        assert_eq!(codec.calls.len(), 1);
        assert_eq!(
            codec.released,
            [PacketHandle(10 as *mut _), PacketHandle(11 as *mut _)]
        );
    }
}
