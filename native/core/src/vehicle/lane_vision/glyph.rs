use crate::vehicle::hud::Lane;

pub use ::nav_vision::lane::glyph::{slot, Family, Slot};

pub fn lane_from_slot(number: i32, slot: Slot) -> Option<Lane> {
    match slot {
        Slot::Icon(icon_id) => Some(Lane { number, icon_id }),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn base_alphabet_maps_to_gray_and_white_families() {
        assert_eq!(slot(Family::Back, "0"), Some(Slot::Icon(0)));
        assert_eq!(slot(Family::Front, "00"), Some(Slot::Icon(15)));
        assert_eq!(slot(Family::Back, "e"), Some(Slot::Icon(14)));
        assert_eq!(slot(Family::Front, "ee"), Some(Slot::Icon(29)));
    }

    #[test]
    fn uturn_and_compound_glyphs_are_mapped_not_dropped() {
        assert_eq!(slot(Family::Front, "95"), Some(Slot::Icon(40)));
        assert_eq!(slot(Family::Front, "c8"), Some(Slot::Icon(46)));
        assert_eq!(slot(Family::Back, "11"), Some(Slot::Icon(50)));
        assert_eq!(slot(Family::Front, "1010"), Some(Slot::Icon(56)));
        assert_eq!(slot(Family::Front, "135"), Some(Slot::Icon(81)));
        assert_eq!(slot(Family::Front, "148"), Some(Slot::Icon(44)));
    }

    #[test]
    fn type_glyphs_are_skipped_or_degraded_explicitly() {
        assert_eq!(slot(Family::Back, "16"), Some(Slot::Skip));
        assert_eq!(slot(Family::Front, "6464"), Some(Slot::Skip));
        assert_eq!(slot(Family::Front, "1818"), Some(Slot::Degrade));
        assert_eq!(slot(Family::Front, "1515"), Some(Slot::Icon(61)));
        assert_eq!(slot(Family::Back, "15"), Some(Slot::Icon(54)));
    }

    #[test]
    fn unknown_codes_are_rejected() {
        assert_eq!(slot(Family::Front, "zz"), None);
        assert_eq!(slot(Family::Back, "00"), None);
    }
}
