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

pub const MAX_MERCATOR_LAT: f64 = 85.05112878;
pub const EXPORT_MIN_RATIO: f64 = 1.0;
pub const SINGLE_DIRECTION_ALPHA: f64 = 0.27;
pub const DEFAULT_ALPHA: f64 = 0.45;
pub const MIN_SHADING_ALPHA: f64 = 0.30;
const FLOOR_RATIO: f64 = 0.25;
const RED_BELOW: f64 = 0.45;
const ORANGE_BELOW: f64 = 0.675;
const GREEN_FROM: f64 = 0.88;
const MIN_SCORED_DWELL_S: f64 = 0.2;
const FULL_RES_POD: f64 = 0.90;
const DEFAULT_MIN_DWELL_S: f64 = 1.5;
const MIN_MIN_DWELL_S: f64 = 0.5;
const MAX_MIN_DWELL_S: f64 = 5.0;

#[derive(Clone, Debug)]
pub struct CoveragePass {
    pub px_per_foot: f64,
    pub dwell_ms: Option<f64>,
}

#[derive(Clone, Debug, PartialEq)]
pub struct CellShade {
    pub shaded: bool,
    pub ratio: f64,
    pub r: u8,
    pub g: u8,
    pub b: u8,
    pub a: u8,
}

pub fn lon_to_merc_x(lon_deg: f64) -> f64 {
    EARTH_RADIUS_M * lon_deg.to_radians()
}

pub fn lat_to_merc_y(lat_deg: f64) -> f64 {
    let clamped = lat_deg.clamp(-MAX_MERCATOR_LAT, MAX_MERCATOR_LAT);
    EARTH_RADIUS_M * (std::f64::consts::PI / 4.0 + clamped.to_radians() / 2.0).tan().ln()
}

pub fn clamp_min_dwell(v: f64) -> f64 {
    if !v.is_finite() {
        DEFAULT_MIN_DWELL_S
    } else {
        v.clamp(MIN_MIN_DWELL_S, MAX_MIN_DWELL_S)
    }
}

fn not_greater(value: f64, bound: f64) -> bool {
    !matches!(value.partial_cmp(&bound), Some(std::cmp::Ordering::Greater))
}

fn pass_pod(px_per_foot: f64, target: f64) -> f64 {
    if not_greater(target, 0.0) || not_greater(px_per_foot, 0.0) {
        return 0.0;
    }
    let r = px_per_foot / target;
    if r < FLOOR_RATIO {
        0.0
    } else {
        (0.90 * r).min(0.95)
    }
}

fn dwell_pass_pod(px_per_foot: f64, target: f64, dwell_ms: Option<f64>, min_dwell_seconds: f64) -> f64 {
    let res = pass_pod(px_per_foot, target);
    let Some(dwell_ms) = dwell_ms else {
        return res;
    };
    let d = dwell_ms / 1000.0;
    if !matches!(
        d.partial_cmp(&MIN_SCORED_DWELL_S),
        Some(std::cmp::Ordering::Greater | std::cmp::Ordering::Equal)
    ) {
        return 0.0;
    }
    let md = clamp_min_dwell(min_dwell_seconds);
    if d >= md {
        return res;
    }
    if not_greater(res, 0.0) {
        return 0.0;
    }
    let res_frac = (res / FULL_RES_POD).min(1.0);
    let cut = MIN_SCORED_DWELL_S.max(md / 3.0);
    if d < cut {
        return res.min(ORANGE_BELOW - 1e-6) * res_frac;
    }
    let t = if md > cut { (d - cut) / (md - cut) } else { 1.0 };
    let yellow = ORANGE_BELOW + t * (GREEN_FROM - ORANGE_BELOW);
    res.min(yellow * res_frac)
}

fn cumulative_dwell(passes: &[CoveragePass], target: f64, min_dwell_seconds: f64) -> f64 {
    let mut miss = 1.0;
    for pass in passes {
        miss *= 1.0 - dwell_pass_pod(pass.px_per_foot, target, pass.dwell_ms, min_dwell_seconds);
    }
    1.0 - miss
}

fn dwell_unscored(passes: &[CoveragePass]) -> bool {
    !passes.is_empty()
        && passes
            .iter()
            .all(|p| p.dwell_ms.is_some_and(|d| d / 1000.0 < MIN_SCORED_DWELL_S))
}

fn qualifying_dwell_seconds(passes: &[CoveragePass], min_dwell_seconds: f64) -> f64 {
    let md = clamp_min_dwell(min_dwell_seconds);
    let mut sum = 0.0;
    for pass in passes {
        match pass.dwell_ms {
            None => sum += md,
            Some(d) if d / 1000.0 >= MIN_SCORED_DWELL_S => sum += d / 1000.0,
            Some(_) => {}
        }
    }
    sum
}

fn green_depth(pod: f64, passes: &[CoveragePass], min_dwell_seconds: f64) -> f64 {
    if !matches!(pod.partial_cmp(&GREEN_FROM), Some(std::cmp::Ordering::Greater | std::cmp::Ordering::Equal)) {
        return 0.0;
    }
    if passes.iter().all(|p| p.dwell_ms.is_none()) {
        return 0.0;
    }
    let md = clamp_min_dwell(min_dwell_seconds);
    ((qualifying_dwell_seconds(passes, md) - md) / md).clamp(0.0, 1.0)
}

fn color_ratio(pod: f64) -> f64 {
    if not_greater(pod, 0.0) {
        0.0
    } else if pod < RED_BELOW {
        pod / RED_BELOW * 0.5
    } else if pod < ORANGE_BELOW {
        0.5 + (pod - RED_BELOW) / (ORANGE_BELOW - RED_BELOW) * 0.25
    } else if pod < GREEN_FROM {
        0.75 + (pod - ORANGE_BELOW) / (GREEN_FROM - ORANGE_BELOW) * 0.25
    } else {
        1.0 + (pod - GREEN_FROM)
    }
}

fn color_rgba(ratio: f64, alpha: f64, green_depth: f64) -> (f64, f64, f64, f64) {
    if not_greater(ratio, 0.0) {
        return (0.0, 0.0, 0.0, 0.0);
    }
    let t = ratio.min(1.0);
    let mut r = if t < 0.5 { 1.0 } else { 1.0 - (t - 0.5) * 2.0 * 0.8 };
    let mut g = if t < 0.5 { t * 2.0 * 0.85 } else { 0.85 };
    let mut b = 0.1;
    let mut a = alpha;
    if t >= 1.0 && green_depth > 0.0 {
        let d = green_depth.min(1.0);
        r += (0.0 - r) * d;
        g += (0.36 - g) * d;
        b += (0.06 - b) * d;
        a = (alpha + 0.25 * d).min(1.0);
    }
    (r, g, b, a)
}

fn channel(v: f64) -> u8 {
    (v * 255.0) as i32 as u8
}

/// Archive shading for one coverage cell. Android math.
#[allow(clippy::too_many_arguments)]
pub fn cell_shade(
    visible_ppf: f64,
    ir_ppf: f64,
    required_ppf: f64,
    required_ir_ppf: f64,
    min_dwell_seconds: f64,
    bidirectional: bool,
    bidirectional_covered: bool,
    passes: &[CoveragePass],
) -> CellShade {
    let v_ratio = if required_ppf > 0.0 {
        visible_ppf / required_ppf
    } else {
        0.0
    };
    let ir_ratio = if required_ir_ppf > 0.0 {
        ir_ppf / required_ir_ppf
    } else {
        0.0
    };
    if not_greater(v_ratio.max(ir_ratio), 0.0) {
        return CellShade {
            shaded: false,
            ratio: 0.0,
            r: 0,
            g: 0,
            b: 0,
            a: 0,
        };
    }
    let pod = {
        let visible = if visible_ppf > 0.0 {
            cumulative_dwell(passes, required_ppf, min_dwell_seconds)
        } else {
            0.0
        };
        let ir = if ir_ppf > 0.0 {
            cumulative_dwell(passes, required_ir_ppf, min_dwell_seconds)
        } else {
            0.0
        };
        visible.max(ir)
    };
    let scored = color_ratio(pod);
    if not_greater(scored, 0.0) && dwell_unscored(passes) {
        return CellShade {
            shaded: false,
            ratio: 0.0,
            r: 0,
            g: 0,
            b: 0,
            a: 0,
        };
    }
    let ratio = if !not_greater(scored, 0.0) { scored } else { 0.01 };
    let depth = green_depth(pod, passes, min_dwell_seconds);
    let max_alpha = if bidirectional && !bidirectional_covered {
        SINGLE_DIRECTION_ALPHA
    } else {
        DEFAULT_ALPHA
    };
    let min_alpha = MIN_SHADING_ALPHA.min(max_alpha);
    let alpha = min_alpha + (max_alpha - min_alpha) * ratio.min(1.0);
    let (r, g, b, a) = color_rgba(ratio, alpha, depth);
    CellShade {
        shaded: true,
        ratio,
        r: channel(r),
        g: channel(g),
        b: channel(b),
        a: channel(a),
    }
}

fn num(v: f64) -> String {
    if v == v.round() {
        format!("{}", v as i64)
    } else {
        format!("{v:.1}")
    }
}

pub fn cell_size_text(meters: f64, imperial: bool) -> String {
    let v = if imperial { meters / 0.3048 } else { meters };
    format!("{} {}", v.round() as i64, if imperial { "ft" } else { "m" })
}

pub fn sensor_target_text(mode: &str, target_name: &str, px_per_foot: f64, imperial: bool) -> String {
    let display = if imperial {
        px_per_foot
    } else {
        px_per_foot * 3.28084
    };
    let unit = if imperial { "px/ft" } else { "px/m" };
    format!(
        "Sensor: {mode} - Target: {target_name} ({} {unit})",
        display.round() as i64
    )
}

pub fn software_name(version: &str) -> String {
    let v = version.trim();
    if v.is_empty() {
        "RID2Caltopo".to_string()
    } else {
        format!("RID2Caltopo {v}")
    }
}

/// TIFF ImageDescription. Local stamps are formatted by the platform.
#[allow(clippy::too_many_arguments)]
pub fn tiff_description(
    drones: &[String],
    pilots: &[String],
    start_stamp: &str,
    finish_stamp: &str,
    cell_size: &str,
    cell_count: i32,
    pitch_gate: f64,
    sensor_target: &str,
    bidirectional: bool,
    min_dwell_seconds: f64,
) -> String {
    let drone = if drones.is_empty() {
        "unknown".to_string()
    } else {
        drones.join(", ")
    };
    let md = clamp_min_dwell(min_dwell_seconds);
    let mut desc = format!("R2C map coverage. Drone: {drone}");
    if !pilots.is_empty() {
        desc.push_str(". Pilot: ");
        desc.push_str(&pilots.join(", "));
    }
    desc.push_str(&format!(". Start: {start_stamp}"));
    desc.push_str(&format!(". Finish: {finish_stamp}"));
    desc.push_str(&format!(". Cell size: {cell_size}. Cells: {cell_count}"));
    desc.push_str(&format!(". Min gimbal pitch: {} deg", num(pitch_gate)));
    desc.push_str(&format!(". {sensor_target}"));
    desc.push_str(&format!(
        ". Bidirectional: {}",
        if bidirectional { "on" } else { "off" }
    ));
    desc.push_str(&format!(
        ". Scoring: Cumulative POD across distinct passes, scaled by dwell time (passes under 0.2 s not scored; full credit at Min Dwell {} s)",
        num(md)
    ));
    desc.push_str(&format!(
        ". Color scale: red <50%, orange 50-75%, yellow 75-100%, green >=100%, darkening green from {} s to {} s total dwell",
        num(md),
        num(2.0 * md)
    ));
    if bidirectional {
        desc.push_str("; lighter hatched = one direction only");
    }
    desc.push('.');
    desc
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

    #[test]
    fn archive_shade_and_description() {
        let passes = [CoveragePass {
            px_per_foot: 10.0,
            dwell_ms: Some(1500.0),
        }];
        let shade = cell_shade(10.0, 0.0, 10.0, 5.0, 1.5, false, false, &passes);
        assert!(shade.shaded);
        assert!(shade.ratio >= EXPORT_MIN_RATIO);
        assert!(shade.a > 0);
        let empty = cell_shade(0.0, 0.0, 10.0, 5.0, 1.5, false, false, &[]);
        assert!(!empty.shaded);
        let desc = tiff_description(
            &["M4TD".into()],
            &["KJT".into()],
            "14Nov 2:13 PM PST",
            "14Nov 2:14 PM PST",
            "16 ft",
            3,
            -20.0,
            "Sensor: Visual - Target: Person (10 px/ft)",
            false,
            1.5,
        );
        assert!(desc.contains("Drone: M4TD"));
        assert!(desc.contains("Cell size: 16 ft"));
        assert!(desc.ends_with('.'));
        assert_eq!(cell_size_text(5.0, true), "16 ft");
        assert!((lon_to_merc_x(-121.0) + 13_468_000.0).abs() < 20_000.0);
    }
}
