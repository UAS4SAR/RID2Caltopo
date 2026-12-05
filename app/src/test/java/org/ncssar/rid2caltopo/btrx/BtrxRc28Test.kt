package org.ncssar.rid2caltopo.btrx

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ncssar.rid2caltopo.btrx.BtrxProtocol as P

/** RC-28 and RC-28b: scan switch, advertised name, and digest merge of the device record. */
class BtrxRc28Test {
    private val root = sequenceOf(
        File("../tools/btrx_bearing_test/vectors/rc28_vectors.json"),
        File("tools/btrx_bearing_test/vectors/rc28_vectors.json"),
    ).first { it.isFile }
    private val json = JSONObject(root.readText())

    private fun hex(s: String) = P.fromHex(s)
    private fun str(o: JSONObject, k: String) = if (o.isNull(k)) null else o.getString(k)
    private fun num(o: JSONObject, k: String) = if (o.isNull(k)) null else o.getInt(k)

    @Test fun scanCfgPayloadAndFrameMatchTheFirmware() {
        val c = json.getJSONObject("scanCfg")
        assertArrayEquals(hex(c.getString("activePayload")), BtrxScan.cfgPayload(true))
        assertArrayEquals(hex(c.getString("passivePayload")), BtrxScan.cfgPayload(false))
        assertArrayEquals(hex(c.getString("activeFrame")), P.scanCfgFrame(c.getInt("seq"), c.getLong("podId"), true))
        assertArrayEquals(hex(c.getString("passiveFrame")), P.scanCfgFrame(c.getInt("seq"), c.getLong("podId"), false))
        val d = c.getJSONObject("defaults")
        val parsed = P.parseScanCfg(hex(c.getString("activePayload")))
        assertEquals(d.getInt("interval625us"), parsed.interval625us)
        assertEquals(d.getInt("window625us"), parsed.window625us)
        assertEquals(d.getInt("phy"), parsed.phy)
        assertEquals(d.getInt("rssiFloor"), parsed.rssiFloor)
        assertEquals(d.getInt("reportMs"), parsed.reportMs)
        assertEquals(d.getInt("dedupMs"), parsed.dedupMs)
        assertEquals(d.getInt("channelMask"), parsed.channelMask)
        assertEquals(d.getInt("profileId"), parsed.profileId)
        assertEquals(BtrxScan.SCAN_MODE_ACTIVE, parsed.activeScan)
        assertNull(parsed.result)
        assertEquals(BtrxScan.SCAN_MODE_PASSIVE, P.parseScanCfg(BtrxScan.cfgPayload(false)).activeScan)
    }

    @Test fun scanAckParsesAndRefusalIsTheErrorFlag() {
        val a = json.getJSONObject("scanAck")
        val ok = P.parseScanCfg(hex(a.getString("okActive")))
        assertEquals(1, ok.activeScan)
        assertEquals(0, ok.result)
        assertEquals(2, P.parseScanCfg(hex(a.getString("okPassive"))).activeScan)
        assertEquals(0, P.parseScanCfg(hex(a.getString("okPassive"))).result)
        assertEquals(1, P.parseScanCfg(hex(a.getString("changedActive"))).result)
        val okFrame = P.decodeFrame(hex(a.getString("frameOkPassive")))
        assertEquals(P.SCAN_CFG_ACK, okFrame.type)
        assertFalse(P.scanCfgAckRefused(okFrame.flags))
        assertEquals(2, P.parseScanCfg(okFrame.payload).activeScan)
        assertEquals(0, P.parseScanCfg(okFrame.payload).result)
        val err = P.decodeFrame(hex(a.getString("frameError")))
        assertTrue(P.scanCfgAckRefused(err.flags))
        assertEquals(P.F_IS_ACK or P.F_ERROR, err.flags)
        assertEquals(2, P.parseScanCfg(err.payload).activeScan)
    }

    @Test fun healthModeMatchesTheFixture() {
        val rows = json.getJSONArray("healthMode")
        assertTrue(rows.length() >= 6)
        for (i in 0 until rows.length()) {
            val r = rows.getJSONObject(i)
            val mode = BtrxScan.modeFromHealth(num(r, "scanning"), num(r, "keyState"))
            assertEquals(r.getString("mode"), when (mode) {
                BtrxScanMode.ACTIVE -> "active"
                BtrxScanMode.PASSIVE -> "passive"
                BtrxScanMode.NOT_SCANNING -> "not-scanning"
                BtrxScanMode.UNKNOWN -> "unknown"
            })
        }
    }

    @Test fun textsAreTheFixtureStrings() {
        val t = json.getJSONObject("texts")
        assertEquals(t.getString("title"), BtrxScan.TITLE)
        assertEquals(t.getString("explanation"), BtrxScan.EXPLANATION)
        assertEquals(t.getString("modeActive"), BtrxScan.MODE_ACTIVE)
        assertEquals(t.getString("modePassive"), BtrxScan.MODE_PASSIVE)
        assertEquals(t.getString("modeNotScanning"), BtrxScan.MODE_NOT_SCANNING)
        assertEquals(t.getString("modeUnknown"), BtrxScan.MODE_UNKNOWN)
        assertEquals(t.getString("modeMismatchActiveAsked"), BtrxScan.MODE_MISMATCH_ACTIVE_ASKED)
        assertEquals(t.getString("modeMismatchPassiveAsked"), BtrxScan.MODE_MISMATCH_PASSIVE_ASKED)
        assertEquals(t.getString("waitingForLink"), BtrxScan.WAITING_FOR_LINK)
        assertEquals(t.getString("warnNoAck"), BtrxScan.WARN_NO_ACK)
        assertEquals(t.getString("warnRefused"), BtrxScan.WARN_REFUSED)
        assertEquals(t.getString("warnMismatchPassive"), BtrxScan.WARN_MISMATCH_PASSIVE)
        assertEquals(t.getString("warnMismatchActive"), BtrxScan.WARN_MISMATCH_ACTIVE)
        assertEquals(BtrxScan.WAITING_FOR_LINK, BtrxScan.statusText(true, BtrxScanMode.ACTIVE, waitingForLink = true))
        assertEquals(BtrxScan.MODE_MISMATCH_ACTIVE_ASKED, BtrxScan.statusText(true, BtrxScanMode.PASSIVE, false))
        assertEquals(BtrxScan.MODE_MISMATCH_PASSIVE_ASKED, BtrxScan.statusText(false, BtrxScanMode.ACTIVE, false))
        assertEquals(BtrxScan.MODE_ACTIVE, BtrxScan.statusText(true, BtrxScanMode.ACTIVE, false))
        assertTrue(BtrxScan.storedOrDefault(null))
        assertFalse(BtrxScan.storedOrDefault(false))
        assertEquals("btrx_active_scan", BtrxScan.PREF_KEY)
    }

    @Test fun advertisementFieldsAndLinesMatchTheFixture() {
        val rows = json.getJSONArray("ad")
        assertTrue(rows.length() >= 15)
        for (i in 0 until rows.length()) {
            val r = rows.getJSONObject(i)
            val info = BtrxDeviceInfoParser.parse(hex(r.getString("adv")), hex(r.getString("rsp")))
            val expect = r.getJSONObject("expect")
            assertEquals(r.getString("name"), str(expect, "name"), info.name)
            assertEquals(r.getString("name"), expect.getBoolean("nameShortened"), info.nameShortened)
            assertEquals(r.getString("name"), num(expect, "txPower"), info.txPower)
            assertEquals(r.getString("name"), num(expect, "appearance"), info.appearance)
            val svc = expect.getJSONArray("serviceData")
            assertEquals(r.getString("name"), svc.length(), info.serviceData.size)
            for (j in 0 until svc.length()) {
                val s = svc.getJSONObject(j)
                assertEquals(s.getInt("uuid"), info.serviceData[j].uuid16)
                assertArrayEquals(hex(s.getString("data")), info.serviceData[j].data)
            }
            assertEquals(r.getString("name"), str(r, "line"), BtrxDeviceInfoText.line(info))
        }
    }

    @Test fun appearanceCategoriesMatchTheFixture() {
        val cats = json.getJSONObject("appearanceCategories")
        val keys = cats.keys()
        var n = 0
        while (keys.hasNext()) {
            val key = keys.next()
            val value = key.removePrefix("0x").toInt(16)
            n++
            val line = BtrxDeviceInfoText.line(BtrxDeviceInfo(null, false, null, value, emptyList(), 0))
            assertEquals("Appearance: ${cats.getString(key)} ($key)", line)
            assertEquals(cats.getString(key), BtrxDeviceInfoText.appearance(value).substringAfter(": ").substringBefore(" ("))
        }
        assertTrue(n >= 13)
        val unknown = BtrxDeviceInfoText.line(BtrxDeviceInfo(null, false, null, 0x0941, emptyList(), 0))
        assertEquals("Appearance: 0x0941", unknown)
    }

    @Test fun storeMergesAcrossRotationDropsTheOldestAndReportsNameChanges() {
        val store = BtrxDeviceInfoStore()
        val galaxy = BtrxDeviceInfo("Galaxy S9", false, 4, null, emptyList(), 0)
        assertTrue(store.update(11, galaxy, 1_000))
        assertFalse(store.update(11, galaxy.copy(txPower = 9), 1_500))
        assertTrue(store.update(11, galaxy.copy(name = "Pixel"), 1_600))
        val later = BtrxDeviceInfo(
            null, false, -2, 0x40,
            listOf(BtrxDeviceInfo.ServiceData(0xFE9F, byteArrayOf(7))),
            0,
        )
        assertFalse(store.update(22, later, 2_000))
        val own = src(11, logicalId = 9)
        val rotated = src(22, logicalId = 9)
        val other = src(33, logicalId = 4)
        val merged = store.lookupFor(own, listOf(own, rotated, other))
        assertEquals("Pixel", merged!!.name)
        assertFalse(merged.nameShortened)
        assertEquals(-2, merged.txPower)
        assertEquals(0x40, merged.appearance)
        assertEquals(0xFE9F, merged.serviceData.single().uuid16)
        assertArrayEquals(byteArrayOf(7), merged.serviceData.single().data)
        assertEquals("Name: Pixel · TX power: -2 dBm · Appearance: phone (0x0040)", BtrxDeviceInfoText.line(merged))
        assertNull(store.lookupFor(other, listOf(own, rotated, other)))
        val alone = store.lookup(listOf(11))!!
        assertEquals("Pixel", alone.name)
        assertEquals(4, alone.txPower)
        assertNull(alone.appearance)
        assertEquals(
            "BTRX name: src=11 name=\"Pixel\" tx=4",
            BtrxDeviceInfoText.logLine(11, alone),
        )
        assertEquals(
            "BTRX name: src=22 tx=-2 appearance=0x0040",
            BtrxDeviceInfoText.logLine(22, later),
        )

        val capped = BtrxDeviceInfoStore()
        val blank = BtrxDeviceInfo(null, false, 1, null, emptyList(), 0)
        for (id in 1..BtrxDeviceInfoStore.CAP) assertFalse(capped.update(id, blank, id.toLong()))
        assertFalse(capped.update(BtrxDeviceInfoStore.CAP + 1, blank, (BtrxDeviceInfoStore.CAP + 1).toLong()))
        assertNull(capped.lookup(listOf(1)))
        assertEquals(1, capped.lookup(listOf(2))!!.txPower)
        assertTrue(capped.update(2, blank.copy(name = "Keep"), 10_000))
        assertFalse(capped.update(BtrxDeviceInfoStore.CAP + 2, blank, 400))
        assertNull(capped.lookup(listOf(3)))
        assertEquals("Keep", capped.lookup(listOf(2))!!.name)
        capped.clear()
        assertNull(capped.lookup(listOf(2)))
    }

    @Test fun advertNameBytesMatchTheFixture() {
        val rows = json.getJSONArray("ad")
        assertTrue(rows.length() >= 15)
        for (i in 0 until rows.length()) {
            val r = rows.getJSONObject(i)
            val ad = BtrxDetect2Fields.advertFromAd(hex(r.getString("adv")), hex(r.getString("rsp")), 0)
            val expect = r.getJSONObject("expect")
            val name = str(expect, "name")
            if (name == null) {
                assertEquals(r.getString("name"), 0, ad.name.size)
                assertFalse(r.getString("name"), ad.nameShortened)
            } else {
                assertArrayEquals(r.getString("name"), name.toByteArray(Charsets.UTF_8), ad.name)
                assertEquals(r.getString("name"), expect.getBoolean("nameShortened"), ad.nameShortened)
            }
        }
        assertNull(BtrxDetect2Fields.rssiDbm(127))
        assertNull(BtrxDetect2Fields.rssiDbm(-128))
        assertNull(BtrxDetect2Fields.rssiDbm(40))
        assertEquals(-127, BtrxDetect2Fields.rssiDbm(-127))
        assertEquals(20, BtrxDetect2Fields.rssiDbm(20))
    }

    @Test fun digestKeepsIdentityAndAShortenedNameDoesNotDowngrade() {
        val store = BtrxDeviceInfoStore()
        val full = BtrxDeviceInfo(
            "Pixel 7a", false, 4, 0x40,
            listOf(BtrxDeviceInfo.ServiceData(0xFE9F, byteArrayOf(7))),
            0,
        )
        assertTrue(store.update(7, full, 1_000))
        store.updateSignal(7, -61, -70, -55, 9, 1_000)
        assertFalse(store.update(7, BtrxDeviceInfo("Pix", true, null, null, emptyList(), 0), 2_000))
        val kept = store.lookup(listOf(7))!!
        assertEquals("Pixel 7a", kept.name)
        assertFalse(kept.nameShortened)
        assertEquals(4, kept.txPower)
        assertEquals(0x40, kept.appearance)
        assertEquals(0xFE9F, kept.serviceData.single().uuid16)
        assertArrayEquals(byteArrayOf(7), kept.serviceData.single().data)

        store.updateSignal(7, null, -66, null, 4, 3_000)
        val own = src(7, logicalId = 3)
        val sig = store.signalFor(own, listOf(own))!!
        assertEquals(-61, sig.rssiPortDbm)
        assertEquals(-66, sig.rssiStbdDbm)
        assertEquals(-55, sig.peakRssiDbm)
        assertEquals(4, sig.hits)
        assertEquals(3_000L, sig.seenMs)
        assertEquals("Pixel 7a", store.lookup(listOf(7))!!.name)

        store.updateSignal(99, -50, null, -40, 2, 4_000)
        val unknown = store.lookup(listOf(99))!!
        assertNull(unknown.name)
        assertNull(unknown.txPower)
        assertNull(unknown.appearance)
        assertTrue(unknown.serviceData.isEmpty())
        val only = store.lookupSignal(listOf(99))!!
        assertEquals(-50, only.rssiPortDbm)
        assertNull(only.rssiStbdDbm)
        assertEquals(-40, only.peakRssiDbm)
        assertEquals(2, only.hits)
        assertEquals(4_000L, only.seenMs)
    }

    @Test fun pushAdvertPassesTheSanitizedNameAndDigestsUpdateSignal() {
        val engine = RecordingEngine()
        val logs = ArrayList<String>()
        var wall = 8_000L
        val layer = BtrxBearingLayer(engine, monoUs = { 2_000_000L }, wallMs = { wall }, log = { logs += it })
        assertTrue(layer.start(BtrxBearingSettings(), trace = false, linkUp = false))
        val mac = byteArrayOf(9, 8, 7, 6, 5, 4)
        val meta = BtrxClient.RadioMeta(7, 1, -60, 5f, wall, false)

        layer.onFrame(P.Frame(1, P.DETECT, 1, 0, 0, detectPayload(mac)), meta, true, false)
        assertEquals(1, engine.ads.size)
        assertNull(engine.ads[0].name)
        assertFalse(engine.ads[0].nameShortened)

        val galaxy = hex("0201060a0947616c617879205339020a0403194000")
        wall = 9_000L
        layer.onFrame(
            P.Frame(1, P.DETECT2, 1, 0, 0, detect2Payload(listOf(
                fullRecord(mac, 2, galaxy, ByteArray(0), -61, -128, -55, 9, 0),
            ))),
            meta, true, false,
        )
        val named = engine.ads.last()
        assertArrayEquals("Galaxy S9".toByteArray(Charsets.UTF_8), named.name)
        assertFalse(named.nameShortened)
        val srcId = BtrxDetect2Fields.podSrcId(mac, 2)
        val own = src(srcId, logicalId = 0)
        val info = layer.deviceInfoFor(own, listOf(own))!!
        assertEquals("Galaxy S9", info.name)
        assertEquals(4, info.txPower)
        assertEquals(0x40, info.appearance)
        val sig = layer.signalFor(own, listOf(own))!!
        assertEquals(-61, sig.rssiPortDbm)
        assertNull(sig.rssiStbdDbm)
        assertEquals(-55, sig.peakRssiDbm)
        assertEquals(9, sig.hits)
        assertEquals(9_000L, sig.seenMs)
        assertEquals(1, logs.count { it.startsWith("BTRX name:") })

        val hash = BtrxDetect2Fields.infoHash(galaxy, ByteArray(0))
        wall = 10_000L
        layer.onFrame(
            P.Frame(1, P.DETECT2, 2, 0, 0, detect2Payload(listOf(
                digestRecord(mac, 2, hash, -128, -66, 127, 1, 3),
            ))),
            meta, true, false,
        )
        assertNull(engine.ads.last().name)
        assertEquals("Galaxy S9", layer.deviceInfoFor(own, listOf(own))!!.name)
        assertEquals(4, layer.deviceInfoFor(own, listOf(own))!!.txPower)
        val after = layer.signalFor(own, listOf(own))!!
        assertEquals(-61, after.rssiPortDbm)
        assertEquals(-66, after.rssiStbdDbm)
        assertEquals(-55, after.peakRssiDbm)
        assertEquals(4, after.hits)
        assertEquals(10_000L, after.seenMs)
        assertEquals(1, logs.count { it.startsWith("BTRX name:") })

        wall = 11_000L
        layer.onFrame(
            P.Frame(1, P.DETECT2, 3, 0, 0, detect2Payload(listOf(
                fullRecord(mac, 2, hex("0408506978"), ByteArray(0), -62, -67, -54, 2, 2),
            ))),
            meta, true, false,
        )
        assertArrayEquals("Pix".toByteArray(Charsets.UTF_8), engine.ads.last().name)
        assertTrue(engine.ads.last().nameShortened)
        assertEquals("Galaxy S9", layer.deviceInfoFor(own, listOf(own))!!.name)
        assertFalse(layer.deviceInfoFor(own, listOf(own))!!.nameShortened)
        assertEquals(1, logs.count { it.startsWith("BTRX name:") })

        val other = byteArrayOf(1, 1, 1, 1, 1, 2)
        wall = 12_000L
        layer.onFrame(
            P.Frame(1, P.DETECT2, 4, 0, 0, detect2Payload(listOf(
                digestRecord(other, 1, 0x1234, -48, -128, -44, 1, 0),
            ))),
            meta, true, false,
        )
        assertNull(engine.ads.last().name)
        val otherId = BtrxDetect2Fields.podSrcId(other, 1)
        val stranger = src(otherId, logicalId = 0)
        assertNull(layer.deviceInfoFor(stranger, listOf(stranger))!!.name)
        val strangerSig = layer.signalFor(stranger, listOf(stranger))!!
        assertEquals(-48, strangerSig.rssiPortDbm)
        assertNull(strangerSig.rssiStbdDbm)
        assertEquals(-44, strangerSig.peakRssiDbm)
        assertEquals(1, strangerSig.hits)

        val before = engine.ads.size
        val bad = fullRecord(mac, 2, galaxy, ByteArray(0), -40, -40, -40, 1, 1)
        bad[8] = (bad[8].toInt() xor 0xFF).toByte()
        wall = 13_000L
        layer.onFrame(P.Frame(1, P.DETECT2, 5, 0, 0, detect2Payload(listOf(bad))), meta, true, false)
        assertEquals(before, engine.ads.size)
        assertEquals("Galaxy S9", layer.deviceInfoFor(own, listOf(own))!!.name)
        assertTrue(logs.any { it.startsWith("DETECT2 info_hash mismatch:") })
        layer.stop()
    }

    private class RecordingEngine : BtrxBearingEngine {
        override val available = true
        data class Ad(val name: ByteArray?, val nameShortened: Boolean)
        val ads = ArrayList<Ad>()
        override fun create(incidentKey: ByteArray, fadeTotalS: Float, fadeShapeP: Float, lagTrace: Boolean) = 1L
        override fun destroy(handle: Long) {}
        override fun pushPose(handle: Long, tUs: Long, pushUs: Long, mask: Int, lat: Double, lon: Double, aglM: Float, yawTrueDeg: Float) = 0
        override fun pushSteer(handle: Long, payload: ByteArray, arrivalUs: Long, pushUs: Long, backlog: Boolean, logInput: Boolean) = 0
        override fun pushAdvert(
            handle: Long, arrivalUs: Long, windowEndMs: Int, ageMs: Int, macLsbFirst: ByteArray,
            addrType: Int, podClass: Int, companyId: Int, uuid16: Int, mfg: ByteArray, fpHash: Int,
            rssiPort: Int, rssiStbd: Int, name: ByteArray?, nameShortened: Boolean,
        ): Int {
            ads += Ad(name?.copyOf(), nameShortened)
            return 0
        }
        override fun pushTimeSync(handle: Long, t1HostUs: Long, t2PodMs: Long, t3PodMs: Long, t4HostUs: Long) = 0
        override fun pushHealth(handle: Long, hostUs: Long, payload: ByteArray, out: LongArray) = 0
        override fun noteConnected(handle: Long, hostUs: Long) = 0
        override fun noteRendered(handle: Long, seq: Long, hostUs: Long) = 0
        override fun setSourceFlags(handle: Long, keys: LongArray, mask: Int, value: Int) = 0
        override fun setFade(handle: Long, totalS: Float, shapeP: Float) = 0
        override fun setStableSrcIds(handle: Long, stable: Boolean) = 0
        override fun reset(handle: Long, what: Int, key: Long) = 0
        override fun setFocus(handle: Long, key: Long) = 0
        override fun tick(handle: Long, nowUs: Long) = 0
        override fun copySnapshot(handle: Long, rgba: java.nio.ByteBuffer, fine: java.nio.ByteBuffer?, trail: DoubleArray?, keys: LongArray, shortIds: ByteArray, meta: DoubleArray) = 0
        override fun copyStats(handle: Long, out: DoubleArray) = 0
        override fun sourcesAt(handle: Long, lat: Double, lon: Double, radiusM: Float, out: IntArray) = 0
        override fun halfStrengthS(totalS: Float, shapeP: Float) = 1f
        override fun drainLog(handle: Long): String? = null
        override fun logInput(handle: Long, line: String) {}
    }

    private fun detectPayload(mac: ByteArray): ByteArray {
        val p = ByteArray(P.DETECT_HEADER_LEN + P.DETECT_RECORD_LEN)
        p[10] = 1
        mac.copyInto(p, P.DETECT_HEADER_LEN + 3)
        p[P.DETECT_HEADER_LEN + 9] = 2
        p[P.DETECT_HEADER_LEN + 10] = (-40).toByte()
        p[P.DETECT_HEADER_LEN + 11] = (-42).toByte()
        return p
    }

    private fun detect2Payload(records: List<ByteArray>): ByteArray {
        val body = records.fold(ByteArray(0)) { a, b -> a + b }
        val p = ByteArray(P.DETECT2_HDR_LEN + body.size)
        P.putU32(p, 0, 1000)
        p[10] = records.size.toByte()
        body.copyInto(p, P.DETECT2_HDR_LEN)
        return p
    }

    private fun fullRecord(
        mac: ByteArray, addrType: Int, adv: ByteArray, rsp: ByteArray,
        rssiPort: Int, rssiStbd: Int, peak: Int, hitsPort: Int, hitsStbd: Int,
    ): ByteArray {
        val size = 20 + adv.size + rsp.size
        val r = ByteArray(size)
        r[0] = (size - 1).toByte()
        r[1] = (addrType or P.D2_FULL).toByte()
        mac.copyInto(r, 2)
        val hash = BtrxDetect2Fields.infoHash(adv, rsp)
        r[8] = (hash and 0xFF).toByte()
        r[9] = ((hash ushr 8) and 0xFF).toByte()
        r[13] = rssiPort.toByte()
        r[14] = rssiStbd.toByte()
        r[15] = peak.toByte()
        r[16] = hitsPort.toByte()
        r[17] = hitsStbd.toByte()
        r[18] = adv.size.toByte()
        adv.copyInto(r, 19)
        r[19 + adv.size] = rsp.size.toByte()
        rsp.copyInto(r, 20 + adv.size)
        return r
    }

    private fun digestRecord(
        mac: ByteArray, addrType: Int, infoHash: Int,
        rssiPort: Int, rssiStbd: Int, peak: Int, hitsPort: Int, hitsStbd: Int,
    ): ByteArray {
        val r = ByteArray(P.DETECT2_DIGEST_LEN)
        r[0] = (P.DETECT2_DIGEST_LEN - 1).toByte()
        r[1] = addrType.toByte()
        mac.copyInto(r, 2)
        r[8] = (infoHash and 0xFF).toByte()
        r[9] = ((infoHash ushr 8) and 0xFF).toByte()
        r[13] = rssiPort.toByte()
        r[14] = rssiStbd.toByte()
        r[15] = peak.toByte()
        r[16] = hitsPort.toByte()
        r[17] = hitsStbd.toByte()
        return r
    }

    private fun src(srcId: Int, logicalId: Int) = BtrxBearingSource(
        index = 0, key = srcId.toLong(), shortId = "AbCdEf", provisional = false, devClass = 1, rgb = 0,
        flags = 0, firstHeardUs = 0, lastHeardUs = 0, reportsIn = 1, reportsUsed = 1, reportsInWindow = 1,
        peakAlpha = 0f, estimate = null, latestRay = null, srcId = srcId, logicalId = logicalId,
    )
}
