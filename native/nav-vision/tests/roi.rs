use nav_vision::frame::load_gray;
use nav_vision::lane::{recognize, recognize_roi, strip::Rect};

fn frame(name: &str) -> String {
    let analysis = std::env::var("LANE_VISION_ANALYSIS_DIR").expect("set LANE_VISION_ANALYSIS_DIR");
    format!("{analysis}/dot-validation/run-02/frames/{name}.jpg")
}

fn codes(bar: &nav_vision::lane::Bar) -> Vec<&'static str> {
    bar.lanes.iter().map(|l| l.code).collect()
}

#[test]
#[ignore = "requires external run-02 benchmark frames"]
fn two_right_lanes_from_a_known_card_roi_and_full_frame() {
    let path = frame("double-right-A");
    let g = load_gray(&path).expect("load");
    let bar = recognize_roi(
        &g,
        Rect {
            x: 146,
            y: 182,
            w: 493,
            h: 68,
        },
    )
    .expect("bar roi");
    assert_eq!(codes(&bar), vec!["0", "33", "33"]);
    assert_eq!(bar.lanes[0].icon_id, 0);
    assert_eq!(bar.lanes[1].icon_id, 18);
    assert!(bar.lanes[1].recommended);
    assert_eq!(bar.lanes[0].dirs, vec!["straight"]);
    assert_eq!(bar.lanes[1].dirs, vec!["right"]);

    let auto = recognize(&g).expect("bar full-frame");
    assert_eq!(codes(&auto), vec!["0", "33", "33"]);
}

#[test]
#[ignore = "requires external run-02 benchmark frames"]
fn all_recommended_route_handles_border_adhesion_and_left_turn_dirs() {
    let path = frame("all-recommended-A");
    let g = load_gray(&path).expect("load");
    let bar = recognize_roi(
        &g,
        Rect {
            x: 152,
            y: 182,
            w: 481,
            h: 71,
        },
    )
    .expect("bar");
    assert_eq!(codes(&bar), vec!["11", "00", "00", "33"]);
    assert_eq!(bar.lanes[0].icon_id, 16);
    assert_eq!(bar.lanes[0].dirs, vec!["left"]);
    assert_eq!(bar.lanes[0].highlight, vec!["left"]);

    let auto = recognize(&g).expect("bar full-frame");
    assert_eq!(codes(&auto), vec!["11", "00", "00", "33"]);
}

#[test]
fn sharp_lane_edges_keep_all_directions_and_highlights_in_each_search_path() {
    let card = load_gray(concat!(
        env!("CARGO_MANIFEST_DIR"),
        "/tests/fixtures/sharp-lane-card.png"
    ))
    .expect("load original lane card");
    for (x, y) in [(120, 210), (1340, 400), (1920 - card.width, 400)] {
        for dark in [true, false] {
            let mut image = nav_vision::frame::Gray {
                width: 1920,
                height: 1080,
                data: vec![45; 1920 * 1080],
            };
            for row in 0..card.height {
                let start = (y + row) * image.width + x;
                image.data[start..start + card.width].copy_from_slice(card.row(row));
            }
            if !dark {
                for pixel in &mut image.data {
                    *pixel = 255 - *pixel;
                }
            }
            let rect = Rect {
                x: x + 7,
                y: y + 30,
                w: 531,
                h: 70,
            };
            let roi = recognize_roi(&image, rect).expect("known lane card");
            let full = recognize(&image).expect("full-frame lane search");
            let near = nav_vision::lane::recognize_near(&image, rect)
                .expect("nearby lane card")
                .expect("nearby lane search");
            for bar in [roi, full, near] {
                assert_eq!(bar.slots, 3);
                assert_eq!(codes(&bar), ["00", "00", "40"], "x={x} y={y} dark={dark}");
                assert_eq!(bar.lanes[0].dirs, ["straight"]);
                assert_eq!(bar.lanes[1].dirs, ["straight"]);
                assert_eq!(bar.lanes[2].dirs, ["straight", "right"]);
                for (index, lane) in bar.lanes.iter().enumerate() {
                    assert_eq!(lane.number, index as i32 + 1);
                    assert_eq!(lane.family, "front");
                    assert!(lane.recommended);
                    assert_eq!(lane.highlight, ["straight"]);
                }
                assert_eq!(bar.lanes[0].icon_id, 15);
                assert_eq!(bar.lanes[1].icon_id, 15);
                assert_eq!(bar.lanes[2].icon_id, 32);
            }
        }
    }
}

#[test]
fn complete_lane_card_can_cross_the_search_corridor_boundary() {
    let card = load_gray(concat!(
        env!("CARGO_MANIFEST_DIR"),
        "/tests/fixtures/moving-lane-card.png"
    ))
    .expect("load moving lane card");
    for (x, y) in [(833, 443), (600, 180)] {
        let mut image = nav_vision::frame::Gray {
            width: 1920,
            height: 1080,
            data: vec![0; 1920 * 1080],
        };
        for row in 0..card.height {
            let start = (y + row) * image.width + x;
            image.data[start..start + card.width].copy_from_slice(card.row(row));
        }
        let bar = recognize(&image).expect("complete card across search boundary");
        assert_eq!(bar.slots, 4);
        assert_eq!(codes(&bar), ["00", "00", "00"]);
        assert!(bar.rect.w > 540);
        for lane in bar.lanes {
            assert_eq!(lane.family, "front");
            assert_eq!(lane.dirs, ["straight"]);
            assert_eq!(lane.highlight, ["straight"]);
            assert!(lane.recommended);
        }
    }
}
