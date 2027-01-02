//! CalTopo client decisions. Android and Apple already share these rules.

pub const PERSONAL_PROFILE_ID: &str = "personal";

pub fn is_unavailable(code: i32, timed_out: bool) -> bool {
    timed_out || code == 408 || code >= 500
}

pub fn error_message(code: i32, personal: bool, timed_out: bool) -> String {
    if code == 401 || code == 403 {
        return if personal {
            "Personal map request failed; check your login and map permissions. Team credentials were not used.".to_string()
        } else {
            "CalTopo request failed; check your login and map permissions.".to_string()
        };
    }
    if is_unavailable(code, timed_out) {
        let detail = if timed_out && code <= 0 {
            "timed out".to_string()
        } else {
            format!("HTTP {code}")
        };
        return format!("CalTopo server unavailable ({detail}), retrying...");
    }
    if personal {
        "Personal map request failed.".to_string()
    } else {
        "CalTopo request failed.".to_string()
    }
}

pub fn is_google_sign_in(raw: &str) -> bool {
    let Some(url) = parse_url(raw) else {
        return false;
    };
    let host = url.host.to_ascii_lowercase();
    let host = host.trim_end_matches('.');
    let path = url.path.to_ascii_lowercase();
    let path = path.trim_matches('/');
    if host == "accounts.google.com" || host.ends_with(".accounts.google.com") || host == "oauth2.googleapis.com" {
        return true;
    }
    if (host == "google.com" || host == "www.google.com")
        && ["accounts", "signin", "o/oauth2"]
            .iter()
            .any(|prefix| path == *prefix || path.starts_with(&format!("{prefix}/")))
    {
        return true;
    }
    if host == "www.googleapis.com" && (path == "oauth2" || path.starts_with("oauth2/")) {
        return true;
    }
    if path == "account/oidclogin" || path.ends_with("/account/oidclogin") {
        return url.query.split('&').any(|field| {
            let mut pair = field.splitn(2, '=');
            let key = percent_decode(pair.next().unwrap_or(""));
            let value = percent_decode(pair.next().unwrap_or(""));
            key.eq_ignore_ascii_case("domain")
                && matches!(
                    value.to_ascii_lowercase().as_str(),
                    "google" | "google.com" | "accounts.google.com"
                )
        });
    }
    false
}

pub fn allows_embedded(raw: &str) -> bool {
    if raw == "about:blank" {
        return !is_google_sign_in(raw);
    }
    let Some(url) = parse_url(raw) else {
        return false;
    };
    url.scheme.eq_ignore_ascii_case("https") && !is_google_sign_in(raw)
}

pub fn is_full_map_read(method: &str, path: &str) -> bool {
    if method != "GET" {
        return false;
    }
    let parts: Vec<&str> = path.split('/').collect();
    parts.len() == 7
        && parts[0].is_empty()
        && parts[1] == "api"
        && parts[2] == "v1"
        && parts[3] == "map"
        && (3..=16).contains(&parts[4].len())
        && parts[4].chars().all(|c| c.is_ascii_alphanumeric())
        && parts[5] == "since"
        && parts[6] == "0"
}

pub fn map_key(origin: &str, path: &str) -> Option<String> {
    let url = parse_url(origin)?;
    if url.scheme != "https" || url.host.is_empty() || url.userinfo {
        return None;
    }
    if !is_full_map_read("GET", path) {
        return None;
    }
    let port = match url.port {
        Some(443) | None => String::new(),
        Some(port) => format!(":{port}"),
    };
    let map_id = path.split('/').nth(4)?.to_ascii_uppercase();
    Some(format!(
        "https://{}{port}/{map_id}",
        url.host.to_ascii_lowercase()
    ))
}

pub fn marker_after_delete(delete_code: i32, delete_accepted_as_http_success: bool) -> (bool, bool, bool, bool) {
    if delete_code == 401 || delete_code == 403 {
        return (true, false, false, true);
    }
    if delete_code == 404 {
        return (true, true, false, false);
    }
    if delete_code == 400 || delete_accepted_as_http_success {
        return (false, false, true, false);
    }
    (false, false, false, false)
}

pub fn marker_after_verify(absent: bool) -> bool {
    absent
}

pub fn cleanup_delay_ms(attempts: i32) -> i64 {
    const DELAYS: [i64; 5] = [30_000, 120_000, 600_000, 3_600_000, 21_600_000];
    let index = (attempts - 1).clamp(0, DELAYS.len() as i32 - 1) as usize;
    DELAYS[index]
}

pub fn cleanup_clear_journal(http_status: i32, verified_success: bool) -> bool {
    http_status == 404 || ((200..300).contains(&http_status) && verified_success)
}

pub fn cleanup_id_prefix(id: &str) -> String {
    id.chars().take(8).collect()
}

pub fn photo_media_ready(id_matches: bool, owner_matches: bool, media_is_ready: bool, filesize: i64) -> bool {
    id_matches && owner_matches && media_is_ready && filesize > 0
}

pub fn full_artifact_refresh_required(last_sync: i64, manual_reload: bool) -> bool {
    last_sync == 0 || manual_reload
}

pub fn destination_scope(personal_account_id: Option<&str>, team_id: &str) -> String {
    match personal_account_id {
        Some(id) => {
            let trimmed = id.trim();
            if trimmed.is_empty() {
                String::new()
            } else {
                format!("personal:{trimmed}")
            }
        }
        None => team_id.to_string(),
    }
}

struct ParsedUrl {
    scheme: String,
    host: String,
    path: String,
    query: String,
    userinfo: bool,
    port: Option<u16>,
}

fn parse_url(raw: &str) -> Option<ParsedUrl> {
    if raw.chars().any(|c| c.is_whitespace()) {
        return None;
    }
    let (scheme, rest) = raw.split_once(':')?;
    if scheme.is_empty()
        || !scheme
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || matches!(c, '+' | '-' | '.'))
    {
        return None;
    }
    if !rest.starts_with("//") {
        return Some(ParsedUrl {
            scheme: scheme.to_string(),
            host: String::new(),
            path: rest.to_string(),
            query: String::new(),
            userinfo: false,
            port: None,
        });
    }
    let rest = &rest[2..];
    let (authority, remainder) = match rest.find(['/', '?', '#']) {
        Some(index) => (&rest[..index], &rest[index..]),
        None => (rest, ""),
    };
    let (userinfo, hostport) = match authority.rsplit_once('@') {
        Some((_, host)) => (true, host),
        None => (false, authority),
    };
    if hostport.is_empty() {
        return None;
    }
    let (host, port) = if let Some(stripped) = hostport.strip_prefix('[') {
        let end = stripped.find(']')?;
        let host = stripped[..end].to_string();
        let after = &stripped[end + 1..];
        let port = if let Some(port) = after.strip_prefix(':') {
            Some(port.parse().ok()?)
        } else if after.is_empty() {
            None
        } else {
            return None;
        };
        (host, port)
    } else if let Some((host, port)) = hostport.rsplit_once(':') {
        if host.is_empty() || !port.chars().all(|c| c.is_ascii_digit()) {
            return None;
        }
        (host.to_string(), Some(port.parse().ok()?))
    } else {
        (hostport.to_string(), None)
    };
    let (path, query) = match remainder.split_once('?') {
        Some((path, query)) => (path, query.split('#').next().unwrap_or("")),
        None => (remainder.split('#').next().unwrap_or(""), ""),
    };
    Some(ParsedUrl {
        scheme: scheme.to_string(),
        host,
        path: path.to_string(),
        query: query.to_string(),
        userinfo,
        port,
    })
}

fn percent_decode(value: &str) -> String {
    let bytes = value.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let (Some(hi), Some(lo)) = (from_hex(bytes[i + 1]), from_hex(bytes[i + 2])) {
                out.push((hi << 4) | lo);
                i += 3;
                continue;
            }
        }
        if bytes[i] == b'+' {
            out.push(b' ');
        } else {
            out.push(bytes[i]);
        }
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn from_hex(byte: u8) -> Option<u8> {
    match byte {
        b'0'..=b'9' => Some(byte - b'0'),
        b'a'..=b'f' => Some(byte - b'a' + 10),
        b'A'..=b'F' => Some(byte - b'A' + 10),
        _ => None,
    }
}

pub fn team_usable(team_credentials_present: bool, team_access_refused: bool) -> bool {
    team_credentials_present && !team_access_refused
}

pub fn initial_uses_personal(stored: bool, team_credentials_present: bool) -> bool {
    stored || !team_credentials_present
}

pub fn resolve_restored_profile_id(
    last_selected: &str,
    personal_available: bool,
    default_team: &str,
    known_teams: &[String],
) -> String {
    let last = last_selected.trim();
    if last == PERSONAL_PROFILE_ID {
        return if personal_available {
            PERSONAL_PROFILE_ID.to_string()
        } else {
            default_team.to_string()
        };
    }
    if !last.is_empty() && (known_teams.is_empty() || known_teams.iter().any(|id| id == last)) {
        return last.to_string();
    }
    default_team.to_string()
}

pub fn resolve_open_profile_id(
    last_selected: &str,
    personal_available: bool,
    default_team: &str,
    known_teams: &[String],
    team_usable: bool,
) -> String {
    if !team_usable {
        return PERSONAL_PROFILE_ID.to_string();
    }
    let restored = resolve_restored_profile_id(last_selected, personal_available, default_team, known_teams);
    if restored.is_empty() {
        PERSONAL_PROFILE_ID.to_string()
    } else {
        restored
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn open_profile_matches_shared_fixture_cases() {
        assert_eq!(
            resolve_open_profile_id("", false, "", &[], team_usable(false, false)),
            "personal"
        );
        assert_eq!(
            resolve_open_profile_id("personal", false, "home", &["home".into()], team_usable(true, false)),
            "home"
        );
        assert_eq!(
            resolve_open_profile_id("home", false, "home", &["home".into()], team_usable(true, true)),
            "personal"
        );
        assert!(initial_uses_personal(false, false));
        assert!(!team_usable(true, true));
    }

    #[test]
    fn availability_and_sign_in_match_android() {
        assert!(is_unavailable(502, false));
        assert_eq!(
            error_message(0, true, true),
            "CalTopo server unavailable (timed out), retrying..."
        );
        assert!(is_google_sign_in("https://caltopo.com/account/oidclogin?url=%2F&domain=%67oogle"));
        assert!(allows_embedded("https://caltopo.com/account/login"));
        assert!(!allows_embedded("https://bad host/"));
        assert!(is_full_map_read("GET", "/api/v1/map/ABC123/since/0"));
        assert_eq!(
            map_key("https://CALTOPO.COM:443", "/api/v1/map/ABC123/since/0").as_deref(),
            Some("https://caltopo.com/ABC123")
        );
        assert_eq!(marker_after_delete(404, false), (true, true, false, false));
        assert_eq!(cleanup_delay_ms(1), 30_000);
        assert_eq!(destination_scope(Some("responder-a"), ""), "personal:responder-a");
        assert_eq!(destination_scope(Some(""), "team-a"), "");
    }
}
