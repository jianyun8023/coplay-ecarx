//! Projection publication decisions; successful PUBACK is the only applied-state commit.
pub const NAVIGATION: &str = "carPlayNavigation";
const NONE: &str = "noProjection";

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct ProjectionSnapshot {
    pub wanted: bool,
    pub published: Option<bool>,
    pub touched: bool,
    pub queued: bool,
    pub packet_id: i64,
}

pub struct Projection {
    state: ProjectionSnapshot,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Update {
    Unchanged,
    Coalesced,
    Enqueue,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Target {
    Navigation,
    None,
}
impl Target {
    pub fn wire_name(self) -> &'static str {
        match self {
            Self::Navigation => NAVIGATION,
            Self::None => NONE,
        }
    }
}

impl Projection {
    pub fn new() -> Self {
        Self {
            state: ProjectionSnapshot::default(),
        }
    }
    pub fn restore(state: ProjectionSnapshot) -> Self {
        Self { state }
    }
    pub fn snapshot(&self) -> ProjectionSnapshot {
        self.state
    }
    fn dirty(&self) -> bool {
        (self.state.wanted || self.state.touched) && Some(self.state.wanted) != self.state.published
    }
    pub fn update(&mut self, wanted: bool) -> Update {
        self.state.wanted = wanted;
        if !self.dirty() {
            return Update::Unchanged;
        }
        if self.state.queued {
            return Update::Coalesced;
        }
        self.state.queued = true;
        Update::Enqueue
    }
    pub fn plan(&mut self) -> Option<Target> {
        if !self.state.queued {
            return None;
        }
        self.state.queued = false;
        self.dirty().then_some(if self.state.wanted {
            Target::Navigation
        } else {
            Target::None
        })
    }
    /// Apply only after successful PUBACK; planning and failed sends never commit.
    pub fn commit(&mut self, navigation: bool) {
        self.state.published = Some(navigation);
        self.state.touched = true;
    }
    pub fn packet_id(&mut self) -> i32 {
        self.state.packet_id = self.state.packet_id % 65535 + 1;
        self.state.packet_id as i32
    }
    pub fn wanted(&self) -> &'static str {
        if self.state.wanted {
            "navi"
        } else {
            "-"
        }
    }
    pub fn description(&self) -> String {
        format!(
            " projection={} wanted={}",
            match self.state.published {
                Some(false) => NONE,
                Some(true) => NAVIGATION,
                None => "unset",
            },
            self.wanted()
        )
    }
}

pub fn ongoing(on: bool, destination: &[u16]) -> Vec<u16> {
    let mut out: Vec<u16> = format!(
        "{{\"naviEvent\":\"{}\",\"naviIcon\":\"hubsNavi\",\"destination\":\"",
        if on { "ongoingNavi" } else { "idle" }
    )
    .encode_utf16()
    .collect();
    out.extend(super::escape(destination));
    out.extend("\",\"iconLeft\":\"naviNewIcon\",\"iconCenter\":\"cancelNaviIcon\",\"iconRight\":\"unmuteIcon\",\"destinationFlagIcon\":\"destinationFlagIcon\"}".encode_utf16());
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn never_clear_another_source_coalesce_before_send_and_commit_only_success() {
        let mut p = Projection::new();
        assert_eq!(p.update(false), Update::Unchanged);
        assert_eq!(p.update(true), Update::Enqueue);
        assert_eq!(p.update(false), Update::Unchanged);
        assert_eq!(p.plan(), None);
        assert_eq!(p.update(true), Update::Enqueue);
        assert_eq!(p.plan(), Some(Target::Navigation));
        assert_eq!(p.update(true), Update::Enqueue); // failed PUBACK does not mark the state applied
        assert_eq!(p.plan(), Some(Target::Navigation));
        p.commit(true);
        assert_eq!(p.update(true), Update::Unchanged);
        assert_eq!(p.update(false), Update::Enqueue);
        assert_eq!(p.plan(), Some(Target::None));
        p.commit(false);
        assert_eq!(p.update(false), Update::Unchanged);
        for id in 1..=65535 {
            assert_eq!(p.packet_id(), id);
        }
        assert_eq!(p.packet_id(), 1);
    }
}
