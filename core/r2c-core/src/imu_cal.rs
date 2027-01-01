//! IMU calibration start gates. Android BtrxImuCal.

pub const STBD_COUNTDOWN_MS: i64 = 3_000;

pub fn can_start(busy: bool, compass_blocks: bool) -> bool {
    !busy && !compass_blocks
}

pub fn can_start_starboard(busy: bool, compass_blocks: bool, stbd_ready: bool, failed_with_level: bool) -> bool {
    !busy && !compass_blocks && (stbd_ready || failed_with_level)
}

pub fn countdown_s(now_ms: i64, end_ms: i64) -> i32 {
    (((end_ms - now_ms + 999) / 1000).max(0)) as i32
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn start_gates() {
        assert!(can_start(false, false));
        assert!(!can_start(true, false));
        assert!(can_start_starboard(false, false, true, false));
        assert!(!can_start_starboard(false, false, false, false));
        assert_eq!(countdown_s(0, 3_000), 3);
        assert_eq!(countdown_s(2_001, 3_000), 1);
    }
}
