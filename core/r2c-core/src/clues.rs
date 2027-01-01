//! Clue upload policy, confirmation, folder rules, and CalTopo publish payloads.
//! Undecided Android/iPad differences use the Android contract.

use crate::publisher::name_uuid;

fn escape(value: &str) -> String {
    let mut out = String::from("\"");
    for c in value.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if c.is_control() => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out.push('"');
    out
}

fn contains_ci(hay: &str, needle: &str) -> bool {
    hay.to_ascii_lowercase().contains(&needle.to_ascii_lowercase())
}

pub fn photo_upload_timeout_seconds(jpeg_bytes: i32) -> i32 {
    let bytes = jpeg_bytes.max(0) as f64;
    let megabytes = bytes / (1024.0 * 1024.0);
    let scaled = 45 + megabytes.ceil() as i32 * 30;
    scaled.clamp(45, 180)
}

pub fn attempt_budget_seconds(jpeg_bytes: i32) -> i32 {
    let overhead = 60 * 5;
    (photo_upload_timeout_seconds(jpeg_bytes) + overhead).min(180 + overhead)
}

pub fn stops_auto_retry(last_upload_error: Option<&str>) -> bool {
    let text = last_upload_error.unwrap_or("").trim();
    if text.is_empty() {
        return false;
    }
    contains_ci(text, "Needs attention") || is_photo_missing(Some(text))
}

pub fn is_photo_missing(last_upload_error: Option<&str>) -> bool {
    let text = last_upload_error.unwrap_or("").trim();
    if text.is_empty() {
        return false;
    }
    contains_ci(text, "Photo missing") || text.eq_ignore_ascii_case("missing-photo")
}

pub fn description_with_lost_photo_note(description: Option<&str>) -> String {
    let note = "Photo was lost on this device before upload; marker only.";
    let base = description.unwrap_or("").trim();
    if contains_ci(base, note) {
        return base.to_string();
    }
    if base.is_empty() {
        note.to_string()
    } else {
        format!("{base}\n\n{note}")
    }
}

pub fn is_existing_backend_media_error(status: i32, message: Option<&str>) -> bool {
    status == 400 && contains_ci(message.unwrap_or(""), "Cannot update existing backendMedia")
}

pub fn is_ambiguous_media_state(status: i32, message: Option<&str>) -> bool {
    let text = message.unwrap_or("");
    contains_ci(text, "media state ambiguous")
        || (status == 409 && contains_ci(text, "Cannot update existing backendMedia"))
}

pub fn is_permanent_client_failure(status: i32) -> bool {
    matches!(status, 400 | 401 | 403 | 404 | 409 | 410 | 413 | 422)
}

pub fn plain_upload_error(raw: Option<&str>) -> String {
    let text = raw.unwrap_or("").trim();
    if text.is_empty() {
        return "Waiting to upload".into();
    }
    if contains_ci(text, "Needs attention") {
        return "Needs attention".into();
    }
    if contains_ci(text, "Photo missing") || text.eq_ignore_ascii_case("missing-photo") {
        return "Photo missing".into();
    }
    if contains_ci(text, "media state ambiguous") || contains_ci(text, "Cannot update existing backendMedia") {
        return "Photo upload incomplete; replacing photo id".into();
    }
    if contains_ci(text, "timed out") || contains_ci(text, "timeout") {
        return "Upload timed out; will retry".into();
    }
    if contains_ci(text, "unavailable") {
        return "CalTopo temporarily unavailable".into();
    }
    if contains_ci(text, "login") || contains_ci(text, "permission") {
        return "CalTopo login or permissions need attention".into();
    }
    if text.chars().count() > 160 {
        let clipped: String = text.chars().take(157).collect();
        format!("{clipped}…")
    } else {
        text.to_string()
    }
}

pub fn permanent_failure_fingerprint(status: i32, message: Option<&str>) -> String {
    format!("{status}:{}", plain_upload_error(message))
}

/// Attempt index starts at 0 and returns 2s, 4s, 8s, ... capped at 60s.
pub fn backoff_delay_ms(attempt_index: i32) -> i64 {
    let shift = attempt_index.clamp(0, 16) as u32;
    (2_000i64.saturating_mul(1i64 << shift)).min(60_000)
}

pub fn is_confirmed(upload_state: &str, parts_reconciled: bool, has_legacy_ids: bool) -> bool {
    if parts_reconciled {
        return true;
    }
    if upload_state.eq_ignore_ascii_case("published") {
        return true;
    }
    has_legacy_ids
        && !upload_state.eq_ignore_ascii_case("pending")
        && !upload_state.eq_ignore_ascii_case("uploading")
        && !upload_state.eq_ignore_ascii_case("failed")
}

pub fn may_auto_upload(upload_state: &str, confirmed: bool, remotely_deleted: bool) -> bool {
    if confirmed || remotely_deleted {
        return false;
    }
    matches!(upload_state, "pending" | "failed" | "uploading")
}

pub fn decide_probe(confirmed: bool, marker: bool, media: bool, link: bool) -> &'static str {
    let all = marker && media && link;
    if confirmed {
        if all {
            "confirmReconciled"
        } else if !marker {
            "markRemotelyDeleted"
        } else {
            "leaveAlone"
        }
    } else if all {
        "confirmReconciled"
    } else if marker || media || link {
        "repairPartial"
    } else {
        "mayAutoUpload"
    }
}

pub fn needs_auto_reverify(upload_state: &str, parts_reconciled: bool) -> bool {
    upload_state == "published" && !parts_reconciled
}

pub fn wake_start_owner(owner_active: bool) -> bool {
    !owner_active
}

pub fn folder_id_for_send(initial_read_completed: bool, cached: Option<&str>, ensured: Option<&str>) -> Option<String> {
    if let Some(id) = cached.map(str::trim).filter(|s| !s.is_empty()) {
        return Some(id.to_string());
    }
    if !initial_read_completed {
        return None;
    }
    ensured
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
}

pub fn normalized_track_folder_name(name: Option<&str>) -> String {
    let trimmed = name.unwrap_or("").trim();
    if trimmed.is_empty() {
        "Drone Tracks".into()
    } else {
        trimmed.to_string()
    }
}

pub fn folder_titles_match(title: Option<&str>, expected: Option<&str>) -> bool {
    let (Some(title), Some(expected)) = (title, expected) else {
        return false;
    };
    let left = title.trim();
    let right = expected.trim();
    !left.is_empty() && left.eq_ignore_ascii_case(right)
}

pub fn archive_folder_name(track_folder_name: Option<&str>, day_stamp: &str) -> String {
    format!("{} {}", normalized_track_folder_name(track_folder_name), day_stamp.trim())
}

pub fn clue_media_id(marker_id: &str) -> String {
    name_uuid(&format!("{marker_id}:media"))
}

pub fn clue_link_id(marker_id: &str) -> String {
    name_uuid(&format!("{marker_id}:link"))
}

pub fn marker_json(
    marker_id: &str,
    title: &str,
    description: &str,
    created_ms: i64,
    lat: f64,
    lon: f64,
    folder_id: Option<&str>,
) -> String {
    let folder = folder_id
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(|id| format!(",\"folderId\":{}", escape(id)))
        .unwrap_or_default();
    format!(
        "{{\"id\":{},\"type\":\"Feature\",\"geometry\":{{\"type\":\"Point\",\"coordinates\":[{lon},{lat}]}},\"properties\":{{\"class\":\"Marker\",\"title\":{},\"description\":{},\"created\":{created_ms},\"marker-symbol\":\"Drone\",\"marker-color\":\"#FF0000\",\"r2c-clue-id\":{}{folder}}}}}",
        escape(marker_id),
        escape(title),
        escape(description),
        escape(marker_id),
    )
}

pub fn media_json(creator: &str) -> String {
    format!("{{\"properties\":{{\"creator\":{}}}}}", escape(creator))
}

pub fn media_data_json(creator: &str, base64_jpeg: &str) -> String {
    format!(
        "{{\"creator\":{},\"data\":{}}}",
        escape(creator),
        escape(base64_jpeg)
    )
}

#[allow(clippy::too_many_arguments)]
pub fn link_json(
    link_id: &str,
    marker_id: &str,
    media_id: &str,
    title: &str,
    description: &str,
    created_ms: i64,
    lat: f64,
    lon: f64,
) -> String {
    format!(
        "{{\"id\":{},\"type\":\"Feature\",\"geometry\":{{\"type\":\"Point\",\"coordinates\":[{lon},{lat}]}},\"properties\":{{\"class\":\"MapMediaObject\",\"title\":{},\"description\":{},\"parentId\":{},\"backendMediaId\":{},\"created\":{created_ms},\"marker-symbol\":\"aperture\"}}}}",
        escape(link_id),
        escape(title),
        escape(description),
        escape(&format!("Marker:{marker_id}")),
        escape(media_id),
    )
}

pub fn live_track_json(
    live_track_id: &str,
    label: &str,
    folder_id: Option<&str>,
    description: Option<&str>,
    device_id: &str,
    zone_id: Option<&str>,
) -> String {
    let mut props = format!(
        "\"title\":{},\"stroke-width\":2,\"stroke-opacity\":1,\"stroke\":\"#0000ff\",\"pattern\":\"solid\",\"marker-symbol\":\"icon-8T781R60-12-0.5-0.5-tf\",\"marker-size\":2",
        escape(label)
    );
    if let Some(description) = description.map(str::trim).filter(|s| !s.is_empty()) {
        props.push_str(&format!(",\"descripion\":{}", escape(description)));
    }
    props.push_str(",\"class\":\"LiveTrack\"");
    if let Some(folder) = folder_id.map(str::trim).filter(|s| !s.is_empty()) {
        props.push_str(&format!(",\"folderId\":{}", escape(folder)));
    }
    props.push_str(&format!(",\"deviceId\":{}", escape(device_id)));
    if let Some(zone) = zone_id.map(str::trim).filter(|s| !s.is_empty()) {
        props.push_str(&format!(",\"r2cZoneId\":{}", escape(zone)));
    }
    format!(
        "{{\"id\":{},\"type\":\"Feature\",\"properties\":{{{props}}}}}",
        escape(live_track_id)
    )
}

pub fn folder_json(title: &str, visible: bool, label_visible: bool) -> String {
    format!(
        "{{\"type\":\"Feature\",\"properties\":{{\"class\":\"Folder\",\"title\":{},\"visible\":{},\"labelVisible\":{}}}}}",
        escape(title),
        if visible { "true" } else { "false" },
        if label_visible { "true" } else { "false" },
    )
}

/// Fresh Shape POST body. Callers pass copied fields; the live feature is left unchanged.
pub fn shape_archive_json(
    shape_id: &str,
    title: &str,
    folder_id: &str,
    updated: &str,
    coordinates_json: &str,
    point_count: i32,
    description: Option<&str>,
) -> String {
    let mut properties = format!(
        "\"class\":\"Shape\",\"title\":{},\"folderId\":{},\"stroke\":\"#ff00ff\",\"stroke-width\":2,\"stroke-opacity\":0.5,\"pattern\":\"solid\",\"updated\":{},\"-updated-on\":{}",
        escape(title),
        escape(folder_id),
        escape(updated),
        escape(updated),
    );
    if let Some(description) = description.map(str::trim).filter(|s| !s.is_empty()) {
        properties.push_str(&format!(",\"description\":{}", escape(description)));
    }
    format!(
        "{{\"id\":{},\"type\":\"Feature\",\"properties\":{{{properties}}},\"geometry\":{{\"type\":\"LineString\",\"coordinates\":{coordinates_json},\"size\":{point_count}}}}}",
        escape(shape_id),
    )
}

pub fn archive_confirmed(decision: &str, archive_confirmed: bool, has_archive_id: bool) -> bool {
    archive_confirmed || decision.eq_ignore_ascii_case("published") || has_archive_id
}

pub fn may_auto_archive(confirmed: bool, remotely_deleted: bool) -> bool {
    !(confirmed || remotely_deleted)
}

pub fn shows_in_awaiting_inbox(decision: &str, confirmed: bool) -> bool {
    decision.eq_ignore_ascii_case("review") && !confirmed
}

pub fn may_attach_live_track(id: &str, created_by_this_tablet: bool, already_archived: bool) -> bool {
    !id.is_empty() && created_by_this_tablet && !already_archived
}

pub fn shape_id_for_archive(current_id: &str, created_by_this_tablet: bool, already_archived: bool, minted: &str) -> String {
    if !already_archived || created_by_this_tablet {
        current_id.to_string()
    } else {
        minted.to_string()
    }
}

pub fn flight_already_started(publication_started: bool, interrupted_present: bool) -> bool {
    publication_started || interrupted_present
}

pub fn restart_should_recover(started_on_map: bool, journal_point_count: i32, live_track_id: &str) -> bool {
    started_on_map && journal_point_count > 0 && !live_track_id.trim().is_empty()
}

pub fn restart_upload_once(may_auto_publish: bool, requires_hold: bool) -> bool {
    may_auto_publish && !requires_hold
}

/// Finish-time awaiting-map decision. Returns the next decision, or "remove".
pub fn awaiting_finish_decision(
    decision: &str,
    map_nonempty: bool,
    publication_started: bool,
    ownership_review: bool,
    automatic_blocked: bool,
) -> String {
    if ownership_review || automatic_blocked {
        return "review".into();
    }
    if decision == "bound" && !publication_started {
        return if map_nonempty { "publish".into() } else { "review".into() };
    }
    if decision == "bound" || decision == "local" {
        return "remove".into();
    }
    decision.to_string()
}

pub fn awaiting_operator_decision(map_present: bool) -> &'static str {
    if map_present { "publish" } else { "local" }
}

pub fn awaiting_initial_decision(map_nonempty: bool, automatic_blocked: bool) -> &'static str {
    if automatic_blocked || !map_nonempty {
        "review"
    } else {
        "bound"
    }
}

/// Cold load marks every saved row finished. A bound row that never started publication
/// returns to review so it is not treated as a live publish.
pub fn awaiting_cold_load_decision(decision: &str, publication_started: bool) -> String {
    if decision == "bound" && !publication_started {
        "review".into()
    } else {
        decision.to_string()
    }
}

pub fn awaiting_can_bind_open_review(
    finished: bool,
    decision: &str,
    map_empty: bool,
    ownership_review: bool,
    automatic_blocked: bool,
    connected_map_nonempty: bool,
) -> bool {
    connected_map_nonempty
        && !finished
        && decision == "review"
        && map_empty
        && !ownership_review
        && !automatic_blocked
}

pub fn awaiting_publication_id(decision: &str, map_matches: bool, flight_id: &str) -> Option<String> {
    if !map_matches {
        return Some(String::new());
    }
    match decision {
        "bound" => None,
        "publish" => Some(flight_id.to_string()),
        _ => Some(String::new()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn clue_policy_and_android_payloads() {
        assert_eq!(photo_upload_timeout_seconds(0), 45);
        assert_eq!(photo_upload_timeout_seconds(100_000), 75);
        assert_eq!(attempt_budget_seconds(0), 345);
        assert_eq!(backoff_delay_ms(0), 2_000);
        assert_eq!(backoff_delay_ms(5), 60_000);
        assert_eq!(decide_probe(true, false, true, true), "markRemotelyDeleted");
        assert!(folder_titles_match(Some(" drone tracks "), Some("Drone Tracks")));
        assert!(!folder_titles_match(Some("Drone Tracks 2"), Some("Drone Tracks")));
        let marker = marker_json("m1", "Clue", "note", 10, 39.0, -75.0, Some("fold"));
        assert!(marker.starts_with("{\"id\":\"m1\",\"type\":\"Feature\""));
        assert!(marker.contains("\"marker-symbol\":\"Drone\""));
        assert!(!marker.contains("marker-size"));
        assert_eq!(clue_media_id("m1"), name_uuid("m1:media"));
        assert_eq!(
            awaiting_finish_decision("bound", true, false, false, false),
            "publish"
        );
        let shape = shape_archive_json("s1", "Drone", "fold", "10", "[[-75.0,39.0,-1000]]", 1, None);
        assert!(shape.contains("\"class\":\"Shape\""));
        assert!(shape.contains("\"size\":1"));
        assert_eq!(awaiting_initial_decision(false, false), "review");
        assert_eq!(awaiting_cold_load_decision("bound", false), "review");
        assert!(awaiting_can_bind_open_review(false, "review", true, false, false, true));
        assert!(restart_should_recover(true, 65, "shape-1"));
        assert!(!restart_upload_once(true, true));
    }
}
