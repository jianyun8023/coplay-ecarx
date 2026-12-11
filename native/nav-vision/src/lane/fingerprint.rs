use super::strip::Rect;
use crate::frame::Gray;

const SCALE: u32 = 16;
const MEAN_TOLERANCE: u16 = 6 * SCALE as u16;
const REFS_TOLERANCE: u8 = 4;

#[derive(Clone, Debug)]
pub struct Fingerprint {
    rect: Rect,
    frame: (usize, usize),
    refs: (u8, u8),
    block: usize,
    cells: Vec<u16>,
}

impl Fingerprint {
    pub fn around_strip(g: &Gray, strip: Rect, refs: (u8, u8)) -> Option<Self> {
        let pad = strip.h / 8;
        let x = strip.x.saturating_sub(pad);
        let y = strip.y.saturating_sub(pad);
        let rect = Rect {
            x,
            y,
            w: (strip.x + strip.w + pad).min(g.width).saturating_sub(x),
            h: (strip.y + strip.h + pad).min(g.height).saturating_sub(y),
        };
        Self::of(g, rect, refs)
    }

    pub fn of(g: &Gray, rect: Rect, refs: (u8, u8)) -> Option<Self> {
        let block = block_size(g, rect)?;
        let mut cells = Vec::with_capacity((rect.w / block) * (rect.h / block));
        scan(g, rect, block, |cell| {
            cells.push(cell);
            true
        });
        Some(Self {
            rect,
            frame: (g.width, g.height),
            refs,
            block,
            cells,
        })
    }

    pub fn matches(&self, g: &Gray, refs: (u8, u8)) -> bool {
        if (g.width, g.height) != self.frame
            || self.refs.0.abs_diff(refs.0) > REFS_TOLERANCE
            || self.refs.1.abs_diff(refs.1) > REFS_TOLERANCE
        {
            return false;
        }
        let mut expected = self.cells.iter();
        scan(g, self.rect, self.block, |cell| {
            expected
                .next()
                .is_some_and(|&value| value.abs_diff(cell) <= MEAN_TOLERANCE)
        })
    }

    pub fn rect(&self) -> Rect {
        self.rect
    }
}

fn block_size(g: &Gray, rect: Rect) -> Option<usize> {
    let block = (rect.h / 16).clamp(2, 8);
    (rect.w >= block
        && rect.h >= block
        && rect.x + rect.w <= g.width
        && rect.y + rect.h <= g.height)
        .then_some(block)
}

fn scan(g: &Gray, rect: Rect, block: usize, mut visit: impl FnMut(u16) -> bool) -> bool {
    let cols = rect.w / block;
    let rows = rect.h / block;
    let area = (block * block) as u32;
    let mut sums = vec![0u32; cols];
    for row in 0..rows {
        sums.fill(0);
        for y in rect.y + row * block..rect.y + (row + 1) * block {
            let line = &g.row(y)[rect.x..rect.x + cols * block];
            for (sum, chunk) in sums.iter_mut().zip(line.chunks_exact(block)) {
                *sum += chunk.iter().map(|&v| u32::from(v)).sum::<u32>();
            }
        }
        for &sum in &sums {
            if !visit(((sum * SCALE + area / 2) / area) as u16) {
                return false;
            }
        }
    }
    true
}

#[cfg(test)]
mod tests {
    use super::*;

    const RECT: Rect = Rect {
        x: 40,
        y: 30,
        w: 200,
        h: 64,
    };

    fn frame() -> Gray {
        let (width, height) = (320, 160);
        Gray {
            width,
            height,
            data: (0..width * height)
                .map(|i| ((i % width) * 3 + (i / width) * 5) as u8)
                .collect(),
        }
    }

    fn paint(g: &mut Gray, x0: usize, y0: usize, size: usize, delta: i16) {
        for y in y0..y0 + size {
            for x in x0..x0 + size {
                let v = &mut g.data[y * g.width + x];
                *v = (*v as i16 + delta).clamp(0, 255) as u8;
            }
        }
    }

    #[test]
    fn an_identical_or_slightly_noisy_strip_matches() {
        let g = frame();
        let print = Fingerprint::of(&g, RECT, (10, 240)).unwrap();
        assert!(print.matches(&g, (10, 240)));
        let mut noisy = frame();
        for (i, v) in noisy.data.iter_mut().enumerate() {
            *v = v.saturating_add((i % 7) as u8);
        }
        assert!(print.matches(&noisy, (12, 238)));
        assert_eq!(print.rect(), RECT);
    }

    #[test]
    fn a_changed_glyph_inside_the_strip_does_not_match() {
        let g = frame();
        let print = Fingerprint::of(&g, RECT, (10, 240)).unwrap();
        let mut changed = frame();
        paint(&mut changed, 120, 50, 8, 60);
        assert!(!print.matches(&changed, (10, 240)));
        let mut outside = frame();
        paint(&mut outside, 260, 120, 30, 90);
        assert!(print.matches(&outside, (10, 240)));
    }

    #[test]
    fn frame_size_and_exposure_changes_do_not_match() {
        let g = frame();
        let print = Fingerprint::of(&g, RECT, (10, 240)).unwrap();
        assert!(!print.matches(&g, (20, 240)));
        assert!(!print.matches(&g, (10, 230)));
        let wider = Gray {
            width: 330,
            height: 160,
            data: vec![0; 330 * 160],
        };
        assert!(!print.matches(&wider, (10, 240)));
    }

    #[test]
    fn the_strip_region_includes_a_margin_so_a_wider_card_does_not_match() {
        let g = frame();
        let print = Fingerprint::around_strip(&g, RECT, (10, 240)).unwrap();
        assert_eq!(
            print.rect(),
            Rect {
                x: 32,
                y: 22,
                w: 216,
                h: 80
            }
        );
        let mut grown = frame();
        paint(&mut grown, RECT.x + RECT.w, 50, 8, 80);
        assert!(!print.matches(&grown, (10, 240)));
        let corner = Rect {
            x: 0,
            y: 0,
            w: 100,
            h: 64,
        };
        assert_eq!(
            Fingerprint::around_strip(&g, corner, (0, 255))
                .unwrap()
                .rect(),
            Rect {
                x: 0,
                y: 0,
                w: 108,
                h: 72
            }
        );
    }

    #[test]
    fn rects_outside_the_frame_have_no_fingerprint() {
        let g = frame();
        let outside = Rect {
            x: 300,
            y: 10,
            w: 40,
            h: 40,
        };
        assert!(Fingerprint::of(&g, outside, (0, 255)).is_none());
    }
}
