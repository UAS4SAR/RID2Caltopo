//! Map coverage gate, cell index, pixels per foot, and legend scale. Android math.

pub const EARTH_RADIUS_M: f64 = 6_378_137.0;
pub const DEFAULT_PITCH_GATE_DEG: f64 = -20.0;
pub const DEFAULT_VIEW_DEPTH: f64 = 0.75;
pub const MIN_VIEW_DEPTH: f64 = 0.25;
pub const MAX_VIEW_DEPTH: f64 = 1.0;
pub const MAX_CELL_PX: i32 = 32;
pub const TARGET_GRID_PX: i32 = 2048;

pub fn clamp_view_depth(v: f64) -> f64 {
    if !v.is_finite() {
        DEFAULT_VIEW_DEPTH
    } else {
        v.clamp(MIN_VIEW_DEPTH, MAX_VIEW_DEPTH)
    }
}

pub fn view_depth_image_y(depth: f64) -> f64 {
    -1.0 + 2.0 * clamp_view_depth(depth)
}

/// Returns PAINT, DISABLED, NO_SEI, PITCH_ABOVE_GATE, INVALID_HEIGHT, or INVALID_SAMPLE.
#[allow(clippy::too_many_arguments)]
pub fn gate(
    enabled: bool,
    has_sei: bool,
    lat: f64,
    lon: f64,
    heading: f64,
    pitch: f64,
    hfov: f64,
    agl: Option<f64>,
    pitch_gate: f64,
) -> &'static str {
    if !enabled {
        return "DISABLED";
    }
    if !has_sei {
        return "NO_SEI";
    }
    if !lat.is_finite() || !lon.is_finite() || !heading.is_finite() || !pitch.is_finite() || !(hfov > 0.0 && hfov < 180.0)
    {
        return "INVALID_SAMPLE";
    }
    match agl {
        Some(h) if h.is_finite() && h > 0.0 => {}
        _ => return "INVALID_HEIGHT",
    }
    if pitch > pitch_gate {
        "PITCH_ABOVE_GATE"
    } else {
        "PAINT"
    }
}

pub fn local_xy(lat: f64, lon: f64, origin_lat: f64, origin_lon: f64) -> (f64, f64) {
    let rad = std::f64::consts::PI / 180.0;
    let x = (lon - origin_lon) * rad * EARTH_RADIUS_M * (origin_lat * rad).cos();
    let y = (lat - origin_lat) * rad * EARTH_RADIUS_M;
    (x, y)
}

pub fn cell_index(lat: f64, lon: f64, origin_lat: f64, origin_lon: f64, cell_m: f64) -> (i32, i32) {
    let (x, y) = local_xy(lat, lon, origin_lat, origin_lon);
    ((x / cell_m).floor() as i32, (y / cell_m).floor() as i32)
}

pub fn pixels_per_foot(slant_m: f64, hfov_deg: f64, image_width_px: f64) -> f64 {
    let width_m = 2.0 * slant_m * (hfov_deg * std::f64::consts::PI / 360.0).tan();
    if width_m <= 0.0 || image_width_px <= 0.0 {
        0.0
    } else {
        image_width_px / width_m * 0.3048
    }
}

pub fn sector_for_heading(h: f64) -> i32 {
    let n = (h % 360.0 + 360.0) % 360.0;
    ((n / 22.5) as i32) % 16
}

pub fn choose_cell_px(grid_w: i32, grid_h: i32, max_dim: i32) -> i32 {
    let mut k = 1;
    let largest = grid_w.max(grid_h);
    while k < MAX_CELL_PX && largest * (k + 1) <= TARGET_GRID_PX {
        k += 1;
    }
    while k > 1 && (grid_w * k > max_dim || grid_h * k > max_dim) {
        k -= 1;
    }
    k
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn gate_and_cell_and_legend() {
        assert_eq!(
            gate(true, true, 39.0, -121.0, 10.0, -30.0, 70.0, Some(40.0), -20.0),
            "PAINT"
        );
        assert_eq!(
            gate(true, false, 39.0, -121.0, 10.0, -30.0, 70.0, Some(40.0), -20.0),
            "NO_SEI"
        );
        assert_eq!(
            gate(true, true, 39.0, -121.0, 10.0, -10.0, 70.0, Some(40.0), -20.0),
            "PITCH_ABOVE_GATE"
        );
        let (ix, iy) = cell_index(39.0, -121.0, 39.0, -121.0, 5.0);
        assert_eq!((ix, iy), (0, 0));
        assert!(pixels_per_foot(50.0, 70.0, 1920.0) > 0.0);
        assert_eq!(sector_for_heading(0.0), 0);
        assert_eq!(sector_for_heading(22.5), 1);
        assert!(choose_cell_px(10, 10, 2048) >= 1);
        assert!((clamp_view_depth(0.1) - 0.25).abs() < 1e-9);
    }
}
