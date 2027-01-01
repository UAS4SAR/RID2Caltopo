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
