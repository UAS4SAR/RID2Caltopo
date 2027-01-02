//! Stage 2 searcher rules.
//!
//! Gap 4 winner: classification carries across confirmed address-rotation links.
//! Gap 5 winner: exclude this tablet's drone-track folder by ID and any title
//! that starts with "Drone Tracks".
//! Other differences take Android behavior. Fused fixes use the Stage 1 winner fit.

use crate::fits::{provisional_fit, FitRay, ProvisionalFit};

pub const DIGEST_GAP_MS: i64 = 5_000;
pub const LOB_TTL_MS: i64 = 30_000;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Tier {
    T1Priority = 1,
    T2Possible = 2,
    T3Likely = 3,
}

pub fn drone_folder_title(title: &str) -> bool {
    title.trim().to_ascii_lowercase().starts_with("drone tracks")
}

/// Winner folder rule. `r2c_prop` still marks an app drone feature.
pub fn is_drone_feature(has_r2c_prop: bool, folder_id: &str, folder_title: &str, own_folder_id: Option<&str>) -> bool {
    if has_r2c_prop {
        return true;
    }
    if let Some(own) = own_folder_id {
        if !own.is_empty() && folder_id == own {
            return true;
        }
    }
    drone_folder_title(folder_title)
}

/// Android legacy: own folder id, or the exact title "Drone Tracks".
pub fn is_drone_feature_android_legacy(
    has_r2c_prop: bool,
    folder_id: &str,
    folder_title: &str,
    own_folder_id: Option<&str>,
) -> bool {
    if has_r2c_prop {
        return true;
    }
    if let Some(own) = own_folder_id {
        if !own.is_empty() && folder_id == own {
            return true;
        }
    }
    folder_title.eq_ignore_ascii_case("Drone Tracks")
}

/// iPad legacy: exact title "Drone Tracks" only.
pub fn is_drone_feature_ipad_legacy(has_r2c_prop: bool, folder_title: &str) -> bool {
    has_r2c_prop || folder_title.eq_ignore_ascii_case("Drone Tracks")
}

#[derive(Clone, Debug)]
pub struct CarryIn {
    pub src_id: i32,
    pub tier: Tier,
    pub override_subject: bool,
}

/// Carry the predecessor tier onto `new_src` when the confirmed link is present.
/// Without rotation links, the new source keeps `fresh_tier` (iPad legacy).
pub fn carry_rotation(
    new_src: i32,
    fresh_tier: Tier,
    links: &[(i32, i32)],
    previous: &[CarryIn],
) -> Tier {
    if new_src == 0 {
        return fresh_tier;
    }
    for (new_id, old_id) in links {
        if *new_id != new_src || *old_id == 0 || *old_id == *new_id {
            continue;
        }
        if let Some(old) = previous.iter().find(|p| p.src_id == *old_id) {
            return if old.override_subject {
                Tier::T1Priority
            } else {
                old.tier
            };
        }
    }
    fresh_tier
}

pub fn classify_simple(launch: bool, airborne: bool, peer_own: bool, carried: Option<Tier>) -> Tier {
    if let Some(Tier::T3Likely) = carried {
        return Tier::T3Likely;
    }
    if launch && airborne {
        return Tier::T3Likely;
    }
    if peer_own {
        return Tier::T3Likely;
    }
    carried.unwrap_or(Tier::T1Priority)
}

pub fn lob_eligible(src_id: i32, excluded: bool, tier: Option<Tier>, ray_age_ms: i64, half_width_deg: f64, reports: i32, ambiguous: bool) -> bool {
    if excluded || src_id == 0 || ambiguous {
        return false;
    }
    if tier == Some(Tier::T3Likely) {
        return false;
    }
    if ray_age_ms > 5_000 || half_width_deg > 25.0 {
        return false;
    }
    reports >= 3
}

pub fn digest_due(now_ms: i64, last_digest_ms: i64, force_full: bool) -> bool {
    force_full || last_digest_ms == 0 || now_ms - last_digest_ms >= DIGEST_GAP_MS
}

/// Multi-drone fuse using the Stage 1 winner fit.
pub fn fuse_winner(src_id: u32, rays: &[FitRay], now_ms: i64) -> Option<ProvisionalFit> {
    if src_id == 0 {
        return None;
    }
    provisional_fit(src_id, rays, None, None, now_ms, true)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::fits::{meters_between, perfect_rays};

    #[test]
    fn folder_winner_matches_id_and_prefixed_titles() {
        assert!(is_drone_feature(false, "drone-folder", "Team", Some("drone-folder")));
        assert!(is_drone_feature(false, "other", "Drone Tracks 25Dec", None));
        assert!(is_drone_feature(false, "other", "Drone Tracks 2", None));
        assert!(!is_drone_feature(false, "other", "Team 3", None));
        assert!(!is_drone_feature_android_legacy(false, "other", "Drone Tracks 2", None));
        assert!(!is_drone_feature_ipad_legacy(false, "Drone Tracks 2"));
        assert!(!is_drone_feature_ipad_legacy(false, "Team"));
    }

    #[test]
    fn confirmed_rotation_carries_tier() {
        let previous = [CarryIn {
            src_id: 10,
            tier: Tier::T3Likely,
            override_subject: false,
        }];
        let carried = carry_rotation(11, Tier::T1Priority, &[(11, 10)], &previous);
        assert_eq!(carried, Tier::T3Likely);
        let ipad_legacy = carry_rotation(11, Tier::T1Priority, &[], &previous);
        assert_eq!(ipad_legacy, Tier::T1Priority);
    }

    #[test]
    fn fused_fix_uses_winner_and_lands_on_target() {
        let rays = perfect_rays(39.15, -121.13, 200.0, 3, 40.0);
        let fit = fuse_winner(60811, &rays, 3_000).expect("fuse");
        let err = meters_between(fit.lat, fit.lon, 39.15, -121.13);
        assert!(err < 1.0, "fused winner missed by {err}");
        assert!(fuse_winner(0, &rays, 3_000).is_none());
    }
}
