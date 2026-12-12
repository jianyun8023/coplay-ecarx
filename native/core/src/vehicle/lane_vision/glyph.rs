use crate::vehicle::hud::Lane;

pub use ::nav_vision::lane::glyph::{slot, Family, Slot};

pub fn lane_from_slot(number: i32, slot: Slot) -> Option<Lane> {
    match slot {
        Slot::Icon(icon_id) => Some(Lane { number, icon_id }),
        _ => None,
    }
}
