//! Tile-cache policy. Decisions only; tile bytes stay on the platform. Android rules.

pub const TILE_TTL_MS: i64 = 30 * 24 * 60 * 60 * 1000;
pub const ICON_TTL_MS: i64 = 180 * 24 * 60 * 60 * 1000;
pub const ICON_CACHE_MAX_BYTES: i64 = 100 * 1024 * 1024;
pub const MIN_CACHE_AGE_DAYS: i64 = 7;
pub const MAX_CACHE_AGE_DAYS: i64 = 3650;
pub const DEFAULT_FETCH_CONCURRENCY: i32 = 1;
pub const USGS_HOSTED_FETCH_CONCURRENCY: i32 = 5;

#[derive(Clone, Debug)]
pub struct TileSource {
    pub id: &'static str,
    pub host: &'static str,
    pub min_zoom: i32,
    pub max_zoom: i32,
    pub offline_allowed: bool,
    pub fetch_concurrency: i32,
}

pub fn sources() -> &'static [TileSource] {
    &[
        TileSource {
            id: "OSM-Standard",
            host: "tile.openstreetmap.org",
            min_zoom: 0,
            max_zoom: 19,
            offline_allowed: false,
            fetch_concurrency: DEFAULT_FETCH_CONCURRENCY,
        },
        TileSource {
            id: "ArcGIS-WorldImagery",
            host: "services.arcgisonline.com",
            min_zoom: 0,
            max_zoom: 19,
            offline_allowed: false,
            fetch_concurrency: DEFAULT_FETCH_CONCURRENCY,
        },
        TileSource {
            id: "USGS-ScannedTopo",
            host: "historical1.arcgis.com",
            min_zoom: 0,
            max_zoom: 16,
            offline_allowed: true,
            fetch_concurrency: USGS_HOSTED_FETCH_CONCURRENCY,
        },
        TileSource {
            id: "USFS-Topo",
            host: "basemap.nationalmap.gov",
            min_zoom: 0,
            max_zoom: 16,
            offline_allowed: true,
            fetch_concurrency: USGS_HOSTED_FETCH_CONCURRENCY,
        },
        TileSource {
            id: "USGS-Contours",
            host: "carto.nationalmap.gov",
            min_zoom: 0,
            max_zoom: 22,
            offline_allowed: true,
            fetch_concurrency: DEFAULT_FETCH_CONCURRENCY,
        },
    ]
}

pub fn source(id: &str) -> Option<&'static TileSource> {
    sources().iter().find(|s| s.id == id)
}

pub fn default_limit(free: i64) -> i64 {
    let free = free.max(0);
    (10_000_000_000i64).min(free / 5 * 4)
}

pub fn budget_fits(used: i64, reserved: i64, incoming: i64, limit: i64) -> bool {
    used >= 0
        && reserved >= 0
        && incoming >= 0
        && used <= limit
        && reserved <= limit - used
        && incoming <= limit - used - reserved
}

pub fn trim_bytes(max_bytes: i64) -> i64 {
    (max_bytes.max(0) * 9) / 10
}

pub fn cache_age_days(configured: i64) -> i64 {
    configured.clamp(MIN_CACHE_AGE_DAYS, MAX_CACHE_AGE_DAYS)
}

pub fn fetch_concurrency(source_id: &str) -> i32 {
    source(source_id)
        .map(|s| s.fetch_concurrency)
        .unwrap_or(DEFAULT_FETCH_CONCURRENCY)
}

pub fn allows_package_export(source_id: &str) -> bool {
    source(source_id).is_some_and(|s| s.offline_allowed)
}

fn offline_host(host: &str) -> bool {
    matches!(
        host,
        "carto.nationalmap.gov" | "historical1.arcgis.com" | "basemap.nationalmap.gov"
    )
}

/// Android offline rule: source id allowed and URL is https on an offline host.
pub fn allows_offline_download(source_id: &str, url: &str) -> bool {
    if !allows_package_export(source_id) {
        return false;
    }
    let Some(rest) = url.strip_prefix("https://") else {
        return false;
    };
    let host = rest.split('/').next().unwrap_or("");
    let host = host.split(':').next().unwrap_or("");
    offline_host(host)
}

pub fn clamp_zoom_range(source_id: &str, min_zoom: i32, max_zoom: i32) -> Option<(i32, i32)> {
    let source = source(source_id)?;
    let lo = min_zoom.clamp(source.min_zoom, source.max_zoom);
    let hi = max_zoom.clamp(source.min_zoom, source.max_zoom);
    if lo <= hi {
        Some((lo, hi))
    } else {
        None
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Overzoom {
    pub source_zoom: i32,
    pub source_x: i32,
    pub source_y: i32,
    pub zoom_delta: i32,
    pub child_x: i32,
    pub child_y: i32,
}

pub fn overzoom(requested_zoom: i32, requested_x: i32, requested_y: i32, source_max_zoom: i32) -> Option<Overzoom> {
    if requested_zoom <= source_max_zoom || source_max_zoom < 0 || requested_x < 0 || requested_y < 0 {
        return None;
    }
    let zoom_delta = requested_zoom - source_max_zoom;
    if zoom_delta >= 31 {
        return None;
    }
    let scale = 1i32 << zoom_delta;
    Some(Overzoom {
        source_zoom: source_max_zoom,
        source_x: requested_x / scale,
        source_y: requested_y / scale,
        zoom_delta,
        child_x: requested_x % scale,
        child_y: requested_y % scale,
    })
}

pub fn hash_blocked(hash: &str, blocked: &[String]) -> bool {
    !hash.is_empty() && blocked.iter().any(|h| h == hash)
}

#[derive(Clone, Debug)]
pub struct CacheEntry {
    pub key: String,
    pub size_bytes: i64,
    pub accessed_at_ms: i64,
    pub created_at_ms: i64,
    pub reserved: bool,
}

/// Age-out by created_at, then LRU by accessed_at, skipping reserved keys. Android order.
pub fn evict_victims(entries: &[CacheEntry], created_before_ms: i64, trim_to_bytes: i64, used_bytes: i64) -> Vec<String> {
    let mut victims = Vec::new();
    let mut used = used_bytes;
    if created_before_ms > 0 {
        let mut aged: Vec<&CacheEntry> = entries
            .iter()
            .filter(|e| !e.reserved && e.created_at_ms < created_before_ms)
            .collect();
        aged.sort_by_key(|e| e.created_at_ms);
        for entry in aged {
            victims.push(entry.key.clone());
            used -= entry.size_bytes;
        }
    }
    let mut lru: Vec<&CacheEntry> = entries
        .iter()
        .filter(|e| !e.reserved && !victims.iter().any(|k| k == &e.key))
        .collect();
    lru.sort_by_key(|e| e.accessed_at_ms);
    for entry in lru {
        if used <= trim_to_bytes {
            break;
        }
        victims.push(entry.key.clone());
        used -= entry.size_bytes;
    }
    victims
}

pub fn lon_to_tile_x(lon: f64, zoom: i32) -> i32 {
    let n = 1i32 << zoom.clamp(0, 30);
    (((lon + 180.0) / 360.0) * n as f64).floor() as i32
}

pub fn lat_to_tile_y(lat: f64, zoom: i32) -> i32 {
    let lat = lat.clamp(-85.05112878, 85.05112878);
    let lat_rad = lat.to_radians();
    let n = 1i32 << zoom.clamp(0, 30);
    let y = (1.0 - (lat_rad.tan() + 1.0 / lat_rad.cos()).ln() / std::f64::consts::PI) / 2.0 * n as f64;
    y.floor() as i32
}

/// Offline tile count for a bounds rectangle. Boundary clipping stays on the platform.
pub fn offline_tile_count(north: f64, south: f64, west: f64, east: f64, min_zoom: i32, max_zoom: i32) -> i32 {
    let lo_lat = north.min(south).clamp(-85.05112878, 85.05112878);
    let hi_lat = north.max(south).clamp(-85.05112878, 85.05112878);
    let lo_lon = west.min(east);
    let hi_lon = west.max(east);
    let mut total: i64 = 0;
    for z in min_zoom..=max_zoom {
        if !(0..=30).contains(&z) {
            continue;
        }
        let max_tile = (1i32 << z) - 1;
        let min_x = lon_to_tile_x(lo_lon, z).clamp(0, max_tile);
        let max_x = lon_to_tile_x(hi_lon, z).clamp(0, max_tile);
        let min_y = lat_to_tile_y(hi_lat, z).clamp(0, max_tile);
        let max_y = lat_to_tile_y(lo_lat, z).clamp(0, max_tile);
        total += (max_x - min_x + 1) as i64 * (max_y - min_y + 1) as i64;
    }
    total.min(i32::MAX as i64) as i32
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn budget_offline_and_eviction() {
        assert_eq!(default_limit(100_000_000_000), 10_000_000_000);
        assert_eq!(default_limit(5_000_000_000), 4_000_000_000);
        assert_eq!(trim_bytes(1000), 900);
        assert_eq!(cache_age_days(1), 7);
        assert!(!allows_offline_download(
            "OSM-Standard",
            "https://tile.openstreetmap.org/1/2/3.png"
        ));
        assert!(allows_offline_download(
            "USGS-ScannedTopo",
            "https://historical1.arcgis.com/tile"
        ));
        assert_eq!(fetch_concurrency("USFS-Topo"), 5);
        let oz = overzoom(20, 10, 12, 19).unwrap();
        assert_eq!((oz.source_x, oz.child_x), (5, 0));
        let victims = evict_victims(
            &[
                CacheEntry {
                    key: "old".into(),
                    size_bytes: 40,
                    accessed_at_ms: 1,
                    created_at_ms: 1,
                    reserved: false,
                },
                CacheEntry {
                    key: "keep".into(),
                    size_bytes: 40,
                    accessed_at_ms: 9,
                    created_at_ms: 9,
                    reserved: true,
                },
            ],
            5,
            50,
            80,
        );
        assert_eq!(victims, vec!["old".to_string()]);
        assert!(offline_tile_count(39.1, 39.0, -121.1, -121.0, 10, 10) > 0);
    }
}
