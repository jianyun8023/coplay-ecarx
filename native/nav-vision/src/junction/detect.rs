use super::{Bounds, Junction, JunctionKind};
use crate::frame::Rgba;

type Color = fn(i32, i32, i32) -> bool;

pub(super) fn find(frame: &Rgba<'_>) -> Option<Junction> {
    if frame.width() < 320 || frame.height() < 180 {
        return None;
    }
    let scan = Scan {
        frame,
        step: (frame.width() / 480).max(2),
    };
    let diagram = |bounds| Junction {
        kind: JunctionKind::Diagram,
        bounds,
    };
    scan.diagram_by_card()
        .or_else(|| scan.diagram_by_color())
        .map(diagram)
        .or_else(|| {
            scan.street_photo().map(|bounds| Junction {
                kind: JunctionKind::StreetPhoto,
                bounds,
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

    fn diagram_by_card(&self) -> Option<Bounds> {
        let (width, height, step) = (self.frame.width(), self.frame.height(), self.step);
        for y in self.diagram_rows() {
            let Some(header) = y.checked_sub(step) else {
                continue;
            };
            let mut start = None;
            for x in (0..width).step_by(step) {
                if self.is(x, header, card_black) {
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
                    .filter(|&col| self.is_not(col, y + step, card_black))
                    .count();
                let picture_at_bottom = columns
                    .clone()
                    .filter(|&col| self.is_not(col, lower, card_black))
                    .count();
                let black_below = columns
                    .filter(|&col| self.is(col, below, card_black))
                    .count();
                if picture_at_top < 5 || picture_at_bottom < 4 || black_below < 6 {
                    continue;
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
            for x in (0..width).step_by(step) {
                if self.is(x, y, green) {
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
                if self.is(left + span / 4, top_edge, green)
                    || self.is(left + span * 3 / 4, top_edge, green)
                {
                    continue;
                }
                let image_height = span * 16 / 25;
                let bottom = y + image_height;
                if bottom >= height || !self.is(left + span / 2, y + step, green) {
                    continue;
                }
                let lower = bottom.saturating_sub(step * 2);
                if !self.is(left + span / 8, lower, green)
                    && !self.is(left + span * 7 / 8, lower, green)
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
        let step = self.step;
        let mut route_pixels = 0;
        for row in (y + h / 6..y + h).step_by(step) {
            for col in (x + step..(x + w).saturating_sub(step)).step_by(step) {
                if self.is(col, row, yellow) {
                    route_pixels += 1;
                }
            }
            if route_pixels >= w / step {
                return true;
            }
        }
        false
    }

    fn street_photo(&self) -> Option<Bounds> {
        let (width, height, step) = (self.frame.width(), self.frame.height(), self.step);
        for y in (height / 4..height * 3 / 4).step_by(step) {
            let mut start = None;
            for x in (step * 2..width.saturating_sub(step * 2)).step_by(step) {
                if self.is(x, y, footer_bright) {
                    start.get_or_insert(x);
                    continue;
                }
                let Some(left) = start.take() else {
                    continue;
                };
                let span = x - left;
                if !(width / 10..=width / 3).contains(&span) {
                    continue;
                }
                let center = left + span / 2;
                if self.is(center, y + step, footer_bright) {
                    continue;
                }
                let probes = [left + span / 4, center, x - span / 4];
                let Some(last_bottom) = y.checked_sub(span / 10) else {
                    continue;
                };
                let first_bottom = y.saturating_sub(span * 16 / 100);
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
                if expected_top < step * 3 {
                    continue;
                }
                let Some(photo_top) =
                    (expected_top - step * 2..=expected_top + step * 2).find(|&row| {
                        probes
                            .iter()
                            .all(|&col| self.is(col, row - step, card_black))
                            && probes
                                .iter()
                                .filter(|&&col| self.is_not(col, row, card_black))
                                .count()
                                >= 2
                    })
                else {
                    continue;
                };
                let middle = (photo_top + photo_bottom) / 2;
                if !self.is(left - step * 2, middle, card_black)
                    || !self.is(x + step * 2, middle, card_black)
                {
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
                        return Some(Bounds {
                            x: left,
                            y: photo_top,
                            width: span,
                            height: photo_bottom - photo_top,
                        });
                    }
                }
            }
        }
        None
    }
}

fn card_black(red: i32, green: i32, blue: i32) -> bool {
    red <= 15 && green <= 15 && blue <= 15
}

fn green(red: i32, green: i32, blue: i32) -> bool {
    green >= 85
        && (30..=120).contains(&(green - red))
        && (15..=65).contains(&(green - blue))
        && blue - red >= 10
}

fn yellow(red: i32, green: i32, blue: i32) -> bool {
    red >= 175 && green >= 110 && red - blue >= 95 && green - blue >= 65
}

fn footer_bright(red: i32, green: i32, blue: i32) -> bool {
    red <= 45 && green - red >= 20 && blue >= 100 && blue - green >= 50
}

fn footer_dark(red: i32, green: i32, blue: i32) -> bool {
    red <= 18 && green <= 35 && (20..=65).contains(&blue) && blue - green >= 14
}

fn blue_route(red: i32, green: i32, blue: i32) -> bool {
    (28..=105).contains(&red)
        && (70..=165).contains(&green)
        && blue >= 150
        && green - red >= 25
        && blue - green >= 65
}
