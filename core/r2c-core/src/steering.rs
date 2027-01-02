//! Steering hint decisions. Android thresholds.

pub const SIDE_ENTER_DB: f64 = 3.0;
pub const SIDE_EXIT_DB: f64 = 2.0;
pub const SIDE_STRONG_DB: f64 = 6.0;
pub const HARD_DB: f64 = 8.0;
pub const ROLL_DB_PER_DEG: f64 = 0.2;
pub const LENGTH_NEAR_DBM: f64 = -50.0;
pub const LENGTH_FAR_DBM: f64 = -100.0;
pub const LENGTH_ALPHA: f64 = 0.3;
pub const LENGTH_SLEW_PER_S: f64 = 0.1;

pub fn delta_db(rssi_port: i32, rssi_stbd: i32, roll_correction: bool, imu_ok: bool, roll_x2: i32) -> f64 {
    let raw = f64::from(rssi_port - rssi_stbd);
    if roll_correction && imu_ok {
        raw + ROLL_DB_PER_DEG * (f64::from(roll_x2) / 2.0)
    } else {
        raw
    }
}

pub fn side_candidate(delta: f64, current: Option<&str>) -> &'static str {
    if delta >= SIDE_ENTER_DB {
        "LEFT"
    } else if delta <= -SIDE_ENTER_DB {
        "RIGHT"
    } else if delta.abs() < SIDE_EXIT_DB {
        "STRAIGHT"
    } else {
        match current {
            Some("LEFT") => "LEFT",
            Some("RIGHT") => "RIGHT",
            _ => "STRAIGHT",
        }
    }
}

pub fn side_strong(delta: f64) -> bool {
    delta.abs() >= SIDE_STRONG_DB
}

pub fn side_hard(delta: f64) -> bool {
    delta.abs() >= HARD_DB
}

pub fn length_for(sum_dbm: f64) -> f64 {
    ((LENGTH_NEAR_DBM - sum_dbm) / (LENGTH_NEAR_DBM - LENGTH_FAR_DBM)).clamp(0.0, 1.0)
}

pub fn smooth_length(previous: Option<f64>, target: f64, dt_s: f64) -> f64 {
    let Some(previous) = previous else { return target };
    let step = (LENGTH_ALPHA * (target - previous)).clamp(-LENGTH_SLEW_PER_S * dt_s, LENGTH_SLEW_PER_S * dt_s);
    (previous + step).clamp(0.0, 1.0)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn side_hysteresis_and_length() {
        assert_eq!(side_candidate(3.0, None), "LEFT");
        assert_eq!(side_candidate(-3.0, None), "RIGHT");
        assert_eq!(side_candidate(2.5, Some("LEFT")), "LEFT");
        assert_eq!(side_candidate(1.5, Some("LEFT")), "STRAIGHT");
        assert!((length_for(-50.0) - 0.0).abs() < 1e-9);
        assert!((length_for(-100.0) - 1.0).abs() < 1e-9);
        assert!((delta_db(-50, -60, false, true, 20) - 10.0).abs() < 1e-9);
    }
}
