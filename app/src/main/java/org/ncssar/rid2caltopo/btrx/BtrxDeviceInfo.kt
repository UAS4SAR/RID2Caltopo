package org.ncssar.rid2caltopo.btrx

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * Name, TX power, appearance and 16-bit service data from one DETECT2 full record.
 * No address. [updatedMs] is when the store last wrote this entry.
 */
data class BtrxDeviceInfo(
    val name: String?,
    val nameShortened: Boolean,
    val txPower: Int?,
    val appearance: Int?,
    val serviceData: List<ServiceData>,
    val updatedMs: Long,
    /** Optional GATT device-info text. Empty until a later pod query fills it. No opcode is invented here. */
    val manufacturerName: String? = null,
    val modelNumber: String? = null,
    val serialNumber: String? = null,
    val firmwareRevision: String? = null,
    val hardwareRevision: String? = null,
) {
    data class ServiceData(val uuid16: Int, val data: ByteArray) {
        override fun equals(other: Any?): Boolean =
            other is ServiceData && uuid16 == other.uuid16 && data.contentEquals(other.data)
        override fun hashCode(): Int = 31 * uuid16 + data.contentHashCode()
    }
}

/**
 * Walks advertising and scan-response AD structures. A structure that runs past its
 * buffer, or a zero length, ends that buffer. Complete Local Name wins over Shortened;
 * the name must be strict UTF-8.
 */
object BtrxDeviceInfoParser {
    private const val MAX_SERVICE = 4
    private const val MAX_SERVICE_DATA = 24

    fun parse(adv: ByteArray, rsp: ByteArray): BtrxDeviceInfo {
        val advHit = Walk()
        val rspHit = Walk()
        walk(adv, advHit, services = true)
        walk(rsp, rspHit, services = advHit.services.size < MAX_SERVICE)
        val complete = advHit.complete ?: rspHit.complete
        val shortened = complete == null
        val name = complete ?: advHit.shortened ?: rspHit.shortened
        val tx = advHit.tx ?: rspHit.tx
        val appearance = advHit.appearance ?: rspHit.appearance
        val services = ArrayList<BtrxDeviceInfo.ServiceData>(MAX_SERVICE)
        services += advHit.services
        for (s in rspHit.services) {
            if (services.size >= MAX_SERVICE) break
            services += s
        }
        return BtrxDeviceInfo(name, shortened && name != null, tx, appearance, services, 0L)
    }

    private class Walk {
        var complete: String? = null
        var shortened: String? = null
        var tx: Int? = null
        var appearance: Int? = null
        val services = ArrayList<BtrxDeviceInfo.ServiceData>()
    }

    private fun walk(buf: ByteArray, hit: Walk, services: Boolean) {
        var i = 0
        while (i < buf.size) {
            val len = buf[i].toInt() and 0xFF
            if (len == 0) return
            if (i + 1 + len > buf.size) return
            val type = buf[i + 1].toInt() and 0xFF
            val dataLen = len - 1
            val at = i + 2
            when (type) {
                0x09 -> if (hit.complete == null) hit.complete = decodeName(buf, at, dataLen)
                0x08 -> if (hit.shortened == null) hit.shortened = decodeName(buf, at, dataLen)
                0x0A -> if (hit.tx == null && dataLen >= 1) hit.tx = buf[at].toInt()
                0x19 -> if (hit.appearance == null && dataLen >= 2) {
                    hit.appearance = (buf[at].toInt() and 0xFF) or ((buf[at + 1].toInt() and 0xFF) shl 8)
                }
                0x16 -> if (services && hit.services.size < MAX_SERVICE && dataLen >= 2) {
                    val uuid = (buf[at].toInt() and 0xFF) or ((buf[at + 1].toInt() and 0xFF) shl 8)
                    val n = minOf(MAX_SERVICE_DATA, dataLen - 2)
                    val data = ByteArray(n) { k -> buf[at + 2 + k] }
                    hit.services += BtrxDeviceInfo.ServiceData(uuid, data)
                }
            }
            i += len + 1
        }
    }

    /** Strict UTF-8, controls removed, trimmed. Empty or invalid is no name. */
    private fun decodeName(buf: ByteArray, at: Int, len: Int): String? {
        if (len <= 0) return null
        val dec = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val text = try {
            dec.decode(ByteBuffer.wrap(buf, at, len)).toString()
        } catch (_: CharacterCodingException) {
            return null
        }
        val cleaned = buildString(text.length) {
            for (ch in text) if (ch.code >= 0x20 && ch.code != 0x7F) append(ch)
        }.trim()
        return cleaned.ifEmpty { null }
    }

    /**
     * Sanitized name as the engine takes it: UTF-8, no terminator, at most
     * [BtrxDetect2Fields.ADV_NAME_MAX] bytes. Longer than that is no name (the C
     * sanitizer drops it rather than cutting it).
     */
    fun engineName(info: BtrxDeviceInfo): ByteArray? {
        val text = info.name ?: return null
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty() || bytes.size > BtrxDetect2Fields.ADV_NAME_MAX) return null
        return bytes
    }
}

/** One UI line. Service data is kept on the info and not shown. Null when nothing to show. */
object BtrxDeviceInfoText {
    private val CATEGORY = mapOf(
        0x0040 shr 6 to "phone",
        0x0080 shr 6 to "computer",
        0x00C0 shr 6 to "watch",
        0x0100 shr 6 to "clock",
        0x0140 shr 6 to "display",
        0x0180 shr 6 to "remote control",
        0x01C0 shr 6 to "eye glasses",
        0x0200 shr 6 to "tag",
        0x0240 shr 6 to "keyring",
        0x0280 shr 6 to "media player",
        0x0340 shr 6 to "heart rate sensor",
        0x03C0 shr 6 to "HID",
        0x0480 shr 6 to "cycling",
    )

    fun line(info: BtrxDeviceInfo): String? {
        val parts = ArrayList<String>(3)
        info.name?.let { parts += "Name: $it" + if (info.nameShortened) "…" else "" }
        info.txPower?.let { parts += "TX power: $it dBm" }
        info.appearance?.let { parts += appearance(it) }
        if (parts.isEmpty()) return null
        return parts.joinToString(" · ")
    }

    fun appearance(value: Int): String {
        val hex = "%04X".format(value and 0xFFFF)
        val cat = CATEGORY[value ushr 6]
        return if (cat != null) "Appearance: $cat (0x$hex)" else "Appearance: 0x$hex"
    }

    /** One debug line. Absent fields are left out. No address. */
    fun logLine(srcId: Int, info: BtrxDeviceInfo): String {
        val parts = ArrayList<String>(3)
        info.name?.let { parts += "name=\"$it\"" }
        info.txPower?.let { parts += "tx=$it" }
        info.appearance?.let { parts += "appearance=0x%04X".format(it and 0xFFFF) }
        return "BTRX name: src=$srcId" + if (parts.isEmpty()) "" else " " + parts.joinToString(" ")
    }
}

/**
 * RSSI and hit counts kept beside the advertised name. Internal: the UI still
 * shows RSSI from STEER. Null RSSI means that side was absent in the last update
 * that carried a value.
 */
data class BtrxDeviceSignal(
    val rssiPortDbm: Int?,
    val rssiStbdDbm: Int?,
    val peakRssiDbm: Int?,
    val hits: Int?,
    val seenMs: Long,
)

/**
 * In memory only, at most [CAP] src ids. The least recently updated is dropped.
 * Never written to disk or replay. [lookup] merges each identity field from the newest
 * entry that has it. A full-record [update] keeps a field the new record leaves out.
 * A complete name replaces the stored name (and is the one-time name log when the text
 * changes). A shortened name fills in only when there is no name yet, or replaces a
 * shorter shortened name; it does not replace a complete name. [updateSignal] writes
 * RSSI and hit counts from a digest or a full record and never clears the name, TX
 * power, appearance or service data.
 */
class BtrxDeviceInfoStore {
    private class Slot(
        var info: BtrxDeviceInfo,
        var rssiPortDbm: Int?,
        var rssiStbdDbm: Int?,
        var peakRssiDbm: Int?,
        var hits: Int?,
        var seenMs: Long,
    )

    private val lock = Any()
    private val entries = HashMap<Int, Slot>()

    /** One stored src: advertised name, GATT text, and the last DETECT2 / SRC_REPORT signal. */
    data class Known(
        val srcId: Int,
        val info: BtrxDeviceInfo,
        val rssiPortDbm: Int?,
        val rssiStbdDbm: Int?,
        val peakRssiDbm: Int?,
        val hits: Int?,
        val seenMs: Long,
    )

    /** Every src this store has seen. Copy; the caller does not hold the store lock. */
    fun known(): List<Known> = synchronized(lock) {
        entries.map { (id, slot) ->
            Known(id, slot.info, slot.rssiPortDbm, slot.rssiStbdDbm, slot.peakRssiDbm, slot.hits, slot.seenMs)
        }
    }

    fun clear() = synchronized(lock) { entries.clear() }

    /** src_id was reused for a different address. The stored row belonged to the old device. */
    fun drop(srcId: Int) { synchronized(lock) { entries.remove(srcId) } }

    /** True when the stored name text is present and new or changed (the one-time log). */
    fun update(srcId: Int, info: BtrxDeviceInfo, nowMs: Long): Boolean = synchronized(lock) {
        val prev = entries[srcId]
        val before = prev?.info?.name
        val (name, shortened) = keptName(prev?.info, info)
        val services = if (info.serviceData.isNotEmpty()) {
            info.serviceData.map { it.copy(data = it.data.copyOf()) }
        } else {
            prev?.info?.serviceData ?: emptyList()
        }
        val slot = prev ?: Slot(info, null, null, null, null, 0L)
        slot.info = BtrxDeviceInfo(
            name = name,
            nameShortened = shortened,
            txPower = info.txPower ?: prev?.info?.txPower,
            appearance = info.appearance ?: prev?.info?.appearance,
            serviceData = services,
            updatedMs = nowMs,
            manufacturerName = info.manufacturerName ?: prev?.info?.manufacturerName,
            modelNumber = info.modelNumber ?: prev?.info?.modelNumber,
            serialNumber = info.serialNumber ?: prev?.info?.serialNumber,
            firmwareRevision = info.firmwareRevision ?: prev?.info?.firmwareRevision,
            hardwareRevision = info.hardwareRevision ?: prev?.info?.hardwareRevision,
        )
        entries[srcId] = slot
        evict()
        name != null && name != before
    }

    /**
     * Signal fields from a DETECT2 full record or digest. A null RSSI or [hits] is
     * absent in this update and keeps the last known value. [seenMs] is the store
     * clock when the record arrived. Does not change name, TX power, appearance or
     * service data. [hits] is the sum of the record's port and starboard hit counts.
     */
    fun updateSignal(
        srcId: Int,
        rssiPortDbm: Int?,
        rssiStbdDbm: Int?,
        peakRssiDbm: Int?,
        hits: Int?,
        seenMs: Long,
        live: Boolean = true,
    ) = synchronized(lock) {
        if (!live) return
        val previous = entries[srcId]?.seenMs ?: 0L
        val heard = BtrxFreshness.nextLastHeardHostMs(previous, seenMs, backlog = false)
        val prev = entries[srcId]
        val slot = prev ?: Slot(
            BtrxDeviceInfo(null, false, null, null, emptyList(), seenMs),
            null, null, null, null, 0L,
        )
        if (rssiPortDbm != null) slot.rssiPortDbm = rssiPortDbm
        if (rssiStbdDbm != null) slot.rssiStbdDbm = rssiStbdDbm
        if (peakRssiDbm != null) slot.peakRssiDbm = peakRssiDbm
        if (hits != null) slot.hits = hits
        slot.seenMs = heard
        slot.info = slot.info.copy(updatedMs = heard)
        entries[srcId] = slot
        evict()
    }

    fun lookup(srcIds: List<Int>): BtrxDeviceInfo? = synchronized(lock) {
        val rows = slots(srcIds).map { it.info }
        if (rows.isEmpty()) return null
        fun newest(has: (BtrxDeviceInfo) -> Boolean) = rows.filter(has).maxByOrNull { it.updatedMs }
        val nameRow = newest { it.name != null }
        val txRow = newest { it.txPower != null }
        val appRow = newest { it.appearance != null }
        val svcRow = newest { it.serviceData.isNotEmpty() }
        val makerRow = newest { !it.manufacturerName.isNullOrEmpty() }
        val modelRow = newest { !it.modelNumber.isNullOrEmpty() }
        val serialRow = newest { !it.serialNumber.isNullOrEmpty() }
        val fwRow = newest { !it.firmwareRevision.isNullOrEmpty() }
        val hwRow = newest { !it.hardwareRevision.isNullOrEmpty() }
        BtrxDeviceInfo(
            name = nameRow?.name,
            nameShortened = nameRow?.nameShortened == true,
            txPower = txRow?.txPower,
            appearance = appRow?.appearance,
            serviceData = svcRow?.serviceData ?: emptyList(),
            updatedMs = rows.maxOf { it.updatedMs },
            manufacturerName = makerRow?.manufacturerName,
            modelNumber = modelRow?.modelNumber,
            serialNumber = serialRow?.serialNumber,
            firmwareRevision = fwRow?.firmwareRevision,
            hardwareRevision = hwRow?.hardwareRevision,
        )
    }

    /** Per field, the newest signal value among [srcIds]. Null when none of them are stored. */
    fun lookupSignal(srcIds: List<Int>): BtrxDeviceSignal? = synchronized(lock) {
        val rows = slots(srcIds)
        if (rows.isEmpty()) return null
        fun newest(has: (Slot) -> Boolean) = rows.filter(has).maxByOrNull { it.seenMs }
        BtrxDeviceSignal(
            rssiPortDbm = newest { it.rssiPortDbm != null }?.rssiPortDbm,
            rssiStbdDbm = newest { it.rssiStbdDbm != null }?.rssiStbdDbm,
            peakRssiDbm = newest { it.peakRssiDbm != null }?.peakRssiDbm,
            hits = newest { it.hits != null }?.hits,
            seenMs = rows.maxOf { it.seenMs },
        )
    }

    /**
     * The source's own src id, plus every src id that shares its non-zero logical id
     * (a rotation: tentative and superseded partners).
     */
    fun lookupFor(source: BtrxBearingSource, sources: List<BtrxBearingSource>): BtrxDeviceInfo? =
        lookup(idsFor(source, sources))

    /** Signal fields for [source], including rotation partners, the same ids as [lookupFor]. */
    fun signalFor(source: BtrxBearingSource, sources: List<BtrxBearingSource>): BtrxDeviceSignal? =
        lookupSignal(idsFor(source, sources))

    private fun idsFor(source: BtrxBearingSource, sources: List<BtrxBearingSource>): List<Int> {
        val ids = ArrayList<Int>(1 + sources.size)
        ids += source.srcId
        if (source.logicalId != 0) {
            for (s in sources) if (s.logicalId == source.logicalId) ids += s.srcId
        }
        return ids
    }

    private fun slots(srcIds: List<Int>): List<Slot> {
        if (srcIds.isEmpty()) return emptyList()
        val rows = ArrayList<Slot>(srcIds.size)
        val seen = HashSet<Int>()
        for (id in srcIds) {
            if (!seen.add(id)) continue
            entries[id]?.let { rows += it }
        }
        return rows
    }

    private fun evict() {
        while (entries.size > CAP) {
            val oldest = entries.minByOrNull { it.value.info.updatedMs } ?: break
            entries.remove(oldest.key)
        }
    }

    /**
     * Complete replaces shortened, and a different complete name replaces the stored one.
     * A shortened name is kept only when nothing is stored yet, or it is longer than the
     * shortened name already stored.
     */
    private fun keptName(prev: BtrxDeviceInfo?, incoming: BtrxDeviceInfo): Pair<String?, Boolean> {
        val neu = incoming.name ?: return prev?.name to (prev?.nameShortened == true)
        if (prev?.name == null) return neu to incoming.nameShortened
        if (!incoming.nameShortened) return neu to false
        if (!prev.nameShortened) return prev.name to false
        val prevBytes = prev.name.toByteArray(Charsets.UTF_8).size
        val neuBytes = neu.toByteArray(Charsets.UTF_8).size
        return if (neuBytes > prevBytes) neu to true else prev.name to true
    }

    companion object {
        const val CAP = 256
    }
}
