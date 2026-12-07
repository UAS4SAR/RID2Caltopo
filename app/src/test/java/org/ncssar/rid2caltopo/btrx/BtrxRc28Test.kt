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

    private fun src(srcId: Int, logicalId: Int) = BtrxBearingSource(
        index = 0, key = srcId.toLong(), shortId = "AbCdEf", provisional = false, devClass = 1, rgb = 0,
        flags = 0, firstHeardUs = 0, lastHeardUs = 0, reportsIn = 1, reportsUsed = 1, reportsInWindow = 1,
        peakAlpha = 0f, estimate = null, latestRay = null, srcId = srcId, logicalId = logicalId,
    )
}
