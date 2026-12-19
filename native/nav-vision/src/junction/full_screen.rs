use super::{
    card_background, card_black, day_diagram_green, diagram_green, has_yellow_route, street_photo,
    Bounds, Junction, JunctionKind,
};
use crate::frame::Rgba;

type Color = fn(i32, i32, i32) -> bool;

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

    fn is_not(&self, x: usize, y: usize, color: Color) -> bool {
        self.frame
            .rgb(x, y)
            .is_some_and(|[red, green, blue]| !color(red.into(), green.into(), blue.into()))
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
        let backdrop: Color = if daytime { card_background } else { card_black };
        let (width, height, step) = (self.frame.width(), self.frame.height(), self.step);
        for y in self.diagram_rows() {
            let green_row = y + 2 * step;
            if daytime
                && !(0..width / 2)
                    .step_by(width / 32)
                    .any(|x| self.is(x, green_row, day_diagram_green))
            {
                continue;
            }
            let Some(header) = y.checked_sub(step) else {
                continue;
            };
            let mut start = None;
            for x in (0..width / 2).step_by(step) {
                if self.is(x, header, backdrop) {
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
                    .filter(|&col| self.is_not(col, y + step, backdrop))
                    .count();
                let picture_at_bottom = columns
                    .clone()
                    .filter(|&col| self.is_not(col, lower, backdrop))
                    .count();
                let dark_below = columns.filter(|&col| self.is(col, below, backdrop)).count();
                if picture_at_top < 5 || picture_at_bottom < 4 || dark_below < 6 {
                    continue;
                }
                if daytime {
                    let green =
                        |i: usize| self.is(left + span * i / 8, green_row, day_diagram_green);
                    if !(1..=3).any(green) || !(5..=7).any(green) {
                        continue;
                    }
                }
                if self.yellow_route(left, y, span, image_height) {
                    return Some(self.diagram_bounds(left, y, span, image_height));
                }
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
