package org.ncssar.rid2caltopo.btrx

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Pod session-ignore batching and sync (build 0x0120). Pure state machine: the Desk Pod
 * model sends the frames this plans. Below 0x0120 the planner stays idle (app-only).
 */
class BtrxSessionIgnoreSync {
    enum class PodSync { SUPPORTED, APP_ONLY, PORT_MISMATCH }
    enum class EntryState { PENDING_ADD, HELD, PENDING_REMOVE, AWAIT_HEARD }

    data class Addr(val type: Int, val mac: ByteArray) {
        override fun equals(other: Any?): Boolean = other is Addr && type == other.type && mac.contentEquals(other.mac)
        override fun hashCode(): Int = type * 31 + mac.contentHashCode()
    }

    data class Entry(
        val srcId: Int,
        val addr: Addr,
        var expiresAtMs: Long,
        var state: EntryState,
        var skippedTries: Int = 0,
        var skippedWindowMs: Long = 0L,
        var ackAtMs: Long = 0L,
    )

    data class Batch(
        val op: Int,
        val batchSeq: Int,
        val ids: List<Int>,
        val ttlMin: Int,
        val sentAtMs: Long,
        val attempts: Int,
        val voRemove: Boolean,
    )

    data class OutFrame(
        val op: Int,
        val batchSeq: Int,
        val ttlMin: Int,
        val ids: List<Int>,
        val voRemove: Boolean,
    )

    private var rust: uniffi.r2c_ffi.R2cSessionIgnore? = null

    private fun rustOrNull(): uniffi.r2c_ffi.R2cSessionIgnore? {
        if (!org.ncssar.rid2caltopo.core.CoreFlags.btrxProtocol) return null
        if (rust == null) rust = org.ncssar.rid2caltopo.core.R2cNative.newSessionIgnore()
        return rust
    }

    var podSync: PodSync = PodSync.APP_ONLY
        private set
        get() = when (rustOrNull()?.podSync()) {
            "SUPPORTED" -> PodSync.SUPPORTED
            "PORT_MISMATCH" -> PodSync.PORT_MISMATCH
            "APP_ONLY" -> PodSync.APP_ONLY
            else -> field
        }
    var mismatchText: String? = null
        private set
        get() = rustOrNull()?.mismatchText() ?: field

    private val desired = LinkedHashMap<Int, Entry>()
    private val held = LinkedHashMap<Int, Entry>()
    private var inflight: Batch? = null
    private var nextSeq = 1
    private var lastAddQueuedMs = 0L
    private var backoffUntilMs = 0L
    private var sessGen = 0
    private var lastSessCount = 0
    private var lastSessCrc = 0xFFFF
    private var sawHealth = false
    private var firstHealthCleared = false
    private val logs = ArrayList<String>()
    private val frameTimes = ArrayDeque<Long>()
    private var lastSessFrameMs = 0L

    fun reset() {
        rustOrNull()?.reset()
        desired.clear(); held.clear(); inflight = null
        nextSeq = 1; lastAddQueuedMs = 0; backoffUntilMs = 0
        sessGen = 0; lastSessCount = 0; lastSessCrc = 0xFFFF
        sawHealth = false; firstHealthCleared = false
        logs.clear(); frameTimes.clear(); lastSessFrameMs = 0
        podSync = PodSync.APP_ONLY
        mismatchText = null
    }

    fun noteBuild(buildHash: Int?, healthLen: Int, portBuild: Int?) {
        rustOrNull()?.let {
            it.noteBuild(buildHash?.toUShort(), healthLen.toUInt(), portBuild?.toUShort())
            return
        }
        val supported = BtrxProtocol.sessionIgnoreSupported(buildHash) && healthLen >= BtrxProtocol.HEALTH_SESS_LEN
        val mismatch = supported && portBuild != null && portBuild != 0 && portBuild < BtrxProtocol.BUILD_SESSION_IGNORE
        podSync = when {
            mismatch -> PodSync.PORT_MISMATCH
            supported -> PodSync.SUPPORTED
            else -> PodSync.APP_ONLY
        }
        mismatchText = if (mismatch) "Update both Drone Pod boards to use searcher filtering on the pod" else null
    }

    fun queueAdd(srcId: Int, addr: Addr, nowMs: Long, remainingMs: Long = TTL_MS) {
        rustOrNull()?.let {
            it.queueAdd(srcId.toUShort(), addr.type.toUByte(), addr.mac, nowMs, remainingMs)
            return
        }
        if (srcId == 0) return
        val existing = desired[srcId]
        if (existing?.state == EntryState.PENDING_REMOVE) {
            desired.remove(srcId)
        }
        desired[srcId] = Entry(srcId, addr, nowMs + remainingMs, EntryState.PENDING_ADD)
        lastAddQueuedMs = nowMs
        trimDesired()
    }

    fun queueRemove(srcId: Int, vo: Boolean = false) {
        rustOrNull()?.let {
            it.queueRemove(srcId.toUShort(), vo)
            return
        }
        if (srcId == 0) return
        val addr = desired[srcId]?.addr ?: held[srcId]?.addr ?: Addr(0, ByteArray(6))
        desired[srcId] = Entry(srcId, addr, 0L, EntryState.PENDING_REMOVE)
        if (vo) pendingVoRemove = true
    }

    fun queueClear() {
        rustOrNull()?.let {
            it.queueClear()
            return
        }
        desired.clear()
        pendingClear = true
    }

    fun noteHeard(srcId: Int, nowMs: Long) {
        rustOrNull()?.let {
            it.noteHeard(srcId.toUShort(), nowMs)
            return
        }
        val d = desired[srcId] ?: return
        if (d.state == EntryState.AWAIT_HEARD) {
            d.state = EntryState.PENDING_ADD
            lastAddQueuedMs = nowMs
        }
        val h = held[srcId]
        if (h != null && h.ackAtMs != 0L && nowMs - h.ackAtMs > 3_000L) {
            d.state = EntryState.PENDING_ADD
            lastAddQueuedMs = nowMs
        }
    }

    fun noteSrcReport(ids: Collection<Int>, nowMs: Long) {
        for (id in ids) noteHeard(id, nowMs)
    }

    fun onPodRestart() {
        rustOrNull()?.let {
            it.onPodRestart()
            return
        }
        held.clear()
        inflight = null
        for (e in desired.values) {
            if (e.state != EntryState.PENDING_REMOVE) e.state = EntryState.AWAIT_HEARD
        }
        sessGen = 0
        lastSessCount = 0
        lastSessCrc = 0xFFFF
    }

    fun onHealth(session: BtrxProtocol.HealthSession?, nowMs: Long) {
        rustOrNull()?.let { core ->
            if (session == null) return
            core.onHealth(session.gen.toUShort(), session.count.toUShort(), session.crc.toUShort(), nowMs)
            return
        }
        if (session == null) return
        if (!sawHealth) {
            sawHealth = true
            if (session.count > 0 && desired.isEmpty() && !firstHealthCleared) {
                pendingClear = true
                firstHealthCleared = true
            }
        }
        if (session.gen == 0 && session.count == 0 && held.isNotEmpty()) onPodRestart()
        if (inflight == null && (session.count != expectedCount() || session.crc != expectedCrc())) {
            reconcile(session, nowMs)
        }
        sessGen = session.gen
        lastSessCount = session.count
        lastSessCrc = session.crc
    }

    fun onAck(ack: BtrxRc37Wire.SessionIgnoreAck, nowMs: Long) {
        rustOrNull()?.let {
            it.onAck(ack.op.toUByte(), ack.batchSeq.toUByte(), ack.ok.toUByte(), ack.total.toUShort(), ack.crc16.toUShort(), ack.sessGen.toUShort(), nowMs)
            return
        }
        val batch = inflight ?: return
        if (ack.batchSeq != batch.batchSeq || ack.op != batch.op) return
        inflight = null
        if (ack.ok == 0) {
            logs += "BBSESS refused op=${ack.op} seq=${ack.batchSeq}"
            for (id in batch.ids) desired[id]?.state = EntryState.HELD
            return
        }
        sessGen = ack.sessGen
        lastSessCount = ack.total
        lastSessCrc = ack.crc16
        when (batch.op) {
            BtrxRc37Wire.SESS_OP_CLEAR -> {
                held.clear()
                pendingClear = false
            }
            BtrxRc37Wire.SESS_OP_REMOVE -> {
                for (id in batch.ids) {
                    held.remove(id)
                    desired.remove(id)
                }
            }
            BtrxRc37Wire.SESS_OP_ADD, BtrxRc37Wire.SESS_OP_REPLACE -> {
                if (batch.op == BtrxRc37Wire.SESS_OP_REPLACE) held.clear()
                for (id in batch.ids) {
                    val e = desired[id] ?: continue
                    e.state = EntryState.HELD
                    e.ackAtMs = nowMs
                    e.expiresAtMs = nowMs + batch.ttlMin * 60_000L
                    held[id] = e
                }
            }
        }
    }

    fun tick(nowMs: Long, muteFramesInWindow: Int, maxIds: Int = BtrxRc37Wire.SESS_MAX_IDS): OutFrame? {
        rustOrNull()?.let { core ->
            val frame = core.tick(nowMs, muteFramesInWindow.toUInt(), maxIds.toUInt()) ?: return null
            return OutFrame(frame.op.toInt(), frame.batchSeq.toInt(), frame.ttlMin.toInt(), frame.ids.map { it.toInt() }, frame.voRemove)
        }
        dropExpired(nowMs)
        retryOrTimeout(nowMs)
        takeResend()?.let { return it }
        if (inflight != null) return null
        if (nowMs < backoffUntilMs) return null
        if (podSync != PodSync.SUPPORTED) return null
        trimWindow(nowMs)
        if (muteFramesInWindow + frameTimes.size >= BtrxPodMuteSync.MAX_FRAMES_PER_SEC) return null
        val vo = pendingVoRemove
        if (!vo && lastSessFrameMs != 0L && nowMs - lastSessFrameMs < 1_000L) return null
        val frame = nextFrame(nowMs, maxIds) ?: return null
        inflight = Batch(frame.op, frame.batchSeq, frame.ids, frame.ttlMin, nowMs, 1, frame.voRemove)
        frameTimes.addLast(nowMs)
        lastSessFrameMs = nowMs
        pendingVoRemove = false
        return frame
    }

    fun takeLogs(): List<String> {
        rustOrNull()?.let { return it.takeLogs() }
        val out = logs.toList()
        logs.clear()
        return out
    }

    fun heldIds(): Set<Int> = rustOrNull()?.heldIds()?.map { it.toInt() }?.toSet() ?: held.keys.toSet()
    fun inflightBatch(): Batch? = inflight

    private var pendingClear = false
    private var pendingVoRemove = false

    private fun nextFrame(nowMs: Long, maxIds: Int): OutFrame? {
        val cap = min(BtrxRc37Wire.SESS_MAX_IDS, max(0, maxIds))
        if (pendingClear) {
            return OutFrame(BtrxRc37Wire.SESS_OP_CLEAR, nextSeq(), 0, emptyList(), false)
        }
        val removes = desired.values.filter { it.state == EntryState.PENDING_REMOVE }.map { it.srcId }
        if (removes.isNotEmpty()) {
            return OutFrame(BtrxRc37Wire.SESS_OP_REMOVE, nextSeq(), 0, removes.take(cap), pendingVoRemove)
        }
        val adds = desired.values.filter { it.state == EntryState.PENDING_ADD }
        if (adds.isEmpty()) return null
        if (nowMs - lastAddQueuedMs < BATCH_DELAY_MS && adds.size < cap) return null
        val ttl = ttlMin(adds.first(), nowMs)
        val group = adds.filter { ttlMin(it, nowMs) == ttl }.take(cap)
        return OutFrame(BtrxRc37Wire.SESS_OP_ADD, nextSeq(), ttl, group.map { it.srcId }, false)
    }

    private fun retryOrTimeout(nowMs: Long) {
        val batch = inflight ?: return
        if (nowMs - batch.sentAtMs < RETRY_MS) return
        if (batch.attempts < MAX_SENDS) {
            inflight = batch.copy(sentAtMs = nowMs, attempts = batch.attempts + 1)
            pendingResend = inflight
            return
        }
        logs += "BBSESS timeout"
        inflight = null
        backoffUntilMs = nowMs + 10_000L
        for (id in batch.ids) {
            desired[id]?.let { if (it.state != EntryState.PENDING_REMOVE) it.state = EntryState.PENDING_ADD }
        }
    }

    fun takeResend(): OutFrame? {
        val b = pendingResend ?: return null
        pendingResend = null
        return OutFrame(b.op, b.batchSeq, b.ttlMin, b.ids, b.voRemove)
    }

    private var pendingResend: Batch? = null

    private fun dropExpired(nowMs: Long) {
        val gone = held.filter { it.value.expiresAtMs != 0L && nowMs >= it.value.expiresAtMs }.keys.toList()
        for (id in gone) {
            held.remove(id)
            desired[id]?.let { if (it.state == EntryState.HELD) desired.remove(id) }
        }
    }

    private fun reconcile(session: BtrxProtocol.HealthSession, nowMs: Long) {
        dropExpired(nowMs)
        val expected = expectedCount()
        if (session.count < expected) {
            val near = held.values.count { it.expiresAtMs != 0L && it.expiresAtMs - nowMs <= 5_000L }
            if (expected - session.count <= near) {
                lastSessCount = session.count
                return
            }
        }
        for (e in held.values) {
            desired[e.srcId]?.state = EntryState.AWAIT_HEARD
        }
    }

    private fun expectedCount(): Int = held.size
    private fun expectedCrc(): Int = BtrxRc37Wire.sessionTableCrc(held.values.map { it.addr.type to it.addr.mac })

    private fun ttlMin(e: Entry, nowMs: Long): Int {
        val remain = e.expiresAtMs - nowMs
        if (remain >= TTL_MS - 1_000L) return BtrxRc37Wire.SESS_TTL_MIN
        return max(1, ceil(remain / 60_000.0).toInt())
    }

    private fun trimDesired() {
        while (desired.size > BtrxRc37Wire.SESS_TABLE_MAX) {
            val victim = desired.values.minByOrNull { if (it.expiresAtMs == 0L) Long.MAX_VALUE else it.expiresAtMs } ?: break
            desired.remove(victim.srcId)
        }
    }

    private fun trimWindow(nowMs: Long) {
        while (frameTimes.isNotEmpty() && nowMs - frameTimes.first() >= 1_000L) frameTimes.removeFirst()
    }

    private fun nextSeq(): Int {
        val s = nextSeq
        nextSeq = if (nextSeq >= 255) 1 else nextSeq + 1
        return s
    }

    companion object {
        const val TTL_MS = 15 * 60_000L
        const val BATCH_DELAY_MS = 1_000L
        const val RETRY_MS = 3_000L
        const val MAX_SENDS = 3
    }
}
