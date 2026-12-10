package org.ncssar.rid2caltopo.btrx

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.ncssar.rid2caltopo.btrx.BtrxDeskPodModel.LinkKind
import org.ncssar.rid2caltopo.btrx.BtrxDeskPodModel.LinkPhase
import org.ncssar.rid2caltopo.btrx.BtrxDeskPodModel.PairStep
import org.ncssar.rid2caltopo.btrx.BtrxProtocol as P

/**
 * The Desk Pod screen's wording, shared logic so Android and iPad say the same
 * thing (the iPad copy is R2CCore BtrxDeskPodText.swift; keep them matching).
 */
object BtrxDeskPodText {
    /** Developer Tools entry and screen title (the btrx receiver system; the pods keep their names inside). */
    const val TITLE = "BTRX"
    /** Top of the BTRX pane (Settings > Developer Tools > BTRX): opens the BTRX page in the system browser. */
    const val LEARN_MORE = "Learn more about BTRX"
    const val LEARN_MORE_URL = "https://rid2caltopo.com/btrx"
    const val USB_PAUSED = "Desk Pod is attached by USB; Bluetooth paused"
    const val BLUETOOTH_TOGGLE = "Connect over Bluetooth"
    const val POD_STALE_HINT = "Not asking any more: nod the drone pod twice again."
    /** Android only: USB is a debug link (an iPad cannot open a USB serial device). */
    const val USB_DEBUG_TOGGLE = "Use USB link (debug)"
    const val USB_DEBUG_HINT = "Off: a Desk Pod plugged into this tablet only draws power and Bluetooth stays the link. On: a plugged-in Desk Pod is opened over USB and Bluetooth pauses."
    val PIN_HINT = "Bluetooth PIN: printed on the Desk Pod (${MeshtasticBle.DEFAULT_PIN} by default for now)."

    enum class StepStatus { PENDING, ACTIVE, DONE, FAILED }

    data class Step(val title: String, val status: StepStatus, val detail: String)

    fun linkLine(s: BtrxDeskPodModel.Snapshot): String {
        val kind = when (s.link.kind) {
            LinkKind.BLUETOOTH -> "Bluetooth"
            LinkKind.USB -> "USB (debug)"
            LinkKind.NONE -> "None"
        }
        return "$kind: ${phaseName(s.link.phase)}" + reconnectSuffix(s.link)
    }

    /** Bluetooth connects failing in a row: "; reconnecting, attempt N (last failure: ...)". */
    fun reconnectSuffix(link: BtrxDeskPodModel.LinkStatus): String {
        if (link.failedAttempts <= 0 || link.phase == LinkPhase.READY || link.phase == LinkPhase.OFF ||
            link.phase == LinkPhase.PAUSED_FOR_USB || link.phase == LinkPhase.AWAITING_CHOICE ||
            link.phase == LinkPhase.DECLINED) return ""
        val last = link.lastFailure?.let { " (last failure: $it)" } ?: ""
        return "; reconnecting, attempt ${link.failedAttempts + 1}$last"
    }

    fun phaseName(p: LinkPhase): String = when (p) {
        LinkPhase.OFF -> "off"
        LinkPhase.UNAVAILABLE -> "unavailable"
        LinkPhase.NO_PERMISSION -> "permission needed"
        LinkPhase.SCANNING -> "looking for the Desk Pod"
        LinkPhase.AWAITING_CHOICE -> "waiting for you to choose a Desk Pod"
        LinkPhase.DECLINED -> "no Desk Pod chosen"
        LinkPhase.BONDING -> "pairing with the Desk Pod (enter the PIN)"
        LinkPhase.CONNECTING -> "connecting"
        LinkPhase.CONFIGURING -> "reading configuration"
        LinkPhase.READY -> "connected"
        LinkPhase.RETRY_WAIT -> "waiting to retry"
        LinkPhase.PAUSED_FOR_USB -> "paused (USB attached)"
    }

    fun deviceLine(s: BtrxDeskPodModel.Snapshot): String? {
        val name = s.link.deviceName
        val node = s.localNode?.let { BtrxClient.nodeName(it) }
        return when {
            name != null && node != null -> "$name (node $node)"
            name != null -> name
            node != null -> "Node $node"
            else -> null
        }
    }

    fun roleLine(s: BtrxDeskPodModel.Snapshot): String {
        val r = s.role ?: return "Role: not reported yet"
        val held = r.flags and P.FLAG_PAIRING_HELD != 0
        return when {
            r.role == P.ROLE_DRONE_IMU_FAULT ->
                "Role: drone-imu-fault (hardware fault: ${P.droneFaultKind(r.flags) ?: "unknown"}). This is a Drone Pod board, not a Desk Pod; it is not transmitting. Fix the IMU board or cable."
            r.role == P.ROLE_DESK_POD && held ->
                "Role: Desk Pod (pairing held: this board has a pairing for a different role, a hardware fault). It is not a new Desk Pod."
            held ->
                "Role: ${P.roleName(r.role)} (pairing held: this board has a pairing for a different role, a hardware fault)."
            r.role == P.ROLE_DESK_POD -> "Role: Desk Pod"
            else -> "Role: ${P.roleName(r.role)} (not a Desk Pod)"
        }
    }

    /** Waiting, the too-old sentence, or nothing once the paired pod's build is fresh and OK. */
    fun podBuildLine(s: BtrxDeskPodModel.Snapshot): String? = when (val st = s.podBuild) {
        is BtrxPodBuild.Status.Unknown -> if (s.pairedPod != null) BtrxPodBuild.WAITING_FOR_POD else null
        is BtrxPodBuild.Status.Old -> BtrxPodBuild.oldText(st.build)
        is BtrxPodBuild.Status.Ok -> null
    }

    fun firmwareLine(s: BtrxDeskPodModel.Snapshot): String {
        val r = s.role ?: return "Firmware: not reported yet"
        return "Firmware build: %s (%s)".format(Locale.US, hex4(r.buildHash), P.buildSupportText(r.buildHash))
    }

    /** Link-health lines, in display order. */
    fun healthLines(s: BtrxDeskPodModel.Snapshot): List<String> = buildList {
        val h = s.dronePodHealth
        if (h == null) {
            add("Drone Pod: no HEALTH report yet (one arrives about every 60 s)")
            podBuildLine(s)?.let { add(it) }
        } else {
            val hh = h.health
            add("Drone Pod ${BtrxClient.nodeName(h.node)}: ${if (hh.confirmed == 1) "confirmed" else "not confirmed"}, ${if (hh.scanning == 1) "listening" else "not listening"}")
            add("Last HEALTH: ${ago(s.nowMs - h.arrivalMs)} (pod uptime ${hh.uptimeS} s, flags ${P.statusFlagNames(hh.flags)})")
            add("Desk Pod hears Drone Pod: RSSI ${h.rxRssi} dBm, SNR ${"%.1f".format(Locale.US, h.rxSnr)} dB")
            add("Drone Pod hears Desk Pod: RSSI ${hh.loraRssi} dBm, SNR ${hh.loraSnr} dB")
            hh.ext?.let { addAll(dronePodExtLines(it)) }
            hh.scanLostPerS?.let { add(scanLostLine(it)) }
            podBuildLine(s)?.let { add(it) }
            if (s.sawSrcReport) {
                add("Drone Pod reports: %d waiting, %d lost, %d missed on the air".format(s.srcUnsent, s.srcLost, s.srcMissed))
            }
            cableLines(hh)?.let { addAll(it) }
        }
        val last = s.lastDetectMs?.let { ", last ${ago(s.nowMs - it)}" } ?: ""
        add("Detections: ${s.detectsLastMinute} in the last minute$last")
        if (s.otherPodNodes > 0) add("Other Drone Pods heard on the channel: ${s.otherPodNodes}")
        s.deskPhoneLost?.let { add(deskPhoneLostLine(it)) }
        val droneHeld = (s.dronePodHealth?.health?.flags ?: 0) and P.FLAG_PAIRING_HELD != 0
        val deskHeld = (s.deskHealthFlags ?: 0) and P.FLAG_PAIRING_HELD != 0
        if (droneHeld || deskHeld) add(PAIRING_HELD)
        // Desk Pod HEALTH from byte 30: only phone_lost and reset_reason mean anything (38-43 are always 0).
        s.deskHealthExt?.let { add("Desk Pod last reset: ${resetReasonText(it.resetReason)}") }
        addAll(deskPowerLines(s))
        add(deskWindowLine(s))
    }

    /**
     * Desk Pod power (Nov 17): went silent, restarted after a drop, and its standard
     * DeviceMetrics when it sends them. Same lines on the iPad.
     */
    fun deskPowerLines(s: BtrxDeskPodModel.Snapshot): List<String> = buildList {
        if (s.deskSilent) add((if (s.deskSilentPowerOk) BtrxDeskPodPower.LINK_DROPPED else BtrxDeskPodPower.SILENT) + (s.deskSilentReason?.let { " (link lost: $it)" } ?: ""))
        s.deskRestart?.let { r ->
            val down = r.downMs?.let { "; back about ${it / 1000} s after the link dropped" } ?: ""
            add("${r.text} ${ago(s.nowMs - r.atMs)} (uptime ${r.uptimeS} s$down)")
        }
        s.deskHealthPower?.let { addAll(deskSupplyLines(it)) }
        s.deskDeviceMetrics?.let { m ->
            BtrxDeskPodPower.metricsLine(m)?.let { line -> add(line + (s.deskDeviceMetricsAtMs?.let { ", ${ago(s.nowMs - it)}" } ?: "")) }
        }
    }

    /**
     * The Desk Pod's own HEALTH supply fields (build 0x010B, PROTOCOL.md "Supply fields"):
     * rails, USB power, why it started and the warnings. Same lines on the iPad.
     */
    fun deskSupplyLines(w: P.HealthPower): List<String> = buildList {
        fun mv(v: Int) = if (v == 0) "not read yet" else "$v mV"
        add("Desk Pod supply: VDD ${mv(w.vddMv)} (min ${w.vddMinMv} mV), VDDH ${mv(w.vddhMv)} (min ${w.vddhMinMv} mV), " +
            "VBAT " + (if (w.vbatMv == 0) "none seen" else "${w.vbatMv} mV"))
        add("Desk Pod USB power: " + (if (w.powerFlags and P.PWR_VBUS != 0) "present" else "ABSENT") +
            ", lost ${w.vbusDrops} time${if (w.vbusDrops == 1) "" else "s"} while running (flags ${P.powerFlagNames(w.powerFlags)})")
        add("Desk Pod started by: ${P.bootCauseName(w.bootCause)}")
        val warn = buildList {
            if (w.powerFlags and P.PWR_VDD_LOW != 0) add("3.3 V rail below 3.0 V")
            if (w.powerFlags and P.PWR_POF != 0) add("supply sagged (power-fail) since it started")
            if (w.powerFlags and P.PWR_PREV_POF != 0) add("supply sagged in the run before")
            if (w.powerFlags and P.PWR_PREV_VBUS_LOST != 0) add("USB power lost in the run before")
        }
        if (warn.isNotEmpty()) add("Desk Pod power warning: " + warn.joinToString("; "))
    }

    /** Pod B cable from a 69-byte or longer HEALTH. Null when those bytes are absent. */
    fun cableLines(h: P.Health): List<String>? {
        val uart = h.uartState
        val lost = h.portUartLostPerS
        if (uart == null && lost == null) return null
        val lostN = lost ?: 0
        val line = if (uart == null) {
            "Pod cable: $lostN frames lost/s"
        } else {
            val fb = (uart and P.UART_FALLBACK_MASK) ushr 1
            val fresh = if (uart and P.UART_PORT_STAT_FRESH == 0) "no data, " else ""
            "Pod cable: $fresh$fb fallbacks, $lostN frames lost/s"
        }
        val scan = if (h.portScanLostPerS == null) "Pod B scan lost: no data" else "Pod B scan lost: ${h.portScanLostPerS}/s"
        return listOf(line, scan)
    }

    /** A debug log line when the Desk Pod's supply state changes (flags, drops, boot cause), else null. */
    fun deskSupplyChange(old: P.HealthPower?, new: P.HealthPower): String? {
        if (old != null && old.powerFlags == new.powerFlags && old.vbusDrops == new.vbusDrops && old.bootCause == new.bootCause) return null
        return "desk pod power:" + BtrxFrameLog.powerFields(new)
    }

    /** The Desk Pod's pairing state, from DESK_PAIR (not HEALTH). */
    fun deskWindowLine(s: BtrxDeskPodModel.Snapshot): String =
        if (s.windowOpen) "Desk Pod pairing window: open, ${s.windowSecondsLeft} s left (${deskPairSourceText(s.windowSource)})"
        else "Desk Pod pairing window: closed"

    /** DESK_PAIR source: 1 button, 2 phone/USB-opened (DESK_PAIR), 3 app-opened (PAIR_OPEN, build 0x0107). */
    fun deskPairSourceText(src: Int): String = when (src) {
        P.DESK_SRC_BUTTON -> "button"
        P.DESK_SRC_LINK -> "phone/USB-opened"
        P.DESK_SRC_PAIR_OPEN -> "app-opened"
        else -> "source $src"
    }

    /** Drone Pod HEALTH offset 44 (build 0x010A; absent on 0x0109). */
    fun scanLostLine(perS: Int): String = "Drone Pod scan reports lost: $perS per second"

    /** Drone Pod HEALTH fields from build 0x0106 (offsets 34-43). */
    fun dronePodExtLines(e: P.HealthExt): List<String> = listOf(
        "Drone Pod last reset: ${resetReasonText(e.resetReason)}",
        "Drone Pod pairing window last opened by: ${pairSourceText(e.pairSource)}; nods ignored while paired: ${e.nodsIgnored}",
        "Drone Pod leaves out: ${excludeText(e.excludeFlags)}; ${e.excludedPerS} ad(s) left out per second",
    )

    /** reset_reason (nRF52 RESETREAS) in words; the hex value too unless it is 0. */
    fun resetReasonText(v: Long): String {
        if (v == 0L) return "power on or brown-out"
        val words = mapOf(
            "reset-pin" to "reset pin", "watchdog" to "watchdog", "soft-reset" to "software reset", "lockup" to "CPU lockup",
            "wake-pin" to "wake from pin", "wake-lpcomp" to "wake from LPCOMP", "wake-debug" to "debug interface",
            "wake-nfc" to "wake from NFC", "wake-usb" to "wake from USB",
        )
        val names = P.resetReasonNames(v).split(",").joinToString(", ") { words[it] ?: it }
        return "$names (0x%x)".format(Locale.US, v)
    }

    fun pairSourceText(src: Int): String = when (src) {
        P.PAIR_SRC_NONE -> "nothing since it started"
        P.PAIR_SRC_NOD -> "a nod (not paired yet)"
        P.PAIR_SRC_APP -> "this app (Re-pair)"
        P.PAIR_SRC_APP_NOD -> "this app and a nod (Re-pair)"
        else -> "unknown ($src)"
    }

    /** exclude_flags: which of its own boards, the Desk Pod and DJI the pod leaves out of STEER and DETECT. */
    fun excludeText(flags: Int): String {
        val items = listOf(
            P.EXCL_OWN to "its own board", P.EXCL_OTHER_BOARD to "the other board",
            P.EXCL_DESK_POD to "the Desk Pod", P.EXCL_DJI to "DJI", P.EXCL_DJI_OWN to "an own aircraft",
        )
        val on = items.filter { flags and it.first != 0 }.map { it.second }
        val off = items.filter { flags and it.first == 0 }.map { it.second }
        return when {
            on.isEmpty() -> "nothing yet (${off.joinToString(", ")} not known)"
            off.isEmpty() -> on.joinToString(", ")
            else -> on.joinToString(", ") + " (not yet: " + off.joinToString(", ") + ")"
        }
    }

    /** Desk Pod HEALTH phone_lost (build 0x0104): messages dropped from its full queue to this app. */
    fun deskPhoneLostLine(lost: Long): String =
        "Desk Pod to app: ${if (lost >= 0xFFFFFFFFL) "4294967295+" else lost.toString()} message(s) dropped since the Desk Pod started (queue full)"

    /** "Live frames: ..." plus the packets dropped before btrx decoding, when there are any. */
    fun liveFramesLine(s: BtrxDeskPodModel.Snapshot): String {
        val dropped = if (s.droppedEncrypted + s.droppedOtherPort == 0) ""
            else "; dropped: encrypted=${s.droppedEncrypted} other-port=${s.droppedOtherPort}"
        return countsLine("Live frames", s.liveCounts) + dropped
    }

    fun countsLine(label: String, counts: Map<String, Int>): String =
        "$label: " + if (counts.isEmpty()) "none" else counts.toSortedMap().entries.joinToString(" ") { "${it.key}=${it.value}" }

    fun pairedLine(s: BtrxDeskPodModel.Snapshot): String? = s.pairedPod?.let {
        // dev_a / dev_b are 0 for a pod adopted from its live HEALTH (not paired in this app): not known.
        if (it.devA == 0L && it.devB == 0L) "Paired Drone Pod: ${BtrxClient.nodeName(it.node)}, pod_id %08x".format(Locale.US, it.podId)
        else "Paired Drone Pod: ${BtrxClient.nodeName(it.node)}, pod_id %08x, dev_a %08x, dev_b %08x".format(Locale.US, it.podId, it.devA, it.devB)
    }

    /** 24-hour clock in [zone] (the device zone on screen; tests pass a fixed zone). Example: 17:23. */
    fun clockHm(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        DateTimeFormatter.ofPattern("HH:mm", Locale.US).withZone(zone).format(Instant.ofEpochMilli(ms))

    /**
     * 12-hour clock for the link-dropout line only. Leading hour is not padded.
     * Example: 9:58 AM, 12:05 PM. A narrow no-break space from the formatter is a normal space.
     */
    fun clockHma(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        DateTimeFormatter.ofPattern("h:mm a", Locale.US).withZone(zone).format(Instant.ofEpochMilli(ms))
            .replace('\u202F', ' ').replace('\u00A0', ' ')

    /** First line of Link health. [clockHm] is not used here. */
    fun deskLinkDropLine(s: BtrxDeskPodModel.Snapshot, zone: ZoneId = ZoneId.systemDefault()): String =
        BtrxDeskLinkDrops.summary(s.deskLinkDrops, s.deskLinkDropCount, s.nowMs, zone)

    /** Newest first, at most five. Null when this session has no dropouts. */
    fun deskLinkDropRecent(s: BtrxDeskPodModel.Snapshot, zone: ZoneId = ZoneId.systemDefault()): String? =
        BtrxDeskLinkDrops.recentLine(s.deskLinkDrops, s.nowMs, zone)

    /**
     * Warnings under the paired pod: an unexpected pod_id from it, or the paired pod quiet.
     * [zone] formats "silent since HH:mm". The device default on screen; tests pass a fixed zone.
     */
    fun pairedPodWarnings(s: BtrxDeskPodModel.Snapshot, zone: ZoneId = ZoneId.systemDefault()): List<String> = buildList {
        if (s.pairedPod == null) return@buildList
        s.lastMismatchPodId?.let {
            if (s.pairedPodIdMismatches > 0) {
                add("Paired Drone Pod is sending pod_id %08x (%d frame(s) ignored); re-pair it.".format(Locale.US, it, s.pairedPodIdMismatches))
            }
        }
        if (s.pairedPodQuiet) add(pairedQuietLine(s, zone))
    }

    /** The quiet line: names the paired pod, and another pod on the air when there is one. */
    fun pairedQuietLine(s: BtrxDeskPodModel.Snapshot, zone: ZoneId = ZoneId.systemDefault()): String {
        val pod = s.pairedPod
        val name = pod?.let { BtrxClient.nodeName(it.node) } ?: ""
        val head = if (s.lastPairedHeardMs == 0L) "Paired pod $name has not been heard this session"
            else "Paired pod $name silent since ${clockHm(s.lastPairedHeardMs, zone)}"
        val others = s.heardOtherPods
        if (others.isEmpty()) return "$head."
        val recent = BtrxClient.nodeName(others.first().node)
        val more = others.size - 1
        val suffix = if (more == 0) "" else " (and $more more)"
        return "$head; another Drone Pod $recent is on the air$suffix."
    }

    // ---- Desk Pod button confirmation (firmware 0x0108) ----

    const val CONFIRM_PAIR_TITLE = "Change Drone Pod pairing?"
    const val CONFIRM_PAIR_BODY = "The Desk Pod button was tapped. Confirm opens the Desk Pod's pairing window so a Drone Pod can pair. Cancel leaves the pairing as it is."
    const val CONFIRM_RESET_TITLE = "Factory reset the Desk Pod?"
    const val CONFIRM_RESET_BODY = "The Desk Pod button was held 10 s. A factory reset erases the Desk Pod's saved settings and its pairing, and cannot be undone. The Drone Pod must be paired again afterwards."
    const val CONFIRM_OK = "Confirm"
    const val CONFIRM_RESET_OK = "Factory reset"
    const val CONFIRM_CANCEL = "Cancel"
    const val CONFIRM_WAITING = "Confirmed. Waiting for the Desk Pod…"
    const val DESK_RESET_WARNING = "The Desk Pod was factory reset from its button and is no longer paired. Re-pair the Drone Pod (or Pair drone pod)."

    fun confirmTitle(v: BtrxButtonConfirm.View): String = when (v.action) {
        P.CFM_ACTION_DESK_PAIR -> CONFIRM_PAIR_TITLE
        P.CFM_ACTION_FACTORY_RESET -> CONFIRM_RESET_TITLE
        else -> "Desk Pod button action ${v.action}?"
    }

    fun confirmBody(v: BtrxButtonConfirm.View): String = when (v.action) {
        P.CFM_ACTION_DESK_PAIR -> CONFIRM_PAIR_BODY
        P.CFM_ACTION_FACTORY_RESET -> CONFIRM_RESET_BODY
        else -> "The Desk Pod asks to confirm a button action this app does not know."
    }

    fun confirmCountdown(v: BtrxButtonConfirm.View): String =
        if (v.confirmSent) CONFIRM_WAITING else "Nothing happens unless you confirm (${v.secondsLeft} s left)."

    /** Desk Pod pane: whether the Desk Pod asks this app before its button acts. */
    fun buttonConfirmLine(s: BtrxDeskPodModel.Snapshot): String = "Desk Pod button: " + when (s.buttonConfirmLink) {
        BtrxDeskPodModel.ButtonConfirmLink.ON -> "asks this app to confirm pairing or a factory reset"
        BtrxDeskPodModel.ButtonConfirmLink.NO_LINK -> "acts at once (no link to the Desk Pod)"
        BtrxDeskPodModel.ButtonConfirmLink.OLD_FIRMWARE -> "acts at once (confirmation needs Desk Pod firmware 0x0108)"
        BtrxDeskPodModel.ButtonConfirmLink.NOT_IN_FRONT -> "acts at once (this app is not in front)"
    }

    const val MUTE = "Mute"
    const val CLEAR_MUTES = "Clear mutes"
    // One Desk Pod and one Drone Pod per app: replace, never add another.
    const val PAIR_POD = "Pair drone pod"
    const val REPLACE_POD = "Replace Drone Pod"
    const val REPLACE_POD_TITLE = "Replace Drone Pod?"
    const val REPLACE_POD_OK = "Unpair and pair new"
    const val REPLACE_DESK = "Replace Desk Pod"
    const val REPLACE_DESK_TITLE = "Replace Desk Pod?"
    const val REPLACE_DESK_OK = "Forget and scan"
    const val REPLACE_KEEP = "Keep current"
    // Re-pair: the operator opens pairing; they then nod the Drone Pod to pair.
    const val REPAIR_POD = "Re-pair Drone Pod"
    const val REPAIR_POD_TITLE = "Re-pair Drone Pod?"
    const val REPAIR_POD_OK = "Open pairing"
    /** Under the quiet warning, only when another Drone Pod is on the air. Opens the Re-pair confirmation. */
    const val PAIR_HEARD_POD = "Pair the Drone Pod that's on the air"
    const val PAIRING_HELD = "Pairing held (hardware fault). The saved pairing is not in use; it is not cleared. Repair the cable or IMU, or factory-reset only if you intend to clear it."
    const val WAIT_KEY = "The Drone Pod accepted the pairing. Waiting for it to take the key (up to 60 s)."
    const val WAIT_KEY_REPAIR = "The Drone Pod accepted the pairing. Waiting for it to take the key (up to 60 s). The previous pairing stays in use until then."
    const val KEY_RETRY = "The Drone Pod could not take the key (refused or the save failed); waiting for the Desk Pod to retry."
    const val PAIRED_OK = "Drone Pod paired."
    const val REPAIRED = "Drone Pod re-paired."
    const val PAIRED_PORT_QUIET = "Drone Pod paired, but its port board was not heard on the cable in the last 3 s. Check the cable between the boards."
    const val KEY_NO_SET_HELD = "The Desk Pod is holding an unusable pairing, so it will not send a key. The previous Drone Pod pairing is unchanged. Repair the hardware or factory-reset the Desk Pod, then try again."
    const val KEY_NO_SET_HELD_NONE = "The Desk Pod is holding an unusable pairing, so it will not send a key. No Drone Pod was paired."
    const val KEY_TIMEOUT_KEPT = "The Drone Pod did not finish pairing in 60 s, so it kept its previous pairing and key. This app still uses the previous Drone Pod."
    const val KEY_TIMEOUT_NONE = "The Drone Pod did not finish pairing in 60 s. It is not paired. Try again."
    const val STAGED = "Drone Pod reports the pairing is staged."

    /**
     * Body of the "Re-pair Drone Pod?" confirmation.
     * [nameHeardPod] adds one sentence when "Pair the Drone Pod that's on the air" opened it.
     */
    fun repairPodMessage(s: BtrxDeskPodModel.Snapshot, nameHeardPod: Boolean = false): String {
        val base = "This opens a 60 s pairing window on the Desk Pod and on any Drone Pod that hears the request. " +
            "Nod the Drone Pod, then confirm it is the pod in your hand. " +
            "Do it on the ground, not in flight. Steering keeps working meanwhile; if you do not confirm, the remembered pod stays paired as it was."
        val node = if (nameHeardPod) s.heardOtherPods.firstOrNull()?.node else null
        return if (node == null) base
            else "$base Another Drone Pod ${BtrxClient.nodeName(node)} is on the air. Nod that pod if it is the one you want to pair."
    }

    // Own aircraft (saved): STEER_MUTE op 3 / 4 (firmware 0x0106); the local toggle stays for older builds.
    const val OWN_SAVED = "Own aircraft (saved)"
    const val OWN_SAVED_DONE = "Saved"
    const val OWN_SAVED_REMOVE = "Remove"
    const val OWN_SAVED_HINT = "Saved on the Drone Pod: it leaves the address out of STEER and DETECT, also after a restart. Pick a source heard in the last 60 s."
    fun ownSavedTitle(count: Int): String = "Own aircraft saved on the Drone Pod: $count"
    fun srcIdText(id: Int): String = "source %04X".format(Locale.US, id)

    /** Body of the "Replace Drone Pod?" confirmation. */
    fun replacePodMessage(s: BtrxDeskPodModel.Snapshot): String {
        val pod = s.pairedPod?.let { "Drone Pod ${BtrxClient.nodeName(it.node)} (pod_id %08x)".format(Locale.US, it.podId) } ?: "The current Drone Pod"
        return "$pod will be unpaired from this app, then pairing starts for the new pod. " +
            "The old pod keeps its own pairing until the new pairing completes, and keeps sending; this app ignores it until then."
    }

    /** Body of the "Replace Desk Pod?" confirmation. */
    fun replaceDeskMessage(s: BtrxDeskPodModel.Snapshot): String {
        val desk = s.link.deviceName?.let { "Desk Pod $it" } ?: "The current Desk Pod"
        return "$desk will be forgotten and the app will ask you which Desk Pod to use. The paired Drone Pod stays paired."
    }

    // Steering overlay hide/show (only the card on the stream tile).

    const val STEER_PICK = "Drone Pod is on this drone"
    const val STEER_CHOOSE_AGAIN = "Choose another drone"
    const val STEER_ROLL = "Roll correction (debug; only after the bench roll check)"
    fun steerTileLine(chosen: String?, liveCount: Int): String = when {
        chosen != null -> "Steering overlay on: $chosen"
        liveCount > 1 -> "Several streams are live: tap \"$STEER_PICK\" on the drone carrying the pod."
        else -> "Steering overlay on the live stream (one live)."
    }
    const val STEER_NONE = "No STEER yet (firmware 0x0101 or later sends one about every second once the pod is paired)."

    // Drone Pod IMU calibration (design doc section 29.3).
    const val IMU_CAL_TITLE = "Drone Pod IMU"
    const val IMU_CAL_HINT = "Calibrate once after the lid goes on, and again whenever the IMU board is refitted. Set the Drone Pod level and keep it still, then tap Calibrate. Needs Drone Pod firmware 0x0102 or later."
    const val IMU_CAL_START = "Calibrate"
    const val IMU_CAL_START_AGAIN = "Start again"
    const val IMU_CAL_STBD = "Start starboard step"
    const val IMU_CAL_STBD_RETRY = "Retry starboard step"
    const val IMU_CAL_CANCEL = "Cancel calibration"
    const val IMU_CAL_CLOSE = "Close"
    const val IMU_CAL_CHECK = "Check"
    const val IMU_CAL_CLEAR = "Clear saved calibration (mount and compass)"
    fun imuCalCountdown(seconds: Int): String = "Measuring in $seconds s"

    const val IMU_COMPASS_TITLE = "Compass (BNO055 pods)"
    const val IMU_COMPASS_HINT = "Compass calibration is done once on the airframe, outside and away from vehicles and steel, motors off. Fit the Drone Pod to the drone, tap Start compass session, then turn the drone slowly through figure-eights and quarter turns and hold it still. The pod saves the result by itself; there is nothing to confirm. Only Drone Pods with a BNO055 IMU, firmware 0x010F or later."
    const val IMU_COMPASS_START = "Start compass session"
    const val IMU_COMPASS_END = BtrxRc32Text.STOP_WITHOUT_SAVING
    const val IMU_COMPASS_END_NOTE = "Ends the session. Nothing is saved by ending it early."
    const val IMU_COMPASS_CLOSE = "Close"
    const val IMU_COMPASS_WAITING = "Waiting for the first orientation report…"
    const val IMU_FIELD_OFF = "The magnetic field is off from the saved reference: move away from steel or power."
    const val IMU_REPEAT_PART_A = "The pod suggests repeating the level and starboard steps (the chip's accelerometer offsets moved)."

    /** "Session open: 1:23 of up to 5:00". */
    fun compassElapsed(seconds: Int): String {
        val s = seconds.coerceAtLeast(0)
        return "Session open: ${s / 60}:${"%02d".format(Locale.US, s % 60)} of up to 5:00"
    }

    /** "Compass: saved on the pod (heading quality good)" or "Compass: not saved". */
    fun compassSavedLine(saved: Boolean, hdgQ: Int?): String = if (saved) {
        val q = hdgQ?.let { " (heading quality ${P.hdgQName(it)})" } ?: ""
        "Compass: saved on the pod$q"
    } else "Compass: not saved"
    const val STEER_MUTED = "A steering source is muted on the Drone Pod."

    /**
     * [buildHash] is the paired pod HEALTH build. 32 from 0x0110, 8 when known and older,
     * and no number when the build is unknown.
     */
    fun steerMuteHint(buildHash: Int?): String {
        val holds = when (val limit = BtrxPodMuteSync.shownLimit(buildHash)) {
            null -> "The pod holds a limited number of mutes"
            else -> "The pod holds up to $limit mutes"
        }
        return "Tap the overlay on the stream view to mute its source (for example a search team); the next strongest takes its place. $holds; they clear when it restarts, and a muted source unheard for 60 s comes back under a new color."
    }

    /** Build to show in [steerMuteHint]: null while pod evidence is unknown or stale. */
    fun steerMuteBuild(s: BtrxDeskPodModel.Snapshot): Int? = when (val status = s.podBuild) {
        is BtrxPodBuild.Status.Ok -> status.build
        is BtrxPodBuild.Status.Old -> status.build
        else -> null
    }

    /** Bench line for the Desk Pod screen: src, hint word, kind, age (the swatch is drawn beside it). */
    fun steerLine(v: BtrxSteering.View): String =
        "Last STEER: src ${v.srcId} (${P.devClassName(v.devClass)}), ${v.hint.word}, ${ago(v.ageMs)} (steer_seq ${v.steerSeq})"

    /** The pairing steps with their result, for the per-step display. */
    const val WAITING_FOR_NOD = "Drone Pod is waiting for a nod."

    fun steps(p: BtrxDeskPodModel.Pairing, waitingForNod: Boolean = false, staged: Boolean = false): List<Step> {
        val order = listOf(PairStep.OPEN_WINDOW, PairStep.WAIT_NOD, PairStep.POD_FOUND, PairStep.CONFIRMING, PairStep.WAIT_KEY)
        val current = when (p.step) {
            PairStep.FAILED -> p.failedAt
            PairStep.CANCELLED, PairStep.IDLE -> null
            PairStep.PAIRED -> null
            else -> p.step
        }
        val currentIndex = current?.let { order.indexOf(it) } ?: if (p.step == PairStep.PAIRED) order.size else -1
        val c = p.candidate
        return order.mapIndexed { i, step ->
            val status = when {
                p.step == PairStep.IDLE -> StepStatus.PENDING
                p.step == PairStep.CANCELLED -> if (c != null && i <= 1) StepStatus.DONE else StepStatus.PENDING
                i < currentIndex -> StepStatus.DONE
                i == currentIndex -> if (p.step == PairStep.FAILED) StepStatus.FAILED else StepStatus.ACTIVE
                else -> StepStatus.PENDING
            }
            when (step) {
                PairStep.OPEN_WINDOW -> Step(
                    "Desk Pod opens its pairing window", status,
                    if (status == StepStatus.ACTIVE) "Asked over the link." else "",
                )
                PairStep.WAIT_NOD -> Step("Nod the drone pod twice", status, when (status) {
                    StepStatus.ACTIVE -> buildString {
                        append("${p.windowSecondsLeft} s left in the pairing window. Hold the pod still for 3 s, then tip it at least 25° and back, twice.")
                        if (waitingForNod) append(" $WAITING_FOR_NOD")
                    }
                    else -> ""
                })
                PairStep.POD_FOUND -> Step(
                    "Confirm the Drone Pod", status,
                    (c?.let { candidateLine(it) } ?: "") + if (p.podStale && status == StepStatus.ACTIVE) "\n$POD_STALE_HINT" else "",
                )
                PairStep.CONFIRMING -> Step("Drone Pod acknowledges", status, when {
                    p.aOk == null -> if (status == StepStatus.ACTIVE) "PAIR_CONFIRM sent (try ${p.confirmTries}); waiting for PAIR_ACK." else ""
                    p.aOk == 1 -> {
                        val port = when (p.bOk) {
                            1 -> " Port board heard on the cable in the last 3 s: yes."
                            0 -> " Port board heard on the cable in the last 3 s: no."
                            else -> ""
                        }
                        "The Drone Pod accepted the pairing.$port"
                    }
                    else -> "The Drone Pod did not take the pairing (a_ok=${p.aOk})." +
                        (p.ackFlags?.let { " flags=${P.statusFlagNames(it)}" } ?: "")
                })
                PairStep.WAIT_KEY -> Step("Drone Pod takes the key", status, when (status) {
                    StepStatus.ACTIVE -> buildString {
                        append("Waiting for the Drone Pod to take the key.")
                        if (staged) append(" $STAGED")
                    }
                    else -> ""
                })
                else -> Step(step.name, status, "")
            }
        }
    }

    fun candidateLine(c: BtrxDeskPodModel.Candidate): String =
        "%s  dev_a %08x  dev_b %08x  imu_ok %d  RSSI %d dBm  SNR %.1f dB".format(Locale.US, BtrxClient.nodeName(c.node), c.devA, c.devB, c.imuOk, c.rssi, c.snr)

    fun ago(ms: Long): String {
        val s = (ms.coerceAtLeast(0) / 1000)
        return if (s < 120) "$s s ago" else "${s / 60} min ago"
    }

    private fun hex4(v: Int) = "0x%04x".format(Locale.US, v)
}
