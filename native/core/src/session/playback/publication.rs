use super::artwork_recovery::Metadata;

#[derive(Default)]
pub struct Publication {
    previous: Option<Metadata>,
    artwork: Option<Vec<u16>>,
}
#[derive(Clone, Debug, PartialEq)]
pub struct PublicationSnapshot {
    pub previous: Option<super::artwork_recovery::MetadataSnapshot>,
    pub artwork: Option<Vec<u16>>,
}
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum PublicationHold {
    #[default]
    Normal,
    Hold,
}
#[derive(Clone, Debug, PartialEq)]
pub struct PublicationPlan {
    pub acquire: bool,
    pub publish: bool,
    pub metadata: Metadata,
}
impl PublicationPlan {
    pub fn playing(&self) -> bool {
        self.metadata.playing
    }
}
impl Publication {
    pub fn snapshot(&self) -> PublicationSnapshot {
        PublicationSnapshot {
            previous: self.previous.as_ref().map(Metadata::snapshot),
            artwork: self.artwork.clone(),
        }
    }
    pub fn from_snapshot(snapshot: PublicationSnapshot) -> Self {
        Self {
            previous: snapshot.previous.map(Metadata::from_snapshot),
            artwork: snapshot.artwork,
        }
    }

    pub fn plan(
        &self,
        info: &Metadata,
        artwork: Option<&[u16]>,
        selected: bool,
        hold: PublicationHold,
    ) -> PublicationPlan {
        let acquire = selected
            || (hold == PublicationHold::Normal
                && self
                    .previous
                    .as_ref()
                    .is_none_or(|p| info.playing && (!p.playing || p.text[3] != info.text[3])));
        let mut metadata = info.clone();
        if hold == PublicationHold::Hold {
            metadata.playing = false;
        }
        let mut media = metadata.clone();
        media.numbers[0] = None;
        let publish = self.previous.as_ref() != Some(&media) || self.artwork.as_deref() != artwork;
        PublicationPlan {
            acquire,
            publish,
            metadata,
        }
    }
    pub fn commit(&mut self, mut info: Metadata, artwork: Option<Vec<u16>>) {
        info.numbers[0] = None;
        self.previous = Some(info);
        self.artwork = artwork;
    }
}
#[cfg(test)]
mod tests {
    use super::*;

    fn decision(plan: PublicationPlan) -> (bool, bool, bool) {
        (plan.acquire, plan.publish, plan.playing())
    }

    fn playing(source: &str) -> Metadata {
        Metadata {
            playing: true,
            numbers: [Some(1), None, None],
            text: [None, None, None, Some(source.encode_utf16().collect())],
        }
    }

    #[test]
    fn commits_only_published_metadata_and_ignores_transfer_id() {
        let normal = PublicationHold::Normal;
        let mut state = Publication::default();
        let mut info = playing("music");
        assert_eq!(
            decision(state.plan(&info, None, false, normal)),
            (true, true, true)
        );
        state.commit(info.clone(), None);
        info.numbers[0] = Some(2);
        assert_eq!(
            decision(state.plan(&info, None, false, normal)),
            (false, false, true)
        );
        assert_eq!(
            decision(state.plan(&info, None, true, normal)),
            (true, false, true)
        );
        info.numbers[2] = Some(1);
        assert_eq!(
            decision(state.plan(&info, None, false, normal)),
            (false, true, true)
        );
        assert_eq!(
            decision(Publication::from_snapshot(state.snapshot()).plan(&info, None, false, normal)),
            (false, true, true)
        );
    }

    #[test]
    fn displaced_first_publication_does_not_acquire() {
        let plan =
            Publication::default().plan(&playing("music"), None, false, PublicationHold::Hold);
        assert!(!plan.acquire && plan.publish && !plan.playing());
    }

    #[test]
    fn present_first_publication_still_acquires() {
        let mut paused = playing("music");
        paused.playing = false;
        for info in [playing("music"), paused] {
            let plan = Publication::default().plan(&info, None, false, PublicationHold::Normal);
            assert!(plan.acquire && plan.publish);
            assert_eq!(plan.metadata, info);
        }
    }

    #[test]
    fn selected_overrides_hold() {
        let mut state = Publication::default();
        assert!(
            state
                .plan(&playing("music"), None, true, PublicationHold::Hold)
                .acquire
        );
        state.commit(playing("music"), None);
        let plan = state.plan(&playing("music"), None, true, PublicationHold::Hold);
        assert!(plan.acquire && !plan.playing());
    }

    #[test]
    fn hold_publishes_and_commits_masked_metadata() {
        let mut state = Publication::default();
        let info = playing("music");
        let plan = state.plan(&info, None, false, PublicationHold::Hold);
        let mut masked = info.clone();
        masked.playing = false;
        assert_eq!(plan.metadata, masked);
        state.commit(plan.metadata, None);
        assert_eq!(
            decision(state.plan(&info, None, false, PublicationHold::Hold)),
            (false, false, false)
        );
        assert!(
            !state
                .plan(&playing("other"), None, false, PublicationHold::Hold)
                .acquire
        );
    }

    #[test]
    fn hold_release_publishes_real_playing_and_acquires() {
        let mut state = Publication::default();
        let info = playing("music");
        let held = state.plan(&info, None, false, PublicationHold::Hold);
        state.commit(held.metadata, None);
        assert_eq!(
            decision(state.plan(&info, None, false, PublicationHold::Normal)),
            (true, true, true)
        );
    }
}
