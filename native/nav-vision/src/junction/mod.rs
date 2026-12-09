mod dashboard;
mod full_screen;
#[cfg(test)]
mod tests;

use crate::frame::Rgba;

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
    Dashboard,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub struct Junction {
    pub kind: JunctionKind,
    pub bounds: Bounds,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Size {
    pub width: usize,
    pub height: usize,
}

impl Size {
    pub fn rgba_bytes(self) -> usize {
        self.width * self.height * 4
    }
}

pub fn find(frame: &Rgba<'_>) -> Option<Junction> {
    dashboard_window(frame)
        .map(|bounds| Junction {
            kind: JunctionKind::Dashboard,
            bounds,
        })
        .or_else(|| {
            large_enough(frame)
                .then(|| full_screen::find(frame))
                .flatten()
        })
}

pub fn dashboard_window(frame: &Rgba<'_>) -> Option<Bounds> {
    large_enough(frame)
        .then(|| dashboard::find(frame))
        .flatten()
}

fn large_enough(frame: &Rgba<'_>) -> bool {
    frame.width() >= 320 && frame.height() >= 180
}

fn scan_step(frame: &Rgba<'_>) -> usize {
    (frame.width() / 480).max(2)
}

pub fn scaled_size(bounds: Bounds, max_width: usize) -> Option<Size> {
    let width = bounds.width.min(max_width);
    let height = bounds.height.checked_mul(width)? / bounds.width.max(1);
    (width > 0 && height > 0).then_some(Size { width, height })
}

pub fn downsample(
    frame: &Rgba<'_>,
    bounds: Bounds,
    max_width: usize,
    out: &mut Vec<u8>,
) -> Option<Size> {
    let right = bounds.x.checked_add(bounds.width)?;
    let bottom = bounds.y.checked_add(bounds.height)?;
    if right > frame.width() || bottom > frame.height() {
        return None;
    }
    let size = scaled_size(bounds, max_width)?;
    out.clear();
    out.reserve(size.rgba_bytes());
    for y in 0..size.height {
        let row = frame.row(bounds.y + y * bounds.height / size.height);
        for x in 0..size.width {
            let index = 4 * (bounds.x + x * bounds.width / size.width);
            out.extend_from_slice(&row[index..index + 3]);
            out.push(u8::MAX);
        }
    }
    Some(size)
}
