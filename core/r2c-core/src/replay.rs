//! Parsers and runners for BBv1 logs, BtrxFrameLog lines, and shared vectors.

use crate::bearing::{BearingEngine, BearingReportSource, BearingStats};
use crate::display_gate::estimate_display_allows;
use serde::Serialize;
use std::fs;
use std::path::Path;

#[derive(Clone, Debug, Serialize, PartialEq)]
pub struct Bbv1Replay {
    pub lines: u64,
    pub bad: u64,
    pub reports_in: u32,
    pub used: u32,
    pub gated: u32,
    pub no_heading: u32,
    pub no_position: u32,
    pub late_dropped: u32,
    pub source_count: i32,
    pub pod_offset_ms: i32,
}

#[derive(Clone, Debug, Serialize, PartialEq)]
pub struct FrameLogReplay {
    pub lines: u64,
    pub frames: u64,
    pub types: Vec<(String, u64)>,
}

#[derive(Clone, Debug, Serialize, PartialEq)]
pub struct VectorResult {
    pub name: String,
    pub passed: u64,
    pub failed: u64,
    pub failures: Vec<String>,
}

pub fn replay_bbv1_path(path: &Path) -> Result<Bbv1Replay, String> {
    let text = fs::read_to_string(path).map_err(|e| e.to_string())?;
    replay_bbv1(&text)
}

pub fn replay_bbv1(text: &str) -> Result<Bbv1Replay, String> {
    let mut engine = BearingEngine::create(*b"replay\0\0\0\0\0\0\0\0\0\0", 600.0, 1.0)?;
    let mut lines = 0u64;
    let mut bad = 0u64;
    let mut next_tick: Option<i64> = None;

    for raw in text.lines() {
        let line = extract_bbv1(raw);
        let Some(line) = line else { continue };
        if line.len() < 7 {
            bad += 1;
            continue;
        }
        let kind = line.as_bytes()[5] as char;
        let payload = &line[7..];
        let t = payload
            .split_whitespace()
            .next()
            .and_then(|s| s.parse::<i64>().ok())
            .unwrap_or(0);
        if next_tick.is_none() {
            next_tick = Some(t);
        }
        if let Some(tick) = next_tick.as_mut() {
            while *tick <= t {
                let _ = engine.tick(*tick);
                *tick += 200_000;
            }
        }
        lines += 1;
        if !apply_bbv1(&mut engine, kind, payload) {
            bad += 1;
        }
    }

    if let Some(mut tick) = next_tick {
        for _ in 0..100 {
            let _ = engine.tick(tick);
            tick += 200_000;
        }
    }

    let stats = engine.stats().unwrap_or(BearingStats::default());
    Ok(Bbv1Replay {
        lines,
        bad,
        reports_in: stats.reports_in,
        used: stats.used,
        gated: stats.gated,
        no_heading: stats.no_heading,
        no_position: stats.no_position,
        late_dropped: stats.late_dropped,
        source_count: stats.source_count,
        pod_offset_ms: stats.pod_offset_ms,
    })
}

fn extract_bbv1(line: &str) -> Option<String> {
    line.find("BBv1 ").map(|idx| line[idx..].trim().to_string())
}

fn apply_bbv1(engine: &mut BearingEngine, kind: char, payload: &str) -> bool {
    match kind {
        'P' => parse_pose(engine, payload),
        'R' => parse_report(engine, payload),
        'S' => parse_sync(engine, payload),
        'H' => parse_health(engine, payload),
        'M' => parse_mute(engine, payload),
        'F' => parse_fade(engine, payload),
        _ => false,
    }
}

fn parse_pose(engine: &mut BearingEngine, payload: &str) -> bool {
    let parts: Vec<&str> = payload.split_whitespace().collect();
    if parts.len() < 8 {
        return false;
    }
    let Ok(t_us) = parts[0].parse::<i64>() else { return false };
    let Ok(mut mask) = parts[1].parse::<u32>() else { return false };
    let (lat, lon, redacted) = match (parts[2], parts[3]) {
        ("<redacted>", _) | (_, "<redacted>") => (0.0, 0.0, true),
        (a, b) => match (a.parse::<f64>(), b.parse::<f64>()) {
            (Ok(lat), Ok(lon)) => (lat, lon, false),
            _ => return false,
        },
    };
    if redacted {
        mask &= !1;
    }
    let agl = parts[4].parse::<f32>().unwrap_or(0.0);
    let yaw = parts[5].parse::<f32>().unwrap_or(0.0);
    let pitch = parts[6].parse::<f32>().unwrap_or(0.0);
    let roll = parts[7].parse::<f32>().unwrap_or(0.0);
    engine.push_pose(t_us, mask, lat, lon, agl, yaw, pitch, roll);
    true
}

fn parse_hex64(s: &str) -> Option<u64> {
    if s == "0" {
        Some(0)
    } else {
        u64::from_str_radix(s, 16).ok()
    }
}

fn parse_report(engine: &mut BearingEngine, payload: &str) -> bool {
    let parts: Vec<&str> = payload.split_whitespace().collect();
    if parts.len() < 10 {
        return false;
    }
    let Ok(arrival) = parts[0].parse::<i64>() else { return false };
    let Ok(window) = parts[1].parse::<u32>() else { return false };
    let Ok(seq) = parts[2].parse::<i32>() else { return false };
    let Ok(flags) = parts[3].parse::<i32>() else { return false };
    let Ok(roll) = parts[4].parse::<i32>() else { return false };
    let Ok(pitch) = parts[5].parse::<i32>() else { return false };
    let Ok(backlog) = parts[6].parse::<i32>() else { return false };
    let Ok(fmt) = parts[7].parse::<i32>() else { return false };
    let Ok(trunc) = parts[8].parse::<i32>() else { return false };
    let Ok(n) = parts[9].parse::<usize>() else { return false };
    if n > 3 {
        return false;
    }
    let mut sources = Vec::new();
    let mut i = 10;
    for _ in 0..n {
        if i + 12 > parts.len() {
            return false;
        }
        let Some(addr) = parse_hex64(parts[i + 1]) else { return false };
        sources.push(BearingReportSource {
            src_id: parts[i].parse().unwrap_or(0),
            addr_key: addr,
            rssi_port: parts[i + 2].parse().unwrap_or(-128),
            rssi_stbd: parts[i + 3].parse().unwrap_or(-128),
            peak_rssi: parts[i + 4].parse().unwrap_or(-128),
            hits_port: parts[i + 5].parse().unwrap_or(0),
            hits_stbd: parts[i + 6].parse().unwrap_or(0),
            age_ms: parts[i + 7].parse().unwrap_or(0),
            is_new: parts[i + 8] != "0",
            linked: parts[i + 9] != "0",
            pod_class: parts[i + 10].parse().unwrap_or(0),
            company_id: parts[i + 11].parse().unwrap_or(0),
        });
        i += 12;
    }
    engine.push_report(
        arrival,
        window,
        seq,
        flags,
        roll,
        pitch,
        backlog != 0,
        fmt,
        trunc != 0,
        &sources,
    );
    true
}

fn parse_sync(engine: &mut BearingEngine, payload: &str) -> bool {
    let parts: Vec<&str> = payload.split_whitespace().collect();
    if parts.len() < 4 {
        return false;
    }
    let (Ok(t1), Ok(t2), Ok(t3), Ok(t4)) = (
        parts[0].parse::<i64>(),
        parts[1].parse::<u32>(),
        parts[2].parse::<u32>(),
        parts[3].parse::<i64>(),
    ) else {
        return false;
    };
    engine.push_time_sync(t1, t2, t3, t4);
    true
}

fn parse_health(engine: &mut BearingEngine, payload: &str) -> bool {
    let parts: Vec<&str> = payload.split_whitespace().collect();
    if parts.len() < 4 {
        return false;
    }
    let Ok(t) = parts[0].parse::<i64>() else { return false };
    let Ok(role) = parts[1].parse::<u8>() else { return false };
    let Ok(up) = parts[2].parse::<u32>() else { return false };
    let known = parts[3] != "unknown";
    let lost = if known { parts[3].parse().unwrap_or(0) } else { 0 };
    engine.push_health(t, role, up, known, lost);
    true
}

fn parse_mute(engine: &mut BearingEngine, payload: &str) -> bool {
    let parts: Vec<&str> = payload.split_whitespace().collect();
    if parts.len() < 3 {
        return false;
    }
    let Some(key) = parse_hex64(parts[1]) else { return false };
    engine.set_muted(key, parts[2] != "0");
    true
}

fn parse_fade(engine: &mut BearingEngine, payload: &str) -> bool {
    let parts: Vec<&str> = payload.split_whitespace().collect();
    if parts.len() < 3 {
        return false;
    }
    let Ok(tot) = parts[1].parse::<f32>() else { return false };
    let Ok(shp) = parts[2].parse::<f32>() else { return false };
    engine.set_fade(tot, shp);
    true
}

pub fn replay_framelog_path(path: &Path) -> Result<FrameLogReplay, String> {
    let text = fs::read_to_string(path).map_err(|e| e.to_string())?;
    Ok(replay_framelog(&text))
}

pub fn replay_framelog(text: &str) -> FrameLogReplay {
    let mut lines = 0u64;
    let mut frames = 0u64;
    let mut counts = std::collections::BTreeMap::<String, u64>::new();
    for raw in text.lines() {
        lines += 1;
        if let Some(kind) = frame_type(raw) {
            frames += 1;
            *counts.entry(kind).or_insert(0) += 1;
        }
    }
    FrameLogReplay {
        lines,
        frames,
        types: counts.into_iter().collect(),
    }
}

fn frame_type(line: &str) -> Option<String> {
    // BtrxFrameLog lines look like: "STEER seq=12 pod=... flags=..."
    // Session logs wrap them with timestamps and "rx "/"tx " prefixes.
    let trimmed = line.trim();
    let body = trimmed
        .rsplit_once(" rx ")
        .map(|(_, rest)| rest)
        .or_else(|| trimmed.rsplit_once(" tx ").map(|(_, rest)| rest))
        .unwrap_or(trimmed);
    let token = body.split_whitespace().next()?;
    if token.chars().all(|c| c.is_ascii_uppercase() || c.is_ascii_digit() || c == '_')
        && body.contains(" seq=")
    {
        Some(token.to_string())
    } else {
        None
    }
}

pub fn run_display_gate_vectors(path: &Path) -> Result<VectorResult, String> {
    let text = fs::read_to_string(path).map_err(|e| e.to_string())?;
    let mut passed = 0;
    let mut failed = 0;
    let mut failures = Vec::new();
    for (lineno, raw) in text.lines().enumerate() {
        let line = raw.trim();
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        let parts: Vec<&str> = line.split('\t').collect();
        if parts.len() < 3 {
            failed += 1;
            failures.push(format!("line {}: expected 3 tab fields", lineno + 1));
            continue;
        }
        let value = if parts[0] == "nan" {
            f64::NAN
        } else {
            parts[0].parse::<f64>().unwrap_or(f64::NAN)
        };
        let previously = parts[1] == "1" || parts[1].eq_ignore_ascii_case("true");
        let expect = parts[2] == "1" || parts[2].eq_ignore_ascii_case("true");
        let got = estimate_display_allows(value, previously);
        if got == expect {
            passed += 1;
        } else {
            failed += 1;
            failures.push(format!(
                "line {}: {} previously={} expected {} got {}",
                lineno + 1,
                parts[0],
                previously,
                expect,
                got
            ));
        }
    }
    Ok(VectorResult {
        name: path.display().to_string(),
        passed,
        failed,
        failures,
    })
}

/// Kotlin/Swift legacy display-gate, used by the host diff when the platform
/// sources are evaluated independently of Rust.
pub fn legacy_display_allows(plus_minus_2s_m: f64, previously_shown: bool) -> bool {
    let limit = if previously_shown { 110.0 } else { 100.0 };
    plus_minus_2s_m.is_finite() && plus_minus_2s_m <= limit
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn framelog_counts_steer() {
        let log = "12:00 rx STEER seq=1 pod=00000001 flags=-\nnoise\n";
        let out = replay_framelog(log);
        assert_eq!(out.frames, 1);
        assert_eq!(out.types, vec![("STEER".into(), 1)]);
    }
}
