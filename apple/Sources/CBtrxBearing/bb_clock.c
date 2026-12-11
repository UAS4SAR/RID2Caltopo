/* Pod clock offset (section 3.2): min-RTT TIME_PONG, arrival-minimum fallback,
 * aircraft SYNC_PPS when a pong carries a usable phase, sessions. */
#include <stdio.h>
#include <string.h>
#include "bb_internal.h"

/* Phase is good to about ±1 ms (protocol): the uncertainty reported with a PPS offset. */
enum { PPS_ERR_MS = 3, PPS_MAX_UNCERT_MS = 450, PPS_X10_MAX = 9999 };

void bb_clock_reset(bb_clock_t *c) {
    uint32_t session = c->session;
    memset(c, 0, sizeof *c);
    c->session = session;
}

void bb_clock_add_pong(bb_clock_t *c, const bb_sync_in_t *s, int32_t window_ms) {
    (void)window_ms;
    /* times: t1/t4 host us, t2/t3 pod ms. off = host - pod. */
    int64_t t2 = (int64_t)s->t2 * 1000, t3 = (int64_t)s->t3 * 1000;
    int64_t rtt = (s->t4 - s->t1) - (t3 - t2);
    if (rtt < 0) rtt = 0;
    int64_t off = ((s->t1 - t2) + (s->t4 - t3)) / 2;
    int32_t i = c->pong_head;
    c->pong[i].t1 = s->t1;
    c->pong[i].t4 = s->t4;
    c->pong[i].t3_us = t3;
    c->pong[i].off = off;
    c->pong[i].rtt = rtt;
    c->pong[i].pps_x10 = s->pps_x10;
    c->pong[i].pps_ok = s->pps_ok;
    c->pong_head = (i + 1) % BB_PONG_SAMPLES;
    if (c->pong_n < BB_PONG_SAMPLES) c->pong_n++;
}

static int64_t arrival_min(const bb_clock_t *c, bool *have) {
    int64_t m = 0;
    *have = false;
    for (int32_t k = 0; k < c->arr_n; k++) {
        int64_t d = c->arr[k].delta;
        if (!*have || d < m) { m = d; *have = true; }
    }
    return m;
}

bool bb_clock_observe_frame(bb_clock_t *c, uint32_t we, int64_t arrival_us, bool flagged, bool *backlog_out) {
    bool restart = false;
    int64_t delta = arrival_us - (int64_t)we * 1000;
    if (!flagged && c->have_last_we && (int64_t)we + 2000 < (int64_t)c->last_we) restart = true;
    if (!restart && !flagged) {
        bool have;
        int64_t m = arrival_min(c, &have);
        /* A delay only raises delta; a drop of more than 2 s means a different pod clock. */
        if (have && delta < m - 2000000) restart = true;
    }
    if (restart) {
        uint32_t s = c->session + 1;
        bool hu = c->have_uptime_a; uint32_t lu = c->last_uptime_a;
        memset(c, 0, sizeof *c);
        c->session = s; c->have_uptime_a = hu; c->last_uptime_a = lu;
    }
    /* Backlog (section 3.4): marked by BtrxClient, or > 5 s older than the newest window. */
    bool backlog = flagged || (c->have_newest && (int64_t)we + 5000 < (int64_t)c->newest_we);
    if (!backlog || !c->have_last_we || we > c->last_we) { c->have_last_we = true; c->last_we = we; }
    if (!c->have_newest || we > c->newest_we) { c->newest_we = we; c->have_newest = true; }
    if (!backlog) {
        int32_t i = c->arr_head;
        c->arr[i].arr = arrival_us; c->arr[i].delta = delta;
        c->arr_head = (i + 1) % BB_ARRIVAL_SAMPLES;
        if (c->arr_n < BB_ARRIVAL_SAMPLES) c->arr_n++;
    }
    if (backlog_out) *backlog_out = backlog;
    return restart;
}

bool bb_clock_uptime(bb_clock_t *c, uint32_t uptime_s) {
    bool restart = c->have_uptime_a && uptime_s < c->last_uptime_a;
    if (restart) {
        uint32_t s = c->session + 1;
        memset(c, 0, sizeof *c);
        c->session = s;
    }
    c->have_uptime_a = true;
    c->last_uptime_a = uptime_s;
    return restart;
}

/* Nearest whole second, halfway away from zero. us is host time. */
static int64_t nearest_second(int64_t us) {
    const int64_t sec = 1000000;
    if (us >= 0) return (us + sec / 2) / sec;
    return -((-us + sec / 2) / sec);
}

/* host(t3) = N + phase, N the whole host second that puts that instant nearest the
 * coarse estimate. This aligns the mapping to the aircraft second GRID as seen in
 * host time. It does not assume UTC, and it assumes aircraft seconds and phone
 * seconds have the same length. The BBCLOCK phase line lets a bench test check that.
 * The coarse estimate is (t1+t4)/2 and nothing else: the engine has host time only. */
static int64_t pps_off_us(int64_t t1, int64_t t4, int64_t t3_us, uint16_t pps_x10) {
    int64_t phase = (int64_t)pps_x10 * 100;          /* 0.1 ms -> us */
    int64_t coarse = (t1 + t4) / 2;
    int64_t n = nearest_second(coarse - phase);
    return n * 1000000 + phase - t3_us;             /* host - pod */
}

static bool pong_in_window(int64_t now_us, int64_t t4, int64_t win) {
    return now_us - t4 <= win;
}

static bool pong_pps_usable(int64_t rtt, bool pps_ok, uint16_t pps_x10) {
    if (!pps_ok || pps_x10 > PPS_X10_MAX) return false;
    return (int32_t)(rtt / 2000) < PPS_MAX_UNCERT_MS;
}

static int64_t subsec_us(int64_t coarse) {
    int64_t s = coarse % 1000000;
    if (s < 0) s += 1000000;
    return s;
}

static int64_t wrap_half_s_us(int64_t d) {
    d %= 1000000;
    if (d < 0) d += 1000000;
    if (d >= 500000) d -= 1000000;                  /* [-500 ms, +500 ms) */
    return d;
}

static void fmt_tenths(char *dst, size_t n, int64_t us) {
    int neg = us < 0;
    int64_t t = us / 100;
    if (neg) t = -t;
    snprintf(dst, n, "%s%lld.%lld", neg ? "-" : "", (long long)(t / 10), (long long)(t % 10));
}

static const char *off_source_name(uint8_t source) {
    switch (source) {
    case 3: return "pps";
    case 2: return "pong";
    case 1: return "arrival";
    default: return "none";
    }
}

/* Log the raw pps_ok bit when it changes, and the first time it arrives set. */
static void note_pps_flag(bb_clock_t *c, int32_t idx) {
    bool ok = c->pong[idx].pps_ok;
    bool first = !c->pps_seen && ok;
    bool changed = c->pps_seen && ok != c->pps_latched;
    if (first || changed) {
        int64_t phase = (int64_t)c->pong[idx].pps_x10 * 100;
        int64_t sub = subsec_us((c->pong[idx].t1 + c->pong[idx].t4) / 2);
        int64_t diff = wrap_half_s_us(phase - sub);
        char phase_s[24], sub_s[24], diff_s[24];
        fmt_tenths(phase_s, sizeof phase_s, phase);
        fmt_tenths(sub_s, sizeof sub_s, sub);
        fmt_tenths(diff_s, sizeof diff_s, diff);
        snprintf(c->pps_log, sizeof c->pps_log,
                "BBCLOCK pps_ok=%d->%d pps_x10=%u phase_ms=%s host_subsec_ms=%s diff_ms=%s source=%s",
                c->pps_latched ? 1 : 0, ok ? 1 : 0, (unsigned)c->pong[idx].pps_x10,
                phase_s, sub_s, diff_s, off_source_name(c->source));
    }
    c->pps_seen = true;
    c->pps_latched = ok;
}

void bb_clock_update(bb_clock_t *c, int64_t now_us, int32_t window_ms) {
    int64_t win = (int64_t)window_ms * 1000;
    c->pps_log[0] = 0;
    /* expire old samples by compaction (bounded: fixed small arrays) */
    int32_t best = -1, newest = -1, pps = -1;
    for (int32_t k = 0; k < c->pong_n; k++) {
        if (!pong_in_window(now_us, c->pong[k].t4, win)) continue;
        if (best < 0 || c->pong[k].rtt < c->pong[best].rtt) best = k;
        if (newest < 0 || c->pong[k].t4 >= c->pong[newest].t4) newest = k;
        if (pong_pps_usable(c->pong[k].rtt, c->pong[k].pps_ok, c->pong[k].pps_x10) &&
                (pps < 0 || c->pong[k].t4 >= c->pong[pps].t4))
            pps = k;
    }
    /* A newer pong with pps_ok clear drops PPS even if an older lock is still in the window. */
    bool cleared = false;
    if (pps >= 0) {
        for (int32_t k = 0; k < c->pong_n; k++) {
            if (!pong_in_window(now_us, c->pong[k].t4, win)) continue;
            if (c->pong[k].t4 > c->pong[pps].t4 && !c->pong[k].pps_ok) cleared = true;
        }
    }
    if (best >= 0) {
        c->have = true;
        if (pps >= 0 && !cleared) {
            /* Replace the offset used for every report t_ms: host(t) = t_pod + off_us,
             * with host(t3) snapped onto the aircraft second grid. Newest usable pong. */
            c->off_us = pps_off_us(c->pong[pps].t1, c->pong[pps].t4, c->pong[pps].t3_us, c->pong[pps].pps_x10);
            c->err_ms = PPS_ERR_MS;
            c->source = 3;
        } else {
            c->off_us = c->pong[best].off;
            c->err_ms = (int32_t)(c->pong[best].rtt / 2000);
            c->source = 2;
        }
        note_pps_flag(c, newest);
        return;
    }
    bool have = false;
    int64_t m = 0;
    for (int32_t k = 0; k < c->arr_n; k++) {
        if (now_us - c->arr[k].arr > win) continue;
        if (!have || c->arr[k].delta < m) { m = c->arr[k].delta; have = true; }
    }
    if (have) {
        c->have = true;
        c->off_us = m;
        c->err_ms = -1;
        c->source = 1;
    } else if (c->arr_n == 0 && c->pong_n == 0) {
        c->have = false;
        c->source = 0;
    }
    /* otherwise keep the last offset (samples aged out, no new ones) */
}
