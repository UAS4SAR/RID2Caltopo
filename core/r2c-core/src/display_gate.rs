//! Estimate display gate. Both platforms already use 100 m to appear and 110 m to stay.
//! This is the Stage 0 trivial module: same numbers as Kotlin/Swift, no BTRX gap change.

pub const ELLIPSE_MAX_ESTIMATE_MAJOR_M: f64 = 100.0;
pub const ELLIPSE_ESTIMATE_HYSTERESIS_MAJOR_M: f64 = 110.0;

pub fn estimate_display_allows(plus_minus_2s_m: f64, previously_shown: bool) -> bool {
    let limit = estimate_display_cap_m(previously_shown);
    plus_minus_2s_m.is_finite() && plus_minus_2s_m <= limit
}

pub fn estimate_display_cap_m(previously_shown: bool) -> f64 {
    if previously_shown {
        ELLIPSE_ESTIMATE_HYSTERESIS_MAJOR_M
    } else {
        ELLIPSE_MAX_ESTIMATE_MAJOR_M
    }
}
