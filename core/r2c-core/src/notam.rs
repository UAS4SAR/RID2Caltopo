//! NOTAM, airspace, and land-restriction decisions. Android wording and order win.

pub const STATUTE_TO_NAUTICAL: f64 = 0.868976;

pub fn is_stale(last_successful_at_ms: i64, now_ms: i64, refresh_interval_seconds: i32) -> bool {
    last_successful_at_ms > 0
        && now_ms - last_successful_at_ms
            > 600_000.max((refresh_interval_seconds as i64).max(30) * 2_000)
}

pub fn severity_rank(severity: &str) -> i32 {
    match severity {
        "Danger" | "danger" => 0,
        "Caution" | "caution" => 1,
        "Normal" | "normal" => 2,
        _ => 3,
    }
}

pub fn keep_in_radius(intersects: bool, distance_nm: Option<f64>, radius_statute_miles: i32) -> bool {
    if intersects || distance_nm.is_none() {
        return true;
    }
    distance_nm.unwrap() <= radius_statute_miles as f64 * STATUTE_TO_NAUTICAL
}

pub fn chip_severity(has_danger: bool, has_caution_or_intersect: bool, configured: bool, has_error: bool, empty: bool) -> &'static str {
    if has_error && empty {
        "Neutral"
    } else if has_danger {
        "Danger"
    } else if has_caution_or_intersect {
        "Caution"
    } else if configured {
        "Normal"
    } else {
        "Neutral"
    }
}

pub fn chip_label(
    loading: bool,
    configured: bool,
    has_error: bool,
    notice_count: i32,
    restricted_distance: Option<&str>,
    notice_distance: Option<&str>,
) -> String {
    if loading {
        return "NOTAMs updating...".to_string();
    }
    if !configured {
        return "NOTAMs not configured".to_string();
    }
    if has_error && notice_count == 0 {
        return "NOTAMs unavailable".to_string();
    }
    if has_error {
        return "NOTAMs stale • review".to_string();
    }
    if let Some(distance) = restricted_distance {
        return format!("NOTAMs: RESTRICTED {distance}");
    }
    if let Some(distance) = notice_distance {
        return format!("NOTAMs: NOTICE {distance}");
    }
    if notice_count > 0 {
        return format!("NOTAMs: {notice_count} nearby");
    }
    if configured {
        "No notices returned".to_string()
    } else {
        "NOTAMs not configured".to_string()
    }
}

pub fn infer_severity(
    title: &str,
    raw_text: &str,
    intersects_pilot_bubble: bool,
    horizontal_intersects: bool,
    vertically_intersects: Option<bool>,
) -> &'static str {
    let haystack = format!("{title} {raw_text}").to_ascii_uppercase();
    let restrictive = haystack.contains("TFR")
        || haystack.contains("RESTRICT")
        || haystack.contains("UAS")
        || haystack.contains("PROHIBITED");
    if intersects_pilot_bubble && restrictive {
        return "Danger";
    }
    if horizontal_intersects && vertically_intersects == Some(false) && restrictive {
        return "Caution";
    }
    if haystack.contains("TFR") || haystack.contains("RESTRICT") || haystack.contains("UAS") || haystack.contains("HAZARD") {
        return "Caution";
    }
    "Normal"
}

pub fn land_severity(waiting_for_location: bool, contains_restricted: bool, intersects: bool, has_error: bool) -> &'static str {
    if waiting_for_location {
        "Neutral"
    } else if contains_restricted {
        "Danger"
    } else if intersects {
        "Caution"
    } else if has_error {
        "Neutral"
    } else {
        "Normal"
    }
}

pub fn land_chip_label(
    loading: bool,
    waiting_for_location: bool,
    contains_restricted: bool,
    nearby_count: i32,
    has_error: bool,
) -> String {
    if loading {
        "Land rules updating…".to_string()
    } else if waiting_for_location {
        "Land rules pending".to_string()
    } else if contains_restricted {
        "Mapped land: verify rules".to_string()
    } else if nearby_count > 0 {
        format!("Land rules: {nearby_count} nearby")
    } else if has_error {
        "Land rules unavailable".to_string()
    } else {
        "No mapped protected land".to_string()
    }
}

pub fn airspace_status_label(loading: bool, has_error: bool, record_count: i32, containing: bool, nearby: bool) -> &'static str {
    if has_error && record_count > 0 {
        "Airspace stale • review"
    } else if loading {
        "Airspace updating..."
    } else if has_error && record_count == 0 {
        "Airspace unavailable"
    } else if containing {
        "containing"
    } else if nearby {
        "nearby"
    } else if record_count == 0 {
        "No facility grids returned"
    } else {
        "Facility grids: review"
    }
}

pub fn airspace_retry_delay_ms(failures_after: i32) -> i64 {
    let failures = failures_after.clamp(1, 5);
    2_000 * (1i64 << (failures - 1))
}

pub fn airspace_next_routine_refresh_after(success_at_ms: i64) -> i64 {
    success_at_ms + 20 * 60 * 1_000
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn stale_and_radius_match_android_policy() {
        assert!(!is_stale(1_000, 181_001, 1_800));
        assert!(!is_stale(1_000, 3_601_000, 1_800));
        assert!(is_stale(1_000, 3_601_001, 1_800));
        assert!(is_stale(1_000, 601_001, 30));
        assert!(!is_stale(0, 9_999_999, 30));
        assert!(keep_in_radius(false, Some(0.86), 1));
        assert!(!keep_in_radius(false, Some(1.0), 1));
        assert_eq!(chip_label(false, true, false, 0, None, None), "No notices returned");
        assert_eq!(land_chip_label(true, true, false, 0, false), "Land rules updating…");
        assert_eq!(airspace_retry_delay_ms(1), 2_000);
        assert_eq!(airspace_retry_delay_ms(3), 8_000);
    }
}
