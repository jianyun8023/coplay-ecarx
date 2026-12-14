use super::*;

const WIDTH: usize = 640;
const HEIGHT: usize = 360;
const STRIDE: usize = WIDTH * 4 + 64;
const MS: i64 = 1_000_000;

struct Canvas(Vec<u8>);

impl Canvas {
    fn new() -> Self {
        Self(vec![0; STRIDE * HEIGHT])
    }

    fn fill(&mut self, x: usize, y: usize, width: usize, height: usize, color: u32) {
        let [_, red, green, blue] = color.to_be_bytes();
        for row in y..y + height {
            for col in x..x + width {
                let index = row * STRIDE + col * 4;
                self.0[index..index + 4].copy_from_slice(&[red, green, blue, u8::MAX]);
            }
        }
    }

    fn sample(&self, state: &mut JunctionImageState, index: i64, now_ns: i64) -> Decision {
        let frame = Rgba::new(&self.0, WIDTH, HEIGHT, STRIDE).unwrap();
        state.sample(Some(&frame), index, now_ns)
    }

    fn publish(&self) -> JunctionImageState {
        let mut state = JunctionImageState::new();
        assert_eq!(self.sample(&mut state, 1, 0), Decision::Hide);
        let decision = self.sample(&mut state, 2, 200 * MS);
        rendered(&mut state, decision);
        state
    }
}

fn street_photo(left: usize) -> Canvas {
    let mut canvas = Canvas::new();
    canvas.fill(0, 0, WIDTH, HEIGHT, 0x283642);
    canvas.fill(left - 14, 18, 180, 158, 0x000000);
    canvas.fill(left, 52, 152, 55, 0x99b9c3);
    canvas.fill(left, 107, 152, 48, 0x39404b);
    canvas.fill(left + 52, 121, 48, 34, 0x3977d5);
    canvas.fill(left, 155, 152, 14, 0x030c20);
    canvas.fill(left, 169, 152, 7, 0x104b96);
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

struct Output {
    pixels: Vec<u8>,
    size: Size,
    stride: usize,
}

impl Output {
    fn new(size: Size) -> Self {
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
    let canvas = street_photo(150);
    let mut state = JunctionImageState::new();
    assert_eq!(canvas.sample(&mut state, 1, 0), Decision::Hide);

    let decision = canvas.sample(&mut state, 2, 200 * MS);
    assert_eq!(
        decision,
        Decision::Render {
            junction: photo_bounds(150),
            size: Size {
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
        canvas.sample(&mut state, 3, 400 * MS),
        Decision::Reuse {
            junction: photo_bounds(150),
            visible_until_ns: 1200 * MS,
        }
    );
    assert_eq!(canvas.sample(&mut state, 3, 500 * MS), Decision::Ignore);
}

#[test]
fn confirms_when_the_crop_moves_by_one_scan_step() {
    let first = street_photo(150);
    let shifted = street_photo(152);
    let mut state = JunctionImageState::new();
    assert_eq!(first.sample(&mut state, 1, 0), Decision::Hide);
    assert!(matches!(
        shifted.sample(&mut state, 2, 200 * MS),
        Decision::Render { junction, .. } if junction == photo_bounds(152)
    ));
}

#[test]
fn moving_a_verified_street_photo_keeps_the_current_image_until_confirmation() {
    let first = street_photo(150);
    let moved = street_photo(158);
    let settled = street_photo(162);
    let mut state = first.publish();

    assert_eq!(moved.sample(&mut state, 3, 400 * MS), Decision::Ignore);
    assert_eq!(settled.sample(&mut state, 4, 600 * MS), Decision::Ignore);
    assert_eq!(
        settled.sample(&mut state, 5, 800 * MS),
        Decision::Reuse {
            junction: photo_bounds(162),
            visible_until_ns: 1600 * MS,
        }
    );
    assert_eq!(state.sample(None, 6, 1000 * MS), Decision::Hide);
}

#[test]
fn renders_again_when_content_changes_inside_the_same_bounds() {
    let mut canvas = street_photo(48);
    let mut state = canvas.publish();

    canvas.fill(48, 52, 152, 20, 0x98b8c2);
    let changed = canvas.sample(&mut state, 3, 400 * MS);
    let output = rendered(&mut state, changed);
    assert_eq!(&output.pixels[..4], &[0x98, 0xb8, 0xc2, 0xff]);
    assert!(matches!(
        canvas.sample(&mut state, 4, 600 * MS),
        Decision::Reuse { .. }
    ));
}

#[test]
fn hides_when_the_image_disappears_or_moves() {
    let canvas = street_photo(48);
    let mut state = canvas.publish();

    assert_eq!(
        Canvas::new().sample(&mut state, 3, 400 * MS),
        Decision::Hide
    );
    assert_eq!(canvas.sample(&mut state, 4, 600 * MS), Decision::Hide);
    assert!(matches!(
        canvas.sample(&mut state, 5, 800 * MS),
        Decision::Render { .. }
    ));

    let moved = street_photo(150);
    assert_eq!(moved.sample(&mut state, 6, 1000 * MS), Decision::Hide);
    assert_eq!(state.sample(None, 7, 1200 * MS), Decision::Hide);
}

#[test]
fn confirms_after_a_slow_capture_and_keeps_the_display_deadline() {
    let canvas = street_photo(48);
    let mut state = JunctionImageState::new();
    let second_sample = 971 * MS;
    assert_eq!(canvas.sample(&mut state, 1, 0), Decision::Hide);
    let decision = canvas.sample(&mut state, 2, second_sample);
    assert!(matches!(
        decision,
        Decision::Render { visible_until_ns, .. }
            if visible_until_ns == second_sample + 800 * MS
    ));
    rendered(&mut state, decision);
    assert_eq!(
        state.sample(None, 3, second_sample + 200 * MS),
        Decision::Hide
    );
}

#[test]
fn needs_both_frames_inside_the_confirmation_window() {
    let canvas = street_photo(48);
    let mut state = JunctionImageState::new();
    canvas.sample(&mut state, 1, 0);
    assert_eq!(
        canvas.sample(&mut state, 2, CONFIRMATION_NANOS),
        Decision::Hide
    );
    assert!(matches!(
        canvas.sample(&mut state, 3, CONFIRMATION_NANOS + 200 * MS),
        Decision::Render { .. }
    ));
}

#[test]
fn failed_or_skipped_render_is_not_reused() {
    let canvas = street_photo(48);
    let mut state = JunctionImageState::new();
    canvas.sample(&mut state, 1, 0);
    let Decision::Render { size, .. } = canvas.sample(&mut state, 2, 200 * MS) else {
        panic!("expected render");
    };
    let mut wrong = Output::new(Size {
        width: size.width - 1,
        height: size.height,
    });
    assert!(!state.render(Some(wrong.target())));
    assert!(matches!(
        canvas.sample(&mut state, 3, 400 * MS),
        Decision::Render { .. }
    ));
    assert!(!state.render(None));
    let decision = canvas.sample(&mut state, 4, 600 * MS);
    rendered(&mut state, decision);
    assert!(!state.render(Some(Output::new(size).target())));
    assert!(matches!(
        canvas.sample(&mut state, 5, 800 * MS),
        Decision::Render { .. }
    ));
}
