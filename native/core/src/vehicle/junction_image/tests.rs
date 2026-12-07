use super::*;

const WIDTH: usize = 640;
const HEIGHT: usize = 360;
const STRIDE: usize = WIDTH * 4 + 64;
const MS: i64 = 1_000_000;

struct Canvas {
    data: Vec<u8>,
    stride: usize,
}

impl Canvas {
    fn new() -> Self {
        Self::with_stride(STRIDE)
    }

    fn with_stride(stride: usize) -> Self {
        Self {
            data: vec![0; stride * HEIGHT],
            stride,
        }
    }

    fn fill(&mut self, x: usize, y: usize, width: usize, height: usize, color: u32) {
        let [_, red, green, blue] = color.to_be_bytes();
        for row in y..y + height {
            for col in x..x + width {
                let index = row * self.stride + col * 4;
                self.data[index..index + 4].copy_from_slice(&[red, green, blue, u8::MAX]);
            }
        }
    }

    fn frame(&self) -> RgbaFrame<'_> {
        RgbaFrame::new(&self.data, WIDTH, HEIGHT, self.stride).unwrap()
    }

    fn find(&self) -> Option<Junction> {
        find(&self.frame())
    }
}

fn diagram(left: usize, top: usize, yellow_route: bool) -> Canvas {
    let mut canvas = Canvas::new();
    canvas.fill(left, top, 176, 112, 0x4b977c);
    if yellow_route {
        canvas.fill(left + 83, top + 32, 11, 80, 0xfac406);
    }
    canvas
}

fn street_photo(left: usize, route: bool, footer: bool) -> Canvas {
    let mut canvas = Canvas::new();
    canvas.fill(0, 0, WIDTH, HEIGHT, 0x283642);
    canvas.fill(left - 14, 18, 180, if footer { 158 } else { 137 }, 0x000000);
    canvas.fill(left, 52, 152, 55, 0x99b9c3);
    canvas.fill(left, 107, 152, 48, 0x39404b);
    if route {
        canvas.fill(left + 52, 121, 48, 34, 0x3977d5);
    }
    if footer {
        canvas.fill(left, 155, 152, 14, 0x030c20);
        canvas.fill(left, 169, 152, 7, 0x104b96);
    }
    canvas
}

fn photo_bounds(left: usize) -> Junction {
    Junction {
        kind: JunctionKind::StreetPhoto,
        bounds: Bounds {
            x: left,
            y: 52,
            width: 152,
            height: 103,
        },
    }
}

#[test]
fn finds_diagram_in_left_and_right_panes() {
    for (left, top) in [(40, 48), (10, 84), (398, 48)] {
        let junction = diagram(left, top, true).find().unwrap();
        assert_eq!(junction.kind, JunctionKind::Diagram);
        let bounds = junction.bounds;
        assert!((left..=left + 3).contains(&bounds.x), "{bounds:?}");
        assert!((top..=top + 3).contains(&bounds.y), "{bounds:?}");
        assert!((168..=176).contains(&bounds.width), "{bounds:?}");
        assert!((104..=112).contains(&bounds.height), "{bounds:?}");
    }
}

#[test]
fn finds_diagram_whose_green_top_edge_is_split_by_a_road() {
    let mut canvas = Canvas::new();
    canvas.fill(0, 0, WIDTH, HEIGHT, 0x283642);
    canvas.fill(40, 20, 176, 170, 0x000000);
    canvas.fill(40, 48, 176, 112, 0x4b977c);
    canvas.fill(100, 48, 48, 112, 0x262933);
    assert_eq!(canvas.find(), None);
    canvas.fill(120, 79, 12, 81, 0xfac406);
    assert_eq!(
        canvas.find(),
        Some(Junction {
            kind: JunctionKind::Diagram,
            bounds: Bounds {
                x: 42,
                y: 48,
                width: 172,
                height: 108,
            },
        })
    );
}

#[test]
fn finds_street_photo_above_its_footer_in_either_pane() {
    for left in [48, 408] {
        assert_eq!(
            street_photo(left, true, true).find(),
            Some(photo_bounds(left))
        );
    }
}

#[test]
fn ignores_frames_without_every_cue() {
    assert_eq!(Canvas::new().find(), None);
    assert_eq!(diagram(40, 48, false).find(), None);
    assert_eq!(street_photo(408, false, true).find(), None);
    assert_eq!(street_photo(408, true, false).find(), None);
}

#[test]
fn honors_row_stride_and_a_last_row_without_padding() {
    let padded = street_photo(408, true, true);
    let mut tight = Canvas::with_stride(WIDTH * 4);
    for (source, row) in padded
        .data
        .chunks(STRIDE)
        .zip(tight.data.chunks_mut(WIDTH * 4))
    {
        row.copy_from_slice(&source[..WIDTH * 4]);
    }
    assert_eq!(tight.find(), Some(photo_bounds(408)));

    let used = (HEIGHT - 1) * STRIDE + WIDTH * 4;
    let trimmed = RgbaFrame::new(&padded.data[..used], WIDTH, HEIGHT, STRIDE).unwrap();
    assert_eq!(find(&trimmed), Some(photo_bounds(408)));
}

#[test]
fn rejects_invalid_frame_layouts() {
    let data = vec![0; STRIDE * HEIGHT];
    let used = (HEIGHT - 1) * STRIDE + WIDTH * 4;
    assert!(RgbaFrame::new(&data[..used - 1], WIDTH, HEIGHT, STRIDE).is_none());
    assert!(RgbaFrame::new(&data, WIDTH, HEIGHT, WIDTH * 4 - 1).is_none());
    assert!(RgbaFrame::new(&data, 0, HEIGHT, STRIDE).is_none());
    assert!(RgbaFrame::new(&data, WIDTH, 0, STRIDE).is_none());
    assert!(RgbaFrame::new(&data, usize::MAX, 1, STRIDE).is_none());
    assert!(RgbaFrame::new(&data, WIDTH, 2, usize::MAX).is_none());
    let small = vec![0; 200 * 4 * 100];
    assert_eq!(find(&RgbaFrame::new(&small, 200, 100, 800).unwrap()), None);
}

#[test]
fn limits_output_width_and_keeps_aspect() {
    let size = |width, height| {
        output_size(Bounds {
            x: 0,
            y: 0,
            width,
            height,
        })
    };
    assert_eq!(
        size(152, 103),
        Some(OutputSize {
            width: 152,
            height: 103
        })
    );
    assert_eq!(
        size(536, 340),
        Some(OutputSize {
            width: 330,
            height: 209
        })
    );
    assert_eq!(size(0, 10), None);
}

#[test]
fn downsample_copies_the_roi_with_opaque_alpha() {
    let canvas = street_photo(48, true, true);
    let mut out = Vec::new();
    let size = downsample(&canvas.frame(), photo_bounds(48).bounds, &mut out).unwrap();
    assert_eq!(out.len(), size.width * size.height * 4);
    assert_eq!(&out[..4], &[0x99, 0xb9, 0xc3, 0xff]);
    let route = (121 - 52) * size.width * 4 + 52 * 4;
    assert_eq!(&out[route..route + 4], &[0x39, 0x77, 0xd5, 0xff]);
    let outside = Bounds {
        x: WIDTH - 10,
        y: 0,
        width: 20,
        height: 10,
    };
    assert_eq!(downsample(&canvas.frame(), outside, &mut out), None);
}

struct Output {
    pixels: Vec<u8>,
    size: OutputSize,
    stride: usize,
}

impl Output {
    fn new(size: OutputSize) -> Self {
        let stride = size.width * 4 + 12;
        Self {
            pixels: vec![0xee; stride * size.height],
            size,
            stride,
        }
    }

    fn target(&mut self) -> RenderTarget<'_> {
        RenderTarget {
            pixels: &mut self.pixels,
            width: self.size.width,
            height: self.size.height,
            stride: self.stride,
        }
    }
}

fn rendered(state: &mut JunctionImageState, decision: Decision) -> Output {
    let Decision::Render { size, .. } = decision else {
        panic!("expected render, got {decision:?}");
    };
    let mut output = Output::new(size);
    assert!(state.render(Some(output.target())));
    output
}

#[test]
fn confirms_on_the_second_frame_and_reuses_identical_content() {
    let canvas = street_photo(408, true, true);
    let mut state = JunctionImageState::new();
    assert_eq!(state.sample(Some(&canvas.frame()), 1, 0), Decision::Hide);

    let decision = state.sample(Some(&canvas.frame()), 2, 200 * MS);
    assert_eq!(
        decision,
        Decision::Render {
            junction: photo_bounds(408),
            size: OutputSize {
                width: 152,
                height: 103
            },
            visible_until_ns: 1000 * MS,
        }
    );
    let output = rendered(&mut state, decision);
    assert_eq!(&output.pixels[..4], &[0x99, 0xb9, 0xc3, 0xff]);
    let padding = output.size.width * 4;
    assert_eq!(&output.pixels[padding..output.stride], &[0xee; 12]);

    assert_eq!(
        state.sample(Some(&canvas.frame()), 3, 400 * MS),
        Decision::Reuse {
            junction: photo_bounds(408),
            visible_until_ns: 1200 * MS,
        }
    );
    assert_eq!(
        state.sample(Some(&canvas.frame()), 3, 500 * MS),
        Decision::Ignore
    );
}

#[test]
fn renders_again_when_content_changes_inside_the_same_bounds() {
    let mut canvas = street_photo(48, true, true);
    let mut state = JunctionImageState::new();
    state.sample(Some(&canvas.frame()), 1, 0);
    let first = state.sample(Some(&canvas.frame()), 2, 200 * MS);
    rendered(&mut state, first);

    canvas.fill(48, 52, 152, 20, 0x98b8c2);
    let changed = state.sample(Some(&canvas.frame()), 3, 400 * MS);
    let output = rendered(&mut state, changed);
    assert_eq!(&output.pixels[..4], &[0x98, 0xb8, 0xc2, 0xff]);
    assert!(matches!(
        state.sample(Some(&canvas.frame()), 4, 600 * MS),
        Decision::Reuse { .. }
    ));
}

#[test]
fn hides_when_the_image_disappears_or_moves() {
    let canvas = street_photo(48, true, true);
    let mut state = JunctionImageState::new();
    state.sample(Some(&canvas.frame()), 1, 0);
    let first = state.sample(Some(&canvas.frame()), 2, 200 * MS);
    rendered(&mut state, first);

    assert_eq!(
        state.sample(Some(&Canvas::new().frame()), 3, 400 * MS),
        Decision::Hide
    );
    assert_eq!(
        state.sample(Some(&canvas.frame()), 4, 600 * MS),
        Decision::Hide
    );
    assert!(matches!(
        state.sample(Some(&canvas.frame()), 5, 800 * MS),
        Decision::Render { .. }
    ));

    let moved = street_photo(408, true, true);
    assert_eq!(
        state.sample(Some(&moved.frame()), 6, 1000 * MS),
        Decision::Hide
    );
    assert_eq!(state.sample(None, 7, 1200 * MS), Decision::Hide);
}

#[test]
fn needs_both_frames_inside_the_visibility_window() {
    let canvas = street_photo(48, true, true);
    let mut state = JunctionImageState::new();
    state.sample(Some(&canvas.frame()), 1, 0);
    assert_eq!(
        state.sample(Some(&canvas.frame()), 2, VISIBLE_NANOS),
        Decision::Hide
    );
    assert!(matches!(
        state.sample(Some(&canvas.frame()), 3, VISIBLE_NANOS + 200 * MS),
        Decision::Render { .. }
    ));
}

#[test]
fn failed_or_skipped_render_is_not_reused() {
    let canvas = street_photo(48, true, true);
    let mut state = JunctionImageState::new();
    state.sample(Some(&canvas.frame()), 1, 0);
    let Decision::Render { size, .. } = state.sample(Some(&canvas.frame()), 2, 200 * MS) else {
        panic!("expected render");
    };
    let mut wrong = Output::new(OutputSize {
        width: size.width - 1,
        height: size.height,
    });
    assert!(!state.render(Some(wrong.target())));
    assert!(matches!(
        state.sample(Some(&canvas.frame()), 3, 400 * MS),
        Decision::Render { .. }
    ));
    assert!(!state.render(None));
    let decision = state.sample(Some(&canvas.frame()), 4, 600 * MS);
    rendered(&mut state, decision);
    assert!(!state.render(Some(Output::new(size).target())));
    assert!(matches!(
        state.sample(Some(&canvas.frame()), 5, 800 * MS),
        Decision::Render { .. }
    ));
}
