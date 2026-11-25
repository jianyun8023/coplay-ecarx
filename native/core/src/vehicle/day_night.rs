pub fn from_adaptapi_day_night(value: i32) -> Option<bool> {
    match value {
        1 => Some(false),
        2 => Some(true),
        _ => None,
    }
}

pub fn from_amap_state(state: i32) -> Option<bool> {
    match state {
        30 => Some(false),
        32 => Some(true),
        _ => None,
    }
}

pub fn from_twilight_property(value: i32) -> Option<bool> {
    match value {
        1 => Some(false),
        0 => Some(true),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn each_source_maps_its_day_and_night_codes_only() {
        assert_eq!(from_adaptapi_day_night(1), Some(false));
        assert_eq!(from_adaptapi_day_night(2), Some(true));
        assert_eq!(from_adaptapi_day_night(0), None);
        assert_eq!(from_adaptapi_day_night(3), None);
        assert_eq!(from_amap_state(30), Some(false));
        assert_eq!(from_amap_state(32), Some(true));
        assert_eq!(from_amap_state(31), None);
        assert_eq!(from_amap_state(10019), None);
        assert_eq!(from_twilight_property(1), Some(false));
        assert_eq!(from_twilight_property(0), Some(true));
        assert_eq!(from_twilight_property(2), None);
    }
}
