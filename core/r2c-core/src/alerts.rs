//! Alert-bell threshold colors. Android and Apple already share these rules.

pub const APPROACH_RATIO: f64 = 0.80;
pub const ALTITUDE_LIMIT_FT: f64 = 200.0;
pub const DISTANCE_LIMIT_FT: f64 = 5280.0;
pub const WIFI_WEAK_PERCENT: i32 = 60;
pub const BRIDGE_LOSS_SECONDS: f64 = 32.0;

pub fn altitude_color(agl_ft: Option<f64>, limit_ft: f64) -> &'static str {
    approach_color(agl_ft, limit_ft)
}

pub fn distance_color(range_ft: Option<f64>, limit_ft: f64) -> &'static str {
    approach_color(range_ft, limit_ft)
}

fn approach_color(value: Option<f64>, limit: f64) -> &'static str {
    let Some(value) = value.filter(|v| v.is_finite()) else {
        return "white";
    };
    if limit <= 0.0 {
        return "white";
    }
    if value >= limit {
        "red"
    } else if value >= limit * APPROACH_RATIO {
        "orange"
    } else {
        "white"
    }
}

pub fn proximity_color(separation_ft: Option<f64>, threshold_ft: f64, actively_alerting: bool) -> &'static str {
    if actively_alerting {
        return "red";
    }
    let Some(separation) = separation_ft.filter(|v| v.is_finite()) else {
        return "white";
    };
    if threshold_ft <= 0.0 {
        return "white";
    }
    if separation <= threshold_ft * (1.0 / APPROACH_RATIO) {
        "orange"
    } else {
        "white"
    }
}

pub fn proximity_alarm_announced(active_id: Option<i64>, announced_id: Option<i64>, suspended: bool) -> bool {
    !suspended && active_id.is_some() && announced_id == active_id
}

pub fn wifi_color(signal_percent: Option<i32>, weak_threshold_percent: i32) -> &'static str {
    let Some(signal) = signal_percent else {
        return "white";
    };
    let clamped = signal.clamp(0, 100);
    if clamped < weak_threshold_percent {
        return "red";
    }
    let approach_ceiling = (weak_threshold_percent as f64 / APPROACH_RATIO).ceil() as i32;
    if clamped < approach_ceiling {
        "orange"
    } else {
        "white"
    }
}

pub fn bridge_color(seconds_since_last_ping: Option<f64>, monitoring_active: bool, loss_threshold_seconds: f64) -> &'static str {
    if !monitoring_active || loss_threshold_seconds <= 0.0 {
        return "white";
    }
    let age = seconds_since_last_ping.unwrap_or(f64::INFINITY);
    if age >= loss_threshold_seconds {
        "red"
    } else if age >= loss_threshold_seconds * APPROACH_RATIO {
        "orange"
    } else {
        "white"
    }
}

pub fn drone_signal_loss_color(is_alerting: bool) -> &'static str {
    if is_alerting { "red" } else { "white" }
}

pub fn video_color(pending_request: bool) -> &'static str {
    if pending_request { "red" } else { "white" }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn bell_thresholds_match_shared_policy() {
        assert_eq!(altitude_color(Some(160.0), 200.0), "orange");
        assert_eq!(altitude_color(Some(200.0), 200.0), "red");
        assert_eq!(distance_color(Some(4224.0), 5280.0), "orange");
        assert_eq!(proximity_color(Some(100.0), 100.0, false), "orange");
        assert_eq!(proximity_color(Some(10.0), 100.0, true), "red");
        assert_eq!(wifi_color(Some(59), 60), "red");
        assert_eq!(wifi_color(Some(60), 60), "orange");
        assert_eq!(wifi_color(Some(75), 60), "white");
        assert_eq!(bridge_color(Some(25.6), true, 32.0), "orange");
        assert_eq!(bridge_color(Some(32.0), true, 32.0), "red");
        assert!(proximity_alarm_announced(Some(7), Some(7), false));
        assert!(!proximity_alarm_announced(Some(7), Some(7), true));
    }
}
