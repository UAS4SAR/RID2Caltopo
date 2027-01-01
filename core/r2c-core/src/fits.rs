//! Provisional ray fit and the shared 100/110 m display gate.
//!
//! Ken's Stage 1 winners:
//! - center and axis from the iPad perpendicular fit `(cos θ, −sin θ)`
//! - size from Android's spread-and-baseline rule, clamped 30–700 m
//! - no provisional ellipse when `src_id == 0`
//! - display gate 100 m to appear, 110 m to stay

use crate::display_gate::estimate_display_allows;

pub const MIN_RAYS: f64 = 3.0;
pub const MIN_BASELINE_M: f64 = 50.0;
pub const MIN_SPREAD_DEG: f64 = 20.0;
pub const STEER_SIGMA_DEG: f64 = 10.0;
pub const DETECT2_RAY_FRACTION: f64 = 0.5;
pub const MAX_PROVISIONAL_MAJOR_M: f64 = 100.0;
pub const DROP_MS: i64 = 600_000;
const M_PER_DEG: f64 = 111_320.0;
const EARTH_RADIUS_M: f64 = 6_371_008.8;
const HEADING_SIGMA_DEG: f64 = 8.0;

#[derive(Clone, Debug)]
pub struct FitRay {
    pub lat: f64,
    pub lon: f64,
    pub bearing_deg: f64,
    pub t_ms: i64,
    pub sigma_deg: f64,
    pub detect2: bool,
}

impl FitRay {
    pub fn steer(lat: f64, lon: f64, bearing_deg: f64, t_ms: i64) -> Self {
        Self {
            lat,
            lon,
            bearing_deg,
            t_ms,
            sigma_deg: STEER_SIGMA_DEG,
            detect2: false,
        }
    }

    fn credit(&self) -> f64 {
        if self.detect2 {
            DETECT2_RAY_FRACTION
        } else {
            1.0
        }
    }
}

#[derive(Clone, Debug, PartialEq)]
pub struct ProvisionalFit {
    pub lat: f64,
    pub lon: f64,
    pub major_m: f64,
    pub minor_m: f64,
    pub axis_deg: f64,
    pub spread_deg: f64,
    pub rays: u32,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum FitPath {
    /// Shipping winner used when `core.btrx.fits` is on.
    Winner,
    /// Current Android intersect + size + latest-ray axis. Replay only.
    AndroidLegacy,
    /// Current iPad covariance size and 360°−gap spread. Replay only.
    IpadLegacy,
}

pub fn provisional_fit(
    src_id: u32,
    rays: &[FitRay],
    apex_lat: Option<f64>,
    apex_lon: Option<f64>,
    now_ms: i64,
    focused: bool,
) -> Option<ProvisionalFit> {
    fit_with_path(FitPath::Winner, src_id, rays, apex_lat, apex_lon, now_ms, focused)
}

pub fn fit_with_path(
    path: FitPath,
    src_id: u32,
    rays: &[FitRay],
    apex_lat: Option<f64>,
    apex_lon: Option<f64>,
    now_ms: i64,
    focused: bool,
) -> Option<ProvisionalFit> {
    if path == FitPath::Winner && src_id == 0 {
        return None;
    }
    if path == FitPath::AndroidLegacy && src_id == 0 {
        return None;
    }
    if rays.is_empty() {
        return None;
    }
    let credit: f64 = rays.iter().map(FitRay::credit).sum();
    if credit + 1e-9 < MIN_RAYS {
        return None;
    }
    let apex = rays.iter().max_by_key(|r| r.t_ms)?;
    let age = (now_ms - apex.t_ms).max(0);
    if !focused && age > DROP_MS {
        return None;
    }
    let baseline = max_baseline_m(rays);
    if baseline < MIN_BASELINE_M {
        return None;
    }
    let spread = match path {
        FitPath::IpadLegacy => ipad_spread(rays),
        _ => android_spread(rays),
    };
    if spread < MIN_SPREAD_DEG {
        return None;
    }

    let (lat, lon, axis_deg, mut major, mut minor) = match path {
        FitPath::AndroidLegacy => {
            let (lat, lon) = android_center(rays)?;
            let tightness = (spread / MIN_SPREAD_DEG) * (baseline / MIN_BASELINE_M);
            let inflate = sigma_inflate(rays);
            let major = ((480.0 / tightness) * inflate).clamp(30.0, 700.0);
            let minor = major * (MIN_SPREAD_DEG / spread).clamp(0.2, 1.0);
            (lat, lon, rays.last()?.bearing_deg, major, minor)
        }
        FitPath::IpadLegacy => {
            let solved = ipad_solve(rays)?;
            (solved.lat, solved.lon, solved.axis_deg, solved.major_m, solved.minor_m)
        }
        FitPath::Winner => {
            let solved = ipad_solve(rays)?;
            let tightness = (spread / MIN_SPREAD_DEG) * (baseline / MIN_BASELINE_M);
            let inflate = sigma_inflate(rays);
            let major = ((480.0 / tightness) * inflate).clamp(30.0, 700.0);
            let minor = major * (MIN_SPREAD_DEG / spread).clamp(0.2, 1.0);
            (solved.lat, solved.lon, solved.axis_deg, major, minor)
        }
    };

    let range = match (apex_lat, apex_lon) {
        (Some(alat), Some(alon)) => range_m(alat, alon, lat, lon),
        _ => range_m(apex.lat, apex.lon, lat, lon),
    };
    let floored = floor_axes(major, minor, range);
    major = floored.0;
    minor = floored.1;
    if major > MAX_PROVISIONAL_MAJOR_M {
        return None;
    }
    if !estimate_display_allows(major, false) {
        return None;
    }
    Some(ProvisionalFit {
        lat,
        lon,
        major_m: major,
        minor_m: minor,
        axis_deg: axis_deg,
        spread_deg: spread,
        rays: rays.len() as u32,
    })
}

struct Solved {
    lat: f64,
    lon: f64,
    axis_deg: f64,
    major_m: f64,
    minor_m: f64,
}

fn ipad_solve(rays: &[FitRay]) -> Option<Solved> {
    let lat0 = rays.iter().map(|r| r.lat).sum::<f64>() / rays.len() as f64;
    let lon0 = rays.iter().map(|r| r.lon).sum::<f64>() / rays.len() as f64;
    let m_per_deg_lon = M_PER_DEG * (lat0 * std::f64::consts::PI / 180.0).cos();
    if !m_per_deg_lon.is_finite() || m_per_deg_lon.abs() <= 1.0 {
        return None;
    }
    let mut a00 = 0.0;
    let mut a01 = 0.0;
    let mut a11 = 0.0;
    let mut b0 = 0.0;
    let mut b1 = 0.0;
    for r in rays {
        let sig = if r.sigma_deg > 0.0 { r.sigma_deg } else { 1.0 };
        let w = 1.0 / (sig * sig);
        let th = r.bearing_deg * std::f64::consts::PI / 180.0;
        let n_e = th.cos();
        let n_n = -th.sin();
        let e = (r.lon - lon0) * m_per_deg_lon;
        let n = (r.lat - lat0) * M_PER_DEG;
        let np = n_e * e + n_n * n;
        a00 += w * n_e * n_e;
        a01 += w * n_e * n_n;
        a11 += w * n_n * n_n;
        b0 += w * n_e * np;
        b1 += w * n_n * np;
    }
    let det = a00 * a11 - a01 * a01;
    if det.abs() <= 1e-8 {
        return None;
    }
    let e = (b0 * a11 - b1 * a01) / det;
    let n = (b1 * a00 - b0 * a01) / det;
    let spread = ipad_spread(rays);
    let sigma = 250.0 * (MIN_SPREAD_DEG / spread.max(MIN_SPREAD_DEG));
    let s2 = sigma * sigma;
    let m00 = s2 * a11 / det;
    let m01 = s2 * -a01 / det;
    let m11 = s2 * a00 / det;
    let tr = m00 + m11;
    let disc = (tr * tr / 4.0 - (m00 * m11 - m01 * m01)).max(0.0).sqrt();
    let major = (2.0 * (tr / 2.0 + disc).max(1.0).sqrt()).clamp(15.0, 2_000.0);
    let minor = (2.0 * (tr / 2.0 - disc).max(1.0).sqrt()).clamp(15.0, major);
    let axis = 0.5 * (2.0 * m01).atan2(m00 - m11) * 180.0 / std::f64::consts::PI;
    Some(Solved {
        lat: lat0 + n / M_PER_DEG,
        lon: lon0 + e / m_per_deg_lon,
        axis_deg: axis,
        major_m: major,
        minor_m: minor,
    })
}

fn android_center(rays: &[FitRay]) -> Option<(f64, f64)> {
    let lat0 = rays.iter().map(|r| r.lat).sum::<f64>() / rays.len() as f64;
    let lon0 = rays.iter().map(|r| r.lon).sum::<f64>() / rays.len() as f64;
    let mean_w = rays
        .iter()
        .map(|r| 1.0 / (r.sigma_deg * r.sigma_deg).max(1e-6))
        .sum::<f64>()
        / rays.len() as f64;
    let mut a00 = 0.0;
    let mut a01 = 0.0;
    let mut a11 = 0.0;
    let mut b0 = 0.0;
    let mut b1 = 0.0;
    for r in rays {
        let w = (1.0 / (r.sigma_deg * r.sigma_deg).max(1e-6)) / mean_w;
        let th = r.bearing_deg * std::f64::consts::PI / 180.0;
        let east_n = -th.sin();
        let north_n = th.cos();
        let north = (r.lat - lat0) * M_PER_DEG;
        let east = (r.lon - lon0) * M_PER_DEG * (lat0 * std::f64::consts::PI / 180.0).cos();
        a00 += w * east_n * east_n;
        a01 += w * east_n * north_n;
        a11 += w * north_n * north_n;
        let along = east_n * east + north_n * north;
        b0 += w * east_n * along;
        b1 += w * north_n * along;
    }
    let det = a00 * a11 - a01 * a01;
    if det.abs() < 1e-4 {
        return None;
    }
    let east = (b0 * a11 - a01 * b1) / det;
    let north = (a00 * b1 - a01 * b0) / det;
    let lat = lat0 + north / M_PER_DEG;
    let lon = lon0 + east / (M_PER_DEG * (lat0 * std::f64::consts::PI / 180.0).cos().max(0.2));
    Some((lat, lon))
}

pub fn android_spread(rays: &[FitRay]) -> f64 {
    let mut spread = 0.0;
    for i in 0..rays.len() {
        for j in i + 1..rays.len() {
            spread = f64::max(spread, angle_delta(rays[i].bearing_deg, rays[j].bearing_deg));
        }
    }
    spread
}

fn ipad_spread(rays: &[FitRay]) -> f64 {
    let mut a: Vec<f64> = rays
        .iter()
        .map(|r| {
            let mut m = r.bearing_deg % 360.0;
            if m < 0.0 {
                m += 360.0;
            }
            m
        })
        .collect();
    if a.len() < 2 {
        return 0.0;
    }
    a.sort_by(|x, y| x.partial_cmp(y).unwrap());
    let mut max_gap = 0.0;
    for i in 0..a.len() - 1 {
        max_gap = f64::max(max_gap, a[i + 1] - a[i]);
    }
    max_gap = f64::max(max_gap, a[0] + 360.0 - a[a.len() - 1]);
    360.0 - max_gap
}

fn sigma_inflate(rays: &[FitRay]) -> f64 {
    if rays.is_empty() {
        return 1.0;
    }
    let reference = 1.0 / (STEER_SIGMA_DEG * STEER_SIGMA_DEG);
    let mean = rays
        .iter()
        .map(|r| 1.0 / (r.sigma_deg * r.sigma_deg).max(1e-6))
        .sum::<f64>()
        / rays.len() as f64;
    (reference / mean).sqrt().max(1.0)
}

fn max_baseline_m(rays: &[FitRay]) -> f64 {
    let mut best = 0.0;
    for i in 0..rays.len() {
        for j in i + 1..rays.len() {
            best = f64::max(best, local_distance(rays[i].lat, rays[i].lon, rays[j].lat, rays[j].lon));
        }
    }
    best
}

fn local_distance(lat: f64, lon: f64, lat2: f64, lon2: f64) -> f64 {
    let north = (lat2 - lat) * M_PER_DEG;
    let east = (lon2 - lon) * M_PER_DEG * (lat * std::f64::consts::PI / 180.0).cos();
    east.hypot(north)
}

fn angle_delta(a: f64, b: f64) -> f64 {
    let mut d = (a - b).abs() % 360.0;
    if d > 180.0 {
        d = 360.0 - d;
    }
    d
}

pub fn range_m(apex_lat: f64, apex_lon: f64, fix_lat: f64, fix_lon: f64) -> Option<f64> {
    if !apex_lat.is_finite() || !apex_lon.is_finite() || !fix_lat.is_finite() || !fix_lon.is_finite() {
        return None;
    }
    let lat1 = apex_lat.to_radians();
    let lat2 = fix_lat.to_radians();
    let d_lat = lat2 - lat1;
    let d_lon = (fix_lon - apex_lon).to_radians();
    let h = (d_lat / 2.0).sin().powi(2) + lat1.cos() * lat2.cos() * (d_lon / 2.0).sin().powi(2);
    let distance = EARTH_RADIUS_M * 2.0 * h.sqrt().atan2((1.0 - h).max(0.0).sqrt());
    distance.is_finite().then_some(distance)
}

fn floor_axes(major: f64, minor: f64, range: Option<f64>) -> (f64, f64) {
    let Some(range) = range.filter(|r| r.is_finite()) else {
        return (major, minor);
    };
    let floor = range * HEADING_SIGMA_DEG.to_radians().tan();
    let mut major = major.max(floor);
    let minor = minor.max(floor);
    if major < minor {
        major = minor;
    }
    (major, minor)
}

pub fn meters_between(lat: f64, lon: f64, lat2: f64, lon2: f64) -> f64 {
    range_m(lat, lon, lat2, lon2).unwrap_or(f64::INFINITY)
}

/// Rays from a circle around `target`, each aimed at the target.
pub fn perfect_rays(target_lat: f64, target_lon: f64, radius_m: f64, count: usize, step_deg: f64) -> Vec<FitRay> {
    (0..count)
        .map(|i| {
            let phi = i as f64 * step_deg;
            let east = radius_m * (phi.to_radians()).sin();
            let north = radius_m * (phi.to_radians()).cos();
            let lat = target_lat + north / M_PER_DEG;
            let lon = target_lon + east / (M_PER_DEG * target_lat.to_radians().cos());
            let bearing = ((phi + 180.0) % 360.0 + 360.0) % 360.0;
            FitRay::steer(lat, lon, bearing, i as i64 * 1_000)
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn perfect_bearings_land_on_target() {
        let rays = perfect_rays(39.15, -121.13, 200.0, 3, 40.0);
        let fit = provisional_fit(60811, &rays, None, None, 3_000, true).expect("fit");
        let err = meters_between(fit.lat, fit.lon, 39.15, -121.13);
        assert!(err < 1.0, "winner missed target by {err} m");
    }

    #[test]
    fn android_legacy_misses_perfect_target() {
        let rays = perfect_rays(39.15, -121.13, 200.0, 3, 40.0);
        let fit = fit_with_path(FitPath::AndroidLegacy, 60811, &rays, None, None, 3_000, true).expect("legacy");
        let err = meters_between(fit.lat, fit.lon, 39.15, -121.13);
        assert!(err > 5.0, "legacy Android center should miss, err={err}");
    }

    #[test]
    fn src_id_zero_has_no_winner_ellipse() {
        let rays = perfect_rays(39.15, -121.13, 200.0, 3, 40.0);
        assert!(provisional_fit(0, &rays, None, None, 3_000, true).is_none());
    }

    #[test]
    fn size_stays_inside_android_clamp_and_display_gate() {
        let rays = perfect_rays(39.15, -121.13, 40.0, 8, 45.0);
        let fit = provisional_fit(7, &rays, None, None, 8_000, false).expect("fit");
        assert!(fit.major_m >= 30.0 && fit.major_m <= 100.0);
        assert!(fit.minor_m <= fit.major_m);
    }
}
