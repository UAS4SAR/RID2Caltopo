package org.ncssar.rid2caltopo.btrx

import java.util.Locale
import org.ncssar.rid2caltopo.btrx.BtrxDeskPodModel.LinkPhase

/**
 * Which Desk Pod this tablet may connect to. The operator chooses; the app never picks one,
 * and the choice is not persisted. A new process starts at [Phase.NOT_ASKED].
 * The in-app Bluetooth link switch does not reset this. [reset] is Look for Desk Pods
 * or Forget Desk Pod. No/None is [Phase.DECLINED], which also lasts until [reset].
 *
 * Identifier, `0x` plus 8 lowercase hex digits (the same form as the Meshtastic node number):
 * - After this tablet has reached a READY session with that Desk Pod, the label is the node
 *   number learned at READY. That is the stable id.
 * - Before that, Android uses the last 4 bytes of the BLE MAC. On these nRF52 boards the
 *   node number is the low 4 bytes of the BLE address, so the pre-connect label usually
 *   matches. The label can change once, to the learned node number, after the first connection.
 * - iOS has no MAC address. If the advertised name ends in `_` plus 4 to 8 hex digits, that
 *   tail is used, zero-padded on the left to 8 digits ([identifierFromAdvertisedName]).
 *   Otherwise the first 8 hex digits of the peripheral UUID are used ([identifierFromUuid]).
 *   Android does not display those; they live here so both platforms share one rule.
 *
 * "Last paired" is the persisted last-connected time. No timestamp means never paired
 * (never connected from this tablet).
 */
object BtrxDeskPodChoice {
    const val MAX_ROWS = 5
    const val YES = "Yes"
    const val NO = "No"
    const val NONE = "None"
    const val WHICH = "Pair with which BTRX?"
    const val LOOK_FOR = "Look for Desk Pods"
    const val AWAITING_DETAIL = "Waiting for you to choose a Desk Pod."
    const val DECLINED_DETAIL = "No Desk Pod chosen. Tap Look for Desk Pods to choose one."

    enum class Phase { NOT_ASKED, ASKING, APPROVED, DECLINED }

    /** [id] is the connect target: the BLE address on Android, the peripheral UUID on iOS. */
    data class Candidate(val id: String, val rssi: Int, val name: String? = null)

    data class State(
        val phase: Phase = Phase.NOT_ASKED,
        val approvedId: String? = null,
        /** Snapshot taken when the prompt opened. Not replaced while it is up. */
        val asking: List<Candidate> = emptyList(),
    )

    data class Row(val id: String, val text: String, val lastUsed: Boolean)

    /** One Desk Pod: [singleText] and Yes/No. More than one: [rows] and None. */
    data class Card(
        val singleText: String? = null,
        val singleId: String? = null,
        val rows: List<Row> = emptyList(),
    )

    sealed class Answer {
        data object Yes : Answer()
        data object No : Answer()
        data class Pick(val id: String) : Answer()
    }

    sealed class Decision {
        data class Connect(val id: String) : Decision()
        data object Decline : Decision()
        data object None : Decision()
    }

    fun reset(): State = State()

    /**
     * The first scan that sees a Desk Pod, before the operator has answered this session,
     * opens the prompt. Later scans do not change [Phase.ASKING], [Phase.APPROVED] or
     * [Phase.DECLINED], and a stronger Desk Pod never replaces an approval.
     */
    fun onCandidates(state: State, seen: List<Candidate>, nodes: Map<String, String> = emptyMap()): State {
        if (seen.isEmpty() || state.phase != Phase.NOT_ASKED) return state
        val sorted = seen.sortedWith(rowOrder(nodes)).take(MAX_ROWS)
        return state.copy(phase = Phase.ASKING, asking = sorted)
    }

    fun answered(state: State, answer: Answer): State {
        if (state.phase != Phase.ASKING) return state
        return when (answer) {
            Answer.Yes -> {
                val only = state.asking.singleOrNull() ?: return state
                state.copy(phase = Phase.APPROVED, approvedId = only.id)
            }
            Answer.No -> state.copy(phase = Phase.DECLINED, approvedId = null)
            is Answer.Pick -> {
                if (state.asking.none { it.id == answer.id }) state
                else state.copy(phase = Phase.APPROVED, approvedId = answer.id)
            }
        }
    }

    /** What an answer changed, so the link can connect or stop. An ignored answer does nothing. */
    fun decision(before: State, after: State): Decision = when {
        after.phase == Phase.APPROVED && after.approvedId != null &&
            (before.phase != Phase.APPROVED || before.approvedId != after.approvedId) ->
            Decision.Connect(after.approvedId)
        after.phase == Phase.DECLINED && before.phase != Phase.DECLINED -> Decision.Decline
        else -> Decision.None
    }

    /** approved == null -> never; an approved id -> only that address. */
    fun mayConnect(approvedId: String?, address: String): Boolean =
        approvedId != null && address == approvedId

    /** Shown whenever there is no READY session, for these phases only. */
    fun showLookFor(phase: LinkPhase): Boolean = phase == LinkPhase.AWAITING_CHOICE ||
        phase == LinkPhase.DECLINED || phase == LinkPhase.SCANNING || phase == LinkPhase.RETRY_WAIT

    fun hoursText(lastConnectedMs: Long, nowMs: Long): String {
        val elapsed = (nowMs - lastConnectedMs).coerceAtLeast(0L)
        return String.format(Locale.US, "%.1f", elapsed / 3_600_000.0)
    }

    fun pairLabel(identifier: String, lastConnectedMs: Long?, nowMs: Long): String =
        if (lastConnectedMs == null) "Pair with BTRX $identifier - never paired"
        else "Pair with BTRX $identifier - last paired ${hoursText(lastConnectedMs, nowMs)} hours ago"

    /** Two spaces between the identifier and the dBm text. RSSI keeps a leading ASCII minus. */
    fun rowText(identifier: String, rssi: Int, lastUsed: Boolean): String {
        val base = "$identifier  $rssi dBm"
        return if (lastUsed) "$base (last used)" else base
    }

    fun nodeHex8(node: Long): String = "%08x".format(Locale.US, node and 0xFFFFFFFFL)

    fun identifierFromNode(node: Long): String = "0x${nodeHex8(node)}"

    /**
     * Last 4 bytes of the BLE MAC.
     * On these nRF52 boards the node number is the low 4 bytes of the BLE address.
     */
    fun identifierFromMac(mac: String): String {
        val hex = mac.filter { it != ':' && it != '-' }.lowercase()
        return "0x" + hex.takeLast(8).padStart(8, '0')
    }

    /** The learned node number wins. [learnedNodeHex8] is 8 hex digits, with or without `0x`. */
    fun identifier(learnedNodeHex8: String?, mac: String): String {
        val learned = learnedNodeHex8?.trim()?.takeIf { it.isNotEmpty() } ?: return identifierFromMac(mac)
        val digits = learned.removePrefix("0x").removePrefix("0X").lowercase()
        if (digits.length != 8 || digits.any { it !in '0'..'9' && it !in 'a'..'f' }) return identifierFromMac(mac)
        return "0x$digits"
    }

    /**
     * iOS, before the first connection: the advertised name's trailing hex when it ends in
     * `_` plus 4 to 8 hex digits, zero-padded on the left to 8. Null when the name has no such tail.
     */
    fun identifierFromAdvertisedName(name: String): String? {
        val us = name.lastIndexOf('_')
        if (us < 0 || us == name.lastIndex) return null
        val tail = name.substring(us + 1)
        if (tail.length !in 4..8) return null
        if (tail.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) return null
        return "0x" + tail.lowercase().padStart(8, '0')
    }

    /** iOS fallback: the first 8 hex digits of the peripheral UUID. */
    fun identifierFromUuid(uuid: String): String {
        val hex = uuid.lowercase().filter { it in '0'..'9' || it in 'a'..'f' }
        return "0x" + hex.take(8).padStart(8, '0')
    }

    /**
     * Strongest RSSI first, ties by identifier ascending, at most [MAX_ROWS].
     * [lastUsed] is the newest last-connected timestamp among [candidates]; if none has one,
     * the persisted remembered id, and only when that id is in the list. At most one row.
     * The returned order is the snapshot to show; callers must not sort it again.
     */
    fun rows(
        candidates: List<Candidate>,
        nodes: Map<String, String> = emptyMap(),
        lastConnectedMs: Map<String, Long> = emptyMap(),
        rememberedId: String? = null,
    ): List<Row> {
        val mark = lastUsedId(candidates, lastConnectedMs, rememberedId, nodes)
        return candidates.sortedWith(rowOrder(nodes)).take(MAX_ROWS).map { c ->
            val ident = identifier(nodes[c.id], c.id)
            val last = c.id == mark
            Row(c.id, rowText(ident, c.rssi, last), last)
        }
    }

    fun cardFor(
        state: State,
        nodes: Map<String, String>,
        lastConnectedMs: Map<String, Long>,
        rememberedId: String?,
        nowMs: Long,
    ): Card? {
        if (state.phase != Phase.ASKING || state.asking.isEmpty()) return null
        if (state.asking.size == 1) {
            val c = state.asking[0]
            val ident = identifier(nodes[c.id], c.id)
            return Card(singleText = pairLabel(ident, lastConnectedMs[c.id], nowMs), singleId = c.id)
        }
        val mark = lastUsedId(state.asking, lastConnectedMs, rememberedId, nodes)
        val list = state.asking.map { c ->
            val ident = identifier(nodes[c.id], c.id)
            val last = c.id == mark
            Row(c.id, rowText(ident, c.rssi, last), last)
        }
        return Card(rows = list)
    }

    fun serializeTimes(map: Map<String, Long>): String =
        map.entries.sortedBy { it.key }.joinToString("\n") { "${it.key}=${it.value}" }

    fun parseTimes(raw: String?): Map<String, Long> = parsePairs(raw) { it.toLongOrNull() }

    fun serializeNodes(map: Map<String, String>): String =
        map.entries.sortedBy { it.key }.joinToString("\n") { "${it.key}=${it.value}" }

    fun parseNodes(raw: String?): Map<String, String> = parsePairs(raw) { value ->
        value.takeIf { it.length == 8 && it.all { ch -> ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F' } }?.lowercase()
    }

    fun <T> forgetAddress(map: Map<String, T>, address: String): Map<String, T> = map - address

    private fun rowOrder(nodes: Map<String, String>): Comparator<Candidate> =
        compareByDescending<Candidate> { it.rssi }.thenBy { identifier(nodes[it.id], it.id) }

    /**
     * Newest last-connected timestamp, ties broken by identifier ascending so only one row is marked.
     * With no timestamps at all, the remembered id if it is one of [candidates].
     */
    private fun lastUsedId(
        candidates: List<Candidate>,
        lastConnectedMs: Map<String, Long>,
        rememberedId: String?,
        nodes: Map<String, String>,
    ): String? {
        val stamped = candidates.mapNotNull { c -> lastConnectedMs[c.id]?.let { c to it } }
        if (stamped.isNotEmpty()) {
            val newest = stamped.maxOf { it.second }
            return stamped.filter { it.second == newest }.minBy { identifier(nodes[it.first.id], it.first.id) }.first.id
        }
        if (rememberedId != null && candidates.any { it.id == rememberedId }) return rememberedId
        return null
    }

    private fun <T> parsePairs(raw: String?, accept: (String) -> T?): Map<String, T> {
        if (raw.isNullOrBlank()) return emptyMap()
        val out = linkedMapOf<String, T>()
        for (line in raw.split('\n')) {
            val trimmed = line.trim()
            val eq = trimmed.indexOf('=')
            if (eq <= 0) continue
            val key = trimmed.substring(0, eq).trim()
            if (key.isEmpty()) continue
            val value = accept(trimmed.substring(eq + 1).trim()) ?: continue
            out[key] = value
        }
        return out
    }
}
