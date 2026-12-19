mod dashboard;
mod full_screen;
mod street_photo;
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
    find_with_dashboard_window(frame).0
}

pub fn find_with_dashboard_window(frame: &Rgba<'_>) -> (Option<Junction>, Option<Bounds>) {
    if !large_enough(frame) {
        return (None, None);
    }
    match find_dashboard(frame) {
        Some((junction, window)) => (Some(junction), Some(window)),
        None => (full_screen::find(frame), None),
    }
}

pub fn dashboard_window(frame: &Rgba<'_>) -> Option<Bounds> {
    large_enough(frame)
        .then(|| find_dashboard(frame).map(|(_, window)| window))
        .flatten()
}

fn find_dashboard(frame: &Rgba<'_>) -> Option<(Junction, Bounds)> {
    if let Some(photo) = street_photo::find(frame, street_photo::Layout::Dashboard) {
        let width = frame.width();
        let window = Bounds {
            x: width * 70 / 100,
            y: photo.bounds.y,
            width: width * 29 / 100,
            height: photo.footer_bottom - photo.bounds.y,
        };
        return Some((
            Junction {
                kind: JunctionKind::StreetPhoto,
                bounds: photo.bounds,
            },
            window,
        ));
    }
    dashboard::find(frame).map(|(bounds, window)| {
        (
            Junction {
                kind: JunctionKind::Dashboard,
                bounds,
            },
            window,
        )
    })
}

fn large_enough(frame: &Rgba<'_>) -> bool {
    frame.width() >= 320 && frame.height() >= 180
}

pub fn scan_step(frame: &Rgba<'_>) -> usize {
    (frame.width() / 480).max(2)
}

fn card_black(red: i32, green: i32, blue: i32) -> bool {
    red <= 15 && green <= 15 && blue <= 15
}

fn card_background(red: i32, green: i32, blue: i32) -> bool {
    red <= 15 && green <= 23 && blue <= 50
}

fn diagram_green(red: i32, green: i32, blue: i32) -> bool {
    green >= 85
        && (30..=120).contains(&(green - red))
        && (15..=65).contains(&(green - blue))
        && blue - red >= 10
}

fn day_diagram_green(red: i32, green: i32, blue: i32) -> bool {
    green >= 175
        && (65..=115).contains(&(green - red))
        && (60..=105).contains(&(green - blue))
        && (0..=25).contains(&(blue - red))
}

fn has_yellow_route(frame: &Rgba<'_>, area: Bounds, step: usize) -> bool {
    let mut route_pixels = 0;
    for row in (area.y + area.height / 6..area.y + area.height).step_by(step) {
        for col in (area.x + step..(area.x + area.width).saturating_sub(step)).step_by(step) {
            if frame.rgb(col, row).is_some_and(|[red, green, blue]| {
                let (red, green, blue) = (i32::from(red), i32::from(green), i32::from(blue));
                red >= 175 && green >= 110 && red - blue >= 95 && green - blue >= 65
            }) {
                route_pixels += 1;
            }
        }
        if route_pixels >= area.width / step {
            return true;
        }
    }
    false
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
