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

    fn round_bottom(&mut self, bounds: Bounds, background: u32) {
        let radius = bounds.width / 12;
        for dy in 0..radius {
            let inset = (0..radius)
                .take_while(|dx| (radius - dx).pow(2) + dy * dy > radius * radius)
                .count();
            let row = bounds.y + bounds.height - radius + dy;
            self.fill(bounds.x, row, inset, 1, background);
            self.fill(bounds.x + bounds.width - inset, row, inset, 1, background);
        }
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

fn rect(x: usize, y: usize, width: usize, height: usize) -> Bounds {
    Bounds {
        x,
        y,
        width,
        height,
    }
}

fn photo_bounds(left: usize) -> Junction {
    Junction {
        kind: JunctionKind::StreetPhoto,
        bounds: rect(left, 52, 152, 103),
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
            bounds: rect(42, 48, 172, 108),
        })
    );
}

#[test]
fn finds_split_night_diagram_with_blue_black_header_and_darker_footer() {
    let mut canvas = Canvas::new();
    canvas.fill(0, 0, WIDTH, HEIGHT, 0x202833);
    canvas.fill(40, 20, 176, 28, 0x010510);
    canvas.fill(40, 48, 176, 112, 0x56a27e);
    canvas.fill(100, 48, 48, 112, 0x26252b);
    canvas.fill(40, 160, 176, 30, 0x01040b);
    assert_eq!(canvas.find(), None);
    canvas.fill(120, 79, 12, 81, 0xffd400);
    assert_eq!(
        canvas.find(),
        Some(Junction {
            kind: JunctionKind::Diagram,
            bounds: rect(42, 48, 172, 108),
        })
    );
    canvas.fill(40, 20, 176, 28, 0x040b24);
    assert_eq!(canvas.find(), None);
}

#[test]
fn night_diagram_survives_lane_footer_removal_only_with_matching_green_edges() {
    let mut canvas = Canvas::new();
    canvas.fill(0, 0, WIDTH, HEIGHT, 0x1f2732);
    canvas.fill(40, 20, 176, 28, 0x010510);
    canvas.fill(40, 48, 176, 112, 0x56a27e);
    canvas.fill(100, 48, 48, 112, 0x26252b);
    assert_eq!(canvas.find(), None);
    canvas.fill(120, 79, 12, 81, 0xffd400);
    let without_footer = canvas.find().unwrap();
    assert_eq!(without_footer.kind, JunctionKind::Diagram);
    assert_eq!(without_footer.bounds, rect(42, 48, 172, 108));
    canvas.fill(40, 160, 176, 30, 0x01040b);
    assert_eq!(canvas.find(), Some(without_footer));
    canvas.fill(40, 160, 176, 30, 0x1f2732);
    canvas.fill(148, 160, 68, 30, 0x56a27e);
    assert_eq!(canvas.find(), None);
    canvas.fill(148, 48, 68, 142, 0x26252b);
    assert_eq!(canvas.find(), None);
}

#[test]
fn night_fork_without_lane_strip_uses_the_route_end_when_green_is_obscured() {
    for sky in [false, true] {
        let mut canvas = Canvas::new();
        canvas.fill(0, 0, WIDTH, HEIGHT, 0x1f2732);
        canvas.fill(40, 20, 176, 28, 0x010510);
        canvas.fill(40, 48, 176, 112, 0x56a27e);
        canvas.fill(100, 48, 48, 112, 0x26252b);
        canvas.fill(178, 48, 38, 22, 0x26252b);
        canvas.fill(178, 116, 24, 44, 0x26252b);
        if sky {
            canvas.fill(40, 48, 176, 26, 0x0a2454);
        }
        canvas.round_bottom(rect(40, 48, 176, 112), 0x1f2732);
        canvas.fill(120, 79, 12, 60, 0xffd400);
        assert_eq!(canvas.find(), None);
        canvas.fill(120, 139, 12, 21, 0xffd400);
        assert_eq!(
            canvas.find(),
            Some(Junction {
                kind: JunctionKind::Diagram,
                bounds: rect(42, 48, 172, 108),
            })
        );
        canvas.fill(120, 160, 12, 20, 0xffd400);
        assert_eq!(canvas.find(), None);
        canvas.fill(40, 160, 176, 12, 0x1f2732);
        canvas.fill(40, 172, 176, 20, 0x01040b);
        assert_eq!(canvas.find(), None);
    }
}

#[test]
fn daytime_left_diagram_needs_green_on_both_sides_of_the_route() {
    for backdrop in [0x040b24, 0x121a2d, 0x131c2d, 0x1c2437, 0x2a344b] {
        let mut canvas = Canvas::new();
        canvas.fill(0, 0, WIDTH, HEIGHT, 0xf4f8ff);
        canvas.fill(40, 20, 176, 170, backdrop);
        canvas.fill(40, 48, 176, 112, 0x262933);
        canvas.fill(120, 79, 12, 81, 0xfac406);
        assert_eq!(canvas.find(), None);
        canvas.fill(40, 48, 60, 112, 0x78d380);
        assert_eq!(canvas.find(), None);
        canvas.fill(148, 48, 68, 112, 0x78d380);
        assert_eq!(
            canvas.find(),
            Some(Junction {
                kind: JunctionKind::Diagram,
                bounds: rect(42, 48, 172, 108),
            }),
            "backdrop {backdrop:#08x}"
        );
        canvas.fill(120, 79, 12, 81, 0x262933);
        assert_eq!(canvas.find(), None);
    }
}

#[test]
fn daytime_perspective_diagram_requires_sky_grass_on_both_sides_route_and_footer() {
    for (backdrop, sky, grass) in [
        (0x121a2d, 0x69a4f0, 0x82b474),
        (0x1c2437, 0x9fc6ed, 0x7ac67d),
    ] {
        let mut canvas = Canvas::new();
        canvas.fill(0, 0, WIDTH, HEIGHT, 0xf4f8ff);
        canvas.fill(40, 20, 176, 28, backdrop);
        canvas.fill(40, 48, 176, 112, 0x262626);
        canvas.fill(40, 48, 176, 28, sky);
        canvas.fill(40, 48, 48, 28, 0xdddddd);
        canvas.fill(40, 76, 60, 84, grass);
        canvas.fill(40, 160, 176, 24, 0x0d1321);
        canvas.fill(120, 79, 12, 81, 0xffe000);
        assert_eq!(canvas.find(), None);
        canvas.fill(148, 76, 68, 84, grass);
        assert_eq!(
            canvas.find(),
            Some(Junction {
                kind: JunctionKind::Diagram,
                bounds: rect(42, 48, 172, 108),
            })
        );
        canvas.fill(40, 48, 96, 28, 0xdddddd);
        assert_eq!(canvas.find(), None);
        canvas.fill(40, 48, 176, 28, sky);
        canvas.fill(120, 79, 12, 81, 0x262626);
        assert_eq!(canvas.find(), None);
        canvas.fill(120, 79, 12, 81, 0xffe000);
        canvas.fill(40, 160, 176, 24, 0xf4f8ff);
        assert_eq!(canvas.find(), None);
    }
}

#[test]
fn daytime_left_diagram_recovers_the_first_card_column_between_samples() {
    let mut canvas = Canvas::new();
    canvas.fill(0, 0, WIDTH, HEIGHT, 0xf4f8ff);
    canvas.fill(40, 20, 176, 170, 0x121a2d);
    canvas.fill(40, 20, 1, 28, 0x0d1d23);
    canvas.fill(40, 48, 176, 112, 0x78d380);
    canvas.fill(120, 79, 12, 81, 0xfac406);
    assert_eq!(
        canvas.find(),
        Some(Junction {
            kind: JunctionKind::Diagram,
            bounds: rect(43, 48, 171, 108),
        })
    );
}

#[test]
fn daytime_left_diagram_rejects_map_colors_and_blended_edges_as_the_card_border() {
    for backdrop in [0x14191f, 0x101624, 0x131726, 0x1f2732, 0x616b88] {
        let mut canvas = Canvas::new();
        canvas.fill(0, 0, WIDTH, HEIGHT, 0xf4f8ff);
        canvas.fill(40, 20, 176, 170, backdrop);
        canvas.fill(40, 48, 176, 112, 0x78d380);
        canvas.fill(120, 79, 12, 81, 0xfac406);
        assert_eq!(canvas.find(), None, "backdrop {backdrop:#08x}");
    }
}

#[test]
fn sampled_diagram_needs_a_matching_or_known_dark_lower_border() {
    let mut canvas = Canvas::new();
    canvas.fill(0, 0, WIDTH, HEIGHT, 0xf4f8ff);
    canvas.fill(40, 20, 176, 28, 0x1c2437);
    canvas.fill(40, 48, 176, 112, 0x78d380);
    canvas.fill(120, 79, 12, 81, 0xfac406);
    canvas.fill(40, 160, 176, 30, 0x2a344b);
    assert_eq!(canvas.find(), None);
    canvas.fill(40, 160, 176, 30, 0x1e263a);
    assert_eq!(canvas.find().unwrap().bounds, rect(42, 48, 172, 108));
    canvas.fill(40, 20, 176, 28, 0x2a344b);
    assert_eq!(canvas.find(), None);
    canvas.fill(40, 160, 176, 30, 0x2a344b);
    assert_eq!(canvas.find().unwrap().bounds, rect(42, 48, 172, 108));
    canvas.fill(40, 160, 176, 30, 0x020711);
    assert_eq!(canvas.find().unwrap().bounds, rect(42, 48, 172, 108));
    canvas.fill(18, 20, 5, 28, 0x1c2437);
    canvas.fill(18, 48, 5, 12, 0x78d380);
    assert_eq!(canvas.find().unwrap().bounds, rect(42, 48, 172, 108));
}

#[test]
fn daytime_street_photo_requires_route_and_footer_in_both_layouts() {
    for (left, backdrop) in [
        (56, 0x040b24),
        (56, 0x121a2d),
        (56, 0x1c2437),
        (56, 0x2a344b),
        (465, 0xe8ebf5),
        (465, 0x040b24),
    ] {
        for (route, footer) in [(true, true), (true, false), (false, true)] {
            let mut canvas = street_photo(left, route, footer);
            canvas.fill(left - 14, 18, 180, 34, backdrop);
            canvas.fill(left - 14, 52, 14, 103, backdrop);
            canvas.fill(left + 152, 52, 14, 103, backdrop);
            let (found, window) = find_with_dashboard_window(&canvas.frame());
            assert_eq!(found, (route && footer).then(|| photo_bounds(left)));
            assert_eq!(window.is_some(), left > WIDTH / 2 && route && footer);
        }
    }
}

#[test]
fn sampled_photo_uses_one_background_for_both_margins() {
    let mut canvas = street_photo(56, true, true);
    canvas.fill(42, 18, 180, 34, 0x1c2437);
    canvas.fill(42, 52, 14, 103, 0x1c2437);
    canvas.fill(208, 52, 14, 103, 0x2a344b);
    assert_eq!(canvas.find(), None);
    canvas.fill(208, 52, 14, 103, 0x192339);
    assert_eq!(canvas.find(), Some(photo_bounds(56)));
    canvas.fill(56, 50, 152, 2, 0x040b24);
    assert_eq!(canvas.find(), Some(photo_bounds(56)));
    canvas.fill(208, 52, 14, 103, 0x040b24);
    assert_eq!(canvas.find(), None);
    canvas.fill(42, 52, 14, 103, 0x040b24);
    assert_eq!(canvas.find(), Some(photo_bounds(56)));
}

#[test]
fn sampled_photo_keeps_a_gray_blue_sky_at_the_top_edge() {
    let mut canvas = street_photo(56, true, true);
    canvas.fill(42, 18, 180, 34, 0x242c40);
    canvas.fill(56, 52, 152, 1, 0x2a323b);
    assert_eq!(canvas.find(), Some(photo_bounds(56)));
}

#[test]
fn dashboard_photo_survives_a_blended_sky_edge_and_muted_footer() {
    let left = 465;
    let mut canvas = street_photo(left, true, true);
    canvas.fill(left - 14, 18, 180, 34, 0x3a3d53);
    canvas.fill(left - 14, 52, 14, 103, 0x3a3d53);
    canvas.fill(left + 152, 52, 14, 103, 0x3a3d53);
    canvas.fill(left, 50, 50, 2, 0xbacfe6);
    canvas.fill(left, 155, 152, 14, 0x040d19);
    assert_eq!(canvas.find(), Some(photo_bounds(left)));
    canvas.fill(left - 14, 52, 14, 103, 0x76bd81);
    assert_eq!(canvas.find(), None);
}

#[test]
fn daytime_right_diagram_excludes_the_header_and_requires_a_route() {
    let mut canvas = Canvas::new();
    canvas.fill(444, 0, 196, 200, 0xe8ebf5);
    canvas.fill(444, 55, 190, 121, 0x78d380);
    assert_eq!(find_with_dashboard_window(&canvas.frame()), (None, None));
    canvas.fill(529, 90, 8, 86, 0xfac406);
    let (found, window) = find_with_dashboard_window(&canvas.frame());
    assert_eq!(window, Some(rect(444, 55, 190, 121)));
    assert_eq!(
        found,
        Some(Junction {
            kind: JunctionKind::Dashboard,
            bounds: rect(446, 57, 186, 117),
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
    let size =
        |width, height| scaled_size(rect(0, 0, width, height), 330).map(|s| (s.width, s.height));
    assert_eq!(size(152, 103), Some((152, 103)));
    assert_eq!(size(536, 340), Some((330, 209)));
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
    let outside = rect(WIDTH - 10, 0, 20, 10);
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
    rect(
        CONTENT_LEFT + 1,
        PANE_TOP + 1,
        CONTENT_WIDTH - 2,
        CONTENT_WIDTH * 16 / 25 - 2,
    )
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
    let mut tall = dashboard(BEZEL_ROWS, CONTENT_WIDTH, diagram_content);
    for x in [PANE_LEFT, CONTENT_LEFT + CONTENT_WIDTH] {
        no_header.fill(x, 40, BEZEL, PANE_TOP - 40, BEZEL_COLOR);
        tall.fill(x, PANE_TOP, BEZEL, 160, BEZEL_COLOR);
    }
    for canvas in [lane_card, narrow, empty, no_header, tall] {
        assert_eq!(dashboard_window(&canvas.frame()), None);
        assert_eq!(canvas.find(), None);
    }
}

#[test]
fn night_dashboard_keeps_the_same_crop_when_the_lane_strip_retracts() {
    let mut canvas = Canvas::new();
    canvas.fill(0, 0, WIDTH, HEIGHT, 0x2d314e);
    canvas.fill(444, 55, 190, 121, 0x4b977c);
    canvas.fill(529, 90, 8, 86, 0xfac406);
    canvas.fill(444, 176, 190, 25, 0x45475e);
    canvas.fill(530, 181, 6, 15, 0xffffff);
    let with_strip = find_with_dashboard_window(&canvas.frame());
    assert_eq!(with_strip.0.unwrap().kind, JunctionKind::Dashboard);
    canvas.fill(444, 176, 190, 25, 0x2d314e);
    canvas.round_bottom(rect(444, 55, 190, 121), 0x2d314e);
    assert_eq!(find_with_dashboard_window(&canvas.frame()), with_strip);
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

#[test]
fn wide_daytime_diagram_finds_green_beside_a_flared_road_or_in_the_median() {
    let (left, top, width, height) = (444, 85, 191, 123);
    for (road_start, road_end) in [(11, 80), (0, 49)] {
        let mut canvas = Canvas::new();
        canvas.fill(0, 0, WIDTH, HEIGHT, 0xe7d9d0);
        canvas.fill(left, top, width, height, 0x7ac67d);
        canvas.fill(
            left + road_start,
            top + 60,
            road_end - road_start,
            height - 60,
            0x26252b,
        );
        canvas.fill(left + 91, top + 35, 8, height - 35, 0xfac406);
        canvas.fill(left, top + height, width, 10, 0xa5a7b2);

        let (junction, window) = find_with_dashboard_window(&canvas.frame());
        assert_eq!(window, Some(rect(left, top, width, height)));
        assert_eq!(
            junction.unwrap().bounds,
            rect(left + 2, top + 2, width - 4, height - 4)
        );

        canvas.fill(left, top + 60, 80, height - 60, 0x26252b);
        assert_eq!(find_with_dashboard_window(&canvas.frame()), (None, None));
    }
}

#[test]
fn dashboard_bottom_probes_mirror_narrow_green_bands_at_both_edges() {
    let (left, top, width, height) = (444, 85, 191, 123);
    let expected = (
        Some(Junction {
            kind: JunctionKind::Dashboard,
            bounds: rect(left + 2, top + 2, width - 4, height - 4),
        }),
        Some(rect(left, top, width, height)),
    );
    for mirror in [false, true] {
        let mut canvas = Canvas::new();
        canvas.fill(0, 0, WIDTH, HEIGHT, 0xe7d9d0);
        canvas.fill(left, top, width, height, 0x7ac67d);
        canvas.fill(left + 91, top + 35, 9, height - 35, 0xfac406);
        canvas.fill(left, top + height, width, 10, 0xa5a7b2);
        let road = if mirror { left + width - 80 } else { left };
        canvas.fill(road, top + 60, 80, height - 60, 0x26252b);
        assert_eq!(find_with_dashboard_window(&canvas.frame()), (None, None));
        for band in [9..13, 13..17, 23..27, 47..51, 63..80] {
            let x = if mirror {
                left + width - band.end
            } else {
                left + band.start
            };
            canvas.fill(x, top + 60, band.len(), height - 60, 0x7ac67d);
            assert_eq!(
                find_with_dashboard_window(&canvas.frame()),
                expected,
                "mirror={mirror}, band={band:?}"
            );
            canvas.fill(x, top + 60, band.len(), height - 60, 0x26252b);
        }
    }
}

#[test]
fn light_dashboard_diagram_ends_at_a_grey_lane_footer() {
    let mut canvas = Canvas::new();
    let (left, top, height) = (444, 55, 124);
    canvas.fill(0, 0, WIDTH, HEIGHT, 0xf1ebe6);
    canvas.fill(left, top, WIDTH - 6 - left, height, 0x7ac67d);
    canvas.fill(628, top, 6, 10, 0xe9ded7);
    canvas.fill(529, top + 35, 8, height - 35, 0xfac406);
    canvas.fill(left, top + height, WIDTH - 6 - left, 24, 0x92909d);

    let (junction, window) = find_with_dashboard_window(&canvas.frame());
    assert_eq!(window, Some(rect(left, top, 184, height)));
    assert_eq!(
        junction,
        Some(Junction {
            kind: JunctionKind::Dashboard,
            bounds: rect(left + 2, top + 2, 180, height - 4),
        })
    );

    canvas.fill(left, top + height, WIDTH - 6 - left, 24, 0xa09088);
    assert_eq!(find_with_dashboard_window(&canvas.frame()), (None, None));
}

fn inset_dashboard_card(shift: usize, road_on_probe: bool) -> Canvas {
    let mut canvas = Canvas::new();
    let (card, card_width, margin, top) = (444 - shift, 193, 15, 60);
    let (left, span) = (card + margin, card_width - 2 * margin);
    let height = span * 16 / 25;
    canvas.fill(0, 0, WIDTH, HEIGHT, 0x1d2648);
    canvas.fill(card, 20, card_width, top + height + 40, BEZEL_COLOR);
    canvas.fill(left, top, span, height, 0x56a27e);
    canvas.fill(left + 70, top + 30, 30, height - 30, 0x262933);
    canvas.fill(left + 80, top + 20, 10, height - 20, 0xfac406);
    if road_on_probe {
        canvas.fill(left + 6, top + 50, 10, height - 50, 0xd2d5e6);
    }
    canvas
}

#[test]
fn inset_dashboard_diagram_uses_the_card_around_it_for_occlusion() {
    let (left, top, span) = (459, 60, 163);
    let height = span * 16 / 25;
    for road_on_probe in [false, true] {
        let (junction, window) =
            find_with_dashboard_window(&inset_dashboard_card(0, road_on_probe).frame());
        assert_eq!(window, Some(rect(444, top, 193, height)), "{road_on_probe}");
        assert_eq!(
            junction,
            Some(Junction {
                kind: JunctionKind::Dashboard,
                bounds: rect(left + 2, top + 2, span - 4, height - 4),
            }),
            "{road_on_probe}"
        );
    }

    let sliding = inset_dashboard_card(12, false);
    assert_eq!(find_with_dashboard_window(&sliding.frame()), (None, None));

    let mut bare = inset_dashboard_card(0, false);
    bare.fill(444, 20, 15, 184, 0x1d2648);
    bare.fill(622, 20, 15, 184, 0x1d2648);
    assert_eq!(find_with_dashboard_window(&bare.frame()), (None, None));
}

#[test]
fn daytime_inset_diagram_requires_both_light_card_margins() {
    let mut canvas = Canvas::new();
    canvas.fill(0, 0, WIDTH, HEIGHT, 0x97908d);
    canvas.fill(444, 20, 193, 40, 0xe7d9d0);
    canvas.fill(444, 60, 15, 104, 0xcabcb3);
    canvas.fill(622, 60, 15, 104, 0xdbd0cc);
    canvas.fill(459, 60, 163, 104, 0x7ac67d);
    canvas.fill(539, 80, 10, 84, 0xfac406);
    canvas.fill(459, 164, 163, 8, 0x9a98a3);
    let (junction, window) = find_with_dashboard_window(&canvas.frame());
    assert_eq!(window, Some(rect(444, 60, 193, 104)));
    assert_eq!(
        junction,
        Some(Junction {
            kind: JunctionKind::Dashboard,
            bounds: rect(461, 62, 159, 100),
        })
    );
    canvas.fill(622, 60, 15, 104, 0x97908d);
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
            bounds: rect(704, 76, 214, 146),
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
            bounds: rect(1338, 168, 568, 362),
        })
    );
    assert_eq!(window, Some(rect(1334, 164, 576, 370)));
}
