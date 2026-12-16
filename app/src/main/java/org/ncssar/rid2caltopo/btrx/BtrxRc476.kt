package org.ncssar.rid2caltopo.btrx

import java.util.Locale
import kotlin.math.abs

/**
 * Build 476. When one candidate clearly wins the 475 matcher, carry the quiet
 * source's label, colour, instance, and logical track onto the new address.
 * A tie stays two tracks. A cable fault clears on the first live port-board
 * report after the faulting HEALTH.
 */
object BtrxRc476 {
    const val WIN_MARGIN = 0.15

    data class MatchInfo(
        val name: String? = null,
        val serial: String? = null,
        val modelText: String? = null,
        val appearance: Int? = null,
        val category: String = BtrxCategory.UNKNOWN,
        val uuids: Set<Int> = emptySet(),
        val continuity: Int? = null,
    )

    /** User-mute src ids, Pinpoint temp-mute src ids (still eligible), and the open Pinpoint target. */
    data class MuteContext(
        val userMutedSrc: Set<Int> = emptySet(),
        val tempAudibleSrc: Set<Int> = emptySet(),
        val pinpointSrc: Int = 0,
    )

    data class Carry(
        val oldKey: Long,
        val newKey: Long,
        val oldSrc: Int,
        val newSrc: Int,
        val label: String,
        val logicalId: Int,
        val rgb: Int,
        val instance: Int,
        val score: Double,
    )

    data class Step(
        val logs: List<String>,
        val fresh: List<Carry>,
        val focusKey: Long,
        val pinpointSrc: Int,
        val carries: List<Carry>,
        val revived: Set<Long>,
    ) {
        val alias: Map<Long, Long> = carries.associate { it.oldKey to it.newKey }
    }

    fun info(source: BtrxBearingSource, device: BtrxDeviceInfo?): MatchInfo {
        val continuity = device?.manufacturers?.firstOrNull { it.companyId == 0x004C }?.continuityType
        return MatchInfo(
            name = device?.name?.trim()?.ifEmpty { null },
            serial = device?.serialNumber?.trim()?.ifEmpty { null },
            modelText = device?.modelNumber?.trim()?.ifEmpty { null },
            appearance = device?.appearance,
            category = BtrxCategory.of(device?.appearance, BtrxCategory.uuids(device), source.devClass),
            uuids = BtrxCategory.uuids(device),
            continuity = continuity,
        )
    }

    /**
     * Differing known category, appearance, advertised name, device-info serial
     * or model, or UUID sets that name different device types. A known category
     * still accepts an unknown one. A matching Apple Continuity type never
     * overrides a category conflict (that conflict already returned).
     */
    fun conflicts(quiet: MatchInfo?, candidate: MatchInfo?): Boolean {
        if (quiet == null || candidate == null) return false
        if (differ(quiet.name, candidate.name)) return true
        if (differ(quiet.serial, candidate.serial)) return true
        if (differ(quiet.modelText, candidate.modelText)) return true
        if (quiet.appearance != null && candidate.appearance != null && quiet.appearance != candidate.appearance) return true
        if (quiet.category != BtrxCategory.UNKNOWN && candidate.category != BtrxCategory.UNKNOWN &&
            quiet.category != candidate.category
        ) return true
        val left = uuidKind(quiet.uuids)
        val right = uuidKind(candidate.uuids)
        return left != null && right != null && left != right
    }

    fun remapIds(ids: List<Long>, alias: Map<Long, Long>): List<Long> {
        var next = ids
        repeat(4) {
            val mapped = next.map { alias[it] ?: it }
            if (mapped == next) return mapped.distinct()
            next = mapped
        }
        return next.distinct()
    }

    fun apply(sources: List<BtrxBearingSource>, carries: List<Carry>, revived: Set<Long>): List<BtrxBearingSource> {
        if (carries.isEmpty()) return sources
        val byNew = carries.associateBy { it.newKey }
        val hidden = carries.map { it.oldKey }.toSet() - revived
        return sources.map { s ->
            val carry = byNew[s.key]
            when {
                carry != null -> s.copy(
                    logicalId = carry.logicalId,
                    rgb = carry.rgb,
                    instance = carry.instance,
                    shortLabel = carry.label,
                )
                s.key in hidden -> s.copy(linkState = BtrxIdentText.LINK_SUPERSEDED)
                else -> s
            }
        }
    }

    /**
     * One pass over sources that have been quiet for [BtrxRc34.DROP_MS].
     * Remembers merges. Hearing the old address again does not undo a merge.
     */
    class Book {
        private val carries = LinkedHashMap<Long, Carry>()
        private val revived = LinkedHashSet<Long>()
        private val evalSig = HashMap<Long, String>()
        private val ambSig = HashMap<Long, String>()

        fun carries(): List<Carry> = carries.values.toList()

        fun revived(): Set<Long> = revived.toSet()

        fun alias(): Map<Long, Long> = carries.values.associate { it.oldKey to it.newKey }

        fun tick(
            sources: List<BtrxBearingSource>,
            nowUs: Long,
            focusKey: Long,
            pinpointSrc: Int,
            userMutedSrc: Set<Int> = emptySet(),
            tempAudibleKeys: Set<Long> = emptySet(),
            blockedKeys: Set<Long> = emptySet(),
            info: Map<Long, MatchInfo> = emptyMap(),
            recent: Map<Long, List<Int>> = emptyMap(),
        ): Step {
            val logs = ArrayList<String>()
            val fresh = ArrayList<Carry>()
            for (carry in carries.values) {
                val old = sources.firstOrNull { it.key == carry.oldKey } ?: continue
                val age = BtrxRc34.ageMs(nowUs, old.lastHeardUs)
                if (age <= BtrxRc34.DROP_MS && revived.add(carry.oldKey)) {
                    logs += "BBROTATE revive quiet=${carry.label}"
                }
            }
            var focus = focusKey
            var pin = pinpointSrc
            for (quiet in sources) {
                if (quiet.key in carries) continue
                if (quiet.superseded && quiet.key !in revived) continue
                val age = BtrxRc34.ageMs(nowUs, quiet.lastHeardUs)
                if (age <= BtrxRc34.DROP_MS) {
                    evalSig.remove(quiet.key)
                    ambSig.remove(quiet.key)
                    continue
                }
                if (quiet.srcId != 0 && quiet.srcId in userMutedSrc) continue
                val considered = BtrxRc475.consider(
                    quiet, sources, nowUs, recent, blockedKeys, tempAudibleKeys,
                ) { a, b -> conflicts(info[a.key], info[b.key]) }
                val sig = quiet.uiName + "|" + considered.candidates.size + "|" +
                    (considered.candidates.firstOrNull()?.label ?: "-") + "|" + considered.rejects
                if (evalSig[quiet.key] != sig) {
                    evalSig[quiet.key] = sig
                    logs += considered.line
                }
                val ranked = considered.candidates
                if (ranked.isEmpty()) continue
                val best = ranked[0]
                val second = ranked.getOrNull(1)
                if (second != null && best.score - second.score < WIN_MARGIN) {
                    val amb = "${quiet.uiName}|${ranked.size}|${fmt(best.score)}|${fmt(second.score)}"
                    if (ambSig[quiet.key] != amb) {
                        ambSig[quiet.key] = amb
                        logs += "BBROTATE ambiguous quiet=${quiet.uiName} n=${ranked.size} " +
                            "best_score=${fmt(best.score)} second_score=${fmt(second.score)}"
                    }
                    continue
                }
                val target = sources.firstOrNull { it.key == best.key } ?: continue
                // Build 494: one quiet source per new address.
                if (carries.values.any { it.newKey == target.key }) continue
                val logical = when {
                    quiet.logicalId != 0 -> quiet.logicalId
                    quiet.srcId != 0 -> quiet.srcId
                    else -> quiet.key.toInt()
                }
                val carry = Carry(
                    quiet.key, target.key, quiet.srcId, target.srcId, quiet.uiName,
                    logical, quiet.rgb, quiet.instance, best.score,
                )
                carries[quiet.key] = carry
                fresh += carry
                logs += "BBROTATE merge quiet=${quiet.uiName} to=${target.uiName} score=${fmt(best.score)}"
                if (focus == quiet.key) focus = target.key
                if (pin != 0 && pin == quiet.srcId) pin = target.srcId
            }
            return Step(logs, fresh, focus, pin, carries.values.toList(), revived.toSet())
        }
    }

    /**
     * A faulting HEALTH (port-missing, or b_link age past the cable limit) stays
     * until a later HEALTH is healthy, or until port-board evidence after that
     * HEALTH. Starboard-only RSSI does not clear it. The next bad HEALTH raises it again.
     */
    class Cable {
        private var faultAtMs: Long? = null
        private var cleared = false

        val liveClear: Boolean get() = synchronized(this) { faultAtMs != null && cleared }

        @Synchronized
        fun onHealth(portMissing: Boolean, linkAgeS: Int?, nowMs: Long) {
            val bad = portMissing || (linkAgeS != null && linkAgeS > BtrxReadiness.CABLE_AGE_S)
            if (!bad) {
                faultAtMs = null
                cleared = false
                return
            }
            if (faultAtMs != nowMs) {
                faultAtMs = nowMs
                cleared = false
            }
        }

        @Synchronized
        fun onSrcReport(portRssi: Boolean, portSilent: Boolean, nowMs: Long): String? {
            if (!portRssi || portSilent) return null
            return evidence("src_report_port", nowMs)
        }

        @Synchronized
        fun onOrient(nowMs: Long): String? = evidence("orient", nowMs)

        private fun evidence(by: String, nowMs: Long): String? {
            val at = faultAtMs ?: return null
            if (cleared || nowMs < at) return null
            cleared = true
            val since = ((nowMs - at) / 1000L).coerceAtLeast(0L)
            return "BBCABLE clear by=$by since_health_s=$since"
        }
    }

    private fun uuidKind(uuids: Set<Int>): String? = when {
        BtrxCategory.UUID_HEARING_ACCESS in uuids || BtrxCategory.UUID_ASHA in uuids -> BtrxCategory.HEARING
        else -> null
    }

    private fun differ(a: String?, b: String?): Boolean {
        val left = a?.trim()?.ifEmpty { null } ?: return false
        val right = b?.trim()?.ifEmpty { null } ?: return false
        return left != right
    }

    private fun fmt(v: Double): String {
        val text = String.format(Locale.US, "%.2f", v)
        return text.trimEnd('0').trimEnd('.')
    }
}
