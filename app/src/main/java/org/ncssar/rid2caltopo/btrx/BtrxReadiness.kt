package org.ncssar.rid2caltopo.btrx

import java.util.Locale

/**
 * Pre-flight readiness (RC-32). Pure: no radio, clock, or UI. Android and iOS share the
 * check ids, numbers, and the strings below. [evaluate] does not block takeoff.
 *
 * Grace: for [GRACE_MS] after pair or adopt, `imu_ok`, `imu_mount`, and `link` stay
 * unknown until a STEER arrives. A missing STEER after that is a `link` fail.
 * `imu_ok` after that grace follows Drone Pod HEALTH only. A HEALTH older than
 * [HEALTH_STALE_S] is unknown. Attitude freshness stays on the bearing path.
 * STEER bit 6 is ignored when the Drone Pod build is known and older than [BUILD_MOUNT].
 */
object BtrxReadiness {
    const val GRACE_MS = 3_000L
    const val STEER_FRESH_S = 10f
    const val YAW_FRESH_S = 3f
    const val CABLE_AGE_S = 10
    /** Drone Pod HEALTH older than this makes `imu_ok` unknown. HEALTH is about once a minute. */
    const val HEALTH_STALE_S = 150f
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
    const val ID_IMU_COMPASS_LIVE = "imu_compass_live"

    const val BADGE_READY = "BTRX ready"
    const val NOT_READY_TITLE = "BTRX is not ready for flight"
    const val ADVISORY_TITLE = "BTRX advisory"
    const val CALIBRATE = "Calibrate IMU"
    const val START_COMPASS = "Start compass session"
    const val BEFORE_FLIGHT = "Before flight"

    const val SHORT_DESK = "Desk Pod not connected"
    const val SHORT_POD = "no Drone Pod"
    const val SHORT_FIRMWARE = "pod firmware too old"
    /** Map chip when the paired pod is older than build 0x0111. */
    const val SHORT_POD_FIRMWARE = "Pod firmware too old"
    const val SHORT_FIRMWARE_OLD = "pod firmware older than 0x010f"
    const val SHORT_DESK_FIRMWARE = "Desk Pod firmware too old"
    const val SHORT_IMU_OK = "IMU not answering"
    const val SHORT_IMU_MOUNT = "IMU not calibrated"
    const val SHORT_IMU_REMOUNT = "repeat IMU mount cal"
    const val SHORT_ROLL = "pod roll looks wrong"
    const val SHORT_ROLL_IGNORED = "pod roll ignored"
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
    const val SHORT_COMPASS_LIVE = "compass disturbed"

    const val TEXT_DESK = "Desk Pod not connected. Turn the Desk Pod on and wait until the link is ready."
    /** Desk link was READY earlier this session and is not READY now. Short text stays [SHORT_DESK]. */
    const val TEXT_DESK_LOST = "Desk Pod link lost. Reconnecting..."
    const val TEXT_POD = "No Drone Pod is paired. Pair or adopt the Drone Pod on the Desk Pod screen before flight."
    const val TEXT_IMU_OK = "The Drone Pod IMU is not answering. Bearings cannot use attitude. Check the IMU board."
    const val TEXT_IMU_MOUNT = "Drone Pod IMU is not calibrated (mount). Bearings will be less accurate. On the Desk Pod screen, set the pod level and still, tap Calibrate, then tip the starboard side down 15\u201330\u00b0 when asked. Do this once after the lid goes on, and again if the IMU board is refitted. Motors off, on the bench \u2014 not in flight."
    const val TEXT_IMU_REMOUNT = "The Drone Pod asks you to repeat the level and starboard steps (the chip's accelerometer offsets moved). Use Calibrate on the Desk Pod screen."
    /** Uncalibrated-mount roll fail. The bearing status line uses [rollText] for all three. */
    const val IMU_ROLL_TEXT = "Drone Pod roll looks wrong (IMU not calibrated?). Roll is ignored for bearings. Calibrate the IMU on the Desk Pod screen: pod level and still, tap Calibrate, then tip the starboard side down 15\u201330\u00b0 when asked."
    const val TEXT_ROLL_FLIGHT = "Drone Pod roll data unusable in flight (likely vibration); bearings use heading only. Recalibrating won't fix this."
    const val TEXT_ROLL_GROUND = "Drone Pod roll data looks wrong with the aircraft on the ground (pod loose or tipped?). Check the pod is fitted flat and still. Recalibrating is only needed if the IMU board was refitted."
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
    const val TEXT_COMPASS = "Drone Pod compass is not calibrated. On the Desk Pod screen, start a compass session with the pod fitted to the drone, outdoors, motors off, away from vehicles and steel, then slowly turn the drone through figure-eights and quarter turns until it saves (about 2 minutes)."
    const val TEXT_COMPASS_LIVE_AIR = "Drone Pod compass reading is disturbed in flight (motors and battery). Heading from the drone video is used for bearings."
    const val TEXT_COMPASS_LIVE_GROUND = "Drone Pod compass reading is disturbed here. Move away from vehicles and steel. Heading from the drone video is used for bearings either way."

    const val RESULT_PASS = "pass"
    const val RESULT_FAIL = "fail"
    const val RESULT_UNKNOWN = "unknown"
    const val RESULT_ADVISORY = "advisory"

    /**
     * Mount and compass calibration ids. [ID_IMU_ROLL] is not in this set: the uncalibrated
     * roll sentence still offers [CALIBRATE] through [cardButton]; the flight and ground
     * roll outcomes do not.
     */
    val CALIBRATE_IDS = setOf(ID_IMU_MOUNT, ID_IMU_REMOUNT, ID_IMU_COMPASS)

    private val CHECK_ORDER = listOf(
        ID_DESK_LINK, ID_POD_PAIR, ID_FIRMWARE, ID_FIRMWARE_OLD, ID_DESK_FIRMWARE,
        ID_IMU_OK, ID_IMU_MOUNT, ID_IMU_REMOUNT, ID_IMU_ROLL, ID_HEADING, ID_SCAN,
        ID_MUTES, ID_LINK, ID_LINK_WEAK, ID_CABLE, ID_CLOCK, ID_IMU_COMPASS, ID_IMU_COMPASS_LIVE,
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
         * Freshest of ACK flags bit 0, HEALTH `imu_cal_flags` bit 0, and STEER bit 6
         * (bit 6 only when the build is unknown or at least [BUILD_MOUNT]), by arrival time.
         * Null when none of those have been seen.
         */
        val mountCalibrated: Boolean? = null,
        /** A position sample no older than 5 s had AGL ≥ 3 m, and landing has not cleared it. */
        val airborne: Boolean = false,
        val compassSaved: Boolean? = null,
        /** Kept for callers. The compass fail no longer reads it; live trust is [compassDisturbed]. */
        val compassTrusted: Boolean? = null,
        /** ORIENT live trust. Null unknown, true disturbed, false good. */
        val compassDisturbed: Boolean? = null,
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
        /**
         * Paired-pod build evidence. Null means derive it from [droneBuild] (older callers).
         * Unknown never fails [ID_FIRMWARE]. Old fails it. Ok passes it.
         */
        val podBuild: BtrxPodBuild.Status? = null,
        /** RC-39: both pods connected and Scan/Ignore is Ignore. Banner text only; checks stay. */
        val deskConnected: Boolean = false,
        val droneConnected: Boolean = false,
        val reportsIgnored: Boolean = false,
        /** Age of the chosen target's SRC_REPORT record, ms. Null when that record is absent. */
        val recAgeMs: Long? = null,
        /** Chosen-target record time minus the attitude sample time, ms. Null when either is absent. */
        val attGapMs: Long? = null,
        /**
         * Port board has reported since the HEALTH that failed the cable check.
         * Clears that fail until a later HEALTH says the link is bad again.
         */
        val cableLiveClear: Boolean = false,
        /**
         * The Desk Pod link was READY earlier this session and is not READY now.
         * Switches [ID_DESK_LINK] fail text to [TEXT_DESK_LOST]. Default false keeps
         * [TEXT_DESK] for a link that has not been up this session.
         */
        val deskLinkLost: Boolean = false,
    ) {
        val steerFresh: Boolean get() = steerAgeS != null && steerAgeS <= STEER_FRESH_S
    }

    data class Item(val id: String, val severity: String, val short: String, val text: String)

    /** One row of the Desk Pod "Before flight" list. [line] is the contract; [detail] is the heading text when step 3 is needed. */
    data class FlightStep(val line: String, val glyph: String, val detail: String? = null)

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
        val steps: List<FlightStep> = emptyList(),
        /** Present on every [evaluate]. [logTransitions] prints it only when `imu_ok` changes. */
        val imuOkTrace: String = "",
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
                    if (c.id == ID_IMU_OK && imuOkTrace.isNotEmpty()) lines += imuOkTrace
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

        outcomes[ID_DESK_LINK] = if (input.deskReady) pass(ID_DESK_LINK) else fail(
            ID_DESK_LINK, SHORT_DESK, if (input.deskLinkLost) TEXT_DESK_LOST else TEXT_DESK,
        )

        outcomes[ID_POD_PAIR] = when {
            !input.deskReady -> unknown(ID_POD_PAIR)
            !input.paired -> fail(ID_POD_PAIR, SHORT_POD, TEXT_POD)
            else -> pass(ID_POD_PAIR)
        }

        val heard = input.podBuild ?: BtrxPodBuild.inferred(input.droneBuild)
        outcomes[ID_FIRMWARE] = when {
            !pod || heard is BtrxPodBuild.Status.Unknown -> unknown(ID_FIRMWARE)
            heard is BtrxPodBuild.Status.Old ->
                fail(ID_FIRMWARE, SHORT_POD_FIRMWARE, BtrxPodBuild.oldText(heard.build))
            else -> pass(ID_FIRMWARE)
        }
        val freshKnown = (heard as? BtrxPodBuild.Status.Ok)?.build
        outcomes[ID_FIRMWARE_OLD] = when {
            !pod || freshKnown == null -> unknown(ID_FIRMWARE_OLD)
            freshKnown >= BtrxProtocol.BUILD_SRC_REPORT && freshKnown < BUILD_HEALTH_CAL ->
                advisory(ID_FIRMWARE_OLD, SHORT_FIRMWARE_OLD, firmwareOld(freshKnown))
            else -> unknown(ID_FIRMWARE_OLD)
        }
        outcomes[ID_DESK_FIRMWARE] = when {
            input.deskBuild == null -> unknown(ID_DESK_FIRMWARE)
            input.deskBuild < BUILD_DESK -> fail(ID_DESK_FIRMWARE, SHORT_DESK_FIRMWARE, deskFirmware(input.deskBuild))
            else -> pass(ID_DESK_FIRMWARE)
        }

        outcomes[ID_IMU_OK] = when {
            !pod || grace -> unknown(ID_IMU_OK)
            !healthImuFresh(input) -> unknown(ID_IMU_OK)
            input.healthImuOk == false || input.healthImuMissing -> fail(ID_IMU_OK, SHORT_IMU_OK, TEXT_IMU_OK)
            input.healthImuOk == true -> pass(ID_IMU_OK)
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
            !input.rollDistrusted -> pass(ID_IMU_ROLL)
            input.mountCalibrated == true && input.airborne ->
                advisory(ID_IMU_ROLL, SHORT_ROLL_IGNORED, TEXT_ROLL_FLIGHT)
            input.mountCalibrated == true -> fail(ID_IMU_ROLL, SHORT_ROLL, TEXT_ROLL_GROUND)
            else -> fail(ID_IMU_ROLL, SHORT_ROLL, IMU_ROLL_TEXT)
        }

        outcomes[ID_HEADING] = when {
            !pod -> unknown(ID_HEADING)
            input.yawAgeS != null && input.yawAgeS <= YAW_FRESH_S -> pass(ID_HEADING)
            input.liveStreams <= 0 -> fail(ID_HEADING, SHORT_HEADING, TEXT_HEADING_NO_VIDEO)
            !input.hasDesignator -> fail(ID_HEADING, SHORT_HEADING, TEXT_HEADING_NO_DESIGNATOR)
            else -> fail(ID_HEADING, SHORT_HEADING, TEXT_HEADING_NO_YAW)
        }

        outcomes[ID_SCAN] = scanOutcome(input, pod)
        // A full mute table is a debug log (BBMUTE full). It does not fail the before-flight check.
        outcomes[ID_MUTES] = if (!pod) unknown(ID_MUTES) else pass(ID_MUTES)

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
            cableBad && !input.cableLiveClear -> fail(ID_CABLE, SHORT_CABLE, TEXT_CABLE)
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
        outcomes[ID_IMU_COMPASS] = when {
            !pod || !input.hasBno055 || mountBlocksCompass -> unknown(ID_IMU_COMPASS)
            input.compassSaved == false -> fail(ID_IMU_COMPASS, SHORT_COMPASS, TEXT_COMPASS)
            input.compassSaved == true -> pass(ID_IMU_COMPASS)
            else -> unknown(ID_IMU_COMPASS)
        }
        outcomes[ID_IMU_COMPASS_LIVE] = when {
            !pod || !input.hasBno055 || input.compassSaved != true -> unknown(ID_IMU_COMPASS_LIVE)
            input.compassDisturbed == null -> unknown(ID_IMU_COMPASS_LIVE)
            input.compassDisturbed -> advisory(
                ID_IMU_COMPASS_LIVE,
                SHORT_COMPASS_LIVE,
                if (input.airborne) TEXT_COMPASS_LIVE_AIR else TEXT_COMPASS_LIVE_GROUND,
            )
            else -> pass(ID_IMU_COMPASS_LIVE)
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
            if (o.result == RESULT_FAIL) fails += item
            else if (o.result == RESULT_ADVISORY) advisories += item
        }
        var ready = fails.isEmpty()
        if (org.ncssar.rid2caltopo.core.CoreFlags.btrxProtocol) {
            org.ncssar.rid2caltopo.core.R2cNative.readinessEvaluate(
                input.deskReady, input.paired, input.pairedAgeMs, input.droneBuild, input.deskBuild,
                input.steerAgeS, input.healthImuOk, input.healthImuMissing, input.droneHealthAgeS,
            )?.let { rust -> if (!rust.ready) ready = false }
        }
        val inFlight = if (input.airborne) {
            advisories.firstOrNull { it.id == ID_IMU_ROLL } ?: advisories.firstOrNull { it.id == ID_IMU_COMPASS_LIVE }
        } else null
        val badge = when {
            fails.isNotEmpty() -> "BTRX: ${fails.first().short}"
            inFlight != null -> "BTRX: ${inFlight.short}"
            else -> BADGE_READY
        }
        val title = when {
            fails.isNotEmpty() -> NOT_READY_TITLE
            advisories.isNotEmpty() -> ADVISORY_TITLE
            else -> null
        }
        val bannerLines = (if (fails.isNotEmpty()) fails else advisories).mapNotNull {
            BtrxRc39Display.omitQuietBanner(it.text, input.deskConnected, input.droneConnected, input.reportsIgnored)
        }
        val body = bannerLines.joinToString("\n").ifEmpty { null }
        return Report(
            ready, fails, advisories, badge, title, body, checks, beforeFlight(input, outcomes),
            imuOkTrace(input, outcomes.getValue(ID_IMU_OK).result),
        )
    }

    /** One line when `imu_ok` changes. Numbers only: no coordinates. */
    private fun imuOkTrace(input: Input, result: String): String {
        val health = when (input.healthImuOk) {
            true -> "1"
            false -> "0"
            null -> "-"
        }
        val missing = if (input.healthImuMissing) "1" else "0"
        val age = input.droneHealthAgeS?.takeIf { it.isFinite() }?.toLong()?.toString() ?: "-"
        val rec = input.recAgeMs?.toString() ?: "-"
        val gap = input.attGapMs?.toString() ?: "-"
        return "BBREADY imu_ok=$result health_imu_ok=$health imu_missing=$missing health_age_s=$age rec_age_ms=$rec att_gap_ms=$gap"
    }

    private fun healthImuFresh(input: Input): Boolean {
        val age = input.droneHealthAgeS ?: return false
        return age.isFinite() && age <= HEALTH_STALE_S
    }

    /** Same three sentences as [ID_IMU_ROLL], for the bearing status line and the focus cue. */
    fun rollText(mountCalibrated: Boolean?, airborne: Boolean): String = when {
        mountCalibrated == true && airborne -> TEXT_ROLL_FLIGHT
        mountCalibrated == true -> TEXT_ROLL_GROUND
        else -> IMU_ROLL_TEXT
    }

    enum class CardButton { CALIBRATE, COMPASS }

    /**
     * Desk Pod card action. [CALIBRATE] while mount calibration is still needed (including the
     * uncalibrated roll sentence). [COMPASS] when the only fail is [ID_IMU_COMPASS].
     */
    fun cardButton(report: Report): CardButton? {
        val failIds = report.fails.map { it.id }.toSet()
        if (ID_IMU_MOUNT in failIds || ID_IMU_REMOUNT in failIds ||
            report.advisories.any { it.id == ID_IMU_REMOUNT }
        ) {
            return CardButton.CALIBRATE
        }
        if (report.fails.any { it.id == ID_IMU_ROLL && it.text == IMU_ROLL_TEXT }) return CardButton.CALIBRATE
        if (failIds == setOf(ID_IMU_COMPASS)) return CardButton.COMPASS
        return null
    }

    private fun beforeFlight(input: Input, outcomes: Map<String, Outcome>): List<FlightStep> {
        val mountWord = when (input.mountCalibrated) {
            true -> "done"
            false -> "needed"
            null -> "checking"
        }
        val mountGlyph = when (input.mountCalibrated) {
            true -> "✓"
            false -> "✗"
            null -> "○"
        }
        val compass = when {
            !input.hasBno055 -> FlightStep(
                "2. Compass calibration (Part B): not needed (this Drone Pod has no compass)",
                "–",
            )
            input.compassSaved == true -> FlightStep("2. Compass calibration (Part B): done", "✓")
            input.compassSaved == false -> FlightStep("2. Compass calibration (Part B): needed", "✗")
            else -> FlightStep("2. Compass calibration (Part B): checking", "○")
        }
        val headingPass = outcomes[ID_HEADING]?.result == RESULT_PASS
        val headingDetail = if (headingPass) null else headingNeededText(input)
        val step3 = if (headingPass) {
            FlightStep("3. Live drone video on, and the Drone Pod is on this drone: done", "✓")
        } else {
            FlightStep("3. Live drone video on, and the Drone Pod is on this drone: needed", "✗", headingDetail)
        }
        return listOf(
            FlightStep("1. Drone Pod IMU mount calibration (Part A): $mountWord", mountGlyph),
            compass,
            step3,
        )
    }

    private fun headingNeededText(input: Input): String = when {
        input.liveStreams <= 0 -> TEXT_HEADING_NO_VIDEO
        !input.hasDesignator -> TEXT_HEADING_NO_DESIGNATOR
        else -> TEXT_HEADING_NO_YAW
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
            if (report.badge != BADGE_READY) return BtrxMapStatus.Status(report.badge, active = true, warning = true)
            if (restart) return existing
            if (existing.text == BtrxMapStatus.ACTIVE) return BtrxMapStatus.Status(BADGE_READY, active = true, warning = false)
            return existing
        }
        if (report.fails.isNotEmpty()) {
            val firmware = report.checks.firstOrNull { it.id == ID_FIRMWARE }
            val linkOnly = report.fails.all { it.id == ID_LINK }
            if (linkOnly && firmware?.result == RESULT_UNKNOWN) {
                return BtrxMapStatus.Status(BtrxMapStatus.ACTIVE_NO_REPORTS, active = true, warning = true)
            }
            return BtrxMapStatus.Status(report.badge, active = true, warning = true)
        }
        return existing
    }

    /**
     * Drop fail ids that are no longer failing, and forget the dismiss set once the report
     * is ready. A new id is not a subset of what was dismissed, so the banner shows again.
     */
    /** Fail ids, plus advisory ids, so a new advisory id shows the banner again. */
    fun bannerIds(report: Report): Set<String> {
        val ids = LinkedHashSet<String>()
        report.fails.forEach { ids += it.id }
        report.advisories.forEach { ids += it.id }
        return ids
    }

    fun advanceDismiss(state: DismissState, report: Report): DismissState {
        val ids = bannerIds(report)
        if (ids.isEmpty()) return DismissState()
        val left = state.previousIds - ids
        return DismissState(dismissed = state.dismissed - left, previousIds = ids)
    }

    /** True while the current fail and advisory ids are not a subset of [dismissed]. */
    fun bannerVisible(report: Report, dismissed: Set<String>): Boolean {
        val ids = bannerIds(report)
        if (ids.isEmpty()) return false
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
        val healthFresh = healthImuFresh(input)
        val linkDown = input.steerAgeS == null || input.steerAgeS > STEER_FRESH_S
        val passive = input.healthScanMode == BtrxScanMode.PASSIVE ||
            (input.healthScanMode == BtrxScanMode.NOT_SCANNING && !linkDown)
        val settled = !input.scanAwaitingAck && input.scanAckedActive != null
        if (warning == BtrxScan.WARN_MISMATCH_PASSIVE || (input.activeScanRequested && healthFresh && passive && settled)) {
            return fail(ID_SCAN, SHORT_SCAN_OFF, TEXT_SCAN_OFF)
        }
        if (warning == BtrxScan.WARN_MISMATCH_ACTIVE ||
            (!input.activeScanRequested && healthFresh && input.healthScanMode == BtrxScanMode.ACTIVE && settled)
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

    private fun firmwareOld(build: Int): String =
        "Drone Pod firmware ${hex4(build)} works, but 0x010f or later reports IMU calibration in HEALTH. Update when you can."

    private fun deskFirmware(build: Int): String =
        "Desk Pod firmware ${hex4(build)} is older than this app supports. Update the Desk Pod to 0x0100 or later."

    private fun linkAge(ageS: Float): String =
        "No reports from the Drone Pod for ${ageS.toInt().coerceAtLeast(0)} s. Check that the Drone Pod is on, in range of the Desk Pod, and paired."

    private fun linkWeak(rssi: Int): String =
        "The radio link to the Drone Pod is weak (RSSI $rssi dBm). Stay closer, or check the antennas, before relying on detections."
}
