/* Pose rings, interpolation, gates (sections 2.8, 3.3). */
#include <math.h>
#include "bb_internal.h"

float bb_wrap180(float d) {
    float r = fmodf(d + 180.0f, 360.0f);
    if (r < 0) r += 360.0f;
    return r - 180.0f;
}

float bb_wrap360(float d) {
    float r = fmodf(d, 360.0f);
    if (r < 0) r += 360.0f;
    if (r >= 360.0f) r -= 360.0f;
    return r;
}

void bb_pose_clear(bb_pose_t *p) {
    p->yaw_head = p->yaw_n = 0;
    p->pos_head = p->pos_n = 0;
    p->last_yaw_push_us = p->last_pos_push_us = INT64_MIN / 2;
}

static const bb_yaw_t *yaw_at(const bb_pose_t *p, int32_t k) {
    return &p->yaw[(p->yaw_head - p->yaw_n + k + 2 * p->yaw_cap) % p->yaw_cap];
}

static const bb_pos_t *pos_at(const bb_pose_t *p, int32_t k) {
    return &p->pos[(p->pos_head - p->pos_n + k + 2 * p->pos_cap) % p->pos_cap];
}

void bb_local(const btrx_bearing_t *h, double lat, double lon, double *e, double *n) {
    *n = (lat - h->lat0) * BB_DEG * BB_EARTH_R;
    *e = (lon - h->lon0) * BB_DEG * BB_EARTH_R * h->coslat0;
}

void bb_latlon(const btrx_bearing_t *h, double e, double n, double *lat, double *lon) {
    *lat = h->lat0 + n / (BB_DEG * BB_EARTH_R);
    *lon = h->lon0 + e / (BB_DEG * BB_EARTH_R * h->coslat0);
}

void bb_pose_push(btrx_bearing_t *h, const btrx_bearing_pose_t *in) {
    bb_pose_t *p = &h->pose;
    if ((in->mask & BTRX_BEARING_POSE_YAW) && isfinite(in->yaw_true_deg)) {
        int64_t t = in->t_us - (int64_t)h->cfg.yaw_latency_ms * 1000;
        if (p->yaw_n > 0 && t <= yaw_at(p, p->yaw_n - 1)->t) {
            p->out_of_order++;
        } else {
            bb_yaw_t *y = &p->yaw[p->yaw_head];
            y->t = t; y->yaw = bb_wrap360(in->yaw_true_deg);
            p->yaw_head = (p->yaw_head + 1) % p->yaw_cap;
            if (p->yaw_n < p->yaw_cap) p->yaw_n++;
        }
        p->last_yaw_push_us = in->push_us ? in->push_us : in->t_us;
        if (in->push_us) bb_lag_input(h, 0, in->push_us - in->t_us);
    }
    if ((in->mask & BTRX_BEARING_POSE_POSITION) && isfinite(in->lat_deg) && isfinite(in->lon_deg)) {
        if (!h->have_anchor) {
            h->have_anchor = true;
            h->lat0 = in->lat_deg; h->lon0 = in->lon_deg;
            h->coslat0 = cos(in->lat_deg * BB_DEG);
            if (h->coslat0 < 0.01) h->coslat0 = 0.01;
        }
        if (p->pos_n > 0 && in->t_us <= pos_at(p, p->pos_n - 1)->t) {
            p->out_of_order++;
        } else {
            bb_pos_t *q = &p->pos[p->pos_head];
            q->t = in->t_us; q->lat = in->lat_deg; q->lon = in->lon_deg;
            q->agl = (in->mask & BTRX_BEARING_POSE_AGL) ? in->agl_m : NAN;
            p->pos_head = (p->pos_head + 1) % p->pos_cap;
            if (p->pos_n < p->pos_cap) p->pos_n++;
        }
        if (!h->is_fine) {
            double le, ln;
            bb_local(h, in->lat_deg, in->lon_deg, &le, &ln);
            bb_cover_add(h, (float)le, (float)ln);
            /* launch point: the first position with a known AGL, if the drone is on the ground */
            if (!h->launch_done && (in->mask & BTRX_BEARING_POSE_AGL) && isfinite(in->agl_m)) {
                h->launch_done = true;
                if (in->agl_m <= h->cfg.launch_max_agl_m) {
                    h->launch_set = true;
                    h->launch_climb = true;
                    h->launch_e = (float)le; h->launch_n = (float)ln;
                    h->launch_t = in->t_us;
                }
            }
            /* Nov 23: the climb ends the first time the drone leaves the launch zone; after that
               only reports on the ground at the takeoff point count (Nov 20: the watch 16 m N of
               takeoff was heard on the way back, at 10 m AGL, and is not a launch-site device). */
            if (h->launch_climb && (in->mask & BTRX_BEARING_POSE_AGL) && isfinite(in->agl_m)
                    && (in->agl_m > h->cfg.launch_zone_max_agl_m
                        || hypot(le - h->launch_e, ln - h->launch_n) > h->cfg.launch_radius_m)) {
                h->launch_climb = false;
                bb_log(h, 1, "BBLAUNCH climb over: %.0f m from the launch point at %.0f m AGL, %.0f s after it",
                    hypot(le - h->launch_e, ln - h->launch_n), (double)in->agl_m, (double)(in->t_us - h->launch_t) / 1e6);
            }
        }
        p->last_pos_push_us = in->push_us ? in->push_us : in->t_us;
        if (in->push_us) bb_lag_input(h, 1, in->push_us - in->t_us);
    }
}

/* 1 = ready to evaluate, 0 = keep waiting (wait says which ring). */
int bb_pose_ready(const btrx_bearing_t *h, int64_t t_end, int64_t now, int32_t *wait) {
    const bb_pose_t *p = &h->pose;
    int64_t yaw_stale = 2000000 + (int64_t)h->cfg.max_yaw_gap_ms * 1000;
    if (p->yaw_n > 0 && now - p->last_yaw_push_us <= yaw_stale) {
        if (yaw_at(p, p->yaw_n - 1)->t < t_end) { *wait = BB_WAIT_YAW; return 0; }
    }
    int64_t t_rep = t_end - 500000;
    if (p->pos_n > 0 && now - p->last_pos_push_us <= (int64_t)h->cfg.max_pos_extrapolate_ms * 1000) {
        if (pos_at(p, p->pos_n - 1)->t < t_rep) { *wait = BB_WAIT_POS; return 0; }
    }
    return 1;
}

static int pose_yaw(const btrx_bearing_t *h, int64_t t_end, bb_pose_at_t *out) {
    const bb_pose_t *p = &h->pose;
    int64_t gap = (int64_t)h->cfg.max_yaw_gap_ms * 1000;
    int64_t t0 = t_end - 1000000, t_rep = t_end - 500000;
    if (p->yaw_n == 0) return BB_FATE_NO_HEADING;
    /* first sample with t >= t0 - gap (binary search) */
    int32_t lo = 0, hi = p->yaw_n;
    while (lo < hi) { int32_t m = (lo + hi) / 2; if (yaw_at(p, m)->t < t0 - gap) lo = m + 1; else hi = m; }
    int32_t first = lo;
    if (first >= p->yaw_n) return BB_FATE_NO_HEADING;
    const bb_yaw_t *f = yaw_at(p, first);
    if (f->t > t0 + gap) return BB_FATE_NO_HEADING;
    double u = f->yaw, umin = u, umax = u;
    double prev_y = f->yaw; int64_t prev_t = f->t;
    double u_start = NAN, u_end = NAN, u_rep = NAN;
    double prev_u = u;
    if (f->t >= t0) u_start = u;
    if (f->t >= t_rep) u_rep = u;
    if (f->t >= t_end) u_end = u;
    int32_t k = first + 1;
    for (; k < p->yaw_n; k++) {
        const bb_yaw_t *s = yaw_at(p, k);
        if (s->t > t_end + gap) break;
        if (s->t - prev_t > gap) return BB_FATE_NO_HEADING;
        double nu = prev_u + bb_wrap180((float)(s->yaw - prev_y));
        double span = (double)(s->t - prev_t);
        if (isnan(u_start) && s->t >= t0) u_start = prev_u + (nu - prev_u) * (double)(t0 - prev_t) / span;
        if (isnan(u_rep) && s->t >= t_rep) u_rep = prev_u + (nu - prev_u) * (double)(t_rep - prev_t) / span;
        if (isnan(u_end) && s->t >= t_end) u_end = prev_u + (nu - prev_u) * (double)(t_end - prev_t) / span;
        if (s->t >= t0 && s->t <= t_end) { if (nu < umin) umin = nu; if (nu > umax) umax = nu; }
        prev_u = nu; prev_y = s->yaw; prev_t = s->t;
    }
    if (prev_t < t_end - gap) return BB_FATE_NO_HEADING;
    if (isnan(u_start)) u_start = prev_u;
    if (isnan(u_rep)) u_rep = prev_u;
    if (isnan(u_end)) u_end = prev_u;
    if (u_start < umin) umin = u_start;
    if (u_start > umax) umax = u_start;
    if (u_end < umin) umin = u_end;
    if (u_end > umax) umax = u_end;
    out->yaw = bb_wrap360((float)u_rep);
    out->yaw_change = (float)(umax - umin);
    out->yaw_rate = (float)fabs(u_end - u_start);
    return 0;
}

int bb_pose_pos(btrx_bearing_t *h, int64_t t_rep, bb_pose_at_t *out) {
    const bb_pose_t *p = &h->pose;
    if (p->pos_n == 0 || !h->have_anchor) return BB_FATE_NO_POSITION;
    int64_t gap = (int64_t)h->cfg.max_pos_gap_ms * 1000;
    int64_t ext = (int64_t)h->cfg.max_pos_extrapolate_ms * 1000;
    int32_t lo = 0, hi = p->pos_n;
    while (lo < hi) { int32_t m = (lo + hi) / 2; if (pos_at(p, m)->t < t_rep) lo = m + 1; else hi = m; }
    const bb_pos_t *a = lo > 0 ? pos_at(p, lo - 1) : NULL;
    const bb_pos_t *b = lo < p->pos_n ? pos_at(p, lo) : NULL;
    double ea, na, eb, nb;
    float agl = NAN;
    if (a && b && b->t - a->t <= gap) {
        bb_local(h, a->lat, a->lon, &ea, &na);
        bb_local(h, b->lat, b->lon, &eb, &nb);
        double f = b->t == a->t ? 0.0 : (double)(t_rep - a->t) / (double)(b->t - a->t);
        out->e = ea + (eb - ea) * f; out->n = na + (nb - na) * f;
        if (isfinite(a->agl) && isfinite(b->agl)) agl = (float)(a->agl + (b->agl - a->agl) * f);
        else agl = isfinite(a->agl) ? a->agl : b->agl;
    } else if (b && b->t == t_rep) {
        bb_local(h, b->lat, b->lon, &out->e, &out->n);
        agl = b->agl;
    } else if (a && t_rep - a->t <= ext) {
        bb_local(h, a->lat, a->lon, &ea, &na);
        out->e = ea; out->n = na;
        if (lo >= 2) {
            const bb_pos_t *z = pos_at(p, lo - 2);
            if (a->t - z->t > 0 && a->t - z->t <= gap) {
                double ez, nz;
                bb_local(h, z->lat, z->lon, &ez, &nz);
                double f = (double)(t_rep - a->t) / (double)(a->t - z->t);
                out->e = ea + (ea - ez) * f; out->n = na + (na - nz) * f;
            }
        }
        agl = a->agl;
    } else if (b && b->t - t_rep <= ext) {
        bb_local(h, b->lat, b->lon, &out->e, &out->n);
        agl = b->agl;
    } else {
        return BB_FATE_NO_POSITION;
    }
    out->agl_default = false;
    if (!isfinite(agl)) {
        if (!isfinite(h->cfg.default_agl_m)) return BB_FATE_NO_POSITION;
        agl = h->cfg.default_agl_m;
        out->agl_default = true;
    }
    if (agl < 1.0f) agl = 1.0f;
    out->agl = agl;
    return 0;
}

/* 0 = ok, else BB_FATE_NO_HEADING / BB_FATE_NO_POSITION. */
int bb_pose_at(btrx_bearing_t *h, int64_t t_end, bb_pose_at_t *out) {
    int f = pose_yaw(h, t_end, out);
    if (f) return f;
    return bb_pose_pos(h, t_end - 500000, out);
}

/* Horizontal speed from the two position fixes around t_rep (false when unknown). */
bool bb_drone_speed(btrx_bearing_t *h, int64_t t_rep, float *mps) {
    const bb_pose_t *p = &h->pose;
    if (p->pos_n < 2 || !h->have_anchor) return false;
    int32_t lo = 0, hi = p->pos_n;
    while (lo < hi) { int32_t m = (lo + hi) / 2; if (pos_at(p, m)->t < t_rep) lo = m + 1; else hi = m; }
    if (lo < 1) lo = 1;
    if (lo >= p->pos_n) lo = p->pos_n - 1;
    const bb_pos_t *a = pos_at(p, lo - 1), *b = pos_at(p, lo);
    if (b->t <= a->t || b->t - a->t > (int64_t)h->cfg.max_pos_gap_ms * 1000) return false;
    double ea, na, eb, nb;
    bb_local(h, a->lat, a->lon, &ea, &na);
    bb_local(h, b->lat, b->lon, &eb, &nb);
    *mps = (float)(hypot(eb - ea, nb - na) / ((double)(b->t - a->t) / 1e6));
    return true;
}

/* ---------- coverage (Nov 20) ---------- */
void bb_cover_add(btrx_bearing_t *h, float e, float n) {
    if (!h->cover_e) return;
    if (h->cover_n_pts > 0) {
        int32_t k = h->cover_n_pts - 1;
        if (hypotf(e - h->cover_e[k], n - h->cover_n[k]) < BB_COVER_STEP_M) return;
    }
    if (h->cover_n_pts == h->cover_cap) {          /* full: keep every other point */
        int32_t j = 0;
        for (int32_t i = 0; i < h->cover_n_pts; i += 2, j++) { h->cover_e[j] = h->cover_e[i]; h->cover_n[j] = h->cover_n[i]; }
        h->cover_n_pts = j;
    }
    h->cover_e[h->cover_n_pts] = e;
    h->cover_n[h->cover_n_pts] = n;
    h->cover_n_pts++;
    h->cover_dist_pts = -1;
}

/* Distance (m) from every coarse view cell to the nearest track point: two-pass chamfer
 * (3-4) over the view, seeded with the track points inside it. False: no point inside. */
static bool cover_build(btrx_bearing_t *h) {
    int32_t W = h->cfg.grid_cells, N = W * W;
    if (h->cover_dist_pts == h->cover_n_pts && h->cover_vtx0 == h->vtx0 && h->cover_vty0 == h->vty0)
        return h->cover_dist_pts > 0;
    const float big = 1e9f, cell = h->cfg.cell_m;
    float *d = h->cover_dist;
    for (int32_t c = 0; c < N; c++) d[c] = big;
    double west = h->vtx0 * BB_TILE * (double)cell, south = h->vty0 * BB_TILE * (double)cell;
    int32_t seeds = 0;
    for (int32_t i = 0; i < h->cover_n_pts; i++) {
        int32_t col = (int32_t)floor((h->cover_e[i] - west) / cell);
        int32_t rowS = (int32_t)floor((h->cover_n[i] - south) / cell);
        if (col < 0 || rowS < 0 || col >= W || rowS >= W) continue;
        d[(size_t)(W - 1 - rowS) * W + col] = 0;   /* row 0 = north */
        seeds++;
    }
    h->cover_dist_pts = seeds > 0 ? h->cover_n_pts : 0;
    h->cover_vtx0 = h->vtx0; h->cover_vty0 = h->vty0;
    if (!seeds) return false;
    const float a = 1.0f, b = 1.41421356f;          /* in cells */
    for (int32_t r = 0; r < W; r++)
        for (int32_t c = 0; c < W; c++) {
            float v = d[r * W + c];
            if (c > 0 && d[r * W + c - 1] + a < v) v = d[r * W + c - 1] + a;
            if (r > 0) {
                if (d[(r - 1) * W + c] + a < v) v = d[(r - 1) * W + c] + a;
                if (c > 0 && d[(r - 1) * W + c - 1] + b < v) v = d[(r - 1) * W + c - 1] + b;
                if (c < W - 1 && d[(r - 1) * W + c + 1] + b < v) v = d[(r - 1) * W + c + 1] + b;
            }
            d[r * W + c] = v;
        }
    for (int32_t r = W - 1; r >= 0; r--)
        for (int32_t c = W - 1; c >= 0; c--) {
            float v = d[r * W + c];
            if (c < W - 1 && d[r * W + c + 1] + a < v) v = d[r * W + c + 1] + a;
            if (r < W - 1) {
                if (d[(r + 1) * W + c] + a < v) v = d[(r + 1) * W + c] + a;
                if (c < W - 1 && d[(r + 1) * W + c + 1] + b < v) v = d[(r + 1) * W + c + 1] + b;
                if (c > 0 && d[(r + 1) * W + c - 1] + b < v) v = d[(r + 1) * W + c - 1] + b;
            }
            d[r * W + c] = v;
        }
    for (int32_t c = 0; c < N; c++) d[c] *= cell;
    return true;
}

/* Lower the evidence in cells far from the track: cover_nats_per_100m per 100 m beyond
 * cover_free_m. Used for the estimate only (the shading and the latest ray are unchanged). */
void bb_cover_penalty(btrx_bearing_t *h, const bb_source_t *s, int64_t now_us, float *e) {
    int32_t W = h->cfg.grid_cells, N = W * W;
    if (h->cfg.cover_nats_per_100m > 0 && h->cover_dist && cover_build(h)) {
        const float k = h->cfg.cover_nats_per_100m / 100.0f, free_m = h->cfg.cover_free_m;
        for (int32_t c = 0; c < N; c++) {
            float over = h->cover_dist[c] - free_m;
            if (over > 0) e[c] -= k * over;
        }
    }
    /* range cap: heard strong while low bounds the range from that point */
    if (s && s->near_valid && h->cfg.range_cap_nats_per_100m > 0
            && now_us - s->near_t <= (int64_t)((double)h->fade_total_s * 1e6)) {
        float r = bb_range_m(h, (float)s->near_rssi) * h->cfg.range_cap_margin;
        if (r < h->cfg.range_cap_min_m) r = h->cfg.range_cap_min_m;
        if (r > h->cfg.footprint_m) r = h->cfg.footprint_m;
        const float k = h->cfg.range_cap_nats_per_100m / 100.0f, cell = h->cfg.cell_m;
        double west = h->vtx0 * BB_TILE * (double)cell, south = h->vty0 * BB_TILE * (double)cell;
        for (int32_t row = 0; row < W; row++) {
            float y = (float)(south + ((double)(W - 1 - row) + 0.5) * cell) - s->near_n;
            for (int32_t col = 0; col < W; col++) {
                float x = (float)(west + ((double)col + 0.5) * cell) - s->near_e;
                float over = sqrtf(x * x + y * y) - r;
                if (over > 0) e[(size_t)row * W + col] -= k * over;
            }
        }
    }
}

/* ---------- relative-RSSI level term (v2) ---------- */
#define BB_LEVEL_BINS 96
#define BB_LEVEL_H_M 10.0f
#define BB_LEVEL_V_M 10.0f
#define BB_LEVEL_SIGMA_DB 5.0f
#define BB_LEVEL_MIN_BASELINE_M 15.0f
#define BB_LEVEL_MIN_SPREAD_DB 3.0f
#define BB_LEVEL_ENV_DB 3.0f          /* envelope: median of readings within 3 dB of the bin max */
#define BB_LEVEL_DIR_REF 2.0f         /* nats of directional contrast per effective report, nominal */
#define BB_LEVEL_GAIN_MAX 3.0f
#define BB_LEVEL_CUE_FULL 0.75f       /* both-side fraction at/below which directional cue is weak */
#define BB_LEVEL_CUE_NONE 0.95f       /* both-side fraction at/above which directional cue is trusted */

typedef struct { int32_t ix, iy, iz; float e, n, agl, w; int16_t r[12]; uint8_t nr; int8_t rmax; } bb_lbin_t;

static float median_small(float *v, int n) {
    for (int i = 1; i < n; i++) { float x = v[i]; int j = i - 1; while (j >= 0 && v[j] > x) { v[j + 1] = v[j]; j--; } v[j + 1] = x; }
    return n & 1 ? v[n / 2] : 0.5f * (v[n / 2 - 1] + v[n / 2]);
}

/* Score each grid cell by how well 3D slant range explains relative RSSI differences
 * across 3D (east, north, AGL) binned trail observations. Each bin keeps the upper
 * envelope of its readings (median of those within BB_LEVEL_ENV_DB of the bin max), so a
 * low, strong pass is not averaged down by high passes over the same spot or by yaw nulls.
 * TX-power invariant: closed-form P0(x,y) cancels any constant dBm offset.
 * The term is scaled with the directional evidence (eff) so long fade windows with
 * hundreds of accumulated reports cannot drown the RSSI gradient. */
float bb_level_term(btrx_bearing_t *h, const bb_source_t *s, int64_t now_us, float *e, float eff) {
    if (!s || !(h->cfg.level_term_weight > 0) || s->trail_n < 2) return 0.0f;
    bb_lbin_t bins[BB_LEVEL_BINS];
    int32_t nb = 0;
    int32_t n_heard = 0, n_both = 0;
    const double fade_s = (double)h->fade_total_s;
    const double fade_p = (double)h->fade_shape_p;
    for (int32_t i = 0; i < s->trail_n; i++) {
        int32_t k = (s->trail_head + i) % BTRX_BEARING_TRAIL_MAX;
        int8_t rssi = s->trail[k].rssi;
        if (rssi <= BTRX_BEARING_RSSI_NOT_HEARD) continue;
        double age = (double)(now_us - s->trail[k].t) / 1e6;
        if (age >= fade_s) continue;
        float wf = age <= 0.0 ? 1.0f : (float)(1.0 - pow(age / fade_s, fade_p));
        if (!(wf > 0.0f)) continue;
        float pe = s->trail[k].e, pn = s->trail[k].n;
        float pagl = s->trail[k].agl > 1.0f ? s->trail[k].agl : 1.0f;
        n_heard++;
        if (s->trail[k].rp > BTRX_BEARING_RSSI_NOT_HEARD && s->trail[k].rs > BTRX_BEARING_RSSI_NOT_HEARD) n_both++;
        int32_t ix = (int32_t)floorf(pe / BB_LEVEL_H_M), iy = (int32_t)floorf(pn / BB_LEVEL_H_M);
        int32_t iz = (int32_t)floorf(pagl / BB_LEVEL_V_M);
        int32_t hit = -1;
        for (int32_t b = 0; b < nb; b++)
            if (bins[b].ix == ix && bins[b].iy == iy && bins[b].iz == iz) { hit = b; break; }
        if (hit < 0) {
            if (nb >= BB_LEVEL_BINS) continue;
            hit = nb++;
            bins[hit].ix = ix; bins[hit].iy = iy; bins[hit].iz = iz;
            bins[hit].e = bins[hit].n = bins[hit].agl = bins[hit].w = 0;
            bins[hit].nr = 0; bins[hit].rmax = -128;
        }
        bb_lbin_t *b = &bins[hit];
        b->e += wf * pe; b->n += wf * pn; b->agl += wf * pagl; b->w += wf;
        if (rssi > b->rmax) b->rmax = rssi;
        if (b->nr < 12) b->r[b->nr++] = rssi;
        else {  /* replace the weakest stored reading if this one is stronger */
            int m = 0;
            for (int q = 1; q < 12; q++) if (b->r[q] < b->r[m]) m = q;
            if (rssi > b->r[m]) b->r[m] = rssi;
        }
    }
    if (nb < 2) return 0.0f;
    float mine = INFINITY, maxe = -INFINITY, minn = INFINITY, maxn = -INFINITY;
    float rmin = 1e9f, rmax = -1e9f, sum_w = 0.0f;
    float agl2[BB_LEVEL_BINS], env[BB_LEVEL_BINS];
    int32_t keep = 0;
    for (int32_t b = 0; b < nb; b++) {
        bb_lbin_t *q = &bins[b];
        float inv = 1.0f / q->w;
        float ce = q->e * inv, cn = q->n * inv, ca = q->agl * inv;
        float top[12]; int nt = 0;
        for (int j = 0; j < q->nr; j++) if ((float)q->r[j] >= (float)q->rmax - BB_LEVEL_ENV_DB) top[nt++] = (float)q->r[j];
        float rv = nt ? median_small(top, nt) : (float)q->rmax;
        float w = q->w > 1.0f ? 1.0f : q->w;
        bins[keep].e = ce; bins[keep].n = cn; bins[keep].agl = ca; bins[keep].w = w;
        env[keep] = rv;
        sum_w += w;
        agl2[keep] = ca * ca;
        if (ce < mine) mine = ce;
        if (ce > maxe) maxe = ce;
        if (cn < minn) minn = cn;
        if (cn > maxn) maxn = cn;
        if (rv < rmin) rmin = rv;
        if (rv > rmax) rmax = rv;
        keep++;
    }
    nb = keep;
    if (!(sum_w > 0.0f) || hypotf(maxe - mine, maxn - minn) < BB_LEVEL_MIN_BASELINE_M
            || rmax - rmin < BB_LEVEL_MIN_SPREAD_DB) return 0.0f;

    const int32_t W = h->cfg.grid_cells;
    const float cell = h->cfg.cell_m, fp = h->cfg.footprint_m;
    const double west = h->vtx0 * BB_TILE * (double)cell;
    const double south = h->vty0 * BB_TILE * (double)cell;
    int32_t c0 = (int32_t)floor((mine - fp - west) / cell);
    int32_t c1 = (int32_t)ceil((maxe + fp - west) / cell);
    int32_t rS0 = (int32_t)floor((minn - fp - south) / cell);
    int32_t rS1 = (int32_t)ceil((maxn + fp - south) / cell);
    if (c0 < 0) c0 = 0;
    if (c1 >= W) c1 = W - 1;
    int32_t r0 = W - 1 - rS1, r1 = W - 1 - rS0;
    if (r0 < 0) r0 = 0;
    if (r1 >= W) r1 = W - 1;
    if (c0 > c1 || r0 > r1) return 0.0f;

    const float k_pl = 5.0f * h->cfg.range_exponent / logf(10.0f);
    const float nu = h->cfg.student_nu;
    const float half_nu1 = 0.5f * (nu + 1.0f);
    const float inv_ns2 = 1.0f / (nu * BB_LEVEL_SIGMA_DB * BB_LEVEL_SIGMA_DB);
    const float lnpf = logf(h->cfg.p_far);
    float gain = eff > 1.0f ? eff * BB_LEVEL_DIR_REF / (-lnpf) : 1.0f;
    if (gain < 1.0f) gain = 1.0f;
    if (gain > BB_LEVEL_GAIN_MAX) gain = BB_LEVEL_GAIN_MAX;
    /* Directional-cue trust: when both antennas report on nearly every reading the
     * L/R difference is a real bearing cue, so the level term stays at its base weight.
     * When one side is often missing (weak, noisy or degraded antenna) the cue is poor
     * and the relative-RSSI term is allowed to grow with the accumulated evidence. */
    float both_frac = n_heard > 0 ? (float)n_both / (float)n_heard : 1.0f;
    float weak = (BB_LEVEL_CUE_NONE - both_frac) / (BB_LEVEL_CUE_NONE - BB_LEVEL_CUE_FULL);
    if (weak < 0.0f) weak = 0.0f;
    if (weak > 1.0f) weak = 1.0f;
    gain = 1.0f + (gain - 1.0f) * weak;
    const float scale = h->cfg.level_term_weight * gain;
    const float inv_w = 1.0f / sum_w;
    float p_arr[BB_LEVEL_BINS];

    for (int32_t row = r0; row <= r1; row++) {
        float y = (float)(south + ((double)(W - 1 - row) + 0.5) * cell);
        float *er = e + (size_t)row * W;
        for (int32_t col = c0; col <= c1; col++) {
            float x = (float)(west + ((double)col + 0.5) * cell);
            float p0 = 0.0f;
            for (int32_t b = 0; b < nb; b++) {
                float dx = x - bins[b].e, dy = y - bins[b].n;
                float d2 = dx * dx + dy * dy + agl2[b];
                float pi = env[b] + k_pl * logf(d2);
                p_arr[b] = pi;
                p0 += bins[b].w * pi;
            }
            p0 *= inv_w;
            float acc = 0.0f;
            for (int32_t b = 0; b < nb; b++) {
                float res = p_arr[b] - p0;
                float l = -half_nu1 * log1pf(res * res * inv_ns2);
                if (l > lnpf) acc += bins[b].w * (l - lnpf);
            }
            er[col] += scale * acc;
        }
    }
    return weak;
}
