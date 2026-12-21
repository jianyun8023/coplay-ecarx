mod dashboard;
mod full_screen;
pub mod material;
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

fn full_screen_card_background(red: i32, green: i32, blue: i32) -> bool {
    card_background(red, green, blue)
        || (red <= 22
            && green <= 30
            && blue <= 50
            && (4..=12).contains(&(green - red))
            && blue - red >= 23)
}

#[derive(Clone, Copy)]
enum CardBackground {
    Black,
    FullScreen,
    Dashboard,
    Sampled([u8; 3]),
}

impl CardBackground {
    fn deep_blue(red: i32, green: i32, blue: i32) -> bool {
        red <= 48 && (4..=14).contains(&(green - red)) && (23..=40).contains(&(blue - red))
    }

    fn sample(frame: &Rgba<'_>, x: usize, y: usize, step: usize) -> Option<Self> {
        let rgb = frame.rgb(x, y)?;
        let [red, green, blue] = rgb.map(i32::from);
        if full_screen_card_background(red, green, blue) || !Self::deep_blue(red, green, blue) {
            return None;
        }
        let sample = Self::Sampled(rgb);
        let offset = frame.width() / 32;
        let wide = sample.matches(frame, x + offset, y)
            || (x >= offset && sample.matches(frame, x - offset, y));
        (wide && sample.matches(frame, x, y.checked_sub(step)?)).then_some(sample)
    }

    fn confirms_border(self, check: impl Fn(Self) -> bool) -> bool {
        (matches!(self, Self::Sampled(_)) && check(Self::FullScreen)) || check(self)
    }

    fn matches(self, frame: &Rgba<'_>, x: usize, y: usize) -> bool {
        let Some(rgb) = frame.rgb(x, y) else {
            return false;
        };
        let [red, green, blue] = rgb.map(i32::from);
        match self {
            Self::Black => card_black(red, green, blue),
            Self::FullScreen => full_screen_card_background(red, green, blue),
            Self::Dashboard => street_photo::dashboard_backdrop(red, green, blue),
            Self::Sampled(reference) => {
                Self::deep_blue(red, green, blue)
                    && rgb
                        .into_iter()
                        .zip(reference)
                        .all(|(value, expected)| value.abs_diff(expected) <= 6)
            }
        }
    }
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

fn yellow_route(red: i32, green: i32, blue: i32) -> bool {
    red >= 175 && green >= 110 && red - blue >= 95 && green - blue >= 65
}

fn has_yellow_route(frame: &Rgba<'_>, area: Bounds, step: usize) -> bool {
    let mut route_pixels = 0;
    for row in (area.y + area.height / 6..area.y + area.height).step_by(step) {
        for col in (area.x + step..(area.x + area.width).saturating_sub(step)).step_by(step) {
            if frame.rgb(col, row).is_some_and(|[red, green, blue]| {
                yellow_route(red.into(), green.into(), blue.into())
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
