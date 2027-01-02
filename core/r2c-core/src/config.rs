//! Organization-config apply decisions. Android is the source of truth.

pub fn needs_apply(
    remote_version_ms: i64,
    local_version_ms: i64,
    readiness_schema_version: i32,
    has_team_credentials: bool,
    applied_by_app_version: Option<&str>,
    current_app_version: &str,
) -> bool {
    remote_version_ms != local_version_ms
        || readiness_schema_version < 1
        || !has_team_credentials
        || applied_by_app_version != Some(current_app_version)
}

pub fn app_version_label(short_version: &str, build: &str) -> String {
    format!("{short_version}({build})")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn apply_when_version_credentials_or_app_change() {
        assert!(needs_apply(43, 42, 1, true, Some("2.6.0(446)"), "2.6.0(446)"));
        assert!(needs_apply(42, 42, 1, false, Some("2.6.0(446)"), "2.6.0(446)"));
        assert!(!needs_apply(42, 42, 1, true, Some("2.6.0(446)"), "2.6.0(446)"));
        assert!(needs_apply(42, 42, 1, true, Some("2.5.8(444)"), "2.6.0(446)"));
        assert_eq!(app_version_label("2.5.8", "444"), "2.5.8(444)");
    }
}
