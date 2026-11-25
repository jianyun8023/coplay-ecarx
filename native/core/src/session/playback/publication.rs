//! Media Center acquisition and publication decisions, committed after platform success.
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
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct PublicationPlan {
    pub acquire: bool,
    pub publish: bool,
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
    ) -> PublicationPlan {
        let acquire = self.previous.as_ref().map_or(true, |p| {
            selected || (info.playing && (!p.playing || p.text[3] != info.text[3]))
        });
        let mut media = info.clone();
        media.numbers[0] = None;
        let publish = self.previous.as_ref() != Some(&media) || self.artwork.as_deref() != artwork;
        PublicationPlan { acquire, publish }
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
    #[test]
    fn commits_only_published_metadata_and_ignores_transfer_id() {
        let mut state = Publication::default();
        let mut info = Metadata::default();
        info.playing = true;
        info.numbers[0] = Some(1);
        assert_eq!(
            state.plan(&info, None, false),
            PublicationPlan {
                acquire: true,
                publish: true
            }
        );
        state.commit(info.clone(), None);
        info.numbers[0] = Some(2);
        assert_eq!(
            state.plan(&info, None, false),
            PublicationPlan {
                acquire: false,
                publish: false
            }
        );
        assert_eq!(
            state.plan(&info, None, true),
            PublicationPlan {
                acquire: true,
                publish: false
            }
        );
        info.numbers[2] = Some(1);
        assert_eq!(
            state.plan(&info, None, false),
            PublicationPlan {
                acquire: false,
                publish: true
            }
        );
        assert_eq!(
            Publication::from_snapshot(state.snapshot()).plan(&info, None, false),
            PublicationPlan {
                acquire: false,
                publish: true
            }
        );
    }
}
