//! Pinpoint arrow, bars, turn, and temporary mute slots. Android behavior.

pub const AHEAD_DEADBAND_DB: f64 = 1.5;
pub const BARS_LO_DBM: f64 = -100.0;
pub const BARS_HI_DBM: f64 = -40.0;
pub const BAR_COUNT: i32 = 10;
pub const TURN_DEADBAND_DPS: f64 = 3.0;
pub const TURN_MIN_DT_S: f64 = 0.5;

pub fn arrow_of(delta: Option<f64>) -> &'static str {
    match delta {
        None => "UNKNOWN",
        Some(d) if d >= AHEAD_DEADBAND_DB => "LEFT",
        Some(d) if d <= -AHEAD_DEADBAND_DB => "RIGHT",
        Some(_) => "AHEAD",
    }
}

pub fn bars_of(best: Option<f64>) -> i32 {
    let Some(best) = best else { return 0 };
    let raw = (best - BARS_LO_DBM) / (BARS_HI_DBM - BARS_LO_DBM) * f64::from(BAR_COUNT);
    raw.round().clamp(0.0, f64::from(BAR_COUNT)) as i32
}

pub fn unwrap_tenths(oldest: i32, newest: i32) -> i32 {
    let mut d = newest - oldest;
    if d > 1800 {
        d -= 3600;
    }
    if d <= -1800 {
        d += 3600;
    }
    d
}

pub fn turn_of(oldest_yaw_x10: Option<i32>, newest_yaw_x10: Option<i32>, newest_ok: bool, dt_s: f64, samples: u32) -> &'static str {
    if !newest_ok || samples < 2 || dt_s < TURN_MIN_DT_S {
        return "UNKNOWN";
    }
    let (Some(old), Some(new)) = (oldest_yaw_x10, newest_yaw_x10) else {
        return "UNKNOWN";
    };
    let rate = (f64::from(unwrap_tenths(old, new)) / 10.0) / dt_s;
    if rate >= TURN_DEADBAND_DPS {
        "RIGHT"
    } else if rate <= -TURN_DEADBAND_DPS {
        "LEFT"
    } else {
        "STEADY"
    }
}

/// Pinpoint temp slots: loudest first, then first heard, then src id. Fills only free slots.
pub fn temp_slots(candidates: &[(i32, Option<i32>, i64)], free: u32) -> Vec<i32> {
    let mut ranked = candidates.to_vec();
    ranked.sort_by(|a, b| {
        let ar = a.1.unwrap_or(i32::MIN);
        let br = b.1.unwrap_or(i32::MIN);
        br.cmp(&ar).then(a.2.cmp(&b.2)).then(a.0.cmp(&b.0))
    });
    ranked.into_iter().take(free as usize).map(|c| c.0).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn arrow_deadband_and_bars() {
        assert_eq!(arrow_of(Some(10.0)), "LEFT");
        assert_eq!(arrow_of(Some(1.5)), "LEFT");
        assert_eq!(arrow_of(Some(1.0)), "AHEAD");
        assert_eq!(arrow_of(Some(-10.0)), "RIGHT");
        assert_eq!(arrow_of(None), "UNKNOWN");
        assert_eq!(bars_of(None), 0);
        assert_eq!(bars_of(Some(-70.0)), 5);
        assert_eq!(bars_of(Some(-40.0)), 10);
    }

    #[test]
    fn temp_slots_keep_loudest() {
        let got = temp_slots(&[(1, Some(-80), 1), (2, Some(-40), 2), (3, Some(-60), 3)], 2);
        assert_eq!(got, vec![2, 3]);
    }
}
