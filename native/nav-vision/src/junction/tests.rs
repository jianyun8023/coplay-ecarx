use super::*;
use crate::frame::Rgba;

const WIDTH: usize = 640;
const HEIGHT: usize = 360;
const STRIDE: usize = WIDTH * 4 + 64;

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

    fn frame(&self) -> Rgba<'_> {
        Rgba::new(&self.data, WIDTH, HEIGHT, self.stride).unwrap()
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
fn finds_full_screen_diagram_in_the_left_half() {
    for (left, top) in [(40, 48), (10, 84), (140, 48)] {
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
fn finds_full_screen_street_photo_above_its_footer() {
    for left in [48, 150] {
        assert_eq!(
            street_photo(left, true, true).find(),
            Some(photo_bounds(left))
        );
    }
}

#[test]
fn full_screen_cards_in_the_right_half_are_not_junctions() {
    assert_eq!(diagram(398, 48, true).find(), None);
    assert_eq!(street_photo(408, true, true).find(), None);
}

#[test]
fn ignores_frames_without_every_cue() {
    assert_eq!(Canvas::new().find(), None);
    assert_eq!(diagram(40, 48, false).find(), None);
    assert_eq!(street_photo(48, false, true).find(), None);
    assert_eq!(street_photo(48, true, false).find(), None);
}

#[test]
fn honors_row_stride_and_a_last_row_without_padding() {
    let padded = street_photo(48, true, true);
    let mut tight = Canvas::with_stride(WIDTH * 4);
    for (source, row) in padded
        .data
        .chunks(STRIDE)
        .zip(tight.data.chunks_mut(WIDTH * 4))
    {
        row.copy_from_slice(&source[..WIDTH * 4]);
    }
    assert_eq!(tight.find(), Some(photo_bounds(48)));

    let used = (HEIGHT - 1) * STRIDE + WIDTH * 4;
    let trimmed = Rgba::new(&padded.data[..used], WIDTH, HEIGHT, STRIDE).unwrap();
    assert_eq!(find(&trimmed), Some(photo_bounds(48)));
}

#[test]
fn rejects_invalid_frame_layouts() {
    let data = vec![0; STRIDE * HEIGHT];
    let used = (HEIGHT - 1) * STRIDE + WIDTH * 4;
    assert!(Rgba::new(&data[..used - 1], WIDTH, HEIGHT, STRIDE).is_none());
    assert!(Rgba::new(&data, WIDTH, HEIGHT, WIDTH * 4 - 1).is_none());
    assert!(Rgba::new(&data, 0, HEIGHT, STRIDE).is_none());
    assert!(Rgba::new(&data, WIDTH, 0, STRIDE).is_none());
    assert!(Rgba::new(&data, usize::MAX, 1, STRIDE).is_none());
    assert!(Rgba::new(&data, WIDTH, 2, usize::MAX).is_none());
    let small = vec![0; 200 * 4 * 100];
    assert_eq!(find(&Rgba::new(&small, 200, 100, 800).unwrap()), None);
}

#[test]
fn limits_output_width_and_keeps_aspect() {
    let size = |width, height| {
        scaled_size(
            Bounds {
                x: 0,
                y: 0,
                width,
                height,
            },
            330,
        )
    };
    assert_eq!(
        size(152, 103),
        Some(Size {
            width: 152,
            height: 103
        })
    );
    assert_eq!(
        size(536, 340),
        Some(Size {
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
    let size = downsample(&canvas.frame(), photo_bounds(48).bounds, 330, &mut out).unwrap();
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
    assert_eq!(downsample(&canvas.frame(), outside, 330, &mut out), None);
}

const PANE_LEFT: usize = 444;
const BEZEL: usize = 5;
const CONTENT_LEFT: usize = PANE_LEFT + BEZEL;
const CONTENT_WIDTH: usize = 183;
const PANE_TOP: usize = 72;
const BEZEL_ROWS: usize = 111;
const BEZEL_COLOR: u32 = 0x434862;

fn dashboard(bezel_rows: usize, content_width: usize, content: fn(&mut Canvas, usize)) -> Canvas {
    let mut canvas = Canvas::new();
    canvas.fill(0, 0, WIDTH, HEIGHT, 0x1d2648);
    let right = CONTENT_LEFT + content_width;
    canvas.fill(
        PANE_LEFT,
        40,
        right + BEZEL - PANE_LEFT,
        PANE_TOP - 40,
        0x2d314e,
    );
    canvas.fill(PANE_LEFT, PANE_TOP, BEZEL, bezel_rows, BEZEL_COLOR);
    canvas.fill(right, PANE_TOP, BEZEL, bezel_rows, BEZEL_COLOR);
    content(&mut canvas, content_width);
    canvas
}

fn diagram_content(canvas: &mut Canvas, width: usize) {
    let height = width * 16 / 25;
    canvas.fill(CONTENT_LEFT, PANE_TOP, width, height, 0x4b977c);
    canvas.fill(CONTENT_LEFT, PANE_TOP + height / 2, width, 30, 0x262933);
    canvas.fill(
        CONTENT_LEFT + width / 2,
        PANE_TOP + 20,
        12,
        height - 20,
        0xfac406,
    );
}

fn photo_content(canvas: &mut Canvas, width: usize) {
    let height = width * 16 / 25;
    canvas.fill(CONTENT_LEFT, PANE_TOP, width, height / 2, 0x99b9c3);
    canvas.fill(
        CONTENT_LEFT,
        PANE_TOP + height / 2,
        width,
        height - height / 2,
        0x39404b,
    );
    canvas.fill(CONTENT_LEFT + 60, PANE_TOP + 70, 50, height - 70, 0x3977d5);
}

fn flat_content(canvas: &mut Canvas, width: usize) {
    canvas.fill(CONTENT_LEFT, PANE_TOP, width, width * 16 / 25, 0x101018);
}

fn window_bounds() -> Bounds {
    Bounds {
        x: CONTENT_LEFT + 1,
        y: PANE_TOP + 1,
        width: CONTENT_WIDTH - 2,
        height: CONTENT_WIDTH * 16 / 25 - 2,
    }
}

#[test]
fn dashboard_window_is_found_by_its_frame_whatever_it_shows() {
    for content in [diagram_content as fn(&mut Canvas, usize), photo_content] {
        let canvas = dashboard(BEZEL_ROWS, CONTENT_WIDTH, content);
        assert_eq!(dashboard_window(&canvas.frame()), Some(window_bounds()));
        assert_eq!(
            canvas.find(),
            Some(Junction {
                kind: JunctionKind::Dashboard,
                bounds: window_bounds(),
            })
        );
    }
}

#[test]
fn dashboard_bounds_ignore_bezel_coloured_picture_edges() {
    let mut canvas = dashboard(BEZEL_ROWS, CONTENT_WIDTH, photo_content);
    canvas.fill(CONTENT_LEFT, PANE_TOP, 3, 30, BEZEL_COLOR);
    canvas.fill(
        CONTENT_LEFT + CONTENT_WIDTH - 3,
        PANE_TOP + 40,
        3,
        30,
        BEZEL_COLOR,
    );
    assert_eq!(dashboard_window(&canvas.frame()), Some(window_bounds()));
}

#[test]
fn dashboard_window_needs_the_fixed_frame_and_a_picture() {
    let lane_card = dashboard(20, CONTENT_WIDTH, diagram_content);
    let narrow = dashboard(BEZEL_ROWS, 150, diagram_content);
    let empty = dashboard(BEZEL_ROWS, CONTENT_WIDTH, flat_content);
    let mut no_header = dashboard(BEZEL_ROWS, CONTENT_WIDTH, diagram_content);
    no_header.fill(PANE_LEFT, 40, BEZEL, PANE_TOP - 40, BEZEL_COLOR);
    no_header.fill(
        CONTENT_LEFT + CONTENT_WIDTH,
        40,
        BEZEL,
        PANE_TOP - 40,
        BEZEL_COLOR,
    );
    let mut tall = dashboard(BEZEL_ROWS, CONTENT_WIDTH, diagram_content);
    tall.fill(PANE_LEFT, PANE_TOP, BEZEL, 160, BEZEL_COLOR);
    tall.fill(
        CONTENT_LEFT + CONTENT_WIDTH,
        PANE_TOP,
        BEZEL,
        160,
        BEZEL_COLOR,
    );
    for canvas in [lane_card, narrow, empty, no_header, tall] {
        assert_eq!(dashboard_window(&canvas.frame()), None);
        assert_eq!(canvas.find(), None);
    }
}

#[test]
fn wide_dashboard_diagram_accepts_road_widening_into_the_bottom_probes() {
    let mut canvas = Canvas::new();
    let (left, top, width, height) = (444, 55, 190, 121);
    canvas.fill(0, 0, WIDTH, HEIGHT, 0x2d314e);
    canvas.fill(left, top, width, height, 0x4b977c);
    canvas.fill(465, top + 60, 22, height - 60, 0xcdd6e3);
    canvas.fill(595, top + 60, 22, height - 60, 0xcdd6e3);
    canvas.fill(529, top + 35, 8, height - 35, 0xfac406);

    let (junction, window) = find_with_dashboard_window(&canvas.frame());
    assert_eq!(
        window,
        Some(Bounds {
            x: left,
            y: top,
            width,
            height
        })
    );
    assert_eq!(
        junction,
        Some(Junction {
            kind: JunctionKind::Dashboard,
            bounds: Bounds {
                x: left + 2,
                y: top + 2,
                width: width - 4,
                height: height - 4,
            },
        })
    );

    canvas.fill(529, top + 35, 8, height - 35, 0x262933);
    assert_eq!(find_with_dashboard_window(&canvas.frame()), (None, None));
}

#[cfg(feature = "image-io")]
fn replay_frame(name: &str) -> crate::frame::RgbaImage {
    crate::frame::load_rgba(&format!(
        "{}/tests/fixtures/{name}.png",
        env!("CARGO_MANIFEST_DIR")
    ))
    .unwrap()
}

#[cfg(feature = "image-io")]
#[test]
fn dashboard_street_photo_from_707_replay_excludes_the_footer() {
    let photo = replay_frame("707-dashboard-photo");
    let frame = photo.frame();
    assert_eq!(
        find(&frame),
        Some(Junction {
            kind: JunctionKind::StreetPhoto,
            bounds: Bounds {
                x: 704,
                y: 76,
                width: 214,
                height: 146,
            },
        })
    );
    let window = dashboard_window(&frame).unwrap();
    assert!(window.x < 704 && window.x + window.width > 918);
    assert!(window.y + window.height >= 250);

    for name in ["707-dashboard-before", "707-dashboard-after"] {
        let view = replay_frame(name);
        assert_eq!(find(&view.frame()), None, "{name}");
        assert_eq!(dashboard_window(&view.frame()), None, "{name}");
    }
}

#[cfg(feature = "image-io")]
#[test]
fn full_screen_street_photo_survives_the_narrower_bottom_footer_row() {
    let photo = replay_frame("707-full-photo-no-top-bar");
    let junction = find(&photo.frame()).unwrap();
    assert_eq!(junction.kind, JunctionKind::StreetPhoto);
    assert_eq!(junction.bounds.x, 168);
    assert_eq!(junction.bounds.width, 452);
    assert!((458..=462).contains(&(junction.bounds.y + junction.bounds.height)));
}

#[cfg(feature = "image-io")]
#[test]
fn wide_dashboard_diagram_with_no_bezel_uses_the_whole_card_for_occlusion() {
    let dashboard = replay_frame("connector-dashboard-1080p");
    let (junction, window) = find_with_dashboard_window(&dashboard.frame());
    assert_eq!(
        junction,
        Some(Junction {
            kind: JunctionKind::Dashboard,
            bounds: Bounds {
                x: 1338,
                y: 168,
                width: 568,
                height: 362
            },
        })
    );
    assert_eq!(
        window,
        Some(Bounds {
            x: 1334,
            y: 164,
            width: 576,
            height: 370
        })
    );
}
