use nav_vision::frame::{load_gray, Gray};
use nav_vision::lane::fingerprint::Fingerprint;
use nav_vision::lane::strip::{frame_refs, pixels_read};
use nav_vision::lane::{recognize_detailed, recognize_near};

fn only_pixels_read(full: &Gray) -> Gray {
    let read = pixels_read(full.width, full.height);
    let mut data = vec![0; full.data.len()];
    for r in &read.regions {
        for y in r.y..r.y + r.h {
            let row = y * full.width;
            data[row + r.x..row + r.x + r.w]
                .copy_from_slice(&full.data[row + r.x..row + r.x + r.w]);
        }
    }
    let (sx, sy) = read.sample_step;
    for y in (0..full.height).step_by(sy) {
        for x in (0..full.width).step_by(sx) {
            data[y * full.width + x] = full.data[y * full.width + x];
        }
    }
    Gray {
        width: full.width,
        height: full.height,
        data,
    }
}

#[test]
fn recognition_reads_only_the_declared_pixels() {
    let dir = concat!(env!("CARGO_MANIFEST_DIR"), "/tests/fixtures");
    let mut checked = 0;
    for entry in std::fs::read_dir(dir).expect("fixtures") {
        let path = entry.expect("entry").path();
        let full = load_gray(path.to_str().expect("utf-8 path")).expect("load");
        let partial = only_pixels_read(&full);
        assert_eq!(frame_refs(&full), frame_refs(&partial), "{path:?}");
        let (a, b) = (recognize_detailed(&full), recognize_detailed(&partial));
        assert_eq!(
            a.as_ref()
                .map(|bar| (bar.rect, bar.lanes.clone()))
                .map_err(|e| *e),
            b.as_ref()
                .map(|bar| (bar.rect, bar.lanes.clone()))
                .map_err(|e| *e),
            "{path:?}"
        );
        if let Ok(bar) = &a {
            let refs = frame_refs(&full);
            let print = Fingerprint::around_strip(&full, bar.rect, refs).expect("fingerprint");
            assert!(print.matches(&partial, refs), "{path:?}");
            let near =
                |g: &Gray| recognize_near(g, bar.rect).map(|r| r.map(|bar| (bar.rect, bar.lanes)));
            assert_eq!(near(&full), near(&partial), "{path:?}");
        }
        checked += 1;
    }
    assert!(checked >= 5);
}

#[test]
fn declared_regions_cover_less_than_the_frame() {
    let read = pixels_read(1920, 1080);
    assert_eq!(read.regions.len(), 2);
    assert_eq!(read.sample_step, (6, 4));
    for r in &read.regions {
        assert!(r.x + r.w <= 1920 && r.y + r.h <= 1080);
    }
    assert!(pixels_read(200, 100).regions.is_empty());
}
