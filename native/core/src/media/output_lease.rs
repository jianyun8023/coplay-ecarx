use std::collections::{HashMap, HashSet};
use std::sync::{Mutex, OnceLock};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum OutputKind {
    Audio,
    Microphone,
    Screen,
}

#[derive(Clone, PartialEq, Eq, Hash)]
struct OutputKey {
    epoch: i64,
    kind: OutputKind,
    stream_type: i32,
    audio_type: String,
}

#[derive(Default)]
struct Registry {
    outputs: HashMap<OutputKey, HashSet<i64>>,
}

fn registry() -> &'static Mutex<Registry> {
    static REGISTRY: OnceLock<Mutex<Registry>> = OnceLock::new();
    REGISTRY.get_or_init(|| Mutex::new(Registry::default()))
}

pub fn acquire(epoch: i64, holder: i64, kind: OutputKind, stream_type: i32, audio_type: String) {
    let key = OutputKey {
        epoch,
        kind,
        stream_type,
        audio_type,
    };
    registry()
        .lock()
        .unwrap()
        .outputs
        .entry(key)
        .or_default()
        .insert(holder);
}

pub fn release(
    epoch: i64,
    holder: i64,
    kind: OutputKind,
    stream_type: i32,
    audio_type: String,
) -> bool {
    let key = OutputKey {
        epoch,
        kind,
        stream_type,
        audio_type,
    };
    let mut registry = registry().lock().unwrap();
    let Some(holders) = registry.outputs.get_mut(&key) else {
        return true;
    };
    holders.remove(&holder);
    let empty = holders.is_empty();
    if empty {
        registry.outputs.remove(&key);
    }
    empty
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn last_release_of_a_shared_output_is_the_only_stop() {
        let epoch = 1;
        acquire(epoch, 10, OutputKind::Audio, 100, "media".into());
        acquire(epoch, 11, OutputKind::Audio, 100, "media".into());
        assert!(!release(epoch, 10, OutputKind::Audio, 100, "media".into()));
        assert!(release(epoch, 11, OutputKind::Audio, 100, "media".into()));
        assert!(release(epoch, 11, OutputKind::Audio, 100, "media".into()));
    }

    #[test]
    fn kinds_audio_types_and_epochs_are_independent() {
        let e = 7;
        acquire(e, 1, OutputKind::Audio, 100, "media".into());
        acquire(e, 1, OutputKind::Microphone, 100, "media".into());
        acquire(e, 1, OutputKind::Screen, 110, String::new());
        acquire(e, 1, OutputKind::Audio, 100, "telephony".into());
        assert!(release(e, 1, OutputKind::Audio, 100, "media".into()));
        for (kind, stream_type, audio_type) in [
            (OutputKind::Microphone, 100, "media"),
            (OutputKind::Screen, 110, ""),
            (OutputKind::Audio, 100, "telephony"),
        ] {
            acquire(e, 2, kind, stream_type, audio_type.into());
            assert!(!release(e, 2, kind, stream_type, audio_type.into()));
            assert!(release(e, 1, kind, stream_type, audio_type.into()));
        }
    }

    #[test]
    fn acquiring_twice_for_one_holder_does_not_double_count_and_other_epoch_is_isolated() {
        acquire(3, 5, OutputKind::Screen, 111, String::new());
        acquire(3, 5, OutputKind::Screen, 111, String::new());
        assert!(release(4, 5, OutputKind::Screen, 111, String::new()));
        assert!(release(3, 5, OutputKind::Screen, 111, String::new()));
    }

    #[test]
    fn releasing_a_holder_that_never_held_does_not_stop_a_shared_output() {
        let e = 9;
        acquire(e, 2, OutputKind::Audio, 100, "media".into());
        assert!(!release(e, 1, OutputKind::Audio, 100, "media".into()));
        assert!(release(e, 2, OutputKind::Audio, 100, "media".into()));
    }
}
