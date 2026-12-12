#[derive(Clone, Debug, Default, PartialEq)]
pub struct Metadata {
    pub(super) numbers: [Option<i64>; 3],
    pub(super) playing: bool,
    pub(super) text: [Option<Vec<u16>>; 4],
}
#[derive(Clone, Debug, Default, PartialEq)]
pub struct MetadataSnapshot {
    pub artwork_transfer_id: Option<i64>,
    pub duration_millis: Option<i64>,
    pub elapsed_millis: Option<i64>,
    pub playing: bool,
    pub title: Option<Vec<u16>>,
    pub album: Option<Vec<u16>>,
    pub artist: Option<Vec<u16>>,
    pub source_app: Option<Vec<u16>>,
}
#[derive(Clone, Copy, Debug)]
pub enum RecoveryPhase {
    Schedule,
    Begin,
    Validate,
    Send,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum RecoveryEvent {
    TrackChanged,
    Paused,
    ColorAvailable,
    Disallowed,
}
#[derive(Clone, Debug, PartialEq)]
pub struct RecoverySnapshot {
    pub observed: Option<MetadataSnapshot>,
    pub bound: bool,
    pub color: bool,
    pub attempted: bool,
    pub scheduled: bool,
    pub in_flight: bool,
    pub generation: i64,
    pub events: Vec<RecoveryEvent>,
}
impl Metadata {
    pub fn snapshot(&self) -> MetadataSnapshot {
        MetadataSnapshot {
            artwork_transfer_id: self.numbers[0],
            duration_millis: self.numbers[1],
            elapsed_millis: self.numbers[2],
            playing: self.playing,
            title: self.text[0].clone(),
            album: self.text[1].clone(),
            artist: self.text[2].clone(),
            source_app: self.text[3].clone(),
        }
    }
    pub fn from_snapshot(snapshot: MetadataSnapshot) -> Self {
        Self {
            numbers: [
                snapshot.artwork_transfer_id,
                snapshot.duration_millis,
                snapshot.elapsed_millis,
            ],
            playing: snapshot.playing,
            text: [
                snapshot.title,
                snapshot.album,
                snapshot.artist,
                snapshot.source_app,
            ],
        }
    }

    pub fn track_changed(&self, next: &Self) -> bool {
        (self.text[3].is_some() && self.text[3] != next.text[3])
            || (self.text[1].is_some() && self.text[1] != next.text[1])
            || (self.numbers[1].is_some() && self.numbers[1] != next.numbers[1])
            || (self.numbers[2].is_some_and(|x| x > 15_000)
                && next.numbers[2].is_some_and(|x| x < 3_000))
    }
}

#[derive(Default)]
pub struct Recovery {
    observed: Option<Metadata>,
    bound: bool,
    color: bool,
    attempted: bool,
    scheduled: bool,
    in_flight: bool,
    generation: i64,
    events: Vec<i64>,
}
impl Recovery {
    pub fn snapshot(&self) -> RecoverySnapshot {
        RecoverySnapshot {
            observed: self.observed.as_ref().map(Metadata::snapshot),
            bound: self.bound,
            color: self.color,
            attempted: self.attempted,
            scheduled: self.scheduled,
            in_flight: self.in_flight,
            generation: self.generation,
            events: self.events().collect(),
        }
    }
    pub fn from_snapshot(snapshot: RecoverySnapshot) -> Self {
        Self {
            observed: snapshot.observed.map(Metadata::from_snapshot),
            bound: snapshot.bound,
            color: snapshot.color,
            attempted: snapshot.attempted,
            scheduled: snapshot.scheduled,
            in_flight: snapshot.in_flight,
            generation: snapshot.generation,
            events: snapshot
                .events
                .into_iter()
                .map(|event| event as i64 + 1)
                .collect(),
        }
    }
    pub fn generation(&self) -> i64 {
        self.generation
    }
    pub fn events(&self) -> impl Iterator<Item = RecoveryEvent> + '_ {
        self.events.iter().map(|event| match event {
            1 => RecoveryEvent::TrackChanged,
            2 => RecoveryEvent::Paused,
            3 => RecoveryEvent::ColorAvailable,
            _ => RecoveryEvent::Disallowed,
        })
    }
    pub fn acknowledge_events(&mut self) {
        self.events.clear();
    }
    pub fn prepare_phase(
        &mut self,
        phase: RecoveryPhase,
        token: i64,
        info: Metadata,
        color: bool,
    ) -> bool {
        self.prepare(phase as i32, token, info, color)
    }
    pub fn complete_phase(
        &mut self,
        phase: Option<RecoveryPhase>,
        token: i64,
        allowed: bool,
    ) -> bool {
        self.complete(
            phase.map(|phase| phase as i32).unwrap_or(-1),
            token,
            allowed,
        )
    }

    pub fn scheduled(&self) -> bool {
        self.scheduled
    }
    fn cancel(&mut self, reason: i64, report: bool) {
        if self.scheduled || self.in_flight || report {
            self.events.push(reason);
        }
        if self.scheduled || self.in_flight {
            self.generation = self.generation.wrapping_add(1);
        }
        self.scheduled = false;
        self.in_flight = false;
    }
    fn prepare(&mut self, action: i32, token: i64, info: Metadata, color: bool) -> bool {
        match action {
            0 => (),
            1 if token == self.generation && self.scheduled => (),
            2 | 3 if token == self.generation && self.in_flight && !self.attempted => (),
            _ => return false,
        }
        if self.bound
            && self
                .observed
                .as_ref()
                .is_some_and(|old| old.track_changed(&info))
        {
            self.cancel(1, false);
            self.bound = false;
            self.color = false;
            self.attempted = false;
        }
        self.observed = Some(info.clone());
        if self.attempted {
            return false;
        }
        if !info.playing {
            self.cancel(2, false);
            return false;
        }
        if info.numbers[0].is_none() {
            return false;
        }
        if !self.bound {
            self.bound = true;
            self.color = false;
        }
        if color {
            if !self.color {
                self.cancel(3, true);
            }
            self.color = true;
        }
        !self.color
    }
    fn complete(&mut self, action: i32, token: i64, allowed: bool) -> bool {
        if !allowed {
            self.cancel(4, false);
            return false;
        }
        match action {
            0 if !self.scheduled && !self.in_flight && !self.attempted => {
                self.scheduled = true;
                self.generation = self.generation.wrapping_add(1);
                true
            }
            1 if token == self.generation && self.scheduled => {
                self.scheduled = false;
                self.in_flight = true;
                true
            }
            2 if token == self.generation && self.in_flight => true,
            3 if token == self.generation && self.in_flight => {
                self.attempted = true;
                true
            }
            _ => false,
        }
    }
    pub fn finished(&mut self, token: i64) {
        if token == self.generation {
            self.in_flight = false;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn track() -> Metadata {
        Metadata {
            numbers: [Some(1), Some(180_000), Some(40_000)],
            playing: true,
            ..Default::default()
        }
    }
    #[test]
    fn recovery_budget_and_reentrant_invalidation() {
        let mut s = Recovery::default();
        assert!(s.prepare(0, 0, track(), false));
        assert!(s.complete(0, 0, true));
        let first = s.generation;
        assert!(s.prepare(1, first, track(), false));
        let mut paused = track();
        paused.playing = false;
        assert!(!s.prepare(0, 0, paused, false));
        assert!(!s.complete(1, first, true));
        assert!(s.prepare(0, 0, track(), false));
        assert!(s.complete(0, 0, true));
        let next = s.generation;
        assert!(s.prepare(1, next, track(), false));
        assert!(s.complete(1, next, true));
        assert!(s.prepare(3, next, track(), false));
        assert!(s.complete(3, next, true));
        assert!(!s.prepare(0, 0, track(), false));
        let snapshot = s.snapshot();
        assert_eq!(
            Recovery::from_snapshot(snapshot.clone()).snapshot(),
            snapshot
        );
    }
}
