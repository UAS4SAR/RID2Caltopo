//! Tracker reconnect, ownership, tablet-link codes, standby, and wire helpers.
//! Android behavior. Transport stays on the platform.

pub const BASE_DELAY_MS: i64 = 2_000;
pub const MAX_DELAY_MS: i64 = 10_000;
pub const HELLO_ACK_OPEN_SOCKET_TIMEOUT_MS: i64 = 30_000;
pub const HELLO_ACK_LEGACY_TIMEOUT_MS: i64 = 10_000;
pub const HEARTBEAT_ACK_TIMEOUT_MS: i64 = 10_000;

pub fn equal_jitter_ms(delay_ms: i64, random_unit: f64) -> i64 {
    let capped = delay_ms.clamp(0, MAX_DELAY_MS);
    let half = capped / 2;
    let span = capped - half;
    let unit = random_unit.clamp(0.0, 1.0);
    let mut jitter = (unit * (span + 1) as f64).floor() as i64;
    if jitter > span {
        jitter = span;
    }
    if jitter < 0 {
        jitter = 0;
    }
    half + jitter
}

/// Returns `(delay_ms, next_delay_ms)`. `commit` advances the ladder.
pub fn retry_delay(next_delay_ms: i64, ack_timeout: bool, legacy_immediate_ack_retry: bool, commit: bool) -> (i64, i64) {
    if ack_timeout && legacy_immediate_ack_retry {
        return (0, next_delay_ms);
    }
    let delay = next_delay_ms;
    let next = if commit {
        (next_delay_ms * 2).min(MAX_DELAY_MS)
    } else {
        next_delay_ms
    };
    (delay, next)
}

pub fn delay_after_open(next_delay_ms: i64, legacy_immediate_ack_retry: bool) -> i64 {
    if legacy_immediate_ack_retry {
        BASE_DELAY_MS
    } else {
        next_delay_ms
    }
}

pub fn hello_ack_timeout_ms(socket_open: bool, legacy_immediate_ack_retry: bool) -> i64 {
    if legacy_immediate_ack_retry || !socket_open {
        HELLO_ACK_LEGACY_TIMEOUT_MS
    } else {
        HELLO_ACK_OPEN_SOCKET_TIMEOUT_MS
    }
}

pub fn hello_ack_timed_out(sent_at_ms: i64, now_ms: i64, socket_open: bool, legacy_immediate_ack_retry: bool) -> bool {
    if sent_at_ms <= 0 || now_ms < sent_at_ms {
        return false;
    }
    now_ms - sent_at_ms > hello_ack_timeout_ms(socket_open, legacy_immediate_ack_retry)
}

pub fn ownership_score(dist_m: f64, caltopo_rtt_ms: i64) -> f64 {
    let prox = 1.0 / (1.0 + dist_m / 200.0);
    let rtt = 1.0 / (1.0 + caltopo_rtt_ms as f64 / 1_000.0);
    0.75 * prox + 0.25 * rtt
}

#[derive(Clone, Debug)]
pub struct OwnershipObservation {
    pub observer_guid: String,
    pub dist_m: f64,
    pub first_seen_ts: i64,
    pub expired: bool,
    pub caltopo_rtt_ms: i64,
}

pub fn select_owner(observations: &[OwnershipObservation]) -> Option<(String, f64, i64)> {
    let mut best: Option<(String, f64, i64)> = None;
    for observation in observations {
        if observation.expired {
            continue;
        }
        let score = ownership_score(observation.dist_m, observation.caltopo_rtt_ms);
        let better = match &best {
            None => true,
            Some((guid, best_score, best_seen)) => {
                score > *best_score
                    || (score == *best_score && observation.first_seen_ts < *best_seen)
                    || (score == *best_score
                        && observation.first_seen_ts == *best_seen
                        && observation.observer_guid < *guid)
            }
        };
        if better {
            best = Some((observation.observer_guid.clone(), score, observation.first_seen_ts));
        }
    }
    best
}

fn normalize(value: &str) -> String {
    value.trim().to_lowercase()
}

fn sha256(input: &[u8]) -> [u8; 32] {
    let mut h: [u32; 8] = [
        0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19,
    ];
    const K: [u32; 64] = [
        0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
        0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
        0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
        0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
        0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
        0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
        0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
        0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
    ];
    let mut msg = input.to_vec();
    let bit_len = (input.len() as u64).wrapping_mul(8);
    msg.push(0x80);
    while msg.len() % 64 != 56 {
        msg.push(0);
    }
    msg.extend_from_slice(&bit_len.to_be_bytes());
    for chunk in msg.as_chunks::<64>().0 {
        let mut w = [0u32; 64];
        for (i, word) in w.iter_mut().enumerate().take(16) {
            let o = i * 4;
            *word = u32::from_be_bytes([chunk[o], chunk[o + 1], chunk[o + 2], chunk[o + 3]]);
        }
        for i in 16..64 {
            let s0 = w[i - 15].rotate_right(7) ^ w[i - 15].rotate_right(18) ^ (w[i - 15] >> 3);
            let s1 = w[i - 2].rotate_right(17) ^ w[i - 2].rotate_right(19) ^ (w[i - 2] >> 10);
            w[i] = w[i - 16]
                .wrapping_add(s0)
                .wrapping_add(w[i - 7])
                .wrapping_add(s1);
        }
        let (mut a, mut b, mut c, mut d, mut e, mut f, mut g, mut hh) =
            (h[0], h[1], h[2], h[3], h[4], h[5], h[6], h[7]);
        for i in 0..64 {
            let s1 = e.rotate_right(6) ^ e.rotate_right(11) ^ e.rotate_right(25);
            let ch = (e & f) ^ ((!e) & g);
            let temp1 = hh
                .wrapping_add(s1)
                .wrapping_add(ch)
                .wrapping_add(K[i])
                .wrapping_add(w[i]);
            let s0 = a.rotate_right(2) ^ a.rotate_right(13) ^ a.rotate_right(22);
            let maj = (a & b) ^ (a & c) ^ (b & c);
            let temp2 = s0.wrapping_add(maj);
            hh = g;
            g = f;
            f = e;
            e = d.wrapping_add(temp1);
            d = c;
            c = b;
            b = a;
            a = temp1.wrapping_add(temp2);
        }
        h[0] = h[0].wrapping_add(a);
        h[1] = h[1].wrapping_add(b);
        h[2] = h[2].wrapping_add(c);
        h[3] = h[3].wrapping_add(d);
        h[4] = h[4].wrapping_add(e);
        h[5] = h[5].wrapping_add(f);
        h[6] = h[6].wrapping_add(g);
        h[7] = h[7].wrapping_add(hh);
    }
    let mut out = [0u8; 32];
    for (i, word) in h.iter().enumerate() {
        out[i * 4..i * 4 + 4].copy_from_slice(&word.to_be_bytes());
    }
    out
}

fn b64url_prefix(digest: &[u8; 32]) -> String {
    const TABLE: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
    let bytes = &digest[..4];
    let mut out = String::new();
    let mut i = 0;
    while i < bytes.len() {
        let b0 = bytes[i];
        let b1 = if i + 1 < bytes.len() { bytes[i + 1] } else { 0 };
        let b2 = if i + 2 < bytes.len() { bytes[i + 2] } else { 0 };
        out.push(TABLE[(b0 >> 2) as usize] as char);
        out.push(TABLE[(((b0 & 0x03) << 4) | (b1 >> 4)) as usize] as char);
        if i + 1 < bytes.len() {
            out.push(TABLE[(((b1 & 0x0f) << 2) | (b2 >> 6)) as usize] as char);
        }
        if i + 2 < bytes.len() {
            out.push(TABLE[(b2 & 0x3f) as usize] as char);
        }
        i += 3;
    }
    out
}

pub fn tablet_code(organization: &str, tablet_name: &str) -> String {
    let material = format!("/{}/streams/{}", normalize(organization), normalize(tablet_name));
    b64url_prefix(&sha256(material.as_bytes()))
}

pub fn stream_code(organization: &str, tablet_name: &str, video_stream: &str) -> String {
    let material = format!(
        "/{}/streams/{}/{}",
        normalize(organization),
        normalize(tablet_name),
        normalize(video_stream)
    );
    b64url_prefix(&sha256(material.as_bytes()))
}

pub fn recording_code(organization: &str, tablet_name: &str, session_id: &str) -> String {
    let material = format!(
        "/{}/streams/{}/session/{}",
        normalize(organization),
        normalize(tablet_name),
        normalize(session_id)
    );
    b64url_prefix(&sha256(material.as_bytes()))
}

pub fn organization_designator(tracker_url_prefix: &str) -> Option<String> {
    let value = tracker_url_prefix.trim();
    if value.is_empty() {
        return None;
    }
    let path = value.split("://").nth(1).unwrap_or(value);
    let path = path.split_once('/').map(|(_, rest)| rest).unwrap_or("");
    path.split('/')
        .rev()
        .map(str::trim)
        .find(|segment| !segment.is_empty())
        .map(|segment| segment.to_lowercase())
}

/// Android websocket URL: trim slashes, swap http(s) to ws(s), append `/ws/r2c`.
pub fn websocket_url(tracker_url_prefix: &str) -> String {
    let mut url = tracker_url_prefix.trim().trim_end_matches('/').to_string();
    if let Some(rest) = url.strip_prefix("https://") {
        url = format!("wss://{rest}");
    } else if let Some(rest) = url.strip_prefix("http://") {
        url = format!("ws://{rest}");
    }
    format!("{url}/ws/r2c")
}

pub fn standby_delay_ms(advertised_seconds: i64) -> i64 {
    (advertised_seconds * 1_000).clamp(5_000, 3_600_000)
}

pub fn startup_block_reason(state: &str) -> Option<&'static str> {
    match state {
        "NOT_REQUIRED" | "CHECKED_IN" => None,
        "PENDING" => Some(
            "Checking in with the organization Tracker before using the team CalTopo account…",
        ),
        "UNREACHABLE" => Some(
            "The organization Tracker could not be reached, so team CalTopo access is unavailable. Sign in with your personal CalTopo account. The app keeps retrying the Tracker.",
        ),
        "REJECTED" => Some(
            "The organization Tracker has not authorized this device, so team CalTopo access is unavailable. Sign in with your personal CalTopo account.",
        ),
        _ => None,
    }
}

pub fn message_type(json: &str) -> Option<String> {
    let key = "\"type\"";
    let start = json.find(key)?;
    let rest = json[start + key.len()..].trim_start();
    let rest = rest.strip_prefix(':')?.trim_start();
    let rest = rest.strip_prefix('"')?;
    let end = rest.find('"')?;
    Some(rest[..end].to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reconnect_ownership_and_tablet_codes() {
        assert_eq!(retry_delay(2_000, false, false, true), (2_000, 4_000));
        assert_eq!(retry_delay(2_000, true, true, true), (0, 2_000));
        assert_eq!(hello_ack_timeout_ms(true, false), 30_000);
        assert!(hello_ack_timed_out(1, 30_002, true, false));
        let owner = select_owner(&[
            OwnershipObservation {
                observer_guid: "alpha".into(),
                dist_m: 20.0,
                first_seen_ts: 100,
                expired: false,
                caltopo_rtt_ms: 900,
            },
            OwnershipObservation {
                observer_guid: "bravo".into(),
                dist_m: 200.0,
                first_seen_ts: 50,
                expired: false,
                caltopo_rtt_ms: 100,
            },
        ]);
        assert_eq!(owner.unwrap().0, "alpha");
        assert_eq!(tablet_code("ncssar", "Kjt A5 Pro"), "Bz2DZg");
        assert_eq!(
            websocket_url("https://r2c-tracker.com/ncssar/"),
            "wss://r2c-tracker.com/ncssar/ws/r2c"
        );
        assert_eq!(standby_delay_ms(1), 5_000);
        assert_eq!(message_type("{\"type\":\"hello_ack\"}").as_deref(), Some("hello_ack"));
    }
}
