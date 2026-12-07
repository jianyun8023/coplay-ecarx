mod detect;
#[cfg(test)]
mod tests;

pub const MAX_OUTPUT_WIDTH: usize = 330;
pub const VISIBLE_NANOS: i64 = 800_000_000;

#[derive(Clone, Copy, Debug)]
pub struct RgbaFrame<'a> {
    data: &'a [u8],
    width: usize,
    height: usize,
    stride: usize,
}

impl<'a> RgbaFrame<'a> {
    pub fn new(data: &'a [u8], width: usize, height: usize, stride: usize) -> Option<Self> {
        let row_bytes = width.checked_mul(4)?;
        if row_bytes == 0 || stride < row_bytes {
            return None;
        }
        let used = height
            .checked_sub(1)?
            .checked_mul(stride)?
            .checked_add(row_bytes)?;
        Some(Self {
            data: data.get(..used)?,
            width,
            height,
            stride,
        })
    }

    pub fn width(&self) -> usize {
        self.width
    }

    pub fn height(&self) -> usize {
        self.height
    }

    fn rgb(&self, x: usize, y: usize) -> Option<(i32, i32, i32)> {
        if x >= self.width || y >= self.height {
            return None;
        }
        let index = y * self.stride + x * 4;
        let pixel = self.data.get(index..index + 3)?;
        Some((pixel[0].into(), pixel[1].into(), pixel[2].into()))
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub struct Bounds {
    pub x: usize,
    pub y: usize,
    pub width: usize,
    pub height: usize,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum JunctionKind {
    Diagram,
    StreetPhoto,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub struct Junction {
    pub kind: JunctionKind,
    pub bounds: Bounds,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct OutputSize {
    pub width: usize,
    pub height: usize,
}

impl OutputSize {
    fn bytes(self) -> usize {
        self.width * self.height * 4
    }
}

pub fn find(frame: &RgbaFrame<'_>) -> Option<Junction> {
    detect::find(frame)
}

pub fn output_size(bounds: Bounds) -> Option<OutputSize> {
    let width = bounds.width.min(MAX_OUTPUT_WIDTH);
    let height = bounds.height.checked_mul(width)? / bounds.width.max(1);
    (width > 0 && height > 0).then_some(OutputSize { width, height })
}

pub fn downsample(frame: &RgbaFrame<'_>, bounds: Bounds, out: &mut Vec<u8>) -> Option<OutputSize> {
    let right = bounds.x.checked_add(bounds.width)?;
    let bottom = bounds.y.checked_add(bounds.height)?;
    if right > frame.width || bottom > frame.height {
        return None;
    }
    let size = output_size(bounds)?;
    out.clear();
    out.reserve(size.bytes());
    for y in 0..size.height {
        let row = (bounds.y + y * bounds.height / size.height) * frame.stride;
        for x in 0..size.width {
            let index = row + 4 * (bounds.x + x * bounds.width / size.width);
            out.extend_from_slice(&frame.data[index..index + 3]);
            out.push(u8::MAX);
        }
    }
    Some(size)
}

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
        size: OutputSize,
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
    pending: Option<OutputSize>,
    published: Vec<u8>,
    published_size: Option<OutputSize>,
}

impl JunctionImageState {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn sample(
        &mut self,
        frame: Option<&RgbaFrame<'_>>,
        sample_ns: i64,
        now_ns: i64,
    ) -> Decision {
        self.pending = None;
        if self.last_sample_ns.is_some_and(|last| sample_ns <= last) {
            return Decision::Ignore;
        }
        self.last_sample_ns = Some(sample_ns);
        let found = frame.and_then(|frame| find(frame).map(|junction| (frame, junction)));
        let previous = self
            .candidate
            .take()
            .filter(|&(_, seen_at)| now_ns.saturating_sub(seen_at) < VISIBLE_NANOS)
            .map(|(junction, _)| junction);
        self.candidate = found.map(|(_, junction)| (junction, now_ns));
        let Some((frame, junction)) = found.filter(|&(_, junction)| previous == Some(junction))
        else {
            return self.hide();
        };
        let Some(size) = downsample(frame, junction.bounds, &mut self.scratch) else {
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

    fn write(&self, size: OutputSize, target: RenderTarget<'_>) -> bool {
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
            || self.scratch.len() != size.bytes()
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
