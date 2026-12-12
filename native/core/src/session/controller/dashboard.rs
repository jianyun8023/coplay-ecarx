#[derive(Clone, Debug)]
pub enum DashboardEvent {
    CommitSelection {
        url: Option<Vec<u16>>,
        sent: bool,
        current: bool,
    },
    CommitRestore {
        sent: bool,
        current: bool,
        stream: i32,
    },
    BeginVisibility {
        same_stream: bool,
    },
    CommitVisibility {
        shown: bool,
    },
    SetPhysicalVisible {
        visible: bool,
        closed: bool,
    },
    Close,
}

#[derive(Clone, Copy, Debug)]
pub enum DashboardDecision {
    Selection { same_stream: bool },
    Visibility { shown: bool, same_stream: bool },
    CommitResult { sent: bool, current: bool },
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum DashboardTransition {
    CommitSelection,
    CommitRestore,
    BeginVisibility,
    CommitVisibility,
    SetPhysicalVisible,
    Close,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum DashboardQuery {
    Selection,
    Visibility,
    CommitResult,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct DashboardSnapshot {
    pub accepted_url: Option<Vec<u16>>,
    pub shown: bool,
    pub physical: bool,
    pub epoch: i32,
}

pub struct Dashboard {
    accepted_url: Option<Vec<u16>>,
    shown: bool,
    physical: bool,
    epoch: i32,
}

impl Dashboard {
    pub fn apply(&mut self, event: DashboardEvent) {
        match event {
            DashboardEvent::CommitSelection { url, sent, current } => {
                self.transition(DashboardTransition::CommitSelection, url, sent, current, 0)
            }
            DashboardEvent::CommitRestore {
                sent,
                current,
                stream,
            } => self.transition(
                DashboardTransition::CommitRestore,
                None,
                sent,
                current,
                stream,
            ),
            DashboardEvent::BeginVisibility { same_stream } => self.transition(
                DashboardTransition::BeginVisibility,
                None,
                same_stream,
                false,
                0,
            ),
            DashboardEvent::CommitVisibility { shown } => {
                self.transition(DashboardTransition::CommitVisibility, None, shown, false, 0)
            }
            DashboardEvent::SetPhysicalVisible { visible, closed } => self.transition(
                DashboardTransition::SetPhysicalVisible,
                None,
                visible,
                closed,
                0,
            ),
            DashboardEvent::Close => {
                self.transition(DashboardTransition::Close, None, false, false, 0)
            }
        }
    }

    pub fn permits(&self, decision: DashboardDecision) -> bool {
        match decision {
            DashboardDecision::Selection { same_stream } => {
                self.query(DashboardQuery::Selection, same_stream, false) != 0
            }
            DashboardDecision::Visibility { shown, same_stream } => {
                self.query(DashboardQuery::Visibility, shown, same_stream) != 0
            }
            DashboardDecision::CommitResult { sent, current } => {
                self.query(DashboardQuery::CommitResult, sent, current) != 0
            }
        }
    }

    pub fn from_snapshot(snapshot: DashboardSnapshot) -> Self {
        Self {
            accepted_url: snapshot.accepted_url,
            shown: snapshot.shown,
            physical: snapshot.physical,
            epoch: snapshot.epoch,
        }
    }

    pub fn snapshot(&self) -> DashboardSnapshot {
        DashboardSnapshot {
            accepted_url: self.accepted_url.clone(),
            shown: self.shown,
            physical: self.physical,
            epoch: self.epoch,
        }
    }

    pub fn new(accepted_url: Option<Vec<u16>>) -> Self {
        Self {
            accepted_url,
            shown: true,
            physical: false,
            epoch: 0,
        }
    }

    pub fn accepted_url(&self) -> Option<&[u16]> {
        self.accepted_url.as_deref()
    }

    fn transition(
        &mut self,
        operation: DashboardTransition,
        url: Option<Vec<u16>>,
        first: bool,
        second: bool,
        stream: i32,
    ) {
        match operation {
            DashboardTransition::CommitSelection if first && second => {
                self.accepted_url = url;
                self.epoch = self.epoch.wrapping_add(1);
            }
            DashboardTransition::CommitRestore if first && second && stream > 0 => {
                self.epoch = self.epoch.wrapping_add(1);
            }
            DashboardTransition::BeginVisibility if !first => self.shown = true,
            DashboardTransition::CommitVisibility => {
                self.shown = first;
                self.epoch = self.epoch.wrapping_add(1);
            }
            DashboardTransition::SetPhysicalVisible => {
                let next = first && !second;
                if self.physical != next {
                    self.physical = next;
                    self.epoch = self.epoch.wrapping_add(1);
                }
            }
            DashboardTransition::Close => self.physical = false,
            _ => {}
        }
    }

    fn query(&self, operation: DashboardQuery, first: bool, second: bool) -> i64 {
        match operation {
            DashboardQuery::Selection => (self.shown || !first) as i64,
            DashboardQuery::Visibility => (!(first == self.shown && (!first || second))) as i64,
            DashboardQuery::CommitResult => (first && second) as i64,
        }
    }

    pub fn route(
        &self,
        same_stream: bool,
        stream: i32,
        url: Option<&[u16]>,
        closed: bool,
    ) -> Option<i32> {
        if permits(
            url,
            self.physical,
            stream,
            self.shown || !same_stream,
            closed,
        ) {
            Some(self.epoch)
        } else {
            None
        }
    }
}

pub fn permits(
    url: Option<&[u16]>,
    physical: bool,
    stream: i32,
    shown: bool,
    closed: bool,
) -> bool {
    !closed
        && physical
        && stream > 0
        && shown
        && url.is_some_and(|url| {
            url.iter()
                .copied()
                .eq("maps:/car/instrumentcluster/map".encode_utf16())
                || url
                    .iter()
                    .copied()
                    .eq("maps:/car/instrumentcluster".encode_utf16())
        })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn accepted_selection_survives_failed_replacement_and_utf16_roundtrip() {
        let url = vec![0, 0xd800, 0xffff, 0xdc00];
        let mut state = Dashboard::new(Some(url.clone()));
        state.transition(
            DashboardTransition::CommitSelection,
            Some(vec![42]),
            false,
            true,
            1,
        );
        state.transition(
            DashboardTransition::CommitSelection,
            Some(vec![43]),
            true,
            false,
            1,
        );
        assert_eq!(
            Dashboard::from_snapshot(state.snapshot()).accepted_url(),
            Some(url.as_slice())
        );
        state.transition(
            DashboardTransition::CommitSelection,
            Some(vec![]),
            true,
            true,
            1,
        );
        assert_eq!(state.accepted_url(), Some([].as_slice()));
        assert_eq!(state.epoch, 1);
    }

    #[test]
    fn paused_selection_restore_and_visibility_have_independent_commits() {
        let mut state = Dashboard::new(None);
        state.transition(DashboardTransition::CommitVisibility, None, false, false, 1);
        assert_eq!(state.query(DashboardQuery::Selection, true, false), 0);
        assert_eq!(state.query(DashboardQuery::Selection, false, false), 1);
        state.transition(
            DashboardTransition::CommitSelection,
            Some(vec![42]),
            true,
            true,
            1,
        );
        assert!(!state.shown);
        state.transition(DashboardTransition::CommitRestore, None, true, true, 0);
        assert_eq!(state.epoch, 2);
        state.transition(DashboardTransition::CommitRestore, None, true, true, 1);
        assert_eq!(state.epoch, 3);
        state.transition(DashboardTransition::BeginVisibility, None, false, false, 1);
        assert!(state.shown);
        assert_eq!(state.query(DashboardQuery::Visibility, true, true), 0);
        assert_eq!(state.query(DashboardQuery::Visibility, true, false), 1);
        state.epoch = i32::MAX;
        state.transition(
            DashboardTransition::SetPhysicalVisible,
            None,
            true,
            false,
            1,
        );
        assert_eq!(state.epoch, i32::MIN);
        state.transition(
            DashboardTransition::SetPhysicalVisible,
            None,
            true,
            false,
            1,
        );
        assert_eq!(state.epoch, i32::MIN);
    }
}
