//! Location numeric policy and GGA/RMC layout. Java supplies calendar and Formatter output.

fn coordinate(value: f64) -> Coordinate {
    let absolute = value.abs();
    let mut degrees = absolute as i32;
    let mut minutes = (absolute - f64::from(degrees)) * 60.0;
    if minutes >= 60.0 - 0.00005 {
        degrees += 1;
        minutes = 0.0;
    }
    Coordinate {
        degrees: f64::from(degrees),
        minutes,
    }
}
/// Measurements supplied by a location provider; absence is independent of numeric validity.
pub struct LocationFix {
    pub latitude: f64,
    pub longitude: f64,
    pub altitude: Option<f64>,
    pub bearing: Option<f64>,
    pub speed: Option<f64>,
    pub accuracy: Option<f64>,
}

#[derive(Debug, PartialEq)]
pub struct Coordinate {
    pub degrees: f64,
    pub minutes: f64,
}

pub struct PreparedLocation {
    pub latitude: Coordinate,
    pub longitude: Coordinate,
    pub north: bool,
    pub east: bool,
    pub hdop: f64,
    pub altitude: f64,
    pub knots: f64,
    pub course: Option<f64>,
}

pub fn prepare(fix: LocationFix) -> PreparedLocation {
    let latitude = coordinate(fix.latitude);
    let longitude = coordinate(fix.longitude);
    let hdop = fix
        .accuracy
        .filter(|value| value.is_finite() && *value > 0.0)
        .map(|value| (value / 5.0).clamp(0.5, 50.0))
        .unwrap_or(1.0);
    let altitude = fix
        .altitude
        .filter(|value| value.is_finite())
        .unwrap_or(0.0);
    // The finite input may overflow during conversion. Preserve Formatter's Infinity result.
    let knots = fix
        .speed
        .filter(|value| value.is_finite() && *value >= 0.0)
        .map(|value| value * 1.94384449)
        .unwrap_or(0.0);
    PreparedLocation {
        latitude,
        longitude,
        north: fix.latitude >= 0.0,
        east: fix.longitude >= 0.0,
        hdop,
        altitude,
        knots,
        course: fix.bearing.filter(|value| value.is_finite()),
    }
}

/// Platform-formatted decimal and calendar fields, preserving its rounding and signed zero.
pub struct FormattedLocation<'a> {
    pub time: &'a str,
    pub date: &'a str,
    pub latitude_degrees: &'a str,
    pub latitude_minutes: &'a str,
    pub longitude_degrees: &'a str,
    pub longitude_minutes: &'a str,
    pub hdop: &'a str,
    pub altitude: &'a str,
    pub knots: &'a str,
    pub course: &'a str,
    pub north: bool,
    pub east: bool,
}

pub fn frame(fix: FormattedLocation<'_>) -> String {
    let FormattedLocation {
        time,
        date,
        latitude_degrees: lat_deg,
        latitude_minutes: lat_min,
        longitude_degrees: lon_deg,
        longitude_minutes: lon_min,
        hdop,
        altitude,
        knots,
        course,
        north,
        east,
    } = fix;
    let lat = if north { 'N' } else { 'S' };
    let lon = if east { 'E' } else { 'W' };
    let gga = format!("GPGGA,{time},{lat_deg}{lat_min},{lat},{lon_deg}{lon_min},{lon},1,08,{hdop},{altitude},M,0.0,M,,");
    let rmc = format!("GPRMC,{time},A,{lat_deg}{lat_min},{lat},{lon_deg}{lon_min},{lon},{knots},{course},{date},,");
    // Formatter output is ASCII, as are all fixed fields.
    let checksum = |body: &str| body.bytes().fold(0u8, |value, byte| value ^ byte);
    format!(
        "${gga}*{:02X}\r\n${rmc}*{:02X}\r\n",
        checksum(&gga),
        checksum(&rmc)
    )
}
#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn missing_non_finite_signed_zero_and_overflow_preserve_platform_plan() {
        let plan = prepare(LocationFix {
            latitude: -0.0,
            longitude: -0.0,
            altitude: Some(-0.0),
            bearing: Some(-0.0),
            speed: Some(-0.0),
            accuracy: Some(0.1),
        });
        assert!(plan.north && plan.east);
        assert_eq!(plan.hdop, 0.5);
        assert!(plan.altitude.is_sign_negative());
        assert!(plan.knots.is_sign_negative());
        assert!(plan.course.unwrap().is_sign_negative());
        let plan = prepare(LocationFix {
            latitude: 90.0,
            longitude: -180.0,
            altitude: Some(f64::NAN),
            bearing: Some(f64::INFINITY),
            speed: Some(-1.0),
            accuracy: Some(f64::INFINITY),
        });
        assert_eq!(
            (plan.hdop, plan.altitude, plan.knots, plan.course),
            (1.0, 0.0, 0.0, None)
        );
        assert!(plan.north && !plan.east);
        assert!(prepare(LocationFix {
            latitude: 1.0,
            longitude: 1.0,
            altitude: None,
            bearing: None,
            speed: Some(f64::MAX),
            accuracy: None,
        })
        .knots
        .is_infinite());
        assert_eq!(
            coordinate(89.99999999),
            Coordinate {
                degrees: 90.0,
                minutes: 0.0
            }
        );
        assert_eq!(
            coordinate(-179.99999999),
            Coordinate {
                degrees: 180.0,
                minutes: 0.0
            }
        );
    }

    #[test]
    fn head_unit_layout_and_empty_course_have_exact_checksums() {
        let mut fix = FormattedLocation {
            time: "120405.00",
            date: "051025",
            latitude_degrees: "52",
            latitude_minutes: "31.2005",
            longitude_degrees: "013",
            longitude_minutes: "24.2972",
            hdop: "2.4",
            altitude: "34.6",
            knots: "27.02",
            course: "271.50",
            north: true,
            east: true,
        };
        assert_eq!(frame(FormattedLocation { ..fix }), "$GPGGA,120405.00,5231.2005,N,01324.2972,E,1,08,2.4,34.6,M,0.0,M,,*69\r\n$GPRMC,120405.00,A,5231.2005,N,01324.2972,E,27.02,271.50,051025,,*0C\r\n");
        fix.course = "";
        assert!(frame(fix).contains(",27.02,,051025,,*"));
    }
}
