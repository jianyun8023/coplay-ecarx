#[cfg(test)]
mod tests;

pub use ::nav_vision::junction::{Bounds, Junction, JunctionKind, Size};

use super::frame::Rgba;
use ::nav_vision::junction;

pub const MAX_OUTPUT_WIDTH: usize = 330;
pub const VISIBLE_NANOS: i64 = 800_000_000;
const CONFIRMATION_NANOS: i64 = 1_250_000_000;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Decision {
    Ignore,
    Hide,
    Reuse {
        junction: Junction,
        visible_until_ns: i64,
    },
    Render {
        junction: Junction,
        size: Size,
        visible_until_ns: i64,
    },
}

pub struct RenderTarget<'a> {
    pub pixels: &'a mut [u8],
    pub width: usize,
    pub height: usize,
    pub stride: usize,
}

#[derive(Default)]
pub struct JunctionImageState {
    last_sample_ns: Option<i64>,
    candidate: Option<(Junction, i64)>,
    scratch: Vec<u8>,
    pending: Option<Size>,
    published: Vec<u8>,
    published_size: Option<Size>,
}

impl JunctionImageState {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn sample(&mut self, frame: Option<&Rgba<'_>>, sample_ns: i64, now_ns: i64) -> Decision {
        self.pending = None;
        if self.last_sample_ns.is_some_and(|last| sample_ns <= last) {
            return Decision::Ignore;
        }
        self.last_sample_ns = Some(sample_ns);
        let found = frame.and_then(|frame| junction::find(frame).map(|junction| (frame, junction)));
        let previous = self
            .candidate
            .take()
            .filter(|&(_, seen_at)| now_ns.saturating_sub(seen_at) < CONFIRMATION_NANOS)
            .map(|(junction, _)| junction);
        self.candidate = found.map(|(_, junction)| (junction, now_ns));
        let Some((frame, junction)) = found else {
            return self.hide();
        };
        let tolerance = junction::scan_step(frame);
        if !previous.is_some_and(|previous| {
            let a = previous.bounds;
            let b = junction.bounds;
            previous.kind == junction.kind
                && a.x.abs_diff(b.x) <= tolerance
                && a.y.abs_diff(b.y) <= tolerance
                && a.width.abs_diff(b.width) <= tolerance
                && a.height.abs_diff(b.height) <= tolerance
        }) {
            if self.published_size.is_some()
                && junction.kind == JunctionKind::StreetPhoto
                && previous.is_some_and(|previous| previous.kind == JunctionKind::StreetPhoto)
            {
                return Decision::Ignore;
            }
            return self.hide();
        }
        let Some(size) =
            junction::downsample(frame, junction.bounds, MAX_OUTPUT_WIDTH, &mut self.scratch)
        else {
            return self.hide();
        };
        let visible_until_ns = now_ns.saturating_add(VISIBLE_NANOS);
        if self.published_size == Some(size) && self.published == self.scratch {
            return Decision::Reuse {
                junction,
                visible_until_ns,
            };
        }
        self.pending = Some(size);
        Decision::Render {
            junction,
            size,
            visible_until_ns,
        }
    }

    pub fn render(&mut self, target: Option<RenderTarget<'_>>) -> bool {
        let pending = self.pending.take();
        let written = match (pending, target) {
            (Some(size), Some(target)) => self.write(size, target),
            _ => false,
        };
        if written {
            std::mem::swap(&mut self.scratch, &mut self.published);
            self.published_size = pending;
        } else {
            self.published_size = None;
        }
        written
    }

    fn write(&self, size: Size, target: RenderTarget<'_>) -> bool {
        let row_bytes = size.width * 4;
        let Some(used) = target
            .stride
            .checked_mul(size.height - 1)
            .and_then(|offset| offset.checked_add(row_bytes))
        else {
            return false;
        };
        if target.width != size.width
            || target.height != size.height
            || target.stride < row_bytes
            || target.pixels.len() < used
            || self.scratch.len() != size.rgba_bytes()
        {
            return false;
        }
        for (source, destination) in self
            .scratch
            .chunks_exact(row_bytes)
            .zip(target.pixels.chunks_mut(target.stride))
        {
            destination[..row_bytes].copy_from_slice(source);
        }
        true
    }

    fn hide(&mut self) -> Decision {
        self.published_size = None;
        Decision::Hide
    }
}
