use super::{day_diagram_green, diagram_green, street_photo, yellow_route, JunctionKind};
use crate::frame::Rgba;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum JunctionCue {
    #[default]
    None,
    Diagram,
    StreetPhoto,
    Dashboard,
    GreenRoute,
    BlueRoute,
    CompactCard,
    ExpandedCard,
}

pub fn probe(frame: &Rgba<'_>, recognized: Option<JunctionKind>) -> JunctionCue {
    match recognized {
        Some(JunctionKind::Diagram) => return JunctionCue::Diagram,
        Some(JunctionKind::StreetPhoto) => return JunctionCue::StreetPhoto,
        Some(JunctionKind::Dashboard) => return JunctionCue::Dashboard,
        None if !super::large_enough(frame) => return JunctionCue::None,
        None => {}
    }
    let left = panel(frame, 7);
    if matches!(left, JunctionCue::GreenRoute | JunctionCue::BlueRoute) {
        return left;
    }
    match panel(frame, 71) {
        cue @ (JunctionCue::GreenRoute | JunctionCue::BlueRoute) => cue,
        _ => left,
    }
}

fn panel(frame: &Rgba<'_>, left_percent: usize) -> JunctionCue {
    let w = frame.width();
    let h = frame.height();
    let left = w * left_percent / 100;
    let span = w * 27 / 100;
    let columns = (0..32).map(|i| left + (2 * i + 1) * span / 64);
    let Some(header) = frame.rgb(left + span * 4 / 5, w / 22) else {
        return JunctionCue::None;
    };
    let background = |rgb: [u8; 3]| {
        rgb.into_iter()
            .zip(header)
            .all(|(a, b)| a.abs_diff(b) <= 16)
    };
    let matches = |y| {
        columns
            .clone()
            .filter(|&x| frame.rgb(x, y).is_some_and(background))
            .count()
    };
    let dark_card = header.into_iter().all(|v| v < 115) && matches(w / 22) >= 18;
    let compact = dark_card && matches(w * 11 / 100) >= 20;
    let mut green = 0;
    let mut green_sides = 0;
    let mut yellow_rows = 0;
    let mut blue = 0;
    let mut footer_rows = 0;
    let mut lower_rows = 0;
    let mut picture_rows = 0;
    for y in (w / 13..(w * 35 / 100).min(h)).step_by((w / 240).max(1)) {
        let mut bright = 0;
        let mut dark = 0;
        let mut yellow = false;
        let mut left_green = false;
        let mut right_green = false;
        for (i, x) in columns.clone().enumerate() {
            let Some(rgb) = frame.rgb(x, y) else { continue };
            let [r, g, b] = rgb.map(i32::from);
            if day_diagram_green(r, g, b) || (r < 170 && diagram_green(r, g, b)) {
                green += 1;
                left_green |= i < 6;
                right_green |= i >= 26;
            }
            yellow |= yellow_route(r, g, b);
            blue += usize::from(street_photo::blue_route(r, g, b));
            bright += usize::from(street_photo::footer_bright(r, g, b));
            dark += usize::from(dark_card && background(rgb));
        }
        green_sides += usize::from(y <= w / 5 && left_green && right_green);
        yellow_rows += usize::from(yellow && y < w * 30 / 100);
        if y > w / 5 {
            if y >= w * 23 / 100
                && blue >= 14
                && bright >= 19
                && columns
                    .clone()
                    .filter(|&x| {
                        frame
                            .rgb(x, y - w / 64)
                            .is_some_and(|[r, g, b]| r <= 40 && g <= 54 && b <= 95 && b > g)
                    })
                    .count()
                    >= 17
            {
                footer_rows += 1;
            }
            if !compact
                && dark >= 27
                && picture_rows >= 16
                && frame.rgb(left - w / 50, y).is_some_and(|c| !background(c))
                && frame
                    .rgb(left + span + w / 70, y)
                    .is_some_and(|c| !background(c))
            {
                lower_rows += 1;
            }
        } else if dark <= 5 {
            picture_rows += 1;
        }
    }
    if green >= 160 && green_sides >= 5 && yellow_rows >= 6 {
        JunctionCue::GreenRoute
    } else if footer_rows >= 2 {
        JunctionCue::BlueRoute
    } else if lower_rows >= 3 {
        JunctionCue::ExpandedCard
    } else if compact {
        JunctionCue::CompactCard
    } else {
        JunctionCue::None
    }
}
