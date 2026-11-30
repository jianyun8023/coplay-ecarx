use crate::vehicle::hud::Lane;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Family {
    Front,
    Back,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Slot {
    Icon(i32),
    Skip,
    Degrade,
}

pub fn slot(family: Family, code: &str) -> Option<Slot> {
    Some(match (family, code) {
        (Family::Back, "0") => Slot::Icon(0),
        (Family::Back, "1") => Slot::Icon(1),
        (Family::Back, "2") => Slot::Icon(2),
        (Family::Back, "3") => Slot::Icon(3),
        (Family::Back, "4") => Slot::Icon(4),
        (Family::Back, "5") => Slot::Icon(5),
        (Family::Back, "6") => Slot::Icon(6),
        (Family::Back, "7") => Slot::Icon(7),
        (Family::Back, "8") => Slot::Icon(8),
        (Family::Back, "9") => Slot::Icon(9),
        (Family::Back, "a") => Slot::Icon(10),
        (Family::Back, "b") => Slot::Icon(11),
        (Family::Back, "c") => Slot::Icon(12),
        (Family::Back, "d") => Slot::Icon(13),
        (Family::Back, "e") => Slot::Icon(14),
        (Family::Front, "00") => Slot::Icon(15),
        (Family::Front, "11") => Slot::Icon(16),
        (Family::Front, "22") => Slot::Icon(17),
        (Family::Front, "33") => Slot::Icon(18),
        (Family::Front, "44") => Slot::Icon(19),
        (Family::Front, "55") => Slot::Icon(20),
        (Family::Front, "66") => Slot::Icon(21),
        (Family::Front, "77") => Slot::Icon(22),
        (Family::Front, "88") => Slot::Icon(23),
        (Family::Front, "99") => Slot::Icon(24),
        (Family::Front, "aa") => Slot::Icon(25),
        (Family::Front, "bb") => Slot::Icon(26),
        (Family::Front, "cc") => Slot::Icon(27),
        (Family::Front, "dd") => Slot::Icon(28),
        (Family::Front, "ee") => Slot::Icon(29),
        (Family::Front, "20") => Slot::Icon(30),
        (Family::Front, "21") => Slot::Icon(31),
        (Family::Front, "40") => Slot::Icon(32),
        (Family::Front, "43") => Slot::Icon(33),
        (Family::Front, "61") => Slot::Icon(34),
        (Family::Front, "63") => Slot::Icon(35),
        (Family::Front, "70") => Slot::Icon(36),
        (Family::Front, "71") => Slot::Icon(37),
        (Family::Front, "73") => Slot::Icon(38),
        (Family::Front, "90") => Slot::Icon(39),
        (Family::Front, "95") => Slot::Icon(40),
        (Family::Front, "a0") => Slot::Icon(41),
        (Family::Front, "a8") => Slot::Icon(42),
        (Family::Front, "b1") => Slot::Icon(43),
        (Family::Front, "b5") => Slot::Icon(44),
        (Family::Front, "c3") => Slot::Icon(45),
        (Family::Front, "c8") => Slot::Icon(46),
        (Family::Front, "e1") => Slot::Icon(47),
        (Family::Front, "e5") => Slot::Icon(48),
        (Family::Back, "10") => Slot::Icon(49),
        (Family::Back, "11") => Slot::Icon(50),
        (Family::Back, "12") => Slot::Icon(51),
        (Family::Back, "13") => Slot::Icon(52),
        (Family::Back, "14") => Slot::Icon(53),
        (Family::Front, "1010") => Slot::Icon(56),
        (Family::Front, "1111") => Slot::Icon(57),
        (Family::Front, "1212") => Slot::Icon(58),
        (Family::Front, "1313") => Slot::Icon(59),
        (Family::Front, "1414") => Slot::Icon(60),
        (Family::Front, "100") => Slot::Icon(71),
        (Family::Front, "101") => Slot::Icon(72),
        (Family::Front, "105") => Slot::Icon(73),
        (Family::Front, "113") => Slot::Icon(74),
        (Family::Front, "115") => Slot::Icon(75),
        (Family::Front, "121") => Slot::Icon(76),
        (Family::Front, "123") => Slot::Icon(77),
        (Family::Front, "125") => Slot::Icon(78),
        (Family::Front, "130") => Slot::Icon(79),
        (Family::Front, "133") => Slot::Icon(80),
        (Family::Front, "135") => Slot::Icon(81),
        (Family::Front, "141") => Slot::Icon(82),
        (Family::Front, "148") => Slot::Icon(44),
        (Family::Back, "15") => Slot::Icon(54),
        (Family::Back, "17") => Slot::Icon(55),
        (Family::Front, "1515") => Slot::Icon(61),
        (Family::Front, "1717") => Slot::Icon(62),
        (Family::Front, "1919") => Slot::Icon(95),
        (Family::Back, "16") => Slot::Skip,
        (Family::Back, "64") => Slot::Skip,
        (Family::Front, "6464") => Slot::Skip,
        (Family::Front, "1818") => Slot::Degrade,
        _ => return None,
    })
}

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
