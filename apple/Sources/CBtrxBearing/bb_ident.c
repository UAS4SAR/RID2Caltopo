/* Logical device identity: make/model labels, DETECT matching, tentative address links. */
#include <math.h>
#include <stdio.h>
#include <string.h>
#include "bb_internal.h"

/* ---------- pure helpers ---------- */

uint16_t btrx_bearing_pod_src_id(const uint8_t addr_lsb_first[6], uint8_t addr_type) {
    if (!addr_lsb_first) return 1;
    uint32_t h = 2166136261u;
    h ^= addr_type;
    h *= 16777619u;
    for (int i = 0; i < 6; i++) {
        h ^= addr_lsb_first[i];
        h *= 16777619u;
    }
    h ^= h >> 16;
    uint16_t id = (uint16_t)(h & 0xFFFFu);
    return id ? id : 1;
}

uint16_t btrx_bearing_info_hash(const uint8_t *adv, uint8_t adv_len, const uint8_t *rsp, uint8_t rsp_len) {
    uint32_t h = 2166136261u;
    uint8_t i;
    h ^= adv_len;
    h *= 16777619u;
    for (i = 0; adv && i < adv_len; i++) {
        h ^= adv[i];
        h *= 16777619u;
    }
    h ^= rsp_len;
    h *= 16777619u;
    for (i = 0; rsp && i < rsp_len; i++) {
        h ^= rsp[i];
        h *= 16777619u;
    }
    h ^= h >> 16;
    return (uint16_t)(h & 0xFFFFu) ? (uint16_t)(h & 0xFFFFu) : 1u;
}

/* AD structure: length, type, data[length-1]. Stop at a zero length or a structure past the end. */
static void bb_walk_ad(const uint8_t *buf, uint8_t len, int *have_co, int *have_uuid,
        uint16_t *company, uint8_t *mfg, uint8_t *mfg_len, uint16_t *uuid, int services) {
    size_t i = 0;
    if (!buf) return;
    while (i < len) {
        uint8_t l = buf[i];
        if (l == 0) break;
        if (i + 1u + l > len) break;
        uint8_t type = buf[i + 1];
        uint8_t dlen = (uint8_t)(l - 1u);
        const uint8_t *d = buf + i + 2;
        if (!*have_co && type == 0xFF && dlen >= 2) {
            *company = (uint16_t)(d[0] | ((uint16_t)d[1] << 8));
            uint8_t n = (uint8_t)(dlen - 2u);
            if (n > 8) n = 8;
            if (n) memcpy(mfg, d + 2, n);
            *mfg_len = n;
            *have_co = 1;
        }
        if (services && !*have_uuid && (type == 0x02 || type == 0x03) && dlen >= 2) {
            *uuid = (uint16_t)(d[0] | ((uint16_t)d[1] << 8));
            *have_uuid = 1;
        }
        if (!services && !*have_uuid && type == 0x16 && dlen >= 2) {
            *uuid = (uint16_t)(d[0] | ((uint16_t)d[1] << 8));
            *have_uuid = 1;
        }
        i += (size_t)l + 1u;
    }
}

/* One strict UTF-8 code point. 0 = invalid (overlong, surrogate, truncated, or out of range). */
static int bb_utf8_cp(const uint8_t *s, int n, uint32_t *cp) {
    if (n <= 0) return 0;
    uint8_t c = s[0];
    if (c < 0x80) { *cp = c; return 1; }
    int need;
    uint32_t minv;
    if ((c & 0xE0) == 0xC0) { need = 2; *cp = c & 0x1Fu; minv = 0x80; }
    else if ((c & 0xF0) == 0xE0) { need = 3; *cp = c & 0x0Fu; minv = 0x800; }
    else if ((c & 0xF8) == 0xF0 && c <= 0xF4) { need = 4; *cp = c & 0x07u; minv = 0x10000; }
    else return 0;
    if (n < need) return 0;
    for (int i = 1; i < need; i++) {
        if ((s[i] & 0xC0) != 0x80) return 0;
        *cp = (*cp << 6) | (s[i] & 0x3Fu);
    }
    if (*cp < minv || *cp > 0x10FFFFu) return 0;
    if (*cp >= 0xD800u && *cp <= 0xDFFFu) return 0;
    return need;
}

static int bb_enc_utf8(uint32_t cp, uint8_t *o) {
    if (cp < 0x80) { o[0] = (uint8_t)cp; return 1; }
    if (cp < 0x800) {
        o[0] = (uint8_t)(0xC0 | (cp >> 6));
        o[1] = (uint8_t)(0x80 | (cp & 0x3F));
        return 2;
    }
    if (cp < 0x10000) {
        o[0] = (uint8_t)(0xE0 | (cp >> 12));
        o[1] = (uint8_t)(0x80 | ((cp >> 6) & 0x3F));
        o[2] = (uint8_t)(0x80 | (cp & 0x3F));
        return 3;
    }
    o[0] = (uint8_t)(0xF0 | (cp >> 18));
    o[1] = (uint8_t)(0x80 | ((cp >> 12) & 0x3F));
    o[2] = (uint8_t)(0x80 | ((cp >> 6) & 0x3F));
    o[3] = (uint8_t)(0x80 | (cp & 0x3F));
    return 4;
}

/* Java Character.isWhitespace, the trim BtrxDeviceInfoParser uses after dropping controls. */
static int bb_java_space(uint32_t cp) {
    if (cp == 0x20 || cp == 0x1680 || cp == 0x2028 || cp == 0x2029 || cp == 0x205F || cp == 0x3000)
        return 1;
    if (cp >= 0x2000 && cp <= 0x200A && cp != 0x2007) return 1;
    return 0;
}

/* Strict UTF-8, drop controls (and DEL), trim. 0 = no name. Output is not terminated. */
static uint8_t bb_sanitize_name(const uint8_t *d, uint8_t dlen, uint8_t *out) {
    uint32_t cps[BTRX_BEARING_ADV_NAME_MAX];
    int nc = 0, i = 0;
    if (!d || dlen == 0) return 0;
    while (i < dlen) {
        uint32_t cp = 0;
        int k = bb_utf8_cp(d + i, dlen - i, &cp);
        if (k <= 0) return 0;
        i += k;
        if (cp < 0x20 || cp == 0x7F) continue;
        if (nc >= BTRX_BEARING_ADV_NAME_MAX) return 0;
        cps[nc++] = cp;
    }
    int a = 0, b = nc;
    while (a < b && bb_java_space(cps[a])) a++;
    while (b > a && bb_java_space(cps[b - 1])) b--;
    int o = 0;
    for (int j = a; j < b; j++) {
        uint8_t tmp[4];
        int k = bb_enc_utf8(cps[j], tmp);
        if (o + k > BTRX_BEARING_ADV_NAME_MAX) return 0;
        memcpy(out + o, tmp, (size_t)k);
        o += k;
    }
    return (uint8_t)o;
}

/* First valid name of `type` (0x09 complete or 0x08 shortened). Invalid UTF-8 does not consume the slot. */
static int bb_first_name(const uint8_t *buf, uint8_t len, uint8_t type, uint8_t *out, uint8_t *out_len) {
    size_t i = 0;
    if (!buf) return 0;
    while (i < len) {
        uint8_t l = buf[i];
        if (l == 0) break;
        if (i + 1u + l > len) break;
        uint8_t t = buf[i + 1];
        uint8_t dlen = (uint8_t)(l - 1u);
        if (t == type && dlen > 0) {
            uint8_t n = bb_sanitize_name(buf + i + 2, dlen, out);
            if (n > 0) { *out_len = n; return 1; }
        } else if (t == type) {
            /* empty name: not a name, keep looking */
        }
        i += (size_t)l + 1u;
    }
    return 0;
}

static void bb_fill_name(const uint8_t *adv, uint8_t adv_len, const uint8_t *rsp, uint8_t rsp_len,
        btrx_bearing_advert_t *out) {
    uint8_t buf[BTRX_BEARING_ADV_NAME_MAX];
    uint8_t n = 0;
    if (bb_first_name(adv, adv_len, 0x09, buf, &n) || bb_first_name(rsp, rsp_len, 0x09, buf, &n)) {
        out->name_len = n;
        out->name_flags = 0;
        memcpy(out->name, buf, n);
        return;
    }
    if (bb_first_name(adv, adv_len, 0x08, buf, &n) || bb_first_name(rsp, rsp_len, 0x08, buf, &n)) {
        out->name_len = n;
        out->name_flags = BTRX_BEARING_ADV_NAME_SHORT;
        memcpy(out->name, buf, n);
    }
}

void btrx_bearing_advert_from_ad(const uint8_t *adv, uint8_t adv_len, const uint8_t *rsp, uint8_t rsp_len,
        uint16_t info_hash, btrx_bearing_advert_t *out) {
    if (!out) return;
    memset(out, 0, sizeof *out);
    int have_co = 0, have_uuid = 0;
    bb_walk_ad(adv, adv_len, &have_co, &have_uuid, &out->company_id, out->mfg, &out->mfg_len, &out->uuid16, 1);
    bb_walk_ad(rsp, rsp_len, &have_co, &have_uuid, &out->company_id, out->mfg, &out->mfg_len, &out->uuid16, 1);
    if (!have_uuid) {
        bb_walk_ad(adv, adv_len, &have_co, &have_uuid, &out->company_id, out->mfg, &out->mfg_len, &out->uuid16, 0);
        bb_walk_ad(rsp, rsp_len, &have_co, &have_uuid, &out->company_id, out->mfg, &out->mfg_len, &out->uuid16, 0);
    }
    bb_fill_name(adv, adv_len, rsp, rsp_len, out);
    out->fp_hash = (uint8_t)((info_hash ^ (info_hash >> 8)) & 0xFF);
    out->pod_dev_class = 0;
}

static int class_rank(uint8_t c) {
    switch (c) {
    case BTRX_BEARING_CLASS_UNKNOWN: return 0;
    case BTRX_BEARING_CLASS_AUDIO: return 1;
    case BTRX_BEARING_CLASS_HEARING_AID: return 3;
    default: return 2; /* phone / watch / tag / computer */
    }
}

static void upgrade_class(bb_source_t *s, uint8_t c) {
    if (class_rank(c) > class_rank(s->cls)) s->cls = c;
}

static const char *class_name(uint8_t c) {
    switch (c) {
    case BTRX_BEARING_CLASS_PHONE: return "phone";
    case BTRX_BEARING_CLASS_WATCH: return "watch";
    case BTRX_BEARING_CLASS_HEARING_AID: return "hearing_aid";
    case BTRX_BEARING_CLASS_TAG: return "tag";
    case BTRX_BEARING_CLASS_AUDIO: return "audio";
    case BTRX_BEARING_CLASS_COMPUTER: return "computer";
    default: return "unknown";
    }
}

void btrx_bearing_interpret_advert(const btrx_bearing_advert_t *a, btrx_bearing_ident_t *out) {
    if (!out) return;
    memset(out, 0, sizeof *out);
    if (!a) return;
    out->make = a->company_id;
    out->cls = (btrx_bearing_class_t)bb_class_from_pod(a->pod_dev_class);
    if (a->uuid16 != 0) {
        out->model_kind = BTRX_BEARING_MODEL_SERVICE;
        out->model = a->uuid16;
    } else if (a->company_id && a->mfg_len >= 1) {
        out->model_kind = BTRX_BEARING_MODEL_MFG_TYPE;
        out->model = a->mfg[0];
    } else {
        out->model_kind = BTRX_BEARING_MODEL_NONE;
        out->model = 0;
    }
    /* Class overrides from UUIDs and Apple Continuity. */
    uint16_t u = a->uuid16;
    if (u == 0x1854 || u == 0xFDF0 || u == 0x1850 || u == 0x184E)
        out->cls = BTRX_BEARING_CLASS_HEARING_AID;
    else if (u == 0x180D)
        out->cls = BTRX_BEARING_CLASS_WATCH;
    else if (u == 0xFEED || u == 0xFEEC)
        out->cls = BTRX_BEARING_CLASS_TAG;
    else if (u == 0xFE2C && out->cls == BTRX_BEARING_CLASS_UNKNOWN)
        out->cls = BTRX_BEARING_CLASS_AUDIO;

    if (a->company_id == 0x004C && a->mfg_len >= 1) {
        uint8_t t = a->mfg[0];
        if (t == 0x07) {
            out->cls = BTRX_BEARING_CLASS_AUDIO;
        } else if (t == 0x12) { /* Find My */
            if (a->mfg_len < 3) {
                out->cls = BTRX_BEARING_CLASS_TAG;
            } else {
                switch ((a->mfg[2] >> 4) & 3) {
                case 0: out->cls = BTRX_BEARING_CLASS_PHONE; break;
                case 1: out->cls = BTRX_BEARING_CLASS_TAG; break;
                case 2: out->cls = BTRX_BEARING_CLASS_TAG; break;
                case 3: out->cls = BTRX_BEARING_CLASS_AUDIO; break;
                }
            }
        } else if (t == 0x10 || t == 0x0C || t == 0x05 || t == 0x0F) {
            out->cls = BTRX_BEARING_CLASS_PHONE;
        } else if (t == 0x09) {
            out->cls = BTRX_BEARING_CLASS_COMPUTER;
        }
    }
}

int32_t btrx_bearing_format_label(uint16_t make, uint8_t model_kind, uint16_t model, int32_t instance,
        bool tentative, uint16_t src_id, const char *short_id, char *out, size_t out_size) {
    if (!out || out_size == 0) return 0;
    char make_buf[24], model_buf[16];
    const char *make_s;
    if (make == 0) {
        if (short_id && short_id[0]) {
            snprintf(make_buf, sizeof make_buf, "@%s", short_id);
            make_s = make_buf;
        } else make_s = "?";
    } else {
        const char *cn = btrx_bearing_company_name(make);
        if (cn) make_s = cn;
        else {
            snprintf(make_buf, sizeof make_buf, "0x%04X", make);
            make_s = make_buf;
        }
    }
    const char *model_s;
    if (model_kind == BTRX_BEARING_MODEL_SERVICE) {
        snprintf(model_buf, sizeof model_buf, "0x%04X", model);
        model_s = model_buf;
    } else if (model_kind == BTRX_BEARING_MODEL_MFG_TYPE) {
        snprintf(model_buf, sizeof model_buf, "0x%02X", (unsigned)(model & 0xFFu));
        model_s = model_buf;
    } else if (src_id != 0) {
        snprintf(model_buf, sizeof model_buf, "#%04X", src_id);
        model_s = model_buf;
    } else model_s = "?";
    int n;
    if (instance > 0)
        n = snprintf(out, out_size, "%s/%s-%d%s", make_s, model_s, instance, tentative ? "~" : "");
    else
        n = snprintf(out, out_size, "%s/%s%s", make_s, model_s, tentative ? "~" : "");
    if (n < 0) { out[0] = 0; return 0; }
    if ((size_t)n >= out_size) return (int32_t)(out_size - 1);
    return (int32_t)n;
}

int32_t btrx_bearing_format_name(uint16_t make, uint8_t model_kind, uint16_t model, int32_t instance,
        bool tentative, char *out, size_t out_size) {
    return btrx_bearing_format_label(make, model_kind, model, instance, tentative, 0, NULL, out, out_size);
}

void bb_ident_name(const bb_source_t *s, char *out, size_t n) {
    if (!s || !out || n == 0) { if (out && n) out[0] = 0; return; }
    char sid[8];
    btrx_bearing_short_id(s->key, sid);
    btrx_bearing_format_label(s->make, s->model_kind, s->model, s->instance,
            s->link == BTRX_BEARING_LINK_TENTATIVE, s->src_id, sid, out, n);
}

/* ---------- source helpers ---------- */

static int64_t heard_first(const bb_source_t *s) {
    int64_t t = s->first_us;
    if (s->adv_first_us != BB_T_NONE && (t == 0 || s->adv_first_us < t)) t = s->adv_first_us;
    return t;
}

static int64_t heard_last(const bb_source_t *s) {
    int64_t t = s->last_us;
    if (s->adv_last_us != BB_T_NONE && s->adv_last_us > t) t = s->adv_last_us;
    return t;
}

static void mean_push(float *avg, int32_t *n, float x, int32_t window) {
    if (*n < window) {
        *avg = (*avg * (float)(*n) + x) / (float)(*n + 1);
        (*n)++;
    } else {
        *avg += (x - *avg) / (float)window;
    }
}

static bool model_known(uint8_t kind) { return kind != BTRX_BEARING_MODEL_NONE; }
static bool addr_known(uint8_t at) { return at != 0xFF; }

static float lin_score(float diff, float good, float bad) {
    if (!(diff >= 0) || !isfinite(diff)) return 0.5f;
    if (diff <= good) return 1.0f;
    if (diff >= bad) return 0.0f;
    return 1.0f - (diff - good) / (bad - good);
}

static float rate_score(float a, float b) {
    if (!(a > 0) || !(b > 0) || !isfinite(a) || !isfinite(b)) return 0.5f;
    float ratio = a > b ? a / b : b / a;
    return lin_score(ratio, 1.5f, 4.0f);
}

static float haversine_m(double lat1, double lon1, double lat2, double lon2) {
    const double R = 6371000.0;
    double p1 = lat1 * BB_DEG, p2 = lat2 * BB_DEG;
    double dphi = (lat2 - lat1) * BB_DEG, dl = (lon2 - lon1) * BB_DEG;
    double aa = sin(dphi / 2) * sin(dphi / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2);
    return (float)(2 * R * asin(fmin(1.0, sqrt(aa))));
}

void bb_ident_new_source(btrx_bearing_t *h, bb_source_t *s) {
    if (!h || !s) return;
    s->own_logical = ++h->next_logical;
    s->logical = s->own_logical;
    s->make = 0;
    s->model_kind = BTRX_BEARING_MODEL_NONE;
    s->model = 0;
    s->addr_type = 0xFF;
    s->ident_logged = false;
    s->instance = 0;
    s->inst_make = 0; s->inst_kind = 0; s->inst_model = 0;
    s->adv_first_us = s->adv_last_us = BB_T_NONE;
    s->rssi_avg = 0; s->rssi_n = 0;
    s->iv_avg = 0; s->iv_n = 0; s->iv_last = 0;
    s->fp_hash = 0; s->fp_known = false;
    s->pod_linked = false;
    s->est_have = false; s->est_lat = 0; s->est_lon = 0; s->est_2s_m = 0;
    s->link = BTRX_BEARING_LINK_NONE;
    s->superseded = false;
    s->link_closed = false;
    s->link_slot = BB_NONE;
    s->link_key = 0;
    s->link_conf = 0; s->link_prior = 0;
    s->link_t = 0;
    s->link_reports0 = 0;
    s->pre_flags = 0;
    s->pre_colour = 0;
    s->pre_instance = 0;
    s->name_len = 0;
    s->name_flags = 0;
    memset(s->name, 0, sizeof s->name);
}

void bb_ident_report(btrx_bearing_t *h, bb_source_t *s, const btrx_bearing_report_source_t *rs,
        int64_t t, int8_t best) {
    (void)h;
    if (!s || !rs) return;
    if (rs->addr_key != 0) {
        s->addr_type = rs->addr_type;
        if (s->make == 0 && rs->company_id != 0) {
            s->make = rs->company_id;
            if (!s->company_id) s->company_id = rs->company_id;
        }
        if (rs->linked) s->pod_linked = true;
    }
    if (t != s->iv_last) {
        if (s->iv_last != 0) {
            float gap = (float)((t - s->iv_last) / 1e6);
            if (gap > 0 && gap <= 60.0f) mean_push(&s->iv_avg, &s->iv_n, gap, 10);
        }
        s->iv_last = t;
    }
    if (best != BTRX_BEARING_RSSI_NOT_HEARD)
        mean_push(&s->rssi_avg, &s->rssi_n, (float)best, 10);
}

uint32_t bb_ident_logical_of_key(const btrx_bearing_t *h, uint64_t key) {
    if (!h || !key) return 0;
    int32_t slot = bb_find_source(h, key);
    return slot != BB_NONE ? h->sources[slot].logical : 0;
}

int32_t bb_ident_partner(const btrx_bearing_t *h, int32_t slot) {
    if (!h || slot < 0 || slot >= h->cfg.max_sources) return BB_NONE;
    const bb_source_t *s = &h->sources[slot];
    if (!s->used) return BB_NONE;
    if (s->link == BTRX_BEARING_LINK_TENTATIVE) {
        /* link_slot is only a hint; a reused slot can hold an unrelated source */
        int32_t p = bb_find_source(h, s->link_key);
        if (p >= 0 && p < h->cfg.max_sources && h->sources[p].used) return p;
        return BB_NONE;
    }
    if (s->superseded) {
        for (int32_t i = 0; i < h->cfg.max_sources; i++) {
            const bb_source_t *n = &h->sources[i];
            if (!n->used || n->link != BTRX_BEARING_LINK_TENTATIVE) continue;
            if (n->link_key == s->key) return i;
        }
    }
    return BB_NONE;
}

/* ---------- advert apply ---------- */

static void apply_ident_to_source(btrx_bearing_t *h, bb_source_t *s, const btrx_bearing_ident_t *id,
        uint8_t addr_type, int64_t t, uint8_t fp_hash, bool have_fp) {
    (void)h;
    if (s->make == 0 && id->make) {
        s->make = id->make;
        if (!s->company_id) s->company_id = id->make;
    }
    if (s->model_kind == BTRX_BEARING_MODEL_NONE && id->model_kind != BTRX_BEARING_MODEL_NONE) {
        s->model_kind = id->model_kind;
        s->model = id->model;
    }
    if (s->addr_type == 0xFF && addr_known(addr_type)) s->addr_type = addr_type;
    upgrade_class(s, (uint8_t)id->cls);
    if (t != BB_T_NONE) {
        if (s->adv_first_us == BB_T_NONE || t < s->adv_first_us) s->adv_first_us = t;
        if (s->adv_last_us == BB_T_NONE || t > s->adv_last_us) s->adv_last_us = t;
    }
    if (have_fp && !s->fp_known) { s->fp_known = true; s->fp_hash = fp_hash; }
}

static bool source_matches_adv(const btrx_bearing_t *h, const bb_source_t *s,
        uint64_t key, uint64_t skey, uint16_t src_id) {
    if (!s->used) return false;
    if (key && s->key == key) return true;
    if (key) {
        for (int32_t a = 0; a < s->alias_count; a++) if (s->aliases[a] == key) return true;
    }
    if (skey && s->key == skey) return true;
    if (skey) {
        for (int32_t a = 0; a < s->alias_count; a++) if (s->aliases[a] == skey) return true;
    }
    if (h->stable_src_ids && src_id && s->src_id == src_id) return true;
    return false;
}

void bb_name_keep(uint8_t *len, uint8_t *flags, uint8_t *dst,
        uint8_t nlen, uint8_t nflags, const uint8_t *src) {
    if (!len || !flags || !dst || !src) return;
    if (nlen == 0 || nlen > BTRX_BEARING_ADV_NAME_MAX) return;
    int have_short = (*len > 0) && ((*flags & BTRX_BEARING_ADV_NAME_SHORT) != 0);
    int neu_short = (nflags & BTRX_BEARING_ADV_NAME_SHORT) != 0;
    /* First name sticks. A complete name replaces a shortened one; anything else keeps the first. */
    if (*len > 0 && !(have_short && !neu_short)) return;
    *len = nlen;
    *flags = neu_short ? BTRX_BEARING_ADV_NAME_SHORT : 0;
    memcpy(dst, src, nlen);
    if (nlen < BTRX_BEARING_ADV_NAME_MAX) memset(dst + nlen, 0, (size_t)(BTRX_BEARING_ADV_NAME_MAX - nlen));
}

static int bb_bytes_prefix(const uint8_t *a, uint8_t an, const uint8_t *b, uint8_t bn) {
    return an <= bn && memcmp(a, b, an) == 0;
}

int bb_name_rel(const bb_source_t *p, const bb_source_t *n) {
    if (!p || !n || p->name_len == 0 || n->name_len == 0) return BB_NAME_UNKNOWN;
    if (p->name_len > BTRX_BEARING_ADV_NAME_MAX || n->name_len > BTRX_BEARING_ADV_NAME_MAX)
        return BB_NAME_UNKNOWN;
    int ps = (p->name_flags & BTRX_BEARING_ADV_NAME_SHORT) != 0;
    int ns = (n->name_flags & BTRX_BEARING_ADV_NAME_SHORT) != 0;
    if (!ps && !ns) {
        if (p->name_len == n->name_len && memcmp(p->name, n->name, p->name_len) == 0) return BB_NAME_MATCH;
        return BB_NAME_MISMATCH;
    }
    if (ps && ns) {
        if (bb_bytes_prefix(p->name, p->name_len, n->name, n->name_len)
                || bb_bytes_prefix(n->name, n->name_len, p->name, p->name_len))
            return BB_NAME_MATCH;
        return BB_NAME_MISMATCH;
    }
    const bb_source_t *sh = ps ? p : n;
    const bb_source_t *ot = ps ? n : p;
    if (bb_bytes_prefix(sh->name, sh->name_len, ot->name, ot->name_len)) return BB_NAME_MATCH;
    return BB_NAME_MISMATCH;
}

static void adv_store(btrx_bearing_t *h, uint64_t key, uint64_t skey, uint16_t src_id,
        int64_t t_us, int64_t first_us, uint8_t addr_type, const btrx_bearing_ident_t *id, uint8_t fp,
        uint8_t nlen, uint8_t nflags, const uint8_t *nbytes) {
    int32_t same = -1, oldest = 0;
    for (int32_t i = 0; i < BB_ADV_MEMORY; i++) {
        if (h->adv[i].used && h->adv[i].key == key) { same = i; break; }
        if (!h->adv[i].used) { oldest = i; break; }
        if (h->adv[i].t_us < h->adv[oldest].t_us) oldest = i;
    }
    int32_t at = same >= 0 ? same : oldest;
    uint8_t nl = 0, nf = 0, nb[BTRX_BEARING_ADV_NAME_MAX];
    memset(nb, 0, sizeof nb);
    if (same >= 0) {
        nl = h->adv[same].name_len;
        nf = h->adv[same].name_flags;
        memcpy(nb, h->adv[same].name, sizeof nb);
    }
    if (nbytes) bb_name_keep(&nl, &nf, nb, nlen, nflags, nbytes);
    h->adv[at].used = true;
    h->adv[at].key = key;
    h->adv[at].skey = skey;
    h->adv[at].src_id = src_id;
    h->adv[at].t_us = t_us;
    h->adv[at].first_us = first_us;
    h->adv[at].addr_type = addr_type;
    h->adv[at].id = *id;
    h->adv[at].fp_hash = fp;
    h->adv[at].name_len = nl;
    h->adv[at].name_flags = nf;
    memcpy(h->adv[at].name, nb, sizeof nb);
}

void bb_ident_advert(btrx_bearing_t *h, const btrx_bearing_advert_t *a) {
    if (!h || !a || h->is_fine) return;
    h->stats.adverts_in++;
    btrx_bearing_ident_t id;
    btrx_bearing_interpret_advert(a, &id);
    int64_t t;
    /* NEW_SIGNAL full records carry no window end (window_end_ms 0): time them by arrival,
     * otherwise t = clock.off_us (~ -pod uptime) and apply_adv_memory drops the held advert
     * once the pod has been up for more than 120 s (Dec 25 2026: Garmin 0x0087 not labelled). */
    if (h->clock.have && a->window_end_ms != 0)
        t = (int64_t)a->window_end_ms * 1000 + h->clock.off_us;
    else
        t = a->arrival_us;
    t -= (int64_t)a->age_ms * 1000;
    uint8_t msb[6];
    for (int i = 0; i < 6; i++) msb[i] = a->addr_lsb_first[5 - i];
    uint64_t key = 0;
    btrx_bearing_source_key(h, msb, a->addr_type, &key);
    uint16_t src_id = btrx_bearing_pod_src_id(a->addr_lsb_first, a->addr_type);
    uint64_t skey = h->stable_src_ids ? bb_src_key(h, src_id) : 0;

    int32_t slot = bb_find_source(h, key);
    if (slot == BB_NONE && skey) slot = bb_find_source(h, skey);
    if (slot == BB_NONE && h->stable_src_ids) slot = bb_srcid_lookup(h, src_id);
    if (slot != BB_NONE) {
        bb_source_t *s = &h->sources[slot];
        apply_ident_to_source(h, s, &id, a->addr_type, t, a->fp_hash, true);
        bb_name_keep(&s->name_len, &s->name_flags, s->name, a->name_len, a->name_flags, a->name);
        h->stats.adverts_matched++;
        h->force_publish = true;
        return;
    }
    adv_store(h, key, skey, src_id, t, t, a->addr_type, &id, a->fp_hash, a->name_len, a->name_flags, a->name);
}

/* ---------- numbering ---------- */

static int32_t group_next(btrx_bearing_t *h, uint16_t make, uint8_t kind, uint16_t model) {
    for (int32_t i = 0; i < h->groups_n; i++) {
        if (h->groups[i].make == make && h->groups[i].kind == kind && h->groups[i].model == model)
            return ++h->groups[i].next;
    }
    if (h->groups_n >= BB_IDENT_GROUPS) {
        /* reuse oldest slot's counter space by overwriting index 0 */
        h->groups[0].make = make; h->groups[0].kind = kind; h->groups[0].model = model;
        h->groups[0].next = 1;
        return 1;
    }
    h->groups[h->groups_n].make = make;
    h->groups[h->groups_n].kind = kind;
    h->groups[h->groups_n].model = model;
    h->groups[h->groups_n].next = 1;
    h->groups_n++;
    return 1;
}

static bool ident_more_known(uint16_t g_make, uint8_t g_kind, uint16_t make, uint8_t kind) {
    if (g_make == 0 && make != 0) return true;
    if (g_kind == BTRX_BEARING_MODEL_NONE && kind != BTRX_BEARING_MODEL_NONE) return true;
    return false;
}

static void log_ident(btrx_bearing_t *h, bb_source_t *s) {
    char name[BTRX_BEARING_NAME_MAX], sid[8], model[24];
    bb_ident_name(s, name, sizeof name);
    btrx_bearing_short_id(s->key, sid);
    if (s->model_kind == BTRX_BEARING_MODEL_SERVICE)
        snprintf(model, sizeof model, "svc:0x%04X", s->model);
    else if (s->model_kind == BTRX_BEARING_MODEL_MFG_TYPE)
        snprintf(model, sizeof model, "mfg:0x%02X", (unsigned)(s->model & 0xFFu));
    else
        snprintf(model, sizeof model, "-");
    const char *at = "?";
    char atbuf[8];
    if (s->addr_type != 0xFF) {
        snprintf(atbuf, sizeof atbuf, "%u", (unsigned)s->addr_type);
        at = atbuf;
    }
    bb_log(h, 1, "BBIDENT %s name=%s make=0x%04X model=%s at=%s cls=%s",
            sid, name, (unsigned)s->make, model, at, class_name(s->cls));
    s->ident_logged = true;
}

static void number_source(btrx_bearing_t *h, bb_source_t *s, int64_t now) {
    if (s->link == BTRX_BEARING_LINK_TENTATIVE) return; /* keeps inherited instance */
    if (s->instance == 0) {
        if (now - s->first_us < (int64_t)((double)h->cfg.ident_wait_s * 1e6)) return;
        s->instance = group_next(h, s->make, s->model_kind, s->model);
        s->inst_make = s->make;
        s->inst_kind = s->model_kind;
        s->inst_model = s->model;
        log_ident(h, s);
        h->force_publish = true;
        return;
    }
    if (ident_more_known(s->inst_make, s->inst_kind, s->make, s->model_kind)) {
        s->instance = group_next(h, s->make, s->model_kind, s->model);
        s->inst_make = s->make;
        s->inst_kind = s->model_kind;
        s->inst_model = s->model;
        log_ident(h, s);
        h->force_publish = true;
    } else if (!s->ident_logged && s->instance > 0) {
        log_ident(h, s);
    }
}

static void ensure_numbered(btrx_bearing_t *h, bb_source_t *s, int64_t now) {
    if (s->instance != 0) return;
    /* Force-number for link inheritance even before ident_wait. */
    (void)now;
    s->instance = group_next(h, s->make, s->model_kind, s->model);
    s->inst_make = s->make;
    s->inst_kind = s->model_kind;
    s->inst_model = s->model;
    log_ident(h, s);
    h->force_publish = true;
}

/* ---------- links ---------- */

static int compat(const bb_source_t *p, const bb_source_t *n) {
    /* 0 = no, 1 = ok, 2 = wait. A name mismatch is a hard no. A name match lets a "wait"
     * pair open when the address types are known and equal and known makes/models agree. */
    int nr = bb_name_rel(p, n);
    if (nr == BB_NAME_MISMATCH) return 0;
    if (p->addr_type == 0 || n->addr_type == 0) return 0;
    if (addr_known(p->addr_type) && addr_known(n->addr_type) && p->addr_type != n->addr_type) return 0;
    if (p->make && n->make && p->make != n->make) return 0;
    if (model_known(p->model_kind) && model_known(n->model_kind)
            && (p->model_kind != n->model_kind || p->model != n->model)) return 0;
    bool makes = p->make && n->make;
    bool models = model_known(p->model_kind) && model_known(n->model_kind);
    bool addrs = addr_known(p->addr_type) && addr_known(n->addr_type);
    if (makes && (models || addrs)) return 1;
    if (!p->make && !n->make && models && addrs) return 1;
    if (nr == BB_NAME_MATCH && addrs) return 1;
    return 2;
}

static bool ident_mismatch(const bb_source_t *p, const bb_source_t *n) {
    return compat(p, n) == 0;
}

static void break_link(btrx_bearing_t *h, int32_t n_slot, const char *reason) {
    bb_source_t *n = &h->sources[n_slot];
    int32_t p_slot = bb_find_source(h, n->link_key);
    bb_source_t *p = (p_slot != BB_NONE && p_slot >= 0 && p_slot < h->cfg.max_sources
            && h->sources[p_slot].used) ? &h->sources[p_slot] : NULL;
    char name[BTRX_BEARING_NAME_MAX], sold[8], snew[8];
    bb_ident_name(n, name, sizeof name);
    if (p) btrx_bearing_short_id(p->key, sold); else snprintf(sold, sizeof sold, "?");
    btrx_bearing_short_id(n->key, snew);
    float conf = n->link_conf;
    uint32_t old_logical = n->logical;
    n->link = BTRX_BEARING_LINK_NONE;
    n->link_closed = true;
    n->logical = n->own_logical;
    n->instance = n->pre_instance;
    n->inst_make = n->make; n->inst_kind = n->model_kind; n->inst_model = n->model;
    /* colour restore */
    bool colour_taken = false;
    for (int32_t i = 0; i < h->cfg.max_sources; i++) {
        if (i == n_slot || !h->sources[i].used) continue;
        if (h->sources[i].colour == n->pre_colour) { colour_taken = true; break; }
    }
    n->colour = colour_taken ? bb_pick_colour(h, n_slot, n->key) : n->pre_colour;
    n->flags = (n->flags & ~(BTRX_BEARING_SRC_MUTED | BTRX_BEARING_SRC_IGNORED))
            | (n->pre_flags & (BTRX_BEARING_SRC_MUTED | BTRX_BEARING_SRC_IGNORED));
    n->link_slot = BB_NONE;
    n->link_key = 0;
    if (p) p->superseded = false;
    h->stats.links_broken++;
    bb_log(h, 1, "BBLINK broken L=%u %s old=%s new=%s reason=%s conf=%.2f -> L=%u",
            old_logical, name, sold, snew, reason, conf, n->logical);
    h->force_publish = true;
}

static void confirm_link(btrx_bearing_t *h, int32_t p_slot, int32_t n_slot, int64_t now) {
    bb_source_t *p = &h->sources[p_slot];
    bb_source_t *n = &h->sources[n_slot];
    char name[BTRX_BEARING_NAME_MAX], sold[8], snew[8];
    bb_ident_name(n, name, sizeof name);
    /* strip ~ for log after we clear tentative — log before merge while name has ~ */
    btrx_bearing_short_id(p->key, sold);
    btrx_bearing_short_id(n->key, snew);
    float conf = n->link_conf;
    uint32_t k = n->reports_in - n->link_reports0;
    double after = (now - n->link_t) / 1e6;
    uint32_t before_pm = h->stats.provisional_merges;
    bb_merge_into(h, p_slot, n_slot);
    if (h->stats.provisional_merges > before_pm) h->stats.provisional_merges = before_pm;
    /* P may itself be a tentative continuation of an older address; keep its link. */
    p->superseded = false;
    /* name without ~: instance already on P */
    char cname[BTRX_BEARING_NAME_MAX];
    btrx_bearing_format_name(p->make, p->model_kind, p->model, p->instance, false, cname, sizeof cname);
    h->stats.links_confirmed++;
    bb_log(h, 1, "BBLINK confirmed L=%u %s old=%s new=%s conf=%.2f reports=%u after %.0f s",
            p->logical, cname, sold, snew, conf, k, after);
    h->force_publish = true;
}

static void maintain_links(btrx_bearing_t *h, int64_t now) {
    for (int32_t i = 0; i < h->cfg.max_sources; i++) {
        bb_source_t *n = &h->sources[i];
        if (!n->used || n->link != BTRX_BEARING_LINK_TENTATIVE) continue;
        /* Never fall back to link_slot: that index can be reused by an unrelated source. */
        int32_t p_slot = bb_find_source(h, n->link_key);
        if (p_slot == BB_NONE || !h->sources[p_slot].used) {
            if (n->link_conf >= 0.5f) {
                char name[BTRX_BEARING_NAME_MAX], sold[8], snew[8];
                bb_ident_name(n, name, sizeof name);
                snprintf(sold, sizeof sold, "?");
                btrx_bearing_short_id(n->key, snew);
                bb_log(h, 1, "BBLINK kept L=%u %s old=%s new=%s conf=%.2f (predecessor gone)",
                        n->logical, name, sold, snew, n->link_conf);
                n->link = BTRX_BEARING_LINK_NONE;
                n->link_closed = true;
                n->link_slot = BB_NONE;
                n->link_key = 0;
                h->force_publish = true;
            } else {
                break_link(h, i, "pred_gone");
            }
            continue;
        }
        bb_source_t *p = &h->sources[p_slot];
        if (heard_last(p) >= heard_first(n)) {
            break_link(h, i, "old_reappeared");
            continue;
        }
        if (bb_name_rel(p, n) == BB_NAME_MISMATCH) {
            break_link(h, i, "name_mismatch");
            continue;
        }
        if (ident_mismatch(p, n)) {
            break_link(h, i, "ident_mismatch");
            continue;
        }
        if (p->rssi_n >= 4 && n->rssi_n >= 4
                && fabsf(p->rssi_avg - n->rssi_avg) > h->cfg.link_rssi_conflict_db) {
            break_link(h, i, "rssi_conflict");
            continue;
        }
        if (p->est_have && n->est_have) {
            float d = haversine_m(p->est_lat, p->est_lon, n->est_lat, n->est_lon);
            if (d > p->est_2s_m + n->est_2s_m + 20.0f) {
                break_link(h, i, "estimate_conflict");
                continue;
            }
        }
        uint32_t k = n->reports_in >= n->link_reports0 ? n->reports_in - n->link_reports0 : 0;
        float support = fminf(1.0f, (float)k / (2.0f * (float)h->cfg.link_confirm_reports));
        float c_rssi = 0.5f;
        if (p->rssi_n > 0 && n->rssi_n > 0)
            c_rssi = lin_score(fabsf(p->rssi_avg - n->rssi_avg), 6.0f, 12.0f);
        float c_rate = 0.5f;
        if (p->iv_n >= 2 && n->iv_n >= 2) c_rate = rate_score(p->iv_avg, n->iv_avg);
        float consistency = 0.6f * c_rssi + 0.4f * c_rate;
        float conf = 0.4f * n->link_prior + 0.6f * support * consistency;
        if (n->pod_linked) conf += 0.1f;
        if (bb_name_rel(p, n) == BB_NAME_MATCH) conf += 0.10f;
        if (conf < 0) conf = 0;
        if (conf > 1) conf = 1;
        n->link_conf = conf;
        if (conf >= h->cfg.link_confirm_conf && (int32_t)k >= h->cfg.link_confirm_reports
                && now - n->link_t >= (int64_t)((double)h->cfg.link_confirm_s * 1e6)) {
            confirm_link(h, p_slot, i, now);
        }
    }
    /* superseded with no live tentative successor (key match only; slot may be reused) */
    for (int32_t i = 0; i < h->cfg.max_sources; i++) {
        bb_source_t *p = &h->sources[i];
        if (!p->used || !p->superseded) continue;
        bool has = false;
        for (int32_t j = 0; j < h->cfg.max_sources; j++) {
            bb_source_t *n = &h->sources[j];
            if (!n->used || n->link != BTRX_BEARING_LINK_TENTATIVE) continue;
            if (n->link_key == p->key) { has = true; break; }
        }
        if (!has) { p->superseded = false; h->force_publish = true; }
    }
}

typedef struct { int32_t p, n; float score; float gap; float drssi; float rate; uint8_t name_match; } link_pair_t;

static void open_links(btrx_bearing_t *h, int64_t now) {
    if (!h->cfg.link_enabled) return;
    link_pair_t pairs[256];
    int np = 0;
    for (int32_t ni = 0; ni < h->cfg.max_sources; ni++) {
        bb_source_t *n = &h->sources[ni];
        if (!n->used || n->link != BTRX_BEARING_LINK_NONE || n->link_closed || n->superseded) continue;
        if (n->reports_in < 1) continue;
        int64_t nf = heard_first(n);
        double age = (now - nf) / 1e6;
        if (age < 4.0 || age > h->cfg.link_open_s) continue;
        for (int32_t pi = 0; pi < h->cfg.max_sources; pi++) {
            if (pi == ni) continue;
            bb_source_t *p = &h->sources[pi];
            if (!p->used || p->superseded) continue;
            if (!(p->first_us < n->first_us)) continue;
            int64_t pl = heard_last(p);
            float gap = (float)((nf - pl) / 1e6);
            if (!(gap > 0)) continue;
            float max_gap = h->cfg.link_gap_s;
            if (p->iv_n >= 2) {
                float g2 = h->cfg.link_gap_intervals * p->iv_avg;
                if (g2 > max_gap) max_gap = g2;
            }
            if (max_gap > h->cfg.link_gap_max_s) max_gap = h->cfg.link_gap_max_s;
            if (gap > max_gap) continue;
            if (compat(p, n) != 1) continue;
            float s_rssi = 0.5f;
            if (p->rssi_n > 0 && n->rssi_n > 0)
                s_rssi = lin_score(fabsf(p->rssi_avg - n->rssi_avg), 3.0f, 12.0f);
            float s_rate = 0.5f;
            if (p->iv_n >= 2 && n->iv_n >= 2) s_rate = rate_score(p->iv_avg, n->iv_avg);
            float score = 0.45f * (1.0f - gap / max_gap) + 0.35f * s_rssi + 0.20f * s_rate;
            if (p->fp_known && n->fp_known && p->fp_hash == n->fp_hash) score += 0.10f;
            if (n->pod_linked) score += 0.15f;
            int name_match = bb_name_rel(p, n) == BB_NAME_MATCH;
            if (name_match) score += 0.15f;
            if (score > 1) score = 1;
            if (score < h->cfg.link_min_score) continue;
            if (np < (int)(sizeof pairs / sizeof pairs[0])) {
                pairs[np].p = pi; pairs[np].n = ni; pairs[np].score = score;
                pairs[np].gap = gap; pairs[np].drssi = (p->rssi_n && n->rssi_n)
                        ? fabsf(p->rssi_avg - n->rssi_avg) : NAN;
                pairs[np].rate = (p->iv_n >= 2 && n->iv_n >= 2 && p->iv_avg > 0)
                        ? (n->iv_avg > p->iv_avg ? n->iv_avg / p->iv_avg : p->iv_avg / n->iv_avg) : NAN;
                pairs[np].name_match = (uint8_t)name_match;
                np++;
            }
        }
    }
    /* sort by score descending */
    for (int i = 1; i < np; i++)
        for (int j = i; j > 0 && pairs[j].score > pairs[j - 1].score; j--) {
            link_pair_t tmp = pairs[j]; pairs[j] = pairs[j - 1]; pairs[j - 1] = tmp;
        }
    bool used_n[BTRX_BEARING_MAX_SOURCES] = { false };
    bool used_p[BTRX_BEARING_MAX_SOURCES] = { false };
    for (int i = 0; i < np; i++) {
        int32_t pi = pairs[i].p, ni = pairs[i].n;
        if (used_n[ni] || used_p[pi]) continue;
        used_n[ni] = used_p[pi] = true;
        bb_source_t *p = &h->sources[pi];
        bb_source_t *n = &h->sources[ni];
        ensure_numbered(h, p, now);
        n->link = BTRX_BEARING_LINK_TENTATIVE;
        n->link_slot = pi;
        n->link_key = p->key;
        n->link_prior = pairs[i].score;
        n->link_conf = 0.5f * pairs[i].score;
        n->link_t = now;
        n->link_reports0 = n->reports_in;
        n->pre_flags = n->flags & (BTRX_BEARING_SRC_MUTED | BTRX_BEARING_SRC_IGNORED);
        n->pre_colour = n->colour;
        n->pre_instance = n->instance;
        n->logical = p->logical;
        n->instance = p->instance;
        n->inst_make = p->inst_make; n->inst_kind = p->inst_kind; n->inst_model = p->inst_model;
        n->colour = p->colour;
        n->flags = (n->flags & ~(BTRX_BEARING_SRC_MUTED | BTRX_BEARING_SRC_IGNORED))
                | (p->flags & (BTRX_BEARING_SRC_MUTED | BTRX_BEARING_SRC_IGNORED));
        p->superseded = true;
        h->stats.links_tentative++;
        char name[BTRX_BEARING_NAME_MAX], sold[8], snew[8];
        bb_ident_name(n, name, sizeof name);
        btrx_bearing_short_id(p->key, sold);
        btrx_bearing_short_id(n->key, snew);
        bb_log(h, 1, "BBLINK tentative L=%u %s old=%s new=%s score=%.2f gap=%.1fs drssi=%.1f rate=%.2f name=%s",
                n->logical, name, sold, snew, pairs[i].score, pairs[i].gap,
                isfinite(pairs[i].drssi) ? pairs[i].drssi : 0.0,
                isfinite(pairs[i].rate) ? pairs[i].rate : 0.0,
                pairs[i].name_match ? "match" : "none");
        h->force_publish = true;
    }
}

static void apply_adv_memory(btrx_bearing_t *h, int64_t now) {
    for (int32_t i = 0; i < BB_ADV_MEMORY; i++) {
        if (!h->adv[i].used) continue;
        if (now - h->adv[i].t_us > 120000000LL) { h->adv[i].used = false; continue; }
        for (int32_t s = 0; s < h->cfg.max_sources; s++) {
            if (!source_matches_adv(h, &h->sources[s], h->adv[i].key, h->adv[i].skey, h->adv[i].src_id))
                continue;
            apply_ident_to_source(h, &h->sources[s], &h->adv[i].id, h->adv[i].addr_type,
                    h->adv[i].t_us, h->adv[i].fp_hash, true);
            bb_name_keep(&h->sources[s].name_len, &h->sources[s].name_flags, h->sources[s].name,
                    h->adv[i].name_len, h->adv[i].name_flags, h->adv[i].name);
            h->stats.adverts_matched++;
            h->adv[i].used = false;
            h->force_publish = true;
            break;
        }
    }
}

void bb_ident_tick(btrx_bearing_t *h, int64_t now_us) {
    if (!h || h->is_fine) return;
    apply_adv_memory(h, now_us);
    for (int32_t i = 0; i < h->cfg.max_sources; i++)
        if (h->sources[i].used) number_source(h, &h->sources[i], now_us);
    maintain_links(h, now_us);
    open_links(h, now_us);
}
