/* Best estimate and confidence ellipse (section 2.7). */
#include <math.h>
#include <string.h>
#include "bb_internal.h"

#define BB_EST_HYST_NATS 1.5f
#define BB_EST_BLEND_LO 0.15f
#define BB_EST_BLEND_HI 0.30f

/* Flood fill of cells with p > thr connected to `seed`, not already in `mask`.
 * Marks them with `label`; returns mass, and sums for the mean and covariance. */
static double flood(btrx_bearing_t *h, const float *e, float emax, int32_t seed, uint8_t label,
        double *sx, double *sy, double *sxx, double *syy, double *sxy) {
    int32_t W = h->cfg.grid_cells;
    const float thr = logf(0.01f);
    int32_t *st = h->scr_stack;
    uint8_t *mask = h->scr_mask;
    int32_t top = 0;
    st[top++] = seed;
    mask[seed] = label;
    double mass = 0;
    *sx = *sy = *sxx = *syy = *sxy = 0;
    while (top > 0) {
        int32_t c = st[--top];
        int32_t row = c / W, col = c % W;
        double p = exp((double)(e[c] - emax));
        double x = col + 0.5, y = (W - 1 - row) + 0.5;   /* cells, east and north */
        mass += p; *sx += p * x; *sy += p * y; *sxx += p * x * x; *syy += p * y * y; *sxy += p * x * y;
        const int32_t nb[4] = { c - 1, c + 1, c - W, c + W };
        const bool ok[4] = { col > 0, col < W - 1, row > 0, row < W - 1 };
        for (int k = 0; k < 4; k++) {
            if (!ok[k]) continue;
            int32_t q = nb[k];
            if (mask[q] || e[q] - emax <= thr) continue;
            mask[q] = label;
            st[top++] = q;
        }
    }
    return mass;
}

void bb_estimate(btrx_bearing_t *h, const bb_source_t *s, const float *e, float eff, float yaw_span, float baseline,
        btrx_bearing_estimate_t *out) {
    int32_t W = h->cfg.grid_cells, N = W * W;
    float cell = h->cfg.cell_m;
    memset(out, 0, sizeof *out);
    out->second_lat_deg = out->second_lon_deg = NAN;
    int32_t arg = 0;
    float emax = e[0];
    for (int32_t c = 1; c < N; c++) if (e[c] > emax) { emax = e[c]; arg = c; }
    if (!(emax > 0)) return;
    memset(h->scr_mask, 0, (size_t)N);
    double total = 0;
    for (int32_t c = 0; c < N; c++) total += exp((double)(e[c] - emax));

    /* Peak-switch hysteresis: if the previous published estimate lies in a connected lobe
     * whose peak is within BB_EST_HYST_NATS of the global max, hold that lobe as primary
     * instead of flipping on noise. */
    int32_t seed = arg;
    const float thr = logf(0.01f);
    if (s && s->est_have && h->have_anchor) {
        double pe, pn;
        bb_local(h, s->est_lat, s->est_lon, &pe, &pn);
        double west = h->vtx0 * BB_TILE * (double)cell, south = h->vty0 * BB_TILE * (double)cell;
        int32_t pc = (int32_t)floor((pe - west) / cell);
        int32_t pr = W - 1 - (int32_t)floor((pn - south) / cell);
        if (pc >= 0 && pc < W && pr >= 0 && pr < W) {
            int32_t pcell = pr * W + pc;
            if (e[pcell] - emax > thr) {
                /* Flood from previous cell to check if it is a separate competitive lobe. */
                double dummy;
                (void)flood(h, e, emax, pcell, 3, &dummy, &dummy, &dummy, &dummy, &dummy);
                if (h->scr_mask[arg] != 3) {
                    int32_t pbest = pcell;
                    for (int32_t c = 0; c < N; c++)
                        if (h->scr_mask[c] == 3 && e[c] > e[pbest]) pbest = c;
                    if (emax - e[pbest] <= BB_EST_HYST_NATS) seed = pbest;
                }
                memset(h->scr_mask, 0, (size_t)N);
            }
        }
    }

    double sx, sy, sxx, syy, sxy;
    double m1 = flood(h, e, emax, seed, 1, &sx, &sy, &sxx, &syy, &sxy);

    /* Second peak: the strongest cell outside the primary region. */
    int32_t arg2 = -1;
    for (int32_t c = 0; c < N; c++)
        if (!h->scr_mask[c] && e[c] - emax > thr && (arg2 < 0 || e[c] > e[arg2])) arg2 = c;
    double m2 = 0, sx2 = 0, sy2 = 0, sxx2 = 0, syy2 = 0, sxy2 = 0;
    if (arg2 >= 0) {
        m2 = flood(h, e, emax, arg2, 2, &sx2, &sy2, &sxx2, &syy2, &sxy2);
        out->second_mass = (float)(m2 / total);
        double e2 = (h->vtx0 * BB_TILE) * (double)cell + sx2 / m2 * cell;
        double n2 = (h->vty0 * BB_TILE) * (double)cell + sy2 / m2 * cell;
        bb_latlon(h, e2, n2, &out->second_lat_deg, &out->second_lon_deg);
        out->ambiguous = out->second_mass >= h->cfg.second_peak_mass;
    }

    /* Smooth multi-lobe credible region: when a competing lobe holds >= 15% of posterior
     * mass, smoothly blend it into the reported mean & covariance (full blend by 30%) so
     * the locus starts broad and tightens smoothly instead of jumping between lobes. */
    double bm = m1, bsx = sx, bsy = sy, bsxx = sxx, bsyy = syy, bsxy = sxy;
    if (arg2 >= 0 && out->second_mass > BB_EST_BLEND_LO) {
        double alpha = (out->second_mass - BB_EST_BLEND_LO) / (BB_EST_BLEND_HI - BB_EST_BLEND_LO);
        if (alpha > 1.0) alpha = 1.0;
        bm += alpha * m2;
        bsx += alpha * sx2; bsy += alpha * sy2;
        bsxx += alpha * sxx2; bsyy += alpha * syy2; bsxy += alpha * sxy2;
    }

    double mx = bsx / bm, my = bsy / bm;
    double cxx = bsxx / bm - mx * mx, cyy = bsyy / bm - my * my, cxy = bsxy / bm - mx * my;
    /* cells -> metres, plus a cell's own variance */
    cxx = (cxx + 1.0 / 12.0) * cell * cell;
    cyy = (cyy + 1.0 / 12.0) * cell * cell;
    cxy = cxy * cell * cell;
    double tr = cxx + cyy, det = cxx * cyy - cxy * cxy;
    double disc = sqrt(fmax(0.0, tr * tr / 4 - det));
    double l1 = tr / 2 + disc, l2 = tr / 2 - disc;
    if (l2 < 0) l2 = 0;
    double ang = 0.5 * atan2(2 * cxy, cxx - cyy);      /* from east, counter-clockwise */
    double e_m = (h->vtx0 * BB_TILE) * (double)cell + mx * cell;
    double n_m = (h->vty0 * BB_TILE) * (double)cell + my * cell;
    bb_latlon(h, e_m, n_m, &out->lat_deg, &out->lon_deg);
    out->axis_major_1s_m = (float)sqrt(l1);
    out->axis_minor_1s_m = (float)sqrt(l2);
    out->axis_major_deg = bb_wrap360((float)(90.0 - ang / BB_DEG));
    if (out->axis_major_deg >= 180.0f) out->axis_major_deg -= 180.0f;
    out->valid = eff >= (float)h->cfg.est_min_reports
        && (yaw_span >= h->cfg.est_min_yaw_span_deg || baseline >= h->cfg.est_min_baseline_m)
        && 2.0f * out->axis_major_1s_m <= h->cfg.est_max_axis_2s_m;
}
