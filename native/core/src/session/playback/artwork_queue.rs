//! Bounded artwork requests and content-addressed decoded-image retention.
use ring::digest::{digest, SHA256};

/// A content digest, independent of the platform's four-word JNI encoding.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct ContentHash([u8; 32]);
impl ContentHash {
    pub fn from_bytes(bytes: [u8; 32]) -> Self {
        Self(bytes)
    }
    pub fn bytes(&self) -> &[u8; 32] {
        &self.0
    }
}
pub fn content_hash(bytes: &[u8]) -> ContentHash {
    ContentHash(digest(&SHA256, bytes).as_ref().try_into().unwrap())
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct TransferVersion {
    pub transfer_id: u8,
    pub version: i64,
}
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct DecodeRequest {
    pub session: i64,
    pub transfer_id: u8,
    pub version: i64,
    pub hash: ContentHash,
}
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ReadyArtwork {
    pub session: i64,
    pub transfer_id: u8,
    pub version: i64,
    pub image: Option<i64>,
}
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct CachedArtwork {
    pub hash: ContentHash,
    pub image: i64,
}
/// Value copies for platform persistence; queue and cache mutation remain owned here.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ArtworkQueueSnapshot {
    pub session: i64,
    pub active: bool,
    pub version: i64,
    pub latest: Vec<TransferVersion>,
    pub pending: Vec<DecodeRequest>,
    pub in_flight: Option<DecodeRequest>,
    pub ready: Vec<ReadyArtwork>,
    pub cached: Vec<CachedArtwork>,
}
#[derive(Clone, Copy, Debug)]
pub enum ArtworkEvent {
    Activate,
    Deactivate,
    Enqueue {
        session: i64,
        transfer_id: u8,
        hash: ContentHash,
    },
    TakeRequest,
    Complete {
        version: i64,
        decoded: bool,
    },
    TakeReady,
    Current {
        session: i64,
        transfer_id: u8,
        version: i64,
    },
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Completion {
    Failed,
    Stored,
    Reused,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ArtworkEffect {
    None,
    Activated {
        session: i64,
    },
    Queued {
        version: i64,
    },
    CacheHit,
    Decode {
        session: i64,
        transfer_id: u8,
        version: i64,
    },
    Completed {
        disposition: Completion,
        image: Option<i64>,
    },
    Ready {
        transfer_id: u8,
        version: i64,
        image: Option<i64>,
    },
    Current(bool),
}
/// Identifies platform image/request objects that must remain retained after an event.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ArtworkRetention {
    pub pending_versions: Vec<i64>,
    pub ready: Vec<ReadyArtwork>,
    pub cached_images: Vec<i64>,
}

#[derive(Clone)]
struct Request {
    session: i64,
    id: i64,
    version: i64,
    hash: ContentHash,
}
#[derive(Clone)]
struct Ready {
    session: i64,
    id: i64,
    version: i64,
    image: i64,
}
pub struct ArtworkQueue {
    session: i64,
    active: bool,
    version: i64,
    latest: [i64; 256],
    pending: Vec<Request>,
    inflight: Option<Request>,
    ready: Vec<Ready>,
    cache: Vec<(ContentHash, i64)>,
}
impl Default for ArtworkQueue {
    fn default() -> Self {
        Self {
            session: 0,
            active: false,
            version: 0,
            latest: [0; 256],
            pending: Vec::new(),
            inflight: None,
            ready: Vec::new(),
            cache: Vec::new(),
        }
    }
}
impl ArtworkQueue {
    pub fn state_snapshot(&self) -> ArtworkQueueSnapshot {
        let request = |r: &Request| DecodeRequest {
            session: r.session,
            transfer_id: r.id as u8,
            version: r.version,
            hash: r.hash,
        };
        ArtworkQueueSnapshot {
            session: self.session,
            active: self.active,
            version: self.version,
            latest: self
                .latest
                .iter()
                .enumerate()
                .map(|(id, &version)| TransferVersion {
                    transfer_id: id as u8,
                    version,
                })
                .collect(),
            pending: self.pending.iter().map(request).collect(),
            in_flight: self.inflight.as_ref().map(request),
            ready: self
                .ready
                .iter()
                .map(|r| ReadyArtwork {
                    session: r.session,
                    transfer_id: r.id as u8,
                    version: r.version,
                    image: (r.image != -1).then_some(r.image),
                })
                .collect(),
            cached: self
                .cache
                .iter()
                .map(|&(hash, image)| CachedArtwork { hash, image })
                .collect(),
        }
    }
    pub fn from_snapshot(snapshot: ArtworkQueueSnapshot) -> Self {
        let request = |r: DecodeRequest| Request {
            session: r.session,
            id: i64::from(r.transfer_id),
            version: r.version,
            hash: r.hash,
        };
        let mut latest = [0; 256];
        for value in snapshot.latest {
            latest[usize::from(value.transfer_id)] = value.version;
        }
        Self {
            session: snapshot.session,
            active: snapshot.active,
            version: snapshot.version,
            latest,
            pending: snapshot.pending.into_iter().map(request).collect(),
            inflight: snapshot.in_flight.map(request),
            ready: snapshot
                .ready
                .into_iter()
                .map(|r| Ready {
                    session: r.session,
                    id: i64::from(r.transfer_id),
                    version: r.version,
                    image: r.image.unwrap_or(-1),
                })
                .collect(),
            cache: snapshot
                .cached
                .into_iter()
                .map(|r| (r.hash, r.image))
                .collect(),
        }
    }
    fn current(&self, session: i64, id: i64, version: i64) -> bool {
        self.active
            && session == self.session
            && (0..=255).contains(&id)
            && self.latest[id as usize] == version
    }
    fn cached(&mut self, hash: ContentHash) -> Option<i64> {
        let pos = self.cache.iter().position(|(key, _)| *key == hash)?;
        let entry = self.cache.remove(pos);
        let image = entry.1;
        self.cache.push(entry);
        Some(image)
    }
    fn enqueue(&mut self, r: &Request, image: i64) {
        self.ready.retain(|x| x.id != r.id);
        self.ready.push(Ready {
            session: r.session,
            id: r.id,
            version: r.version,
            image,
        });
        if self.ready.len() > 4 {
            self.ready.remove(0);
        }
    }
    pub fn apply(&mut self, event: ArtworkEvent) -> ArtworkEffect {
        match event {
            ArtworkEvent::Activate => {
                self.session = self.session.wrapping_add(1);
                self.active = true;
                self.pending.clear();
                self.ready.clear();
                self.cache.clear();
                ArtworkEffect::Activated {
                    session: self.session,
                }
            }
            ArtworkEvent::Deactivate => {
                self.active = false;
                self.pending.clear();
                self.ready.clear();
                self.cache.clear();
                ArtworkEffect::None
            }
            ArtworkEvent::Enqueue {
                session,
                transfer_id,
                hash,
            } if self.active && session == self.session => {
                let id = i64::from(transfer_id);
                self.version = self.version.wrapping_add(1);
                self.latest[id as usize] = self.version;
                let hash: ContentHash = hash.try_into().unwrap();
                let r = Request {
                    session,
                    id,
                    version: self.version,
                    hash,
                };
                self.pending.retain(|x| x.id != id);
                if let Some(image) = self.cached(hash) {
                    self.enqueue(&r, image);
                } else {
                    self.ready.retain(|x| x.id != id);
                    self.pending.push(r);
                    if self.pending.len() > 4 {
                        self.pending.remove(0);
                    }
                }
                ArtworkEffect::Queued {
                    version: self.version,
                }
            }
            ArtworkEvent::TakeRequest => {
                while !self.pending.is_empty() {
                    let r = self.pending.remove(0);
                    if !self.current(r.session, r.id, r.version) {
                        continue;
                    }
                    if let Some(image) = self.cached(r.hash) {
                        self.enqueue(&r, image);
                        return ArtworkEffect::CacheHit;
                    }
                    let result = ArtworkEffect::Decode {
                        version: r.version,
                        transfer_id: r.id as u8,
                        session: r.session,
                    };
                    self.inflight = Some(r);
                    return result;
                }
                ArtworkEffect::None
            }
            ArtworkEvent::Complete { version, decoded } => {
                let Some(r) = self.inflight.take() else {
                    return ArtworkEffect::None;
                };
                if r.version != version || !self.current(r.session, r.id, r.version) {
                    return ArtworkEffect::None;
                }
                let image = if !decoded {
                    -1
                } else if let Some(existing) = self.cached(r.hash) {
                    existing
                } else {
                    self.cache.push((r.hash, r.version));
                    if self.cache.len() > 4 {
                        self.cache.remove(0);
                    }
                    r.version
                };
                self.enqueue(&r, image);
                ArtworkEffect::Completed {
                    disposition: if image == -1 {
                        Completion::Failed
                    } else if image == r.version {
                        Completion::Stored
                    } else {
                        Completion::Reused
                    },
                    image: (image != -1).then_some(image),
                }
            }
            ArtworkEvent::TakeReady => {
                if self.ready.is_empty() {
                    return ArtworkEffect::None;
                }
                let r = self.ready.remove(0);
                ArtworkEffect::Ready {
                    version: r.version,
                    transfer_id: r.id as u8,
                    image: (r.image != -1).then_some(r.image),
                }
            }
            ArtworkEvent::Current {
                session,
                transfer_id,
                version,
            } => ArtworkEffect::Current(self.current(session, i64::from(transfer_id), version)),
            _ => ArtworkEffect::None,
        }
    }
    pub fn retention(&self) -> ArtworkRetention {
        ArtworkRetention {
            pending_versions: self.pending.iter().map(|r| r.version).collect(),
            ready: self
                .ready
                .iter()
                .map(|r| ReadyArtwork {
                    session: r.session,
                    transfer_id: r.id as u8,
                    version: r.version,
                    image: (r.image != -1).then_some(r.image),
                })
                .collect(),
            cached_images: self.cache.iter().map(|&(_, image)| image).collect(),
        }
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn bounded_dedup_and_session_invalidation() {
        let mut q = ArtworkQueue::default();
        let ArtworkEffect::Activated { session } = q.apply(ArtworkEvent::Activate) else {
            panic!("activation");
        };
        for transfer_id in 0..5 {
            q.apply(ArtworkEvent::Enqueue {
                session,
                transfer_id,
                hash: content_hash(&[transfer_id]),
            });
        }
        assert_eq!(q.pending.len(), 4);
        let ArtworkEffect::Decode {
            version,
            transfer_id,
            ..
        } = q.apply(ArtworkEvent::TakeRequest)
        else {
            panic!("decode");
        };
        assert_eq!(transfer_id, 1);
        assert_eq!(
            q.apply(ArtworkEvent::Complete {
                version,
                decoded: true
            }),
            ArtworkEffect::Completed {
                disposition: Completion::Stored,
                image: Some(version)
            }
        );
        q.apply(ArtworkEvent::Enqueue {
            session,
            transfer_id: 7,
            hash: content_hash(&[1]),
        });
        assert_eq!(q.ready.len(), 2);
        assert_eq!(q.ready[0].image, q.ready[1].image);
        let ArtworkEffect::Decode { version, .. } = q.apply(ArtworkEvent::TakeRequest) else {
            panic!("decode");
        };
        q.apply(ArtworkEvent::Activate);
        assert_eq!(
            q.apply(ArtworkEvent::Complete {
                version,
                decoded: true
            }),
            ArtworkEffect::None
        );
        assert_eq!(
            ArtworkQueue::from_snapshot(q.state_snapshot()).state_snapshot(),
            q.state_snapshot()
        );
    }
}
