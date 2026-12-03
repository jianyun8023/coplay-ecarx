#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum MediaPresence {
    #[default]
    Present,
    Displaced,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum PresenceEvent {
    Displace,
    Resume,
    UserExit,
}

impl MediaPresence {
    pub fn apply(&mut self, event: PresenceEvent) -> bool {
        let next = match event {
            PresenceEvent::Displace => MediaPresence::Displaced,
            PresenceEvent::Resume | PresenceEvent::UserExit => MediaPresence::Present,
        };
        let changed = *self != next;
        *self = next;
        changed
    }

    pub fn displaced(self) -> bool {
        self == MediaPresence::Displaced
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn presence_cleared_only_by_resume_or_exit() {
        let mut presence = MediaPresence::default();
        assert!(!presence.displaced());
        assert!(!presence.apply(PresenceEvent::Resume));
        assert!(presence.apply(PresenceEvent::Displace));
        assert!(!presence.apply(PresenceEvent::Displace));
        assert!(presence.displaced());
        assert!(presence.apply(PresenceEvent::Resume));
        assert!(!presence.displaced());
        presence.apply(PresenceEvent::Displace);
        assert!(presence.apply(PresenceEvent::UserExit));
        assert_eq!(presence, MediaPresence::Present);
    }
}
