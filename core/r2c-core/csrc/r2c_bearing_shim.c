/* Thin C ABI so Rust can drive CBtrxBearing without duplicating the large config struct. */
#include "btrx_bearing.h"

#include <stdlib.h>
#include <string.h>

typedef struct {
    btrx_bearing_t *handle;
} r2c_bb_t;

r2c_bb_t *r2c_bb_create(const uint8_t incident_key[16], float fade_total_s, float fade_shape_p) {
    btrx_bearing_config_t cfg;
    btrx_bearing_config_default(&cfg);
    if (fade_total_s > 0) cfg.fade_total_s = fade_total_s;
    if (fade_shape_p > 0) cfg.fade_shape_p = fade_shape_p;
    /* Event-driven host: never start the C worker. The caller supplies time. */
    cfg.now_us = NULL;
    cfg.log = NULL;
    btrx_bearing_t *handle = NULL;
    uint8_t key[16];
    if (incident_key) memcpy(key, incident_key, 16);
    else memset(key, 0, 16);
    if (btrx_bearing_create(&cfg, key, &handle) != BTRX_BEARING_OK) return NULL;
    r2c_bb_t *wrap = (r2c_bb_t *)calloc(1, sizeof(*wrap));
    if (!wrap) {
        btrx_bearing_destroy(handle);
        return NULL;
    }
    wrap->handle = handle;
    return wrap;
}

void r2c_bb_destroy(r2c_bb_t *wrap) {
    if (!wrap) return;
    if (wrap->handle) btrx_bearing_destroy(wrap->handle);
    free(wrap);
}

int r2c_bb_push_pose(r2c_bb_t *wrap, int64_t t_us, uint32_t mask, double lat, double lon,
                     float agl, float yaw, float pitch, float roll) {
    if (!wrap || !wrap->handle) return BTRX_BEARING_E_INVALID;
    btrx_bearing_pose_t p;
    memset(&p, 0, sizeof p);
    p.t_us = t_us;
    p.push_us = t_us;
    p.mask = mask;
    p.lat_deg = lat;
    p.lon_deg = lon;
    p.agl_m = agl;
    p.yaw_true_deg = yaw;
    p.pitch_deg = pitch;
    p.roll_deg = roll;
    return btrx_bearing_push_pose(wrap->handle, &p);
}

int r2c_bb_push_report(r2c_bb_t *wrap, int64_t arrival_us, uint32_t window_end_ms, int seq, int flags,
                       int roll_x2, int pitch_x2, int backlog, int ext_format, int truncated,
                       int source_count, const uint16_t *src_id, const uint64_t *addr_key,
                       const int8_t *rssi_port, const int8_t *rssi_stbd, const int8_t *peak_rssi,
                       const uint8_t *hits_port, const uint8_t *hits_stbd, const uint16_t *age_ms,
                       const uint8_t *is_new, const uint8_t *linked, const uint8_t *pod_class,
                       const uint16_t *company_id) {
    if (!wrap || !wrap->handle) return BTRX_BEARING_E_INVALID;
    if (source_count < 0 || source_count > BTRX_BEARING_MAX_REPORT_SOURCES) return BTRX_BEARING_E_INVALID;
    btrx_bearing_report_t r;
    memset(&r, 0, sizeof r);
    r.arrival_us = arrival_us;
    r.push_us = arrival_us;
    r.window_end_ms = window_end_ms;
    r.steer_seq = (uint8_t)seq;
    r.flags = (uint8_t)flags;
    r.roll_x2 = (int8_t)roll_x2;
    r.pitch_x2 = (int8_t)pitch_x2;
    r.backlog = backlog ? true : false;
    r.ext_format = (uint8_t)ext_format;
    r.truncated = truncated ? true : false;
    r.source_count = (uint8_t)source_count;
    for (int k = 0; k < source_count; k++) {
        r.src[k].src_id = src_id[k];
        r.src[k].addr_key = addr_key[k];
        r.src[k].rssi_port = rssi_port[k];
        r.src[k].rssi_stbd = rssi_stbd[k];
        r.src[k].peak_rssi = peak_rssi[k];
        r.src[k].hits_port = hits_port[k];
        r.src[k].hits_stbd = hits_stbd[k];
        r.src[k].age_ms = age_ms[k];
        r.src[k].is_new = is_new[k] ? true : false;
        r.src[k].linked = linked[k] ? true : false;
        r.src[k].pod_dev_class = pod_class[k];
        r.src[k].company_id = company_id[k];
        r.src[k].rank = (uint8_t)k;
    }
    return btrx_bearing_push_report(wrap->handle, &r);
}

int r2c_bb_push_time_sync(r2c_bb_t *wrap, int64_t t1, uint32_t t2, uint32_t t3, int64_t t4) {
    if (!wrap || !wrap->handle) return BTRX_BEARING_E_INVALID;
    return btrx_bearing_push_time_sync(wrap->handle, t1, t2, t3, t4);
}

int r2c_bb_push_health(r2c_bb_t *wrap, int64_t host_us, uint8_t role, uint32_t uptime_s,
                       int lost_known, uint32_t phone_lost) {
    if (!wrap || !wrap->handle) return BTRX_BEARING_E_INVALID;
    return btrx_bearing_push_health(wrap->handle, host_us, role, uptime_s, lost_known ? true : false, phone_lost);
}

int r2c_bb_set_muted(r2c_bb_t *wrap, uint64_t key, int muted) {
    if (!wrap || !wrap->handle) return BTRX_BEARING_E_INVALID;
    return btrx_bearing_set_source_flags(wrap->handle, &key, 1, BTRX_BEARING_SRC_MUTED,
                                         muted ? BTRX_BEARING_SRC_MUTED : 0);
}

int r2c_bb_set_fade(r2c_bb_t *wrap, float total_s, float shape_p) {
    if (!wrap || !wrap->handle) return BTRX_BEARING_E_INVALID;
    return btrx_bearing_set_fade(wrap->handle, total_s, shape_p);
}

int r2c_bb_tick(r2c_bb_t *wrap, int64_t now_us, int *published) {
    if (!wrap || !wrap->handle) return BTRX_BEARING_E_INVALID;
    bool pub = false;
    int st = btrx_bearing_tick(wrap->handle, now_us, &pub);
    if (published) *published = pub ? 1 : 0;
    return st;
}

int r2c_bb_stats(r2c_bb_t *wrap, uint32_t *reports_in, uint32_t *used, uint32_t *gated,
                 uint32_t *no_heading, uint32_t *no_position, uint32_t *late_dropped,
                 int32_t *source_count, int32_t *pod_offset_ms) {
    if (!wrap || !wrap->handle) return BTRX_BEARING_E_INVALID;
    const btrx_bearing_snapshot_t *s = btrx_bearing_snapshot_acquire(wrap->handle);
    if (!s) {
        btrx_bearing_stats_t st;
        memset(&st, 0, sizeof st);
        int rc = btrx_bearing_stats_copy(wrap->handle, &st);
        if (rc != BTRX_BEARING_OK) return rc;
        if (reports_in) *reports_in = st.reports_in;
        if (used) *used = st.used;
        if (gated) *gated = st.gated;
        if (no_heading) *no_heading = st.no_heading;
        if (no_position) *no_position = st.no_position;
        if (late_dropped) *late_dropped = st.late_dropped;
        if (source_count) *source_count = 0;
        if (pod_offset_ms) *pod_offset_ms = st.pod_offset_ms;
        return BTRX_BEARING_OK;
    }
    if (reports_in) *reports_in = s->stats.reports_in;
    if (used) *used = s->stats.used;
    if (gated) *gated = s->stats.gated;
    if (no_heading) *no_heading = s->stats.no_heading;
    if (no_position) *no_position = s->stats.no_position;
    if (late_dropped) *late_dropped = s->stats.late_dropped;
    if (source_count) *source_count = s->source_count;
    if (pod_offset_ms) *pod_offset_ms = s->stats.pod_offset_ms;
    btrx_bearing_snapshot_release(wrap->handle, s);
    return BTRX_BEARING_OK;
}

int r2c_bb_copy_rays(r2c_bb_t *wrap, int cap, uint64_t *keys, uint16_t *src_ids, int *ray_valid,
                     double *apex_lat, double *apex_lon, float *bearing, int64_t *t_us,
                     int *estimate_valid, float *estimate_major_1s) {
    if (!wrap || !wrap->handle || cap < 0) return BTRX_BEARING_E_INVALID;
    const btrx_bearing_snapshot_t *s = btrx_bearing_snapshot_acquire(wrap->handle);
    if (!s) return 0;
    int n = s->source_count;
    if (n > cap) n = cap;
    for (int i = 0; i < n; i++) {
        const btrx_bearing_source_t *src = &s->sources[i];
        if (keys) keys[i] = src->key;
        if (src_ids) src_ids[i] = src->src_id;
        if (ray_valid) ray_valid[i] = src->latest_ray.valid ? 1 : 0;
        if (apex_lat) apex_lat[i] = src->latest_ray.apex_lat_deg;
        if (apex_lon) apex_lon[i] = src->latest_ray.apex_lon_deg;
        if (bearing) bearing[i] = src->latest_ray.centre_true_deg;
        if (t_us) t_us[i] = src->latest_ray.t_us;
        if (estimate_valid) estimate_valid[i] = src->estimate.valid ? 1 : 0;
        if (estimate_major_1s) estimate_major_1s[i] = src->estimate.axis_major_1s_m;
    }
    btrx_bearing_snapshot_release(wrap->handle, s);
    return n;
}

uint32_t r2c_bb_abi_version(void) { return btrx_bearing_abi_version(); }
