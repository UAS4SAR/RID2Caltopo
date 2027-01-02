//! Tracker wire JSON. Field order and omissions match Android JSONObject puts.
//! Non-finite coordinates are omitted, matching Android `putFinite`.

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

fn number(value: f64) -> String {
    if value.fract() == 0.0 && value.abs() < 1e15 {
        format!("{}", value as i64)
    } else {
        let text = format!("{value}");
        text
    }
}

struct Obj {
    parts: Vec<String>,
}

impl Obj {
    fn new() -> Self {
        Self { parts: Vec::new() }
    }
    fn str(&mut self, key: &str, value: &str) {
        self.parts.push(format!("{}:{}", escape(key), escape(value)));
    }
    fn i64(&mut self, key: &str, value: i64) {
        self.parts.push(format!("{}:{}", escape(key), value));
    }
    fn finite(&mut self, key: &str, value: Option<f64>) {
        if let Some(value) = value.filter(|v| v.is_finite()) {
            self.parts.push(format!("{}:{}", escape(key), number(value)));
        }
    }
    fn boolean(&mut self, key: &str, value: bool) {
        self.parts
            .push(format!("{}:{}", escape(key), if value { "true" } else { "false" }));
    }
    fn raw(&mut self, key: &str, json: &str) {
        self.parts.push(format!("{}:{}", escape(key), json));
    }
    fn finish(self) -> String {
        format!("{{{}}}", self.parts.join(","))
    }
}

pub struct HelloFields<'a> {
    pub map_id: &'a str,
    pub zone_id: &'a str,
    pub name: &'a str,
    pub device_model: &'a str,
    pub platform: &'a str,
    pub lat: Option<f64>,
    pub lon: Option<f64>,
    pub app_version: &'a str,
    pub app_version_code: i64,
    pub functionality_release: i64,
    pub caltopo_rtt_ms: i64,
    pub btrx_active: Option<bool>,
}

pub fn encode_hello(fields: &HelloFields<'_>) -> String {
    let mut obj = Obj::new();
    obj.str("type", "hello");
    obj.str("mapId", fields.map_id);
    obj.str("incidentId", fields.map_id);
    obj.str("zoneId", fields.zone_id);
    obj.str("guid", fields.zone_id);
    obj.str("name", fields.name);
    obj.str("deviceModel", fields.device_model);
    obj.str("appPlatform", fields.platform);
    obj.finite("lat", fields.lat);
    obj.finite("lng", fields.lon);
    obj.str("appVersion", fields.app_version);
    obj.i64("appVersionCode", fields.app_version_code);
    obj.i64("trackerFunctionalityRelease", fields.functionality_release);
    obj.i64("caltopoRttMs", fields.caltopo_rtt_ms);
    if let Some(active) = fields.btrx_active {
        obj.boolean("btrxActive", active);
    }
    obj.finish()
}

pub struct HeartbeatFields<'a> {
    pub seq: i64,
    pub map_id: &'a str,
    pub zone_id: &'a str,
    pub name: &'a str,
    pub lat: Option<f64>,
    pub lon: Option<f64>,
    pub caltopo_rtt_ms: i64,
    pub btrx_active: Option<bool>,
}

pub fn encode_heartbeat(fields: &HeartbeatFields<'_>) -> String {
    let mut obj = Obj::new();
    obj.str("type", "heartbeat");
    obj.i64("seq", fields.seq);
    obj.str("mapId", fields.map_id);
    obj.str("zoneId", fields.zone_id);
    obj.str("guid", fields.zone_id);
    obj.str("name", fields.name);
    obj.finite("lat", fields.lat);
    obj.finite("lng", fields.lon);
    obj.i64("caltopoRttMs", fields.caltopo_rtt_ms);
    if let Some(active) = fields.btrx_active {
        obj.boolean("btrxActive", active);
    }
    obj.finish()
}

pub struct SightingFields<'a> {
    pub first: bool,
    pub map_id: &'a str,
    pub zone_id: &'a str,
    pub name: &'a str,
    pub remote_id: &'a str,
    pub mapped_id: &'a str,
    pub track_label: &'a str,
    pub drone_ts: i64,
    pub lat: Option<f64>,
    pub lon: Option<f64>,
    pub alt_m: Option<f64>,
    pub distance_m: Option<f64>,
    pub heading_deg: Option<f64>,
    pub ground_speed_knots: Option<f64>,
    pub vertical_rate_fpm: Option<f64>,
    pub org: &'a str,
    pub model: &'a str,
    pub owner_name: &'a str,
}

pub fn encode_sighting(fields: &SightingFields<'_>) -> String {
    let mut obj = Obj::new();
    obj.str("type", if fields.first { "first_sighting" } else { "sighting" });
    obj.str("mapId", fields.map_id);
    if fields.first {
        obj.str("incidentId", fields.map_id);
    }
    obj.str("zoneId", fields.zone_id);
    obj.str("guid", fields.zone_id);
    if fields.first {
        obj.str("name", fields.name);
    }
    obj.str("remoteId", fields.remote_id);
    obj.str("mappedId", fields.mapped_id);
    obj.str("trackLabel", fields.track_label);
    obj.i64("droneTs", fields.drone_ts);
    if fields.first {
        obj.finite("distanceFromZoneM", fields.distance_m);
        obj.finite("lat", fields.lat);
        obj.finite("lng", fields.lon);
        obj.finite("altM", fields.alt_m);
        obj.str("org", fields.org);
        obj.str("model", fields.model);
        obj.str("ownerName", fields.owner_name);
    } else {
        obj.finite("lat", fields.lat);
        obj.finite("lng", fields.lon);
        obj.finite("altM", fields.alt_m);
        obj.finite("distanceFromZoneM", fields.distance_m);
        let mut telemetry = Obj::new();
        telemetry.finite("headingDeg", fields.heading_deg);
        telemetry.finite("groundSpeedKnots", fields.ground_speed_knots);
        telemetry.finite("verticalRateFpm", fields.vertical_rate_fpm);
        if !telemetry.parts.is_empty() {
            obj.raw("telemetry", &telemetry.finish());
        }
    }
    obj.finish()
}

fn json_string_field(json: &str, key: &str) -> Option<String> {
    let needle = format!("\"{key}\"");
    let start = json.find(&needle)?;
    let rest = json[start + needle.len()..].trim_start().strip_prefix(':')?.trim_start();
    let rest = rest.strip_prefix('"')?;
    let mut out = String::new();
    let mut chars = rest.chars();
    while let Some(c) = chars.next() {
        if c == '\\' {
            if let Some(next) = chars.next() {
                out.push(next);
            }
        } else if c == '"' {
            return Some(out);
        } else {
            out.push(c);
        }
    }
    None
}

fn json_i64_field(json: &str, key: &str) -> Option<i64> {
    let needle = format!("\"{key}\"");
    let start = json.find(&needle)?;
    let rest = json[start + needle.len()..].trim_start().strip_prefix(':')?.trim_start();
    let token: String = rest
        .chars()
        .take_while(|c| c.is_ascii_digit() || *c == '-')
        .collect();
    token.parse().ok()
}

#[derive(Clone, Debug, PartialEq)]
pub struct HelloAck {
    pub canonical_device_name: String,
    pub recommended_app_version_code: Option<i64>,
    pub update_url: Option<String>,
    pub standby_park_sec: Option<i64>,
    pub idle_park_sec: Option<i64>,
    pub organization_config_version_ms: i64,
}

fn json_f64_field(json: &str, key: &str) -> Option<f64> {
    let needle = format!("\"{key}\"");
    let start = json.find(&needle)?;
    let rest = json[start + needle.len()..].trim_start().strip_prefix(':')?.trim_start();
    let token: String = rest
        .chars()
        .take_while(|c| c.is_ascii_digit() || matches!(c, '-' | '+' | '.' | 'e' | 'E'))
        .collect();
    token.parse().ok()
}

#[derive(Clone, Debug, PartialEq)]
pub struct ClientMessage {
    pub message_type: String,
    pub map_id: String,
    pub zone_id: String,
    pub remote_id: String,
    pub mapped_id: String,
    pub seq: i64,
    pub drone_ts: i64,
    pub lat: Option<f64>,
    pub lon: Option<f64>,
}

pub fn decode_client_message(json: &str) -> Option<ClientMessage> {
    let message_type = crate::tracker::message_type(json)?;
    if !matches!(
        message_type.as_str(),
        "hello" | "heartbeat" | "first_sighting" | "sighting"
    ) {
        return None;
    }
    Some(ClientMessage {
        message_type,
        map_id: json_string_field(json, "mapId").unwrap_or_default(),
        zone_id: json_string_field(json, "zoneId")
            .filter(|s| !s.is_empty())
            .or_else(|| json_string_field(json, "guid"))
            .unwrap_or_default(),
        remote_id: json_string_field(json, "remoteId").unwrap_or_default(),
        mapped_id: json_string_field(json, "mappedId").unwrap_or_default(),
        seq: json_i64_field(json, "seq").unwrap_or(0),
        drone_ts: json_i64_field(json, "droneTs").unwrap_or(0),
        lat: json_f64_field(json, "lat"),
        lon: json_f64_field(json, "lng"),
    })
}

pub fn decode_hello_ack(json: &str) -> Option<HelloAck> {
    if crate::tracker::message_type(json).as_deref() != Some("hello_ack") {
        return None;
    }
    Some(HelloAck {
        canonical_device_name: json_string_field(json, "canonicalDeviceName").unwrap_or_default(),
        recommended_app_version_code: json_i64_field(json, "recommendedAppVersionCode"),
        update_url: json_string_field(json, "updateUrl").filter(|s| !s.is_empty()),
        standby_park_sec: json_i64_field(json, "standbyParkSec"),
        idle_park_sec: json_i64_field(json, "idleParkSec"),
        organization_config_version_ms: json_i64_field(json, "organizationConfigVersionMs").unwrap_or(0),
    })
}

#[derive(Clone, Debug, PartialEq)]
pub struct HeartbeatAck {
    pub client_seq: i64,
    pub owner_lease_expire_ts: i64,
}

pub fn decode_heartbeat_ack(json: &str) -> Option<HeartbeatAck> {
    if crate::tracker::message_type(json).as_deref() != Some("heartbeat_ack") {
        return None;
    }
    Some(HeartbeatAck {
        client_seq: json_i64_field(json, "clientSeq").unwrap_or(-1),
        owner_lease_expire_ts: json_i64_field(json, "ownerLeaseExpireTs").unwrap_or(0),
    })
}

#[derive(Clone, Debug, PartialEq)]
pub struct OwnerAssigned {
    pub remote_id: String,
    pub owner_guid: String,
    pub lease_seq: i64,
    pub lease_expire_ts: i64,
}

pub fn decode_owner_assigned(json: &str) -> Option<OwnerAssigned> {
    if crate::tracker::message_type(json).as_deref() != Some("owner_assigned") {
        return None;
    }
    let owner = json_string_field(json, "ownerGuid")
        .filter(|s| !s.is_empty())
        .or_else(|| json_string_field(json, "ownerZoneId"))
        .unwrap_or_default();
    Some(OwnerAssigned {
        remote_id: json_string_field(json, "remoteId").unwrap_or_default(),
        owner_guid: owner,
        lease_seq: json_i64_field(json, "leaseSeq").unwrap_or(-1),
        lease_expire_ts: json_i64_field(json, "leaseExpireTs").unwrap_or(0),
    })
}

pub fn lease_is_stale(incoming: i64, previous: Option<i64>) -> bool {
    incoming >= 0 && previous.is_some_and(|prev| incoming < prev)
}

/// missing, stale, mismatch, or ok. Android heartbeat_ack rules.
pub fn heartbeat_ack_decision(client_seq: i64, last_sent: i64, last_acked: i64) -> &'static str {
    if client_seq <= 0 {
        "missing"
    } else if client_seq < last_acked {
        "stale"
    } else if client_seq != last_sent {
        "mismatch"
    } else {
        "ok"
    }
}

pub fn sighting_throttled(local_owner: bool, last_sent_ms: Option<i64>, now_ms: i64, interval_ms: i64) -> bool {
    if local_owner {
        return false;
    }
    last_sent_ms.is_some_and(|sent| now_ms - sent < interval_ms)
}

fn host_of(url: &str) -> Option<String> {
    let rest = url.trim().strip_prefix("https://")?;
    let host = rest.split(['/', '?', '#']).next().unwrap_or("");
    let host = host.split('@').next_back().unwrap_or(host);
    let host = host.split(':').next().unwrap_or(host);
    if host.is_empty() {
        None
    } else {
        Some(host.to_ascii_lowercase())
    }
}

fn trusted_host(host: &str) -> bool {
    host == "r2c-tracker.com" || host.ends_with(".r2c-tracker.com")
}

pub fn trusted_reauth_url(url: &str) -> bool {
    host_of(url).is_some_and(|host| trusted_host(&host))
}

fn query_param(url: &str, key: &str) -> Option<String> {
    let query = url.split_once('?')?.1.split('#').next().unwrap_or("");
    for field in query.split('&') {
        let mut parts = field.splitn(2, '=');
        if parts.next() == Some(key) {
            return parts.next().map(percent_decode);
        }
    }
    None
}

fn percent_decode(value: &str) -> String {
    let bytes = value.as_bytes();
    let mut out = Vec::new();
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let Ok(byte) = u8::from_str_radix(std::str::from_utf8(&bytes[i + 1..i + 3]).unwrap_or(""), 16) {
                out.push(byte);
                i += 3;
                continue;
            }
        }
        out.push(if bytes[i] == b'+' { b' ' } else { bytes[i] });
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

pub fn is_enrollment_url(url: &str) -> bool {
    let Some(host) = host_of(url) else {
        return false;
    };
    if !trusted_host(&host) {
        return false;
    }
    let path = url
        .trim()
        .strip_prefix("https://")
        .and_then(|rest| rest.split_once('/').map(|(_, path)| path))
        .unwrap_or("");
    let path = path.split(['?', '#']).next().unwrap_or("");
    (path.ends_with("/enroll") || path == "enroll")
        && query_param(url, "token").is_some_and(|token| !token.trim().is_empty())
}

pub fn normalized_enrollment_url(value: &str) -> Option<String> {
    let trimmed = value.trim();
    if is_enrollment_url(trimmed) {
        return Some(trimmed.to_string());
    }
    let lower = trimmed.to_ascii_lowercase();
    if !lower.starts_with("r2cenroll://") {
        return None;
    }
    let nested = query_param(trimmed, "url")?;
    let nested = nested.trim();
    if is_enrollment_url(nested) {
        Some(nested.to_string())
    } else {
        None
    }
}

pub fn enrollment_reauth_url(body: &str) -> Option<String> {
    if json_string_field(body, "state").as_deref() != Some("reauth_required") {
        return None;
    }
    json_string_field(body, "reauthentication_url").filter(|url| trusted_reauth_url(url))
}

pub fn http_error_reauth_url(status: i64, body: &str) -> Option<String> {
    if status != 401 && status != 403 {
        return None;
    }
    if json_string_field(body, "code").as_deref() != Some("reauthentication_required") {
        return None;
    }
    json_string_field(body, "reauthentication_url").filter(|url| trusted_reauth_url(url))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hello_and_enrollment_contracts() {
        let hello = encode_hello(&HelloFields {
            map_id: "MAP1",
            zone_id: "zone-alpha",
            name: "Alpha",
            device_model: "Pixel",
            platform: "android",
            lat: Some(39.1),
            lon: Some(-104.2),
            app_version: "2.7.0",
            app_version_code: 504,
            functionality_release: 148,
            caltopo_rtt_ms: 750,
            btrx_active: Some(false),
        });
        assert!(hello.starts_with("{\"type\":\"hello\",\"mapId\":\"MAP1\""));
        assert!(hello.contains("\"trackerFunctionalityRelease\":148"));
        assert!(!hello.contains(' '));
        let ack = decode_hello_ack("{\"type\":\"hello_ack\",\"standbyParkSec\":30}").unwrap();
        assert_eq!(ack.standby_park_sec, Some(30));
        assert!(trusted_reauth_url("https://r2c-tracker.com/reauth"));
        assert!(!trusted_reauth_url("https://example.test/reauth"));
        assert_eq!(
            normalized_enrollment_url("https://r2c-tracker.com/ncssar/enroll?token=abc").as_deref(),
            Some("https://r2c-tracker.com/ncssar/enroll?token=abc")
        );
        let decoded = decode_client_message(&hello).unwrap();
        assert_eq!(decoded.message_type, "hello");
        assert_eq!(decoded.map_id, "MAP1");
        assert_eq!(decoded.lat, Some(39.1));
        assert_eq!(heartbeat_ack_decision(4, 4, 3), "ok");
        assert!(lease_is_stale(2, Some(3)));
        assert!(sighting_throttled(false, Some(1000), 2000, 3000));
        assert!(!sighting_throttled(true, Some(1000), 2000, 3000));
    }

    #[test]
    fn sighting_omits_missing_and_non_finite_numbers() {
        let first = encode_sighting(&SightingFields {
            first: true,
            map_id: "MAP1",
            zone_id: "zone-alpha",
            name: "Alpha",
            remote_id: "DRONE1",
            mapped_id: "1sar7DjMn4Pr",
            track_label: "1sar7DjMn4Pr",
            drone_ts: 1_710_000_001_000,
            lat: Some(f64::NAN),
            lon: None,
            alt_m: Some(f64::INFINITY),
            distance_m: Some(50.0),
            heading_deg: Some(92.0),
            ground_speed_knots: None,
            vertical_rate_fpm: None,
            org: "NCSSAR",
            model: "DJI Mini 4 Pro",
            owner_name: "1sar7",
        });
        assert!(first.contains("\"type\":\"first_sighting\""));
        assert!(!first.contains("\"lat\""));
        assert!(!first.contains("\"lng\""));
        assert!(!first.contains("\"altM\""));
        assert!(first.contains("\"distanceFromZoneM\":50"));
        assert!(!first.contains("telemetry"));
        let update = encode_sighting(&SightingFields {
            first: false,
            map_id: "MAP1",
            zone_id: "zone-alpha",
            name: "Alpha",
            remote_id: "DRONE1",
            mapped_id: "1sar7DjMn4Pr",
            track_label: "1sar7DjMn4Pr",
            drone_ts: 1_710_000_001_000,
            lat: Some(39.2),
            lon: Some(-104.3),
            alt_m: None,
            distance_m: None,
            heading_deg: Some(f64::NAN),
            ground_speed_knots: Some(20.0),
            vertical_rate_fpm: None,
            org: "",
            model: "",
            owner_name: "",
        });
        assert!(update.contains("\"lat\":39.2"));
        assert!(!update.contains("headingDeg"));
        assert!(update.contains("\"groundSpeedKnots\":20"));
    }
}
