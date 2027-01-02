package org.ncssar.rid2caltopo.video

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Point
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import java.nio.ByteBuffer
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import org.ncssar.rid2caltopo.btrx.BtrxDeviceClue
import org.ncssar.rid2caltopo.btrx.BtrxCategory
import org.ncssar.rid2caltopo.btrx.BtrxRc34
import org.ncssar.rid2caltopo.btrx.BtrxRc35
import org.ncssar.rid2caltopo.btrx.BtrxRc39Display
import org.ncssar.rid2caltopo.btrx.BtrxRc477
import org.ncssar.rid2caltopo.btrx.BtrxBearingDisplay
import org.ncssar.rid2caltopo.btrx.BtrxBearingDrawMode
import org.ncssar.rid2caltopo.btrx.BtrxBearingSnapshot
import org.ncssar.rid2caltopo.btrx.BtrxBearingView
import org.ncssar.rid2caltopo.btrx.BtrxStaleness
import org.ncssar.rid2caltopo.btrx.BtrxLabelLayout
import org.ncssar.rid2caltopo.btrx.BtrxBearingSource
import org.ncssar.rid2caltopo.btrx.BtrxBearingText
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Overlay

/**
 * BTRX bearing layer on the osmdroid map (docs/btrx/BEARING-LAYER-spec.md sections 5,
 * 5.1, 5.2): the library's composite raster on the snapshot bounds, then per unmuted
 * source the latest-ray outline (stroke only, fading over 5 s; dashed mirror), the
 * estimate with its 1 sigma / 2 sigma ellipses, and the label. One overlay draws all of
 * it from the current snapshot (no per-frame allocation besides the bitmap swap).
 *
 * Taps: only [onSingleTapConfirmed] (after the double-tap timeout); double taps, scroll,
 * fling and pinch are not overridden. It sits below the Marker overlays (drone, waypoint,
 * clue) and above the assignment Polygon/Polyline overlays and the MapEventsOverlay, and
 * also declines when a visible Marker is hit. It consumes the tap only when a source has
 * shading there (muted included), or a pinned-source marker is hit.
 *
 * Nov 16 (watch test): the fine raster (2.5 m cells) over the coarse one; wedges as long as
 * the RSSI range says, both lobes alike when ambiguous; labels inside the shading; a
 * distinct marker for a pinned source (tap: inspect card); for the focused source its
 * strength trail along the flight path and a "strongest here" marker.
 *
 * Nov 20 (back-deck test, 40 devices at takeoff): focus by class or maker dims or hides the
 * rest; estimates wider than the Developer Tools limit and labels of thin sources are not
 * drawn; labels are placed around their anchor so they overlap neither each other nor the
 * drone labels (the previous frame's boxes, [DroneLabelScreenRects]); a label with no free
 * spot is left out.
 */
class BtrxBearingMapOverlay(
    private val density: Float,
    private val sourcesAt: (lat: Double, lon: Double, radiusM: Float) -> List<BtrxBearingSource>,
    private val onSourcesTapped: (keys: List<Long>, x: Float, y: Float) -> Unit,
    private val onPinnedTapped: (key: Long) -> Unit = {},
) : Overlay() {
    @Volatile var tapsEnabled = true
    /** Developer Tools thresholds (hide wide estimates, thin labels). */
    @Volatile var display = BtrxBearingDisplay()
    @Volatile var searcher = org.ncssar.rid2caltopo.btrx.BtrxSearcherUiState()
    private val labelItems = ArrayList<BtrxLabelLayout.Item>()
    private val labelMeta = HashMap<Long, LabelMeta>()
    private val ellipseLabels = ArrayList<LabelMeta>()
    private val labelHits = BtrxRc39Display.LabelHits()
    /** Display-only smoothing of the drawn estimate marker, its ellipses and its label. */
    private val displaySmoother = org.ncssar.rid2caltopo.btrx.BtrxDisplaySmoother()

    /** Source key of the topmost label box at this screen point, or null. */
    fun labelHitAt(x: Float, y: Float): Long? = labelHits.hit(x, y)
    private var snapshot: BtrxBearingSnapshot? = null
    private var bitmap: Bitmap? = null
    private var fineBitmap: Bitmap? = null
    private val matrix = Matrix()
    private val src = FloatArray(8)
    private val dst = FloatArray(8)
    private val pt = Point()
    private val path = Path()
    private val rasterPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val rayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * density }
    private val mirrorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.5f * density
        pathEffect = DashPathEffect(floatArrayOf(6f * density, 5f * density), 0f)
    }
    private val ellipsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * density }
    private val searchFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val searchStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * density }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val leaderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f * density }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.25f * density; color = 0xCC6B4A12.toInt()
    }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.2f * density; color = 0xFF000000.toInt()
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val glyphFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0xFF000000.toInt() }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f * density; color = 0xCCFFFFFF.toInt() }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = LABEL_TEXT_DP * density; color = 0xFF000000.toInt() }
    private val labelBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xD9FFFFFF.toInt() }
    private val pinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f * density }
    private val pinFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val starPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f * density; color = 0xFFD50000.toInt() }
    private val lastHeardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * density }

    /** Main thread: show [snap] with its prebuilt [bmp] and [fineBmp] (built off the main thread by [bitmapOf]). */
    fun show(snap: BtrxBearingSnapshot?, bmp: Bitmap?, fineBmp: Bitmap? = null) {
        snapshot = snap
        bitmap = bmp
        fineBitmap = fineBmp
    }

    private fun drawRaster(c: Canvas, proj: org.osmdroid.views.Projection, bmp: Bitmap, n: Double, s: Double, e: Double, w: Double) {
        // Corners by projection (handles map rotation): NW, NE, SE, SW.
        val corners = arrayOf(n to w, n to e, s to e, s to w)
        corners.forEachIndexed { i, (lat, lon) ->
            proj.toPixels(GeoPoint(lat, lon), pt)
            dst[2 * i] = pt.x.toFloat(); dst[2 * i + 1] = pt.y.toFloat()
        }
        val bw = bmp.width.toFloat(); val bh = bmp.height.toFloat()
        src[0] = 0f; src[1] = 0f; src[2] = bw; src[3] = 0f; src[4] = bw; src[5] = bh; src[6] = 0f; src[7] = bh
        matrix.setPolyToPoly(src, 0, dst, 0, 4)
        c.drawBitmap(bmp, matrix, rasterPaint)
    }

    /** True while a latest-ray outline is still fading (the map redraws it a few times a second). */
    fun hasFadingRay(nowUs: Long): Boolean = snapshot?.let { snap ->
        val follow = BtrxRc34.muteFollowKeys(snap.sources, snap.tUs, snap.focusKey)
        snap.sources.any { s ->
            s.key !in follow &&
                !BtrxRc34.appRequestedMute(s.muted, steerBit5 = false, muteTableFull = false, s.srcId).hidden &&
                s.latestRay?.let { BtrxRc34.rayStyle(BtrxRc34.ageMs(nowUs, it.tUs)) != BtrxRc34.RayStyle.DROPPED } == true
        }
    } == true

    override fun draw(c: Canvas, mapView: MapView, shadow: Boolean) {
        if (shadow) return
        val proj = mapView.projection
        drawAccuracyRings(c, proj)
        labelHits.clear()
        val snap = snapshot ?: return
        bitmap?.let { drawRaster(c, proj, it, snap.north, snap.south, snap.east, snap.west) }
        val fine = snap.fine
        fineBitmap?.let { if (fine != null) drawRaster(c, proj, it, fine.north, fine.south, fine.east, fine.west) }
        val nowUs = SystemClock.elapsedRealtimeNanos() / 1000L
        if (BtrxRc39Display.showFocusTrail && snap.focusKey != 0L) drawTrail(c, proj, snap)
        val d = display
        val follow = BtrxRc34.muteFollowKeys(snap.sources, snap.tUs, snap.focusKey)
        val ignoring = BtrxRc35.mapCueMode == BtrxRc35.ListenMode.IGNORE
        labelItems.clear(); labelMeta.clear(); ellipseLabels.clear()
        val shownName = HashMap<Long, String>(snap.sources.size)
        val shownCategory = HashMap<Long, String>(snap.sources.size)
        val bearing = org.ncssar.rid2caltopo.btrx.BtrxManager.bearing
        for (s in snap.sources) {
            val info = bearing.deviceInfoFor(s, snap.sources)
            shownCategory[s.key] = BtrxRc477.categoryOf(s, info)
            shownName[s.key] = BtrxRc477.labelName(s, info)
        }
        val ellipses = ArrayList<Pair<BtrxBearingSource, BtrxRc35.SearchEllipse>>()
        displaySmoother.retain(snap.sources.mapTo(HashSet()) { it.key })
        for (s in snap.sources) {
            val mode = BtrxBearingView.drawMode(s, snap)
            if (ignoring || mode == BtrxBearingDrawMode.HIDDEN || s.key in follow) continue
            val tierView = searcher.byKey[s.key]
            if (searcher.enabled && tierView != null &&
                org.ncssar.rid2caltopo.btrx.BtrxTierStyle.hiddenFromMap(tierView.tier, searcher.showSearchers)
            ) continue
            if (mode == BtrxBearingDrawMode.LAST_HEARD) {
                drawLastHeard(c, proj, s, snap, shownName[s.key] ?: s.uiName, shownCategory[s.key] ?: org.ncssar.rid2caltopo.btrx.BtrxCategory.UNKNOWN)
                continue
            }
            val dim = mode == BtrxBearingDrawMode.DIM
            // Nov 23: not heard for 25 s fades out by 60 s (the engine fades the shading alike).
            val presence = BtrxStaleness.presence(s, snap.tUs)
            haloPaint.alpha = (0xCC * presence).toInt()
            val color = 0xFF000000.toInt() or s.rgb
            s.latestRay?.takeIf { BtrxRc39Display.showBearingRays }?.let { ray ->
                val age = nowUs - ray.tUs
                val style = BtrxRc34.rayStyle(BtrxRc34.ageMs(snap.tUs, ray.tUs))
                if (style != BtrxRc34.RayStyle.DROPPED && age >= 0) {
                    val grey = style == BtrxRc34.RayStyle.GREY
                    val a = ((if (dim || grey) 90 else 255) * presence).toInt().coerceIn(0, 255)
                    rayPaint.color = color; rayPaint.alpha = a
                    proj.toPixels(GeoPoint(ray.apexLat, ray.apexLon), pt)
                    val ax = pt.x.toFloat(); val ay = pt.y.toFloat()
                    path.reset()
                    for (b in floatArrayOf(ray.centreTrueDeg - ray.halfWidthDeg, ray.centreTrueDeg, ray.centreTrueDeg + ray.halfWidthDeg)) {
                        val end = destination(ray.apexLat, ray.apexLon, b.toDouble(), ray.lengthM.toDouble())
                        proj.toPixels(end, pt)
                        path.moveTo(ax, ay); path.lineTo(pt.x.toFloat(), pt.y.toFloat())
                    }
                    c.drawPath(path, rayPaint)
                    ray.mirrorTrueDeg?.let { m ->
                        if (ray.ambiguous) {
                            // Front and back about equally likely: the same full wedge both ways.
                            path.reset()
                            for (b in floatArrayOf(m - ray.halfWidthDeg, m, m + ray.halfWidthDeg)) {
                                val end = destination(ray.apexLat, ray.apexLon, b.toDouble(), ray.lengthM.toDouble())
                                proj.toPixels(end, pt)
                                path.moveTo(ax, ay); path.lineTo(pt.x.toFloat(), pt.y.toFloat())
                            }
                            c.drawPath(path, rayPaint)
                        } else {
                            mirrorPaint.color = color; mirrorPaint.alpha = a
                            val end = destination(ray.apexLat, ray.apexLon, m.toDouble(), ray.lengthM.toDouble())
                            proj.toPixels(end, pt)
                            c.drawLine(ax, ay, pt.x.toFloat(), pt.y.toFloat(), mirrorPaint)
                        }
                    }
                }
            }
            val focused = BtrxBearingView.keyFocused(s, snap.focusKey)
            val trend = BtrxRc35.mapTrends[s.srcId] ?: BtrxRc35.Trend.UNKNOWN
            val name = shownName[s.key] ?: s.uiName
            val category = shownCategory[s.key] ?: BtrxCategory.UNKNOWN
            val search = BtrxRc35.searchEllipse(s, snap.tUs, trend, focused, show = true, name = name)
            if (search != null) ellipses += s to search
            val rawEst = s.estimate?.takeIf { BtrxBearingView.estimateShown(s, d, snap.focusKey) }
            // Draw the marker, its ellipses and its label at the smoothed point. The source's own
            // estimate (solver, clue coordinates) is untouched.
            val est = rawEst?.let { e ->
                val p = displaySmoother.position(s.key, e.lat, e.lon, snap.tUs)
                if (p.lat == e.lat && p.lon == e.lon) e else e.copy(lat = p.lat, lon = p.lon)
            }
            if (est != null) {
                for (k in 1..2) {
                    ellipsePath(proj, est.lat, est.lon, k * est.axisMajor1sM, k * est.axisMinor1sM, est.axisMajorDeg)
                    c.drawPath(path, haloPaint)
                    ellipsePaint.color = color; ellipsePaint.alpha = ((if (k == 1) 255 else 170) * (if (dim) 1 else 3) / 3 * presence).toInt()
                    c.drawPath(path, ellipsePaint)
                }
                proj.toPixels(GeoPoint(est.lat, est.lon), pt)
                if (s.pinned) drawPin(c, pt.x.toFloat(), pt.y.toFloat(), color, dim, presence)
                else {
                    dotPaint.color = color; dotPaint.alpha = (255 * presence).toInt()
                    c.drawCircle(pt.x.toFloat(), pt.y.toFloat(), 4f * density, haloPaint)
                    c.drawCircle(pt.x.toFloat(), pt.y.toFloat(), 4f * density, dotPaint)
                }
            }
            // Own aircraft and own-suspect sources never get a map label (RC-30).
            // Ellipse-only labels stay capped at the focused source plus the three smallest.
            val wantLabel = !s.ownSuspect && !dim && (focused || presence >= 0.5f) && BtrxBearingView.labelShown(s, d, snap.focusKey)
            if (!wantLabel) continue
            val anchor = when {
                est != null -> est.lat to est.lon
                search != null -> search.lat to search.lon
                s.labelLat != null && s.labelLon != null -> s.labelLat to s.labelLon
                s.latestRay != null -> {
                    val end = destination(s.latestRay.apexLat, s.latestRay.apexLon, s.latestRay.centreTrueDeg.toDouble(), s.latestRay.lengthM.toDouble() * 0.6)
                    end.latitude to end.longitude
                }
                else -> null
            } ?: continue
            proj.toPixels(GeoPoint(anchor.first, anchor.second), pt)
            val meta = LabelMeta(
                s.key, BtrxRc477.mapLabelText(name, s.lastRssiDbm, trend), category, s.rgb,
                pt.x.toFloat(), pt.y.toFloat(), BtrxBearingView.labelPriority(s, snap, category), focused,
                estimate = est != null, ellipseOnly = est == null && search != null, plusMinus2sM = est?.plusMinus2sM ?: Float.NaN,
            )
            if (meta.ellipseOnly) ellipseLabels += meta else addLabel(meta)
        }
        val labelKeys = if (searcher.enabled) {
            org.ncssar.rid2caltopo.btrx.BtrxTierStyle.ellipseLabelKeys(
                ellipses.map { (s, ell) ->
                    val view = searcher.byKey[s.key]
                    org.ncssar.rid2caltopo.btrx.BtrxTierStyle.Candidate(
                        s.key,
                        view?.tier ?: org.ncssar.rid2caltopo.btrx.BtrxSearcherClassifier.Tier.T1_PRIORITY,
                        true,
                        ell.majorM * ell.minorM,
                        BtrxBearingView.keyFocused(s, snap.focusKey),
                    )
                },
                searcher.showSearchers,
            )
        } else {
            ellipses
                .filter { (s, _) -> !BtrxBearingView.keyFocused(s, snap.focusKey) }
                .sortedBy { (_, ell) -> ell.majorM * ell.minorM }
                .take(3)
                .map { it.first.key }
                .toSet()
        }
        for (meta in ellipseLabels) {
            if (meta.focused || meta.key in labelKeys) addLabel(meta)
        }
        for ((s, ell) in ellipses) {
            val focused = BtrxBearingView.keyFocused(s, snap.focusKey)
            val dim = BtrxBearingView.drawMode(s, snap) == BtrxBearingDrawMode.DIM
            val ageS = BtrxStaleness.ageS(snap.tUs, s.lastHeardUs)
            drawSearchEllipse(c, proj, ell, thin = !focused, key = s.key, dim = dim, ageS = ageS)
        }
        haloPaint.alpha = 0xCC
        val obstacles = ArrayList<BtrxLabelLayout.Box>(DroneLabelScreenRects.recent())
        // "Strongest here": loudest source heard in the last 5 s, not a stale focus.
        if (!ignoring && BtrxRc39Display.showStrongestHere) BtrxRc34.strongestSource(snap.sources, snap.tUs)?.let { f ->
            if (f.key in follow) return@let
            if (BtrxBearingView.drawMode(f, snap) == BtrxBearingDrawMode.LAST_HEARD) return@let
            val lat = f.strongestLat ?: return@let
            val lon = f.strongestLon ?: return@let
            proj.toPixels(GeoPoint(lat, lon), pt)
            val x = pt.x.toFloat(); val y = pt.y.toFloat(); val r = 9f * density
            c.drawLine(x - r, y - r, x + r, y + r, haloPaint); c.drawLine(x - r, y + r, x + r, y - r, haloPaint)
            c.drawLine(x - r, y - r, x + r, y + r, starPaint); c.drawLine(x - r, y + r, x + r, y - r, starPaint)
            val text = BtrxBearingText.STRONGEST_HERE + (f.maxRssiDbm?.let { " $it dBm" } ?: "")
            drawLabel(c, text, x + r + 4f * density, y + 4f * density)
            val pad = 3f * density
            obstacles += BtrxLabelLayout.Box(x + r + 4f * density - pad, y + 4f * density - labelPaint.textSize - pad / 2,
                x + r + 4f * density + labelPaint.measureText(text) + pad, y + 4f * density + pad)
        }
        // Labels last, one style, placed clear of each other and of the drone labels.
        val placed = BtrxLabelLayout.place(labelItems, obstacles, 8f * density, 2f * density)
        for ((id, p) in placed) {
            val meta = labelMeta[id] ?: continue
            val distanceDp = p.box.distance(meta.anchorX, meta.anchorY) / density
            val lead = when {
                meta.estimate -> BtrxRc477.estimateLeader(meta.plusMinus2sM, distanceDp)
                meta.ellipseOnly -> BtrxRc477.ellipseLeader(distanceDp)
                else -> false
            }
            if (lead) drawLeader(c, p.box, meta.anchorX, meta.anchorY, meta.rgb)
            drawMapLabel(c, meta.text, meta.category, p.box)
            labelHits.add(id, p.box.left, p.box.top, p.box.right, p.box.bottom)
        }
    }

    /** In-session clue accuracy rings. Not persisted and not uploaded as a CalTopo shape. */
    private fun drawAccuracyRings(c: Canvas, proj: org.osmdroid.views.Projection) {
        val rings = BtrxDeviceClue.rings()
        if (rings.isEmpty()) return
        for (ring in rings) {
            ellipsePath(proj, ring.lat, ring.lon, ring.radiusM.toFloat(), ring.radiusM.toFloat(), 0f)
            c.drawPath(path, ringPaint)
        }
    }

    /** Hollow ring at the strongest point. No ray and no change to the shading. */
    private fun drawLastHeard(
        c: Canvas,
        proj: org.osmdroid.views.Projection,
        s: BtrxBearingSource,
        snap: BtrxBearingSnapshot,
        name: String,
        category: String,
    ) {
        val (lat, lon) = BtrxBearingView.lastHeardPoint(s) ?: return
        proj.toPixels(GeoPoint(lat, lon), pt)
        val x = pt.x.toFloat(); val y = pt.y.toFloat()
        val rgb = s.rgb
        lastHeardPaint.color = android.graphics.Color.argb(153, (rgb shr 16) and 0xFF, (rgb shr 8) and 0xFF, rgb and 0xFF)
        c.drawCircle(x, y, 14f * density, lastHeardPaint)
        if (!s.ownSuspect) {
            val text = BtrxBearingView.lastHeardLabel(s, snap.tUs, name)
            addLabel(LabelMeta(
                s.key, text, category, s.rgb, x, y, BtrxBearingView.labelPriority(s, snap, category),
                focused = true, estimate = false, ellipseOnly = false, plusMinus2sM = Float.NaN,
            ))
        }
    }

    /** A label to place. The box includes the category icon, as [drawMapLabel] draws it. */
    private fun addLabel(meta: LabelMeta) {
        val pad = 3f * density
        val icon = ICON_DP * density
        val gap = 2f * density
        val textW = labelPaint.measureText(meta.text)
        val height = maxOf(labelPaint.textSize, icon) + 1.5f * pad
        labelItems += BtrxLabelLayout.Item(meta.key, meta.anchorX, meta.anchorY, textW + icon + gap + 2 * pad, height, meta.priority)
        labelMeta[meta.key] = meta
    }

    /** Pinned source: a bold ring with a cross and a centre dot, distinct from the estimate dot. */
    private fun drawPin(c: Canvas, x: Float, y: Float, color: Int, dim: Boolean, presence: Float = 1f) {
        val r = PIN_RADIUS_DP * density
        c.drawCircle(x, y, r, haloPaint)
        pinPaint.color = color; pinPaint.alpha = ((if (dim) 120 else 255) * presence).toInt()
        c.drawCircle(x, y, r, pinPaint)
        c.drawLine(x - 1.6f * r, y, x - 0.5f * r, y, pinPaint); c.drawLine(x + 0.5f * r, y, x + 1.6f * r, y, pinPaint)
        c.drawLine(x, y - 1.6f * r, x, y - 0.5f * r, pinPaint); c.drawLine(x, y + 0.5f * r, x, y + 1.6f * r, pinPaint)
        pinFill.color = color; pinFill.alpha = ((if (dim) 120 else 255) * presence).toInt()
        c.drawCircle(x, y, 3f * density, pinFill)
    }

    /** Focused source: dots along the flight path, blue (weak) to red (strong). */
    private fun drawTrail(c: Canvas, proj: org.osmdroid.views.Projection, snap: BtrxBearingSnapshot) {
        val t = snap.trail
        if (t.isEmpty()) return
        val lo = t.minOf { it.rssiDbm }; val hi = t.maxOf { it.rssiDbm }
        val span = (hi - lo).coerceAtLeast(1)
        for (p in t) {
            proj.toPixels(GeoPoint(p.lat, p.lon), pt)
            val f = (p.rssiDbm - lo).toFloat() / span
            trailPaint.color = android.graphics.Color.argb(230, (255 * f).toInt(), (60 * (1 - f)).toInt(), (255 * (1 - f)).toInt())
            c.drawCircle(pt.x.toFloat(), pt.y.toFloat(), (2.5f + 2.5f * f) * density, trailPaint)
        }
    }

    private fun drawLabel(c: Canvas, text: String, x: Float, y: Float) {
        val w = labelPaint.measureText(text)
        val pad = 3f * density
        c.drawRoundRect(x - pad, y - labelPaint.textSize - pad / 2, x + w + pad, y + pad, pad, pad, labelBg)
        c.drawText(text, x, y, labelPaint)
    }

    /** Filled search ellipse. Unfocused strokes are 1.5 dp and more transparent. The name is a map label. */
    private fun drawSearchEllipse(
        c: Canvas,
        proj: org.osmdroid.views.Projection,
        ell: BtrxRc35.SearchEllipse,
        thin: Boolean,
        key: Long = 0L,
        dim: Boolean = false,
        ageS: Float = 0f,
    ) {
        ellipsePath(proj, ell.lat, ell.lon, ell.majorM.toFloat(), ell.minorM.toFloat(), ell.axisDeg.toFloat())
        val view = searcher.byKey[key]
        val paint = if (searcher.enabled && view != null) {
            org.ncssar.rid2caltopo.btrx.BtrxTierStyle.paint(view.tier, ell.rgb, view.override)
        } else null
        val rgb = paint?.rgb ?: ell.rgb
        val winner = if (org.ncssar.rid2caltopo.core.CoreFlags.btrxProtocol) {
            org.ncssar.rid2caltopo.core.R2cNative.searchEllipseStyle(thin, ell.faint, dim, ageS)
        } else null
        val fillA = if (winner != null) {
            val base = paint?.fillAlpha?.div(255f) ?: winner.fillAlpha / (winner.dimMul * winner.presence).coerceAtLeast(1e-6f)
            (base * winner.dimMul * winner.presence * 255f).toInt().coerceIn(0, 255)
        } else paint?.fillAlpha ?: when {
            thin && ell.faint -> 16
            thin -> 40
            ell.faint -> 28
            else -> 64
        }
        val strokeA = if (winner != null) {
            val base = paint?.strokeAlpha?.div(255f) ?: winner.strokeAlpha / (winner.dimMul * winner.presence).coerceAtLeast(1e-6f)
            (base * winner.dimMul * winner.presence * 255f).toInt().coerceIn(0, 255)
        } else paint?.strokeAlpha ?: when {
            thin && ell.faint -> 48
            thin -> 120
            ell.faint -> 80
            else -> 210
        }
        val previous = searchStroke.strokeWidth
        searchStroke.strokeWidth = (paint?.strokeWidthDp ?: winner?.strokeWidth ?: if (thin) 1.5f else 2.5f) * density
        if (paint?.dashed == true) searchStroke.pathEffect = DashPathEffect(floatArrayOf(4f * density, 4f * density), 0f)
        else searchStroke.pathEffect = null
        searchFill.color = android.graphics.Color.argb(fillA, (rgb shr 16) and 0xFF, (rgb shr 8) and 0xFF, rgb and 0xFF)
        searchStroke.color = android.graphics.Color.argb(strokeA, (rgb shr 16) and 0xFF, (rgb shr 8) and 0xFF, rgb and 0xFF)
        c.drawPath(path, searchFill)
        c.drawPath(path, searchStroke)
        searchStroke.strokeWidth = previous
    }

    /** Fine line from the nearest point of the label box to the anchor. Source colour, 60 percent alpha. */
    private fun drawLeader(c: Canvas, box: BtrxLabelLayout.Box, ax: Float, ay: Float, rgb: Int) {
        val (nx, ny) = box.nearest(ax, ay)
        leaderPaint.color = android.graphics.Color.argb(153, (rgb shr 16) and 0xFF, (rgb shr 8) and 0xFF, rgb and 0xFF)
        c.drawLine(nx, ny, ax, ay, leaderPaint)
    }

    /** Dark text on a light box, amber when the category is a priority one, with a category glyph the size of the label text. */
    private fun drawMapLabel(c: Canvas, text: String, category: String, box: BtrxLabelLayout.Box) {
        val pad = 3f * density
        val icon = ICON_DP * density
        val gap = 2f * density
        labelBg.color = BtrxRc477.labelBackground(category)
        c.drawRoundRect(box.left, box.top, box.right, box.bottom, pad, pad, labelBg)
        drawGlyph(c, BtrxRc477.iconKey(category), box.left + pad, box.top + (box.bottom - box.top - icon) / 2f, icon)
        val fm = labelPaint.fontMetrics
        val textX = box.left + pad + icon + gap
        val textY = (box.top + box.bottom) / 2f - (fm.ascent + fm.descent) / 2f
        c.drawText(text, textX, textY, labelPaint)
    }

    /** Simple category glyph. Not a brand mark. Unknown is a question mark. */
    private fun drawGlyph(c: Canvas, icon: BtrxRc477.Icon, left: Float, top: Float, s: Float) {
        val cx = left + s / 2f
        when (icon) {
            BtrxRc477.Icon.PHONE -> c.drawRoundRect(RectF(left + s * 0.28f, top + s * 0.02f, left + s * 0.72f, top + s * 0.98f), s * 0.08f, s * 0.08f, glyphPaint)
            BtrxRc477.Icon.TABLET -> c.drawRoundRect(RectF(left + s * 0.08f, top + s * 0.18f, left + s * 0.92f, top + s * 0.82f), s * 0.06f, s * 0.06f, glyphPaint)
            BtrxRc477.Icon.WATCH -> {
                c.drawLine(cx, top + s * 0.02f, cx, top + s * 0.22f, glyphPaint)
                c.drawLine(cx, top + s * 0.78f, cx, top + s * 0.98f, glyphPaint)
                c.drawCircle(cx, top + s / 2f, s * 0.28f, glyphPaint)
            }
            BtrxRc477.Icon.HEARING -> c.drawArc(RectF(left + s * 0.12f, top + s * 0.05f, left + s * 0.95f, top + s * 0.95f), 40f, 280f, false, glyphPaint)
            BtrxRc477.Icon.EARPHONES -> {
                c.drawArc(RectF(left + s * 0.08f, top, left + s * 0.92f, top + s * 0.72f), 200f, 140f, false, glyphPaint)
                c.drawCircle(left + s * 0.22f, top + s * 0.62f, s * 0.12f, glyphFill)
                c.drawCircle(left + s * 0.78f, top + s * 0.62f, s * 0.12f, glyphFill)
            }
            BtrxRc477.Icon.UNKNOWN -> {
                val old = labelPaint.textSize
                labelPaint.textSize = s * 0.9f
                val w = labelPaint.measureText("?")
                val fm = labelPaint.fontMetrics
                c.drawText("?", left + (s - w) / 2f, top + s / 2f - (fm.ascent + fm.descent) / 2f, labelPaint)
                labelPaint.textSize = old
            }
        }
    }

    private fun ellipsePath(proj: org.osmdroid.views.Projection, lat: Double, lon: Double, a: Float, b: Float, majorDeg: Float) {
        path.reset()
        val th = Math.toRadians(majorDeg.toDouble())
        val mPerDegLat = 111_320.0
        val mPerDegLon = 111_320.0 * cos(Math.toRadians(lat))
        for (i in 0..36) {
            val t = 2 * Math.PI * i / 36
            val u = a * cos(t); val v = b * sin(t)
            // Major axis along true bearing th: north = u cos th - v sin th, east = u sin th + v cos th.
            val n = u * cos(th) - v * sin(th)
            val e = u * sin(th) + v * cos(th)
            proj.toPixels(GeoPoint(lat + n / mPerDegLat, lon + e / mPerDegLon), pt)
            if (i == 0) path.moveTo(pt.x.toFloat(), pt.y.toFloat()) else path.lineTo(pt.x.toFloat(), pt.y.toFloat())
        }
        path.close()
    }

    override fun onSingleTapConfirmed(e: MotionEvent, mapView: MapView): Boolean {
        val snap = snapshot
        if (!tapsEnabled || !isEnabled || snap == null) return false
        // Guard against list-order mistakes: drone, waypoint and clue markers always win.
        if (mapView.overlays.any { it is Marker && it.isEnabled && it.hitTest(e, mapView) }) return false
        labelHitAt(e.x, e.y)?.let { key ->
            onSourcesTapped(listOf(key), e.x, e.y)
            return true
        }
        val proj = mapView.projection
        // Pinned-source markers first: the inspect card.
        val hitR = (PIN_RADIUS_DP * 2.2f) * density
        snap.sources.filter {
            it.pinned && BtrxBearingView.drawMode(it, snap) != BtrxBearingDrawMode.HIDDEN && BtrxBearingView.estimateShown(it, display, snap.focusKey)
        }.minByOrNull { s ->
            proj.toPixels(GeoPoint(s.estimate!!.lat, s.estimate.lon), pt)
            kotlin.math.hypot(pt.x - e.x, pt.y - e.y)
        }?.let { s ->
            proj.toPixels(GeoPoint(s.estimate!!.lat, s.estimate.lon), pt)
            if (kotlin.math.hypot(pt.x - e.x, pt.y - e.y) <= hitR) { onPinnedTapped(s.key); return true }
        }
        val here = proj.fromPixels(e.x.toInt(), e.y.toInt()) as GeoPoint
        val edge = proj.fromPixels((e.x + TOUCH_RADIUS_DP * density).toInt(), e.y.toInt()) as GeoPoint
        val radiusM = here.distanceToAsDouble(edge).toFloat()
        // Nov 23: shading of sources not heard for a minute is gone from the map: not tappable either.
        val hits = sourcesAt(here.latitude, here.longitude, radiusM).filter { !BtrxStaleness.stale(it, snap.tUs) }
        if (hits.isEmpty()) return false
        onSourcesTapped(hits.map { it.key }, e.x, e.y)
        return true
    }

    /** One map label. [estimate] and [ellipseOnly] choose the leader, after placement. */
    private class LabelMeta(
        val key: Long,
        val text: String,
        val category: String,
        val rgb: Int,
        val anchorX: Float,
        val anchorY: Float,
        val priority: Int,
        val focused: Boolean,
        val estimate: Boolean,
        val ellipseOnly: Boolean,
        val plusMinus2sM: Float,
    )

    companion object {
        const val RAY_FADE_US = 5_000_000L
        /** Spec 5.2: a 24 pt touch radius, converted to metres at the current zoom. */
        const val TOUCH_RADIUS_DP = 24f
        const val PIN_RADIUS_DP = 9f
        /** Build 495: BTRX source label text size (was 12 dp). The label box and category icon use it too. */
        const val LABEL_TEXT_DP = 20f
        const val ICON_DP = LABEL_TEXT_DP

        /** Off the main thread: the snapshot's premultiplied RGBA as an ARGB_8888 bitmap. */
        fun bitmapOf(snap: BtrxBearingSnapshot): Bitmap? {
            if (snap.width <= 0 || snap.height <= 0 || snap.rgba.size < snap.width * snap.height * 4) return null
            return Bitmap.createBitmap(snap.width, snap.height, Bitmap.Config.ARGB_8888).apply {
                copyPixelsFromBuffer(ByteBuffer.wrap(snap.rgba, 0, snap.width * snap.height * 4))
            }
        }

        /** Off the main thread: the fine layer raster as a bitmap, null when there is none. */
        fun fineBitmapOf(snap: BtrxBearingSnapshot): Bitmap? {
            val f = snap.fine ?: return null
            if (f.cells <= 0 || f.rgba.size < f.cells * f.cells * 4) return null
            return Bitmap.createBitmap(f.cells, f.cells, Bitmap.Config.ARGB_8888).apply {
                copyPixelsFromBuffer(ByteBuffer.wrap(f.rgba, 0, f.cells * f.cells * 4))
            }
        }

        /**
         * The map box to zoom to for "Focus this source": its estimate's 2 sigma ellipse, the
         * strongest-here point, its label point and the latest ray apex; at least [minSpanM].
         */
        fun focusBounds(s: BtrxBearingSource, minSpanM: Double = 150.0): org.osmdroid.util.BoundingBox? {
            val pts = mutableListOf<Pair<Double, Double>>()
            s.estimate?.let { e ->
                val r = 2.0 * e.axisMajor1sM
                val dLat = r / 111_320.0; val dLon = r / (111_320.0 * cos(Math.toRadians(e.lat)))
                pts += (e.lat + dLat) to (e.lon + dLon); pts += (e.lat - dLat) to (e.lon - dLon)
            }
            if (s.strongestLat != null && s.strongestLon != null) pts += s.strongestLat to s.strongestLon
            if (s.labelLat != null && s.labelLon != null) pts += s.labelLat to s.labelLon
            s.latestRay?.let { pts += it.apexLat to it.apexLon }
            if (pts.isEmpty()) return null
            var n = pts.maxOf { it.first }; var so = pts.minOf { it.first }
            var e = pts.maxOf { it.second }; var w = pts.minOf { it.second }
            val cLat = (n + so) / 2; val cLon = (e + w) / 2
            val halfLat = maxOf((n - so) / 2, minSpanM / 2 / 111_320.0)
            val halfLon = maxOf((e - w) / 2, minSpanM / 2 / (111_320.0 * cos(Math.toRadians(cLat))))
            n = cLat + halfLat; so = cLat - halfLat; e = cLon + halfLon; w = cLon - halfLon
            return org.osmdroid.util.BoundingBox(n, e, so, w)
        }

        fun destination(lat: Double, lon: Double, bearingDeg: Double, distM: Double): GeoPoint {
            val r = 6_371_008.8
            val d = distM / r
            val br = Math.toRadians(bearingDeg)
            val p1 = Math.toRadians(lat); val l1 = Math.toRadians(lon)
            val p2 = asin(sin(p1) * cos(d) + cos(p1) * sin(d) * cos(br))
            val l2 = l1 + atan2(sin(br) * sin(d) * cos(p1), cos(d) - sin(p1) * sin(p2))
            return GeoPoint(Math.toDegrees(p2), Math.toDegrees(l2))
        }
    }
}

/**
 * While a BTRX popup is open, a single tap anywhere on the map only closes it (Ken, Nov 23
 * field test: tapping the map beside the panel re-opened it at the new spot instead). Added
 * as the last overlay, so osmdroid offers it the tap before the bearing layer, the markers
 * and the tap overlay. Pans, flings, pinches and double taps are untouched.
 */
class BtrxPopupDismissOverlay(
    private val popupOpen: () -> Boolean,
    private val dismiss: () -> Unit,
) : Overlay() {
    /** True when the tap was used to close a popup. */
    fun consumeTap(): Boolean {
        if (!popupOpen()) return false
        dismiss()
        return true
    }

    override fun onSingleTapConfirmed(e: MotionEvent, mapView: MapView): Boolean = consumeTap()

    override fun draw(c: Canvas, mapView: MapView, shadow: Boolean) {}
}
