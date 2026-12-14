use super::glyph::Family;

pub const GRID: usize = 10;
pub const DESC_LEN: usize = GRID * GRID * 2;

#[derive(Clone, Copy)]
pub struct Glyph {
    pub family: Family,
    pub code: &'static str,
    pub aspect_q7: u8,
    pub cells: [u8; DESC_LEN],
}

const KEYS: [(Family, &str, [u8; 2]); 81] = [
    (Family::Back, "0", [40, 40]),
    (Family::Back, "1", [96, 96]),
    (Family::Back, "2", [79, 79]),
    (Family::Back, "3", [96, 96]),
    (Family::Back, "4", [79, 79]),
    (Family::Back, "5", [91, 91]),
    (Family::Back, "6", [79, 79]),
    (Family::Back, "7", [95, 95]),
    (Family::Back, "8", [91, 91]),
    (Family::Back, "9", [95, 95]),
    (Family::Back, "a", [95, 95]),
    (Family::Back, "b", [82, 82]),
    (Family::Back, "c", [82, 82]),
    (Family::Back, "d", [73, 74]),
    (Family::Back, "e", [113, 113]),
    (Family::Back, "10", [81, 81]),
    (Family::Back, "11", [108, 108]),
    (Family::Back, "12", [86, 86]),
    (Family::Back, "13", [102, 103]),
    (Family::Back, "14", [110, 110]),
    (Family::Back, "15", [112, 112]),
    (Family::Back, "16", [89, 89]),
    (Family::Back, "17", [142, 141]),
    (Family::Back, "64", [255, 255]),
    (Family::Front, "00", [44, 44]),
    (Family::Front, "11", [99, 99]),
    (Family::Front, "20", [75, 75]),
    (Family::Front, "21", [82, 82]),
    (Family::Front, "22", [81, 81]),
    (Family::Front, "33", [99, 99]),
    (Family::Front, "40", [75, 75]),
    (Family::Front, "43", [82, 82]),
    (Family::Front, "44", [80, 80]),
    (Family::Front, "55", [93, 93]),
    (Family::Front, "61", [78, 80]),
    (Family::Front, "63", [78, 80]),
    (Family::Front, "66", [82, 82]),
    (Family::Front, "70", [90, 91]),
    (Family::Front, "71", [97, 97]),
    (Family::Front, "73", [97, 97]),
    (Family::Front, "77", [98, 98]),
    (Family::Front, "88", [93, 93]),
    (Family::Front, "90", [91, 92]),
    (Family::Front, "95", [97, 97]),
    (Family::Front, "99", [95, 95]),
    (Family::Front, "a0", [92, 92]),
    (Family::Front, "a8", [98, 97]),
    (Family::Front, "aa", [95, 95]),
    (Family::Front, "b1", [83, 83]),
    (Family::Front, "b5", [83, 83]),
    (Family::Front, "bb", [83, 83]),
    (Family::Front, "c3", [83, 83]),
    (Family::Front, "c8", [83, 83]),
    (Family::Front, "cc", [83, 83]),
    (Family::Front, "dd", [79, 79]),
    (Family::Front, "e1", [123, 123]),
    (Family::Front, "e5", [122, 122]),
    (Family::Front, "ee", [121, 121]),
    (Family::Front, "100", [78, 78]),
    (Family::Front, "101", [83, 83]),
    (Family::Front, "105", [81, 81]),
    (Family::Front, "113", [95, 95]),
    (Family::Front, "115", [96, 96]),
    (Family::Front, "121", [83, 83]),
    (Family::Front, "123", [86, 86]),
    (Family::Front, "125", [85, 85]),
    (Family::Front, "130", [97, 97]),
    (Family::Front, "133", [105, 105]),
    (Family::Front, "135", [102, 102]),
    (Family::Front, "141", [98, 98]),
    (Family::Front, "148", [96, 96]),
    (Family::Front, "1010", [81, 81]),
    (Family::Front, "1111", [96, 96]),
    (Family::Front, "1212", [86, 86]),
    (Family::Front, "1313", [103, 103]),
    (Family::Front, "1414", [96, 96]),
    (Family::Front, "1515", [124, 122]),
    (Family::Front, "1717", [137, 137]),
    (Family::Front, "1818", [114, 112]),
    (Family::Front, "1919", [123, 123]),
    (Family::Front, "6464", [255, 255]),
];

const fn bank(theme: usize) -> [Glyph; KEYS.len()] {
    let cells: &[u8; KEYS.len() * 2 * DESC_LEN] = include_bytes!("table.bin");
    let mut glyphs = [Glyph {
        family: Family::Back,
        code: "",
        aspect_q7: 0,
        cells: [0; DESC_LEN],
    }; KEYS.len()];
    let mut i = 0;
    while i < KEYS.len() {
        let (family, code, aspects) = KEYS[i];
        let offset = (2 * i + theme) * DESC_LEN;
        let (_, remaining) = cells.split_at(offset);
        let (descriptor, _) = remaining.split_at(DESC_LEN);
        let mut values = [0; DESC_LEN];
        values.copy_from_slice(descriptor);
        glyphs[i] = Glyph {
            family,
            code,
            aspect_q7: aspects[theme],
            cells: values,
        };
        i += 1;
    }
    glyphs
}

pub static GLYPHS_NIGHT: [Glyph; KEYS.len()] = bank(0);
pub static GLYPHS_DAY: [Glyph; KEYS.len()] = bank(1);
pub use GLYPHS_NIGHT as GLYPHS;
