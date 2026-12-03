use super::ownership::OwnershipView;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum MediaButton {
    Play,
    Pause,
    PlayPause,
    Next,
    Previous,
    Other,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum MediaInput {
    HeadUnitPlay,
    HeadUnitPause,
    HeadUnitSkip,
    HeadUnitSourceSelect,
    VehicleKey {
        button: MediaButton,
        head_unit_handles: bool,
    },
    ReceiverUi {
        button: MediaButton,
    },
    SystemPause,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum KeyMode {
    HeadUnit,
    MediaSession,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct KeyFacts {
    pub mode: KeyMode,
    pub head_unit_registered: bool,
    pub scheduler_suspended: bool,
    pub foreign_music: bool,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum KeyRoute {
    Forward,
    Drop,
    Select,
    ResumeThenPlay,
}

fn starts_playback(button: MediaButton) -> bool {
    matches!(button, MediaButton::Play | MediaButton::PlayPause)
}

pub fn media_key_route(view: OwnershipView, input: MediaInput, facts: KeyFacts) -> KeyRoute {
    let yielded = view.yielded(facts.scheduler_suspended);
    let resume_or = |route| {
        if yielded {
            KeyRoute::ResumeThenPlay
        } else {
            route
        }
    };
    let plain = if yielded {
        KeyRoute::Drop
    } else {
        KeyRoute::Forward
    };
    match input {
        MediaInput::HeadUnitPlay => resume_or(KeyRoute::Forward),
        MediaInput::HeadUnitSourceSelect => resume_or(KeyRoute::Select),
        MediaInput::HeadUnitPause | MediaInput::HeadUnitSkip | MediaInput::SystemPause => plain,
        MediaInput::ReceiverUi { button } if starts_playback(button) => {
            resume_or(KeyRoute::Forward)
        }
        MediaInput::ReceiverUi { .. } => plain,
        MediaInput::VehicleKey {
            button,
            head_unit_handles,
        } => match facts.mode {
            KeyMode::HeadUnit
                if yielded
                    || facts.foreign_music
                    || (head_unit_handles && facts.head_unit_registered) =>
            {
                KeyRoute::Drop
            }
            KeyMode::HeadUnit => KeyRoute::Forward,
            KeyMode::MediaSession if starts_playback(button) => resume_or(KeyRoute::Forward),
            KeyMode::MediaSession => plain,
        },
    }
}

#[cfg(test)]
mod tests {
    use super::super::ownership::{MediaOwnership, OwnershipEvent, OwnershipFacts};
    use super::super::presence::MediaPresence;
    use super::*;
    use KeyRoute::{Drop as D, Forward as F, ResumeThenPlay as R, Select as S};
    use MediaButton::*;

    fn facts(mode: KeyMode, registered: bool, suspended: bool, foreign: bool) -> KeyFacts {
        KeyFacts {
            mode,
            head_unit_registered: registered,
            scheduler_suspended: suspended,
            foreign_music: foreign,
        }
    }

    fn present() -> OwnershipView {
        OwnershipView {
            ownership: Some(
                MediaOwnership::start(MediaPresence::Present, OwnershipFacts::default()).0,
            ),
            presence: MediaPresence::Present,
        }
    }

    fn lost() -> OwnershipView {
        let mut presence = MediaPresence::Present;
        let (mut owner, _) = MediaOwnership::start(presence, OwnershipFacts::default());
        owner.step(
            &mut presence,
            OwnershipEvent::FocusLost,
            OwnershipFacts {
                scheduler_suspended: true,
                now_ms: 0,
            },
        );
        OwnershipView {
            ownership: Some(owner),
            presence,
        }
    }

    fn held_without_session() -> OwnershipView {
        OwnershipView {
            ownership: None,
            presence: MediaPresence::Displaced,
        }
    }

    #[test]
    fn head_unit_and_receiver_inputs_follow_the_route_table() {
        let rows = [
            (MediaInput::HeadUnitPlay, F, R),
            (MediaInput::HeadUnitPause, F, D),
            (MediaInput::HeadUnitSkip, F, D),
            (MediaInput::HeadUnitSourceSelect, S, R),
            (MediaInput::SystemPause, F, D),
            (MediaInput::ReceiverUi { button: PlayPause }, F, R),
            (MediaInput::ReceiverUi { button: Play }, F, R),
            (MediaInput::ReceiverUi { button: Pause }, F, D),
            (MediaInput::ReceiverUi { button: Next }, F, D),
            (MediaInput::ReceiverUi { button: Previous }, F, D),
        ];
        for mode in [KeyMode::HeadUnit, KeyMode::MediaSession] {
            for (input, open, yielded) in rows {
                for registered in [false, true] {
                    for foreign in [false, true] {
                        let at = |view, suspended| {
                            media_key_route(
                                view,
                                input,
                                facts(mode, registered, suspended, foreign),
                            )
                        };
                        assert_eq!(at(present(), false), open, "{input:?}");
                        assert_eq!(at(present(), true), yielded, "{input:?} suspended");
                        assert_eq!(at(lost(), false), yielded, "{input:?} lost");
                        assert_eq!(at(held_without_session(), false), yielded, "{input:?}");
                    }
                }
            }
        }
    }

    #[test]
    fn head_unit_mode_vehicle_keys_follow_the_route_table() {
        let rows = [
            (false, false, false, false, F),
            (false, false, true, false, F),
            (false, false, false, true, F),
            (false, false, true, true, D),
            (false, true, false, false, D),
            (false, true, true, true, D),
            (true, false, false, false, D),
            (true, false, true, true, D),
            (true, true, false, false, D),
        ];
        for (yielded, foreign, handles, registered, expected) in rows {
            for button in [Play, Pause, PlayPause, Next, Previous, Other] {
                let view = if yielded { lost() } else { present() };
                let route = media_key_route(
                    view,
                    MediaInput::VehicleKey {
                        button,
                        head_unit_handles: handles,
                    },
                    facts(KeyMode::HeadUnit, registered, false, foreign),
                );
                assert_eq!(
                    route, expected,
                    "yielded={yielded} foreign={foreign} handles={handles} registered={registered} {button:?}"
                );
            }
        }
    }

    #[test]
    fn media_session_mode_vehicle_keys_follow_the_route_table() {
        let rows = [
            (Play, F, R),
            (PlayPause, F, R),
            (Pause, F, D),
            (Next, F, D),
            (Previous, F, D),
            (Other, F, D),
        ];
        for (button, open, yielded) in rows {
            for handles in [false, true] {
                for registered in [false, true] {
                    for foreign in [false, true] {
                        let input = MediaInput::VehicleKey {
                            button,
                            head_unit_handles: handles,
                        };
                        let mode = facts(KeyMode::MediaSession, registered, false, foreign);
                        assert_eq!(media_key_route(present(), input, mode), open);
                        assert_eq!(media_key_route(lost(), input, mode), yielded);
                        let suspended = facts(KeyMode::MediaSession, registered, true, foreign);
                        assert_eq!(media_key_route(present(), input, suspended), yielded);
                    }
                }
            }
        }
    }
}
