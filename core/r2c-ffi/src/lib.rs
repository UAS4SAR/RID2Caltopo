uniffi::include_scaffolding!("r2c_ffi");

use r2c_core::callbacks::{
    HostClock, HostFilePaths, HostHttp, HostLog, HostScheduler, HostStorage, HostTransport, PlatformServices,
};
use r2c_core::{CoreEngine, CoreEvent as NativeEvent, ModuleFlags as NativeFlags};
use std::sync::{Arc, Mutex};

#[derive(Debug, thiserror::Error)]
pub enum R2cError {
    #[error("failed")]
    Failed,
}

impl From<String> for R2cError {
    fn from(_value: String) -> Self {
        R2cError::Failed
    }
}

pub fn r2c_ping(nonce: String) -> String {
    r2c_core::ping(&nonce)
}

pub fn r2c_core_version() -> String {
    r2c_core::version().to_string()
}

pub fn estimate_display_allows(plus_minus_2s_m: f64, previously_shown: bool) -> bool {
    r2c_core::estimate_display_allows(plus_minus_2s_m, previously_shown)
}

pub fn estimate_display_cap_m(previously_shown: bool) -> f64 {
    r2c_core::estimate_display_cap_m(previously_shown)
}

pub fn bearing_abi_version() -> u32 {
    r2c_core::bearing::BearingEngine::abi_version()
}

#[derive(Clone, Debug)]
pub struct FitRay {
    pub lat: f64,
    pub lon: f64,
    pub bearing_deg: f64,
    pub t_ms: i64,
    pub sigma_deg: f64,
    pub detect2: bool,
}

#[derive(Clone, Debug)]
pub struct ProvisionalEllipse {
    pub lat: f64,
    pub lon: f64,
    pub major_m: f64,
    pub minor_m: f64,
    pub axis_deg: f64,
    pub spread_deg: f64,
    pub rays: u32,
}

#[derive(Clone, Debug)]
pub struct RotationLink {
    pub new_src: i32,
    pub old_src: i32,
}

#[derive(Clone, Debug)]
pub struct CarryTier {
    pub src_id: i32,
    pub tier: i32,
    pub override_subject: bool,
}

fn tier_from_i32(tier: i32) -> r2c_core::searcher::Tier {
    match tier {
        2 => r2c_core::searcher::Tier::T2Possible,
        3 => r2c_core::searcher::Tier::T3Likely,
        _ => r2c_core::searcher::Tier::T1Priority,
    }
}

pub fn is_drone_feature(has_r2c_prop: bool, folder_id: String, folder_title: String, own_folder_id: Option<String>) -> bool {
    r2c_core::searcher::is_drone_feature(
        has_r2c_prop,
        &folder_id,
        &folder_title,
        own_folder_id.as_deref(),
    )
}

pub fn carry_rotation_tier(new_src: i32, fresh_tier: i32, links: Vec<RotationLink>, previous: Vec<CarryTier>) -> i32 {
    let links: Vec<(i32, i32)> = links.into_iter().map(|l| (l.new_src, l.old_src)).collect();
    let previous: Vec<r2c_core::searcher::CarryIn> = previous
        .into_iter()
        .map(|p| r2c_core::searcher::CarryIn {
            src_id: p.src_id,
            tier: tier_from_i32(p.tier),
            override_subject: p.override_subject,
        })
        .collect();
    r2c_core::searcher::carry_rotation(new_src, tier_from_i32(fresh_tier), &links, &previous) as i32
}

pub fn fuse_winner(src_id: u32, rays: Vec<FitRay>, now_ms: i64) -> Option<ProvisionalEllipse> {
    let native: Vec<r2c_core::fits::FitRay> = rays
        .into_iter()
        .map(|r| r2c_core::fits::FitRay {
            lat: r.lat,
            lon: r.lon,
            bearing_deg: r.bearing_deg,
            t_ms: r.t_ms,
            sigma_deg: r.sigma_deg,
            detect2: r.detect2,
        })
        .collect();
    r2c_core::searcher::fuse_winner(src_id, &native, now_ms).map(|f| ProvisionalEllipse {
        lat: f.lat,
        lon: f.lon,
        major_m: f.major_m,
        minor_m: f.minor_m,
        axis_deg: f.axis_deg,
        spread_deg: f.spread_deg,
        rays: f.rays,
    })
}

pub fn fit_provisional(
    src_id: u32,
    rays: Vec<FitRay>,
    apex_lat: Option<f64>,
    apex_lon: Option<f64>,
    now_ms: i64,
    focused: bool,
) -> Option<ProvisionalEllipse> {
    let native: Vec<r2c_core::fits::FitRay> = rays
        .into_iter()
        .map(|r| r2c_core::fits::FitRay {
            lat: r.lat,
            lon: r.lon,
            bearing_deg: r.bearing_deg,
            t_ms: r.t_ms,
            sigma_deg: r.sigma_deg,
            detect2: r.detect2,
        })
        .collect();
    r2c_core::fits::provisional_fit(src_id, &native, apex_lat, apex_lon, now_ms, focused).map(|f| {
        ProvisionalEllipse {
            lat: f.lat,
            lon: f.lon,
            major_m: f.major_m,
            minor_m: f.minor_m,
            axis_deg: f.axis_deg,
            spread_deg: f.spread_deg,
            rays: f.rays,
        }
    })
}

#[derive(Clone, Debug)]
pub struct ModuleFlags {
    pub ping: bool,
    pub btrx_display_gate: bool,
    pub btrx_fits: bool,
    pub btrx_searcher: bool,
    pub btrx_protocol: bool,
    pub map_coverage: bool,
    pub tile_cache: bool,
    pub tracker: bool,
    pub clues: bool,
}

impl From<NativeFlags> for ModuleFlags {
    fn from(f: NativeFlags) -> Self {
        Self {
            ping: f.ping,
            btrx_display_gate: f.btrx_display_gate,
            btrx_fits: f.btrx_fits,
            btrx_searcher: f.btrx_searcher,
            btrx_protocol: f.btrx_protocol,
            map_coverage: f.map_coverage,
            tile_cache: f.tile_cache,
            tracker: f.tracker,
            clues: f.clues,
        }
    }
}

impl From<ModuleFlags> for NativeFlags {
    fn from(f: ModuleFlags) -> Self {
        Self {
            ping: f.ping,
            btrx_display_gate: f.btrx_display_gate,
            btrx_fits: f.btrx_fits,
            btrx_searcher: f.btrx_searcher,
            btrx_protocol: f.btrx_protocol,
            map_coverage: f.map_coverage,
            tile_cache: f.tile_cache,
            tracker: f.tracker,
            clues: f.clues,
        }
    }
}

pub fn shipping_flags() -> ModuleFlags {
    NativeFlags::shipping_defaults().into()
}

#[derive(Clone, Debug)]
pub struct HttpHeader {
    pub name: String,
    pub value: String,
}

#[derive(Clone, Debug)]
pub struct HttpRequest {
    pub method: String,
    pub url: String,
    pub headers: Vec<HttpHeader>,
    pub body: Vec<u8>,
}

#[derive(Clone, Debug)]
pub struct HttpResponse {
    pub status: i32,
    pub headers: Vec<HttpHeader>,
    pub body: Vec<u8>,
}

pub trait R2cClock: Send + Sync {
    fn monotonic_us(&self) -> i64;
    fn wall_ms(&self) -> i64;
}

pub trait R2cLog: Send + Sync {
    fn log(&self, level: i32, message: String);
}

pub trait R2cFilePaths: Send + Sync {
    fn path_for(&self, key: String) -> String;
}

pub trait R2cTransport: Send + Sync {
    fn send(&self, channel: String, payload: Vec<u8>) -> Result<(), R2cError>;
}

pub trait R2cHttp: Send + Sync {
    fn request(&self, request: HttpRequest) -> Result<HttpResponse, R2cError>;
}

pub trait R2cStorage: Send + Sync {
    fn read(&self, key: String) -> Result<Option<Vec<u8>>, R2cError>;
    fn write(&self, key: String, payload: Vec<u8>) -> Result<(), R2cError>;
    fn list(&self, prefix: String) -> Result<Vec<String>, R2cError>;
}

pub trait R2cScheduler: Send + Sync {
    fn schedule_tick(&self, delay_ms: u64);
}

#[derive(Clone, Debug)]
pub enum CoreEvent {
    Ping { nonce: String },
    PacketArrived { channel: String, payload: Vec<u8> },
    Position {
        t_us: i64,
        lat: f64,
        lon: f64,
        agl_m: f32,
        yaw_deg: f32,
    },
    TimerTick { now_us: i64 },
    DisplayGate {
        plus_minus_2s_m: f64,
        previously_shown: bool,
    },
}

#[derive(Clone, Debug)]
pub struct CoreResult {
    pub kind: String,
    pub text: String,
    pub flag: bool,
    pub number: f64,
}

struct ClockAdapter(Arc<dyn R2cClock>);
impl HostClock for ClockAdapter {
    fn monotonic_us(&self) -> i64 {
        self.0.monotonic_us()
    }
    fn wall_ms(&self) -> i64 {
        self.0.wall_ms()
    }
}

struct LogAdapter(Arc<dyn R2cLog>);
impl HostLog for LogAdapter {
    fn log(&self, level: i32, message: &str) {
        self.0.log(level, message.to_string());
    }
}

struct PathsAdapter(Arc<dyn R2cFilePaths>);
impl HostFilePaths for PathsAdapter {
    fn path_for(&self, key: &str) -> String {
        self.0.path_for(key.to_string())
    }
}

struct TransportAdapter(Arc<dyn R2cTransport>);
impl HostTransport for TransportAdapter {
    fn send(&self, channel: &str, bytes: &[u8]) -> Result<(), String> {
        self.0
            .send(channel.to_string(), bytes.to_vec())
            .map_err(|e| e.to_string())
    }
}

struct HttpAdapter(Arc<dyn R2cHttp>);
impl HostHttp for HttpAdapter {
    fn request(&self, request: r2c_core::HttpRequest) -> Result<r2c_core::HttpResponse, String> {
        let ffi = HttpRequest {
            method: request.method,
            url: request.url,
            headers: request
                .headers
                .into_iter()
                .map(|(name, value)| HttpHeader { name, value })
                .collect(),
            body: request.body,
        };
        let response = self.0.request(ffi).map_err(|e| e.to_string())?;
        Ok(r2c_core::HttpResponse {
            status: response.status,
            headers: response
                .headers
                .into_iter()
                .map(|h| (h.name, h.value))
                .collect(),
            body: response.body,
        })
    }
}

struct StorageAdapter(Arc<dyn R2cStorage>);
impl HostStorage for StorageAdapter {
    fn read(&self, key: &str) -> Result<Option<Vec<u8>>, String> {
        self.0.read(key.to_string()).map_err(|e| e.to_string())
    }
    fn write(&self, key: &str, bytes: &[u8]) -> Result<(), String> {
        self.0
            .write(key.to_string(), bytes.to_vec())
            .map_err(|e| e.to_string())
    }
    fn list(&self, prefix: &str) -> Result<Vec<String>, String> {
        self.0.list(prefix.to_string()).map_err(|e| e.to_string())
    }
}

struct SchedulerAdapter(Arc<dyn R2cScheduler>);
impl HostScheduler for SchedulerAdapter {
    fn schedule_tick(&self, delay_ms: u64) {
        self.0.schedule_tick(delay_ms);
    }
}

pub struct R2cCore {
    inner: Mutex<CoreEngine>,
}

impl R2cCore {
    pub fn new(
        clock: Box<dyn R2cClock>,
        log: Box<dyn R2cLog>,
        paths: Box<dyn R2cFilePaths>,
        transport: Box<dyn R2cTransport>,
        http: Box<dyn R2cHttp>,
        storage: Box<dyn R2cStorage>,
        scheduler: Box<dyn R2cScheduler>,
    ) -> Self {
        let services = PlatformServices {
            clock: Box::new(ClockAdapter(clock.into())),
            log: Box::new(LogAdapter(log.into())),
            paths: Box::new(PathsAdapter(paths.into())),
            transport: Box::new(TransportAdapter(transport.into())),
            http: Box::new(HttpAdapter(http.into())),
            storage: Box::new(StorageAdapter(storage.into())),
            scheduler: Box::new(SchedulerAdapter(scheduler.into())),
        };
        Self {
            inner: Mutex::new(CoreEngine::new(services, NativeFlags::shipping_defaults())),
        }
    }

    pub fn set_flags(&self, flags: ModuleFlags) {
        if let Ok(mut inner) = self.inner.lock() {
            inner.set_flags(flags.into());
        }
    }

    pub fn flags(&self) -> ModuleFlags {
        self.inner
            .lock()
            .map(|inner| inner.flags().clone().into())
            .unwrap_or_else(|_| NativeFlags::shipping_defaults().into())
    }

    pub fn handle(&self, event: CoreEvent) -> CoreResult {
        let native = match event {
            CoreEvent::Ping { nonce } => NativeEvent::Ping { nonce },
            CoreEvent::PacketArrived { channel, payload } => NativeEvent::PacketArrived {
                channel,
                bytes: payload,
            },
            CoreEvent::Position {
                t_us,
                lat,
                lon,
                agl_m,
                yaw_deg,
            } => NativeEvent::Position {
                t_us,
                lat,
                lon,
                agl_m,
                yaw_deg,
            },
            CoreEvent::TimerTick { now_us } => NativeEvent::TimerTick { now_us },
            CoreEvent::DisplayGate {
                plus_minus_2s_m,
                previously_shown,
            } => NativeEvent::DisplayGate {
                plus_minus_2s_m,
                previously_shown,
            },
        };
        let result = self
            .inner
            .lock()
            .map(|mut inner| inner.handle(native))
            .unwrap_or(r2c_core::CoreResult {
                kind: "error".into(),
                text: "core lock poisoned".into(),
                flag: false,
                number: 0.0,
            });
        CoreResult {
            kind: result.kind,
            text: result.text,
            flag: result.flag,
            number: result.number,
        }
    }
}
