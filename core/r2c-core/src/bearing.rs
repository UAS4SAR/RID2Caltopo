//! Safe wrapper around the existing C BTRX bearing engine.
//! The C worker is never started. Callers supply time.

use std::os::raw::c_int;

#[repr(C)]
struct R2cBb {
    _private: [u8; 0],
}

extern "C" {
    fn r2c_bb_create(incident_key: *const u8, fade_total_s: f32, fade_shape_p: f32) -> *mut R2cBb;
    fn r2c_bb_destroy(wrap: *mut R2cBb);
    fn r2c_bb_push_pose(
        wrap: *mut R2cBb,
        t_us: i64,
        mask: u32,
        lat: f64,
        lon: f64,
        agl: f32,
        yaw: f32,
        pitch: f32,
        roll: f32,
    ) -> c_int;
    fn r2c_bb_push_report(
        wrap: *mut R2cBb,
        arrival_us: i64,
        window_end_ms: u32,
        seq: c_int,
        flags: c_int,
        roll_x2: c_int,
        pitch_x2: c_int,
        backlog: c_int,
        ext_format: c_int,
        truncated: c_int,
        source_count: c_int,
        src_id: *const u16,
        addr_key: *const u64,
        rssi_port: *const i8,
        rssi_stbd: *const i8,
        peak_rssi: *const i8,
        hits_port: *const u8,
        hits_stbd: *const u8,
        age_ms: *const u16,
        is_new: *const u8,
        linked: *const u8,
        pod_class: *const u8,
        company_id: *const u16,
    ) -> c_int;
    fn r2c_bb_push_time_sync(wrap: *mut R2cBb, t1: i64, t2: u32, t3: u32, t4: i64) -> c_int;
    fn r2c_bb_push_health(
        wrap: *mut R2cBb,
        host_us: i64,
        role: u8,
        uptime_s: u32,
        lost_known: c_int,
        phone_lost: u32,
    ) -> c_int;
    fn r2c_bb_set_muted(wrap: *mut R2cBb, key: u64, muted: c_int) -> c_int;
    fn r2c_bb_set_fade(wrap: *mut R2cBb, total_s: f32, shape_p: f32) -> c_int;
    fn r2c_bb_tick(wrap: *mut R2cBb, now_us: i64, published: *mut c_int) -> c_int;
    fn r2c_bb_stats(
        wrap: *mut R2cBb,
        reports_in: *mut u32,
        used: *mut u32,
        gated: *mut u32,
        no_heading: *mut u32,
        no_position: *mut u32,
        late_dropped: *mut u32,
        source_count: *mut i32,
        pod_offset_ms: *mut i32,
    ) -> c_int;
    fn r2c_bb_copy_rays(
        wrap: *mut R2cBb,
        cap: c_int,
        keys: *mut u64,
        src_ids: *mut u16,
        ray_valid: *mut c_int,
        apex_lat: *mut f64,
        apex_lon: *mut f64,
        bearing: *mut f32,
        t_us: *mut i64,
        estimate_valid: *mut c_int,
        estimate_major_1s: *mut f32,
    ) -> c_int;
    fn r2c_bb_abi_version() -> u32;
}

#[derive(Clone, Debug)]
pub struct SnapshotRay {
    pub key: u64,
    pub src_id: u16,
    pub ray_valid: bool,
    pub apex_lat: f64,
    pub apex_lon: f64,
    pub bearing_deg: f32,
    pub t_us: i64,
    pub estimate_valid: bool,
    pub estimate_major_1s: f32,
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct BearingStats {
    pub reports_in: u32,
    pub used: u32,
    pub gated: u32,
    pub no_heading: u32,
    pub no_position: u32,
    pub late_dropped: u32,
    pub source_count: i32,
    pub pod_offset_ms: i32,
}

#[derive(Clone, Debug)]
pub struct BearingReportSource {
    pub src_id: u16,
    pub addr_key: u64,
    pub rssi_port: i8,
    pub rssi_stbd: i8,
    pub peak_rssi: i8,
    pub hits_port: u8,
    pub hits_stbd: u8,
    pub age_ms: u16,
    pub is_new: bool,
    pub linked: bool,
    pub pod_class: u8,
    pub company_id: u16,
}

pub struct BearingEngine {
    raw: *mut R2cBb,
}

unsafe impl Send for BearingEngine {}

impl BearingEngine {
    pub fn create(incident_key: [u8; 16], fade_total_s: f32, fade_shape_p: f32) -> Result<Self, String> {
        let raw = unsafe { r2c_bb_create(incident_key.as_ptr(), fade_total_s, fade_shape_p) };
        if raw.is_null() {
            Err("btrx_bearing_create failed".into())
        } else {
            Ok(Self { raw })
        }
    }

    pub fn abi_version() -> u32 {
        unsafe { r2c_bb_abi_version() }
    }

    #[allow(clippy::too_many_arguments)]
    pub fn push_pose(
        &mut self,
        t_us: i64,
        mask: u32,
        lat: f64,
        lon: f64,
        agl: f32,
        yaw: f32,
        pitch: f32,
        roll: f32,
    ) -> i32 {
        unsafe { r2c_bb_push_pose(self.raw, t_us, mask, lat, lon, agl, yaw, pitch, roll) }
    }

    #[allow(clippy::too_many_arguments)]
    pub fn push_report(
        &mut self,
        arrival_us: i64,
        window_end_ms: u32,
        seq: i32,
        flags: i32,
        roll_x2: i32,
        pitch_x2: i32,
        backlog: bool,
        ext_format: i32,
        truncated: bool,
        sources: &[BearingReportSource],
    ) -> i32 {
        let n = sources.len().min(3);
        let mut src_id = [0u16; 3];
        let mut addr_key = [0u64; 3];
        let mut rssi_port = [0i8; 3];
        let mut rssi_stbd = [0i8; 3];
        let mut peak_rssi = [0i8; 3];
        let mut hits_port = [0u8; 3];
        let mut hits_stbd = [0u8; 3];
        let mut age_ms = [0u16; 3];
        let mut is_new = [0u8; 3];
        let mut linked = [0u8; 3];
        let mut pod_class = [0u8; 3];
        let mut company_id = [0u16; 3];
        for (i, s) in sources.iter().take(n).enumerate() {
            src_id[i] = s.src_id;
            addr_key[i] = s.addr_key;
            rssi_port[i] = s.rssi_port;
            rssi_stbd[i] = s.rssi_stbd;
            peak_rssi[i] = s.peak_rssi;
            hits_port[i] = s.hits_port;
            hits_stbd[i] = s.hits_stbd;
            age_ms[i] = s.age_ms;
            is_new[i] = s.is_new as u8;
            linked[i] = s.linked as u8;
            pod_class[i] = s.pod_class;
            company_id[i] = s.company_id;
        }
        unsafe {
            r2c_bb_push_report(
                self.raw,
                arrival_us,
                window_end_ms,
                seq,
                flags,
                roll_x2,
                pitch_x2,
                backlog as i32,
                ext_format,
                truncated as i32,
                n as i32,
                src_id.as_ptr(),
                addr_key.as_ptr(),
                rssi_port.as_ptr(),
                rssi_stbd.as_ptr(),
                peak_rssi.as_ptr(),
                hits_port.as_ptr(),
                hits_stbd.as_ptr(),
                age_ms.as_ptr(),
                is_new.as_ptr(),
                linked.as_ptr(),
                pod_class.as_ptr(),
                company_id.as_ptr(),
            )
        }
    }

    pub fn push_time_sync(&mut self, t1: i64, t2: u32, t3: u32, t4: i64) -> i32 {
        unsafe { r2c_bb_push_time_sync(self.raw, t1, t2, t3, t4) }
    }

    pub fn push_health(
        &mut self,
        host_us: i64,
        role: u8,
        uptime_s: u32,
        lost_known: bool,
        phone_lost: u32,
    ) -> i32 {
        unsafe { r2c_bb_push_health(self.raw, host_us, role, uptime_s, lost_known as i32, phone_lost) }
    }

    pub fn set_muted(&mut self, key: u64, muted: bool) -> i32 {
        unsafe { r2c_bb_set_muted(self.raw, key, muted as i32) }
    }

    pub fn set_fade(&mut self, total_s: f32, shape_p: f32) -> i32 {
        unsafe { r2c_bb_set_fade(self.raw, total_s, shape_p) }
    }

    pub fn tick(&mut self, now_us: i64) -> Result<bool, i32> {
        let mut published = 0;
        let st = unsafe { r2c_bb_tick(self.raw, now_us, &mut published) };
        if st < 0 {
            Err(st)
        } else {
            Ok(published != 0)
        }
    }

    pub fn copy_rays(&mut self) -> Vec<SnapshotRay> {
        const CAP: usize = 32;
        let mut keys = [0u64; CAP];
        let mut src_ids = [0u16; CAP];
        let mut ray_valid = [0i32; CAP];
        let mut apex_lat = [0f64; CAP];
        let mut apex_lon = [0f64; CAP];
        let mut bearing = [0f32; CAP];
        let mut t_us = [0i64; CAP];
        let mut estimate_valid = [0i32; CAP];
        let mut estimate_major = [0f32; CAP];
        let n = unsafe {
            r2c_bb_copy_rays(
                self.raw,
                CAP as i32,
                keys.as_mut_ptr(),
                src_ids.as_mut_ptr(),
                ray_valid.as_mut_ptr(),
                apex_lat.as_mut_ptr(),
                apex_lon.as_mut_ptr(),
                bearing.as_mut_ptr(),
                t_us.as_mut_ptr(),
                estimate_valid.as_mut_ptr(),
                estimate_major.as_mut_ptr(),
            )
        };
        if n <= 0 {
            return Vec::new();
        }
        (0..n as usize)
            .map(|i| SnapshotRay {
                key: keys[i],
                src_id: src_ids[i],
                ray_valid: ray_valid[i] != 0,
                apex_lat: apex_lat[i],
                apex_lon: apex_lon[i],
                bearing_deg: bearing[i],
                t_us: t_us[i],
                estimate_valid: estimate_valid[i] != 0,
                estimate_major_1s: estimate_major[i],
            })
            .collect()
    }

    pub fn stats(&mut self) -> Result<BearingStats, i32> {
        let mut out = BearingStats::default();
        let st = unsafe {
            r2c_bb_stats(
                self.raw,
                &mut out.reports_in,
                &mut out.used,
                &mut out.gated,
                &mut out.no_heading,
                &mut out.no_position,
                &mut out.late_dropped,
                &mut out.source_count,
                &mut out.pod_offset_ms,
            )
        };
        if st < 0 {
            Err(st)
        } else {
            Ok(out)
        }
    }
}

impl Drop for BearingEngine {
    fn drop(&mut self) {
        if !self.raw.is_null() {
            unsafe { r2c_bb_destroy(self.raw) };
            self.raw = std::ptr::null_mut();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn creates_and_ticks_without_worker() {
        assert!(BearingEngine::abi_version() >= 8);
        let mut engine = BearingEngine::create(*b"replay\0\0\0\0\0\0\0\0\0\0", 600.0, 1.0).unwrap();
        engine.push_pose(1_000_000, 0b111, 39.15, -121.13, 10.0, 147.0, 0.0, 0.0);
        let _ = engine.tick(1_000_000);
        let stats = engine.stats().unwrap();
        assert_eq!(stats.reports_in, 0);
    }
}
