use super::{
    day_diagram_green, diagram_green, has_yellow_route, street_photo, Bounds, CardBackground,
    Junction, JunctionKind,
};
use crate::frame::Rgba;

type Color = fn(i32, i32, i32) -> bool;

fn day_sky(red: i32, green: i32, blue: i32) -> bool {
    blue >= 220 && (25..=75).contains(&(green - red)) && (30..=100).contains(&(blue - green))
}

fn day_diagram_top(red: i32, green: i32, blue: i32) -> bool {
    day_diagram_green(red, green, blue) || day_sky(red, green, blue)
}

fn grass(red: i32, green: i32, blue: i32) -> bool {
    day_diagram_green(red, green, blue)
        || (green >= 165
            && (40..=65).contains(&(green - red))
            && (50..=80).contains(&(green - blue))
            && (5..=25).contains(&(red - blue)))
}

pub(super) fn find(frame: &Rgba<'_>) -> Option<Junction> {
    let scan = Scan {
        frame,
        step: super::scan_step(frame),
    };
    let diagram = |bounds| Junction {
        kind: JunctionKind::Diagram,
        bounds,
    };
    scan.diagram_by_card(false)
        .or_else(|| scan.diagram_by_color())
        .or_else(|| scan.diagram_by_card(true))
        .map(diagram)
        .or_else(|| {
            street_photo::find(frame, street_photo::Layout::FullScreen).map(|photo| Junction {
                kind: JunctionKind::StreetPhoto,
                bounds: photo.bounds,
            })
        })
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

    fn diagram_rows(&self) -> impl Iterator<Item = usize> {
        let height = self.frame.height();
        (height / 11..height * 2 / 5).step_by(self.step)
    }

    fn diagram_span(&self, span: usize) -> bool {
        (self.frame.width() / 7..=self.frame.width() / 3).contains(&span)
    }

    fn diagram_bounds(&self, left: usize, y: usize, span: usize, image_height: usize) -> Bounds {
        Bounds {
            x: left + self.step,
            y: y + self.step,
            width: span.saturating_sub(2 * self.step),
            height: image_height.saturating_sub(2 * self.step),
        }
    }

    fn diagram_by_card(&self, daytime: bool) -> Option<Bounds> {
        let fixed = if daytime {
            CardBackground::FullScreen
        } else {
            CardBackground::Black
        };
        let (width, step) = (self.frame.width(), self.step);
        for y in self.diagram_rows() {
            let Some(header) = y.checked_sub(step) else {
                continue;
            };
            let mut picture_columns = (0..width / 2)
                .step_by(width / 32)
                .filter(|&x| self.is(x, y + 2 * step, day_diagram_top));
            if daytime && picture_columns.clone().next().is_none() {
                continue;
            }
            if let Some(bounds) = self.diagram_at(y, header, fixed) {
                return Some(bounds);
            }
            if !daytime {
                continue;
            }
            let sampled =
                picture_columns.find_map(|x| CardBackground::sample(self.frame, x, header, step));
            if let Some(bounds) = sampled.and_then(|card| self.diagram_at(y, header, card)) {
                return Some(bounds);
            }
        }
        None
    }

    fn diagram_at(&self, y: usize, header: usize, card: CardBackground) -> Option<Bounds> {
        let (width, height, step) = (self.frame.width(), self.frame.height(), self.step);
        let daytime = !matches!(card, CardBackground::Black);
        let top = y + 2 * step;
        let backdrop = |x, row| card.matches(self.frame, x, row);
        let mut start = None;
        for x in (0..width / 2).step_by(step) {
            if backdrop(x, header) {
                start.get_or_insert(x);
                continue;
            }
            let Some(mut left) = start.take() else {
                continue;
            };
            while daytime && left > 0 && backdrop(left - 1, header) {
                left -= 1;
            }
            let span = x - left;
            if !self.diagram_span(span) {
                continue;
            }
            let image_height = span * 16 / 25;
            let bottom = y + image_height;
            if bottom + step * 2 >= height {
                continue;
            }
            let lower = bottom.saturating_sub(step * 2);
            let below = bottom + step * 2;
            let columns = (1..=7).map(|part| left + span * part / 8);
            let picture_at_top = columns
                .clone()
                .filter(|&col| !backdrop(col, y + step))
                .count();
            let picture_at_bottom = columns.clone().filter(|&col| !backdrop(col, lower)).count();
            if picture_at_top < 5 || picture_at_bottom < 4 {
                continue;
            }
            let has_footer = card.confirms_border(|border| {
                columns
                    .clone()
                    .filter(|&col| border.matches(self.frame, col, below))
                    .count()
                    >= 6
            });
            let green_ends_at_bottom = |part: usize| {
                let col = left + span * part / 8;
                self.is(col, top, diagram_green)
                    && self.is(col, lower, diagram_green)
                    && !self.is(col, below, diagram_green)
            };
            if !has_footer && (daytime || !green_ends_at_bottom(1) || !green_ends_at_bottom(7)) {
                continue;
            }
            if daytime {
                let both_sides = |row, color: Color| {
                    let matches = |i: usize| self.is(left + span * i / 8, row, color);
                    (1..=3).any(matches) && (5..=7).any(matches)
                };
                if !both_sides(top, day_diagram_green)
                    && (columns.filter(|&col| self.is(col, top, day_sky)).count() < 4
                        || !both_sides(y + image_height * 3 / 10, grass))
                {
                    continue;
                }
            }
            if self.yellow_route(left, y, span, image_height) {
                return Some(self.diagram_bounds(left, y, span, image_height));
            }
        }
        None
    }

    fn diagram_by_color(&self) -> Option<Bounds> {
        let (width, height, step) = (self.frame.width(), self.frame.height(), self.step);
        for y in self.diagram_rows() {
            let Some(top_edge) = y.checked_sub(step) else {
                continue;
            };
            let mut start = None;
            for x in (0..width / 2).step_by(step) {
                if self.is(x, y, diagram_green) {
                    start.get_or_insert(x);
                    continue;
                }
                let Some(left) = start.take() else {
                    continue;
                };
                let span = x - left;
                if !self.diagram_span(span) {
                    continue;
                }
                if self.is(left + span / 4, top_edge, diagram_green)
                    || self.is(left + span * 3 / 4, top_edge, diagram_green)
                {
                    continue;
                }
                let image_height = span * 16 / 25;
                let bottom = y + image_height;
                if bottom >= height || !self.is(left + span / 2, y + step, diagram_green) {
                    continue;
                }
                let lower = bottom.saturating_sub(step * 2);
                if !self.is(left + span / 8, lower, diagram_green)
                    && !self.is(left + span * 7 / 8, lower, diagram_green)
                {
                    continue;
                }
                if self.yellow_route(left, y, span, image_height) {
                    return Some(self.diagram_bounds(left, y, span, image_height));
                }
            }
        }
        None
    }

    fn yellow_route(&self, x: usize, y: usize, w: usize, h: usize) -> bool {
        has_yellow_route(
            self.frame,
            Bounds {
                x,
                y,
                width: w,
                height: h,
            },
            self.step,
        )
    }
}
