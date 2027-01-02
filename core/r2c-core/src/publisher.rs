//! Coverage sheet publisher payloads. Android titles, ids, and progress rules.

fn md5(input: &[u8]) -> [u8; 16] {
    // Compact MD5 (RFC 1321) for UUID v3 name hashes.
    let mut msg = input.to_vec();
    let bit_len = (input.len() as u64).wrapping_mul(8);
    msg.push(0x80);
    while msg.len() % 64 != 56 {
        msg.push(0);
    }
    msg.extend_from_slice(&bit_len.to_le_bytes());

    let mut a0: u32 = 0x67452301;
    let mut b0: u32 = 0xefcdab89;
    let mut c0: u32 = 0x98badcfe;
    let mut d0: u32 = 0x10325476;
    const S: [u32; 64] = [
        7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9,
        14, 20, 5, 9, 14, 20, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 6, 10, 15,
        21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21,
    ];
    const K: [u32; 64] = [
        0xd76aa478, 0xe8c7b756, 0x242070db, 0xc1bdceee, 0xf57c0faf, 0x4787c62a, 0xa8304613, 0xfd469501,
        0x698098d8, 0x8b44f7af, 0xffff5bb1, 0x895cd7be, 0x6b901122, 0xfd987193, 0xa679438e, 0x49b40821,
        0xf61e2562, 0xc040b340, 0x265e5a51, 0xe9b6c7aa, 0xd62f105d, 0x02441453, 0xd8a1e681, 0xe7d3fbc8,
        0x21e1cde6, 0xc33707d6, 0xf4d50d87, 0x455a14ed, 0xa9e3e905, 0xfcefa3f8, 0x676f02d9, 0x8d2a4c8a,
        0xfffa3942, 0x8771f681, 0x6d9d6122, 0xfde5380c, 0xa4beea44, 0x4bdecfa9, 0xf6bb4b60, 0xbebfbc70,
        0x289b7ec6, 0xeaa127fa, 0xd4ef3085, 0x04881d05, 0xd9d4d039, 0xe6db99e5, 0x1fa27cf8, 0xc4ac5665,
        0xf4292244, 0x432aff97, 0xab9423a7, 0xfc93a039, 0x655b59c3, 0x8f0ccc92, 0xffeff47d, 0x85845dd1,
        0x6fa87e4f, 0xfe2ce6e0, 0xa3014314, 0x4e0811a1, 0xf7537e82, 0xbd3af235, 0x2ad7d2bb, 0xeb86d391,
    ];
    for chunk in msg.as_chunks::<64>().0 {
        let mut m = [0u32; 16];
        for (i, word) in m.iter_mut().enumerate() {
            let o = i * 4;
            *word = u32::from_le_bytes([chunk[o], chunk[o + 1], chunk[o + 2], chunk[o + 3]]);
        }
        let (mut a, mut b, mut c, mut d) = (a0, b0, c0, d0);
        for i in 0..64 {
            let (f, g) = if i < 16 {
                ((b & c) | ((!b) & d), i)
            } else if i < 32 {
                ((d & b) | ((!d) & c), (5 * i + 1) % 16)
            } else if i < 48 {
                (b ^ c ^ d, (3 * i + 5) % 16)
            } else {
                (c ^ (b | (!d)), (7 * i) % 16)
            };
            let tmp = d;
            d = c;
            c = b;
            b = b.wrapping_add(
                a.wrapping_add(f)
                    .wrapping_add(K[i])
                    .wrapping_add(m[g])
                    .rotate_left(S[i]),
            );
            a = tmp;
        }
        a0 = a0.wrapping_add(a);
        b0 = b0.wrapping_add(b);
        c0 = c0.wrapping_add(c);
        d0 = d0.wrapping_add(d);
    }
    let mut out = [0u8; 16];
    out[0..4].copy_from_slice(&a0.to_le_bytes());
    out[4..8].copy_from_slice(&b0.to_le_bytes());
    out[8..12].copy_from_slice(&c0.to_le_bytes());
    out[12..16].copy_from_slice(&d0.to_le_bytes());
    out
}

pub fn name_uuid(name: &str) -> String {
    let mut b = md5(name.as_bytes());
    b[6] = (b[6] & 0x0f) | 0x30;
    b[8] = (b[8] & 0x3f) | 0x80;
    format!(
        "{:02x}{:02x}{:02x}{:02x}-{:02x}{:02x}-{:02x}{:02x}-{:02x}{:02x}-{:02x}{:02x}{:02x}{:02x}{:02x}{:02x}",
        b[0], b[1], b[2], b[3], b[4], b[5], b[6], b[7], b[8], b[9], b[10], b[11], b[12], b[13], b[14], b[15]
    )
}

fn clean_device(device_name: Option<&str>) -> String {
    let n = device_name.unwrap_or("").trim();
    if n.is_empty() || n == "<unknown>" {
        "RID2Caltopo".to_string()
    } else {
        n.to_string()
    }
}

pub fn sheet_title(device_name: Option<&str>, mode: &str) -> String {
    let label = if mode.eq_ignore_ascii_case("ir") {
        "IR"
    } else {
        "Visual"
    };
    format!("{} {label} Coverage", clean_device(device_name))
}

pub fn dated_sheet_title(device_name: Option<&str>, mode: &str, day_prefix: &str) -> String {
    let n = device_name.unwrap_or("").trim();
    let dated = n.len() >= 6
        && n.as_bytes()[0].is_ascii_digit()
        && n.as_bytes()[1].is_ascii_digit()
        && n.as_bytes()[2].is_ascii_uppercase()
        && n.as_bytes()[3].is_ascii_lowercase()
        && n.as_bytes()[4].is_ascii_lowercase()
        && n.as_bytes()[5] == b' '
        && n.ends_with(" Coverage");
    if dated {
        format!("{day_prefix} {}", &n[6..])
    } else {
        format!("{day_prefix} {}", sheet_title(device_name, mode))
    }
}

pub fn deterministic_sheet_id(device_id: &str, map_id: &str, mode: &str) -> String {
    let key = if mode.eq_ignore_ascii_case("ir") {
        "ir"
    } else {
        "visual"
    };
    name_uuid(&format!("rid2caltopo:coverage-sheet:{device_id}:{map_id}:{key}"))
}

pub fn dated_deterministic_sheet_id(device_id: &str, map_id: &str, mode: &str, day_prefix: &str) -> String {
    let key = if mode.eq_ignore_ascii_case("ir") {
        "ir"
    } else {
        "visual"
    };
    name_uuid(&format!(
        "rid2caltopo:coverage-sheet:{device_id}:{map_id}:{key}:{day_prefix}"
    ))
}

pub fn legacy_sheet_title(device_name: Option<&str>) -> String {
    let n = device_name.unwrap_or("").trim();
    if n.is_empty() || n == "<unknown>" {
        "RID2CaltopoCoverage".to_string()
    } else {
        format!("{n}Coverage")
    }
}

pub fn legacy_deterministic_sheet_id(device_id: &str, map_id: &str) -> String {
    name_uuid(&format!("rid2caltopo:coverage-sheet:{device_id}:{map_id}"))
}

#[derive(Clone, Debug)]
pub struct MapSheet {
    pub id: String,
    pub title: String,
}

pub fn match_existing_sheet(
    sheets: &[MapSheet],
    deterministic_id: &str,
    stored_id: Option<&str>,
    title: &str,
) -> Option<String> {
    if let Some(sheet) = sheets
        .iter()
        .find(|s| s.id.eq_ignore_ascii_case(deterministic_id))
    {
        return Some(sheet.id.clone());
    }
    if let Some(stored) = stored_id.map(str::trim).filter(|s| !s.is_empty()) {
        if let Some(sheet) = sheets.iter().find(|s| s.id.eq_ignore_ascii_case(stored)) {
            return Some(sheet.id.clone());
        }
    }
    sheets
        .iter()
        .find(|s| s.title.trim() == title)
        .map(|s| s.id.clone())
}

fn sheet_id_ok(id: &str) -> bool {
    !id.is_empty() && id.chars().all(|c| c.is_ascii_alphanumeric() || c == '-')
}

pub fn is_coverage_publish_path(path: Option<&str>) -> bool {
    let Some(path) = path else {
        return false;
    };
    if path == "/api/v1/rendergeo" {
        return true;
    }
    if let Some(rest) = path.strip_prefix("/api/v1/map/") {
        if let Some((map_id, sheet)) = rest.split_once("/MapGeoImage/") {
            return !map_id.is_empty() && !map_id.contains('/') && sheet_id_ok(sheet);
        }
    }
    if let Some(id) = path.strip_prefix("/api/v1/geoprogress/") {
        return sheet_id_ok(id);
    }
    false
}

#[derive(Clone, Debug, PartialEq)]
pub struct ProgressOut {
    pub kind: String,
    pub message: String,
    pub backend_image_id: String,
    pub max_zoom: Option<i32>,
    pub downloadable_size: Option<i64>,
}

pub fn parse_progress(
    present: bool,
    state: &str,
    error: Option<&str>,
    image_id: Option<&str>,
    max_zoom: Option<i32>,
    downloadable_size: Option<i64>,
) -> ProgressOut {
    if !present {
        return ProgressOut {
            kind: "error".into(),
            message: "CalTopo returned no progress information.".into(),
            backend_image_id: String::new(),
            max_zoom: None,
            downloadable_size: None,
        };
    }
    let state = state.trim();
    let lower = state.to_ascii_lowercase();
    if lower.starts_with("error") || lower.starts_with("fail") || error.is_some() {
        let detail = error
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .or(if state.is_empty() { None } else { Some(state) })
            .unwrap_or("unknown error");
        return ProgressOut {
            kind: "error".into(),
            message: format!("CalTopo could not process the GeoTIFF: {detail}"),
            backend_image_id: String::new(),
            max_zoom: None,
            downloadable_size: None,
        };
    }
    if lower != "done" {
        return ProgressOut {
            kind: "pending".into(),
            message: String::new(),
            backend_image_id: String::new(),
            max_zoom: None,
            downloadable_size: None,
        };
    }
    let Some(id) = image_id.map(str::trim).filter(|s| !s.is_empty()) else {
        let message = if image_id.is_none() {
            "CalTopo finished processing but returned no map sheet."
        } else {
            "CalTopo finished processing but returned no map sheet id."
        };
        return ProgressOut {
            kind: "error".into(),
            message: message.into(),
            backend_image_id: String::new(),
            max_zoom: None,
            downloadable_size: None,
        };
    };
    ProgressOut {
        kind: "done".into(),
        message: String::new(),
        backend_image_id: id.to_string(),
        max_zoom,
        downloadable_size,
    }
}

pub fn map_geo_image_json(
    backend_image_id: &str,
    title: &str,
    folder_id: Option<&str>,
    id: Option<&str>,
    max_zoom: Option<i32>,
    downloadable_size: Option<i64>,
) -> String {
    let folder = folder_id.map(str::trim).filter(|s| !s.is_empty());
    let sheet = id.map(str::trim).filter(|s| !s.is_empty());
    let mut props = format!(
        "{{\"backendImageId\":{},\"class\":\"MapGeoImage\",\"croppable\":false,\"folderId\":{},\"title\":{}",
        json_str(backend_image_id),
        folder.map(json_str).unwrap_or_else(|| "null".into()),
        json_str(title)
    );
    if let Some(size) = downloadable_size {
        props.push_str(&format!(",\"downloadableSize\":{size}"));
    }
    if let Some(z) = max_zoom {
        props.push_str(&format!(",\"maxZoom\":{z}"));
    }
    props.push('}');
    format!(
        "{{\"geometry\":null,\"id\":{},\"properties\":{props},\"type\":\"Feature\"}}",
        sheet.map(json_str).unwrap_or_else(|| "null".into())
    )
}

fn json_str(value: &str) -> String {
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn titles_ids_and_progress() {
        assert_eq!(sheet_title(Some("Tablet"), "visual"), "Tablet Visual Coverage");
        assert_eq!(
            deterministic_sheet_id("dev", "map", "visual"),
            "06f63da4-6118-3f15-b0c6-a3bf4b4f932f"
        );
        assert_eq!(
            dated_sheet_title(Some("25Dec Tablet Visual Coverage"), "visual", "26Dec"),
            "26Dec Tablet Visual Coverage"
        );
        let id = deterministic_sheet_id("dev", "map", "visual");
        assert_eq!(id.len(), 36);
        assert_ne!(id, deterministic_sheet_id("dev", "map", "ir"));
        assert!(is_coverage_publish_path(Some("/api/v1/rendergeo")));
        assert!(!is_coverage_publish_path(Some("/api/v1/map/x/CollaborativeMap")));
        let done = parse_progress(true, "done", None, Some("img"), Some(18), Some(12));
        assert_eq!(done.kind, "done");
        assert_eq!(done.backend_image_id, "img");
        let pending = parse_progress(true, "working", None, None, None, None);
        assert_eq!(pending.kind, "pending");
    }
}
