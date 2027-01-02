//! Pre-flight readiness decisions. Android RC-32.

pub const GRACE_MS: i64 = 3_000;
pub const STEER_FRESH_S: f32 = 10.0;
pub const HEALTH_STALE_S: f32 = 150.0;
pub const BUILD_DESK: u16 = 0x0100;
pub const BUILD_SRC_REPORT: u16 = 0x0111;

#[derive(Clone, Debug, PartialEq)]
pub struct ReadinessInput {
    pub desk_ready: bool,
    pub paired: bool,
    pub paired_age_ms: i64,
    pub drone_build: Option<u16>,
    pub desk_build: Option<u16>,
    pub steer_age_s: Option<f32>,
    pub health_imu_ok: Option<bool>,
    pub health_imu_missing: bool,
    pub drone_health_age_s: Option<f32>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ReadinessOut {
    pub ready: bool,
    pub fails: Vec<String>,
}

pub fn evaluate(input: &ReadinessInput) -> ReadinessOut {
    let mut fails = Vec::new();
    if !input.desk_ready {
        fails.push("desk_link".into());
    }
    if input.desk_ready && !input.paired {
        fails.push("pod_pair".into());
    }
    let pod = input.desk_ready && input.paired;
    if pod {
        if let Some(build) = input.drone_build {
            if build < BUILD_SRC_REPORT {
                fails.push("firmware".into());
            }
        }
    }
    if let Some(desk) = input.desk_build {
        if desk < BUILD_DESK {
            fails.push("desk_firmware".into());
        }
    }
    let grace = pod && input.paired_age_ms < GRACE_MS && input.steer_age_s.is_none();
    if pod && !grace {
        let health_fresh = input
            .drone_health_age_s
            .map(|age| age <= HEALTH_STALE_S)
            .unwrap_or(false);
        if health_fresh && (input.health_imu_ok == Some(false) || input.health_imu_missing) {
            fails.push("imu_ok".into());
        }
        match input.steer_age_s {
            None => fails.push("link".into()),
            Some(age) if age > STEER_FRESH_S => fails.push("link".into()),
            Some(_) => {}
        }
    }
    ReadinessOut {
        ready: fails.is_empty(),
        fails,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn unpaired_ready_desk_fails_pair() {
        let out = evaluate(&ReadinessInput {
            desk_ready: true,
            paired: false,
            paired_age_ms: 0,
            drone_build: None,
            desk_build: Some(0x0120),
            steer_age_s: None,
            health_imu_ok: None,
            health_imu_missing: false,
            drone_health_age_s: None,
        });
        assert!(!out.ready);
        assert_eq!(out.fails, vec!["pod_pair".to_string()]);
    }
}
