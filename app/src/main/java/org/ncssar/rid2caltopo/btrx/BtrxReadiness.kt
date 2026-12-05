package org.ncssar.rid2caltopo.btrx

import java.util.Locale

/**
 * Pre-flight readiness (RC-31). Pure: no radio, clock, or UI. Android and iOS share the
 * check ids, numbers, and the strings below. [evaluate] does not block takeoff.
 *
 * Grace: for [GRACE_MS] after pair or adopt, `imu_ok`, `imu_mount`, and `link` stay
 * unknown until a STEER arrives. A missing STEER after that is a `link` fail.
 * STEER bit 6 is ignored when the Drone Pod build is known and older than [BUILD_MOUNT].
 */
object BtrxReadiness {
    const val GRACE_MS = 3_000L
    const val STEER_FRESH_S = 10f
    const val YAW_FRESH_S = 3f
    const val CABLE_AGE_S = 10
    const val RSSI_WEAK_DBM = -110
    const val BUILD_DESK = 0x0100
    const val BUILD_MOUNT = 0x0102
    const val BUILD_HEALTH_CAL = 0x010F

    const val ID_DESK_LINK = "desk_link"
    const val ID_POD_PAIR = "pod_pair"
    const val ID_FIRMWARE = "firmware"
    const val ID_FIRMWARE_OLD = "firmware_old"
    const val ID_DESK_FIRMWARE = "desk_firmware"
    const val ID_IMU_OK = "imu_ok"
    const val ID_IMU_MOUNT = "imu_mount"
    const val ID_IMU_REMOUNT = "imu_remount"
    const val ID_IMU_ROLL = "imu_roll"
    const val ID_HEADING = "heading"
    const val ID_SCAN = "scan"
    const val ID_MUTES = "mutes"
    const val ID_LINK = "link"
    const val ID_LINK_WEAK = "link_weak"
    const val ID_CABLE = "cable"
    const val ID_CLOCK = "clock"
    const val ID_IMU_COMPASS = "imu_compass"

    const val BADGE_READY = "BTRX ready"
    const val NOT_READY_TITLE = "BTRX is not ready for flight"
    const val CALIBRATE = "Calibrate IMU"

    const val SHORT_DESK = "Desk Pod not connected"
    const val SHORT_POD = "no Drone Pod"
    const val SHORT_FIRMWARE = "pod firmware too old"
    const val SHORT_FIRMWARE_OLD = "pod firmware older than 0x010f"
    const val SHORT_DESK_FIRMWARE = "Desk Pod firmware too old"
    const val SHORT_IMU_OK = "IMU not answering"
    const val SHORT_IMU_MOUNT = "IMU not calibrated"
    const val SHORT_IMU_REMOUNT = "repeat IMU mount cal"
    const val SHORT_ROLL = "pod roll looks wrong"
    const val SHORT_HEADING = "no aircraft heading"
    const val SHORT_SCAN_NO_ACK = "scan not confirmed"
    const val SHORT_SCAN_REFUSED = "scan refused"
    const val SHORT_SCAN_OFF = "active scan off"
    const val SHORT_SCAN_MISMATCH = "scan mismatch"
    const val SHORT_MUTES = "pod mute not accepted"
    const val SHORT_LINK = "no Drone Pod reports"
    const val SHORT_LINK_WEAK = "radio link weak"
    const val SHORT_CABLE = "pod boards not talking"
    const val SHORT_CLOCK = "pod clock not synced"
    const val SHORT_COMPASS = "compass not calibrated"

    const val TEXT_DESK = "Desk Pod not connected. Turn the Desk Pod on and wait until the link is ready."
    const val TEXT_POD = "No Drone Pod is paired. Pair or adopt the Drone Pod on the Desk Pod screen before flight."
    const val TEXT_IMU_OK = "The Drone Pod IMU is not answering. Bearings cannot use attitude. Check the IMU board and the cable between the two Drone Pod boards."
    const val TEXT_IMU_MOUNT = "Drone Pod IMU is not calibrated (mount). Bearings will be less accurate. On the Desk Pod screen, set the pod level and still, tap Calibrate, then tip the starboard side down 15\u201330\u00b0 when asked. Do this once after the lid goes on, and again if the IMU board is refitted. Motors off, on the bench \u2014 not in flight."
    const val TEXT_IMU_REMOUNT = "The Drone Pod asks you to repeat the level and starboard steps (the chip's accelerometer offsets moved). Use Calibrate on the Desk Pod screen."
    /** Replaces the RC-30 roll sentence. The bearing status line uses this same text. */
    const val IMU_ROLL_TEXT = "Drone Pod roll looks wrong (IMU not calibrated?). Roll is ignored for bearings. Calibrate the IMU on the Desk Pod screen: pod level and still, tap Calibrate, then tip the starboard side down 15\u201330\u00b0 when asked."
    const val TEXT_HEADING_NO_VIDEO = "No heading from the aircraft: no live drone video is on. Open the live stream of the drone carrying the Drone Pod; bearings need that heading."
    const val TEXT_HEADING_NO_DESIGNATOR = "No heading from the aircraft. On the live stream of the drone carrying the Drone Pod, tap \"Drone Pod is on this drone\"."
    const val TEXT_HEADING_NO_YAW = "No heading from the aircraft (the live video has no yaw). Keep that camera stream on; bearings need that heading."
    const val TEXT_SCAN_NO_ACK = "The Drone Pod did not confirm the scanning change; it may still scan the other way. On the Desk Pod screen, turn Active scanning on and wait for the pod to confirm."
    const val TEXT_SCAN_REFUSED = "The Drone Pod refused the scanning change. On the Desk Pod screen, turn Active scanning on again."
    const val TEXT_SCAN_OFF = "The Drone Pod is not using active scanning, so some Remote ID advertisements may be missed. On the Desk Pod screen, turn Active scanning on and wait for the pod to confirm."
    const val TEXT_SCAN_MISMATCH = "The Drone Pod reports active scanning, not the passive scanning you chose."
    const val TEXT_LINK_YET = "No reports from the Drone Pod yet. Check that the Drone Pod is on, in range of the Desk Pod, and paired."
    const val TEXT_CABLE = "The Drone Pod's port board (IMU) is not answering the starboard board. Check the cable between the two boards."
    const val TEXT_CLOCK = "The Drone Pod clock is not synced to the Desk Pod. Bearings may be mistimed. Wait a few seconds; if it stays unsynced, re-pair the pods."
    const val TEXT_COMPASS = "Drone Pod compass is not calibrated (or not trusted). On the Desk Pod screen, start a compass session with the pod fitted to the drone, outdoors, motors off, away from vehicles and steel, then slowly turn the drone through figure-eights and quarter turns until it saves (about 2 minutes)."

    const val RESULT_PASS = "pass"
    const val RESULT_FAIL = "fail"
    const val RESULT_UNKNOWN = "unknown"
    const val RESULT_ADVISORY = "advisory"

    /** Ids whose presence offers "Calibrate IMU" on the Desk Pod card. */
    val CALIBRATE_IDS = setOf(ID_IMU_MOUNT, ID_IMU_ROLL, ID_IMU_REMOUNT, ID_IMU_COMPASS)

    private val CHECK_ORDER = listOf(
        ID_DESK_LINK, ID_POD_PAIR, ID_FIRMWARE, ID_FIRMWARE_OLD, ID_DESK_FIRMWARE,
        ID_IMU_OK, ID_IMU_MOUNT, ID_IMU_REMOUNT, ID_IMU_ROLL, ID_HEADING, ID_SCAN,
        ID_MUTES, ID_LINK, ID_LINK_WEAK, ID_CABLE, ID_CLOCK, ID_IMU_COMPASS,
    )

    data class Input(
        val nowMs: Long = 0L,
        val deskReady: Boolean = false,
        val paired: Boolean = false,
        /** Milliseconds since pair or adopt. 0 when unpaired. */
        val pairedAgeMs: Long = 0L,
        val droneBuild: Int? = null,
        val deskBuild: Int? = null,
        /** Null when no STEER has arrived. */
        val steerAgeS: Float? = null,
        val steerImuOk: Boolean? = null,
        /** STEER flags bit 6. Null when no STEER has arrived. */
        val steerImuCal: Boolean? = null,
        val rollDistrusted: Boolean = false,
        /**
         * From an ACK or HEALTH flags bit 0, else STEER bit 6 when that bit is usable.
         * Null when none of those have been seen.
         */
        val mountCalibrated: Boolean? = null,
        val compassSaved: Boolean? = null,
        val compassTrusted: Boolean? = null,
        val repeatPartA: Boolean? = null,
        /** 63-byte HEALTH imu_cal, a 20-byte ACK, or an ORIENT. */
        val hasBno055: Boolean = false,
        val yawAgeS: Float? = null,
        val hasDesignator: Boolean = false,
        val liveStreams: Int = 0,
        val activeScanRequested: Boolean = true,
        /** [BtrxScan.WARN_NO_ACK], [BtrxScan.WARN_REFUSED], a mismatch warning, or null. */
        val scanWarning: String? = null,
        val healthScanMode: BtrxScanMode = BtrxScanMode.UNKNOWN,
        /** Last SCAN_CFG_ACK said active. Null when no ack has arrived. */
        val scanAckedActive: Boolean? = null,
        /**
         * True while SCAN_CFG is still inside its ack timeout (including the one retry)
         * and [scanWarning] is not set yet. That scan check stays unknown.
         */
        val scanAwaitingAck: Boolean = false,
        val muteWarnings: List<String> = emptyList(),
        /** Desk Pod HEALTH LoRa RSSI. 0 or null means none heard. Not the phone's BLE RSSI. */
        val deskLoraRssi: Int? = null,
        val deskLoraSnr: Int? = null,
        val podBMissing: Boolean = false,
        /** Null when unknown or 0xFFFF (never). */
        val bLinkAgeS: Int? = null,
        val clockUnsynced: Boolean = false,
        /** Null when no Drone Pod HEALTH has arrived. Informational for cable and clock. */
        val droneHealthAgeS: Float? = null,
        /** Null when no Drone Pod HEALTH has arrived. False when that HEALTH says imu_ok == 0. */
        val healthImuOk: Boolean? = null,
        val healthImuMissing: Boolean = false,
    ) {
        val steerFresh: Boolean get() = steerAgeS != null && steerAgeS <= STEER_FRESH_S
    }

    data class Item(val id: String, val severity: String, val short: String, val text: String)

    /** One check's latest result, including unknowns, so [Report.logTransitions] can diff them. */
    data class Check(val id: String, val result: String, val text: String)

    data class Report(
        val ready: Boolean,
        val fails: List<Item>,
        val advisories: List<Item>,
        val badge: String,
        val bannerTitle: String?,
        val bannerBody: String?,
        val checks: List<Check>,
    ) {
        /**
         * Lines for checks whose result changed, including the first observation, then a
         * `BBREADY ready=` line when [ready] flips (including the first report).
         */
        fun logTransitions(previous: Report?): List<String> {
            val prior = previous?.checks?.associateBy { it.id } ?: emptyMap()
            val lines = ArrayList<String>()
            for (c in checks) {
                val before = prior[c.id]
                if (before == null || before.result != c.result || before.text != c.text) {
                    val shown = if (c.result == RESULT_FAIL || c.result == RESULT_ADVISORY) c.text else "-"
                    lines += "BBREADY check=${c.id} result=${c.result} text=$shown"
                }
            }
            if (previous == null || previous.ready != ready) {
                val ids = fails.map { it.id }.distinct()
                lines += "BBREADY ready=${if (ready) 1 else 0} fails=${if (ids.isEmpty()) "-" else ids.joinToString(",")}"
            }
            return lines
        }
    }

    /**
     * Session dismiss of the map banner. [dismissed] is the fail-id set that was showing
     * when the pilot tapped ×. [previousIds] is the fail-id set from the last report, so an
     * id that leaves can be dropped and will show again if it returns.
     */
    data class DismissState(
        val dismissed: Set<String> = emptySet(),
        val previousIds: Set<String> = emptySet(),
    )

    fun evaluate(input: Input): Report {
        val pod = input.deskReady && input.paired
        val grace = pod && input.pairedAgeMs < GRACE_MS && input.steerAgeS == null
        val bit6Usable = input.droneBuild == null || input.droneBuild >= BUILD_MOUNT
        val outcomes = LinkedHashMap<String, Outcome>()

        outcomes[ID_DESK_LINK] = if (input.deskReady) pass(ID_DESK_LINK) else fail(ID_DESK_LINK, SHORT_DESK, TEXT_DESK)

        outcomes[ID_POD_PAIR] = when {
            !input.deskReady -> unknown(ID_POD_PAIR)
            !input.paired -> fail(ID_POD_PAIR, SHORT_POD, TEXT_POD)
            else -> pass(ID_POD_PAIR)
        }

        outcomes[ID_FIRMWARE] = when {
            !pod -> unknown(ID_FIRMWARE)
            input.droneBuild == null -> unknown(ID_FIRMWARE)
            input.droneBuild < BUILD_MOUNT -> fail(ID_FIRMWARE, SHORT_FIRMWARE, firmwareTooOld(input.droneBuild))
            else -> pass(ID_FIRMWARE)
        }
        outcomes[ID_FIRMWARE_OLD] = when {
            !pod || input.droneBuild == null -> unknown(ID_FIRMWARE_OLD)
            input.droneBuild >= BUILD_MOUNT && input.droneBuild < BUILD_HEALTH_CAL ->
                advisory(ID_FIRMWARE_OLD, SHORT_FIRMWARE_OLD, firmwareOld(input.droneBuild))
            else -> unknown(ID_FIRMWARE_OLD)
        }
        outcomes[ID_DESK_FIRMWARE] = when {
            input.deskBuild == null -> unknown(ID_DESK_FIRMWARE)
            input.deskBuild < BUILD_DESK -> fail(ID_DESK_FIRMWARE, SHORT_DESK_FIRMWARE, deskFirmware(input.deskBuild))
            else -> pass(ID_DESK_FIRMWARE)
        }

        val steerBad = input.steerAgeS != null && input.steerImuOk == false
        val healthBad = input.healthImuOk == false || input.healthImuMissing
        val steerGood = input.steerAgeS != null && input.steerImuOk == true
        val healthGood = input.healthImuOk == true && !input.healthImuMissing
        outcomes[ID_IMU_OK] = when {
            !pod || grace -> unknown(ID_IMU_OK)
            steerBad || healthBad -> fail(ID_IMU_OK, SHORT_IMU_OK, TEXT_IMU_OK)
            steerGood || healthGood -> pass(ID_IMU_OK)
            else -> unknown(ID_IMU_OK)
        }

        val bit6Clear = bit6Usable && input.steerAgeS != null && input.steerImuCal == false
        outcomes[ID_IMU_MOUNT] = when {
            !pod || grace -> unknown(ID_IMU_MOUNT)
            input.mountCalibrated == false || bit6Clear -> fail(ID_IMU_MOUNT, SHORT_IMU_MOUNT, TEXT_IMU_MOUNT)
            input.mountCalibrated == true || (bit6Usable && input.steerImuCal == true) -> pass(ID_IMU_MOUNT)
            else -> unknown(ID_IMU_MOUNT)
        }
        val mountKnownGood = outcomes[ID_IMU_MOUNT]?.result == RESULT_PASS
        outcomes[ID_IMU_REMOUNT] = when {
            !pod -> unknown(ID_IMU_REMOUNT)
            input.repeatPartA == true && mountKnownGood -> advisory(ID_IMU_REMOUNT, SHORT_IMU_REMOUNT, TEXT_IMU_REMOUNT)
            else -> unknown(ID_IMU_REMOUNT)
        }

        outcomes[ID_IMU_ROLL] = when {
            !pod -> unknown(ID_IMU_ROLL)
            input.rollDistrusted -> fail(ID_IMU_ROLL, SHORT_ROLL, IMU_ROLL_TEXT)
            else -> pass(ID_IMU_ROLL)
        }

        outcomes[ID_HEADING] = when {
            !pod -> unknown(ID_HEADING)
            input.yawAgeS != null && input.yawAgeS <= YAW_FRESH_S -> pass(ID_HEADING)
            input.liveStreams <= 0 -> fail(ID_HEADING, SHORT_HEADING, TEXT_HEADING_NO_VIDEO)
            !input.hasDesignator -> fail(ID_HEADING, SHORT_HEADING, TEXT_HEADING_NO_DESIGNATOR)
            else -> fail(ID_HEADING, SHORT_HEADING, TEXT_HEADING_NO_YAW)
        }

        outcomes[ID_SCAN] = scanOutcome(input, pod)
        outcomes[ID_MUTES] = when {
            !pod -> unknown(ID_MUTES)
            input.muteWarnings.isEmpty() -> pass(ID_MUTES)
            else -> fail(ID_MUTES, SHORT_MUTES, input.muteWarnings.joinToString(" "))
        }

        outcomes[ID_LINK] = when {
            !pod || grace -> unknown(ID_LINK)
            input.steerAgeS == null -> fail(ID_LINK, SHORT_LINK, TEXT_LINK_YET)
            input.steerAgeS > STEER_FRESH_S -> fail(ID_LINK, SHORT_LINK, linkAge(input.steerAgeS))
            else -> pass(ID_LINK)
        }
        val rssi = input.deskLoraRssi
        val weak = rssi != null && rssi != 0 && (rssi <= RSSI_WEAK_DBM || (input.deskLoraSnr != null && input.deskLoraSnr <= 0))
        outcomes[ID_LINK_WEAK] = when {
            !pod -> unknown(ID_LINK_WEAK)
            weak -> fail(ID_LINK_WEAK, SHORT_LINK_WEAK, linkWeak(rssi!!))
            rssi != null -> pass(ID_LINK_WEAK)
            else -> unknown(ID_LINK_WEAK)
        }

        val cableBad = input.podBMissing || (input.bLinkAgeS != null && input.bLinkAgeS > CABLE_AGE_S)
        outcomes[ID_CABLE] = when {
            !pod -> unknown(ID_CABLE)
            cableBad -> fail(ID_CABLE, SHORT_CABLE, TEXT_CABLE)
            input.droneHealthAgeS == null && input.bLinkAgeS == null && !input.podBMissing -> unknown(ID_CABLE)
            else -> pass(ID_CABLE)
        }
        outcomes[ID_CLOCK] = when {
            !pod -> unknown(ID_CLOCK)
            input.clockUnsynced -> fail(ID_CLOCK, SHORT_CLOCK, TEXT_CLOCK)
            input.droneHealthAgeS == null -> unknown(ID_CLOCK)
            else -> pass(ID_CLOCK)
        }

        val mountBlocksCompass = outcomes[ID_IMU_MOUNT]?.result == RESULT_FAIL
        val compassBad = input.compassSaved == false || input.compassTrusted == false
        val compassGood = input.compassSaved == true && input.compassTrusted == true
        outcomes[ID_IMU_COMPASS] = when {
            !pod || !input.hasBno055 || mountBlocksCompass -> unknown(ID_IMU_COMPASS)
            compassBad -> fail(ID_IMU_COMPASS, SHORT_COMPASS, TEXT_COMPASS)
            compassGood -> pass(ID_IMU_COMPASS)
            else -> unknown(ID_IMU_COMPASS)
        }

        val checks = CHECK_ORDER.map { id ->
            val o = outcomes.getValue(id)
            Check(id, o.result, o.item?.text ?: "-")
        }
        val fails = ArrayList<Item>()
        val advisories = ArrayList<Item>()
        for (id in CHECK_ORDER) {
            val o = outcomes.getValue(id)
            val item = o.item ?: continue
            if (o.result == RESULT_FAIL) {
                if (id == ID_MUTES && input.muteWarnings.size > 1) {
                    input.muteWarnings.forEach { fails += Item(ID_MUTES, RESULT_FAIL, SHORT_MUTES, it) }
                } else fails += item
            } else if (o.result == RESULT_ADVISORY) advisories += item
        }
        val ready = fails.isEmpty()
        val badge = if (ready) BADGE_READY else "BTRX: ${fails.first().short}"
        val title = if (ready) null else NOT_READY_TITLE
        val body = if (ready) null else fails.joinToString("\n") { it.text }
        return Report(ready, fails, advisories, badge, title, body, checks)
    }

    /**
     * Map chip overlay. Null stays hidden. Inactive and connecting keep [existing].
     * An active "BTRX: Active" with a ready report becomes [BADGE_READY]. A desk-pod
     * restart notice stays while ready. Any active chip with fails uses the readiness badge.
     */
    fun chip(existing: BtrxMapStatus.Status?, report: Report): BtrxMapStatus.Status? {
        if (existing == null || !existing.active) return existing
        val restart = existing.text.startsWith(BtrxMapStatus.ACTIVE_PREFIX) && existing.text != BtrxMapStatus.ACTIVE_NO_REPORTS
        if (report.ready) {
            if (restart) return existing
            if (existing.text == BtrxMapStatus.ACTIVE) return BtrxMapStatus.Status(BADGE_READY, active = true, warning = false)
            return existing
        }
        if (report.fails.isNotEmpty()) return BtrxMapStatus.Status(report.badge, active = true, warning = true)
        return existing
    }

    /**
     * Drop fail ids that are no longer failing, and forget the dismiss set once the report
     * is ready. A new id is not a subset of what was dismissed, so the banner shows again.
     */
    fun advanceDismiss(state: DismissState, report: Report): DismissState {
        if (report.ready || report.fails.isEmpty()) return DismissState()
        val ids = report.fails.map { it.id }.toSet()
        val left = state.previousIds - ids
        return DismissState(dismissed = state.dismissed - left, previousIds = ids)
    }

    /** True while the current fail ids are not a subset of [dismissed]. */
    fun bannerVisible(report: Report, dismissed: Set<String>): Boolean {
        if (report.fails.isEmpty()) return false
        val ids = report.fails.map { it.id }.toSet()
        return !ids.all { it in dismissed }
    }

    private data class Outcome(val result: String, val item: Item?)

    private fun pass(id: String) = Outcome(RESULT_PASS, null)
    private fun unknown(id: String) = Outcome(RESULT_UNKNOWN, null)
    private fun fail(id: String, short: String, text: String) = Outcome(RESULT_FAIL, Item(id, RESULT_FAIL, short, text))
    private fun advisory(id: String, short: String, text: String) = Outcome(RESULT_ADVISORY, Item(id, RESULT_ADVISORY, short, text))

    private fun scanOutcome(input: Input, pod: Boolean): Outcome {
        if (!pod) return unknown(ID_SCAN)
        val warning = input.scanWarning
        if (warning == BtrxScan.WARN_NO_ACK) return fail(ID_SCAN, SHORT_SCAN_NO_ACK, TEXT_SCAN_NO_ACK)
        if (warning == BtrxScan.WARN_REFUSED) return fail(ID_SCAN, SHORT_SCAN_REFUSED, TEXT_SCAN_REFUSED)
        val passive = input.healthScanMode == BtrxScanMode.PASSIVE || input.healthScanMode == BtrxScanMode.NOT_SCANNING
        val settled = !input.scanAwaitingAck && input.scanAckedActive != null
        if (warning == BtrxScan.WARN_MISMATCH_PASSIVE || (input.activeScanRequested && passive && settled)) {
            return fail(ID_SCAN, SHORT_SCAN_OFF, TEXT_SCAN_OFF)
        }
        if (warning == BtrxScan.WARN_MISMATCH_ACTIVE ||
            (!input.activeScanRequested && input.healthScanMode == BtrxScanMode.ACTIVE && settled)
        ) {
            return fail(ID_SCAN, SHORT_SCAN_MISMATCH, TEXT_SCAN_MISMATCH)
        }
        if (input.scanAwaitingAck) return unknown(ID_SCAN)
        if (input.activeScanRequested && input.scanAckedActive != true && input.healthScanMode != BtrxScanMode.ACTIVE) {
            return unknown(ID_SCAN)
        }
        return pass(ID_SCAN)
    }

    private fun hex4(build: Int): String = "0x%04x".format(Locale.US, build)

    private fun firmwareTooOld(build: Int): String =
        "Drone Pod firmware ${hex4(build)} is too old for IMU calibration and these bearings. Update the Drone Pod to 0x0102 or later (0x010F recommended, so the app can read calibration status from HEALTH)."

    private fun firmwareOld(build: Int): String =
        "Drone Pod firmware ${hex4(build)} works, but 0x010f or later reports IMU calibration in HEALTH. Update when you can."

    private fun deskFirmware(build: Int): String =
        "Desk Pod firmware ${hex4(build)} is older than this app supports. Update the Desk Pod to 0x0100 or later."

    private fun linkAge(ageS: Float): String =
        "No reports from the Drone Pod for ${ageS.toInt().coerceAtLeast(0)} s. Check that the Drone Pod is on, in range of the Desk Pod, and paired."

    private fun linkWeak(rssi: Int): String =
        "The radio link to the Drone Pod is weak (RSSI $rssi dBm). Stay closer, or check the antennas, before relying on detections."
}
