//! Requested and delivered cluster content, independent of platform route identities and I/O.

pub type Url = Vec<u16>;

#[derive(Clone, Debug, PartialEq)]
struct Content {
    stream: i32,
    requested: Option<Url>,
    displayed: Option<Url>,
    shown: bool,
}

#[derive(Clone, Debug, PartialEq)]
pub struct State {
    retained: Option<Url>,
    content: Option<Content>,
}

pub struct Change {
    pub state: State,
    pub accepted: bool,
    pub send_url: Option<Url>,
    pub need_key_frame: bool,
    pub rotate_route_token: bool,
}

#[derive(Clone, Debug, PartialEq)]
pub struct ContentSnapshot {
    pub stream: i32,
    pub requested: Option<Url>,
    pub displayed: Option<Url>,
    pub shown: bool,
}
#[derive(Clone, Debug, PartialEq)]
pub struct ContentStateSnapshot {
    pub retained: Option<Url>,
    pub content: Option<ContentSnapshot>,
}
#[derive(Clone, Debug)]
pub enum Event {
    Accepted {
        stream: i32,
        initial: Option<Url>,
    },
    Clear,
    Select {
        stream: i32,
        url: Option<Url>,
        closed: bool,
        configured: bool,
        send: bool,
    },
    Restore {
        url: Option<Url>,
        closed: bool,
        configured: bool,
        send: bool,
    },
    Visibility {
        stream: i32,
        shown: bool,
        closed: bool,
    },
    Reapply,
    ShowAllowed {
        stream: i32,
        closed: bool,
    },
    KeyFrame {
        stream: i32,
        closed: bool,
        ui_sent: bool,
    },
    CommitShow {
        stream: i32,
        expected: i32,
        url: Option<Url>,
        closed: bool,
        ui_sent: bool,
        frame_sent: bool,
    },
    CommitStop {
        expected: i32,
        closed: bool,
        sent: bool,
    },
    RecoveryAllowed {
        stream: i32,
        closed: bool,
    },
}
pub struct ContentRoute<'a> {
    pub stream: i32,
    pub displayed: Option<&'a [u16]>,
}

impl State {
    pub fn snapshot(&self) -> ContentStateSnapshot {
        ContentStateSnapshot {
            retained: self.retained.clone(),
            content: self.content.as_ref().map(|content| ContentSnapshot {
                stream: content.stream,
                requested: content.requested.clone(),
                displayed: content.displayed.clone(),
                shown: content.shown,
            }),
        }
    }
    pub fn from_snapshot(snapshot: ContentStateSnapshot) -> Self {
        Self {
            retained: snapshot.retained,
            content: snapshot.content.map(|content| Content {
                stream: content.stream,
                requested: content.requested,
                displayed: content.displayed,
                shown: content.shown,
            }),
        }
    }
    pub fn stream(&self) -> Option<i32> {
        self.content.as_ref().map(|content| content.stream)
    }
    pub fn route(&self, closed: bool, stream: i32) -> Option<ContentRoute<'_>> {
        self.content
            .as_ref()
            .filter(|content| !closed && content.stream == stream)
            .map(|content| ContentRoute {
                stream: content.stream,
                displayed: content.displayed.as_deref(),
            })
    }
    pub fn apply(self, event: Event) -> Change {
        let (event, stream, url, flags, expected) = match event {
            Event::Accepted { stream, initial } => (1, stream, initial, 0, 0),
            Event::Clear => (2, 0, None, 0, 0),
            Event::Select {
                stream,
                url,
                closed,
                configured,
                send,
            } => (
                3,
                stream,
                url,
                closed as i32 | ((configured as i32) << 1) | ((send as i32) << 2),
                0,
            ),
            Event::Restore {
                url,
                closed,
                configured,
                send,
            } => (
                4,
                0,
                url,
                closed as i32 | ((configured as i32) << 1) | ((send as i32) << 2),
                0,
            ),
            Event::Visibility {
                stream,
                shown,
                closed,
            } => (if shown { 5 } else { 6 }, stream, None, closed as i32, 0),
            Event::Reapply => (7, 0, None, 0, 0),
            Event::ShowAllowed { stream, closed } => (8, stream, None, closed as i32, 0),
            Event::KeyFrame {
                stream,
                closed,
                ui_sent,
            } => (9, stream, None, closed as i32 | ((ui_sent as i32) << 3), 0),
            Event::CommitShow {
                stream,
                expected,
                url,
                closed,
                ui_sent,
                frame_sent,
            } => (
                10,
                stream,
                url,
                closed as i32 | ((ui_sent as i32) << 3) | ((frame_sent as i32) << 4),
                expected,
            ),
            Event::CommitStop {
                expected,
                closed,
                sent,
            } => (11, 0, None, closed as i32 | ((sent as i32) << 3), expected),
            Event::RecoveryAllowed { stream, closed } => (12, stream, None, closed as i32, 0),
        };
        self.change(event, stream, url, flags, expected)
    }

    pub fn new(initial: Option<Url>) -> Self {
        Self {
            retained: initial,
            content: None,
        }
    }

    #[cfg(test)]
    pub(crate) fn token(&self) -> Vec<i64> {
        let mut words = vec![
            1,
            self.content.is_some() as i64,
            self.content.as_ref().map_or(0, |c| c.stream as i64),
            self.content.as_ref().is_some_and(|c| c.shown) as i64,
        ];
        for url in [
            self.retained.as_ref(),
            self.content.as_ref().and_then(|c| c.requested.as_ref()),
            self.content.as_ref().and_then(|c| c.displayed.as_ref()),
        ] {
            words.push(url.as_ref().map_or(-1, |s| s.len() as i64));
            if let Some(url) = url {
                words.extend(url.iter().map(|&unit| unit as i64));
            }
        }
        words
    }

    #[cfg(test)]
    pub(crate) fn from_token(words: &[i64]) -> Option<Self> {
        let [1, present @ 0..=1, stream, shown @ 0..=1, rest @ ..] = words else {
            return None;
        };
        let stream = i32::try_from(*stream).ok()?;
        let mut rest = rest;
        let mut urls = Vec::with_capacity(3);
        for _ in 0..3 {
            let (&length, tail) = rest.split_first()?;
            rest = tail;
            if length == -1 {
                urls.push(None);
                continue;
            }
            let length = usize::try_from(length).ok()?;
            if length > rest.len() {
                return None;
            }
            urls.push(Some(
                rest[..length]
                    .iter()
                    .map(|&v| u16::try_from(v))
                    .collect::<Result<Url, _>>()
                    .ok()?,
            ));
            rest = &rest[length..];
        }
        if !rest.is_empty() {
            return None;
        }
        let mut urls = urls.into_iter();
        let retained = urls.next()?;
        let requested = urls.next()?;
        let displayed = urls.next()?;
        let content = if *present == 1 {
            Some(Content {
                stream,
                requested,
                displayed,
                shown: *shown == 1,
            })
        } else {
            if stream != 0 || *shown != 0 || requested.is_some() || displayed.is_some() {
                return None;
            }
            None
        };
        Some(Self { retained, content })
    }

    fn change(
        mut self,
        event: i32,
        stream: i32,
        url: Option<Url>,
        flags: i32,
        expected: i32,
    ) -> Change {
        let closed = flags & 1 != 0;
        let configured = flags & 2 != 0;
        let send = flags & 4 != 0;
        let ui_sent = flags & 8 != 0;
        let frame_sent = flags & 16 != 0;
        let mut accepted = false;
        let mut send_url = None;
        let mut need_key_frame = false;
        let mut rotate_route_token = false;
        match event {
            1 => {
                self.content = Some(Content {
                    stream,
                    requested: self.retained.clone(),
                    displayed: url,
                    shown: true,
                });
                rotate_route_token = true;
                accepted = true;
            }
            2 => {
                self.content = None;
                accepted = true;
            }
            3 | 4 => {
                let current = self.content.as_ref();
                if !closed
                    && configured
                    && (event == 4 || current.is_some_and(|c| c.stream == stream))
                {
                    self.retained = url.clone();
                    if let Some(current) = self.content.as_mut() {
                        current.requested = url.clone();
                        if send && (event == 3 || !current.shown || current.displayed != url) {
                            send_url = url;
                        }
                    }
                    accepted = true;
                }
            }
            5 | 6 => {
                if !closed && stream > 0 {
                    if let Some(current) = &self.content {
                        if event == 6 {
                            accepted = true;
                        } else {
                            send_url = current.requested.clone();
                            accepted = send_url.is_some();
                        }
                    }
                }
            }
            7 => {
                if let Some(current) = &self.content {
                    if current.shown && current.requested != current.displayed {
                        send_url = current.requested.clone();
                    }
                }
                accepted = send_url.is_some();
            }
            8 | 9 => {
                accepted = !closed && self.content.as_ref().is_some_and(|c| c.stream == stream);
                need_key_frame = event == 9 && ui_sent && accepted;
            }
            10 | 11 => {
                if let Some(current) = self.content.as_mut() {
                    let late =
                        closed || current.stream != expected || (event == 10 && stream != expected);
                    if late {
                        if ui_sent {
                            current.displayed = None;
                            if event == 11 {
                                current.shown = false;
                            }
                            rotate_route_token = true;
                        }
                    } else if event == 11 {
                        if ui_sent {
                            current.shown = false;
                        }
                        accepted = ui_sent;
                    } else {
                        if ui_sent {
                            current.displayed = if frame_sent { url } else { None };
                            current.shown = true;
                            rotate_route_token = true;
                        }
                        accepted = frame_sent;
                    }
                }
            }
            12 => {
                accepted = !closed
                    && stream > 0
                    && self
                        .content
                        .as_ref()
                        .is_some_and(|current| current.stream == stream && current.shown);
            }
            _ => unreachable!("validated JNI operation"),
        }
        Change {
            state: self,
            accepted,
            send_url,
            need_key_frame,
            rotate_route_token,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn url(text: &str) -> Option<Url> {
        Some(text.encode_utf16().collect())
    }

    #[test]
    fn retained_selection_and_partial_commit() {
        let state = State::new(url("initial"))
            .change(4, 0, url("map"), 2, 0)
            .state;
        let state = state.change(1, 1, url("initial"), 0, 0).state;
        assert_eq!(state.clone().change(7, 0, None, 0, 0).send_url, url("map"));
        let failed = state.clone().change(10, 1, url("map"), 8, 1);
        assert!(!failed.accepted);
        assert!(failed.rotate_route_token);
        assert_eq!(failed.state.content.as_ref().unwrap().displayed, None);
        assert!(failed.state.content.as_ref().unwrap().shown);
        let unsent = state.clone().change(10, 1, url("map"), 0, 1);
        assert_eq!(unsent.state, state);
        assert!(!unsent.rotate_route_token);
        let state = failed
            .state
            .change(2, 0, None, 0, 0)
            .state
            .change(1, 2, url("initial"), 0, 0)
            .state;
        assert_eq!(state.content.unwrap().requested, url("map"));
    }

    #[test]
    fn late_commands_invalidate_new_stream_and_stop_preserves_normal_identity() {
        let state = State::new(url("map")).change(1, 2, url("map"), 0, 0).state;
        let stopped = state.clone().change(11, 0, None, 8, 2);
        assert!(stopped.accepted);
        assert!(!stopped.rotate_route_token);
        assert_eq!(
            stopped.state.content.as_ref().unwrap().displayed,
            url("map")
        );
        let late_show = stopped.state.change(10, 2, url("map"), 8 | 16, 1);
        assert!(!late_show.accepted);
        assert!(late_show.rotate_route_token);
        assert!(!late_show.state.content.unwrap().shown);
        let late_stop = state.change(11, 0, None, 8, 1);
        assert!(!late_stop.accepted);
        assert!(late_stop.rotate_route_token);
        assert_eq!(late_stop.state.content.as_ref().unwrap().displayed, None);
        assert!(!late_stop.state.content.unwrap().shown);
    }

    #[test]
    fn opaque_snapshots_keep_all_java_utf16_units_and_reject_malformed_values() {
        let state = State::new(Some(vec![0, 0xd800, 0xdc00, 0xffff]))
            .change(1, 1, Some(vec![]), 0, 0)
            .state;
        assert_eq!(State::from_token(&state.token()), Some(state));
        assert!(State::from_token(&[1, 0, 0, 0, i64::MAX, -1, -1]).is_none());
        assert!(State::from_token(&[1, 0, 0, 0, 1, 65536, -1, -1]).is_none());
    }
}
