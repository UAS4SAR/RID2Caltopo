// UniFFI 0.28 emits a blank line after a doc comment in the generated scaffolding.
#![allow(clippy::empty_line_after_doc_comments)]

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

pub fn btrx_crc16(data: Vec<u8>) -> u16 {
    r2c_core::protocol::crc16(&data)
}

pub fn btrx_encode_frame(msg_type: u8, seq: u8, pod_id: u32, flags: u8, payload: Vec<u8>) -> Option<Vec<u8>> {
    r2c_core::protocol::encode_frame(msg_type, seq, pod_id, flags, &payload).ok()
}

#[derive(Clone, Debug)]
pub struct DecodedFrame {
    pub ok: bool,
    pub rejection: String,
    pub message: String,
    pub version: u8,
    pub msg_type: u8,
    pub seq: u8,
    pub pod_id: u32,
    pub flags: u8,
    pub payload: Vec<u8>,
    pub type_name: String,
}

pub fn btrx_decode_frame(buf: Vec<u8>) -> DecodedFrame {
    match r2c_core::protocol::decode_frame(&buf) {
        Ok(frame) => DecodedFrame {
            ok: true,
            rejection: String::new(),
            message: String::new(),
            version: frame.version,
            msg_type: frame.msg_type,
            seq: frame.seq,
            pod_id: frame.pod_id,
            flags: frame.flags,
            type_name: r2c_core::protocol::type_name(frame.msg_type).to_string(),
            payload: frame.payload,
        },
        Err(err) => DecodedFrame {
            ok: false,
            rejection: err.reason.as_str().to_string(),
            message: err.message,
            version: err.version.unwrap_or(0),
            msg_type: 0,
            seq: 0,
            pod_id: 0,
            flags: 0,
            payload: Vec::new(),
            type_name: String::new(),
        },
    }
}

#[derive(Clone, Debug)]
pub struct ParsedHealth {
    pub uptime_s: u32,
    pub build_hash: u16,
    pub role: u8,
    pub source: u8,
    pub confirmed: u8,
    pub flags: u16,
    pub phone_lost: Option<u32>,
    pub port_build: Option<u16>,
    pub sess_gen: Option<u16>,
    pub sess_count: Option<u16>,
    pub sess_crc: Option<u16>,
}

pub fn btrx_parse_health(payload: Vec<u8>) -> Option<ParsedHealth> {
    r2c_core::protocol::parse_health(&payload).map(|h| ParsedHealth {
        uptime_s: h.uptime_s,
        build_hash: h.build_hash,
        role: h.role,
        source: h.source,
        confirmed: h.confirmed,
        flags: h.flags,
        phone_lost: h.phone_lost,
        port_build: h.port_build,
        sess_gen: h.sess_gen,
        sess_count: h.sess_count,
        sess_crc: h.sess_crc,
    })
}

pub fn display_presence(age_s: f32) -> f32 {
    r2c_core::display::presence(age_s)
}

#[derive(Clone, Debug)]
pub struct EllipseStyle {
    pub presence: f32,
    pub dim_mul: f32,
    pub fill_alpha: f32,
    pub stroke_alpha: f32,
    pub stroke_width: f32,
    pub dashed: bool,
}

pub fn search_ellipse_style(thin: bool, faint: bool, dim: bool, age_s: f32) -> EllipseStyle {
    let s = r2c_core::display::search_ellipse_style(thin, faint, dim, age_s);
    EllipseStyle {
        presence: s.presence,
        dim_mul: s.dim_mul,
        fill_alpha: s.fill_alpha,
        stroke_alpha: s.stroke_alpha,
        stroke_width: s.stroke_width,
        dashed: s.dashed,
    }
}

pub fn mute_limit_for_build(build_hash: Option<u16>) -> u32 {
    r2c_core::mute::limit_for_build(build_hash)
}

#[derive(Clone, Debug)]
pub struct MuteSource {
    pub src_id: i32,
    pub first_heard_us: i64,
    pub prio: Option<String>,
    pub rssi_dbm: Option<i32>,
}

#[derive(Clone, Debug)]
pub struct MuteDesired {
    pub kept: Vec<i32>,
    pub overflow: u32,
}

pub fn mute_desired(sources: Vec<MuteSource>, limit: u32) -> MuteDesired {
    let native: Vec<r2c_core::mute::MuteSource> = sources
        .into_iter()
        .map(|s| r2c_core::mute::MuteSource {
            src_id: s.src_id,
            first_heard_us: s.first_heard_us,
            prio: s.prio,
            rssi_dbm: s.rssi_dbm,
        })
        .collect();
    let got = r2c_core::mute::desired(&native, limit);
    MuteDesired {
        kept: got.kept,
        overflow: got.overflow,
    }
}

pub fn desk_accept_pod_traffic(
    backlog: bool,
    paired_node: Option<u32>,
    paired_pod_id: u32,
    from_node: u32,
    frame_pod_id: u32,
) -> String {
    match r2c_core::desk_pod::accepts_pod_traffic(backlog, paired_node, paired_pod_id, from_node, frame_pod_id) {
        r2c_core::desk_pod::AcceptKind::Accept => "ACCEPT".into(),
        r2c_core::desk_pod::AcceptKind::Backlog => "BACKLOG".into(),
        r2c_core::desk_pod::AcceptKind::Unpaired => "UNPAIRED".into(),
        r2c_core::desk_pod::AcceptKind::OtherNode => "OTHER_NODE".into(),
        r2c_core::desk_pod::AcceptKind::PodIdMismatch => "POD_ID_MISMATCH".into(),
    }
}

pub fn desk_from_desk(local_node: Option<u32>, from_node: u32) -> bool {
    r2c_core::desk_pod::from_desk(local_node, from_node)
}

pub fn desk_paired_quiet(now_ms: i64, last_paired_heard_ms: i64, quiet_watch_since_ms: i64) -> bool {
    r2c_core::desk_pod::paired_quiet(now_ms, last_paired_heard_ms, quiet_watch_since_ms)
}

pub fn desk_pair_request_stale(now_ms: i64, last_request_ms: i64) -> bool {
    r2c_core::desk_pod::pair_request_stale(now_ms, last_request_ms)
}

#[derive(Clone, Debug)]
pub struct SessionIgnoreOut {
    pub op: u8,
    pub batch_seq: u8,
    pub ttl_min: u8,
    pub ids: Vec<u16>,
    pub vo_remove: bool,
}

pub struct R2cSessionIgnore {
    inner: Mutex<r2c_core::session_ignore::SessionIgnoreSync>,
}

impl Default for R2cSessionIgnore {
    fn default() -> Self {
        Self::new()
    }
}

impl R2cSessionIgnore {
    pub fn new() -> Self {
        Self {
            inner: Mutex::new(r2c_core::session_ignore::SessionIgnoreSync::new()),
        }
    }

    fn with<T>(&self, f: impl FnOnce(&mut r2c_core::session_ignore::SessionIgnoreSync) -> T) -> T {
        let mut guard = self.inner.lock().expect("session ignore lock");
        f(&mut guard)
    }

    pub fn reset(&self) {
        self.with(|s| s.reset());
    }

    pub fn note_build(&self, build_hash: Option<u16>, health_len: u32, port_build: Option<u16>) {
        self.with(|s| s.note_build(build_hash, health_len as usize, port_build));
    }

    pub fn pod_sync(&self) -> String {
        self.with(|s| s.pod_sync.as_str().to_string())
    }

    pub fn mismatch_text(&self) -> Option<String> {
        self.with(|s| s.mismatch_text.clone())
    }

    pub fn queue_add(&self, src_id: u16, addr_type: u8, mac: Vec<u8>, now_ms: i64, remaining_ms: i64) {
        let mut bytes = [0u8; 6];
        for (i, b) in mac.iter().take(6).enumerate() {
            bytes[i] = *b;
        }
        self.with(|s| {
            s.queue_add(
                src_id,
                r2c_core::session_ignore::Addr {
                    addr_type,
                    mac: bytes,
                },
                now_ms,
                remaining_ms,
            )
        });
    }

    pub fn queue_remove(&self, src_id: u16, vo: bool) {
        self.with(|s| s.queue_remove(src_id, vo));
    }

    pub fn queue_clear(&self) {
        self.with(|s| s.queue_clear());
    }

    pub fn note_heard(&self, src_id: u16, now_ms: i64) {
        self.with(|s| s.note_heard(src_id, now_ms));
    }

    pub fn on_pod_restart(&self) {
        self.with(|s| s.on_pod_restart());
    }

    pub fn on_health(&self, gen: u16, count: u16, crc: u16, now_ms: i64) {
        self.with(|s| s.on_health(gen, count, crc, now_ms));
    }

    #[allow(clippy::too_many_arguments)]
    pub fn on_ack(&self, op: u8, batch_seq: u8, ok: u8, total: u16, crc: u16, sess_gen: u16, now_ms: i64) {
        self.with(|s| s.on_ack(op, batch_seq, ok, total, crc, sess_gen, now_ms));
    }

    pub fn tick(&self, now_ms: i64, mute_frames_in_window: u32, max_ids: u32) -> Option<SessionIgnoreOut> {
        self.with(|s| {
            s.tick(now_ms, mute_frames_in_window as usize, max_ids as usize)
                .map(|f| SessionIgnoreOut {
                    op: f.op,
                    batch_seq: f.batch_seq,
                    ttl_min: f.ttl_min,
                    ids: f.ids,
                    vo_remove: f.vo_remove,
                })
        })
    }

    pub fn take_logs(&self) -> Vec<String> {
        self.with(|s| s.take_logs())
    }

    pub fn held_ids(&self) -> Vec<u16> {
        self.with(|s| s.held_ids())
    }
}

pub fn pinpoint_arrow(delta: Option<f64>) -> String {
    r2c_core::pinpoint::arrow_of(delta).to_string()
}

pub fn pinpoint_bars(best: Option<f64>) -> i32 {
    r2c_core::pinpoint::bars_of(best)
}

pub fn pinpoint_turn(
    oldest_yaw_x10: Option<i32>,
    newest_yaw_x10: Option<i32>,
    newest_ok: bool,
    dt_s: f64,
    samples: u32,
) -> String {
    r2c_core::pinpoint::turn_of(oldest_yaw_x10, newest_yaw_x10, newest_ok, dt_s, samples).to_string()
}

pub fn pinpoint_temp_slots(candidates: Vec<MuteSource>, free: u32) -> Vec<i32> {
    let rows: Vec<(i32, Option<i32>, i64)> = candidates
        .into_iter()
        .map(|c| (c.src_id, c.rssi_dbm, c.first_heard_us))
        .collect();
    r2c_core::pinpoint::temp_slots(&rows, free)
}

pub fn steering_delta_db(rssi_port: i32, rssi_stbd: i32, roll_correction: bool, imu_ok: bool, roll_x2: i32) -> f64 {
    r2c_core::steering::delta_db(rssi_port, rssi_stbd, roll_correction, imu_ok, roll_x2)
}

pub fn steering_side_candidate(delta: f64, current: Option<String>) -> String {
    r2c_core::steering::side_candidate(delta, current.as_deref()).to_string()
}

pub fn steering_length_for(sum_dbm: f64) -> f64 {
    r2c_core::steering::length_for(sum_dbm)
}

#[derive(Clone, Debug)]
pub struct ReadinessOut {
    pub ready: bool,
    pub fails: Vec<String>,
}

#[allow(clippy::too_many_arguments)]
pub fn readiness_evaluate(
    desk_ready: bool,
    paired: bool,
    paired_age_ms: i64,
    drone_build: Option<u16>,
    desk_build: Option<u16>,
    steer_age_s: Option<f32>,
    health_imu_ok: Option<bool>,
    health_imu_missing: bool,
    drone_health_age_s: Option<f32>,
) -> ReadinessOut {
    let out = r2c_core::readiness::evaluate(&r2c_core::readiness::ReadinessInput {
        desk_ready,
        paired,
        paired_age_ms,
        drone_build,
        desk_build,
        steer_age_s,
        health_imu_ok,
        health_imu_missing,
        drone_health_age_s,
    });
    ReadinessOut {
        ready: out.ready,
        fails: out.fails,
    }
}

pub fn imu_can_start(busy: bool, compass_blocks: bool) -> bool {
    r2c_core::imu_cal::can_start(busy, compass_blocks)
}

pub fn imu_can_start_starboard(busy: bool, compass_blocks: bool, stbd_ready: bool, failed_with_level: bool) -> bool {
    r2c_core::imu_cal::can_start_starboard(busy, compass_blocks, stbd_ready, failed_with_level)
}

pub fn ota_ordered_nodes(nodes: Vec<u8>) -> Vec<u8> {
    r2c_core::ota::ordered_nodes(&nodes)
}

pub fn ota_starboard_blocked(nodes: Vec<u8>, port_build: Option<u16>, bundled: u16) -> bool {
    r2c_core::ota::starboard_blocked_by_port(&nodes, port_build, bundled)
}

#[allow(clippy::too_many_arguments)]
pub fn coverage_gate(
    enabled: bool,
    has_sei: bool,
    lat: f64,
    lon: f64,
    heading: f64,
    pitch: f64,
    hfov: f64,
    agl: Option<f64>,
    pitch_gate: f64,
) -> String {
    r2c_core::coverage::gate(enabled, has_sei, lat, lon, heading, pitch, hfov, agl, pitch_gate).to_string()
}

#[derive(Clone, Debug)]
pub struct CellIndex {
    pub ix: i32,
    pub iy: i32,
}

pub fn coverage_cell_index(lat: f64, lon: f64, origin_lat: f64, origin_lon: f64, cell_m: f64) -> CellIndex {
    let (ix, iy) = r2c_core::coverage::cell_index(lat, lon, origin_lat, origin_lon, cell_m);
    CellIndex { ix, iy }
}

pub fn coverage_pixels_per_foot(slant_m: f64, hfov_deg: f64, image_width_px: f64) -> f64 {
    r2c_core::coverage::pixels_per_foot(slant_m, hfov_deg, image_width_px)
}

pub fn coverage_choose_cell_px(grid_w: i32, grid_h: i32, max_dim: i32) -> i32 {
    r2c_core::coverage::choose_cell_px(grid_w, grid_h, max_dim)
}

pub fn coverage_clamp_view_depth(depth: f64) -> f64 {
    r2c_core::coverage::clamp_view_depth(depth)
}

pub fn coverage_sector_for_heading(heading: f64) -> i32 {
    r2c_core::coverage::sector_for_heading(heading)
}

pub fn coverage_lon_to_merc_x(lon_deg: f64) -> f64 {
    r2c_core::coverage::lon_to_merc_x(lon_deg)
}

pub fn coverage_lat_to_merc_y(lat_deg: f64) -> f64 {
    r2c_core::coverage::lat_to_merc_y(lat_deg)
}

#[derive(Clone, Debug)]
pub struct CoveragePass {
    pub px_per_foot: f64,
    pub dwell_ms: Option<f64>,
}

#[derive(Clone, Debug)]
pub struct CellShade {
    pub shaded: bool,
    pub ratio: f64,
    pub r: u8,
    pub g: u8,
    pub b: u8,
    pub a: u8,
}

#[allow(clippy::too_many_arguments)]
pub fn coverage_cell_shade(
    visible_ppf: f64,
    ir_ppf: f64,
    required_ppf: f64,
    required_ir_ppf: f64,
    min_dwell_seconds: f64,
    bidirectional: bool,
    bidirectional_covered: bool,
    passes: Vec<CoveragePass>,
) -> CellShade {
    let native: Vec<r2c_core::coverage::CoveragePass> = passes
        .into_iter()
        .map(|p| r2c_core::coverage::CoveragePass {
            px_per_foot: p.px_per_foot,
            dwell_ms: p.dwell_ms,
        })
        .collect();
    let shade = r2c_core::coverage::cell_shade(
        visible_ppf,
        ir_ppf,
        required_ppf,
        required_ir_ppf,
        min_dwell_seconds,
        bidirectional,
        bidirectional_covered,
        &native,
    );
    CellShade {
        shaded: shade.shaded,
        ratio: shade.ratio,
        r: shade.r,
        g: shade.g,
        b: shade.b,
        a: shade.a,
    }
}

#[allow(clippy::too_many_arguments)]
pub fn coverage_tiff_description(
    drones: Vec<String>,
    pilots: Vec<String>,
    start_stamp: String,
    finish_stamp: String,
    cell_size: String,
    cell_count: i32,
    pitch_gate: f64,
    sensor_target: String,
    bidirectional: bool,
    min_dwell_seconds: f64,
) -> String {
    r2c_core::coverage::tiff_description(
        &drones,
        &pilots,
        &start_stamp,
        &finish_stamp,
        &cell_size,
        cell_count,
        pitch_gate,
        &sensor_target,
        bidirectional,
        min_dwell_seconds,
    )
}

pub fn coverage_cell_size_text(meters: f64, imperial: bool) -> String {
    r2c_core::coverage::cell_size_text(meters, imperial)
}

pub fn coverage_sensor_target_text(mode: String, target_name: String, px_per_foot: f64, imperial: bool) -> String {
    r2c_core::coverage::sensor_target_text(&mode, &target_name, px_per_foot, imperial)
}

pub fn coverage_software_name(version: String) -> String {
    r2c_core::coverage::software_name(&version)
}

pub fn publisher_sheet_title(device_name: Option<String>, mode: String) -> String {
    r2c_core::publisher::sheet_title(device_name.as_deref(), &mode)
}

pub fn publisher_dated_sheet_title(device_name: Option<String>, mode: String, day_prefix: String) -> String {
    r2c_core::publisher::dated_sheet_title(device_name.as_deref(), &mode, &day_prefix)
}

pub fn publisher_deterministic_sheet_id(device_id: String, map_id: String, mode: String) -> String {
    r2c_core::publisher::deterministic_sheet_id(&device_id, &map_id, &mode)
}

pub fn publisher_dated_sheet_id(device_id: String, map_id: String, mode: String, day_prefix: String) -> String {
    r2c_core::publisher::dated_deterministic_sheet_id(&device_id, &map_id, &mode, &day_prefix)
}

#[derive(Clone, Debug)]
pub struct PublisherSheet {
    pub id: String,
    pub title: String,
}

pub fn publisher_match_sheet(
    sheets: Vec<PublisherSheet>,
    deterministic_id: String,
    stored_id: Option<String>,
    title: String,
) -> Option<String> {
    let native: Vec<r2c_core::publisher::MapSheet> = sheets
        .into_iter()
        .map(|s| r2c_core::publisher::MapSheet {
            id: s.id,
            title: s.title,
        })
        .collect();
    r2c_core::publisher::match_existing_sheet(&native, &deterministic_id, stored_id.as_deref(), &title)
}

pub fn publisher_is_publish_path(path: Option<String>) -> bool {
    r2c_core::publisher::is_coverage_publish_path(path.as_deref())
}

#[derive(Clone, Debug)]
pub struct ProgressOut {
    pub kind: String,
    pub message: String,
    pub backend_image_id: String,
    pub max_zoom: Option<i32>,
    pub downloadable_size: Option<i64>,
}

pub fn publisher_parse_progress(
    present: bool,
    state: String,
    error: Option<String>,
    image_id: Option<String>,
    max_zoom: Option<i32>,
    downloadable_size: Option<i64>,
) -> ProgressOut {
    let out = r2c_core::publisher::parse_progress(
        present,
        &state,
        error.as_deref(),
        image_id.as_deref(),
        max_zoom,
        downloadable_size,
    );
    ProgressOut {
        kind: out.kind,
        message: out.message,
        backend_image_id: out.backend_image_id,
        max_zoom: out.max_zoom,
        downloadable_size: out.downloadable_size,
    }
}

pub fn publisher_map_geo_image_json(
    backend_image_id: String,
    title: String,
    folder_id: Option<String>,
    id: Option<String>,
    max_zoom: Option<i32>,
    downloadable_size: Option<i64>,
) -> String {
    r2c_core::publisher::map_geo_image_json(
        &backend_image_id,
        &title,
        folder_id.as_deref(),
        id.as_deref(),
        max_zoom,
        downloadable_size,
    )
}

pub fn tile_default_limit(free: i64) -> i64 {
    r2c_core::tile_cache::default_limit(free)
}

pub fn tile_budget_fits(used: i64, reserved: i64, incoming: i64, limit: i64) -> bool {
    r2c_core::tile_cache::budget_fits(used, reserved, incoming, limit)
}

pub fn tile_trim_bytes(max_bytes: i64) -> i64 {
    r2c_core::tile_cache::trim_bytes(max_bytes)
}

pub fn tile_cache_age_days(configured: i64) -> i64 {
    r2c_core::tile_cache::cache_age_days(configured)
}

pub fn tile_fetch_concurrency(source_id: String) -> i32 {
    r2c_core::tile_cache::fetch_concurrency(&source_id)
}

pub fn tile_allows_package_export(source_id: String) -> bool {
    r2c_core::tile_cache::allows_package_export(&source_id)
}

pub fn tile_allows_offline_download(source_id: String, url: String) -> bool {
    r2c_core::tile_cache::allows_offline_download(&source_id, &url)
}

#[derive(Clone, Debug)]
pub struct ZoomRange {
    pub min_zoom: i32,
    pub max_zoom: i32,
}

pub fn tile_clamp_zoom(source_id: String, min_zoom: i32, max_zoom: i32) -> Option<ZoomRange> {
    r2c_core::tile_cache::clamp_zoom_range(&source_id, min_zoom, max_zoom).map(|(min_zoom, max_zoom)| ZoomRange {
        min_zoom,
        max_zoom,
    })
}

#[derive(Clone, Debug)]
pub struct OverzoomTile {
    pub source_zoom: i32,
    pub source_x: i32,
    pub source_y: i32,
    pub zoom_delta: i32,
    pub child_x: i32,
    pub child_y: i32,
}

pub fn tile_overzoom(
    requested_zoom: i32,
    requested_x: i32,
    requested_y: i32,
    source_max_zoom: i32,
) -> Option<OverzoomTile> {
    r2c_core::tile_cache::overzoom(requested_zoom, requested_x, requested_y, source_max_zoom).map(|o| OverzoomTile {
        source_zoom: o.source_zoom,
        source_x: o.source_x,
        source_y: o.source_y,
        zoom_delta: o.zoom_delta,
        child_x: o.child_x,
        child_y: o.child_y,
    })
}

pub fn tile_hash_blocked(hash: String, blocked: Vec<String>) -> bool {
    r2c_core::tile_cache::hash_blocked(&hash, &blocked)
}

#[derive(Clone, Debug)]
pub struct CacheEntry {
    pub key: String,
    pub size_bytes: i64,
    pub accessed_at_ms: i64,
    pub created_at_ms: i64,
    pub reserved: bool,
}

pub fn tile_evict_victims(
    entries: Vec<CacheEntry>,
    created_before_ms: i64,
    trim_to_bytes: i64,
    used_bytes: i64,
) -> Vec<String> {
    let native: Vec<r2c_core::tile_cache::CacheEntry> = entries
        .into_iter()
        .map(|e| r2c_core::tile_cache::CacheEntry {
            key: e.key,
            size_bytes: e.size_bytes,
            accessed_at_ms: e.accessed_at_ms,
            created_at_ms: e.created_at_ms,
            reserved: e.reserved,
        })
        .collect();
    r2c_core::tile_cache::evict_victims(&native, created_before_ms, trim_to_bytes, used_bytes)
}

pub fn tile_offline_count(north: f64, south: f64, west: f64, east: f64, min_zoom: i32, max_zoom: i32) -> i32 {
    r2c_core::tile_cache::offline_tile_count(north, south, west, east, min_zoom, max_zoom)
}

pub fn tracker_equal_jitter_ms(delay_ms: i64, random_unit: f64) -> i64 {
    r2c_core::tracker::equal_jitter_ms(delay_ms, random_unit)
}

#[derive(Clone, Debug)]
pub struct RetryDelay {
    pub delay_ms: i64,
    pub next_delay_ms: i64,
}

pub fn tracker_retry_delay(
    next_delay_ms: i64,
    ack_timeout: bool,
    legacy_immediate_ack_retry: bool,
    commit: bool,
) -> RetryDelay {
    let (delay_ms, next_delay_ms) =
        r2c_core::tracker::retry_delay(next_delay_ms, ack_timeout, legacy_immediate_ack_retry, commit);
    RetryDelay {
        delay_ms,
        next_delay_ms,
    }
}

pub fn tracker_delay_after_open(next_delay_ms: i64, legacy_immediate_ack_retry: bool) -> i64 {
    r2c_core::tracker::delay_after_open(next_delay_ms, legacy_immediate_ack_retry)
}

pub fn tracker_hello_ack_timeout_ms(socket_open: bool, legacy_immediate_ack_retry: bool) -> i64 {
    r2c_core::tracker::hello_ack_timeout_ms(socket_open, legacy_immediate_ack_retry)
}

pub fn tracker_hello_ack_timed_out(
    sent_at_ms: i64,
    now_ms: i64,
    socket_open: bool,
    legacy_immediate_ack_retry: bool,
) -> bool {
    r2c_core::tracker::hello_ack_timed_out(sent_at_ms, now_ms, socket_open, legacy_immediate_ack_retry)
}

pub fn tracker_ownership_score(dist_m: f64, caltopo_rtt_ms: i64) -> f64 {
    r2c_core::tracker::ownership_score(dist_m, caltopo_rtt_ms)
}

#[derive(Clone, Debug)]
pub struct OwnershipObservation {
    pub observer_guid: String,
    pub dist_m: f64,
    pub first_seen_ts: i64,
    pub expired: bool,
    pub caltopo_rtt_ms: i64,
}

#[derive(Clone, Debug)]
pub struct OwnerPick {
    pub owner_guid: String,
    pub score: f64,
    pub first_seen_ts: i64,
}

pub fn tracker_select_owner(observations: Vec<OwnershipObservation>) -> Option<OwnerPick> {
    let native: Vec<r2c_core::tracker::OwnershipObservation> = observations
        .into_iter()
        .map(|o| r2c_core::tracker::OwnershipObservation {
            observer_guid: o.observer_guid,
            dist_m: o.dist_m,
            first_seen_ts: o.first_seen_ts,
            expired: o.expired,
            caltopo_rtt_ms: o.caltopo_rtt_ms,
        })
        .collect();
    r2c_core::tracker::select_owner(&native).map(|(owner_guid, score, first_seen_ts)| OwnerPick {
        owner_guid,
        score,
        first_seen_ts,
    })
}

pub fn tracker_tablet_code(organization: String, tablet_name: String) -> String {
    r2c_core::tracker::tablet_code(&organization, &tablet_name)
}

pub fn tracker_stream_code(organization: String, tablet_name: String, video_stream: String) -> String {
    r2c_core::tracker::stream_code(&organization, &tablet_name, &video_stream)
}

pub fn tracker_recording_code(organization: String, tablet_name: String, session_id: String) -> String {
    r2c_core::tracker::recording_code(&organization, &tablet_name, &session_id)
}

pub fn tracker_organization_designator(tracker_url_prefix: String) -> Option<String> {
    r2c_core::tracker::organization_designator(&tracker_url_prefix)
}

pub fn tracker_websocket_url(tracker_url_prefix: String) -> String {
    r2c_core::tracker::websocket_url(&tracker_url_prefix)
}

pub fn tracker_standby_delay_ms(advertised_seconds: i64) -> i64 {
    r2c_core::tracker::standby_delay_ms(advertised_seconds)
}

pub fn tracker_startup_block_reason(state: String) -> Option<String> {
    r2c_core::tracker::startup_block_reason(&state).map(str::to_string)
}

pub fn tracker_message_type(json: String) -> Option<String> {
    r2c_core::tracker::message_type(&json)
}

#[allow(clippy::too_many_arguments)]
pub fn tracker_encode_hello(
    map_id: String,
    zone_id: String,
    name: String,
    device_model: String,
    platform: String,
    lat: Option<f64>,
    lon: Option<f64>,
    app_version: String,
    app_version_code: i64,
    functionality_release: i64,
    caltopo_rtt_ms: i64,
    btrx_active: Option<bool>,
) -> String {
    r2c_core::tracker_wire::encode_hello(&r2c_core::tracker_wire::HelloFields {
        map_id: &map_id,
        zone_id: &zone_id,
        name: &name,
        device_model: &device_model,
        platform: &platform,
        lat,
        lon,
        app_version: &app_version,
        app_version_code,
        functionality_release,
        caltopo_rtt_ms,
        btrx_active,
    })
}

#[allow(clippy::too_many_arguments)]
pub fn tracker_encode_heartbeat(
    seq: i64,
    map_id: String,
    zone_id: String,
    name: String,
    lat: Option<f64>,
    lon: Option<f64>,
    caltopo_rtt_ms: i64,
    btrx_active: Option<bool>,
) -> String {
    r2c_core::tracker_wire::encode_heartbeat(&r2c_core::tracker_wire::HeartbeatFields {
        seq,
        map_id: &map_id,
        zone_id: &zone_id,
        name: &name,
        lat,
        lon,
        caltopo_rtt_ms,
        btrx_active,
    })
}

/// Packed sighting fields. One UniFFI record keeps the JNA call to a single
/// `RustBuffer` so macOS arm64 hosts do not pass 18 by-value buffers.
#[derive(Clone, Debug)]
pub struct SightingEncode {
    pub first: bool,
    pub map_id: String,
    pub zone_id: String,
    pub name: String,
    pub remote_id: String,
    pub mapped_id: String,
    pub track_label: String,
    pub drone_ts: i64,
    pub lat: Option<f64>,
    pub lon: Option<f64>,
    pub alt_m: Option<f64>,
    pub distance_m: Option<f64>,
    pub heading_deg: Option<f64>,
    pub ground_speed_knots: Option<f64>,
    pub vertical_rate_fpm: Option<f64>,
    pub org: String,
    pub model: String,
    pub owner_name: String,
}

pub fn tracker_encode_sighting(fields: SightingEncode) -> String {
    r2c_core::tracker_wire::encode_sighting(&r2c_core::tracker_wire::SightingFields {
        first: fields.first,
        map_id: &fields.map_id,
        zone_id: &fields.zone_id,
        name: &fields.name,
        remote_id: &fields.remote_id,
        mapped_id: &fields.mapped_id,
        track_label: &fields.track_label,
        drone_ts: fields.drone_ts,
        lat: fields.lat,
        lon: fields.lon,
        alt_m: fields.alt_m,
        distance_m: fields.distance_m,
        heading_deg: fields.heading_deg,
        ground_speed_knots: fields.ground_speed_knots,
        vertical_rate_fpm: fields.vertical_rate_fpm,
        org: &fields.org,
        model: &fields.model,
        owner_name: &fields.owner_name,
    })
}

#[derive(Clone, Debug)]
pub struct HelloAck {
    pub canonical_device_name: String,
    pub recommended_app_version_code: Option<i64>,
    pub update_url: Option<String>,
    pub standby_park_sec: Option<i64>,
    pub idle_park_sec: Option<i64>,
    pub organization_config_version_ms: i64,
}

#[derive(Clone, Debug)]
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

pub fn tracker_decode_client_message(json: String) -> Option<ClientMessage> {
    r2c_core::tracker_wire::decode_client_message(&json).map(|msg| ClientMessage {
        message_type: msg.message_type,
        map_id: msg.map_id,
        zone_id: msg.zone_id,
        remote_id: msg.remote_id,
        mapped_id: msg.mapped_id,
        seq: msg.seq,
        drone_ts: msg.drone_ts,
        lat: msg.lat,
        lon: msg.lon,
    })
}

pub fn tracker_decode_hello_ack(json: String) -> Option<HelloAck> {
    r2c_core::tracker_wire::decode_hello_ack(&json).map(|ack| HelloAck {
        canonical_device_name: ack.canonical_device_name,
        recommended_app_version_code: ack.recommended_app_version_code,
        update_url: ack.update_url,
        standby_park_sec: ack.standby_park_sec,
        idle_park_sec: ack.idle_park_sec,
        organization_config_version_ms: ack.organization_config_version_ms,
    })
}

#[derive(Clone, Debug)]
pub struct HeartbeatAck {
    pub client_seq: i64,
    pub owner_lease_expire_ts: i64,
}

pub fn tracker_decode_heartbeat_ack(json: String) -> Option<HeartbeatAck> {
    r2c_core::tracker_wire::decode_heartbeat_ack(&json).map(|ack| HeartbeatAck {
        client_seq: ack.client_seq,
        owner_lease_expire_ts: ack.owner_lease_expire_ts,
    })
}

#[derive(Clone, Debug)]
pub struct OwnerAssigned {
    pub remote_id: String,
    pub owner_guid: String,
    pub lease_seq: i64,
    pub lease_expire_ts: i64,
}

pub fn tracker_decode_owner_assigned(json: String) -> Option<OwnerAssigned> {
    r2c_core::tracker_wire::decode_owner_assigned(&json).map(|msg| OwnerAssigned {
        remote_id: msg.remote_id,
        owner_guid: msg.owner_guid,
        lease_seq: msg.lease_seq,
        lease_expire_ts: msg.lease_expire_ts,
    })
}

pub fn tracker_lease_is_stale(incoming: i64, previous: Option<i64>) -> bool {
    r2c_core::tracker_wire::lease_is_stale(incoming, previous)
}

pub fn tracker_heartbeat_ack_decision(client_seq: i64, last_sent: i64, last_acked: i64) -> String {
    r2c_core::tracker_wire::heartbeat_ack_decision(client_seq, last_sent, last_acked).to_string()
}

pub fn tracker_sighting_throttled(
    local_owner: bool,
    last_sent_ms: Option<i64>,
    now_ms: i64,
    interval_ms: i64,
) -> bool {
    r2c_core::tracker_wire::sighting_throttled(local_owner, last_sent_ms, now_ms, interval_ms)
}

pub fn tracker_trusted_reauth_url(url: String) -> bool {
    r2c_core::tracker_wire::trusted_reauth_url(&url)
}

pub fn tracker_is_enrollment_url(url: String) -> bool {
    r2c_core::tracker_wire::is_enrollment_url(&url)
}

pub fn tracker_normalized_enrollment_url(value: String) -> Option<String> {
    r2c_core::tracker_wire::normalized_enrollment_url(&value)
}

pub fn tracker_enrollment_reauth_url(body: String) -> Option<String> {
    r2c_core::tracker_wire::enrollment_reauth_url(&body)
}

pub fn tracker_http_error_reauth_url(status: i64, body: String) -> Option<String> {
    r2c_core::tracker_wire::http_error_reauth_url(status, &body)
}

pub fn clue_photo_timeout_seconds(jpeg_bytes: i32) -> i32 {
    r2c_core::clues::photo_upload_timeout_seconds(jpeg_bytes)
}
pub fn clue_attempt_budget_seconds(jpeg_bytes: i32) -> i32 {
    r2c_core::clues::attempt_budget_seconds(jpeg_bytes)
}
pub fn clue_stops_auto_retry(last_upload_error: Option<String>) -> bool {
    r2c_core::clues::stops_auto_retry(last_upload_error.as_deref())
}
pub fn clue_is_photo_missing(last_upload_error: Option<String>) -> bool {
    r2c_core::clues::is_photo_missing(last_upload_error.as_deref())
}
pub fn clue_description_with_lost_photo(description: Option<String>) -> String {
    r2c_core::clues::description_with_lost_photo_note(description.as_deref())
}
pub fn clue_existing_backend_media(status: i32, message: Option<String>) -> bool {
    r2c_core::clues::is_existing_backend_media_error(status, message.as_deref())
}
pub fn clue_ambiguous_media_state(status: i32, message: Option<String>) -> bool {
    r2c_core::clues::is_ambiguous_media_state(status, message.as_deref())
}
pub fn clue_permanent_client_failure(status: i32) -> bool {
    r2c_core::clues::is_permanent_client_failure(status)
}
pub fn clue_plain_upload_error(raw: Option<String>) -> String {
    r2c_core::clues::plain_upload_error(raw.as_deref())
}
pub fn clue_failure_fingerprint(status: i32, message: Option<String>) -> String {
    r2c_core::clues::permanent_failure_fingerprint(status, message.as_deref())
}
pub fn clue_backoff_delay_ms(attempt_index: i32) -> i64 {
    r2c_core::clues::backoff_delay_ms(attempt_index)
}
pub fn clue_is_confirmed(upload_state: String, parts_reconciled: bool, has_legacy_ids: bool) -> bool {
    r2c_core::clues::is_confirmed(&upload_state, parts_reconciled, has_legacy_ids)
}
pub fn clue_may_auto_upload(upload_state: String, confirmed: bool, remotely_deleted: bool) -> bool {
    r2c_core::clues::may_auto_upload(&upload_state, confirmed, remotely_deleted)
}
pub fn clue_decide_probe(confirmed: bool, marker: bool, media: bool, link: bool) -> String {
    r2c_core::clues::decide_probe(confirmed, marker, media, link).to_string()
}
pub fn clue_needs_auto_reverify(upload_state: String, parts_reconciled: bool) -> bool {
    r2c_core::clues::needs_auto_reverify(&upload_state, parts_reconciled)
}
pub fn clue_wake_start_owner(owner_active: bool) -> bool {
    r2c_core::clues::wake_start_owner(owner_active)
}
pub fn clue_folder_id_for_send(
    initial_read_completed: bool,
    cached: Option<String>,
    ensured: Option<String>,
) -> Option<String> {
    r2c_core::clues::folder_id_for_send(initial_read_completed, cached.as_deref(), ensured.as_deref())
}
pub fn clue_normalized_folder_name(name: Option<String>) -> String {
    r2c_core::clues::normalized_track_folder_name(name.as_deref())
}
pub fn clue_folder_titles_match(title: Option<String>, expected: Option<String>) -> bool {
    r2c_core::clues::folder_titles_match(title.as_deref(), expected.as_deref())
}
pub fn clue_archive_folder_name(track_folder_name: Option<String>, day_stamp: String) -> String {
    r2c_core::clues::archive_folder_name(track_folder_name.as_deref(), &day_stamp)
}
pub fn clue_media_id(marker_id: String) -> String {
    r2c_core::clues::clue_media_id(&marker_id)
}
pub fn clue_link_id(marker_id: String) -> String {
    r2c_core::clues::clue_link_id(&marker_id)
}
#[allow(clippy::too_many_arguments)]
pub fn clue_marker_json(
    marker_id: String,
    title: String,
    description: String,
    created_ms: i64,
    lat: f64,
    lon: f64,
    folder_id: Option<String>,
) -> String {
    r2c_core::clues::marker_json(
        &marker_id,
        &title,
        &description,
        created_ms,
        lat,
        lon,
        folder_id.as_deref(),
    )
}
pub fn clue_media_json(creator: String) -> String {
    r2c_core::clues::media_json(&creator)
}
pub fn clue_media_data_json(creator: String, base64_jpeg: String) -> String {
    r2c_core::clues::media_data_json(&creator, &base64_jpeg)
}
#[allow(clippy::too_many_arguments)]
pub fn clue_link_json(
    link_id: String,
    marker_id: String,
    media_id: String,
    title: String,
    description: String,
    created_ms: i64,
    lat: f64,
    lon: f64,
) -> String {
    r2c_core::clues::link_json(&link_id, &marker_id, &media_id, &title, &description, created_ms, lat, lon)
}
pub fn clue_live_track_json(
    live_track_id: String,
    label: String,
    folder_id: Option<String>,
    description: Option<String>,
    device_id: String,
    zone_id: Option<String>,
) -> String {
    r2c_core::clues::live_track_json(
        &live_track_id,
        &label,
        folder_id.as_deref(),
        description.as_deref(),
        &device_id,
        zone_id.as_deref(),
    )
}
pub fn clue_folder_json(title: String, visible: bool, label_visible: bool) -> String {
    r2c_core::clues::folder_json(&title, visible, label_visible)
}
pub fn clue_shape_archive_json(
    shape_id: String,
    title: String,
    folder_id: String,
    updated: String,
    coordinates_json: String,
    point_count: i32,
    description: Option<String>,
) -> String {
    r2c_core::clues::shape_archive_json(
        &shape_id,
        &title,
        &folder_id,
        &updated,
        &coordinates_json,
        point_count,
        description.as_deref(),
    )
}
pub fn clue_awaiting_initial_decision(map_nonempty: bool, automatic_blocked: bool) -> String {
    r2c_core::clues::awaiting_initial_decision(map_nonempty, automatic_blocked).to_string()
}
pub fn clue_awaiting_cold_load_decision(decision: String, publication_started: bool) -> String {
    r2c_core::clues::awaiting_cold_load_decision(&decision, publication_started)
}
pub fn clue_awaiting_can_bind_open_review(
    finished: bool,
    decision: String,
    map_empty: bool,
    ownership_review: bool,
    automatic_blocked: bool,
    connected_map_nonempty: bool,
) -> bool {
    r2c_core::clues::awaiting_can_bind_open_review(
        finished,
        &decision,
        map_empty,
        ownership_review,
        automatic_blocked,
        connected_map_nonempty,
    )
}
pub fn clue_archive_confirmed(decision: String, archive_confirmed: bool, has_archive_id: bool) -> bool {
    r2c_core::clues::archive_confirmed(&decision, archive_confirmed, has_archive_id)
}
pub fn clue_may_auto_archive(confirmed: bool, remotely_deleted: bool) -> bool {
    r2c_core::clues::may_auto_archive(confirmed, remotely_deleted)
}
pub fn clue_shows_in_awaiting_inbox(decision: String, confirmed: bool) -> bool {
    r2c_core::clues::shows_in_awaiting_inbox(&decision, confirmed)
}
pub fn clue_may_attach_live_track(id: String, created_by_this_tablet: bool, already_archived: bool) -> bool {
    r2c_core::clues::may_attach_live_track(&id, created_by_this_tablet, already_archived)
}
pub fn clue_shape_id_for_archive(
    current_id: String,
    created_by_this_tablet: bool,
    already_archived: bool,
    minted: String,
) -> String {
    r2c_core::clues::shape_id_for_archive(&current_id, created_by_this_tablet, already_archived, &minted)
}
pub fn clue_flight_already_started(publication_started: bool, interrupted_present: bool) -> bool {
    r2c_core::clues::flight_already_started(publication_started, interrupted_present)
}
pub fn clue_restart_should_recover(started_on_map: bool, journal_point_count: i32, live_track_id: String) -> bool {
    r2c_core::clues::restart_should_recover(started_on_map, journal_point_count, &live_track_id)
}
pub fn clue_restart_upload_once(may_auto_publish: bool, requires_hold: bool) -> bool {
    r2c_core::clues::restart_upload_once(may_auto_publish, requires_hold)
}
pub fn clue_awaiting_finish_decision(
    decision: String,
    map_nonempty: bool,
    publication_started: bool,
    ownership_review: bool,
    automatic_blocked: bool,
) -> String {
    r2c_core::clues::awaiting_finish_decision(
        &decision,
        map_nonempty,
        publication_started,
        ownership_review,
        automatic_blocked,
    )
}
pub fn clue_awaiting_operator_decision(map_present: bool) -> String {
    r2c_core::clues::awaiting_operator_decision(map_present).to_string()
}
pub fn clue_awaiting_publication_id(decision: String, map_matches: bool, flight_id: String) -> Option<String> {
    r2c_core::clues::awaiting_publication_id(&decision, map_matches, &flight_id)
}

pub fn caltopo_team_usable(team_credentials_present: bool, team_access_refused: bool) -> bool {
    r2c_core::caltopo::team_usable(team_credentials_present, team_access_refused)
}
pub fn caltopo_initial_uses_personal(stored: bool, team_credentials_present: bool) -> bool {
    r2c_core::caltopo::initial_uses_personal(stored, team_credentials_present)
}
pub fn caltopo_resolve_restored_profile_id(
    last_selected: String,
    personal_available: bool,
    default_team: String,
    known_teams: Vec<String>,
) -> String {
    r2c_core::caltopo::resolve_restored_profile_id(&last_selected, personal_available, &default_team, &known_teams)
}
pub fn caltopo_resolve_open_profile_id(
    last_selected: String,
    personal_available: bool,
    default_team: String,
    known_teams: Vec<String>,
    team_usable: bool,
) -> String {
    r2c_core::caltopo::resolve_open_profile_id(
        &last_selected,
        personal_available,
        &default_team,
        &known_teams,
        team_usable,
    )
}

#[derive(Clone, Debug)]
pub struct MarkerAfterDelete {
    pub terminal: bool,
    pub success: bool,
    pub needs_verify: bool,
    pub terminal_auth: bool,
}

pub fn caltopo_is_unavailable(code: i32, timed_out: bool) -> bool {
    r2c_core::caltopo::is_unavailable(code, timed_out)
}
pub fn caltopo_error_message(code: i32, personal: bool, timed_out: bool) -> String {
    r2c_core::caltopo::error_message(code, personal, timed_out)
}
pub fn caltopo_is_google_sign_in(raw: String) -> bool {
    r2c_core::caltopo::is_google_sign_in(&raw)
}
pub fn caltopo_allows_embedded(raw: String) -> bool {
    r2c_core::caltopo::allows_embedded(&raw)
}
pub fn caltopo_is_full_map_read(method: String, path: String) -> bool {
    r2c_core::caltopo::is_full_map_read(&method, &path)
}
pub fn caltopo_map_key(origin: String, path: String) -> Option<String> {
    r2c_core::caltopo::map_key(&origin, &path)
}
pub fn caltopo_marker_after_delete(delete_code: i32, delete_accepted_as_http_success: bool) -> MarkerAfterDelete {
    let (terminal, success, needs_verify, terminal_auth) =
        r2c_core::caltopo::marker_after_delete(delete_code, delete_accepted_as_http_success);
    MarkerAfterDelete { terminal, success, needs_verify, terminal_auth }
}
pub fn caltopo_marker_after_verify(absent: bool) -> bool {
    r2c_core::caltopo::marker_after_verify(absent)
}
pub fn caltopo_cleanup_delay_ms(attempts: i32) -> i64 {
    r2c_core::caltopo::cleanup_delay_ms(attempts)
}
pub fn caltopo_cleanup_clear_journal(http_status: i32, verified_success: bool) -> bool {
    r2c_core::caltopo::cleanup_clear_journal(http_status, verified_success)
}
pub fn caltopo_cleanup_id_prefix(id: String) -> String {
    r2c_core::caltopo::cleanup_id_prefix(&id)
}
pub fn caltopo_photo_media_ready(id_matches: bool, owner_matches: bool, media_is_ready: bool, filesize: i64) -> bool {
    r2c_core::caltopo::photo_media_ready(id_matches, owner_matches, media_is_ready, filesize)
}
pub fn caltopo_full_artifact_refresh_required(last_sync: i64, manual_reload: bool) -> bool {
    r2c_core::caltopo::full_artifact_refresh_required(last_sync, manual_reload)
}
pub fn caltopo_destination_scope(personal_account_id: Option<String>, team_id: String) -> String {
    r2c_core::caltopo::destination_scope(personal_account_id.as_deref(), &team_id)
}
pub fn notam_is_stale(last_successful_at_ms: i64, now_ms: i64, refresh_interval_seconds: i32) -> bool {
    r2c_core::notam::is_stale(last_successful_at_ms, now_ms, refresh_interval_seconds)
}
pub fn notam_severity_rank(severity: String) -> i32 {
    r2c_core::notam::severity_rank(&severity)
}
pub fn notam_keep_in_radius(intersects: bool, distance_nm: Option<f64>, radius_statute_miles: i32) -> bool {
    r2c_core::notam::keep_in_radius(intersects, distance_nm, radius_statute_miles)
}
pub fn notam_chip_severity(
    has_danger: bool,
    has_caution_or_intersect: bool,
    configured: bool,
    has_error: bool,
    empty: bool,
) -> String {
    r2c_core::notam::chip_severity(has_danger, has_caution_or_intersect, configured, has_error, empty).to_string()
}
pub fn notam_chip_label(
    loading: bool,
    configured: bool,
    has_error: bool,
    notice_count: i32,
    restricted_distance: Option<String>,
    notice_distance: Option<String>,
) -> String {
    r2c_core::notam::chip_label(
        loading,
        configured,
        has_error,
        notice_count,
        restricted_distance.as_deref(),
        notice_distance.as_deref(),
    )
}
pub fn notam_infer_severity(
    title: String,
    raw_text: String,
    intersects_pilot_bubble: bool,
    horizontal_intersects: bool,
    vertically_intersects: Option<bool>,
) -> String {
    r2c_core::notam::infer_severity(
        &title,
        &raw_text,
        intersects_pilot_bubble,
        horizontal_intersects,
        vertically_intersects,
    )
    .to_string()
}
pub fn land_severity(waiting_for_location: bool, contains_restricted: bool, intersects: bool, has_error: bool) -> String {
    r2c_core::notam::land_severity(waiting_for_location, contains_restricted, intersects, has_error).to_string()
}
pub fn land_chip_label(
    loading: bool,
    waiting_for_location: bool,
    contains_restricted: bool,
    nearby_count: i32,
    has_error: bool,
) -> String {
    r2c_core::notam::land_chip_label(loading, waiting_for_location, contains_restricted, nearby_count, has_error)
}
pub fn airspace_status_label(loading: bool, has_error: bool, record_count: i32, containing: bool, nearby: bool) -> String {
    r2c_core::notam::airspace_status_label(loading, has_error, record_count, containing, nearby).to_string()
}
pub fn airspace_retry_delay_ms(failures_after: i32) -> i64 {
    r2c_core::notam::airspace_retry_delay_ms(failures_after)
}
pub fn airspace_next_routine_refresh_after(success_at_ms: i64) -> i64 {
    r2c_core::notam::airspace_next_routine_refresh_after(success_at_ms)
}
pub fn config_needs_apply(
    remote_version_ms: i64,
    local_version_ms: i64,
    readiness_schema_version: i32,
    has_team_credentials: bool,
    applied_by_app_version: Option<String>,
    current_app_version: String,
) -> bool {
    r2c_core::config::needs_apply(
        remote_version_ms,
        local_version_ms,
        readiness_schema_version,
        has_team_credentials,
        applied_by_app_version.as_deref(),
        &current_app_version,
    )
}
pub fn config_app_version_label(short_version: String, build: String) -> String {
    r2c_core::config::app_version_label(&short_version, &build)
}
pub fn alerts_altitude_color(agl_ft: Option<f64>, limit_ft: f64) -> String {
    r2c_core::alerts::altitude_color(agl_ft, limit_ft).to_string()
}
pub fn alerts_distance_color(range_ft: Option<f64>, limit_ft: f64) -> String {
    r2c_core::alerts::distance_color(range_ft, limit_ft).to_string()
}
pub fn alerts_proximity_color(separation_ft: Option<f64>, threshold_ft: f64, actively_alerting: bool) -> String {
    r2c_core::alerts::proximity_color(separation_ft, threshold_ft, actively_alerting).to_string()
}
pub fn alerts_proximity_alarm_announced(active_id: Option<i64>, announced_id: Option<i64>, suspended: bool) -> bool {
    r2c_core::alerts::proximity_alarm_announced(active_id, announced_id, suspended)
}
pub fn alerts_wifi_color(signal_percent: Option<i32>, weak_threshold_percent: i32) -> String {
    r2c_core::alerts::wifi_color(signal_percent, weak_threshold_percent).to_string()
}
pub fn alerts_bridge_color(
    seconds_since_last_ping: Option<f64>,
    monitoring_active: bool,
    loss_threshold_seconds: f64,
) -> String {
    r2c_core::alerts::bridge_color(seconds_since_last_ping, monitoring_active, loss_threshold_seconds).to_string()
}
pub fn alerts_drone_signal_loss_color(is_alerting: bool) -> String {
    r2c_core::alerts::drone_signal_loss_color(is_alerting).to_string()
}
pub fn alerts_video_color(pending_request: bool) -> String {
    r2c_core::alerts::video_color(pending_request).to_string()
}
pub fn rid_parse_message(data: Vec<u8>) -> Option<String> {
    r2c_core::rid::parse_message(&data)
}
pub fn mediamtx_desired_record(capture_enabled: bool, storage_blocked: bool, root_present: bool) -> bool {
    r2c_core::mediamtx::desired_record(capture_enabled, storage_blocked, root_present)
}
pub fn mediamtx_recording_matches(current_record: bool, target_record: bool, roots_equal: bool) -> bool {
    r2c_core::mediamtx::recording_matches(current_record, target_record, roots_equal)
}
pub fn mediamtx_retry_delay_ms(index: i32) -> i64 {
    r2c_core::mediamtx::retry_delay_ms(index)
}
pub fn mediamtx_patch_body(record: bool, record_path: Option<String>) -> String {
    r2c_core::mediamtx::patch_body(record, record_path.as_deref())
}
pub fn mediamtx_should_apply_lifecycle(event_type: String, publisher_conn_id: Option<String>) -> bool {
    r2c_core::mediamtx::should_apply_lifecycle(&event_type, publisher_conn_id.as_deref())
}
pub fn mediamtx_should_stop_for_rtmp_diagnostic(phase: String, publisher_conn_id: Option<String>) -> bool {
    r2c_core::mediamtx::should_stop_for_rtmp_diagnostic(&phase, publisher_conn_id.as_deref())
}
pub fn mediamtx_parse_line(state_json: String, line: String) -> String {
    r2c_core::mediamtx::parse_line(&state_json, &line)
}
