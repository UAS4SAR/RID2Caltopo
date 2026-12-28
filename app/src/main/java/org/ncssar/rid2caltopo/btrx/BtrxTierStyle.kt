package org.ncssar.rid2caltopo.btrx

/**
 * Paint multipliers and label selection for the 3-tier searcher display.
 * Ellipse geometry is unchanged.
 */
object BtrxTierStyle {
    const val TIER3_GREY = 0x8A8A8A
    const val LABEL_T1 = 20_000_000
    const val LABEL_T2 = 10_000_000
    const val LABEL_SUBJECT = 30_000_000
    const val LABEL_FOCUS = 40_000_000

    data class Paint(
        val rgb: Int,
        val fillAlpha: Int,
        val strokeAlpha: Int,
        val strokeWidthDp: Float,
        val dashed: Boolean,
        val ring1Alpha: Int,
        val ring2Alpha: Int,
        val ringWidthDp: Float,
        val halo: Boolean,
        val centerDotDp: Float,
        val labelBgAlpha: Int,
        val suffix: String,
        val drawOrder: Int,
    )

    fun paint(
        tier: BtrxSearcherClassifier.Tier,
        sourceRgb: Int,
        override: BtrxSearcherClassifier.Override,
    ): Paint = when (tier) {
        BtrxSearcherClassifier.Tier.T1_PRIORITY -> Paint(
            rgb = sourceRgb, fillAlpha = 64, strokeAlpha = 210, strokeWidthDp = 2.5f, dashed = false,
            ring1Alpha = 255, ring2Alpha = 170, ringWidthDp = 2.5f, halo = true, centerDotDp = 5f,
            labelBgAlpha = 0xD9, suffix = if (override == BtrxSearcherClassifier.Override.SUBJECT) " ★" else "",
            drawOrder = 2,
        )
        BtrxSearcherClassifier.Tier.T2_POSSIBLE -> Paint(
            rgb = desaturate(sourceRgb, 0.5f), fillAlpha = 16, strokeAlpha = 70, strokeWidthDp = 1.25f, dashed = false,
            ring1Alpha = 110, ring2Alpha = 70, ringWidthDp = 1.25f, halo = false, centerDotDp = 3f,
            labelBgAlpha = 0x80, suffix = " · team?", drawOrder = 1,
        )
        BtrxSearcherClassifier.Tier.T3_LIKELY -> Paint(
            rgb = TIER3_GREY, fillAlpha = 0, strokeAlpha = 48, strokeWidthDp = 1.0f, dashed = true,
            ring1Alpha = 48, ring2Alpha = 32, ringWidthDp = 1.0f, halo = false, centerDotDp = 2f,
            labelBgAlpha = 0x60, suffix = " · team", drawOrder = 0,
        )
    }

    fun labelPriority(base: Int, tier: BtrxSearcherClassifier.Tier, override: BtrxSearcherClassifier.Override, focused: Boolean): Int {
        val b = base.coerceAtMost(4_999_999)
        return when {
            focused -> LABEL_FOCUS + b
            override == BtrxSearcherClassifier.Override.SUBJECT -> LABEL_SUBJECT + b
            tier == BtrxSearcherClassifier.Tier.T1_PRIORITY -> LABEL_T1 + b
            tier == BtrxSearcherClassifier.Tier.T2_POSSIBLE -> LABEL_T2 + b
            else -> b
        }
    }

    /**
     * Every Tier 1 source that passes [labelShown] is eligible, with no cap.
     * Tier 2 fills remaining slots up to 3 total, smallest area first.
     * Tier 3 gets no map label unless focused, or [showSearchers] is on and a slot remains.
     */
    fun ellipseLabelKeys(
        candidates: List<Candidate>,
        showSearchers: Boolean,
    ): Set<Long> {
        val t1 = candidates.filter { it.tier == BtrxSearcherClassifier.Tier.T1_PRIORITY && it.labelShown }.map { it.key }
        val out = LinkedHashSet<Long>(t1)
        val remaining = (3 - out.size).coerceAtLeast(0)
        if (remaining > 0) {
            candidates.filter { it.tier == BtrxSearcherClassifier.Tier.T2_POSSIBLE && it.labelShown }
                .sortedBy { it.area }
                .take(remaining)
                .forEach { out += it.key }
        }
        val t3slots = (3 - out.size).coerceAtLeast(0)
        candidates.filter { it.tier == BtrxSearcherClassifier.Tier.T3_LIKELY && (it.focused || (showSearchers && it.labelShown)) }
            .sortedBy { it.area }
            .let { list ->
                val focused = list.filter { it.focused }
                focused.forEach { out += it.key }
                if (showSearchers) list.filter { !it.focused }.take(t3slots).forEach { out += it.key }
            }
        return out
    }

    data class Candidate(
        val key: Long,
        val tier: BtrxSearcherClassifier.Tier,
        val labelShown: Boolean,
        val area: Double,
        val focused: Boolean,
    )

    fun rasterAlpha(filteringOn: Boolean, anyTier23: Boolean, base: Int): Int =
        if (filteringOn && anyTier23) base / 2 else base

    fun hiddenFromMap(tier: BtrxSearcherClassifier.Tier, showSearchers: Boolean): Boolean =
        tier == BtrxSearcherClassifier.Tier.T3_LIKELY && !showSearchers

    fun sortTier(tier: BtrxSearcherClassifier.Tier): Int = when (tier) {
        BtrxSearcherClassifier.Tier.T1_PRIORITY -> 0
        BtrxSearcherClassifier.Tier.T2_POSSIBLE -> 1
        BtrxSearcherClassifier.Tier.T3_LIKELY -> 2
    }

    fun desaturate(rgb: Int, sat: Float): Int {
        val r = (rgb shr 16) and 0xFF
        val g = (rgb shr 8) and 0xFF
        val b = rgb and 0xFF
        val y = (0.299 * r + 0.587 * g + 0.114 * b)
        fun mix(c: Int) = (y + (c - y) * sat).toInt().coerceIn(0, 255)
        return (mix(r) shl 16) or (mix(g) shl 8) or mix(b)
    }
}
