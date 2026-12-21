use super::{Bounds, CardBackground};
use crate::frame::Rgba;

type Color = fn(i32, i32, i32) -> bool;

pub(super) enum Layout {
    FullScreen,
    Dashboard,
}

pub(super) struct Photo {
    pub bounds: Bounds,
    pub footer_bottom: usize,
}

pub(super) fn find(frame: &Rgba<'_>, layout: Layout) -> Option<Photo> {
    Scan {
        frame,
        step: super::scan_step(frame),
    }
    .find(layout)
}

struct Scan<'f, 'a> {
    frame: &'f Rgba<'a>,
    step: usize,
}

impl Scan<'_, '_> {
    fn is(&self, x: usize, y: usize, color: Color) -> bool {
        self.frame
            .rgb(x, y)
            .is_some_and(|[red, green, blue]| color(red.into(), green.into(), blue.into()))
    }

    fn find(&self, layout: Layout) -> Option<Photo> {
        let (width, height, step) = (self.frame.width(), self.frame.height(), self.step);
        let (rows, columns, widths) = match layout {
            Layout::FullScreen => (
                height / 4..height * 3 / 4,
                step * 2..width / 2,
                width / 10..=width / 3,
            ),
            Layout::Dashboard => (
                height * 42 / 100..height * 55 / 100,
                width * 68 / 100..width * 97 / 100,
                width / 5..=width / 4,
            ),
        };
        for y in rows.step_by(step) {
            let mut start = None;
            for x in columns.clone().step_by(step) {
                if self.is(x, y, footer_bright) {
                    start.get_or_insert(x);
                    continue;
                }
                let Some(left) = start.take() else {
                    continue;
                };
                let span = x - left;
                if !widths.contains(&span) {
                    continue;
                }
                let center = left + span / 2;
                let Some(footer_bottom) = (1..=3)
                    .map(|offset| y + offset * step)
                    .find(|&row| !self.is(center, row, footer_bright))
                else {
                    continue;
                };
                let probes = [left + span / 4, center, x - span / 4];
                let footer = footer_bottom - step;
                let Some(last_bottom) = footer.checked_sub(span / 10) else {
                    continue;
                };
                let first_bottom = footer.saturating_sub(span * 16 / 100);
                let Some(photo_bottom) = (first_bottom..=last_bottom).find(|&row| {
                    probes.iter().all(|&col| {
                        self.is(col, row, footer_dark) && self.is(col, row + step, footer_dark)
                    })
                }) else {
                    continue;
                };
                let Some(expected_top) = photo_bottom.checked_sub(span * 17 / 25) else {
                    continue;
                };
                if expected_top < step * 4 {
                    continue;
                }
                let card = match layout {
                    Layout::FullScreen => {
                        CardBackground::sample(self.frame, center, expected_top - step * 3, step)
                            .unwrap_or(CardBackground::FullScreen)
                    }
                    Layout::Dashboard => CardBackground::Dashboard,
                };
                let Some(photo_top) =
                    (expected_top - step * 2..=expected_top + step * 2).find(|&row| {
                        card.confirms_border(|border| {
                            probes.iter().all(|&col| {
                                border.matches(self.frame, col, row - step)
                                    || border.matches(self.frame, col, row - 2 * step)
                            })
                        }) && probes
                            .iter()
                            .filter(|&&col| {
                                !card.confirms_border(|border| border.matches(self.frame, col, row))
                            })
                            .count()
                            >= 2
                    })
                else {
                    continue;
                };
                let middle = (photo_top + photo_bottom) / 2;
                if !card.confirms_border(|border| {
                    border.matches(self.frame, left - step * 2, middle)
                        && border.matches(self.frame, x + step * 2, middle)
                }) {
                    continue;
                }
                let mut route_pixels = 0;
                for route_y in (middle..photo_bottom).step_by(step) {
                    for route_x in (left..x).step_by(step) {
                        if self.is(route_x, route_y, blue_route) {
                            route_pixels += 1;
                        }
                    }
                    if route_pixels >= span / step {
                        return Some(Photo {
                            bounds: Bounds {
                                x: left,
                                y: photo_top,
                                width: span,
                                height: photo_bottom - photo_top,
                            },
                            footer_bottom,
                        });
                    }
                }
            }
        }
        None
    }
}

pub(super) fn dashboard_backdrop(red: i32, green: i32, blue: i32) -> bool {
    let shaded =
        (24..=100).contains(&red) && (13..=46).contains(&(blue - red)) && (green - red).abs() <= 18;
    let light = red.min(green).min(blue) >= 180
        && red.max(green).max(blue) - red.min(green).min(blue) <= 40;
    shaded || light || (blue - red >= 13 && super::card_background(red, green, blue))
}

pub(super) fn footer_bright(red: i32, green: i32, blue: i32) -> bool {
    red <= 45 && green - red >= 20 && blue >= 100 && blue - green >= 50
}

fn footer_dark(red: i32, green: i32, blue: i32) -> bool {
    red <= 18 && green <= 35 && (20..=65).contains(&blue) && blue - green >= 12
}

pub(super) fn blue_route(red: i32, green: i32, blue: i32) -> bool {
    (28..=105).contains(&red)
        && (70..=165).contains(&green)
        && blue >= 150
        && green - red >= 25
        && blue - green >= 65
}
