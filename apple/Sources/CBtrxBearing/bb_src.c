/* SRC_REPORT (0x7D) and the src_id -> address map. ABI 8. Apps no longer push STEER live;
 * btrx_bearing_parse_steer stays for offline replay. */
#include "bb_internal.h"
#include <string.h>

static uint32_t u32le(const uint8_t *p) {
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}
static uint16_t u16le(const uint8_t *p) {
    return (uint16_t)(p[0] | (p[1] << 8));
}
int64_t btrx_bearing_src_time_ms(uint32_t t_ms, uint8_t age_units) {
    int64_t v = (int64_t)t_ms - (int64_t)age_units * 20;
    return v < 0 ? 0 : v;
}

static uint32_t window_end_ms(int64_t reading_ms) {
    int64_t w = reading_ms + 500;
    if (w < 0) return 0;
    if (w > 0xffffffffLL) return 0xffffffffu;
    return (uint32_t)w;
}

static int16_t clamp_i16(int64_t v) {
    if (v > 32767) return 32767;
    if (v < -32768) return (int16_t)-32768;
    return (int16_t)v;
}

/* Count 0 with a real RSSI is not a reading. The once-per-id log stays in the app parser. */
static void take_side(int8_t *rssi, uint8_t *count, unsigned nibble) {
    if (nibble == 0 && *rssi != (int8_t)BTRX_BEARING_RSSI_NOT_HEARD) {
        *rssi = (int8_t)BTRX_BEARING_RSSI_NOT_HEARD;
        *count = 0;
        return;
    }
    *count = (uint8_t)nibble;
}

btrx_bearing_status_t btrx_bearing_parse_src_report(const uint8_t *p, size_t len,
        btrx_bearing_src_report_t *out) {
    if (!p || !out || len < 14 || ((len - 14) % 6) != 0) return BTRX_BEARING_E_INVALID;
    int n = (int)(len - 14) / 6;
    if (n > BTRX_BEARING_SRC_MAX) return BTRX_BEARING_E_INVALID;
    memset(out, 0, sizeof *out);
    out->rseq = p[0];
    out->t_ms = u32le(p + 1);
    out->flags = p[5];
    out->roll_x2 = (int8_t)p[6];
    out->pitch_x2 = (int8_t)p[7];
    out->yaw_x10 = u16le(p + 8);
    out->att_age = p[10];
    out->mute_count = p[11];
    out->unsent = p[12];
    out->lost = p[13];
    out->n = (uint8_t)n;
    for (int i = 0; i < n; i++) {
        const uint8_t *r = p + 14 + (size_t)i * 6;
        out->rec[i].src_id = u16le(r);
        out->rec[i].rssi_port = (int8_t)r[2];
        out->rec[i].rssi_stbd = (int8_t)r[3];
        out->rec[i].age = r[4];
        take_side(&out->rec[i].rssi_port, &out->rec[i].n_port, r[5] & 0x0Fu);
        take_side(&out->rec[i].rssi_stbd, &out->rec[i].n_stbd, r[5] >> 4);
    }
    return BTRX_BEARING_OK;
}

static int sig_find(btrx_bearing_t *h, uint16_t src_id) {
    for (int i = 0; i < BB_SIGMAP; i++)
        if (h->sigmap[i].used && h->sigmap[i].src_id == src_id) return i;
    return -1;
}

static int sig_free(btrx_bearing_t *h) {
    int oldest = -1;
    for (int i = 0; i < BB_SIGMAP; i++) {
        if (!h->sigmap[i].used) return i;
        if (oldest < 0 || h->sigmap[i].touched_us < h->sigmap[oldest].touched_us) oldest = i;
    }
    return oldest;
}

static void sig_expire(btrx_bearing_t *h, int64_t now, const uint16_t *keep, int nkeep) {
    if (now <= 0) return;
    for (int i = 0; i < BB_SIGMAP; i++) {
        bb_sigmap_t *m = &h->sigmap[i];
        if (!m->used || m->touched_us <= 0) continue;
        if (now - m->touched_us < BB_SIGMAP_STALE_US) continue;
        bool used = false;
        for (int k = 0; k < nkeep; k++) if (keep[k] == m->src_id) { used = true; break; }
        if (!used) m->used = false;
    }
}

btrx_bearing_status_t btrx_bearing_signal_map(btrx_bearing_t *h, uint16_t src_id,
        const uint8_t mac_lsb_first[6], uint8_t addr_type) {
    if (!h || !mac_lsb_first || src_id == 0) return BTRX_BEARING_E_INVALID;
    uint8_t msb[6];
    for (int i = 0; i < 6; i++) msb[i] = mac_lsb_first[5 - i];
    uint64_t key = 0;
    if (btrx_bearing_source_key(h, msb, addr_type, &key) != BTRX_BEARING_OK) return BTRX_BEARING_E_INVALID;
    pthread_mutex_lock(&h->in_mu);
    int slot = sig_find(h, src_id);
    if (slot < 0) slot = sig_free(h);
    bb_sigmap_t *m = &h->sigmap[slot];
    m->used = true;
    m->src_id = src_id;
    memcpy(m->mac, mac_lsb_first, 6);
    m->addr_type = addr_type;
    m->addr_key = key;
    m->touched_us = h->sigmap_clock_us;
    pthread_mutex_unlock(&h->in_mu);
    return BTRX_BEARING_OK;
}

btrx_bearing_status_t btrx_bearing_signal_unmap_all(btrx_bearing_t *h) {
    if (!h) return BTRX_BEARING_E_INVALID;
    pthread_mutex_lock(&h->in_mu);
    memset(h->sigmap, 0, sizeof h->sigmap);
    pthread_mutex_unlock(&h->in_mu);
    return BTRX_BEARING_OK;
}

static void fill_report(btrx_bearing_report_t *r, const btrx_bearing_src_report_t *s,
        int64_t arrival_us, int64_t push_us, bool backlog, uint32_t window_end,
        int64_t t_off, bool imu_ok, bool no_bearing, uint16_t target,
        const bb_sigmap_t *map, const btrx_bearing_src_record_t *rec) {
    memset(r, 0, sizeof *r);
    r->arrival_us = arrival_us;
    r->push_us = push_us;
    r->backlog = backlog;
    r->window_end_ms = window_end;
    r->steer_seq = s->rseq;
    if (imu_ok) r->flags |= 0x10;
    if (s->flags & 0x02) r->flags |= 0x40;          /* engine imu-cal bit */
    r->roll_x2 = (s->flags & 0x01) ? s->roll_x2 : 0;
    r->pitch_x2 = (s->flags & 0x01) ? s->pitch_x2 : 0;
    r->no_bearing = no_bearing;
    bool yaw_ok = (s->flags & 0x04) != 0 && s->yaw_x10 != 0xFFFF;
    r->has_yaw = yaw_ok;
    if (yaw_ok) {
        r->yaw_x10 = s->yaw_x10;
        r->t_off_ms = clamp_i16(t_off);
        r->yflags = (uint8_t)((s->flags >> 6) << BTRX_BEARING_YAW_EPOCH_SHIFT);
        if (s->flags & 0x04) r->yflags |= BTRX_BEARING_YAW_F_RUNNING;
        if (s->flags & 0x08) r->yflags |= BTRX_BEARING_YAW_F_BIAS;
    }
    if (!rec) return;
    r->source_count = 1;
    btrx_bearing_report_source_t *e = &r->src[0];
    e->src_id = rec->src_id;
    e->addr_key = map->addr_key;
    e->addr_type = map->addr_type;
    e->rssi_port = rec->rssi_port;
    e->rssi_stbd = rec->rssi_stbd;
    e->peak_rssi = (int8_t)-128;
    e->hits_port = rec->n_port;
    e->hits_stbd = rec->n_stbd;
    e->age_ms = 0xFFFF;
    e->rank = rec->src_id == target ? 0 : 1;
    e->company_id = 0;
}

btrx_bearing_status_t btrx_bearing_push_src_report(btrx_bearing_t *h,
        const uint8_t *payload, size_t len, int64_t arrival_us, int64_t push_us, bool backlog,
        uint16_t target_src_id, uint16_t *unmapped, int unmapped_cap, int *n_unmapped) {
    if (n_unmapped) *n_unmapped = 0;
    if (!h) return BTRX_BEARING_E_INVALID;
    btrx_bearing_src_report_t parsed;
    if (btrx_bearing_parse_src_report(payload, len, &parsed) != BTRX_BEARING_OK)
        return BTRX_BEARING_E_INVALID;
    btrx_bearing_report_t built[BTRX_BEARING_SRC_MAX + 1];
    int nbuilt = 0;
    int nun = 0;
    uint16_t keep[BTRX_BEARING_SRC_MAX];
    int nkeep = 0;
    for (int i = 0; i < parsed.n; i++) {
        uint16_t id = parsed.rec[i].src_id;
        bool seen = false;
        for (int k = 0; k < nkeep; k++) if (keep[k] == id) { seen = true; break; }
        if (!seen && nkeep < BTRX_BEARING_SRC_MAX) keep[nkeep++] = id;
    }
    pthread_mutex_lock(&h->in_mu);
    h->sigmap_clock_us = arrival_us;
    sig_expire(h, arrival_us, keep, nkeep);
    uint32_t t_ms = parsed.t_ms;
    int64_t attitude = btrx_bearing_src_time_ms(t_ms, parsed.att_age);
    if (parsed.n == 0) {
        uint32_t window_end = window_end_ms((int64_t)t_ms);
        int64_t reading = (int64_t)t_ms;
        int64_t ad = attitude - reading;
        if (ad < 0) ad = -ad;
        bool imu_ok = (parsed.flags & 0x01) && parsed.att_age != 255 && ad <= 1000;
        fill_report(&built[nbuilt++], &parsed, arrival_us, push_us, backlog, window_end,
                (int64_t)attitude - (int64_t)window_end, imu_ok, false, target_src_id, NULL, NULL);
    }
    uint16_t seen_un[BTRX_BEARING_SRC_MAX];
    int nseen = 0;
    for (int i = 0; i < parsed.n; i++) {
        const btrx_bearing_src_record_t *rec = &parsed.rec[i];
        int slot = sig_find(h, rec->src_id);
        if (slot < 0) {
            bool already = false;
            for (int k = 0; k < nseen; k++) if (seen_un[k] == rec->src_id) already = true;
            if (!already) {
                if (nseen < BTRX_BEARING_SRC_MAX) seen_un[nseen] = rec->src_id;
                if (unmapped && nun < unmapped_cap) unmapped[nun] = rec->src_id;
                nseen++;
                nun++;
            }
            continue;
        }
        bb_sigmap_t *m = &h->sigmap[slot];
        m->touched_us = arrival_us;
        int64_t reading = btrx_bearing_src_time_ms(t_ms, rec->age);
        uint32_t window_end = window_end_ms(reading);
        int64_t ad = attitude - reading;
        if (ad < 0) ad = -ad;
        bool imu_ok = (parsed.flags & 0x01) && parsed.att_age != 255 && ad <= 1000;
        bool no_bearing = rec->age == 255;
        fill_report(&built[nbuilt++], &parsed, arrival_us, push_us, backlog, window_end,
                (int64_t)attitude - (int64_t)window_end, imu_ok, no_bearing, target_src_id, m, rec);
    }
    pthread_mutex_unlock(&h->in_mu);
    if (n_unmapped) *n_unmapped = nun;
    btrx_bearing_status_t st = BTRX_BEARING_OK;
    for (int i = 0; i < nbuilt; i++) {
        btrx_bearing_status_t one = btrx_bearing_push_report(h, &built[i]);
        if (one == BTRX_BEARING_W_DROPPED) st = BTRX_BEARING_W_DROPPED;
        else if (one < 0) return one;
    }
    return st;
}
