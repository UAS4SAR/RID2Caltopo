//! RID2Caltopo shared non-UI core.
//!
//! Single-threaded and event-driven. Platforms call in from one thread with
//! events and receive small result values. The core does not start threads.
//! The C bearing engine's optional worker is never started.
//!
//! Bulk data (video frames, tiles) stays on the platform. This crate only
//! accepts metadata and small records across the future UniFFI boundary.

pub mod bearing;
pub mod callbacks;
pub mod coverage;
pub mod publisher;
pub mod tile_cache;
pub mod tracker;
pub mod tracker_wire;
pub mod clues;
pub mod caltopo;
pub mod notam;
pub mod config;
pub mod alerts;
pub mod rid;
pub mod mediamtx;
pub mod desk_pod;
pub mod display;
pub mod display_gate;
pub mod engine;
pub mod fits;
pub mod flags;
pub mod imu_cal;
pub mod mute;
pub mod ota;
pub mod pinpoint;
pub mod protocol;
pub mod readiness;
pub mod replay;
pub mod searcher;
pub mod session_ignore;
pub mod steering;

pub use callbacks::{
    HostClock, HostFilePaths, HostHttp, HostLog, HostScheduler, HostStorage, HostTransport, HttpRequest,
    HttpResponse, PlatformServices,
};
pub use display_gate::{estimate_display_allows, estimate_display_cap_m};
pub use engine::{CoreEngine, CoreEvent, CoreResult};
pub use flags::ModuleFlags;

/// Round-trip used to prove UniFFI bindings on both platforms.
pub fn ping(nonce: &str) -> String {
    format!("r2c-core:{nonce}")
}

pub fn version() -> &'static str {
    env!("CARGO_PKG_VERSION")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ping_round_trip() {
        assert_eq!(ping("abc"), "r2c-core:abc");
    }

    #[test]
    fn display_gate_matches_shared_100_110() {
        assert!(estimate_display_allows(100.0, false));
        assert!(!estimate_display_allows(100.1, false));
        assert!(estimate_display_allows(110.0, true));
        assert!(!estimate_display_allows(110.1, true));
        assert!(!estimate_display_allows(f64::NAN, false));
        assert_eq!(estimate_display_cap_m(false), 100.0);
        assert_eq!(estimate_display_cap_m(true), 110.0);
    }
}
