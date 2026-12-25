use super::{
    day_diagram_green, diagram_green, has_yellow_route, street_photo::dashboard_backdrop, Bounds,
};
use crate::frame::Rgba;

pub(super) fn find(frame: &Rgba<'_>) -> Option<(Bounds, Bounds)> {
    let pane = Pane {
        frame,
        step: super::scan_step(frame),
    };
    (frame.height() / 8..frame.height() / 2)
        .step_by(pane.step)
        .find_map(|y| pane.window_at(y))
        .map(|bounds| (bounds, bounds))
        .or_else(|| pane.diagram_without_bezel())
}

struct Pane<'f, 'a> {
    frame: &'f Rgba<'a>,
    step: usize,
}

impl Pane<'_, '_> {
    fn diagram_without_bezel(&self) -> Option<(Bounds, Bounds)> {
        let (width, height, step) = (self.frame.width(), self.frame.height(), self.step);
        let probes = [width * 73 / 100, width * 95 / 100];
        let green = |x, y| {
            self.frame.rgb(x, y).is_some_and(|[r, g, b]| {
                diagram_green(r.into(), g.into(), b.into())
                    || day_diagram_green(r.into(), g.into(), b.into())
            })
        };
        let backdrop = |y| {
            probes.iter().all(|&x| {
                self.frame
                    .rgb(x, y)
                    .is_some_and(|[r, g, b]| dashboard_backdrop(r.into(), g.into(), b.into()))
            })
        };
        let green_sides = |y| probes.iter().all(|&x| green(x, y));
        for y in (height / 8..height * 2 / 5).step_by(step) {
            let Some(header) = y.checked_sub(2 * step) else {
                continue;
            };
            if !green_sides(y) || !backdrop(header) || green_sides(y - step) {
                continue;
            }
            let Some(left) = (width * 66 / 100..probes[0])
                .rev()
                .find(|&x| !green(x, y))
                .map(|x| x + 1)
            else {
                continue;
            };
            let Some(right) = (probes[1]..width).find(|&x| !green(x, y)) else {
                continue;
            };
            let span = right - left;
            if right < width * 98 / 100 || !(width * 27 / 100..=width * 31 / 100).contains(&span) {
                continue;
            }
            let bezel_width = (width / 320).max(2);
            if (0..bezel_width)
                .all(|offset| self.bezel(left - 1 - offset, y) && self.bezel(right + offset, y))
            {
                continue;
            }
            let top = (y - step + 1..=y)
                .find(|&row| green_sides(row))
                .unwrap_or(y);
            let expected_bottom = top + span * 16 / 25;
            let inset = span * 7 / 100;
            let bottom_probes = [left + inset, right - 1 - inset];
            if expected_bottom + 5 * step >= height
                || !bottom_probes
                    .iter()
                    .all(|&x| green(x, expected_bottom - 2 * step))
            {
                continue;
            }
            let Some(bottom) = (expected_bottom - step..=expected_bottom + 4 * step).find(|&row| {
                bottom_probes.iter().all(|&x| {
                    !green(x, row)
                        && self.frame.rgb(x, row + step).is_some_and(|[r, g, b]| {
                            card_below_diagram(r.into(), g.into(), b.into())
                        })
                })
            }) else {
                continue;
            };
            let window = Bounds {
                x: left,
                y: top,
                width: span,
                height: bottom - top,
            };
            if has_yellow_route(self.frame, window, step) {
                let crop = Bounds {
                    x: window.x + step,
                    y: window.y + step,
                    width: window.width - 2 * step,
                    height: window.height - 2 * step,
                };
                return Some((crop, window));
            }
        }
        None
    }

    fn bezel(&self, x: usize, y: usize) -> bool {
        self.frame.rgb(x, y).is_some_and(bezel)
    }

    fn runs(&self, y: usize) -> Vec<(usize, usize)> {
        let width = self.frame.width();
        let mut runs = Vec::new();
        let mut start = None;
        for x in width * 3 / 5..width {
            match (self.bezel(x, y), start) {
                (true, None) => start = Some(x),
                (false, Some(from)) => {
                    runs.push((from, x));
                    start = None;
                }
                _ => {}
            }
        }
        runs
    }

    fn window_at(&self, y: usize) -> Option<Bounds> {
        let width = self.frame.width();
        let bezel_width = (width / 320).max(2)..=(width / 64).max(4);
        let content_width = width * 27 / 100..=width * 30 / 100;
        let pane_left = width * 66 / 100..=width * 74 / 100;
        let runs = self.runs(y);
        for (index, &(left, inner_left)) in runs.iter().enumerate() {
            if !pane_left.contains(&left) || !bezel_width.contains(&(inner_left - left)) {
                continue;
            }
            for &(inner_right, right) in &runs[index + 1..] {
                let content = inner_right - inner_left;
                if content > *content_width.end() {
                    break;
                }
                if content_width.contains(&content)
                    && bezel_width.contains(&(right - inner_right))
                    && right >= width * 98 / 100
                {
                    let window = self.window((left + inner_left) / 2, (inner_right + right) / 2, y);
                    if window.is_some() {
                        return window;
                    }
                }
            }
        }
        None
    }

    fn window(&self, left: usize, right: usize, y: usize) -> Option<Bounds> {
        let (width, height, step) = (self.frame.width(), self.frame.height(), self.step);
        let top = self.top(left, y)?;
        if self.top(right, y)?.abs_diff(top) > 2 {
            return None;
        }
        let rows = (top..top + (right - left) / 2)
            .step_by(step)
            .filter(|&row| self.bezel(left, row) && self.bezel(right, row));
        let inner_left = rows
            .clone()
            .map(|row| {
                (left..right)
                    .find(|&x| !self.bezel(x, row))
                    .unwrap_or(right)
            })
            .min()?;
        let inner_right = rows
            .map(|row| {
                (left..right)
                    .rev()
                    .find(|&x| !self.bezel(x, row))
                    .map_or(left, |x| x + 1)
            })
            .max()?;
        let content = inner_right.checked_sub(inner_left)?;
        if !(width * 27 / 100..=width * 30 / 100).contains(&content) {
            return None;
        }
        let image_height = content * 16 / 25;
        let straight = content * 55 / 100;
        if top + image_height >= height {
            return None;
        }
        for column in [left, right] {
            let hits = (top..top + straight)
                .filter(|&row| self.bezel(column, row))
                .count();
            if hits * 100 < straight * 95 || self.bezel(column, top + image_height) {
                return None;
            }
        }
        if !self.has_picture(inner_left, top, content, image_height) {
            return None;
        }
        let inset = (width / 960).max(1);
        Some(Bounds {
            x: inner_left + inset,
            y: top + inset,
            width: content - 2 * inset,
            height: image_height - 2 * inset,
        })
    }

    fn top(&self, x: usize, y: usize) -> Option<usize> {
        if !self.bezel(x, y) {
            return None;
        }
        let mut top = y;
        while top > 0 && self.bezel(x, top - 1) {
            top -= 1;
        }
        let header = top.checked_sub(2 * self.step)?;
        (!self.bezel(x, header)).then_some(top)
    }

    fn has_picture(&self, x: usize, y: usize, width: usize, height: usize) -> bool {
        let lumas = (1..=4).flat_map(|row| {
            (1..=6).filter_map(move |col| {
                self.frame
                    .rgb(x + width * col / 7, y + height * row / 5)
                    .map(|[red, green, blue]| {
                        (u32::from(red) * 3 + u32::from(green) * 6 + u32::from(blue)) / 10
                    })
            })
        });
        let (low, high) = lumas.fold((u32::MAX, 0), |(low, high), luma| {
            (low.min(luma), high.max(luma))
        });
        high.saturating_sub(low) >= 48
    }
}

fn card_below_diagram(red: i32, green: i32, blue: i32) -> bool {
    let (low, high) = (red.min(green).min(blue), red.max(green).max(blue));
    let dark_footer = blue > green && blue - red >= 13;
    let light_footer = low >= 120 && high - low <= 20 && blue >= red && blue >= green;
    dark_footer || light_footer || dashboard_backdrop(red, green, blue)
}

fn bezel([red, green, blue]: [u8; 3]) -> bool {
    let (red, green, blue) = (i32::from(red), i32::from(green), i32::from(blue));
    (0x34..=0x58).contains(&red)
        && (0x36..=0x5c).contains(&green)
        && (0x48..=0x78).contains(&blue)
        && (0x0a..=0x2c).contains(&(blue - red))
        && (green - red).abs() <= 0x12
}
