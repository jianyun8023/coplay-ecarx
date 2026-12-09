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
