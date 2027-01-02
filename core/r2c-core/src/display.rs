//! Shared BTRX display model. Drawing stays on the platform.
//!
//! Gap 6 winner (iPad): fade quiet sources over 25–60 s and dim non-focused
//! ellipses to 45%. Search-ellipse fill/stroke alphas follow the iPad overlay.

pub const FADE_START_S: f32 = 25.0;
pub const HIDE_S: f32 = 60.0;
pub const DIM_ALPHA: f32 = 0.45;
pub const ELLIPSE_FILL_ALPHA: f32 = 0.28;
pub const ELLIPSE_FAINT_FILL_ALPHA: f32 = 0.08;
pub const THIN_FILL_SCALE: f32 = 0.55;

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct EllipseStyle {
    pub presence: f32,
    pub dim_mul: f32,
    pub fill_alpha: f32,
    pub stroke_alpha: f32,
    pub stroke_width: f32,
    pub dashed: bool,
}

/// 1 up to 25 s, then linear to 0 at 60 s. Same as Android `BtrxStaleness.presence`.
pub fn presence(age_s: f32) -> f32 {
    match age_s.partial_cmp(&FADE_START_S) {
        Some(std::cmp::Ordering::Greater) => {
            if age_s >= HIDE_S {
                0.0
            } else {
                (HIDE_S - age_s) / (HIDE_S - FADE_START_S)
            }
        }
        _ => 1.0,
    }
}

pub fn dim_multiplier(dim: bool) -> f32 {
    if dim {
        DIM_ALPHA
    } else {
        1.0
    }
}

/// Winner search-ellipse style. `age_s` drives the 25–60 s fade. `dim` is the
/// non-focused 45% multiplier. Fill and stroke already include both.
pub fn search_ellipse_style(thin: bool, faint: bool, dim: bool, age_s: f32) -> EllipseStyle {
    let presence = presence(age_s);
    let dim_mul = dim_multiplier(dim);
    let fill = (if faint {
        ELLIPSE_FAINT_FILL_ALPHA
    } else {
        ELLIPSE_FILL_ALPHA
    }) * if thin { THIN_FILL_SCALE } else { 1.0 }
        * dim_mul
        * presence;
    let stroke = (if faint {
        0.35
    } else if thin {
        0.55
    } else {
        0.9
    }) * dim_mul
        * presence;
    EllipseStyle {
        presence,
        dim_mul,
        fill_alpha: fill,
        stroke_alpha: stroke,
        stroke_width: if thin { 1.5 } else { 2.5 },
        dashed: false,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn presence_matches_staleness_vectors() {
        assert_eq!(presence(0.0), 1.0);
        assert_eq!(presence(25.0), 1.0);
        assert!((presence(30.0) - 0.857143).abs() < 1e-5);
        assert!((presence(42.5) - 0.5).abs() < 1e-6);
        assert_eq!(presence(60.0), 0.0);
        assert_eq!(presence(300.0), 0.0);
    }

    #[test]
    fn dim_and_fade_apply_to_ellipse() {
        let full = search_ellipse_style(false, false, false, 0.0);
        assert!((full.fill_alpha - 0.28).abs() < 1e-6);
        assert!((full.stroke_alpha - 0.9).abs() < 1e-6);
        let dim = search_ellipse_style(true, false, true, 0.0);
        assert!((dim.fill_alpha - 0.28 * 0.55 * 0.45).abs() < 1e-6);
        assert!((dim.stroke_alpha - 0.55 * 0.45).abs() < 1e-6);
        let faded = search_ellipse_style(false, false, false, 42.5);
        assert!((faded.fill_alpha - 0.14).abs() < 1e-6);
    }
}
