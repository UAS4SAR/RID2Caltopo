//! MediaMTX supervision decisions. The Go server stays on the platform.
//! Log parsing follows the Android MediaMtxLogParser.

use regex::Regex;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};
use std::sync::OnceLock;

#[derive(Clone, Debug, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct ParserState {
    #[serde(default)]
    pub pending_run_on_ready_paths: Vec<String>,
    #[serde(default)]
    pub pending_run_on_ready_verb_paths: Vec<String>,
    #[serde(default)]
    pub rtmp_conn_path_map: BTreeMap<String, String>,
    #[serde(default)]
    pub path_publisher_conn_map: BTreeMap<String, String>,
    #[serde(default)]
    pub suppress_stop_for_path: Vec<String>,
    #[serde(default)]
    pub publisher_handoff_closing_conns: Vec<String>,
    #[serde(default)]
    pub publisher_intentional_close_conns: Vec<String>,
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct ParserEvent {
    #[serde(rename = "type")]
    pub event_type: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub path: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub publisher_conn_id: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub reason: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub phase: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub elapsed_ms: Option<i64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub detail: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub version: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub file_path: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub duration_ms: Option<i64>,
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
pub struct ParserResult {
    pub event: Option<ParserEvent>,
    pub state: ParserState,
}

pub fn desired_record(capture_enabled: bool, storage_blocked: bool, root_present: bool) -> bool {
    capture_enabled && !storage_blocked && root_present
}

pub fn recording_matches(current_record: bool, target_record: bool, roots_equal: bool) -> bool {
    current_record == target_record && (!target_record || roots_equal)
}

pub fn retry_delay_ms(index: i32) -> i64 {
    const DELAYS: [i64; 7] = [50, 100, 200, 400, 800, 1_600, 3_200];
    if index < 0 {
        0
    } else {
        DELAYS.get(index as usize).copied().unwrap_or(3_200)
    }
}

pub fn patch_body(record: bool, record_path: Option<&str>) -> String {
    let mut body = format!("{{\"record\":{record}");
    if let Some(path) = record_path {
        body.push_str(",\"recordPath\":\"");
        body.push_str(&json_escape(path));
        body.push_str("\",\"recordFormat\":\"fmp4\",\"recordDeleteAfter\":\"0s\"");
    }
    body.push('}');
    body
}

pub fn should_apply_lifecycle(event_type: &str, publisher_conn_id: Option<&str>) -> bool {
    if event_type == "stream_connecting" {
        return false;
    }
    if event_type == "stream_stopped" {
        return publisher_conn_id.map(|id| !id.trim().is_empty()).unwrap_or(false);
    }
    true
}

pub fn should_stop_for_rtmp_diagnostic(phase: &str, publisher_conn_id: Option<&str>) -> bool {
    phase == "publisher_inactive" && publisher_conn_id.map(|id| !id.trim().is_empty()).unwrap_or(false)
}

pub fn parse_line(state_json: &str, line: &str) -> String {
    let state = serde_json::from_str(state_json).unwrap_or_default();
    serde_json::to_string(&parse_line_state(state, line)).unwrap_or_else(|_| "{\"event\":null,\"state\":{}}".to_string())
}

fn unwrap_structured_log(line: &str) -> String {
    let trimmed = line.trim();
    if let Ok(value) = serde_json::from_str::<serde_json::Value>(trimmed) {
        if let Some(message) = value.get("message").and_then(|item| item.as_str()) {
            return message.trim().to_string();
        }
    }
    trimmed.to_string()
}

pub fn parse_line_state(state: ParserState, line: &str) -> ParserResult {
    let line = unwrap_structured_log(line);
    let line = line.as_str();
    let mut pending_ready = to_set(&state.pending_run_on_ready_paths);
    let mut pending_verb = to_set(&state.pending_run_on_ready_verb_paths);
    let mut conn_path = state.rtmp_conn_path_map;
    let mut path_conn = state.path_publisher_conn_map;
    let mut suppress = to_set(&state.suppress_stop_for_path);
    let mut handoff = to_set(&state.publisher_handoff_closing_conns);
    let mut intentional = to_set(&state.publisher_intentional_close_conns);

    let finish = |event: Option<ParserEvent>,
                  pending_ready: &BTreeSet<String>,
                  pending_verb: &BTreeSet<String>,
                  conn_path: &BTreeMap<String, String>,
                  path_conn: &BTreeMap<String, String>,
                  suppress: &BTreeSet<String>,
                  handoff: &BTreeSet<String>,
                  intentional: &BTreeSet<String>| ParserResult {
        event,
        state: ParserState {
            pending_run_on_ready_paths: pending_ready.iter().cloned().collect(),
            pending_run_on_ready_verb_paths: pending_verb.iter().cloned().collect(),
            rtmp_conn_path_map: conn_path.clone(),
            path_publisher_conn_map: path_conn.clone(),
            suppress_stop_for_path: suppress.iter().cloned().collect(),
            publisher_handoff_closing_conns: handoff.iter().cloned().collect(),
            publisher_intentional_close_conns: intentional.iter().cloned().collect(),
        },
    };

    if let Some(caps) = record_file_complete().captures(line) {
        return finish(
            Some(event("record_file_completed").path(caps[1].to_string()).file(caps[2].to_string()).duration(caps[3].parse().unwrap_or(0))),
            &pending_ready, &pending_verb, &conn_path, &path_conn, &suppress, &handoff, &intentional,
        );
    }
    if let Some(caps) = recorder_line().captures(line) {
        let path = caps[1].to_string();
        let message = caps[2].trim();
        let event = if message == "recording stopped" || message.starts_with("no supported tracks found") {
            Some(event("recorder_stopped").path(path))
        } else if message.starts_with("recording ") {
            Some(event("recorder_started").path(path))
        } else {
            None
        };
        if event.is_some() {
            return finish(event, &pending_ready, &pending_verb, &conn_path, &path_conn, &suppress, &handoff, &intentional);
        }
    }
    if let Some(caps) = path_line().captures(line) {
        let path = caps[1].to_string();
        let rem = caps[2].to_string();
        let event = if rem.contains("runOnReady command") || rem.contains("runOnReady") {
            pending_ready.remove(&path);
            pending_verb.remove(&path);
            None
        } else if rem.contains("closing existing publisher") {
            suppress.insert(path.clone());
            if let Some(conn) = path_conn.get(&path) {
                handoff.insert(conn.clone());
            }
            Some({
                let mut handoff_event = event("stream_publisher_handoff").path(path.clone());
                if let Some(conn) = path_conn.get(&path) {
                    handoff_event = handoff_event.conn(conn.clone());
                }
                handoff_event
            })
        } else if rem.contains("created") {
            None
        } else if rem.contains("destroyed") {
            let publisher = path_conn.remove(&path);
            if let Some(conn) = &publisher {
                handoff.remove(conn);
            }
            if publisher.is_some() || suppress.contains(&path) {
                emit_stop(&path, publisher.as_deref(), &suppress)
            } else {
                None
            }
        } else {
            None
        };
        return finish(event, &pending_ready, &pending_verb, &conn_path, &path_conn, &suppress, &handoff, &intentional);
    }
    if let Some(caps) = rtmp_publishing().captures(line) {
        let conn = caps[1].to_string();
        let path = caps[2].to_string();
        let previous_path = conn_path.get(&conn).cloned();
        let previous_conn = path_conn.get(&path).cloned();
        let duplicate = previous_path.as_deref() == Some(path.as_str()) && previous_conn.as_deref() == Some(conn.as_str());
        if let Some(previous) = &previous_path {
            if previous != &path && path_conn.get(previous) == Some(&conn) {
                path_conn.remove(previous);
            }
        }
        conn_path.insert(conn.clone(), path.clone());
        path_conn.insert(path.clone(), conn.clone());
        pending_ready.remove(&path);
        pending_verb.remove(&path);
        suppress.remove(&path);
        intentional.remove(&conn);
        let event = if duplicate { None } else { Some(event("stream_started").path(path).conn(conn)) };
        return finish(event, &pending_ready, &pending_verb, &conn_path, &path_conn, &suppress, &handoff, &intentional);
    }
    if let Some(caps) = rtmp_accept().captures(line) {
        let conn = caps[1].to_string();
        let path = caps[2].trim_matches('/').to_string();
        conn_path.insert(conn.clone(), path.clone());
        return finish(
            Some(event("rtmp_publish_diagnostic").path(path).conn(conn).phase("accept_succeeded")),
            &pending_ready, &pending_verb, &conn_path, &path_conn, &suppress, &handoff, &intentional,
        );
    }
    if let Some(caps) = rtmp_reader().captures(line) {
        let conn = caps[1].to_string();
        let path = caps[2].trim_matches('/').to_string();
        conn_path.insert(conn.clone(), path.clone());
        return finish(
            Some(event("rtmp_publish_diagnostic").path(path).conn(conn).phase("reader_initialized").elapsed(parse_duration_ms(&caps[3])).detail(caps[4].to_string())),
            &pending_ready, &pending_verb, &conn_path, &path_conn, &suppress, &handoff, &intentional,
        );
    }
    if let Some(caps) = rtmp_inactive().captures(line) {
        return finish(
            Some(event("rtmp_publish_diagnostic").path(caps[3].trim_matches('/').to_string()).conn(caps[1].to_string()).phase("publisher_inactive").elapsed(parse_duration_ms(&caps[2]))),
            &pending_ready, &pending_verb, &conn_path, &path_conn, &suppress, &handoff, &intentional,
        );
    }
    if let Some(caps) = rtmp_idle().captures(line) {
        return finish(
            Some(event("rtmp_publish_diagnostic").path(caps[3].trim_matches('/').to_string()).conn(caps[1].to_string()).phase("publish_idle").elapsed(parse_duration_ms(&caps[2])).detail(caps[4].to_string())),
            &pending_ready, &pending_verb, &conn_path, &path_conn, &suppress, &handoff, &intentional,
        );
    }
    if let Some(caps) = rtmp_command().captures(line) {
        let conn = caps[1].to_string();
        let command = caps[2].to_string();
        let path = caps[3].to_string();
        if command.eq_ignore_ascii_case("FCUnpublish") || command.eq_ignore_ascii_case("deleteStream") {
            if conn_path.get(&conn) == Some(&path) || path_conn.get(&path) == Some(&conn) {
                intentional.insert(conn);
            }
        }
        return finish(None, &pending_ready, &pending_verb, &conn_path, &path_conn, &suppress, &handoff, &intentional);
    }
    if let Some(caps) = rtmp_closed().captures(line) {
        let conn = caps[1].to_string();
        let reason = caps[2].trim().to_string();
        if let Some(path) = conn_path.remove(&conn) {
            let intentional_stop = intentional.remove(&conn);
            if path_conn.get(&path) == Some(&conn) {
                path_conn.remove(&path);
            }
            suppress.insert(path.clone());
            if handoff.remove(&conn) && reason.eq_ignore_ascii_case("terminated") {
                return finish(None, &pending_ready, &pending_verb, &conn_path, &path_conn, &suppress, &handoff, &intentional);
            }
            if intentional_stop {
                suppress.remove(&path);
                return finish(
                    Some(event("stream_stopped").path(path).conn(conn)),
                    &pending_ready, &pending_verb, &conn_path, &path_conn, &suppress, &handoff, &intentional,
                );
            }
            if reason.to_ascii_lowercase().contains("connection reset by peer") {
                suppress.remove(&path);
                return finish(
                    Some(event("stream_stopped").path(path).conn(conn)),
                    &pending_ready, &pending_verb, &conn_path, &path_conn, &suppress, &handoff, &intentional,
                );
            }
            return finish(
                Some(event("stream_error").path(path).conn(conn).reason(normalize_close(&reason))),
                &pending_ready, &pending_verb, &conn_path, &path_conn, &suppress, &handoff, &intentional,
            );
        }
    }
    if let Some(caps) = hls_event().captures(line) {
        let path = caps[1].to_string();
        let rem = &caps[2];
        let event = if rem.contains("created") {
            Some(event("hls_started").path(path))
        } else if rem.contains("destroyed") {
            emit_stop(&path, None, &suppress)
        } else {
            None
        };
        return finish(event, &pending_ready, &pending_verb, &conn_path, &path_conn, &suppress, &handoff, &intentional);
    }
    if let Some(caps) = rtsp_none().captures(line) {
        let path = caps[1].to_string();
        let publisher = path_conn.remove(&path);
        if let Some(conn) = &publisher {
            handoff.remove(conn);
        }
        let event = if publisher.is_some() || suppress.contains(&path) {
            emit_stop(&path, publisher.as_deref(), &suppress)
        } else {
            None
        };
        return finish(event, &pending_ready, &pending_verb, &conn_path, &path_conn, &suppress, &handoff, &intentional);
    }
    if let Some(caps) = start_line().captures(line) {
        return finish(
            Some(event("server_started").version(caps[1].to_string())),
            &pending_ready, &pending_verb, &conn_path, &path_conn, &suppress, &handoff, &intentional,
        );
    }
    finish(None, &pending_ready, &pending_verb, &conn_path, &path_conn, &suppress, &handoff, &intentional)
}

fn emit_stop(path: &str, conn: Option<&str>, suppress: &BTreeSet<String>) -> Option<ParserEvent> {
    if suppress.contains(path) {
        None
    } else {
        let mut stopped = event("stream_stopped").path(path.to_string());
        if let Some(conn) = conn {
            stopped = stopped.conn(conn.to_string());
        }
        Some(stopped)
    }
}

fn event(event_type: &str) -> ParserEvent {
    ParserEvent {
        event_type: event_type.to_string(),
        path: None,
        publisher_conn_id: None,
        reason: None,
        phase: None,
        elapsed_ms: None,
        detail: None,
        version: None,
        file_path: None,
        duration_ms: None,
    }
}

impl ParserEvent {
    fn path(mut self, path: String) -> Self { self.path = Some(path); self }
    fn conn(mut self, conn: String) -> Self { self.publisher_conn_id = Some(conn); self }
    fn reason(mut self, reason: String) -> Self { self.reason = Some(reason); self }
    fn phase(mut self, phase: &str) -> Self { self.phase = Some(phase.to_string()); self }
    fn elapsed(mut self, elapsed: Option<i64>) -> Self { self.elapsed_ms = elapsed; self }
    fn detail(mut self, detail: String) -> Self { self.detail = Some(detail); self }
    fn version(mut self, version: String) -> Self { self.version = Some(version); self }
    fn file(mut self, file: String) -> Self { self.file_path = Some(file); self }
    fn duration(mut self, duration: i64) -> Self { self.duration_ms = Some(duration); self }
}

fn to_set(values: &[String]) -> BTreeSet<String> {
    values.iter().cloned().collect()
}

fn parse_duration_ms(value: &str) -> Option<i64> {
    let trimmed = value.trim();
    if let Some(numeric) = trimmed.strip_suffix("ms") {
        return numeric.parse::<f64>().ok().map(|v| v as i64);
    }
    if let Some(numeric) = trimmed.strip_suffix('s') {
        return numeric.parse::<f64>().ok().map(|v| (v * 1000.0) as i64);
    }
    None
}

fn normalize_close(reason: &str) -> String {
    let lower = reason.to_ascii_lowercase();
    if lower.contains("extended chunk stream ids are not supported") {
        "RTMP closed: publisher uses extended chunk stream IDs unsupported by current MediaMTX".to_string()
    } else if lower.contains("unexpected eof") {
        "RTMP closed: publisher disconnected unexpectedly".to_string()
    } else {
        format!("RTMP closed: {reason}")
    }
}

fn json_escape(value: &str) -> String {
    let mut out = String::new();
    for ch in value.chars() {
        match ch {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 32 => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out
}

fn record_file_complete() -> &'static Regex { regex(r"\[path ([^\]]+)]\s+\[recorder]\s+record file complete path=(.+) durationMs=(\d+)", 0) }
fn recorder_line() -> &'static Regex { regex(r"\[path ([^\]]+)]\s+\[recorder]\s+(.+)", 1) }
fn path_line() -> &'static Regex { regex(r"\[path ([^\]]+)]\s*(.+)", 2) }
fn rtmp_publishing() -> &'static Regex { regex(r"\[RTMP]\s+\[conn ([^\]]+)]\s+is publishing to path '([^']+)'", 3) }
fn rtmp_accept() -> &'static Regex { regex(r"\[RTMP]\s+\[conn ([^\]]+)]\s+RTMP accept succeeded:\s+publish=true\s+path=/([^ ]+)\s+query=.*", 4) }
fn rtmp_reader() -> &'static Regex { regex(r"\[RTMP]\s+\[conn ([^\]]+)]\s+RTMP publish:\s+reader initialized for path '([^']+)'\s+in\s+([^ ]+)\s+with\s+(.+)", 5) }
fn rtmp_idle() -> &'static Regex { regex(r"\[RTMP]\s+\[conn ([^\]]+)]\s+RTMP publish idle for\s+([^ ]+)\s+on path '([^']+)'\s+\((.+)\)", 6) }
fn rtmp_inactive() -> &'static Regex { regex(r"\[RTMP]\s+\[conn ([^\]]+)]\s+RTMP publisher inactive for\s+([^ ]+)\s+on path '([^']+)', closing connection", 7) }
fn rtmp_closed() -> &'static Regex { regex(r"\[RTMP]\s+\[conn ([^\]]+)]\s+closed:\s*(.+)", 8) }
fn rtmp_command() -> &'static Regex { regex(r"\[RTMP]\s+\[conn ([^\]]+)]\s+RTMP control:\s+received command '([^']+)'\s+\(id=\d+\)\s+during publish on path '([^']+)'", 9) }
fn hls_event() -> &'static Regex { regex(r"\[HLS]\s+\[muxer ([^\]]+)]\s+(.+)", 10) }
fn rtsp_none() -> &'static Regex { regex(r"(?:no one is publishing to path|no stream is available on path) '([^']+)'", 11) }
fn start_line() -> &'static Regex { regex(r"MediaMTX (v[0-9]+\.[0-9]+\.[0-9]+)", 12) }

fn regex(pattern: &'static str, slot: usize) -> &'static Regex {
    static CELLS: [OnceLock<Regex>; 13] = [
        OnceLock::new(), OnceLock::new(), OnceLock::new(), OnceLock::new(), OnceLock::new(),
        OnceLock::new(), OnceLock::new(), OnceLock::new(), OnceLock::new(), OnceLock::new(),
        OnceLock::new(), OnceLock::new(), OnceLock::new(),
    ];
    CELLS[slot].get_or_init(|| Regex::new(pattern).expect(pattern))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn recording_and_publish_lines_match_android() {
        assert!(desired_record(true, false, true));
        assert!(!desired_record(true, true, true));
        assert!(recording_matches(false, false, false));
        assert!(!recording_matches(true, true, false));
        assert_eq!(retry_delay_ms(0), 50);
        let started = parse_line_state(ParserState::default(), "[RTMP] [conn 127.0.0.1:5555] is publishing to path 'alpha'");
        assert_eq!(started.event.as_ref().unwrap().event_type, "stream_started");
        assert_eq!(started.event.as_ref().unwrap().publisher_conn_id.as_deref(), Some("127.0.0.1:5555"));
        let json_started = parse_line_state(
            ParserState::default(),
            r#"{"timestamp":"2026-07-18T00:00:00Z","level":"INF","message":"MediaMTX v1.16.2"}"#,
        );
        assert_eq!(json_started.event.as_ref().unwrap().event_type, "server_started");
        assert_eq!(json_started.event.unwrap().version.as_deref(), Some("v1.16.2"));
        let duplicate = parse_line_state(started.state, "[RTMP] [conn 127.0.0.1:5555] is publishing to path 'alpha'");
        assert!(duplicate.event.is_none());
        let ignored = parse_line_state(ParserState::default(), "[path alpha] runOnReady command");
        assert!(ignored.event.is_none());
        let completed = parse_line_state(
            ParserState::default(),
            "[path alpha] [recorder] record file complete path=/records/alpha/file.mp4 durationMs=177400",
        );
        assert_eq!(completed.event.unwrap().duration_ms, Some(177_400));
    }
}
