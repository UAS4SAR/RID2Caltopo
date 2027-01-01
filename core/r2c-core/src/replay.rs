//! Parsers and runners for BBv1 logs, BtrxFrameLog lines, and shared vectors.

use crate::bearing::{BearingEngine, BearingReportSource, BearingStats};
use crate::display_gate::estimate_display_allows;
use crate::fits::{fit_with_path, meters_between, FitPath, FitRay};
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

#[derive(Clone, Debug, Serialize)]
pub struct FitSample {
    pub src_id: u32,
    pub key: u64,
    pub rays: usize,
    pub android_spread_deg: f64,
    pub android: Option<FitOut>,
    pub ipad: Option<FitOut>,
    pub winner: Option<FitOut>,
    pub winner_vs_android_m: Option<f64>,
    pub winner_vs_ipad_m: Option<f64>,
    pub expected: Vec<String>,
}

#[derive(Clone, Debug, Serialize)]
pub struct FitOut {
    pub lat: f64,
    pub lon: f64,
    pub major_m: f64,
    pub minor_m: f64,
    pub axis_deg: f64,
}

#[derive(Clone, Debug, Serialize)]
pub struct FitReplay {
    pub sources: Vec<FitSample>,
    pub expected_diffs: u64,
    pub unexpected_diffs: u64,
    pub notes: Vec<String>,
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

pub fn replay_bbv1_fits_path(path: &Path) -> Result<FitReplay, String> {
    let text = fs::read_to_string(path).map_err(|e| e.to_string())?;
    replay_bbv1_fits(&text)
}

pub fn replay_bbv1_fits(text: &str) -> Result<FitReplay, String> {
    let mut engine = BearingEngine::create(*b"replay\0\0\0\0\0\0\0\0\0\0", 600.0, 1.0)?;
    let mut next_tick: Option<i64> = None;
    let mut books: std::collections::BTreeMap<u32, Vec<FitRay>> = std::collections::BTreeMap::new();
    let mut addr_books: std::collections::BTreeMap<u64, Vec<FitRay>> = std::collections::BTreeMap::new();
    let mut last_src0: std::collections::BTreeMap<u64, u32> = std::collections::BTreeMap::new();
    let mut estimate_now: std::collections::BTreeMap<u32, bool> = std::collections::BTreeMap::new();
    let mut apex: std::collections::BTreeMap<u32, (f64, f64)> = std::collections::BTreeMap::new();

    let mut ingest = |engine: &mut BearingEngine| {
        for ray in engine.copy_rays() {
            estimate_now.insert(ray.src_id as u32, ray.estimate_valid);
            if !ray.ray_valid {
                continue;
            }
            let obs = FitRay::steer(ray.apex_lat, ray.apex_lon, ray.bearing_deg as f64, ray.t_us / 1000);
            apex.insert(ray.src_id as u32, (ray.apex_lat, ray.apex_lon));
            if ray.src_id == 0 {
                last_src0.insert(ray.key, 0);
                push_ray(addr_books.entry(ray.key).or_default(), obs);
            } else {
                push_ray(books.entry(ray.src_id as u32).or_default(), obs);
            }
        }
    };

    for raw in text.lines() {
        let Some(line) = extract_bbv1(raw) else { continue };
        if line.len() < 7 {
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
                if engine.tick(*tick).unwrap_or(false) {
                    ingest(&mut engine);
                }
                *tick += 200_000;
            }
        }
        let _ = apply_bbv1(&mut engine, kind, payload);
    }
    if let Some(mut tick) = next_tick {
        for _ in 0..100 {
            if engine.tick(tick).unwrap_or(false) {
                ingest(&mut engine);
            }
            tick += 200_000;
        }
    }

    let mut sources = Vec::new();
    let mut expected_diffs = 0u64;
    let mut unexpected_diffs = 0u64;
    let now_ms = next_tick.unwrap_or(0) / 1000;

    for (src_id, rays) in &books {
        if estimate_now.get(src_id).copied().unwrap_or(false) {
            continue;
        }
        let (alat, alon) = apex.get(src_id).copied().unwrap_or((f64::NAN, f64::NAN));
        let sample = compare_fits(*src_id, 0, rays, Some(alat), Some(alon), now_ms);
        expected_diffs += sample.expected.len() as u64;
        if sample.expected.is_empty()
            && (sample.android.is_some() != sample.winner.is_some()
                || centers_differ(&sample.android, &sample.winner))
        {
            unexpected_diffs += 1;
        }
        sources.push(sample);
    }
    for (key, rays) in &addr_books {
        let sample = compare_fits(0, *key, rays, None, None, now_ms);
        expected_diffs += sample.expected.len() as u64;
        sources.push(sample);
    }

    Ok(FitReplay {
        sources,
        expected_diffs,
        unexpected_diffs,
        notes: vec![
            "Gap 1: winner center uses the iPad perpendicular normal, so Android legacy centers move.".into(),
            "Gap 2: winner size stays on the Android 30-700 m rule; axis comes from the iPad fit.".into(),
            "Gap 3: src_id 0 sources get no winner ellipse; iPad legacy may still fit them.".into(),
            "Display gate stays 100 m / 110 m on every path.".into(),
        ],
    })
}

fn push_ray(book: &mut Vec<FitRay>, obs: FitRay) {
    if let Some(last) = book.last() {
        if last.t_ms == obs.t_ms && last.lat == obs.lat && last.lon == obs.lon && last.bearing_deg == obs.bearing_deg {
            return;
        }
    }
    book.push(obs);
    if book.len() > 64 {
        book.remove(0);
    }
}

fn fit_out(path: FitPath, src_id: u32, rays: &[FitRay], apex_lat: Option<f64>, apex_lon: Option<f64>, now_ms: i64) -> Option<FitOut> {
    fit_with_path(path, src_id, rays, apex_lat, apex_lon, now_ms, true).map(|f| FitOut {
        lat: f.lat,
        lon: f.lon,
        major_m: f.major_m,
        minor_m: f.minor_m,
        axis_deg: f.axis_deg,
    })
}

fn compare_fits(
    src_id: u32,
    key: u64,
    rays: &[FitRay],
    apex_lat: Option<f64>,
    apex_lon: Option<f64>,
    now_ms: i64,
) -> FitSample {
    let android = fit_out(FitPath::AndroidLegacy, src_id, rays, apex_lat, apex_lon, now_ms);
    let ipad = fit_out(FitPath::IpadLegacy, src_id, rays, apex_lat, apex_lon, now_ms);
    let winner = fit_out(FitPath::Winner, src_id, rays, apex_lat, apex_lon, now_ms);
    let mut expected = Vec::new();
    if src_id == 0 && winner.is_none() && ipad.is_some() {
        expected.push("gap3: src_id 0 keeps no winner ellipse; iPad legacy fitted one".into());
    }
    if centers_differ(&android, &winner) {
        expected.push("gap1: winner center follows the iPad perpendicular fit".into());
    }
    if axis_or_size_differ(&android, &winner) || axis_or_size_differ(&ipad, &winner) {
        expected.push("gap2: winner size is Android's rule; axis is the iPad fitted axis".into());
    }
    FitSample {
        src_id,
        key,
        rays: rays.len(),
        android_spread_deg: crate::fits::android_spread(rays),
        winner_vs_android_m: match (&android, &winner) {
            (Some(a), Some(w)) => Some(meters_between(a.lat, a.lon, w.lat, w.lon)),
            _ => None,
        },
        winner_vs_ipad_m: match (&ipad, &winner) {
            (Some(a), Some(w)) => Some(meters_between(a.lat, a.lon, w.lat, w.lon)),
            _ => None,
        },
        android,
        ipad,
        winner,
        expected,
    }
}

fn centers_differ(a: &Option<FitOut>, b: &Option<FitOut>) -> bool {
    match (a, b) {
        (Some(x), Some(y)) => meters_between(x.lat, x.lon, y.lat, y.lon) > 1.0,
        (None, None) => false,
        _ => true,
    }
}

fn axis_or_size_differ(a: &Option<FitOut>, b: &Option<FitOut>) -> bool {
    match (a, b) {
        (Some(x), Some(y)) => (x.major_m - y.major_m).abs() > 0.5 || (x.axis_deg - y.axis_deg).abs() > 1.0,
        _ => false,
    }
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

pub fn run_caltopo_vectors(path: &Path) -> Result<VectorResult, String> {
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
        let opt = |value: &str| -> String {
            if value == "-" {
                String::new()
            } else {
                value.to_string()
            }
        };
        let ok = match parts.first().copied() {
            Some("unavailable") if parts.len() >= 4 => {
                crate::caltopo::is_unavailable(parts[1].parse().unwrap_or(0), parts[2] == "1") == (parts[3] == "1")
            }
            Some("message") if parts.len() >= 5 => {
                crate::caltopo::error_message(parts[1].parse().unwrap_or(0), parts[2] == "1", parts[3] == "1") == parts[4]
            }
            Some("google") if parts.len() >= 3 => crate::caltopo::is_google_sign_in(parts[1]) == (parts[2] == "1"),
            Some("embedded") if parts.len() >= 3 => crate::caltopo::allows_embedded(parts[1]) == (parts[2] == "1"),
            Some("fullread") if parts.len() >= 4 => {
                crate::caltopo::is_full_map_read(parts[1], parts[2]) == (parts[3] == "1")
            }
            Some("mapkey") if parts.len() >= 4 => {
                crate::caltopo::map_key(parts[1], parts[2]).as_deref() == Some(parts[3])
            }
            Some("afterdelete") if parts.len() >= 4 => {
                let (terminal, success, verify, auth) =
                    crate::caltopo::marker_after_delete(parts[1].parse().unwrap_or(0), parts[2] == "1");
                format!("{},{},{},{}", terminal as i32, success as i32, verify as i32, auth as i32) == parts[3]
            }
            Some("delay") if parts.len() >= 3 => {
                crate::caltopo::cleanup_delay_ms(parts[1].parse().unwrap_or(0)) == parts[2].parse().unwrap_or(-1)
            }
            Some("clear") if parts.len() >= 4 => {
                crate::caltopo::cleanup_clear_journal(parts[1].parse().unwrap_or(0), parts[2] == "1") == (parts[3] == "1")
            }
            Some("scope") if parts.len() >= 3 => {
                let personal = if parts[1].is_empty() { Some("") } else if parts[1] == "-" { None } else { Some(parts[1]) };
                crate::caltopo::destination_scope(personal, parts[2]) == parts.get(3).copied().unwrap_or("")
            }
            Some("refresh") if parts.len() >= 4 => {
                crate::caltopo::full_artifact_refresh_required(parts[1].parse().unwrap_or(0), parts[2] == "1")
                    == (parts[3] == "1")
            }
            _ if parts.len() >= 7 => {
                let known_text = opt(parts[3]);
                let known: Vec<String> = known_text
                    .split(',')
                    .filter(|id| !id.is_empty())
                    .map(str::to_string)
                    .collect();
                let usable = crate::caltopo::team_usable(parts[4] == "1", parts[5] == "1");
                crate::caltopo::resolve_open_profile_id(
                    &opt(parts[0]),
                    parts[1] == "1",
                    &opt(parts[2]),
                    &known,
                    usable,
                ) == parts[6]
            }
            _ => false,
        };
        if ok {
            passed += 1;
        } else {
            failed += 1;
            failures.push(format!("line {}: {line}", lineno + 1));
        }
    }
    Ok(VectorResult {
        name: path.display().to_string(),
        passed,
        failed,
        failures,
    })
}

pub fn run_clue_vectors(path: &Path) -> Result<VectorResult, String> {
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
        let blank = |value: &str| -> Option<String> {
            if value == "-" {
                None
            } else {
                Some(value.to_string())
            }
        };
        let ok = match parts.first().copied() {
            Some("timeout") if parts.len() >= 3 => {
                crate::clues::photo_upload_timeout_seconds(parts[1].parse().unwrap_or(0))
                    == parts[2].parse().unwrap_or(-1)
            }
            Some("budget") if parts.len() >= 3 => {
                crate::clues::attempt_budget_seconds(parts[1].parse().unwrap_or(0))
                    == parts[2].parse().unwrap_or(-1)
            }
            Some("backoff") if parts.len() >= 3 => {
                crate::clues::backoff_delay_ms(parts[1].parse().unwrap_or(0)) == parts[2].parse().unwrap_or(-1)
            }
            Some("probe") if parts.len() >= 6 => {
                crate::clues::decide_probe(parts[1] == "1", parts[2] == "1", parts[3] == "1", parts[4] == "1")
                    == parts[5]
            }
            Some("folder") if parts.len() >= 4 => {
                crate::clues::folder_titles_match(Some(parts[1]), Some(parts[2])) == (parts[3] == "1")
            }
            Some("send") if parts.len() >= 5 => {
                crate::clues::folder_id_for_send(
                    parts[1] == "1",
                    blank(parts[2]).as_deref(),
                    blank(parts[3]).as_deref(),
                ) == blank(parts[4])
            }
            Some("marker") if parts.len() >= 2 => crate::clues::marker_json(
                "m1", "Clue", "note", 10, 39.0, -75.0, None,
            )
            .starts_with(parts[1]),
            Some("live") if parts.len() >= 2 => crate::clues::live_track_json(
                "track", "Drone", None, None, "FLEET:key-remote", Some("zone"),
            )
            .contains(parts[1]),
            Some("restart") if parts.len() >= 5 => {
                crate::clues::restart_should_recover(parts[1] == "1", parts[2].parse().unwrap_or(0), parts[3])
                    == (parts[4] == "1")
            }
            Some("shape") if parts.len() >= 2 => crate::clues::shape_archive_json(
                "s1", "Drone", "fold", "10", "[]", 0, None,
            )
            .contains(parts[1]),
            Some("initial") if parts.len() >= 4 => {
                crate::clues::awaiting_initial_decision(parts[1] == "1", parts[2] == "1") == parts[3]
            }
            Some("cold") if parts.len() >= 4 => {
                crate::clues::awaiting_cold_load_decision(parts[1], parts[2] == "1") == parts[3]
            }
            Some("bind") if parts.len() >= 8 => {
                crate::clues::awaiting_can_bind_open_review(
                    parts[1] == "1",
                    parts[2],
                    parts[3] == "1",
                    parts[4] == "1",
                    parts[5] == "1",
                    parts[6] == "1",
                ) == (parts[7] == "1")
            }
            Some("finish") if parts.len() >= 7 => {
                crate::clues::awaiting_finish_decision(
                    parts[1],
                    parts[2] == "1",
                    parts[3] == "1",
                    parts[4] == "1",
                    parts[5] == "1",
                ) == parts[6]
            }
            _ => false,
        };
        if ok {
            passed += 1;
        } else {
            failed += 1;
            failures.push(format!("line {}: {line}", lineno + 1));
        }
    }
    Ok(VectorResult {
        name: path.display().to_string(),
        passed,
        failed,
        failures,
    })
}

pub fn run_stage6_vectors(path: &Path) -> Result<VectorResult, String> {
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
        let ok = match parts.first().copied() {
            Some("retry") if parts.len() >= 5 => {
                let got = crate::tracker::retry_delay(
                    parts[1].parse().unwrap_or(0),
                    parts[2] == "1",
                    parts[3] == "1",
                    true,
                );
                got.0 == parts[4].parse().unwrap_or(-1)
            }
            Some("hello_timeout") if parts.len() >= 4 => {
                crate::tracker::hello_ack_timeout_ms(parts[1] == "1", parts[2] == "1")
                    == parts[3].parse().unwrap_or(-1)
            }
            Some("tablet") if parts.len() >= 4 => {
                crate::tracker::tablet_code(parts[1], parts[2]) == parts[3]
            }
            Some("stream") if parts.len() >= 5 => {
                crate::tracker::stream_code(parts[1], parts[2], parts[3]) == parts[4]
            }
            Some("ws") if parts.len() >= 3 => crate::tracker::websocket_url(parts[1]) == parts[2],
            Some("standby") if parts.len() >= 3 => {
                crate::tracker::standby_delay_ms(parts[1].parse().unwrap_or(0)) == parts[2].parse().unwrap_or(-1)
            }
            Some("owner") if parts.len() >= 3 => {
                let owner = crate::tracker::select_owner(&[
                    crate::tracker::OwnershipObservation {
                        observer_guid: "alpha".into(),
                        dist_m: 20.0,
                        first_seen_ts: 100,
                        expired: false,
                        caltopo_rtt_ms: 900,
                    },
                    crate::tracker::OwnershipObservation {
                        observer_guid: "bravo".into(),
                        dist_m: 200.0,
                        first_seen_ts: 50,
                        expired: false,
                        caltopo_rtt_ms: 100,
                    },
                ]);
                owner.map(|o| o.0).as_deref() == Some(parts[2])
            }
            Some("type") if parts.len() >= 3 => {
                crate::tracker::message_type(parts[1]).as_deref() == Some(parts[2])
            }
            Some("decode") if parts.len() >= 3 => {
                crate::tracker_wire::decode_client_message(parts[1])
                    .map(|msg| msg.message_type)
                    .as_deref()
                    == Some(parts[2])
            }
            Some("hello") if parts.len() >= 4 => {
                let json = crate::tracker_wire::encode_hello(&crate::tracker_wire::HelloFields {
                    map_id: parts[1],
                    zone_id: parts[2],
                    name: "Alpha",
                    device_model: "Pixel",
                    platform: "android",
                    lat: Some(39.1),
                    lon: Some(-104.2),
                    app_version: "2.7.0",
                    app_version_code: 504,
                    functionality_release: 148,
                    caltopo_rtt_ms: 750,
                    btrx_active: None,
                });
                json.starts_with(parts[3]) && json.contains("\"trackerFunctionalityRelease\":148")
            }
            Some("enroll") if parts.len() >= 3 => {
                crate::tracker_wire::is_enrollment_url(parts[1]) == (parts[2] == "1")
            }
            Some("reauth") if parts.len() >= 3 => {
                crate::tracker_wire::trusted_reauth_url(parts[1]) == (parts[2] == "1")
            }
            Some("lease") if parts.len() >= 4 => {
                crate::tracker_wire::lease_is_stale(parts[1].parse().unwrap_or(0), parts[2].parse().ok())
                    == (parts[3] == "1")
            }
            Some("hb") if parts.len() >= 5 => {
                crate::tracker_wire::heartbeat_ack_decision(
                    parts[1].parse().unwrap_or(0),
                    parts[2].parse().unwrap_or(0),
                    parts[3].parse().unwrap_or(0),
                ) == parts[4]
            }
            Some("throttle") if parts.len() >= 6 => {
                crate::tracker_wire::sighting_throttled(
                    parts[1] == "1",
                    parts[2].parse().ok(),
                    parts[3].parse().unwrap_or(0),
                    parts[4].parse().unwrap_or(0),
                ) == (parts[5] == "1")
            }
            _ => false,
        };
        if ok {
            passed += 1;
        } else {
            failed += 1;
            failures.push(format!("line {}: {line}", lineno + 1));
        }
    }
    Ok(VectorResult {
        name: path.display().to_string(),
        passed,
        failed,
        failures,
    })
}

pub fn run_stage45_vectors(path: &Path) -> Result<VectorResult, String> {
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
        let ok = match parts.first().copied() {
            Some("sheet") if parts.len() >= 4 => {
                crate::publisher::sheet_title(Some(parts[1]), parts[2]) == parts[3]
            }
            Some("sheet_id") if parts.len() >= 5 => {
                crate::publisher::deterministic_sheet_id(parts[1], parts[2], parts[3]) == parts[4]
            }
            Some("shade") if parts.len() >= 4 => {
                let passes = [crate::coverage::CoveragePass {
                    px_per_foot: parts[1].parse().unwrap_or(0.0),
                    dwell_ms: Some(parts[2].parse().unwrap_or(0.0)),
                }];
                let shade = crate::coverage::cell_shade(parts[1].parse().unwrap_or(0.0), 0.0, 10.0, 5.0, 1.5, false, false, &passes);
                shade.shaded == (parts[3] == "1")
            }
            Some("budget") if parts.len() >= 3 => {
                crate::tile_cache::default_limit(parts[1].parse().unwrap_or(0)) == parts[2].parse().unwrap_or(-1)
            }
            Some("offline") if parts.len() >= 4 => {
                crate::tile_cache::allows_offline_download(parts[1], parts[2]) == (parts[3] == "1")
            }
            Some("overzoom") if parts.len() >= 6 => {
                let got = crate::tile_cache::overzoom(
                    parts[1].parse().unwrap_or(0),
                    parts[2].parse().unwrap_or(0),
                    parts[3].parse().unwrap_or(0),
                    parts[4].parse().unwrap_or(0),
                );
                match got {
                    Some(tile) => parts[5] == format!("{},{}", tile.source_x, tile.child_x),
                    None => parts[5] == "none",
                }
            }
            Some("age") if parts.len() >= 3 => {
                crate::tile_cache::cache_age_days(parts[1].parse().unwrap_or(0)) == parts[2].parse().unwrap_or(-1)
            }
            _ => false,
        };
        if ok {
            passed += 1;
        } else {
            failed += 1;
            failures.push(format!("line {}: {line}", lineno + 1));
        }
    }
    Ok(VectorResult {
        name: path.display().to_string(),
        passed,
        failed,
        failures,
    })
}

pub fn run_stage3b_vectors(path: &Path) -> Result<VectorResult, String> {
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
        let ok = match parts.first().copied() {
            Some("arrow") if parts.len() >= 3 => {
                crate::pinpoint::arrow_of(parts[1].parse().ok()) == parts[2]
            }
            Some("bars") if parts.len() >= 3 => {
                crate::pinpoint::bars_of(parts[1].parse().ok()) == parts[2].parse().unwrap_or(-1)
            }
            Some("ota") if parts.len() >= 3 => {
                let nodes: Vec<u8> = parts[1].split(',').filter_map(|s| s.parse().ok()).collect();
                let got: Vec<String> = crate::ota::ordered_nodes(&nodes).iter().map(|n| n.to_string()).collect();
                got.join(",") == parts[2]
            }
            Some("ota_block") if parts.len() >= 5 => {
                let nodes: Vec<u8> = parts[1].split(',').filter_map(|s| s.parse().ok()).collect();
                let port = u16::from_str_radix(parts[2], 16).ok();
                let bundled = u16::from_str_radix(parts[3], 16).unwrap_or(0);
                let blocked = crate::ota::starboard_blocked_by_port(&nodes, port, bundled);
                blocked == (parts[4] == "1")
            }
            Some("gate") if parts.len() >= 6 => {
                let has_sei = parts[2] == "1";
                let pitch: f64 = parts[3].parse().unwrap_or(0.0);
                let agl: f64 = parts[4].parse().unwrap_or(0.0);
                crate::coverage::gate(true, has_sei, 39.0, -121.0, 0.0, pitch, 70.0, Some(agl), -20.0) == parts[5]
            }
            Some("cell") if parts.len() >= 8 => {
                let (ix, iy) = crate::coverage::cell_index(
                    parts[1].parse().unwrap_or(0.0),
                    parts[2].parse().unwrap_or(0.0),
                    parts[3].parse().unwrap_or(0.0),
                    parts[4].parse().unwrap_or(0.0),
                    parts[5].parse().unwrap_or(5.0),
                );
                ix == parts[6].parse().unwrap_or(-1) && iy == parts[7].parse().unwrap_or(-1)
            }
            Some("sector") if parts.len() >= 3 => {
                crate::coverage::sector_for_heading(parts[1].parse().unwrap_or(0.0)) == parts[2].parse().unwrap_or(-1)
            }
            Some("view") if parts.len() >= 3 => {
                (crate::coverage::clamp_view_depth(parts[1].parse().unwrap_or(0.0)) - parts[2].parse::<f64>().unwrap_or(-1.0)).abs()
                    < 1e-9
            }
            _ => false,
        };
        if ok {
            passed += 1;
        } else {
            failed += 1;
            failures.push(format!("line {}: {line}", lineno + 1));
        }
    }
    Ok(VectorResult {
        name: path.display().to_string(),
        passed,
        failed,
        failures,
    })
}

pub fn run_protocol_vectors(path: &Path) -> Result<VectorResult, String> {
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
        let ok = match parts.first().copied() {
            Some("crc") if parts.len() >= 3 => {
                let got = crate::protocol::crc16(parts[1].as_bytes());
                u16::from_str_radix(parts[2], 16).ok() == Some(got)
            }
            Some("frame") if parts.len() >= 3 => {
                let Some(raw) = crate::protocol::from_hex(parts[2]) else {
                    failures.push(format!("line {}: bad hex", lineno + 1));
                    failed += 1;
                    continue;
                };
                match crate::protocol::decode_frame(&raw) {
                    Ok(frame) => {
                        let again = crate::protocol::encode_frame(
                            frame.msg_type,
                            frame.seq,
                            frame.pod_id,
                            frame.flags,
                            &frame.payload,
                        )
                        .ok();
                        crate::protocol::type_name(frame.msg_type) == parts[1]
                            && again.as_deref() == Some(raw.as_slice())
                    }
                    Err(_) => false,
                }
            }
            Some("presence") if parts.len() >= 3 => {
                let age: f32 = parts[1].parse().unwrap_or(f32::NAN);
                let expect: f32 = parts[2].parse().unwrap_or(f32::NAN);
                (crate::display::presence(age) - expect).abs() < 1e-5
            }
            Some("mute_limit") if parts.len() >= 3 => {
                let build = if parts[1] == "none" {
                    None
                } else {
                    u16::from_str_radix(parts[1], 16).ok()
                };
                crate::mute::limit_for_build(build) == parts[2].parse().unwrap_or(0)
            }
            Some("accept") if parts.len() >= 7 => {
                let backlog = parts[1] == "1";
                let paired = if parts[2] == "none" {
                    None
                } else {
                    parts[2].parse().ok()
                };
                let kind = crate::desk_pod::accepts_pod_traffic(
                    backlog,
                    paired,
                    parts[3].parse().unwrap_or(0),
                    parts[4].parse().unwrap_or(0),
                    parts[5].parse().unwrap_or(0),
                );
                let name = match kind {
                    crate::desk_pod::AcceptKind::Accept => "ACCEPT",
                    crate::desk_pod::AcceptKind::Backlog => "BACKLOG",
                    crate::desk_pod::AcceptKind::Unpaired => "UNPAIRED",
                    crate::desk_pod::AcceptKind::OtherNode => "OTHER_NODE",
                    crate::desk_pod::AcceptKind::PodIdMismatch => "POD_ID_MISMATCH",
                };
                name == parts[6]
            }
            _ => {
                failures.push(format!("line {}: unrecognized vector", lineno + 1));
                failed += 1;
                continue;
            }
        };
        if ok {
            passed += 1;
        } else {
            failed += 1;
            failures.push(format!("line {}: {line}", lineno + 1));
        }
    }
    Ok(VectorResult {
        name: path.display().to_string(),
        passed,
        failed,
        failures,
    })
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

pub fn run_notam_vectors(path: &Path) -> Result<VectorResult, String> {
        run_named_vectors(path, |parts| match parts.first().copied() {
            Some("stale") if parts.len() >= 5 => {
                crate::notam::is_stale(parts[1].parse().unwrap_or(0), parts[2].parse().unwrap_or(0), parts[3].parse().unwrap_or(0))
                    == (parts[4] == "1")
            }
            Some("keep") if parts.len() >= 5 => {
                let distance = if parts[2] == "-" { None } else { parts[2].parse().ok() };
                crate::notam::keep_in_radius(parts[1] == "1", distance, parts[3].parse().unwrap_or(0)) == (parts[4] == "1")
            }
            Some("chip") if parts.len() >= 7 => {
                crate::notam::chip_severity(parts[1] == "1", parts[2] == "1", parts[3] == "1", parts[4] == "1", parts[5] == "1")
                    == parts[6]
            }
            Some("label") if parts.len() >= 8 => {
                let restricted = if parts[5] == "-" { None } else { Some(parts[5]) };
                let notice = if parts[6] == "-" { None } else { Some(parts[6]) };
                crate::notam::chip_label(parts[1] == "1", parts[2] == "1", parts[3] == "1", parts[4].parse().unwrap_or(0), restricted, notice)
                    == parts[7]
            }
            Some("landsev") if parts.len() >= 6 => {
                crate::notam::land_severity(parts[1] == "1", parts[2] == "1", parts[3] == "1", parts[4] == "1") == parts[5]
            }
            Some("landlabel") if parts.len() >= 7 => {
                crate::notam::land_chip_label(parts[1] == "1", parts[2] == "1", parts[3] == "1", parts[4].parse().unwrap_or(0), parts[5] == "1")
                    == parts[6]
            }
            Some("retrydelay") if parts.len() >= 3 => {
                crate::notam::airspace_retry_delay_ms(parts[1].parse().unwrap_or(0)) == parts[2].parse().unwrap_or(-1)
            }
            _ => false,
        })
    }

    pub fn run_config_vectors(path: &Path) -> Result<VectorResult, String> {
        run_named_vectors(path, |parts| match parts.first().copied() {
            Some("apply") if parts.len() >= 8 => {
                crate::config::needs_apply(
                    parts[1].parse().unwrap_or(0),
                    parts[2].parse().unwrap_or(0),
                    parts[3].parse().unwrap_or(0),
                    parts[4] == "1",
                    Some(parts[5]),
                    parts[6],
                ) == (parts[7] == "1")
            }
            Some("label") if parts.len() >= 4 => crate::config::app_version_label(parts[1], parts[2]) == parts[3],
            _ => false,
        })
    }

    pub fn run_alerts_vectors(path: &Path) -> Result<VectorResult, String> {
        run_named_vectors(path, |parts| match parts.first().copied() {
            Some("altitude") if parts.len() >= 4 => {
                crate::alerts::altitude_color(parts[1].parse().ok(), parts[2].parse().unwrap_or(0.0)) == parts[3]
            }
            Some("distance") if parts.len() >= 4 => {
                crate::alerts::distance_color(parts[1].parse().ok(), parts[2].parse().unwrap_or(0.0)) == parts[3]
            }
            Some("proximity") if parts.len() >= 5 => {
                crate::alerts::proximity_color(parts[1].parse().ok(), parts[2].parse().unwrap_or(0.0), parts[3] == "1") == parts[4]
            }
            Some("wifi") if parts.len() >= 4 => {
                crate::alerts::wifi_color(parts[1].parse().ok(), parts[2].parse().unwrap_or(0)) == parts[3]
            }
            Some("bridge") if parts.len() >= 5 => {
                crate::alerts::bridge_color(parts[1].parse().ok(), parts[2] == "1", parts[3].parse().unwrap_or(0.0)) == parts[4]
            }
            Some("announced") if parts.len() >= 5 => {
                crate::alerts::proximity_alarm_announced(parts[1].parse().ok(), parts[2].parse().ok(), parts[3] == "1")
                    == (parts[4] == "1")
            }
            _ => false,
        })
    }

    pub fn run_rid_vectors(path: &Path) -> Result<VectorResult, String> {
        run_named_vectors(path, |parts| match parts.first().copied() {
            Some("basic") if parts.len() >= 3 => {
                let bytes = decode_hex(parts[1]);
                crate::rid::parse_message(&bytes)
                    .and_then(|json| serde_json::from_str::<serde_json::Value>(&json).ok())
                    .and_then(|value| value["payload"]["kind"].as_str().map(str::to_string))
                    .as_deref()
                    == Some(parts[2])
            }
            _ => false,
        })
    }

    pub fn run_mediamtx_vectors(path: &Path) -> Result<VectorResult, String> {
        run_named_vectors(path, |parts| match parts.first().copied() {
            Some("desired") if parts.len() >= 5 => {
                crate::mediamtx::desired_record(parts[1] == "1", parts[2] == "1", parts[3] == "1") == (parts[4] == "1")
            }
            Some("match") if parts.len() >= 5 => {
                crate::mediamtx::recording_matches(parts[1] == "1", parts[2] == "1", parts[3] == "1") == (parts[4] == "1")
            }
            Some("retry") if parts.len() >= 3 => {
                crate::mediamtx::retry_delay_ms(parts[1].parse().unwrap_or(0)) == parts[2].parse().unwrap_or(-1)
            }
            Some("apply") if parts.len() >= 4 => {
                let conn = if parts[2] == "-" { None } else { Some(parts[2]) };
                crate::mediamtx::should_apply_lifecycle(parts[1], conn) == (parts[3] == "1")
            }
            Some("stopdiag") if parts.len() >= 4 => {
                crate::mediamtx::should_stop_for_rtmp_diagnostic(parts[1], Some(parts[2])) == (parts[3] == "1")
            }
            Some("parse") if parts.len() >= 3 => {
                let result = crate::mediamtx::parse_line_state(crate::mediamtx::ParserState::default(), parts[1]);
                let kind = result.event.as_ref().map(|event| event.event_type.as_str()).unwrap_or("-");
                kind == parts[2]
            }
            _ => false,
        })
    }

    fn run_named_vectors(path: &Path, check: impl Fn(&[&str]) -> bool) -> Result<VectorResult, String> {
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
            if check(&parts) {
                passed += 1;
            } else {
                failed += 1;
                failures.push(format!("line {}: {line}", lineno + 1));
            }
        }
        Ok(VectorResult {
            name: path.display().to_string(),
            passed,
            failed,
            failures,
        })
    }

fn decode_hex(text: &str) -> Vec<u8> {
    (0..text.len())
        .step_by(2)
        .filter_map(|i| u8::from_str_radix(text.get(i..i + 2)?, 16).ok())
        .collect()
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
