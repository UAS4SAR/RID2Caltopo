package org.ncssar.rid2caltopo.btrx

import org.ncssar.rid2caltopo.btrx.BtrxProtocol as P

/**
 * Everything the Desk Pod screen shows, and the "Pair drone pod" flow, independent
 * of the link (USB or Bluetooth) and of Android, so it is unit tested on the JVM.
 * The iPad has the same model in Swift (R2CCore BtrxDeskPodModel); keep them matching.
 *
 * Fed by the current link's [BtrxClient.Listener] callbacks, [setLink] and [tick]
 * (about once a second). Frames are sent through the attached [BtrxFrameSender]
 * outside this object's lock, so a link thread holding the client's lock can never
 * deadlock with a UI action holding this one.
 *
 * Pairing (brief section 6):
 *  1. "Desk Pod opens its pairing window": DESK_PAIR open to the Desk Pod's own node,
 *     the same frame Re-pair sends. A DESK_PAIR open=1 already seen (the app, or the
 *     Desk Pod button on older firmware), even in the connect backlog, counts while
 *     its window is open; see [BtrxDeskWindow].
 *  2. "Nod the drone pod twice": wait for a live PAIR_REQ while the window is open.
 *     PAIR_REQ outside an open window, or in the connect backlog, is never acted on.
 *  3. The operator confirms the pod shown (dev_a / dev_b, imu_ok, RSSI/SNR). The pod
 *     only takes PAIR_CONFIRM inside its own 60 s nod window, while it repeats PAIR_REQ
 *     every 2 s; the Desk Pod's window is advisory here. No PAIR_REQ for
 *     [POD_REQUEST_STALE_MS] marks the pod stale and asks for another nod. Only the
 *     same pod can revive a stale candidate; a different pod needs Pair drone pod again
 *     (a new DESK_PAIR open=1 goes back to step 2). A stale pod ends the flow once the
 *     Desk Pod window has closed or [POD_FOUND_MAX_MS] after it was found.
 *  4. PAIR_CONFIRM to that node, nonce echoed, non-zero pod_id ([P.podIdFor]);
 *     answered again if the same PAIR_REQ repeats during CONFIRMING (up to [MAX_CONFIRM_TRIES];
 *     not resent while waiting for the key). PAIR_ACK with a_ok 1 only stages the pairing
 *     ([PairStep.WAIT_KEY]): the stored pod stays until KEY_ACK status 0 from that node.
 *     The pod sends KEY_ACK status 0 only after the key is saved. The 60 s wait starts
 *     when the first PAIR_CONFIRM is sent, not when PAIR_ACK arrives.
 *     b_ok is 1 when the port board was heard on the cable in the last 3 s. It does not
 *     gate or fail pairing.
 * DESK_PAIR open=0 or the window running out ends steps 1-2 with a failure.
 *
 * Pod traffic (HEALTH, DETECT, RSSI/SNR) counts only when live: backlog frames can be
 * minutes old. Once a pod is paired, only its LoRa sender node is accepted. Relayed
 * frames carry pod A's pod_id, so a frame is accepted when that pod_id is 0 or the
 * paired pod's id and refused otherwise. A live frame from any other node is only remembered
 * (node, last heard, last non-zero pod_id) for [OTHER_POD_HEARD_MS]; it is not accepted for
 * steering, HEALTH, or IMU, and it never changes the pairing, the key, or [pairedPod].
 * No live frame from the paired pod for [PAIRED_QUIET_MS]
 * is shown too (any accepted frame counts as heard, not only HEALTH). An unconfirmed pod
 * (pod_id reset after a 10 s hold) stops transmitting.
 *
 * Steering (design doc section 41): live STEER frames from the paired pod (by node,
 * pod_id 0 or the paired one, like other pod traffic) feed [BtrxSteering]; the stream
 * view overlay shows only while the link is connected, a pod is paired and STEER keeps
 * arriving. [muteSteeringSource] / [clearSteeringMutes] send STEER_MUTE to that pod.
 * Nothing here ever makes a clue.
 *
 * Re-pair is only started by the operator ([repairDronePod]): the app broadcasts PAIR_OPEN
 * (to 0xFFFFFFFF, header pod_id 0) so any pod on the channel may open its window, and
 * DESK_PAIR to the Desk Pod opens the Desk Pod's window. The operator nods the Drone Pod;
 * whichever pod sends PAIR_REQ and then KEY_ACK status 0 becomes the remembered pod.
 * Until that KEY_ACK the remembered pod and its key stay as they were. The app never sends
 * PAIR_OPEN or starts pairing on its own (connect, tick, a silent pod, a different pod's
 * HEALTH, a pod_id mismatch). A new key is made only when a pairing completes. KEY_RESET
 * is retired and is never sent.
 *
 * Per-pod keys (build 0x010F): the Desk Pod's POD_KEYS table maps a node to the channel
 * commands to that pod use. The map is replaced whole on each table and cleared when the
 * link session resets. With no table, every frame stays on channel 0.
 * PAIR_CONFIRM, PAIR_OPEN, and every frame to the Desk Pod or to broadcast stay on 0.
 * The table is the source of truth for which Drone Pod is paired with this Desk Pod.
 * While nothing is paired, pairing is idle, and the user has not just forgotten a pod,
 * the app adopts one state 0 or 1 row it has actually heard (read-only: no frame is sent).
 * Firmware with no POD_KEYS falls back to a single confirmed HEALTH. A pod already seen
 * in a table (state 0 or 1) and missing from a later one is forgotten here. A pod never
 * listed, or listed only as state 2, is left as it is. A link dropout does not forget it.
 *
 * Own aircraft (saved) (firmware 0x0106): STEER_MUTE op 3 / 4 by src_id puts the address on
 * (takes it off) the pod's saved ignore list; FILTER_ACK answers. [savedIgnores] is this
 * app's record of what the pod took: the src_id each op 3 was sent with (per paired pod,
 * persisted by the caller), reused for op 4 even when the source is no longer heard. Up to
 * [MAX_PENDING_FILTERS] requests may wait; an 8-byte FILTER_ACK (0x0107) is matched by its
 * echoed src_id, a 6-byte one (0x0106) to the oldest waiting request of that op.
 *
 * IMU calibration (design doc section 29.3, firmware 0x0102): [BtrxImuCal] runs the flow;
 * IMU_CAL goes to the paired pod's node like STEER_MUTE, and only that pod's live
 * IMU_CAL_ACK (same filter as other pod traffic) answers it. STEER bit 6 feeds "Calibrated".
 */
class BtrxDeskPodModel(
    private val log: BtrxClient.Logger,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onPaired: (PairedPod) -> Unit = {},
    /** The saved-ignore src ids changed (persist them with the paired pod). */
    private val onSavedIgnores: (List<Int>) -> Unit = {},
    /**
     * The stored pod was cleared ([forgetPairedPod]). The caller drops the same
     * persisted copy Forget Drone Pod drops. Must not do slow work: it runs under this lock.
     */
    private val onUnpaired: () -> Unit = {},
    /** Saved "Active Bluetooth scanning" switch. Nothing stored means on. */
    initialActiveScan: Boolean = true,
    /** The switch changed (persist it). Must not do slow work: it runs under this lock. */
    private val onActiveScanChanged: (Boolean) -> Unit = {},
) {
    init {
        BtrxRc37Wire.inconsistentLog = { log.debug(it) }
    }

    enum class LinkKind { NONE, BLUETOOTH, USB }

    enum class LinkPhase {
        OFF, UNAVAILABLE, NO_PERMISSION, SCANNING, AWAITING_CHOICE, DECLINED,
        BONDING, CONNECTING, CONFIGURING, READY, RETRY_WAIT, PAUSED_FOR_USB,
    }

    data class LinkStatus(
        val kind: LinkKind = LinkKind.NONE,
        val phase: LinkPhase = LinkPhase.OFF,
        val detail: String = "",
        val deviceName: String? = null,
        /** Bluetooth: connect attempts that failed in a row (0 once a session reaches READY). */
        val failedAttempts: Int = 0,
        /** Bluetooth: why the latest of those attempts failed, e.g. "connection failed (status 147)". */
        val lastFailure: String? = null,
    )

    data class PairedPod(val node: Long, val podId: Long, val devA: Long, val devB: Long)

    enum class PairStep { IDLE, OPEN_WINDOW, WAIT_NOD, POD_FOUND, CONFIRMING, WAIT_KEY, PAIRED, FAILED, CANCELLED }

    data class Candidate(
        val node: Long, val assignedPodId: Long, val devA: Long, val devB: Long, val buildA: Int, val buildB: Int,
        val imuOk: Int, val roleA: Int, val roleB: Int, val nonceHex: String, val rssi: Int, val snr: Float,
        /** Arrival of the latest PAIR_REQ from this pod (they repeat every 2 s inside its nod window). */
        val lastRequestMs: Long = 0,
        /** Arrival of the PAIR_REQ that made this the candidate. */
        val foundMs: Long = lastRequestMs,
    ) {
        /** Brief section 6 failure cases: the port board missing or its motion sensor not OK. */
        val warnings: List<String>
            get() = buildList {
                if (devB == 0L || roleB != P.ROLE_PORT) add("The port board did not answer; check the cable between the boards. It can still pair but cannot nod again.")
                if (imuOk == 0) add("The Drone Pod's motion sensor is not OK.")
            }
    }

    data class Pairing(
        val step: PairStep = PairStep.IDLE,
        val message: String = "",
        /** The step that failed, for the per-step result display. */
        val failedAt: PairStep? = null,
        val windowSecondsLeft: Int = 0,
        val candidate: Candidate? = null,
        val aOk: Int? = null,
        val bOk: Int? = null,
        val ackFlags: Int? = null,
        val confirmTries: Int = 0,
        /** The pod stopped repeating PAIR_REQ: its own window has probably closed. Nod again. */
        val podStale: Boolean = false,
        /** "Re-pair Drone Pod": a failure leaves the remembered pod as it was until a new one is confirmed. */
        val repair: Boolean = false,
    )

    /** A STEER_MUTE op 3 / 4 waiting for its FILTER_ACK (oldest first in the snapshot). */
    data class PendingFilter(val op: Int, val srcId: Int, val sentMs: Long)

    data class HealthReading(val node: Long, val arrivalMs: Long, val rxRssi: Int, val rxSnr: Float, val health: P.Health)

    /**
     * A Drone Pod that is not the paired one, heard on the channel.
     * [podId] is the last non-zero frame header pod_id seen for [node], or 0 when none has arrived.
     */
    data class HeardPod(val node: Long, val lastHeardMs: Long, val podId: Long)

    data class Snapshot(
        val nowMs: Long,
        val link: LinkStatus,
        val bluetoothPausedForUsb: Boolean,
        val localNode: Long?,
        val role: P.RoleReport?,
        val dronePodHealth: HealthReading?,
        /** Other pods still on the air (last live frame within [OTHER_POD_HEARD_MS]; not the paired one). */
        val otherPodNodes: Int,
        /** Arrival of the latest live frame accepted from the paired node this session; 0 if none. */
        val lastPairedHeardMs: Long = 0,
        /** Other Drone Pods still on the air, most recently heard first. */
        val heardOtherPods: List<HeardPod> = emptyList(),
        val detectsLastMinute: Int,
        val lastDetectMs: Long?,
        val lastPacketRssi: Int?,
        val lastPacketSnr: Float?,
        val liveCounts: Map<String, Int>,
        val backlogCounts: Map<String, Int>,
        val windowOpen: Boolean,
        val windowSecondsLeft: Int,
        val windowFromBacklog: Boolean,
        val pairing: Pairing,
        /** HEALTH flags bit 7 (build 0x010F): a Drone Pod has an open PAIR_OPEN nod window. */
        val dronePodWaitingForNod: Boolean = false,
        /** HEALTH flags bit 4 while [PairStep.WAIT_KEY]: the candidate has staged the pairing. Not adopted. */
        val dronePodStaged: Boolean = false,
        val pairedPod: PairedPod?,
        /** Live frames from the paired node carrying an unexpected non-zero pod_id (refused). */
        val pairedPodIdMismatches: Int = 0,
        val lastMismatchPodId: Long? = null,
        /** Paired, connected, and no live frame from the paired pod for over [PAIRED_QUIET_MS]. */
        val pairedPodQuiet: Boolean = false,
        /** The stream-view steering overlay, or null when it must not show. */
        val steerOverlay: BtrxSteering.View? = null,
        /** The latest STEER whatever the link state, for the Desk Pod screen's bench line. */
        val lastSteer: BtrxSteering.View? = null,
        /** Debug: roll correction of the steering hint (off until the bench roll check). */
        val steeringRollCorrection: Boolean = BtrxSteering.ROLL_CORRECTION_DEFAULT,
        /** The Drone Pod IMU calibration flow (Desk Pod screen). */
        val imuCal: BtrxImuCal.View? = null,
        /** phone_lost from the Desk Pod's own HEALTH (build 0x0104); null before one or on older builds. */
        val deskPhoneLost: Long? = null,
        /** This session: packets dropped before btrx decoding, encrypted for another channel. */
        val droppedEncrypted: Int = 0,
        /** This session: packets dropped before btrx decoding, another port (not 256). */
        val droppedOtherPort: Int = 0,
        /** The Desk Pod's own HEALTH fields from build 0x0106 (reset reason etc.), or null. */
        val deskHealthExt: P.HealthExt? = null,
        /** The Desk Pod's own HEALTH supply fields (build 0x010B), or null. */
        val deskHealthPower: P.HealthPower? = null,
        /** The Desk Pod's own HEALTH status flags, or null before one arrives. */
        val deskHealthFlags: Int? = null,
        /** Paired pod build 0x0106+: "Own aircraft (saved)" is offered; else the local toggle only. */
        val savedIgnoreSupported: Boolean = false,
        /** Latest paired-pod HEALTH exclude_flags bit 0x10: the pod learned an own aircraft this boot. */
        val podLearnedOwnAircraft: Boolean = false,
        /** src ids the paired pod confirmed on its saved ignore list (FILTER_ACK ok=1). */
        val savedIgnores: List<Int> = emptyList(),
        /** Op 3 / 4 requests waiting for FILTER_ACK, oldest first. */
        val filterPending: List<PendingFilter> = emptyList(),
        /** The latest saved-ignore result, for the BTRX pane. */
        val filterMessage: String? = null,
        /** A failed ignore the user has not dismissed. Separate from [filterMessage]. */
        val ignoreWarning: String? = null,
        /** "Ignore all except this" on the pod (Nov 17): progress and what it added, or null. */
        val ignoreAll: IgnoreAllStatus? = null,
        /** Entries on the pod's saved ignore list, from the latest FILTER_ACK (null = none seen yet). */
        val podListStored: Int? = null,
        /** DESK_PAIR source of the latest open (1 button, 2 phone/USB, 3 PAIR_OPEN). */
        val deskWindowSource: Int = 0,
        /** Desk Pod button confirmation (build 0x0108): the Confirm/Cancel panel, or null. */
        val buttonConfirm: BtrxButtonConfirm.View? = null,
        /** The latest button result while it is shown on the map (non-blocking), or null. */
        val buttonNotice: BtrxButtonConfirm.Notice? = null,
        /** The latest button result, kept for the Desk Pod pane. */
        val buttonLastNotice: BtrxButtonConfirm.Notice? = null,
        val buttonConfirmLink: ButtonConfirmLink = ButtonConfirmLink.NO_LINK,
        /** When the Desk Pod reported a factory reset from its button (it comes back unpaired), until a pairing completes. */
        val deskResetAtMs: Long? = null,
        /** The last session ended with the Desk Pod silent (Nov 17), and no session has started since. */
        val deskSilent: Boolean = false,
        /** Why that session ended. */
        val deskSilentReason: String? = null,
        /** The Desk Pod's power was fine just before that session ended (link drop, not power). */
        val deskSilentPowerOk: Boolean = false,
        /** "Desk Pod restarted (power-on)" while fresh (the map chip), else null. */
        val deskRestartNotice: String? = null,
        /** The latest restart after a link drop, kept for the Desk Pod screen. */
        val deskRestart: BtrxDeskPodPower.Restart? = null,
        /** The Desk Pod's own standard DeviceMetrics, when it sent any. */
        val deskDeviceMetrics: MeshtasticSerial.DeviceMetrics? = null,
        val deskDeviceMetricsAtMs: Long? = null,
        /** The Desk Pod choice card, while this session is waiting for Yes, a row, or No/None. */
        val deskPodChoice: BtrxDeskPodChoice.Card? = null,
        /** In-memory choice for this process. The Bluetooth link switch does not change it. */
        val deskChoicePhase: BtrxDeskPodChoice.Phase = BtrxDeskPodChoice.Phase.NOT_ASKED,
        /** Newest-kept dropouts this process (at most 20), oldest first. Not persisted. */
        val deskLinkDrops: List<BtrxDeskLinkDrops.Drop> = emptyList(),
        /** Completed dropouts this process. An open drop is not included. Not capped at 20. */
        val deskLinkDropCount: Int = 0,
        /** "Active Bluetooth scanning" (RC-28). Default on. */
        val activeScanRequested: Boolean = true,
        /** Paired Drone Pod's scan mode from its HEALTH. Other pods do not count. */
        val podScanMode: BtrxScanMode = BtrxScanMode.UNKNOWN,
        /** A failed scan change the user has not dismissed. Separate from [ignoreWarning]. */
        val scanWarning: String? = null,
        /** Link health line for the scanning switch. */
        val scanStatusText: String = BtrxScan.MODE_UNKNOWN,
        /** RC-30: Drone Pod mute sync warnings (not taken, no mutes, list full). */
        val podMuteWarnings: List<String> = emptyList(),
        /** True once a BNO055 calibration tail, extended ack, or ORIENT has been seen. */
        val sawBno055: Boolean = false,
        /** Paired Drone Pod build, when a HEALTH has given one. */
        val droneBuild: Int? = null,
        /** Desk Pod build: ROLE_REPORT when it is a Desk Pod, else its own HEALTH. Null before either. */
        val deskBuild: Int? = null,
        /** Newest STEER roll, degrees (roll_x2 / 2). Null before the first STEER. */
        val steerRollDeg: Double? = null,
        /** Newest STEER pitch, degrees (pitch_x2 / 2). Null before the first STEER. */
        val steerPitchDeg: Double? = null,
        /** Seconds since that STEER. Null before the first STEER. */
        val steerAttitudeAgeS: Long? = null,
        /** SRC_REPORT counters for this link. Shown once a report has arrived. */
        val sawSrcReport: Boolean = false,
        val srcUnsent: Int = 0,
        val srcLost: Int = 0,
        val srcMissed: Int = 0,
        val readDeviceInfo: Boolean = true,
        val includePrivateAddresses: Boolean = false,
        /** Paired Drone Pod build evidence. [droneBuild] can still hold a stale HEALTH. */
        val podBuild: BtrxPodBuild.Status = BtrxPodBuild.Status.Unknown,
        /** A parsed SRC_REPORT from the paired pod within the last 15 s. */
        val podReporting: Boolean = false,
        /** Starboard HEALTH bytes 70-71. Null before a 72-byte HEALTH. 0 = port build unknown. */
        val portBuild: Int? = null,
        /** Starboard HEALTH byte 29, from the latest paired-pod HEALTH. */
        val starboardScanning: Int? = null,
        /** Desk Pod HEALTH byte 29. Null before a Desk Pod HEALTH. */
        val deskScanning: Int? = null,
    ) {
        val roleSupported: Boolean get() = role != null && P.buildSupported(role.buildHash)
        /** An op 3 / 4 for [srcId] is waiting for its FILTER_ACK. */
        fun filterPendingFor(srcId: Int): Boolean = filterPending.any { it.srcId == srcId }
        /** What opened the Desk Pod's current window (DESK_PAIR source), 0 when closed. */
        val windowSource: Int get() = if (windowOpen) deskWindowSource else 0
        /**
         * The "Pair the Drone Pod that's on the air" button: the paired pod is quiet, another
         * pod is on the air, and pairing is not already in a step. Tapping it only opens the
         * existing Re-pair confirmation; a frame never starts pairing.
         */
        val canPairHeardPod: Boolean
            get() = pairedPodQuiet && heardOtherPods.isNotEmpty() && pairing.step !in ACTIVE_STEPS
    }

    /** Whether this app keeps the Desk Pod asking before its button acts (the keepalive). */
    enum class ButtonConfirmLink {
        /** Keepalive every 5 s: the Desk Pod asks here first. */
        ON,
        /** No ready link to the Desk Pod. */
        NO_LINK,
        /** The Desk Pod reports a build before 0x0108 (or none yet): its button acts at once. */
        OLD_FIRMWARE,
        /** The app is not in front, so it cannot show the panel: the button acts at once. */
        NOT_IN_FRONT,
    }

    private var sender: BtrxFrameSender? = null
    private var link = LinkStatus()
    private var pausedForUsb = false
    private var localNode: Long? = null
    private var role: P.RoleReport? = null
    private val window = BtrxDeskWindow()
    private var pairing = Pairing()
    private var deskChoice = BtrxDeskPodChoice.State()
    private var deskChoiceCard: BtrxDeskPodChoice.Card? = null
    /** Dropouts of the accepted Desk Pod this process. Reset only when the choice is. */
    private val deskLinkDrops = BtrxDeskLinkDrops { BtrxFieldLog.debug(log, it) }
    /** True once the choice is APPROVED or a USB debug link has been READY. */
    private var dropTracking = false
    /** This process saw link phase READY. A later non-READY phase is a lost link, not a first connect. */
    private var deskLinkWasReady = false
    /** [detach] reason, used when the next [setLink] has no failure text of its own. */
    private var detachReason: String? = null
    private var stepDeadlineMs = 0L
    /** When the first PAIR_CONFIRM of this attempt was sent. Repeats do not change it. 0 = none yet. */
    private var confirmAtMs = 0L
    private var pairedPod: PairedPod? = null
    /**
     * Saved paired_pod pref, not a pairing. Startup stores it here and leaves [pairedPod] null.
     * Adoption of the same node restores [pairedHintIgnores], and dev_a/dev_b when the pod id matches.
     */
    private var pairedHint: PairedPod? = null
    private var pairedHintIgnores: List<Int> = emptyList()
    /** Desk Pod [localNode] at the adoption or [commitPairing] that set [pairedPod]. */
    private var pairedVia: Long? = null
    /** This paired pod has been listed in a POD_KEYS table in state 0 or 1. Reset when the pod changes. */
    private var pairedSeenInTable = false
    /** [pairedPod] came from the confirmed-HEALTH fallback, not from a table or a commit. */
    private var pairedFromHealth = false
    /** Adopted because the saved hint matched a live frame, before a key table confirmed it. */
    private var pairedFromHint = false
    /**
     * Forget / Replace Drone Pod sticks until this link session ends, a pairing commits,
     * or Look for Desk Pods ([onLookForDeskPods]). Otherwise the table would adopt it again.
     */
    private var adoptionSuppressed = false
    /** [localNode] when the user forgot the pod. A later [onConfigured] for a different node ends the hold. */
    private var adoptionHoldDesk: Long? = null
    /** Arrival of the latest live frame accepted from the stored paired node this session; 0 = none. */
    private var lastPairedHeardMs = 0L
    private var lastHealth: HealthReading? = null
    /** Port build and starboard scanning from a paired starboard HEALTH in the connect backlog. */
    private var backlogPortBuild: Int? = null
    private var backlogStarboardScanning: Int? = null
    private val cable = BtrxRc476.Cable()
    /** Elapsed time when [pairedPod] was last paired or adopted. 0 when unpaired. */
    private var pairedAtMs = 0L
    /** Latest live STEER flags from the paired pod. Null until one arrives. */
    private var steerImuOk: Boolean? = null
    private var steerImuCal: Boolean? = null
    private var steerAtMs: Long? = null
    /** Latest chosen-target SRC_REPORT record age, ms. Null when that report had no target record. */
    private var steerRecAgeMs: Long? = null
    /** Latest chosen-target record time minus attitude sample time, ms. */
    private var steerAttGapMs: Long? = null
    /** Desk Pod HEALTH LoRa of the last packet that board heard. Null before one arrives. 0 = none. */
    private var deskLoraRssi: Int? = null
    private var deskLoraSnr: Int? = null
    /** Last SCAN_CFG_ACK scan mode was active. Null until an ack arrives. */
    private var scanAckedActive: Boolean? = null
    /** HEALTH flags bit 7 seen on a live pod that is not the remembered one, during an active pairing. */
    private var peekedWaitNod = false
    /** HEALTH flags bit 4 seen on the candidate node while it is not the remembered pod, during WAIT_KEY. */
    private var peekedStaged = false
    private var deskPhoneLost: Long? = null
    private var deskHealthExt: P.HealthExt? = null
    private var deskHealthPower: P.HealthPower? = null
    private var deskHealthFlags: Int? = null
    private val savedIgnores = sortedSetOf<Int>()
    private val pendingFilters = ArrayList<PendingFilter>()
    private var filterMessage: String? = null
    private var ignoreWarning: String? = null
    private var ignoreWarningKind = BtrxIgnoreWarning.KIND_NONE
    private var ignoreWarningSrc = 0
    val sessionIgnore = BtrxSessionIgnoreSync()
    private var muteFramesWindow = ArrayDeque<Long>()
    private var activeScanRequested = initialActiveScan
    private var podScanMode = BtrxScanMode.UNKNOWN
    private var scanWarning: String? = null
    /** A SCAN_CFG still needs to go out (the link was not ready, or it dropped mid-send). */
    private var scanWantSend = false
    /** A SCAN_CFG is out and waiting for SCAN_CFG_ACK. */
    private var scanInFlight = false
    private var scanSentAtMs = 0L
    /** The one allowed retry after a missing ack has been sent. */
    private var scanRetried = false
    /** This in-flight SCAN_CFG is the single health-mismatch resend. */
    private var scanSentForMismatch = false
    /** The next ACTIVE/PASSIVE HEALTH from the paired pod decides a match. */
    private var scanArmHealth = false
    /** A mismatch was already resent once for this request. */
    private var scanHealthResent = false

    // "Ignore all except this" (Nov 17): op 3 for many src_ids, paced by MAX_PENDING_FILTERS.
    private val bulkQueue = ArrayList<Pair<Int, Int>>()   // (op, srcId) not sent yet
    private val bulkSent = HashMap<Int, Int>()            // srcId -> op, sent, waiting for FILTER_ACK
    private val bulkSaved = LinkedHashSet<Int>()          // src_ids this action got onto the pod; Restore removes only these
    private var bulkRefused = 0
    private var bulkOverLimit = 0
    private var bulkRemoved = 0
    private var bulkRestoring = false
    private var bulkActive = false
    private var podListStored: Int? = null
    /** The Desk Pod's own latest live HEALTH this session: uptime_s and arrival (logged when the link drops). */
    private var deskUptimeS: Long? = null
    private var deskHealthAtMs = 0L
    private var droppedEncrypted = 0
    private var droppedOtherPort = 0
    /** Node id -> last live frame from a Drone Pod that is not the paired one. Expired entries stay until cleared, so a later frame can keep the last non-zero pod_id. */
    private val otherPods = HashMap<Long, HeardPod>()
    private val detectTimes = ArrayDeque<Long>()
    private var lastDetectMs: Long? = null
    private var lastRssi: Int? = null
    private var lastSnr: Float? = null
    private val liveCounts = sortedMapOf<String, Int>()
    private val backlogCounts = sortedMapOf<String, Int>()
    /** Node -> channel from the latest POD_KEYS, state 0 or 1 only. Channel 0 is stored and sends as 0. */
    private val podChannels = HashMap<Long, Int>()
    /** A non-empty POD_KEYS table has been applied. Until then the confirmed-HEALTH fallback may adopt. */
    private var podKeysOnThisLink = false
    /** Any live POD_KEYS, including an empty table. A backlog reply does not set this. */
    private var livePodKeysApplied = false
    /** Node -> last live frame and last non-zero header pod_id. Backlog is not recorded. Cleared with the link. */
    private val podHeard = HashMap<Long, HeardPod>()
    /** Latest HEALTH build from each pod node this link session, including connect-backlog HEALTH. */
    private val lastPodHealthBuild = HashMap<Long, Pair<Int, Long>>()
    /** Confirmed HEALTH (confirmed == 1, non-zero pod_id) while this link has no POD_KEYS. Cleared with the link. */
    private val confirmedHealth = HashMap<Long, HeardPod>()
    private val outbox = ArrayList<Outgoing>()
    private var podIdMismatches = 0
    private var lastMismatchPodId: Long? = null
    /** Start of the current wait for the paired pod's HEALTH (session start, pairing, restore). */
    private var quietWatchSinceMs = 0L
    private val steering = BtrxSteering()
    /** Used only when the bearing layer is not the owner of the steering target. */
    private val steerTarget = BtrxSrcTarget()
    /** Last ATT_OK attitude, used when this model builds the steering sample itself. */
    private val attitudeHold = BtrxAttitudeHold()
    /**
     * The bearing layer picks the target (focus, hysteresis, mutes) and feeds it through
     * [onSrcSample]. While this is set, a SRC_REPORT does not pick a target of its own.
     */
    @Volatile var enginePicksTarget: Boolean = false
    /** STEER_MUTE op 3 went out for own aircraft. The bearing layer records the src id. */
    var onOwnOp3: ((Int) -> Unit)? = null
    private val podMutes = BtrxPodMutePlanner()
    private val ownIgnore = BtrxOwnIgnore()
    /** src id the automatic DJI rule just saved. The bearing layer ignores it locally. */
    var onOwnSaved: ((Int) -> Unit)? = null
    /** Src ids already logged as kept visible despite STEER bit 5. */
    private val bit5Kept = HashSet<Int>()
    private var podMuteWarnings: List<String> = emptyList()
    private var muteResetAtMs: Long? = null
    private data class MuteReset(
        val trigger: String,
        val podTMs: Long? = null,
        val prevTMs: Long? = null,
        val podMute: Int = 0,
        val held: Int = 0,
    )
    private var muteResetPending: MuteReset? = null
    private var lastPodMuteCount = 0
    private val imuCal = BtrxImuCal()
    private val compassTrust = BtrxCompassTrust(clock)
    private val uiGateLog = BtrxUiGateLog()
    private var ackMountAt: Long? = null
    private var ackMountCal: Boolean? = null
    private var healthMountAt: Long? = null
    private var healthMountCal: Boolean? = null
    private var steerRollX2: Int? = null
    private var steerPitchX2: Int? = null
    private val buttonConfirm = BtrxButtonConfirm(log)
    /** The panel host is on screen (app in front); set by the UI. */
    private var buttonPanelAvailable = false
    /** The Desk Pod's build from its own HEALTH, when no ROLE_REPORT gave it. */
    private var deskHealthBuild: Int? = null
    /** Desk Pod HEALTH byte 29 (scanning). Null before a live Desk Pod HEALTH. */
    private var deskHealthScanning: Int? = null
    private var deskResetAtMs: Long? = null
    private val power = BtrxDeskPodPower()

    // ---- link ----

    fun setLink(status: LinkStatus, bluetoothPausedForUsb: Boolean = false) {
        val sends = synchronized(this) {
            val previous = link
            link = status
            pausedForUsb = bluetoothPausedForUsb
            if (status.phase == LinkPhase.READY) deskLinkWasReady = true
            if (deskChoice.phase == BtrxDeskPodChoice.Phase.APPROVED) dropTracking = true
            if (status.kind == LinkKind.USB && status.phase == LinkPhase.READY) dropTracking = true
            if (dropTracking) {
                // USB taking over from Bluetooth is the pause, not a dropout. A later leave of USB READY is.
                val usbTakeover = bluetoothPausedForUsb && previous.kind != LinkKind.USB &&
                    status.kind == LinkKind.USB && status.phase != LinkPhase.READY
                val phase = if (usbTakeover) LinkPhase.PAUSED_FOR_USB else status.phase
                val raw = status.lastFailure?.takeIf { it.isNotBlank() }
                    ?: status.detail.takeIf { it.isNotBlank() }
                    ?: detachReason
                deskLinkDrops.onPhase(phase, clock(), raw)
            }
            detachReason = null
            // READY is the user's accepted Desk Pod (a USB debug link counts too). Adoption waits for it.
            if (status.phase == LinkPhase.READY) {
                val had = pairedPod
                considerAdoption()
                if (previous.phase != LinkPhase.READY && had != null && pairedPod != null) {
                    sendScanLocked("link ready")
                    muteSessionResetLocked(BtrxPodMuteSync.TRIGGER_LINK)
                    resendGattqLocked()
                }
            } else if (previous.phase == LinkPhase.READY) {
                endPinpointTempLocked(BtrxPodMuteSync.REASON_DISCONNECT)
                scanLinkDownLocked()
                resetPodBuildLocked()
                endTargetedQueryOnDisconnectLocked()
            }
            takeOutbox()
        }
        deliver(sends)
    }

    /**
     * A scan round saw one or more Desk Pods. The prompt opens once per session;
     * a later list does not replace the snapshot the operator is looking at.
     */
    @Synchronized
    fun offerDeskPods(
        seen: List<BtrxDeskPodChoice.Candidate>,
        nodes: Map<String, String>,
        lastConnectedMs: Map<String, Long>,
        remembered: String?,
        nowMs: Long,
    ) {
        val next = BtrxDeskPodChoice.onCandidates(deskChoice, seen, nodes)
        val opened = deskChoice.phase != BtrxDeskPodChoice.Phase.ASKING && next.phase == BtrxDeskPodChoice.Phase.ASKING
        deskChoice = next
        if (opened) deskChoiceCard = BtrxDeskPodChoice.cardFor(next, nodes, lastConnectedMs, remembered, nowMs)
    }

    /** Yes, No/None, or a row. The link acts on the [BtrxDeskPodChoice.Decision]. */
    @Synchronized
    fun answerDeskPod(answer: BtrxDeskPodChoice.Answer): BtrxDeskPodChoice.Decision {
        val before = deskChoice
        val next = BtrxDeskPodChoice.answered(before, answer)
        deskChoice = next
        if (next.phase != BtrxDeskPodChoice.Phase.ASKING) deskChoiceCard = null
        val decision = BtrxDeskPodChoice.decision(before, next)
        val replaced = before.phase == BtrxDeskPodChoice.Phase.APPROVED &&
            next.phase == BtrxDeskPodChoice.Phase.APPROVED && before.approvedId != next.approvedId
        if (decision is BtrxDeskPodChoice.Decision.Decline || replaced) {
            deskLinkDrops.reset()
            detachReason = null
        }
        if (next.phase == BtrxDeskPodChoice.Phase.DECLINED) dropTracking = false
        if (next.phase == BtrxDeskPodChoice.Phase.APPROVED) dropTracking = true
        return decision
    }

    /** Look for Desk Pods or Forget Desk Pod. Not the in-app Bluetooth link switch. */
    @Synchronized
    fun resetDeskChoice() {
        deskChoice = BtrxDeskPodChoice.reset()
        deskChoiceCard = null
        deskLinkDrops.reset()
        dropTracking = false
        detachReason = null
    }

    /** A new session (new [BtrxClient]) on the current link. Counters restart; the window and the paired pod do not. */
    fun attach(sender: BtrxFrameSender) {
        val sends = synchronized(this) {
            this.sender = sender
            localNode = null
            clearLinkPodTables()
            role = null
            deskPhoneLost = null
            deskHealthExt = null
            deskHealthPower = null
            deskUptimeS = null; deskHealthAtMs = 0L
            deskHealthFlags = null
            droppedEncrypted = 0; droppedOtherPort = 0
            liveCounts.clear(); backlogCounts.clear()
            detectTimes.clear()
            deskHealthBuild = null
            deskLoraRssi = null
            deskLoraSnr = null
            buttonConfirm.newSession()
            quietWatchSinceMs = clock()
            lastPairedHeardMs = 0L
            peekedWaitNod = false
            peekedStaged = false
            power.onSessionStarted()
            // A Desk Pod connect whose phase is already READY (the session started after the link).
            if (link.phase == LinkPhase.READY && pairedPod != null) {
                sendScanLocked("link ready")
                muteSessionResetLocked(BtrxPodMuteSync.TRIGGER_LINK)
                resendGattqLocked()
            }
            takeOutbox()
        }
        deliver(sends)
    }

    /** The session ended. A pairing in progress fails: its frames would go nowhere. */
    fun detach(sender: BtrxFrameSender, reason: String) {
        synchronized(this) {
            if (this.sender !== sender) return
            this.sender = null
            detachReason = reason
            log.debug(linkDropLine(reason, clock()))
            val now = clock()
            val powerOk = BtrxDeskPodPower.powerOkAtDrop(
                deskHealthPower, if (deskHealthAtMs > 0L) now - deskHealthAtMs else null,
                power.metrics, power.metricsAtMs?.let { now - it },
            )
            power.onDrop(reason, now, powerOk)?.let { log.warn(it) }
            if (pairing.step in ACTIVE_STEPS) fail(pairing.step, "The link to the Desk Pod was lost ($reason).")
            if (pendingFilters.isNotEmpty()) filterMessage = "No answer from the Drone Pod: the link to the Desk Pod was lost."
            if (ignoresWaitingLocked()) setIgnoreWarning(BtrxIgnoreWarning.linkLost(), BtrxIgnoreWarning.KIND_LINK, 0)
            pendingFilters.clear()
            bulkStopLocked(forget = false, why = "the link to the Desk Pod was lost")
            imuCal.linkLost(reason)
            buttonConfirm.linkLost(clock(), reason)
            scanLinkDownLocked()
            otherPods.clear()
            clearLinkPodTables()
            // RC-24b: do not clear pairedPod on a plain link dropout of the same Desk Pod.
            // Steering, IMU calibration, saved-ignore state, and the map chip all require the
            // link to be READY before they act on the pod. Clearing here would reset those and
            // flap the map chip on every Bluetooth blip. The pod is kept and checked again by
            // the first POD_KEYS after reconnect (a pod seen in a table, then absent, is cleared)
            // and by onConfigured when the Desk Pod node changed.
            // The user's Forget/Replace hold lasts only for this link session.
            adoptionSuppressed = false
            adoptionHoldDesk = null
        }
    }

    /** POD_KEYS and the per-link heard maps. The paired pod and its seen-in-table flag stay. */
    private fun clearLinkPodTables() {
        podChannels.clear()
        podKeysOnThisLink = false
        livePodKeysApplied = false
        podHeard.clear()
        confirmedHealth.clear()
        lastPodHealthBuild.clear(); lastPodHealthReading.clear()
    }

    /**
     * Logged when a session ends (Nov 16: tell a Desk Pod reboot from a radio drop): the
     * Desk Pod's and the Drone Pod's last HEALTH uptime and age. Same text on the iPad.
     */
    private fun linkDropLine(reason: String, nowMs: Long): String {
        val desk = deskUptimeS?.let { "Desk Pod last HEALTH uptime_s=$it, ${(nowMs - deskHealthAtMs) / 1000} s ago" }
            ?: "no Desk Pod HEALTH this session"
        val pod = lastHealth?.let { "Drone Pod last HEALTH uptime_s=${it.health.uptimeS}, ${(nowMs - it.arrivalMs) / 1000} s ago" }
            ?: "no Drone Pod HEALTH"
        return "link drop ($reason): $desk; $pod"
    }

    /**
     * Installs [pod] as the paired Drone Pod. Startup does not call this: the saved pref is only
     * a hint ([rememberPairedHint]) until a table or a confirmed HEALTH adopts it, or a pairing commits.
     * Tests that already decided which pod is paired still install it here, with that pod's exact id.
     */
    @Synchronized
    fun restorePairedPod(pod: PairedPod?, savedIgnoreIds: Collection<Int> = emptyList()) {
        if (pod != pairedPod) {
            imuCal.reset() // another pod: its calibration state is not known
            clearMountEvidenceLocked()
            steerImuOk = null
            steerImuCal = null
            steerAtMs = null
            steerRecAgeMs = null
            steerAttGapMs = null
            steerRollX2 = null
            steerPitchX2 = null
            resetPodBuildLocked()
        }
        pairedPod = pod
        pairedAtMs = if (pod != null) clock() else 0L
        pairedVia = if (pod != null) localNode else null
        pairedSeenInTable = false
        pairedFromHealth = false
        pairedFromHint = false
        if (pod != null) {
            adoptionSuppressed = false
            adoptionHoldDesk = null
        }
        lastPairedHeardMs = 0L
        savedIgnores.clear()
        if (pod != null) savedIgnores += savedIgnoreIds.filter { it in 1..0xFFFF }
        pendingFilters.clear(); filterMessage = null
        clearIgnoreWarning()
        bulkStopLocked(forget = true, why = null)
        otherPods.clear()
        quietWatchSinceMs = clock()
    }

    /** Startup: remember the saved pref. Does not set [pairedPod], enable IMU, or start steering. */
    @Synchronized
    fun rememberPairedHint(pod: PairedPod?, savedIgnoreIds: Collection<Int> = emptyList()) {
        pairedHint = pod
        pairedHintIgnores = savedIgnoreIds.filter { it in 1..0xFFFF }
    }

    /** "Look for Desk Pods": a Forget/Replace hold no longer blocks adoption. */
    fun onLookForDeskPods() {
        val sends = synchronized(this) {
            if (!adoptionSuppressed) return@synchronized emptyList()
            adoptionSuppressed = false
            adoptionHoldDesk = null
            considerAdoption()
            takeOutbox()
        }
        deliver(sends)
    }

    /**
     * "Replace Drone Pod" (after the operator confirmed): forget the current pod in this app,
     * then start pairing. There is no unpair message. PAIR_CONFIRM with confirm=0 is declined
     * and the pod keeps its pairing. The pod keeps its previous pairing and key until a new
     * pairing fully completes (KEY_ACK status 0), or a factory reset. This app ignores the old
     * pod from now on; it keeps sending until that new pairing completes.
     */
    fun replacePairedPod() {
        synchronized(this) {
            val old = pairedPod
            forgetPairedPod()
            if (old != null) {
                log.debug("pairing: Drone Pod ${BtrxClient.nodeName(old.node)} pod_id=%08x unpaired in this app to replace it; ".format(old.podId) +
                    "the pod keeps its own pairing until a new pairing completes")
            }
        }
        startPairing()
    }

    @Synchronized
    fun forgetPairedPod() {
        val had = pairedPod
        clearPairedPodLocked(userInitiated = true)
        if (had != null) {
            log.debug("pairing: Drone Pod ${BtrxClient.nodeName(had.node)} unpaired in this app")
        }
    }

    /**
     * Drops [pairedPod] and the saved hint. [userInitiated] holds adoption off until the link
     * session ends, a pairing commits, or Look for Desk Pods. A table drop does not hold it:
     * the same table may adopt a different pod.
     */
    private fun clearPairedPodLocked(userInitiated: Boolean) {
        if (pairedPod == null) return
        endTargetedQueryOnDisconnectLocked()
        clearPodStateLocked("the Drone Pod was unpaired")
        pairedPod = null
        pairedAtMs = 0L
        lastHealth = null
        backlogPortBuild = null
        backlogStarboardScanning = null
        resetPodBuildLocked()
        lastPairedHeardMs = 0L
        pairedVia = null
        pairedSeenInTable = false
        pairedFromHealth = false
        pairedFromHint = false
        pairedHint = null
        pairedHintIgnores = emptyList()
        if (userInitiated) {
            adoptionSuppressed = true
            adoptionHoldDesk = localNode
        }
        onUnpaired()
    }

    /** Everything this app keeps per paired pod (saved ignores, pending changes, steering, calibration). */
    private fun clearPodStateLocked(why: String) {
        if (savedIgnores.isNotEmpty()) {
            // The old pod keeps its list in flash; this app no longer knows it is paired to it.
            log.debug("own aircraft (saved): forgetting ${savedIgnores.size} saved id(s) with the unpaired pod")
            savedIgnores.clear(); onSavedIgnores(emptyList())
        }
        pendingFilters.clear(); filterMessage = null
        clearIgnoreWarning()
        clearScanLocked()
        bulkStopLocked(forget = true, why = why)
        otherPods.clear()
        podIdMismatches = 0; lastMismatchPodId = null
        steering.reset()
        imuCal.reset()
        ownIgnore.reset()
        clearMountEvidenceLocked()
        steerImuOk = null
        steerImuCal = null
        steerAtMs = null
        steerRecAgeMs = null
        steerAttGapMs = null
        steerRollX2 = null
        steerPitchX2 = null
    }

    // ---- client listener ----

    /**
     * The connect backlog has drained. A POD_KEYS reply that arrived inside it was ignored,
     * so ask once more unless a live table has already been applied on this link.
     */
    fun onConnectBacklogDrained() {
        val sends = synchronized(this) {
            if (livePodKeysApplied) return@synchronized emptyList()
            val node = localNode ?: return@synchronized emptyList()
            if (sender?.isReady != true) return@synchronized emptyList()
            log.debug("pairing: POD_KEYS re-request after connect backlog")
            enqueue(node, channel0 = true) { seq -> P.podKeysRequestFrame(seq) }
            takeOutbox()
        }
        deliver(sends)
    }

    /** The link knows the Desk Pod's node. Asks for POD_KEYS and does not wait for the answer. */
    fun onConfigured(node: Long) {
        val sends = synchronized(this) {
            // A different Desk Pod ends a Forget hold. The same node (a reconnect) does not.
            if (adoptionSuppressed && adoptionHoldDesk != null && adoptionHoldDesk != node) {
                adoptionSuppressed = false
                adoptionHoldDesk = null
            }
            val via = pairedVia
            val pod = pairedPod
            if (pod != null && via != null && via != node) {
                log.debug("pairing: Drone Pod ${BtrxClient.nodeName(pod.node)} was paired through Desk Pod ${BtrxClient.nodeName(via)}; this Desk Pod is ${BtrxClient.nodeName(node)}; unpaired in this app")
                clearPairedPodLocked(userInitiated = false)
            }
            localNode = node
            // A confirmed HEALTH that arrived before this node was known is still in confirmedHealth.
            considerAdoption()
            enqueue(node, channel0 = true) { seq -> P.podKeysRequestFrame(seq) }
            takeOutbox()
        }
        deliver(sends)
    }

    /** A non-btrx packet the client dropped (encrypted for another channel, or another port). */
    /** The Desk Pod's own standard Meshtastic DeviceMetrics (node_info or TELEMETRY_APP). */
    @Synchronized
    fun onDeskDeviceMetrics(metrics: MeshtasticSerial.DeviceMetrics, source: String) {
        power.onDeviceMetrics(metrics, source, clock())
    }

    @Synchronized
    fun onPacketDropped(encrypted: Boolean) { if (encrypted) droppedEncrypted++ else droppedOtherPort++ }

    @Synchronized
    fun onLocalRoleReport(report: P.RoleReport) {
        role = report
        if (pairing.step == PairStep.WAIT_KEY && report.flags and P.FLAG_PAIRING_HELD != 0) failKeyHeld()
    }

    fun onFrame(frame: P.Frame, meta: BtrxClient.RadioMeta) {
        val sends = synchronized(this) {
            handleFrame(frame, meta)
            takeOutbox()
        }
        deliver(sends)
    }

    private fun handleFrame(frame: P.Frame, meta: BtrxClient.RadioMeta) {
        val counts = if (meta.backlog) backlogCounts else liveCounts
        counts[frame.typeName] = (counts[frame.typeName] ?: 0) + 1
        val fromDesk = if (org.ncssar.rid2caltopo.core.CoreFlags.btrxProtocol) {
            org.ncssar.rid2caltopo.core.R2cNative.deskFromDesk(localNode, meta.fromNode)
                ?: (localNode == null || meta.fromNode == localNode)
        } else {
            localNode == null || meta.fromNode == localNode
        }
        try {
            when (frame.type) {
                P.DESK_PAIR -> if (fromDesk) onDeskPair(frame, meta)
                // Desk Pod button confirmation (0x0108): live asks from the Desk Pod itself only.
                P.CONFIRM_REQ -> if (fromDesk && !meta.backlog) onConfirmReq(P.parseConfirmReq(frame.payload))
                // Pairing frames come from whichever pod is being paired, so they are not filtered.
                P.PAIR_REQ -> onPairReq(P.parsePairReq(frame.payload), meta)
                P.PAIR_ACK -> onPairAck(P.parsePairAck(frame.payload), meta)
                P.KEY_ACK -> if (!meta.backlog) onKeyAck(frame, P.parseKeyAck(frame.payload), meta)
                // Live table from the Desk Pod. A bad table is ignored and leaves the previous map.
                P.POD_KEYS -> if (fromDesk && !meta.backlog) {
                    try {
                        onPodKeys(P.parsePodKeys(frame.payload))
                    } catch (e: P.PayloadException) {
                        log.warn("POD_KEYS ignored: ${e.message}")
                    }
                }
                // The Desk Pod's own HEALTH (sent to its app from build 0x0104): only phone_lost is shown.
                P.HEALTH -> if (localNode != null && meta.fromNode == localNode) {
                    if (!meta.backlog) {
                        val h = P.parseHealth(frame.payload)
                        h.phoneLost?.let { deskPhoneLost = it }
                        h.ext?.let { deskHealthExt = it }
                        h.power?.let { w ->
                            BtrxDeskPodText.deskSupplyChange(deskHealthPower, w)?.let { log.debug(it) }
                            deskHealthPower = w
                        }
                        deskUptimeS = h.uptimeS
                        deskHealthBuild = h.buildHash
                        deskHealthScanning = h.scanning
                        deskHealthFlags = h.flags
                        deskLoraRssi = h.loraRssi
                        deskLoraSnr = h.loraSnr
                        deskHealthAtMs = meta.arrivalMs
                        power.onDeskHealth(h.uptimeS, h.ext?.resetReason, meta.arrivalMs)?.let { log.warn(it) }
                        if (pairing.step == PairStep.WAIT_KEY && h.flags and P.FLAG_PAIRING_HELD != 0) failKeyHeld()
                    }
                } else observePodFrame(frame, meta)
                else -> if (meta.fromNode != localNode) observePodFrame(frame, meta)
            }
        } catch (_: P.PayloadException) {
            // Logged with decode-error by BtrxFrameLog; nothing to act on.
        }
    }

    /** Live frames only; once paired, the LoRa sender must be the paired node, and pod_id 0 or pod A's id. */
    private fun acceptsPodTraffic(frame: P.Frame, meta: BtrxClient.RadioMeta): Boolean {
        if (org.ncssar.rid2caltopo.core.CoreFlags.btrxProtocol) {
            val kind = org.ncssar.rid2caltopo.core.R2cNative.deskAcceptPodTraffic(
                meta.backlog, pairedPod?.node, pairedPod?.podId ?: 0L, meta.fromNode, frame.podId,
            )
            if (kind != null) {
                when (kind) {
                    "ACCEPT" -> {
                        lastPairedHeardMs = meta.arrivalMs
                        return true
                    }
                    "BACKLOG", "UNPAIRED" -> {
                        if (kind == "UNPAIRED" && pairing.step in ACTIVE_STEPS) noteWaitNodFromFrame(frame, meta)
                        return false
                    }
                    "OTHER_NODE" -> {
                        noteOtherPod(frame, meta)
                        if (pairing.step in ACTIVE_STEPS) noteWaitNodFromFrame(frame, meta)
                        return false
                    }
                    else -> {
                        podIdMismatches++
                        if (frame.podId != lastMismatchPodId || podIdMismatches % MISMATCH_LOG_EVERY == 0) {
                            log.warn("paired node ${BtrxClient.nodeName(pairedPod?.node ?: 0L)} sending pod_id %08x (paired as %08x, %d frame(s) refused); re-pair"
                                .format(frame.podId, pairedPod?.podId ?: 0L, podIdMismatches))
                        }
                        lastMismatchPodId = frame.podId
                        return false
                    }
                }
            }
        }
        if (meta.backlog) return false
        // Nothing paired: an unpaired Channel-0 pod's status, health, calibration and signals are
        // not processed or shown. During an active pairing its HEALTH only feeds the nod feedback.
        val paired = pairedPod ?: run {
            if (pairing.step in ACTIVE_STEPS) noteWaitNodFromFrame(frame, meta)
            return false
        }
        if (meta.fromNode != paired.node) {
            noteOtherPod(frame, meta)
            if (pairing.step in ACTIVE_STEPS) noteWaitNodFromFrame(frame, meta)
            return false
        }
        // Frames queued before pairing still carry pod_id 0 from the right node; accept by node.
        if (frame.podId == 0L || frame.podId == paired.podId) {
            lastPairedHeardMs = meta.arrivalMs
            return true
        }
        podIdMismatches++
        if (frame.podId != lastMismatchPodId || podIdMismatches % MISMATCH_LOG_EVERY == 0) {
            log.warn("paired node ${BtrxClient.nodeName(paired.node)} sending pod_id %08x (paired as %08x, %d frame(s) refused); re-pair"
                .format(frame.podId, paired.podId, podIdMismatches))
        }
        lastMismatchPodId = frame.podId
        return false
    }

    /**
     * link_weak follows the LoRa link as it is now. Desk Pod HEALTH carries its last LoRa reading
     * but arrives only every 30-60 s, so every live frame from the paired Drone Pod that the Desk
     * Pod heard over LoRa (rx_rssi != 0; frames from the phone/USB link carry 0) refreshes it too.
     * Backlog frames never reach here.
     */
    private fun noteLinkLora(meta: BtrxClient.RadioMeta) {
        if (meta.backlog || meta.rxRssi == 0) return
        deskLoraRssi = meta.rxRssi
        deskLoraSnr = Math.round(meta.rxSnr)
    }

    private fun onPodTraffic(frame: P.Frame, meta: BtrxClient.RadioMeta) {
        if (meta.backlog) {
            // A paired pod's HEALTH in the connect backlog is still its build. Nothing else from
            // the backlog is current (RSSI, last HEALTH, cable, scan).
            if (frame.type == P.HEALTH && pairedPod != null && meta.fromNode == pairedPod!!.node) {
                runCatching { P.parseHealth(frame.payload) }.getOrNull()?.let {
                    podBuild.onHealth(it.buildHash, meta.arrivalMs)
                    // Port build and scanning only. RSSI, cable and scan status stay live-only.
                    if (it.portBuild != null) backlogPortBuild = it.portBuild
                    backlogStarboardScanning = it.scanning
                }
            }
            return
        }
        lastRssi = meta.rxRssi; lastSnr = meta.rxSnr
        noteLinkLora(meta)
        when (frame.type) {
            P.HEALTH -> {
                val h = P.parseHealth(frame.payload)
                val prevUp = lastHealth?.takeIf { it.node == meta.fromNode }?.health?.uptimeS
                if (prevUp != null && h.uptimeS < prevUp && pairedPod != null) {
                    muteSessionResetLocked(BtrxPodMuteSync.TRIGGER_HEALTH)
                    sessionIgnore.onPodRestart()
                }
                lastHealth = HealthReading(meta.fromNode, meta.arrivalMs, meta.rxRssi, meta.rxSnr, h)
                if (pairedPod != null && srcReportPodLocked()) {
                    sessionIgnore.noteBuild(h.buildHash, frame.payload.size, h.portBuild)
                    sessionIgnore.onHealth(h.session, meta.arrivalMs)
                }
                backlogPortBuild = null
                backlogStarboardScanning = null
                refreshWaitNodMessageLocked()
                if (pairedPod != null) {
                    if (!meta.backlog) {
                        cable.onHealth(
                            h.flags and P.FLAG_B_MISSING != 0,
                            h.bLinkAgeS.takeUnless { it == 0xFFFF },
                            meta.arrivalMs,
                        )
                    }
                    podBuild.onHealth(h.buildHash, meta.arrivalMs)
                    imuCal.onHealth(h.imuCal, meta.arrivalMs)
                    h.imuCal?.let {
                        healthMountAt = meta.arrivalMs
                        healthMountCal = it.flags and P.IMUCAL_F_CALIBRATED != 0
                    }
                    onScanHealthLocked(h)
                    maybeSendGattqLocked(h, meta.arrivalMs)
                }
            }
            P.SCAN_CFG_ACK -> if (pairedPod != null) onScanCfgAck(frame)
            P.SRC_REPORT -> {
                if (pairedPod != null) podBuild.onSrcReportOrNewSignal(meta.arrivalMs)
                onSrcReportLocked(frame, meta)
            }
            P.NEW_SIGNAL -> if (pairedPod != null) podBuild.onSrcReportOrNewSignal(meta.arrivalMs)
            P.MUTE_ACK -> if (pairedPod != null && srcReportPodLocked()) onMuteAckLocked(frame)
            P.SESSION_IGNORE_ACK -> if (pairedPod != null && srcReportPodLocked()) onSessionIgnoreAckLocked(frame)
            P.GATTQ_CFG -> if (pairedPod != null && (frame.payload.size == BtrxRc37Wire.GATTQ_ACK_LEN || frame.payload.size >= BtrxRc37Wire.GATTQ_ACK_WITH_ID)) {
                val ack = runCatching { P.parseGattqCfgAck(frame.payload) }.getOrNull()
                if (ack != null) log.debug("GATTQ_CFG ack on=${ack.on} min_rssi=${ack.minRssi} per_min=${ack.perMin} flags=0x%02x ok=${ack.ok} ${BtrxRc37Wire.protectLog(ack.protectId)}".format(ack.flags))
            }
            P.DETECT, P.STEER, P.DETECT2, P.GATTQ_GET, P.GATTQ_RES -> noteRetiredLocked(frame, meta.arrivalMs)
            P.FILTER_ACK -> if (pairedPod != null) onFilterAck(P.parseFilterAck(frame.payload), frame.flags)
            // Only from the paired pod: an answer before pairing is not ours.
            P.IMU_CAL_ACK -> if (pairedPod != null) {
                val ack = P.parseImuCalAck(frame.payload)
                if (imuCal.onAck(ack, meta.arrivalMs)) {
                    ackMountAt = meta.arrivalMs
                    ackMountCal = if (ack.op == P.IMUCAL_OP_CLEAR && ack.status == P.IMUCAL_OK) false else ack.calibrated
                    if (imuCal.takeSessionResult()) {
                        log.info("imu cal: compass session result tag=${ack.tag} status=${P.imuCalStatusName(ack.status)}")
                    } else {
                        log.debug("imu cal: ${P.imuCalOpName(ack.op)} tag=${ack.tag} answered: ${P.imuCalStatusName(ack.status)}")
                    }
                } else {
                    log.debug("imu cal: IMU_CAL_ACK tag=${ack.tag} op=${P.imuCalOpName(ack.op)} matches no request out; ignored")
                }
            }
            // ORIENT is pod traffic: acceptsPodTraffic already required the paired node and pod id
            // (and counted it as heard). Before pairing, pairedPod is null and every node is accepted,
            // so ignore it here. ORIENT and HEALTH never queue a send.
            P.ORIENT -> {
                val pod = pairedPod
                if (pod != null && frame.podId == pod.podId) {
                    val o = P.parseOrient(frame.payload)
                    val now = clock()
                    imuCal.onOrient(o, now)
                    if (!meta.backlog) cable.onOrient(now)?.let { log.debug(it) }
                    // A non-magnetic ORIENT (flags without ORI_F_MAGNETIC, e.g. the empty 0x011C BMI160
                    // frame) says nothing about the compass and does not feed live compass trust.
                    if (o.magnetic) {
                        compassTrust.onSample(now, o.magUt, imuCal.view(now).compass.refUt, o.fieldOff, o.magCal3, o.ok)
                    }
                }
            }
        }
    }

    private fun onDeskPair(frame: P.Frame, meta: BtrxClient.RadioMeta) {
        val dp = P.parseDeskPair(frame.payload)
        window.onDeskPair(frame.seq, dp, meta.arrivalMs, meta.backlog)
        val now = meta.arrivalMs
        if (dp.open == 1) {
            if (window.openedFromBacklog) log.debug("pairing: Desk Pod window open from a tap that arrived with the connect backlog (${window.secondsLeft(now)} s left)")
            // A new tap while waiting for the nod restarts the countdown on the new window.
            if (pairing.step == PairStep.OPEN_WINDOW || pairing.step == PairStep.WAIT_NOD) enterWaitNod(now)
            // A live tap while the found pod is stale starts over at the nod (any pod may answer).
            else if (pairing.step == PairStep.POD_FOUND && pairing.podStale && !meta.backlog) {
                log.debug("pairing: new Desk Pod tap while ${pairing.candidate?.let { BtrxClient.nodeName(it.node) }} is stale; waiting for a nod")
                pairing = pairing.copy(candidate = null, podStale = false)
                enterWaitNod(now)
            }
        } else {
            when (pairing.step) {
                PairStep.OPEN_WINDOW -> Unit // an old close; keep waiting for the window
                PairStep.WAIT_NOD -> fail(PairStep.WAIT_NOD, WINDOW_CLOSED_EARLY)
                // POD_FOUND: the pod's own window decides (see onPairReq / tick); the Desk Pod's is advisory.
                else -> Unit
            }
        }
    }

    private fun onPairReq(req: P.PairReq, meta: BtrxClient.RadioMeta) {
        val now = meta.arrivalMs
        if (meta.backlog) {
            log.debug("pairing: PAIR_REQ from ${BtrxClient.nodeName(meta.fromNode)} in the connect backlog ignored (stale)")
            return
        }
        val nonce = P.hex(req.nonce)
        val open = window.isOpen(now)
        fun newCandidate(): Boolean {
            if (!open) {
                log.debug("pairing: PAIR_REQ from ${BtrxClient.nodeName(meta.fromNode)} ignored: no Desk Pod window open")
                return false
            }
            val c = Candidate(
                meta.fromNode, P.podIdFor(req.devA), req.devA, req.devB, req.buildA, req.buildB,
                req.imuOk, req.roleA, req.roleB, nonce, meta.rxRssi, meta.rxSnr, lastRequestMs = now,
            )
            pairing = pairing.copy(step = PairStep.POD_FOUND, candidate = c, podStale = false, message = askedMessage(c))
            log.debug("pairing: PAIR_REQ from ${BtrxClient.nodeName(c.node)} dev_a=%08x dev_b=%08x imu_ok=%d; waiting for the operator".format(c.devA, c.devB, c.imuOk))
            return true
        }
        when (pairing.step) {
            PairStep.WAIT_NOD -> newCandidate()
            PairStep.POD_FOUND -> {
                val c = pairing.candidate ?: return
                if (meta.fromNode == c.node) {
                    if (pairing.podStale) log.debug("pairing: ${BtrxClient.nodeName(c.node)} is asking to pair again")
                    pairing = pairing.copy(
                        candidate = c.copy(nonceHex = nonce, rssi = meta.rxRssi, snr = meta.rxSnr, lastRequestMs = now),
                        podStale = false, message = askedMessage(c),
                    )
                } else {
                    // Only the same pod may revive a stale candidate; another pod needs a new Desk Pod tap.
                    log.debug("pairing: another Drone Pod ${BtrxClient.nodeName(meta.fromNode)} also asked to pair; ignored" +
                        if (pairing.podStale) " (tap Pair drone pod to pair a different pod)" else "")
                }
            }
            PairStep.CONFIRMING -> {
                val c = pairing.candidate ?: return
                if (meta.fromNode == c.node && nonce == c.nonceHex && pairing.confirmTries < MAX_CONFIRM_TRIES) {
                    pairing = pairing.copy(confirmTries = pairing.confirmTries + 1)
                    log.debug("pairing: PAIR_REQ repeated; answering again (try ${pairing.confirmTries})")
                    queueConfirm(c)
                }
            }
            else -> if (!open) log.debug("pairing: PAIR_REQ from ${BtrxClient.nodeName(meta.fromNode)} ignored: no Desk Pod window open")
        }
    }

    private fun askedMessage(c: Candidate) = "Drone Pod ${BtrxClient.nodeName(c.node)} asked to pair. Confirm it is the pod in your hand."

    private fun onPairAck(ack: P.PairAck, meta: BtrxClient.RadioMeta) {
        if (meta.backlog || pairing.step != PairStep.CONFIRMING) return
        val c = pairing.candidate ?: return
        if (meta.fromNode != c.node) return
        if (connectedBoardPairingHeld()) {
            pairing = pairing.copy(aOk = ack.aOk, bOk = ack.bOk, ackFlags = ack.flags)
            failKeyHeld()
            return
        }
        if (ack.aOk == 1) {
            peekedStaged = false
            val msg = if (pairing.repair) BtrxDeskPodText.WAIT_KEY_REPAIR else BtrxDeskPodText.WAIT_KEY
            pairing = pairing.copy(step = PairStep.WAIT_KEY, aOk = ack.aOk, bOk = ack.bOk, ackFlags = ack.flags, message = msg, failedAt = null)
            stepDeadlineMs = if (confirmAtMs != 0L) confirmAtMs + KEY_WAIT_MS else meta.arrivalMs + KEY_WAIT_MS
            log.debug("pairing: PAIR_ACK a_ok=${ack.aOk} b_ok=${ack.bOk}; staged ${BtrxClient.nodeName(c.node)} pod_id=%08x, waiting for KEY_ACK (b_ok: port board heard on the cable in the last 3 s; information only)".format(c.assignedPodId))
        } else {
            pairing = pairing.copy(aOk = ack.aOk, bOk = ack.bOk, ackFlags = ack.flags)
            fail(PairStep.CONFIRMING, "The Drone Pod did not take the pairing (a_ok=0, flags=${P.statusFlagNames(ack.flags)}).")
        }
    }

    /**
     * KEY_ACK status 0 from the candidate commits the pairing (also while still CONFIRMING, if
     * PAIR_ACK was lost). The pod sends status 0 only after the key is saved. Status 2 during
     * WAIT_KEY (refused, or the save failed; the candidate stays staged) keeps waiting.
     * Status 3 and 4 are retired key-reset answers: logged and dropped. Any other node or pod_id is ignored.
     */
    private fun onKeyAck(frame: P.Frame, ack: P.KeyAck, meta: BtrxClient.RadioMeta) {
        val c = pairing.candidate
        if ((pairing.step == PairStep.WAIT_KEY || pairing.step == PairStep.CONFIRMING) && c != null) {
            val rightPod = frame.podId == 0L || frame.podId == c.assignedPodId
            if (meta.fromNode != c.node || !rightPod) {
                log.debug("pairing: KEY_ACK from ${BtrxClient.nodeName(meta.fromNode)} pod_id=%08x ignored".format(frame.podId))
                return
            }
            when (ack.status) {
                P.KEY_ACK_INSTALLED -> commitPairing(c, meta)
                P.KEY_ACK_REFUSED -> if (pairing.step == PairStep.WAIT_KEY) {
                    log.warn("pairing: KEY_ACK status 2 from ${BtrxClient.nodeName(c.node)}; the Desk Pod may retry")
                    pairing = pairing.copy(message = BtrxDeskPodText.KEY_RETRY)
                }
                else -> log.debug("pairing: KEY_ACK status ${ack.status} (${P.keyAckStatusName(ack.status)}) during ${pairing.step}; ignored")
            }
            return
        }
        log.debug("KEY_ACK status ${ack.status} (${P.keyAckStatusName(ack.status)}) ignored")
    }

    /** What PAIR_ACK used to do at once: the stored pod changes only here. */
    private fun commitPairing(c: Candidate, meta: BtrxClient.RadioMeta) {
        val pod = PairedPod(c.node, c.assignedPodId, c.devA, c.devB)
        if (pairedPod?.node != pod.node) {
            steering.reset()
            if (savedIgnores.isNotEmpty()) { savedIgnores.clear(); onSavedIgnores(emptyList()) }
            bulkStopLocked(forget = true, why = "another Drone Pod was paired")
        }
        if (pairedPod != pod) {
            imuCal.reset()
            clearMountEvidenceLocked()
            resetPodBuildLocked()
        }
        val bOk = pairing.bOk
        pairedPod = pod
        applyRememberedReadingLocked(pod.node)
        pairedAtMs = meta.arrivalMs
        otherPods.clear()
        podIdMismatches = 0; lastMismatchPodId = null
        quietWatchSinceMs = meta.arrivalMs
        lastPairedHeardMs = meta.arrivalMs
        val msg = when {
            bOk == 0 -> BtrxDeskPodText.PAIRED_PORT_QUIET
            pairing.repair -> BtrxDeskPodText.REPAIRED
            else -> BtrxDeskPodText.PAIRED_OK
        }
        pairing = pairing.copy(step = PairStep.PAIRED, message = msg, failedAt = null)
        pairedVia = localNode
        pairedFromHealth = false
        pairedFromHint = false
        pairedSeenInTable = false
        adoptionSuppressed = false
        adoptionHoldDesk = null
        pairedHint = pod
        pairedHintIgnores = savedIgnores.toList()
        log.debug("pairing: KEY_ACK status 0 (saved); paired ${BtrxClient.nodeName(c.node)} pod_id=%08x b_ok=$bOk".format(c.assignedPodId))
        deskResetAtMs = null
        notePodAdoptedLocked()
        onPaired(pod)
    }

    // ---- pairing actions ----

    /**
     * "Pair drone pod". One app pairs exactly one Drone Pod: with a pod already paired this
     * does nothing; the screen offers [replacePairedPod] instead.
     */
    fun startPairing() {
        val sends = synchronized(this) {
            val now = clock()
            pairedPod?.let {
                log.debug("pairing: not started: Drone Pod ${BtrxClient.nodeName(it.node)} is paired; use Replace Drone Pod")
                return
            }
            val s = sender
            val local = localNode
            if (s == null || !s.isReady || local == null) {
                pairing = Pairing(step = PairStep.FAILED, failedAt = PairStep.OPEN_WINDOW, message = "The Desk Pod is not connected.")
                return
            }
            confirmAtMs = 0L
            log.debug("pairing: DESK_PAIR to the Desk Pod")
            queueDeskPairOpen(local)
            pairing = Pairing(step = PairStep.OPEN_WINDOW, message = OPENING_WINDOW)
            stepDeadlineMs = now + WINDOW_OPEN_WAIT_MS
            if (window.isOpen(now)) enterWaitNod(now)
            takeOutbox()
        }
        deliver(sends)
    }

    /**
     * "Re-pair Drone Pod" (after the operator confirmed). Broadcasts PAIR_OPEN
     * (to 0xFFFFFFFF, header pod_id 0) so any pod on the channel may open its window, and
     * DESK_PAIR to the Desk Pod opens the Desk Pod's. Then the normal flow: the operator
     * nods the Drone Pod, and whichever pod sends PAIR_REQ / PAIR_ACK and is confirmed
     * becomes the remembered pod. Nothing is unpaired first: if no confirm happens the
     * remembered pod stays as it was, here and on the pod. Never called on its own.
     */
    fun repairDronePod(seconds: Int? = null) {
            val sends = synchronized(this) {
            val now = clock()
            val pod = pairedPod
            val s = sender
            val local = localNode
            when {
                pairing.step in ACTIVE_STEPS -> {
                    log.debug("pairing: re-pair not started: pairing already in progress at ${pairing.step}")
                    return
                }
                pod == null -> {
                    pairing = Pairing(step = PairStep.FAILED, failedAt = PairStep.OPEN_WINDOW, repair = true, message = REPAIR_NOT_PAIRED)
                    return
                }
                s == null || !s.isReady || local == null -> {
                    pairing = Pairing(step = PairStep.FAILED, failedAt = PairStep.OPEN_WINDOW, repair = true,
                        message = "The Desk Pod is not connected. $REPAIR_KEPT")
                    return
                }
            }
            local!!
            confirmAtMs = 0L
            resetPodBuildLocked()
            log.debug("pairing: re-pair: PAIR_OPEN broadcast on channel 0 seconds=${seconds ?: "default"} (pod_id 0), DESK_PAIR to the Desk Pod")
            enqueue(MeshtasticSerial.BROADCAST, channel0 = true) { seq -> P.pairOpenFrame(seq, 0L, seconds) }
            queueDeskPairOpen(local)
            pairing = Pairing(step = PairStep.OPEN_WINDOW, repair = true, message = REPAIR_OPENING)
            stepDeadlineMs = now + REPAIR_WINDOW_WAIT_MS
            if (window.isOpen(now)) enterWaitNod(now)
            takeOutbox()
        }
        deliver(sends)
    }

    /** The operator confirmed the pod shown. The 60 s key wait starts at this first PAIR_CONFIRM. */
    fun confirmPod() {
        val sends = synchronized(this) {
            val now = clock()
            val c = pairing.candidate
            if (pairing.step != PairStep.POD_FOUND || c == null) return
            if (connectedBoardPairingHeld()) {
                failKeyHeld()
                return
            }
            if (pairing.podStale || now - c.lastRequestMs > POD_REQUEST_STALE_MS) {
                markStale(c)
                return
            }
            if (confirmAtMs == 0L) confirmAtMs = now
            pairing = pairing.copy(step = PairStep.CONFIRMING, confirmTries = 1, message = "Waiting for the Drone Pod to acknowledge.")
            stepDeadlineMs = now + ACK_TIMEOUT_MS
            log.debug("pairing: PAIR_CONFIRM to ${BtrxClient.nodeName(c.node)} nonce=${c.nonceHex} pod_id=%08x".format(c.assignedPodId))
            queueConfirm(c)
            takeOutbox()
        }
        deliver(sends)
    }

    /** "Cancel pairing": ends the flow. Nothing is sent; the pod's own window runs out. */
    @Synchronized
    fun cancelPairing() {
        if (pairing.step in ACTIVE_STEPS) {
            log.debug("pairing: cancelled by the operator at ${pairing.step}")
            pairing = pairing.copy(step = PairStep.CANCELLED, message = "Pairing cancelled.", failedAt = null)
        }
    }

    /** Clears a finished result so the screen shows "Pair drone pod" again. */
    @Synchronized
    fun clearPairingResult() {
        if (pairing.step !in ACTIVE_STEPS) pairing = Pairing()
    }

    /** Timeouts; call about once a second. */
    fun tick() {
        val sends = synchronized(this) {
            tickLocked()
            imuCal.tick(clock())?.let { queueImuCal(it) }
            flushSessionIgnoreLocked()
            imuCal.takeTimeoutNotice()?.let { log.warn("imu cal: $it") }
            takeOutbox()
        }
        deliver(sends)
    }

    private fun tickLocked() {
        val now = clock()
        trimDetects(now)
        val open = window.isOpen(now)
        when (pairing.step) {
            PairStep.OPEN_WINDOW -> if (now >= stepDeadlineMs) fail(PairStep.OPEN_WINDOW, WINDOW_NOT_OPEN)
            // 0x010F: PAIR_REQ comes only after the nod, for up to 60 s. Wait for the whole
            // Desk Pod window, including a later DESK_PAIR that extends seconds_left.
            PairStep.WAIT_NOD -> if (!open) fail(PairStep.WAIT_NOD, windowEndedMessage("No Drone Pod asked to pair. Nod the drone pod twice within the window."))
            PairStep.POD_FOUND -> pairing.candidate?.let { c ->
                if (!pairing.podStale && now - c.lastRequestMs > POD_REQUEST_STALE_MS) markStale(c)
                if (pairing.podStale && (!open || now - c.foundMs > POD_FOUND_MAX_MS)) {
                    fail(PairStep.POD_FOUND, STALE_ENDED_MESSAGE)
                }
            }
            PairStep.CONFIRMING -> {
                val keyDeadline = if (confirmAtMs != 0L) confirmAtMs + KEY_WAIT_MS else null
                when {
                    keyDeadline != null && now >= keyDeadline -> fail(PairStep.CONFIRMING, keyTimeoutMessage())
                    now >= stepDeadlineMs -> fail(PairStep.CONFIRMING, noPairAckMessage())
                }
            }
            PairStep.WAIT_KEY -> when {
                connectedBoardPairingHeld() -> failKeyHeld()
                now >= stepDeadlineMs -> fail(PairStep.WAIT_KEY, keyTimeoutMessage())
            }
            else -> Unit
        }
        if (pairing.step in ACTIVE_STEPS) pairing = pairing.copy(windowSecondsLeft = window.secondsLeft(now))
        if (!targetedQuery.busy) gattqProtect.poll(now)?.let { sendGattqLocked(readDeviceInfo, it) }
        expireTargetedQueryLocked(now)
        resumeGattqAfterQueryLocked()
        if (scanInFlight && now - scanSentAtMs >= SCAN_ACK_TIMEOUT_MS) {
            if (!scanRetried) {
                scanRetried = true
                sendScanLocked("retry")
            } else {
                scanInFlight = false
                scanArmHealth = false
                scanSentForMismatch = false
                scanWarning = BtrxScan.WARN_NO_ACK
            }
        }
        val expired = pendingFilters.filter { now - it.sentMs > FILTER_ACK_TIMEOUT_MS }
        expired.forEach {
            log.warn("own aircraft (saved): no FILTER_ACK for ${P.muteOpName(it.op)} src=0x%04x within %d s".format(it.srcId, FILTER_ACK_TIMEOUT_MS / 1000))
            filterMessage = "No answer from the Drone Pod for ${BtrxDeskPodText.srcIdText(it.srcId)}. Try again."
            if (it.op == P.MUTE_IGNORE && it.srcId !in bulkSent) {
                setIgnoreWarning(BtrxIgnoreWarning.unconfirmed(BtrxDeskPodText.srcIdText(it.srcId)), BtrxIgnoreWarning.KIND_SRC, it.srcId)
            }
        }
        pendingFilters.removeAll(expired)
        expired.forEach { e ->
            bulkSent.remove(e.srcId)?.let { op -> if (op == P.MUTE_IGNORE) bulkRefused++ }
        }
        if (bulkActive) pumpBulkLocked()
        flushMuteResetLocked()
        if (scanLinkReadyLocked()) emitMuteStepLocked(podMutes.drainDue(now))
        buttonConfirm.tick(now)
        val local = localNode
        if (buttonConfirm.keepaliveDue(now, buttonConfirmLinkLocked() == ButtonConfirmLink.ON) && local != null) {
            enqueue(local, channel0 = true) { seq -> P.confirmRspFrame(seq, 0, P.CFM_KEEPALIVE) }
        }
    }

    // ---- Desk Pod button confirmation (firmware 0x0108) ----

    /** The Desk Pod's build: its ROLE_REPORT, else its own HEALTH; null before either. */
    private fun deskBuildLocked(): Int? = role?.takeIf { it.role == P.ROLE_DESK_POD }?.buildHash ?: deskHealthBuild

    private fun buttonConfirmLinkLocked(): ButtonConfirmLink = when {
        link.phase != LinkPhase.READY || sender?.isReady != true || localNode == null -> ButtonConfirmLink.NO_LINK
        !P.buttonConfirmSupported(deskBuildLocked()) && !buttonConfirm.seenThisSession -> ButtonConfirmLink.OLD_FIRMWARE
        !buttonPanelAvailable -> ButtonConfirmLink.NOT_IN_FRONT
        else -> ButtonConfirmLink.ON
    }

    /**
     * The UI says whether the Confirm/Cancel panel can be seen (app in front, host composed).
     * Off: no keepalive and no "shown", so the Desk Pod button acts on its own (3 s after an ask).
     */
    @Synchronized
    fun setButtonPanelAvailable(available: Boolean) {
        if (available != buttonPanelAvailable) log.info("desk button: panel ${if (available) "available" else "not available (app not in front)"}")
        buttonPanelAvailable = available
    }

    private fun onConfirmReq(r: P.ConfirmReq) {
        val now = clock()
        val res = buttonConfirm.onRequest(r, now, buttonPanelAvailable)
        val local = localNode ?: return
        res.answers.forEach { (token, answer) -> enqueue(local, channel0 = true) { seq -> P.confirmRspFrame(seq, token, answer) } }
        if (res.deskReset) {
            deskResetAtMs = now
            // It keeps the link but forgets its saved role and pairing: ask what it is now.
            log.warn("desk button: the Desk Pod factory reset; it comes back unpaired. ROLE_GET sent.")
            enqueue(local, channel0 = true) { seq -> P.roleGetFrame(seq) }
        }
    }

    /** Confirm (true) or Cancel (false) on the Desk Pod button panel. */
    fun answerButtonConfirm(confirm: Boolean) {
        val sends = synchronized(this) {
            val local = localNode
            val ans = buttonConfirm.answer(confirm, clock())
            if (ans != null && local != null) enqueue(local, channel0 = true) { seq -> P.confirmRspFrame(seq, ans.first, ans.second) }
            takeOutbox()
        }
        deliver(sends)
    }

    @Synchronized
    fun snapshot(): Snapshot {
        val now = clock()
        trimDetects(now)
        val heard = heardOnAir(now)
        return Snapshot(
            nowMs = now, link = link, bluetoothPausedForUsb = pausedForUsb, localNode = localNode, role = role,
            dronePodHealth = lastHealth, otherPodNodes = heard.size, lastPairedHeardMs = lastPairedHeardMs,
            heardOtherPods = heard, detectsLastMinute = detectTimes.size,
            lastDetectMs = lastDetectMs, lastPacketRssi = lastRssi, lastPacketSnr = lastSnr,
            liveCounts = HashMap(liveCounts), backlogCounts = HashMap(backlogCounts),
            windowOpen = window.isOpen(now), windowSecondsLeft = window.secondsLeft(now), windowFromBacklog = window.openedFromBacklog,
            pairing = if (pairing.step in ACTIVE_STEPS) pairing.copy(windowSecondsLeft = window.secondsLeft(now)) else pairing,
            dronePodWaitingForNod = waitingForNodLocked(),
            dronePodStaged = dronePodStagedLocked(),
            pairedPod = pairedPod,
            pairedPodIdMismatches = podIdMismatches, lastMismatchPodId = lastMismatchPodId,
            pairedPodQuiet = pairedQuiet(now),
            deskPhoneLost = deskPhoneLost,
            droppedEncrypted = droppedEncrypted, droppedOtherPort = droppedOtherPort,
            steerOverlay = if (steeringLinkUp()) steering.view(now) else null,
            lastSteer = steering.lastView(now),
            steeringRollCorrection = steering.rollCorrection,
            imuCal = imuCal.view(now),
            deskHealthExt = deskHealthExt,
            deskHealthPower = deskHealthPower,
            deskHealthFlags = deskHealthFlags,
            savedIgnoreSupported = savedIgnoreSupportedLocked(),
            podLearnedOwnAircraft = podLearnedOwnLocked(),
            savedIgnores = savedIgnores.toList(),
            filterPending = pendingFilters.toList(),
            filterMessage = filterMessage,
            ignoreWarning = ignoreWarning,
            ignoreAll = ignoreAllStatusLocked(),
            podListStored = podListStored,
            deskWindowSource = window.source,
            buttonConfirm = buttonConfirm.view(now),
            buttonNotice = buttonConfirm.liveNotice(now),
            buttonLastNotice = buttonConfirm.notice,
            buttonConfirmLink = buttonConfirmLinkLocked(),
            deskResetAtMs = deskResetAtMs,
            deskSilent = power.silentSinceMs != null,
            deskSilentReason = power.silentReason,
            deskSilentPowerOk = power.silentPowerOk,
            deskRestartNotice = power.restartNotice(now),
            deskRestart = power.restart,
            deskDeviceMetrics = power.metrics,
            deskDeviceMetricsAtMs = power.metricsAtMs,
            deskPodChoice = deskChoiceCard,
            deskChoicePhase = deskChoice.phase,
            deskLinkDrops = deskLinkDrops.drops,
            deskLinkDropCount = deskLinkDrops.count,
            activeScanRequested = activeScanRequested,
            podScanMode = podScanMode,
            scanWarning = scanWarning,
            scanStatusText = BtrxScan.statusText(activeScanRequested, podScanMode, scanWaitingLocked()),
            podMuteWarnings = podMuteWarnings.toList(),
            sawBno055 = imuCal.sawBno055(),
            droneBuild = lastHealth?.health?.buildHash,
            deskBuild = deskBuildLocked(),
            steerRollDeg = steerRollX2?.div(2.0),
            steerPitchDeg = steerPitchX2?.div(2.0),
            steerAttitudeAgeS = BtrxTime.ageMs(now, steerAtMs)?.let { (it.coerceAtLeast(0L) / 1000L) },
            sawSrcReport = sawSrcReport,
            srcUnsent = srcUnsent,
            srcLost = srcLost,
            srcMissed = srcMissed,
            readDeviceInfo = readDeviceInfo,
            includePrivateAddresses = includePrivateAddresses,
            podBuild = podBuild.status(now),
            podReporting = BtrxMapStatus.dronePodReporting(lastSrcReportAtMs, now),
            portBuild = lastHealth?.health?.portBuild ?: backlogPortBuild,
            starboardScanning = lastHealth?.health?.scanning ?: backlogStarboardScanning,
            deskScanning = deskHealthScanning,
        )
    }

    private fun clearMountEvidenceLocked() {
        compassTrust.reset()
        ackMountAt = null
        ackMountCal = null
        healthMountAt = null
        healthMountCal = null
    }

    /**
     * Disabled-button reasons that changed since the last call. The caller logs them
     * after releasing this lock (the lines are diagnostics, not disk work under the lock).
     */
    @Synchronized
    fun collectUiGateLogs(): List<String> {
        val now = clock()
        val v = imuCal.view(now)
        val disabled = BtrxUiGates.disabled(
            BtrxUiGates.Input(
                paired = pairedPod != null,
                linkReady = link.phase == LinkPhase.READY && !pausedForUsb,
                firmwareTooOld = podBuild.tooOld(now),
                step = v.step,
                waiting = v.waiting,
                compass = v.compass.state,
                canStart = v.canStart,
                canStartStarboard = v.canStartStarboard,
                canCheckOrClear = v.canCheckOrClear,
                canClear = v.canClear,
                canCompassStart = v.compass.canStart,
                canCompassEnd = v.compass.canEnd,
            ),
        )
        return uiGateLog.diff(disabled)
    }

    /** Scan/Ignore hint line, only when the state, build, or hint changed. */
    @Synchronized
    fun collectScanGateLog(): String? {
        val now = clock()
        val status = podBuild.status(now)
        val line = BtrxScanGate.logLine(status, scanGateLocked(now))
        if (line == scanGateLogged) return null
        scanGateLogged = line
        return line
    }

    @Synchronized
    fun podBuildStatus(): BtrxPodBuild.Status = podBuild.status(clock())

    @Synchronized
    fun scanDecision(): BtrxScanGate.Decision = scanGateLocked(clock())

    private fun scanGateLocked(now: Long): BtrxScanGate.Decision = BtrxScanGate.evaluate(
        deskReady = link.phase == LinkPhase.READY && !pausedForUsb,
        paired = pairedPod != null,
        status = podBuild.status(now),
        podReporting = BtrxMapStatus.dronePodReporting(lastSrcReportAtMs, now),
    )

    /**
     * RC-32 input, about once a second and on an IMU_CAL_ACK. [yawAgeS], [rollDistrusted],
     * [hasDesignator], [liveStreams] and [airborne] come from the bearing layer.
     */
    @Synchronized
    fun readinessInput(
        yawAgeS: Float?,
        rollDistrusted: Boolean,
        hasDesignator: Boolean,
        liveStreams: Int,
        airborne: Boolean = false,
    ): BtrxReadiness.Input {
        val now = clock()
        val paired = pairedPod != null
        val health = lastHealth?.health
        val healthBuild = health?.buildHash
        val bit6Usable = healthBuild == null || healthBuild >= BtrxReadiness.BUILD_MOUNT
        val evidence = podBuild.status(now)
        val droneBuild = when (evidence) {
            is BtrxPodBuild.Status.Ok -> evidence.build
            is BtrxPodBuild.Status.Old -> evidence.build
            else -> null
        }
        val cal = imuCal.view(now)
        val mountFromFlags = BtrxMountFreshness.choose(
            healthMountAt, healthMountCal, ackMountAt, ackMountCal,
            steerAtMs, if (steerAtMs != null) steerImuCal else null, bit6Usable,
        )
        val ageS = BtrxTime.ageMs(now, steerAtMs)?.let { it.coerceAtLeast(0L).toFloat() / 1000f }
        val linkAge = health?.bLinkAgeS?.takeUnless { it == 0xFFFF }
        val live = compassTrust.state(now)
        return BtrxReadiness.Input(
            nowMs = now,
            deskReady = link.phase == LinkPhase.READY && !pausedForUsb,
            paired = paired,
            pairedAgeMs = if (!paired || pairedAtMs == 0L) 0L else (now - pairedAtMs).coerceAtLeast(0L),
            droneBuild = droneBuild,
            podBuild = evidence,
            deskBuild = deskBuildLocked(),
            steerAgeS = ageS,
            steerImuOk = if (steerAtMs != null) steerImuOk else null,
            steerImuCal = if (steerAtMs != null) steerImuCal else null,
            rollDistrusted = rollDistrusted,
            mountCalibrated = mountFromFlags,
            airborne = airborne,
            compassSaved = cal.compass.compassSaved,
            compassTrusted = cal.compass.trusted,
            compassDisturbed = when (live) {
                BtrxCompassTrust.State.DISTURBED -> true
                BtrxCompassTrust.State.GOOD -> false
                BtrxCompassTrust.State.UNKNOWN -> null
            },
            repeatPartA = cal.compass.repeatPartA,
            hasBno055 = imuCal.sawBno055(),
            yawAgeS = yawAgeS,
            hasDesignator = hasDesignator,
            liveStreams = liveStreams,
            activeScanRequested = activeScanRequested,
            scanWarning = scanWarning,
            healthScanMode = podScanMode,
            scanAckedActive = scanAckedActive,
            scanAwaitingAck = scanInFlight,
            muteWarnings = podMuteWarnings.toList(),
            deskLoraRssi = deskLoraRssi,
            deskLoraSnr = deskLoraSnr,
            podBMissing = health != null && health.flags and P.FLAG_B_MISSING != 0,
            bLinkAgeS = if (health == null) null else linkAge,
            clockUnsynced = health != null && health.flags and P.FLAG_CLOCK_UNSYNCED != 0,
            droneHealthAgeS = lastHealth?.let { ((now - it.arrivalMs).coerceAtLeast(0L) / 1000f) },
            deskLinkLost = deskLinkWasReady && link.phase != LinkPhase.READY && link.phase != LinkPhase.PAUSED_FOR_USB,
            healthImuOk = health?.let { it.imuOk != 0 },
            healthImuMissing = health != null && health.flags and P.FLAG_IMU_MISSING != 0,
            recAgeMs = steerRecAgeMs,
            attGapMs = steerAttGapMs,
            cableLiveClear = cable.liveClear,
        )
    }

    private fun savedIgnoreSupportedLocked(): Boolean {
        val pod = pairedPod ?: return false
        return P.savedIgnoreSupported(lastHealth?.takeIf { it.node == pod.node }?.health?.buildHash)
    }

    private fun podLearnedOwnLocked(): Boolean {
        val pod = pairedPod ?: return false
        val flags = lastHealth?.takeIf { it.node == pod.node }?.health?.ext?.excludeFlags ?: return false
        return flags and P.EXCL_DJI_OWN != 0
    }

    private fun pairedBuildLocked(): Int? {
        val pod = pairedPod ?: return null
        return lastHealth?.takeIf { it.node == pod.node }?.health?.buildHash
    }

    // ---- own aircraft (saved): STEER_MUTE op 3 / 4, FILTER_ACK (firmware 0x0106) ----

    /** "Own aircraft (saved)": the pod puts the address behind [srcId] on its saved ignore list. */
    fun ignoreSourceSaved(srcId: Int) = filterAction(P.MUTE_IGNORE, srcId, trackOwn = true)

    /** "Remove": the pod takes the address behind [srcId] off its saved ignore list. */
    fun unignoreSourceSaved(srcId: Int) = filterAction(P.MUTE_UNIGNORE, srcId)

    private fun filterAction(op: Int, srcId: Int, trackOwn: Boolean = false) {
        val sends = synchronized(this) {
            filterActionLocked(op, srcId, trackOwn)
            takeOutbox()
        }
        deliver(sends)
    }

    /** Sends one op 3 / 4 (or says why not in [filterMessage]); true when it went out. */
    private fun filterActionLocked(op: Int, srcId: Int, trackOwn: Boolean = false): Boolean {
        val now = clock()
        val pod = pairedPod
        val busy = pendingFilters.any { it.srcId == srcId && now - it.sentMs <= FILTER_ACK_TIMEOUT_MS }
        val blocked = when {
            pod == null -> "No Drone Pod is paired."
            !srcReportPodLocked() -> "This app sends STEER_MUTE only to build 0x0111 or later."
            !savedIgnoreSupportedLocked() -> "The Drone Pod's firmware does not save ignored sources (needs build 0x0106). Use Own aircraft on this device."
            sender?.isReady != true -> "The Desk Pod is not connected."
            srcId !in 1..0xFFFF -> "That source has no Drone Pod id yet."
            busy -> "Waiting for the Drone Pod to answer the last change to ${BtrxDeskPodText.srcIdText(srcId)}."
            pendingFilters.size >= MAX_PENDING_FILTERS -> "Waiting for the Drone Pod to answer earlier changes."
            else -> null
        }
        if (blocked != null) {
            log.warn("own aircraft (saved): ${P.muteOpName(op)} src=0x%04x not sent: %s".format(srcId, blocked))
            filterMessage = blocked
            return false
        }
        pod!!
        log.debug("own aircraft (saved): STEER_MUTE ${P.muteOpName(op)} src=0x%04x to %s".format(srcId, BtrxClient.nodeName(pod.node)))
        enqueue(pod.node, channel0 = false) { seq -> P.steerMuteFrame(seq, pod.podId, op, srcId) }
        pendingFilters.removeAll { it.srcId == srcId } // an expired one not yet ticked out
        pendingFilters += PendingFilter(op, srcId, now)
        filterMessage = if (op == P.MUTE_IGNORE) "Saving on the Drone Pod…" else "Removing from the Drone Pod…"
        if (trackOwn && op == P.MUTE_IGNORE) onOwnOp3?.invoke(srcId)
        return true
    }

    // ---- "Ignore all except this" (Nov 17) ----

    /** Progress of "Ignore all except this" / "Restore ignored" on the pod. */
    data class IgnoreAllStatus(
        val saved: List<Int>, val queued: Int, val waiting: Int, val refused: Int, val overLimit: Int,
        val removed: Int, val restoring: Boolean, val active: Boolean,
    )

    private fun ignoreAllStatusLocked(): IgnoreAllStatus? =
        if (!bulkActive && bulkSaved.isEmpty() && bulkRefused == 0 && bulkOverLimit == 0 && bulkRemoved == 0) null
        else IgnoreAllStatus(bulkSaved.toList(), bulkQueue.size, bulkSent.size, bulkRefused, bulkOverLimit, bulkRemoved, bulkRestoring, bulkActive)

    /**
     * "Ignore all except this": op 3 for each of [srcIds] (strongest first; the app already
     * ignores all [localCount] here), at most [MAX_PENDING_FILTERS] waiting at a time, and no
     * more than the pod's list holds ([FILTER_LIST_MAX]). The ids the pod takes are recorded
     * so [restoreIgnoreAll] removes only those.
     */
    fun ignoreAllExcept(srcIds: List<Int>, keepId: String, localCount: Int) {
        val sends = synchronized(this) {
            val ids = srcIds.filter { it in 1..0xFFFF && it !in savedIgnores && it !in bulkSaved && it !in bulkSent }.distinct()
            log.debug("mute all except $keepId: $localCount muted in the app; STEER_MUTE mute queued for ${ids.size} src_id(s) " +
                "(pod list ${podListStored ?: savedIgnores.size} of $FILTER_LIST_MAX)")
            bulkQueue.removeAll { it.first == P.MUTE_IGNORE }
            bulkRefused = 0; bulkOverLimit = 0; bulkRemoved = 0; bulkRestoring = false
            ids.forEach { bulkQueue += P.MUTE_IGNORE to it }
            bulkActive = bulkQueue.isNotEmpty() || bulkSent.isNotEmpty()
            if (bulkActive) pumpBulkLocked() else finishBulkLocked(force = true)
            takeOutbox()
        }
        deliver(sends)
    }

    /** "Restore ignored": op 4 for every src_id "Ignore all except this" got onto the pod (and any still waiting). */
    fun restoreIgnoreAll() {
        val sends = synchronized(this) {
            val dropped = bulkQueue.count { it.first == P.MUTE_IGNORE }
            bulkQueue.removeAll { it.first == P.MUTE_IGNORE }
            val ids = (bulkSaved + bulkSent.filterValues { it == P.MUTE_IGNORE }.keys).distinct()
            log.debug("restore ignored: STEER_MUTE stop ignoring queued for ${ids.size} src_id(s)" + if (dropped > 0) "; $dropped not sent yet, dropped" else "")
            ids.forEach { id -> if (bulkQueue.none { it.second == id }) bulkQueue += P.MUTE_UNIGNORE to id }
            bulkRefused = 0; bulkOverLimit = 0; bulkRemoved = 0; bulkRestoring = true
            bulkActive = bulkQueue.isNotEmpty() || bulkSent.isNotEmpty()
            if (bulkActive) pumpBulkLocked() else finishBulkLocked(force = true)
            takeOutbox()
        }
        deliver(sends)
    }

    /**
     * Ignore -> Scan: remember [sources] (session mutes already removed by the caller), then
     * STEER_MUTE op 0 through [BtrxPodMutePlanner], which re-adds whatever desired remains.
     * Own-aircraft FILTER_LIST entries are not this list. A down link defers op 0 until it can send.
     */
    fun clearPodMutesForScan(sources: List<BtrxPodMuteSync.Source>) {
        val sends = synchronized(this) {
            val now = clock()
            endPinpointTempLocked(BtrxPodMuteSync.REASON_RESET)
            podMutes.setPodCap(pairedPod?.podId ?: 0L, pairedBuildLocked())
            val adjusted = applyOwnIgnoreLocked(now, sources)
            podMutes.remember(adjusted)
            if (scanLinkReadyLocked() && srcReportPodLocked()) {
                muteResetPending = null
                muteResetAtMs = now
                bit5Kept.clear()
                emitMuteStepLocked(podMutes.onScanMuteReset(now))
                BtrxFieldLog.debug(log, BtrxPodMuteSync.resetLog(
                    BtrxPodMuteSync.reasonForTrigger(BtrxPodMuteSync.TRIGGER_SCAN),
                    BtrxPodMuteSync.TRIGGER_SCAN, lastSrcTMs, null, lastPodMuteCount, muteAcks.heldIds().size,
                ))
            } else {
                muteResetPending = MuteReset(BtrxPodMuteSync.TRIGGER_SCAN, lastSrcTMs, null, lastPodMuteCount, muteAcks.heldIds().size)
            }
            takeOutbox()
        }
        deliver(sends)
    }

    private fun podListFullLocked(): Boolean =
        (podListStored ?: savedIgnores.size) + pendingFilters.count { it.op == P.MUTE_IGNORE } >= FILTER_LIST_MAX

    private fun pumpBulkLocked() {
        var i = 0
        while (i < bulkQueue.size && pendingFilters.size < MAX_PENDING_FILTERS) {
            val (op, id) = bulkQueue[i]
            if (pendingFilters.any { it.srcId == id }) { i++; continue }
            if (op == P.MUTE_IGNORE && podListFullLocked()) {
                val left = bulkQueue.count { it.first == P.MUTE_IGNORE }
                bulkOverLimit += left
                bulkQueue.removeAll { it.first == P.MUTE_IGNORE }
                log.debug("ignore all except: the Drone Pod's list is full ($FILTER_LIST_MAX entries); $left not sent")
                i = 0
                continue
            }
            bulkQueue.removeAt(i)
            if (filterActionLocked(op, id)) bulkSent[id] = op
            else {
                val left = bulkQueue.size + 1
                if (!bulkRestoring) bulkRefused += left
                log.warn("mute all except: stopped, $left request(s) not sent: $filterMessage")
                bulkQueue.clear()
                break
            }
        }
        finishBulkLocked(force = false)
    }

    private fun finishBulkLocked(force: Boolean) {
        if (!force && !(bulkActive && bulkQueue.isEmpty() && bulkSent.isEmpty())) return
        bulkActive = false
        val msg = if (bulkRestoring) "Removed $bulkRemoved muted source(s) from the Drone Pod" +
                (if (bulkSaved.isNotEmpty()) "; ${bulkSaved.size} still on its list" else "") + "."
            else "Mute all except: ${bulkSaved.size} muted on the Drone Pod" +
                (if (bulkRefused > 0) ", $bulkRefused refused (not heard by the pod in the last 60 s)" else "") +
                (if (bulkOverLimit > 0) ", $bulkOverLimit left off (its list holds $FILTER_LIST_MAX)" else "") +
                " (list ${podListStored ?: savedIgnores.size} of $FILTER_LIST_MAX)."
        filterMessage = msg
        if (!bulkRestoring) {
            val failed = bulkRefused + bulkOverLimit
            val total = bulkSaved.size + failed
            if (failed > 0 && total > 0) {
                setIgnoreWarning(BtrxIgnoreWarning.bulk(failed, total), BtrxIgnoreWarning.KIND_BULK, 0)
            } else if (ignoreWarningKind == BtrxIgnoreWarning.KIND_BULK && total > 0) {
                clearIgnoreWarning()
            }
        }
        log.debug(if (bulkRestoring) "restore ignored: done: $msg" else "ignore all except: done: $msg")
    }

    private fun bulkStopLocked(forget: Boolean, why: String?) {
        if (bulkActive && why != null) log.warn("ignore all except: stopped, ${bulkQueue.size + bulkSent.size} request(s) dropped: $why")
        bulkQueue.clear(); bulkSent.clear(); bulkActive = false
        if (forget) { bulkSaved.clear(); bulkRefused = 0; bulkOverLimit = 0; bulkRemoved = 0; bulkRestoring = false; podListStored = null }
    }

    private fun onFilterAck(ack: P.FilterAck, frameFlags: Int) {
        val wantOp = when (ack.op) { P.FILTER_OP_ADD -> P.MUTE_IGNORE; P.FILTER_OP_REMOVE -> P.MUTE_UNIGNORE; else -> null }
        val pend = when {
            wantOp == null -> null                       // op 0: a FILTER_LIST replace, not ours
            ack.srcId == 0 -> null                       // 0x0107 FILTER_LIST answer
            ack.srcId != null -> pendingFilters.firstOrNull { it.srcId == ack.srcId && it.op == wantOp }   // 0x0107: by echoed id
            else -> pendingFilters.firstOrNull { it.op == wantOp }   // 0x0106: oldest waiting request of that op
        }
        if (pend == null) {
            log.debug("own aircraft (saved): FILTER_ACK op=${ack.op} ok=${ack.ok} stored=${ack.stored} src_id=${ack.srcId?.let { "0x%04x".format(it) } ?: "none"} matches no request out; ignored")
            return
        }
        pendingFilters.remove(pend)
        podListStored = ack.stored
        val ownStep = ownIgnore.onAck(clock(), pend.srcId, ack.ok, listFull = ack.stored >= FILTER_LIST_MAX)
        for (line in ownStep.logs) BtrxFieldLog.debug(log, line)
        if (ack.ok == 1 && pend.op == P.MUTE_IGNORE && pend.srcId in ownIgnore.savedSrcIds()) onOwnSaved?.invoke(pend.srcId)
        val id = BtrxDeskPodText.srcIdText(pend.srcId)
        log.debug("own aircraft (saved): FILTER_ACK op=${ack.op} ok=${ack.ok} list_crc=0x%04x stored=${ack.stored} flags=0x%02x for src=0x%04x (%s)".format(
            ack.listCrc, frameFlags, pend.srcId, if (ack.srcId != null) "by src_id" else "6-byte ack, oldest waiting"))
        val added = pend.op == P.MUTE_IGNORE
        when {
            ack.ok == 1 -> {
                val changed = if (added) savedIgnores.add(pend.srcId) else savedIgnores.remove(pend.srcId)
                if (changed) onSavedIgnores(savedIgnores.toList())
                filterMessage = if (added) "Saved $id on the Drone Pod (${ack.stored} of $FILTER_LIST_MAX saved)."
                    else "Removed $id from the Drone Pod (${ack.stored} of $FILTER_LIST_MAX saved)."
                if (added && ignoreWarningKind == BtrxIgnoreWarning.KIND_SRC && ignoreWarningSrc == pend.srcId) clearIgnoreWarning()
            }
            added -> {
                filterMessage = "The Drone Pod did not save $id: it saves only a source heard in the last 60 s, and holds $FILTER_LIST_MAX."
                if (pend.srcId !in bulkSent) {
                    setIgnoreWarning(BtrxIgnoreWarning.refused(id), BtrxIgnoreWarning.KIND_SRC, pend.srcId)
                }
            }
            ack.srcId == null -> {
                // 0x0106: op 4 resolves the id in its live table only; the saved row stays (Remove again on 0x0107).
                filterMessage = "The Drone Pod no longer tracks $id, so it could not remove it; that needs Drone Pod firmware 0x0107. It stays in this list."
            }
            else -> {
                // 0x0107: op 4 removes every saved entry ignored under that id; ok=0 means none was on the pod.
                if (savedIgnores.remove(pend.srcId)) onSavedIgnores(savedIgnores.toList())
                filterMessage = "The Drone Pod had nothing saved under $id; removed from this list."
            }
        }
        val bulkAck = bulkSent.remove(pend.srcId)
        if (bulkAck != null) {
            if (bulkAck == P.MUTE_IGNORE) { if (ack.ok == 1) bulkSaved += pend.srcId else bulkRefused++ }
            else { if (bulkSaved.remove(pend.srcId)) bulkRemoved++ }
            pumpBulkLocked()
        }
    }

    /** The user dismissed the ignore warning. It stays gone until another failure. */
    @Synchronized
    fun dismissIgnoreWarning() = clearIgnoreWarning()

    /** Startup: the saved switch, before the link is up. Does not log or send. */
    @Synchronized
    fun restoreActiveScan(on: Boolean) {
        activeScanRequested = on
    }

    /** The Active Bluetooth scanning switch. Persists, logs, and sends when the pod link is ready. */
    fun setActiveScan(on: Boolean) {
        val sends = synchronized(this) {
            activeScanRequested = on
            onActiveScanChanged(on)
            log.info("Active Bluetooth scanning: ${if (on) "on" else "off"} (setting)")
            scanWarning = null
            scanRetried = false
            scanHealthResent = false
            scanSentForMismatch = false
            sendScanLocked("setting changed")
            takeOutbox()
        }
        deliver(sends)
    }

    @Synchronized
    fun dismissScanWarning() {
        scanWarning = null
    }

    private fun scanLinkReadyLocked(): Boolean =
        pairedPod != null && link.phase == LinkPhase.READY && sender?.isReady == true

    private fun scanWaitingLocked(): Boolean = scanWantSend && !scanLinkReadyLocked()

    private fun scanModeMatchesLocked(): Boolean {
        val want = if (activeScanRequested) BtrxScanMode.ACTIVE else BtrxScanMode.PASSIVE
        return podScanMode == want
    }

    /** Forget / unpair. The switch itself stays. */
    private fun clearScanLocked() {
        podScanMode = BtrxScanMode.UNKNOWN
        scanWarning = null
        scanInFlight = false
        scanWantSend = false
        scanArmHealth = false
        scanHealthResent = false
        scanRetried = false
        scanSentForMismatch = false
        scanAckedActive = null
    }

    /** A send was outstanding when the Desk Pod link dropped. No warning; the next ready link sends it. */
    private fun scanLinkDownLocked() {
        if (!scanInFlight && !scanWantSend) {
            scanArmHealth = false
            return
        }
        scanInFlight = false
        scanRetried = false
        scanSentForMismatch = false
        scanArmHealth = false
        scanWantSend = true
    }

    /** Pairing completed or [adoptPod]. One SCAN_CFG, or pending until the link is ready. */
    private fun notePodAdoptedLocked() {
        podScanMode = BtrxScanMode.UNKNOWN
        scanWarning = null
        scanHealthResent = false
        scanRetried = false
        scanSentForMismatch = false
        scanArmHealth = false
        scanInFlight = false
        if (scanLinkReadyLocked()) sendScanLocked("pod adopted") else scanWantSend = true
        muteSessionResetLocked(BtrxPodMuteSync.TRIGGER_LINK)
    }

    private fun sendScanLocked(reason: String) {
        val pod = pairedPod
        if (pod == null || !scanLinkReadyLocked()) {
            scanInFlight = false
            scanArmHealth = false
            scanWantSend = true
            return
        }
        if (reason == "setting changed" || reason == "link ready" || reason == "pod adopted") {
            scanRetried = false
            scanHealthResent = false
        }
        scanWantSend = false
        scanInFlight = true
        scanSentAtMs = clock()
        scanSentForMismatch = reason == "health mismatch"
        scanArmHealth = reason == "link ready"
        log.debug("tx SCAN_CFG scan_mode=${BtrxScan.modeWord(activeScanRequested)} ($reason)")
        enqueue(pod.node, channel0 = false) { seq -> P.scanCfgFrame(seq, pod.podId, activeScanRequested) }
    }

    private fun onScanCfgAck(frame: P.Frame) {
        val cfg = try {
            P.parseScanCfg(frame.payload)
        } catch (_: P.PayloadException) {
            return
        }
        val mode = if (cfg.activeScan == BtrxScan.SCAN_MODE_PASSIVE) "passive" else "active"
        val refused = P.scanCfgAckRefused(frame.flags)
        val outcome = when {
            refused -> "refused"
            cfg.result == 1 -> "applied-with-change"
            else -> "ok"
        }
        scanAckedActive = cfg.activeScan == BtrxScan.SCAN_MODE_ACTIVE
        log.debug("rx SCAN_CFG_ACK scan_mode=$mode $outcome")
        if (refused) {
            scanInFlight = false
            scanWantSend = false
            scanArmHealth = false
            scanRetried = false
            scanSentForMismatch = false
            scanWarning = BtrxScan.WARN_REFUSED
            return
        }
        val mismatchSend = scanSentForMismatch
        val alreadyMatched = !scanInFlight && scanModeMatchesLocked()
        scanInFlight = false
        scanWantSend = false
        scanRetried = false
        scanSentForMismatch = false
        scanWarning = null
        if (alreadyMatched && !mismatchSend) {
            scanArmHealth = false
            scanHealthResent = false
        } else {
            scanArmHealth = true
            if (!mismatchSend) scanHealthResent = false
        }
    }

    private fun onScanHealthLocked(h: P.Health) {
        val mode = BtrxScan.modeFromHealth(h.scanning, h.keyState)
        if (mode != podScanMode) {
            podScanMode = mode
            val word = when (mode) {
                BtrxScanMode.ACTIVE -> "active"
                BtrxScanMode.PASSIVE -> "passive"
                BtrxScanMode.NOT_SCANNING -> "not scanning"
                BtrxScanMode.UNKNOWN -> null
            }
            if (word != null) log.info("Drone Pod scan mode: $word (HEALTH key_state)")
        }
        val scanningNow = mode == BtrxScanMode.ACTIVE || mode == BtrxScanMode.PASSIVE
        if (scanningNow && scanModeMatchesLocked()) {
            scanWarning = null
            scanHealthResent = false
            if (scanArmHealth) {
                scanArmHealth = false
                scanInFlight = false
                scanWantSend = false
                scanRetried = false
            }
            return
        }
        if (!scanArmHealth || !scanningNow) return
        scanArmHealth = false
        if (!scanHealthResent) {
            scanHealthResent = true
            sendScanLocked("health mismatch")
        } else {
            scanWarning = if (activeScanRequested) BtrxScan.WARN_MISMATCH_PASSIVE else BtrxScan.WARN_MISMATCH_ACTIVE
        }
    }

    /**
     * DETECT_ACK to the paired Drone Pod, on the same channel as steer mute. Only while the
     * link is READY. Returns true when the frame was queued.
     */
    fun sendSignalAck(op: Int, pairs: List<BtrxRc37Wire.SignalPair>): Boolean {
        if (pairs.isEmpty()) return false
        val sends = synchronized(this) {
            val pod = pairedPod ?: return false
            if (!srcReportPodLocked()) return false
            if (link.phase != LinkPhase.READY || sender?.isReady != true) return false
            val chunk = pairs.take(P.maxSignalAckPairs(1))
            enqueue(pod.node, channel0 = false) { seq -> P.signalAckFrame(seq, pod.podId, op, chunk) }
            val name = if (op == P.SACK_HAVE) "have" else "need-full"
            log.debug("tx SIGNAL_ACK op=$name n=${chunk.size}")
            takeOutbox()
        }
        deliver(sends)
        return sends.isNotEmpty()
    }

    private fun ignoresWaitingLocked(): Boolean =
        pendingFilters.any { it.op == P.MUTE_IGNORE } ||
            bulkQueue.any { it.first == P.MUTE_IGNORE } ||
            bulkSent.any { it.value == P.MUTE_IGNORE }

    private fun setIgnoreWarning(text: String, kind: Int, srcId: Int) {
        ignoreWarning = text
        ignoreWarningKind = kind
        ignoreWarningSrc = srcId
    }

    private fun clearIgnoreWarning() {
        ignoreWarning = null
        ignoreWarningKind = BtrxIgnoreWarning.KIND_NONE
        ignoreWarningSrc = 0
    }

    private fun steeringLinkUp(): Boolean = pairedPod != null && link.phase == LinkPhase.READY && sender != null

    /**
     * Bearing snapshot (≤ 1 Hz, BTRX worker): the mutes the Drone Pod should hold.
     * Sends on the paired pod's channel, same as SCAN_CFG. Nothing is sent while the link is down;
     * the next reconnect starts with op 0.
     */
    fun notePodMuteSources(sources: List<BtrxPodMuteSync.Source>) {
        val sends = synchronized(this) {
            val now = clock()
            podMutes.setPodCap(pairedPod?.podId ?: 0L, pairedBuildLocked())
            val adjusted = applyOwnIgnoreLocked(now, sources)
            val step = if (scanLinkReadyLocked()) podMutes.push(now, adjusted) else podMutes.remember(adjusted)
            emitMuteStepLocked(step)
            takeOutbox()
        }
        deliver(sends)
    }

    /** While pinpoint holds [srcId], category and session mutes for it are not sent to the pod. 0 clears. */
    fun setPinpointExempt(srcId: Int) {
        synchronized(this) { podMutes.setExemptSrc(srcId) }
    }

    /** Went-quiet card candidates stay off the Pinpoint temp mute. User mutes stay. */
    fun setRotateExempt(ids: Set<Int>): Boolean = synchronized(this) { podMutes.setRotateExempt(ids) }

    /** Pinpoint opened or switched. The next mute push fills spare slots and logs the start line. */
    fun armPinpointTemp(target: Int) {
        synchronized(this) { podMutes.armPinpointTemp(target) }
    }

    fun pinpointTempActive(): Boolean = synchronized(this) { podMutes.tempActive }

    /** Temporary mutes, including ones that did not fit on the pod. Hidden from user lists. */
    fun pinpointTempSrcIds(): Set<Int> = synchronized(this) { podMutes.tempSrcIds() }

    /** SRC_REPORT or NEW_SIGNAL id while Pinpoint's temporary mute is on. */
    fun notePinpointFresh(srcId: Int, rssiDbm: Int?) {
        val sends = synchronized(this) {
            emitMuteStepLocked(podMutes.notePinpointFresh(srcId, rssiDbm, clock()))
            takeOutbox()
        }
        deliver(sends)
    }

    /** Pinpoint ended. Restores the user's mute set. Disconnect keeps the open source exempt. */
    fun endPinpointTemp(reason: String) {
        val sends = synchronized(this) {
            endPinpointTempLocked(reason)
            takeOutbox()
        }
        deliver(sends)
    }

    private fun endPinpointTempLocked(reason: String) {
        val temps = podMutes.tempSrcIds()
        val send = scanLinkReadyLocked() && reason != BtrxPodMuteSync.REASON_DISCONNECT
        emitMuteStepLocked(podMutes.endPinpointTemp(reason, clock(), send))
        val kept = podMutes.keptIds()
        for (id in temps) if (id !in kept) muteAcks.markNotHeld(id)
    }

    /** Queue MUTE_REMOVE for the exempt source from the last mute set, when the link can send. */
    fun rebasePinpointExempt() {
        val sends = synchronized(this) {
            val now = clock()
            podMutes.setPodCap(pairedPod?.podId ?: 0L, pairedBuildLocked())
            if (scanLinkReadyLocked() && srcReportPodLocked()) emitMuteStepLocked(podMutes.rebaseExempt(now))
            else emitMuteStepLocked(podMutes.stageExempt(now))
            takeOutbox()
        }
        deliver(sends)
    }

    /** True once if the last mute diff queued MUTE_REMOVE for [srcId]. */
    fun takePinpointRemove(srcId: Int): Boolean = synchronized(this) { podMutes.takeRemove(srcId) }

    /** Kept planner slots, and the src ids MUTE_ACK has confirmed. A mute is on the pod only when acked. */
    fun podMuteHeld(): BtrxPodMuteSync.Held = synchronized(this) {
        BtrxPodMuteSync.Held(podMutes.keptIds(), muteAcks.heldIds())
    }

    /**
     * A DJI name is not an automatic ignore. This only drops a priority when that src id was
     * already saved as own aircraft, and forwards "Not mine" so an in-progress watch stops.
     */
    private fun applyOwnIgnoreLocked(now: Long, sources: List<BtrxPodMuteSync.Source>): List<BtrxPodMuteSync.Source> {
        val supported = savedIgnoreSupportedLocked()
        if (pairedPod == null) ownIgnore.reset()
        if (!supported) return sources
        val views = sources.filter {
            it.srcId != 0 && (it.ownBlocked || ownIgnore.knows(it.srcId))
        }.map {
            BtrxOwnIgnore.View(
                srcId = it.srcId,
                label = it.label.ifEmpty { "-" },
                rule = false,
                named = false,
                heard = true,
                blocked = it.ownBlocked,
            )
        }
        val decided = ownIgnore.note(now, views, savedIgnoreSupported = true, podLearnedOwn = podLearnedOwnLocked(), listFull = podListFullLocked())
        for (send in decided.ignore) {
            val result = if (send.retry) "retry" else "sent"
            if (scanLinkReadyLocked() && filterActionLocked(P.MUTE_IGNORE, send.srcId, trackOwn = true)) {
                BtrxFieldLog.debug(log, BtrxOwnIgnore.line(send.srcId, send.label, result))
            } else ownIgnore.abort(send.srcId, now)
        }
        val saved = ownIgnore.savedSrcIds()
        return sources.map { s ->
            if (s.prio == BtrxPodMuteSync.PRIO_OWN && s.srcId in saved) s.copy(prio = null) else s
        }
    }

    /** Undo of an automatic own-aircraft ignore: op 4 with the src id op 3 used. */
    fun undoAutoOwnSaved(srcId: Int) {
        ownIgnore.undo(srcId)
        unignoreSourceSaved(srcId)
    }

    private val muteAcks = BtrxMuteAckTrack()
    private val retiredLogged = HashSet<Int>()
    @Volatile private var sawSrcReport = false
    private var srcUnsent = 0
    private var srcLost = 0
    private var srcMissed = 0
    private var prevLost: Int? = null
    private var lastSrcTMs: Long? = null
    private var lastSrcRseq: Int? = null
    private var readDeviceInfo = true
    private var includePrivateAddresses = false
    private var gattqSentAt = 0L
    private var gattqUptime: Long? = null
    private val gattqProtect = BtrxGattqProtect()

    fun setReadDeviceInfo(on: Boolean) {
        val sends = synchronized(this) {
            readDeviceInfo = on
            if (!on && srcReportPodLocked()) sendGattqLocked(false)
            if (on) gattqSentAt = 0L
            takeOutbox()
        }
        deliver(sends)
    }

    fun setIncludePrivateAddresses(on: Boolean) {
        synchronized(this) {
            includePrivateAddresses = on
            gattqSentAt = 0L
        }
    }

    private fun maybeSendGattqLocked(h: P.Health, now: Long) {
        if (!srcReportPodLocked()) return
        val restarted = gattqUptime != null && h.uptimeS < gattqUptime!!
        gattqUptime = h.uptimeS
        if (restarted) {
            resendGattqLocked()
            return
        }
        val onBit = h.gattqState?.let { it and P.GATTQ_ON != 0 }
        if (!readDeviceInfo) {
            if (onBit == true && now - gattqSentAt >= 10_000L) sendGattqLocked(false)
            return
        }
        val need = gattqSentAt == 0L || onBit == false
        if (need && now - gattqSentAt >= 10_000L) sendGattqLocked(true)
    }

    /** Reconnect or pod restart. The 2 s protect debounce does not hold this send. */
    private fun resendGattqLocked() {
        sendGattqLocked(readDeviceInfo, gattqProtect.protectId(steering.currentSrc))
    }

    private fun noteGattqTargetLocked(now: Long) {
        val id = gattqProtect.onTarget(steering.currentSrc, now) ?: return
        // A GATTQ_CFG on=1 now would cancel the pending one-shot on the pod.
        if (targetedQuery.busy) return
        sendGattqLocked(readDeviceInfo, id)
    }

    private val targetedQuery = BtrxQueryDetails.Pending()
    /** Result or timeout text of a targeted details query, for the UI. */
    var onQueryDetailsNotice: ((String) -> Unit)? = null

    /**
     * Query Details: GATTQ_CFG on = 2 for one source. Returns the text to show now:
     * [BtrxQueryDetails.IN_FLIGHT] when sent, otherwise why it was not sent.
     * Runs on the caller's thread; the frame goes out through the outbox like other sends.
     */
    fun queryDetails(srcId: Int): String {
        var notice: String
        val sends = synchronized(this) {
            val now = clock()
            val pod = pairedPod
            val connected = pod != null && link.phase == LinkPhase.READY && sender?.isReady == true && !pairedQuiet(now)
            val build = lastHealth?.takeIf { pod != null && it.node == pod.node }?.health?.buildHash
            val gate = BtrxQueryDetails.gate(connected, build, srcId, targetedQuery.busy)
            if (gate != null) {
                notice = gate
            } else {
                val flags = if (includePrivateAddresses) P.GATTQ_F_INCLUDE_RPA else 0
                enqueue(pod!!.node, channel0 = false) { seq -> BtrxRc37Wire.gattqTargetedFrame(seq, pod.podId, srcId, 0, flags) }
                targetedQuery.start(srcId, now)
                // Hold the periodic on=1 resend off while the one-shot runs.
                gattqSentAt = now
                log.debug("tx GATTQ_CFG on=2 min_rssi=0 per_min=0 flags=0x%02x src=0x%04x".format(flags, srcId))
                notice = BtrxQueryDetails.IN_FLIGHT
            }
            takeOutbox()
        }
        deliver(sends)
        return notice
    }

    /** NEW_SIGNAL entries from the bearing layer. Ends a pending targeted query on its TLV 0x10. */
    fun onQueryDetailsSignal(entries: List<BtrxRc37Wire.NewSignalEntry>) {
        var notice: String? = null
        synchronized(this) {
            for (e in entries) {
                val st = e.devInfoStatus ?: continue
                if (!targetedQuery.matches(e.srcId, true)) continue
                targetedQuery.clear()
                gattqResumeWanted = true
                val details = BtrxQueryDetails.detailsText(e.manufacturer, e.model, e.serial, e.firmware, e.hardware)
                notice = BtrxQueryDetails.resultText(st.status, details)
                log.debug("query details src=0x%04x status=%d %s".format(e.srcId, st.status, BtrxRc37Wire.devInfoStatusName(st.status)))
                break
            }
        }
        notice?.let { onQueryDetailsNotice?.invoke(it) }
        val sends = synchronized(this) {
            resumeGattqAfterQueryLocked()
            takeOutbox()
        }
        deliver(sends)
    }

    private fun expireTargetedQueryLocked(now: Long) {
        targetedQuery.expire(now)?.let { text ->
            log.debug("query details timed out")
            gattqResumeWanted = true
            onQueryDetailsNotice?.invoke(text)
        }
    }

    /**
     * The Desk Pod link dropped or the Drone Pod was unpaired while a targeted query was pending.
     * The answer can no longer arrive: end the query and tell the UI, and restore pod-wide
     * GATTQ once the pod is reachable again.
     */
    private fun endTargetedQueryOnDisconnectLocked() {
        if (!targetedQuery.busy) return
        targetedQuery.clear()
        gattqResumeWanted = true
        log.debug("query details ended: disconnected")
        onQueryDetailsNotice?.invoke(BtrxQueryDetails.NOT_CONNECTED)
    }

    /** Set when a targeted query ends; pod-wide GATTQ (on=1) is off on the pod until the app sends it again. */
    private var gattqResumeWanted = false

    /**
     * After a targeted query ends (result, timeout, or disconnect), send GATTQ_CFG on=1 again with
     * the latest desired protect target. Held until the pod can be reached.
     */
    private fun resumeGattqAfterQueryLocked() {
        if (!gattqResumeWanted || targetedQuery.busy) return
        val id = gattqProtect.flush() ?: gattqProtect.protectId(steering.currentSrc)
        if (sendGattqLocked(readDeviceInfo, id)) gattqResumeWanted = false
    }

    private fun sendGattqLocked(on: Boolean, protectId: Int = gattqProtect.protectId(steering.currentSrc)): Boolean {
        // Every background GATTQ_CFG (on=1 or on=0) waits while a targeted on=2 query is pending:
        // the pod replaces its query state with any later cfg, which would cancel the one-shot.
        if (targetedQuery.busy) return false
        val pod = pairedPod ?: return false
        if (!srcReportPodLocked() || link.phase != LinkPhase.READY || sender?.isReady != true) return false
        val flags = if (on && includePrivateAddresses) P.GATTQ_F_INCLUDE_RPA else 0
        enqueue(pod.node, channel0 = false) { seq -> P.gattqCfgFrame(seq, pod.podId, on, 0, 0, flags, protectId) }
        val now = clock()
        gattqSentAt = now
        gattqProtect.commit(protectId, now)
        gattqResumeWanted = false
        log.debug("tx GATTQ_CFG on=${if (on) 1 else 0} min_rssi=0 per_min=0 flags=0x%02x protect=0x%04x".format(flags, protectId))
        return true
    }
    private val podBuild = BtrxPodBuild()
    private var lastSrcReportAtMs = 0L
    private var scanGateLogged: String? = null

    /** Link left READY, the pod changed, or [lastHealth] was cleared. */
    private fun resetPodBuildLocked() {
        podBuild.reset()
        lastSrcReportAtMs = 0L
    }

    private fun srcReportPodLocked(): Boolean = podBuild.status(clock()) is BtrxPodBuild.Status.Ok

    private fun noteRetiredLocked(frame: P.Frame, nowMs: Long) {
        if (retiredLogged.add(frame.type)) {
            log.debug("rx retired ${P.typeName(frame.type)} (0x%02x) from !%08x dropped: this app speaks build 0x0111".format(frame.type, frame.podId))
        }
        if (pairedPod != null) podBuild.onRetired(frame.type, nowMs)
    }

    /** Bearing layer's app-picked target for this SRC_REPORT. This is the overlay's only target while [enginePicksTarget]. */
    fun onSrcSample(sample: BtrxSteerSample, report: BtrxRc37Wire.SrcReport, arrivalMs: Long) {
        val sends = synchronized(this) {
            applySteerLocked(sample, report, arrivalMs)
            takeOutbox()
        }
        deliver(sends)
    }

    /**
     * The old src id was muted by the user (op 1) or was own aircraft (op 3). Send that same
     * op for [srcId]. Op 1 goes through the mute planner and the MUTE_ACK tracker. Op 3 goes
     * through the saved-ignore path. Ignore is not a pod op.
     */
    fun carryDeviceLink(op: Int, srcId: Int) {
        val sends = synchronized(this) {
            when (op) {
                P.MUTE_ADD -> emitMuteStepLocked(podMutes.carryUserMute(srcId, clock()))
                P.MUTE_IGNORE -> if (ownIgnore.adopt(srcId)) {
                    if (!filterActionLocked(P.MUTE_IGNORE, srcId, trackOwn = true)) ownIgnore.abort(srcId, clock())
                }
            }
            takeOutbox()
        }
        deliver(sends)
    }

    private fun applySteerLocked(sample: BtrxSteerSample, report: BtrxRc37Wire.SrcReport, arrivalMs: Long) {
        if (pairedPod != null && steering.onSteer(sample, arrivalMs)) {
            muteSessionResetLocked(BtrxPodMuteSync.TRIGGER_SRC_T, sample.podTMs, null, report.muteCount)
            resendGattqLocked()
        }
        noteGattqTargetLocked(arrivalMs)
        if (podMutes.tempActive) {
            for (r in report.records) {
                if (r.srcId == 0) continue
                val rssi = listOfNotNull(r.rssiPort, r.rssiStbd).maxOrNull()
                emitMuteStepLocked(podMutes.notePinpointFresh(r.srcId, rssi, clock()))
            }
        }
        if (pairedPod != null) {
            notePodMuteSrcLocked(sample, report)
            imuCal.onSteer(sample.imuOk, sample.imuCal)
            steerImuOk = sample.imuOk
            steerImuCal = sample.imuCal
            steerAtMs = arrivalMs
            steerRecAgeMs = sample.recAgeMs
            steerAttGapMs = sample.attGapMs
            steerRollX2 = sample.rollX2
            steerPitchX2 = sample.pitchX2
        }
    }

    /** Same rules as the engine when the bearing layer is not running: no focus, no exclusions. */
    private fun localTargetId(st: BtrxRc37Wire.SrcReport): Int {
        val cands = ArrayList<BtrxSrcTarget.Cand>()
        for (r in st.records) {
            if (r.age == 255) continue
            val best = BtrxSrcTarget.bestRssi(r.rssiPort, r.rssiStbd) ?: continue
            cands += BtrxSrcTarget.Cand(r.srcId, best, r.readingMs(st.tMs))
        }
        return steerTarget.pick(cands, 0, st.tMs)
    }

    private fun onSrcReportLocked(frame: P.Frame, meta: BtrxClient.RadioMeta) {
        // A SRC_REPORT is itself proof of build 0x0111. An older HEALTH must not drop it.
        val st = runCatching { P.parseSrcReport(frame.payload) }.getOrNull() ?: return
        if (pairedPod != null) lastSrcReportAtMs = meta.arrivalMs
        if (!meta.backlog) {
            val port = st.records.any { it.rssiPort != null }
            cable.onSrcReport(port, st.portSilent, meta.arrivalMs)?.let { log.debug(it) }
        }
        detectTimes.addLast(meta.arrivalMs)
        lastDetectMs = meta.arrivalMs
        trimDetects(meta.arrivalMs)
        sawSrcReport = true
        srcUnsent = st.unsent
        prevLost?.let { srcLost += (st.lost - it) and 0xFF }
        prevLost = st.lost
        lastPodMuteCount = st.muteCount
        if (lastSrcTMs != null && st.tMs < lastSrcTMs!!) {
            val prev = lastSrcTMs
            val held = muteAcks.heldIds().size
            lastSrcRseq = null
            steerTarget.reset()
            attitudeHold.reset()
            muteAcks.resetHeld()
            muteSessionResetLocked(BtrxPodMuteSync.TRIGGER_SRC_T, st.tMs, prev, st.muteCount, held)
        }
        lastSrcTMs = st.tMs
        if (st.n > 0) {
            val prev = lastSrcRseq
            if (prev != null) {
                val gap = (st.rseq - prev - 1) and 0xFF
                if (gap in 1..50) srcMissed += gap
            }
            lastSrcRseq = st.rseq
        }
        if (!enginePicksTarget) {
            applySteerLocked(BtrxSteerSample.fromReport(st, localTargetId(st), attitudeHold, meta.arrivalMs), st, meta.arrivalMs)
        }
        if (srcReportPodLocked() && muteAcks.noteMuteCount(st.muteCount, meta.arrivalMs)) {
            val held = muteAcks.heldIds().size
            log.debug(BtrxMuteAckTrack.clearedLine(st.muteCount, held))
            muteAcks.resetHeld()
            muteSessionResetLocked(BtrxPodMuteSync.TRIGGER_MUTE_COUNT, st.tMs, lastSrcTMs, st.muteCount, held)
        }
        val (resend, gaveUp) = muteAcks.due(meta.arrivalMs)
        for (g in gaveUp) log.debug(BtrxMuteAckTrack.giveUpLine(g.op, g.srcId))
        for (r in resend) enqueueMuteLocked(r.op, r.srcId)
    }

    private fun onMuteAckLocked(frame: P.Frame) {
        val ack = runCatching { P.parseMuteAck(frame.payload) }.getOrNull() ?: return
        log.debug(BtrxFrameLog.describe(P.MUTE_ACK, frame.payload))
        muteAcks.onAck(ack)?.let { log.debug(it) }
    }

    private fun enqueueMuteLocked(op: Int, srcId: Int) {
        val pod = pairedPod ?: return
        if (!srcReportPodLocked() || !scanLinkReadyLocked()) return
        enqueue(pod.node, channel0 = false) { seq -> P.steerMuteFrame(seq, pod.podId, op, srcId) }
        muteAcks.noteSend(op, srcId, clock())
        muteFramesWindow.addLast(clock())
    }

    private fun notePodMuteSrcLocked(sample: BtrxSteerSample, report: BtrxRc37Wire.SrcReport) {
        if (!scanLinkReadyLocked()) return
        if (sample.target && sample.srcId != 0) {
            val decision = BtrxRc34.appRequestedMute(
                podMutes.appAskedSrc(sample.srcId), sample.muted, podMutes.muteTableFull(), sample.srcId,
            )
            val keep = decision.keepLog
            if (keep != null) {
                if (bit5Kept.add(sample.srcId)) log.debug(keep)
            } else bit5Kept.remove(sample.srcId)
        }
        val fresh = HashSet<Int>()
        for (r in report.records) if (r.srcId != 0 && (r.rssiPort != null || r.rssiStbd != null)) fresh.add(r.srcId)
        emitMuteStepLocked(podMutes.onSteer(clock(), report.muteCount > 0, fresh))
    }

    private fun flushMuteResetLocked() {
        val pending = muteResetPending ?: return
        if (!scanLinkReadyLocked()) return
        if (BtrxTime.muteResetBlocked(clock(), muteResetAtMs)) return
        muteResetPending = null
        muteSessionResetLocked(pending.trigger, pending.podTMs, pending.prevTMs, pending.podMute, pending.held)
    }

    /** Reconnect, pod restart, or a pod that cleared its own mutes. Op 0, then the desired adds. */
    private fun muteSessionResetLocked(
        trigger: String,
        podTMs: Long? = lastSrcTMs,
        prevTMs: Long? = null,
        podMute: Int = lastPodMuteCount,
        held: Int = muteAcks.heldIds().size,
    ) {
        val reason = BtrxPodMuteSync.reasonForTrigger(trigger)
        if (!scanLinkReadyLocked()) {
            muteResetPending = MuteReset(trigger, podTMs, prevTMs, podMute, held)
            return
        }
        val now = clock()
        if (BtrxTime.muteResetBlocked(now, muteResetAtMs)) return
        muteResetAtMs = now
        muteResetPending = null
        bit5Kept.clear()
        BtrxFieldLog.debug(log, BtrxPodMuteSync.resetLog(reason, trigger, podTMs, prevTMs, podMute, held))
        val step = if (trigger == BtrxPodMuteSync.TRIGGER_SCAN) podMutes.onScanMuteReset(now)
        else podMutes.onSessionReset(now, reason)
        emitMuteStepLocked(step)
    }

    private fun emitMuteStepLocked(step: BtrxPodMuteSync.Step) {
        val pod = pairedPod
        if (pod != null && scanLinkReadyLocked() && srcReportPodLocked()) {
            for (f in step.frames) {
                enqueue(pod.node, channel0 = false) { seq -> P.steerMuteFrame(seq, pod.podId, f.op, f.srcId) }
                if (f.op <= P.MUTE_REMOVE) muteAcks.noteSend(f.op, f.srcId, clock())
            }
        }
        for (line in step.logs) BtrxFieldLog.debug(log, line)
        if (step.warnings != podMuteWarnings) podMuteWarnings = step.warnings
    }

    // ---- steering actions ----

    /** "Mute": STEER_MUTE op 1 for the current steering source, to the paired pod. */
    fun muteSteeringSource() {
        val sends = synchronized(this) {
            val pod = pairedPod
            val src = steering.view(clock())?.takeIf { it.canMute }?.srcId
            when {
                pod == null -> log.warn("steering: Mute not sent: no paired Drone Pod")
                src == null -> log.warn("steering: Mute not sent: no current steering source")
                sender?.isReady != true -> log.warn("steering: Mute not sent: the Desk Pod is not connected")
                !srcReportPodLocked() -> log.warn("steering: Mute not sent: Drone Pod firmware is older than 0x0111")
                else -> {
                    log.info("steering: STEER_MUTE mute src=$src to ${BtrxClient.nodeName(pod.node)}")
                    enqueue(pod.node, channel0 = false) { seq -> P.steerMuteFrame(seq, pod.podId, P.MUTE_ADD, src) }
                }
            }
            takeOutbox()
        }
        deliver(sends)
    }

    /** Debug switch on the Desk Pod screen; off by default until the bench roll check. */
    @Synchronized
    fun setSteeringRollCorrection(on: Boolean) {
        if (steering.rollCorrection != on) log.debug("steering: roll correction ${if (on) "on" else "off"} (debug)")
        steering.rollCorrection = on
    }

    // ---- IMU calibration actions (design doc section 29.3) ----

    /** "Calibrate" / "Start again": the level step at once. */
    fun startImuCal() = imuCalAction { imuCal.start(clock()) }

    /** "Start starboard step" / "Retry starboard step": the countdown, then the starboard-down step (from [tick]). */
    @Synchronized
    fun startImuCalStarboard() {
        val blocked = imuCalBlocked()
        if (blocked != null) {
            log.warn("imu cal: starboard step not started: $blocked")
            imuCal.notSent(null, blocked)
        } else if (imuCal.startStarboard(clock())) {
            log.debug("imu cal: starboard step countdown")
        }
    }

    /** "Check": which calibration the pod uses. */
    fun checkImuCal() = imuCalAction { imuCal.check(clock()) }

    /** "Clear saved calibration": back to the mounting set in the pod's build. */
    fun clearImuCal() = imuCalAction { imuCal.clear(clock()) }

    /** "Cancel calibration": ends the flow; nothing is sent. */
    @Synchronized
    fun cancelImuCal() {
        if (imuCal.currentStep in BtrxImuCal.FLOW_STEPS) log.debug("imu cal: cancelled by the operator at ${imuCal.currentStep}")
        imuCal.cancel()
    }

    /** "Close": ends a finished calibration result. */
    @Synchronized
    fun closeImuCalResult() = imuCal.close()

    /**
     * "Start compass session". [airframe] stays 0: this app has no airframe concept yet,
     * so the request is the 2-byte form (no airframe tag). Sent only because the operator tapped.
     */
    fun startImuCalCompass() = imuCalAction { imuCal.startCompass(clock(), 0) }

    /** "End session". Sent only because the operator tapped. Ending early saves nothing. */
    fun endImuCalCompass() = imuCalAction { imuCal.endCompass(clock()) }

    /** "Close" on a finished compass result. Sends nothing. */
    @Synchronized
    fun closeImuCalCompass() = imuCal.closeCompass()

    private fun imuCalAction(start: () -> BtrxImuCal.Request?) {
        val sends = synchronized(this) {
            val blocked = imuCalBlocked()
            if (blocked != null) {
                log.warn("imu cal: not sent: $blocked")
                imuCal.notSent(null, blocked)
            } else {
                start()?.let { queueImuCal(it) }
            }
            takeOutbox()
        }
        deliver(sends)
    }

    /** Why IMU_CAL cannot go out now, or null. */
    private fun imuCalBlocked(): String? = when {
        pairedPod == null -> "No Drone Pod is paired. Pair it first."
        sender?.isReady != true -> "The Desk Pod is not connected."
        else -> null
    }

    private fun queueImuCal(r: BtrxImuCal.Request) {
        val pod = pairedPod
        val blocked = imuCalBlocked()
        if (pod == null || blocked != null) {
            log.warn("imu cal: ${P.imuCalOpName(r.op)} not sent: $blocked")
            imuCal.notSent(r, blocked ?: "No Drone Pod is paired.")
            return
        }
        log.debug("imu cal: IMU_CAL ${P.imuCalOpName(r.op)} tag=${r.tag} to ${BtrxClient.nodeName(pod.node)}")
        imuCal.rememberTarget(r, pod.node, pod.podId)
        enqueue(pod.node, channel0 = false) { seq -> P.imuCalFrame(seq, pod.podId, r.op, r.tag, r.airframe) }
    }

    /** "Clear mutes": STEER_MUTE op 0, to the paired pod. */
    fun clearSteeringMutes() {
        val sends = synchronized(this) {
            val pod = pairedPod
            when {
                pod == null -> log.warn("steering: Clear mutes not sent: no paired Drone Pod")
                sender?.isReady != true -> log.warn("steering: Clear mutes not sent: the Desk Pod is not connected")
                !srcReportPodLocked() -> log.warn("steering: Clear mutes not sent: Drone Pod firmware is older than 0x0111")
                else -> {
                    log.info("steering: STEER_MUTE clear to ${BtrxClient.nodeName(pod.node)}")
                    enqueue(pod.node, channel0 = false) { seq -> P.steerMuteFrame(seq, pod.podId, P.MUTE_CLEAR, 0) }
                    muteAcks.noteSend(P.MUTE_CLEAR, 0, clock())
                    emitMuteStepLocked(podMutes.onManualClear(clock()))
                }
            }
            takeOutbox()
        }
        deliver(sends)
    }

    private fun pairedQuiet(now: Long): Boolean {
        val pod = pairedPod ?: return false
        if (link.phase != LinkPhase.READY || sender == null) return false
        // Any accepted live frame from this node (HEALTH, STEER, DETECT, …) counts, not only HEALTH.
        if (org.ncssar.rid2caltopo.core.CoreFlags.btrxProtocol) {
            org.ncssar.rid2caltopo.core.R2cNative.deskPairedQuiet(now, lastPairedHeardMs, quietWatchSinceMs)?.let { return it }
        }
        return now - maxOf(lastPairedHeardMs, quietWatchSinceMs) > PAIRED_QUIET_MS
    }

    /** A live frame from a node that is not the paired pod. Not accepted for steering, HEALTH, or IMU. */
    private fun noteOtherPod(frame: P.Frame, meta: BtrxClient.RadioMeta) {
        val prev = otherPods[meta.fromNode]
        val podId = if (frame.podId != 0L) frame.podId else prev?.podId ?: 0L
        otherPods[meta.fromNode] = HeardPod(meta.fromNode, meta.arrivalMs, podId)
    }

    /** Still on the air: last live frame within [OTHER_POD_HEARD_MS], most recently heard first. */
    private fun heardOnAir(now: Long): List<HeardPod> =
        otherPods.values.filter { now - it.lastHeardMs <= OTHER_POD_HEARD_MS }
            .sortedWith(compareByDescending<HeardPod> { it.lastHeardMs }.thenBy { it.node })

    // ---- internals ----

    private fun enterWaitNod(now: Long) {
        pairing = pairing.copy(step = PairStep.WAIT_NOD, windowSecondsLeft = window.secondsLeft(now), message = waitNodMessageLocked())
        log.debug("pairing: Desk Pod window open, ${window.secondsLeft(now)} s left; waiting for PAIR_REQ")
    }

    /** HEALTH flags bit 7: the pod heard PAIR_OPEN and is in its nod window (build 0x010F). */
    private fun waitingForNodLocked(): Boolean {
        val fromHealth = lastHealth?.health?.flags?.and(P.FLAG_WAIT_NOD) ?: 0
        return fromHealth != 0 || (pairing.step in ACTIVE_STEPS && peekedWaitNod)
    }

    /** HEALTH flags bit 4 on the candidate while the pairing is staged. Does not adopt the pod. */
    private fun dronePodStagedLocked(): Boolean {
        if (pairing.step != PairStep.WAIT_KEY) return false
        val c = pairing.candidate ?: return false
        val fromHealth = lastHealth?.takeIf { it.node == c.node }?.health?.flags?.and(P.FLAG_PAIRING) ?: 0
        return fromHealth != 0 || peekedStaged
    }

    /** Nod-wait text for the pairing nod (HEALTH flags bit 7). */
    private fun waitNodMessageLocked(): String =
        if (waitingForNodLocked()) "Nod the drone pod twice. ${BtrxDeskPodText.WAITING_FOR_NOD}"
        else "Nod the drone pod twice."

    private fun refreshWaitNodMessageLocked() {
        if (pairing.step == PairStep.WAIT_NOD) {
            pairing = pairing.copy(message = waitNodMessageLocked(), windowSecondsLeft = window.secondsLeft(clock()))
        }
    }

    /** During pairing only: notice bit 7 on HEALTH from a node that is not the remembered pod. Does not change the stored pod. */
    private fun noteWaitNodFromFrame(frame: P.Frame, meta: BtrxClient.RadioMeta) {
        if (meta.backlog || frame.type != P.HEALTH) return
        val h = try { P.parseHealth(frame.payload) } catch (_: P.PayloadException) { return }
        peekedWaitNod = h.flags and P.FLAG_WAIT_NOD != 0
        if (pairing.step == PairStep.WAIT_KEY && pairing.candidate?.node == meta.fromNode) {
            peekedStaged = h.flags and P.FLAG_PAIRING != 0
        }
        refreshWaitNodMessageLocked()
    }

    private fun markStale(c: Candidate) {
        if (!pairing.podStale) log.debug("pairing: no PAIR_REQ from ${BtrxClient.nodeName(c.node)} for over ${POD_REQUEST_STALE_MS / 1000} s; asking for another nod")
        pairing = pairing.copy(podStale = true, message = STALE_MESSAGE)
    }

    private fun windowEndedMessage(fallback: String): String = when (window.lastClose) {
        BtrxDeskWindow.CloseReason.CLOSED_BY_DESK_POD -> "The Desk Pod closed its pairing window. $fallback"
        else -> "The pairing window ran out. $fallback"
    }

    private fun fail(at: PairStep, message: String) {
        val alreadyKept = message.contains(REPAIR_KEPT) ||
            message == BtrxDeskPodText.KEY_TIMEOUT_KEPT ||
            message == BtrxDeskPodText.KEY_NO_SET_HELD ||
            message == BtrxDeskPodText.KEY_NO_SET_HELD_NONE
        val m = if (pairing.repair && pairedPod != null && !alreadyKept) "$message $REPAIR_KEPT" else message
        log.warn("pairing failed at $at: $m")
        pairing = pairing.copy(step = PairStep.FAILED, failedAt = at, message = m, windowSecondsLeft = 0)
    }

    private fun keyTimeoutMessage() =
        if (pairedPod != null) BtrxDeskPodText.KEY_TIMEOUT_KEPT else BtrxDeskPodText.KEY_TIMEOUT_NONE

    /** The connected board's ROLE_REPORT or its own HEALTH has pairing held. It will not send a key. */
    private fun connectedBoardPairingHeld(): Boolean =
        (role?.flags ?: 0) and P.FLAG_PAIRING_HELD != 0 || (deskHealthFlags ?: 0) and P.FLAG_PAIRING_HELD != 0

    private fun failKeyHeld() {
        fail(pairing.step, if (pairedPod != null) BtrxDeskPodText.KEY_NO_SET_HELD else BtrxDeskPodText.KEY_NO_SET_HELD_NONE)
    }

    private fun queueConfirm(c: Candidate) {
        val nonce = P.fromHex(c.nonceHex)
        enqueue(c.node, channel0 = true) { seq -> P.pairConfirmFrame(seq, c.assignedPodId, nonce, c.roleA.takeIf { it != 0 } ?: P.ROLE_STARBOARD, c.roleB.takeIf { it != 0 } ?: P.ROLE_PORT) }
    }

    // ---- bearing map layer (docs/btrx/BEARING-LAYER-spec.md section 7) ----

    /**
     * Where a frame comes from, for the bearing layer: [BEARING_FROM_POD] the paired Drone
     * Pod's node (backlog included: the layer judges frames by window time),
     * [BEARING_FROM_DESK] the Desk Pod itself (its own HEALTH), else [BEARING_FROM_OTHER].
     */
    @Synchronized
    fun bearingOrigin(frame: P.Frame, meta: BtrxClient.RadioMeta): Int {
        val local = localNode
        if (local != null && meta.fromNode == local) return BEARING_FROM_DESK
        val paired = pairedPod ?: return BEARING_FROM_OTHER
        if (meta.fromNode != paired.node) return BEARING_FROM_OTHER
        return if (frame.podId == 0L || frame.podId == paired.podId) BEARING_FROM_POD else BEARING_FROM_OTHER
    }

    /**
     * STOP (0x41) to the paired Drone Pod's node on the pod channel, the same path as STEER_MUTE.
     * False when that node cannot be addressed.
     */
    fun sendOtaStarboardStop(): Boolean {
        val sends = synchronized(this) {
            val pod = pairedPod ?: return false
            if (sender?.isReady != true) return false
            enqueue(pod.node, channel0 = false) { seq -> P.stopFrame(seq, pod.podId, 1, 0, 0) }
            takeOutbox()
        }
        deliver(sends)
        return true
    }

    /**
     * START (0x40) to the paired Drone Pod's node on the pod channel, mirroring [sendOtaStarboardStop].
     * Sent after OTA when starboard was stopped and did not reboot (e.g. port-only update or cancel/fail).
     */
    fun sendOtaStarboardStart(): Boolean {
        val sends = synchronized(this) {
            val pod = pairedPod ?: return false
            if (sender?.isReady != true) return false
            enqueue(pod.node, channel0 = false) { seq -> P.startFrame(seq, pod.podId, 1, 0, 0) }
            takeOutbox()
        }
        deliver(sends)
        return true
    }

    /**
     * If the Drone Pod last reported NOT_SCANNING, send START (0x40) so Scan resumes reports.
     */
    fun resumePodScanningIfStopped(): Boolean {
        val sends = synchronized(this) {
            if (podScanMode != BtrxScanMode.NOT_SCANNING) return false
            val pod = pairedPod ?: return false
            if (sender?.isReady != true) return false
            enqueue(pod.node, channel0 = false) { seq -> P.startFrame(seq, pod.podId, 1, 0, 0) }
            takeOutbox()
        }
        deliver(sends)
        return true
    }

    /** STOP to the Desk Pod's own node on channel 0. False when the Desk Pod node is unknown. */
    fun sendOtaDeskStop(): Boolean {
        val sends = synchronized(this) {
            val local = localNode ?: return false
            if (sender?.isReady != true) return false
            enqueue(local, channel0 = true) { seq -> P.stopFrame(seq, 0, 1, 0, 0) }
            takeOutbox()
        }
        deliver(sends)
        return true
    }

    /**
     * DFU_REQ. Targets 1 and 2 go to starboard's node on the pod channel. Target 3 goes to the
     * Desk Pod's own node on channel 0.
     */
    fun sendOtaDfu(target: Int, op: Int, token: Long): Boolean {
        val sends = synchronized(this) {
            if (sender?.isReady != true) return false
            if (target == P.DFU_T_DESK) {
                val local = localNode ?: return false
                enqueue(local, channel0 = true) { seq -> P.dfuReqFrame(seq, 0, target, op, token) }
            } else {
                val pod = pairedPod ?: return false
                enqueue(pod.node, channel0 = false) { seq -> P.dfuReqFrame(seq, pod.podId, target, op, token) }
            }
            takeOutbox()
        }
        deliver(sends)
        return true
    }

    /** TIME_PING to the paired Drone Pod (spec 3.2). False with no paired pod or no ready link. */
    fun sendTimePing(pingSeq: Int, t1Ms: Long): Boolean {
        val sends = synchronized(this) {
            val pod = pairedPod ?: return false
            if (sender?.isReady != true) return false
            enqueue(pod.node, channel0 = false) { seq -> P.timePingFrame(seq, pod.podId, pingSeq, t1Ms) }
            takeOutbox()
        }
        deliver(sends)
        return true
    }

    /** DESK_PAIR open to the Desk Pod's own node. Pair drone pod and Re-pair both use this. */
    private fun queueDeskPairOpen(local: Long) {
        enqueue(local, channel0 = true) { seq -> P.deskPairOpenFrame(seq) }
    }

    private fun noPairAckMessage(): String =
        "No PAIR_ACK from the Drone Pod within ${ACK_TIMEOUT_MS / 1000} s. Try Pair drone pod again."

    /** One queued frame. [channel0] forces channel 0 (PAIR_CONFIRM, the Desk Pod, broadcast). */
    private class Outgoing(val to: Long, val channel0: Boolean, val build: (Int) -> ByteArray)

    private fun enqueue(to: Long, channel0: Boolean, build: (Int) -> ByteArray) {
        outbox += Outgoing(to, channel0, build)
    }

    /**
     * Channel for [item]. A frame to the Desk Pod or to broadcast is never looked up.
     * [Outgoing.channel0] keeps PAIR_CONFIRM on 0 even when that node is in [podChannels].
     * Anything else uses the table, or 0 when the node is absent (including a stored 0).
     */
    private fun sendChannel(item: Outgoing): Int = when {
        item.channel0 || item.to == localNode || item.to == MeshtasticSerial.BROADCAST -> 0
        else -> podChannels[item.to] ?: 0
    }

    private fun takeOutbox(): List<Outgoing> {
        if (outbox.isEmpty()) return emptyList()
        val out = ArrayList(outbox)
        outbox.clear()
        return out
    }

    private fun deliver(sends: List<Outgoing>) {
        if (sends.isEmpty()) return
        val s = synchronized(this) { sender } ?: return
        sends.forEach { item ->
            val ch = synchronized(this) { sendChannel(item) }
            s.sendFrame(item.to, item.build(s.nextSeq()), ch)
        }
    }

    /**
     * Replaces [podChannels] with this table's state 0 and 1 rows (the whole map, not a merge).
     * A pod seen in an earlier table (state 0 or 1) and absent here was unpaired at the Desk Pod,
     * including the first table after a reconnect. A pod never listed (a legacy key, or one just
     * committed by KEY_ACK) and one listed only as state 2 are not cleared. A user pairing in
     * progress is left alone. Then, if nothing is paired, adopt from this table.
     * A bad table never reaches here.
     */
    private fun onPodKeys(table: P.PodKeys) {
        val next = HashMap<Long, Int>()
        for (e in table.pods) {
            if (e.state == 0 || e.state == 1) next[e.node] = e.ch
        }
        // Every live POD_KEYS reply is authoritative, an empty table included: an empty table means
        // no Drone Pod is paired on this Desk Pod. Channel 0 stays usable for pairing only.
        livePodKeysApplied = true
        podKeysOnThisLink = true
        podChannels.clear()
        podChannels.putAll(next)
        if (pairing.step in ACTIVE_STEPS) return
        val paired = pairedPod
        if (paired != null && paired.node in next) {
            pairedSeenInTable = true
            pairedFromHealth = false
            pairedFromHint = false
        } else if (paired != null && pairedSeenInTable) {
            log.debug("pairing: Drone Pod ${BtrxClient.nodeName(paired.node)} left the Desk Pod key table; unpaired in this app")
            clearPairedPodLocked(userInitiated = false)
        } else if (paired != null && pairedFromHealth) {
            log.debug("pairing: POD_KEYS does not list Drone Pod ${BtrxClient.nodeName(paired.node)}; the confirmed-HEALTH match is not this Desk Pod's pairing")
            clearPairedPodLocked(userInitiated = false)
        } else if (paired != null && pairedFromHint) {
            log.debug("pairing: POD_KEYS does not list Drone Pod ${BtrxClient.nodeName(paired.node)}; the saved hint is not this Desk Pod's pairing")
            clearPairedPodLocked(userInitiated = false)
        }
        considerAdoption()
    }

    /**
     * A live frame from a pod node. Recorded even when [acceptsPodTraffic] will refuse it, so a
     * pod heard while another is paired can still be adopted after that one is dropped, and a
     * second confirmed HEALTH can show that the health fallback was ambiguous.
     */
    private fun observePodFrame(frame: P.Frame, meta: BtrxClient.RadioMeta) {
        if (frame.type == P.HEALTH) rememberPodHealthLocked(frame, meta)
        if (!meta.backlog && meta.fromNode != localNode) notePodHeard(frame, meta)
        // Backlog HEALTH still reaches [onPodTraffic], which records only a paired pod's build.
        if (acceptsPodTraffic(frame, meta) || (meta.backlog && frame.type == P.HEALTH)) onPodTraffic(frame, meta)
        considerAdoption()
        notePairedEvidenceLocked(frame, meta)
    }

    /** Last HEALTH build from this node in the current link session, backlog included. */
    private fun rememberPodHealthLocked(frame: P.Frame, meta: BtrxClient.RadioMeta) {
        val build = runCatching { P.parseHealth(frame.payload).buildHash }.getOrNull() ?: return
        lastPodHealthBuild[meta.fromNode] = build to meta.arrivalMs
        if (!meta.backlog) {
            runCatching { P.parseHealth(frame.payload) }.getOrNull()?.let {
                lastPodHealthReading[meta.fromNode] = HealthReading(meta.fromNode, meta.arrivalMs, meta.rxRssi, meta.rxSnr, it)
            }
        }
    }

    /**
     * Latest live HEALTH per pod node this link session, kept even while that pod is unpaired and
     * its frames are not shown. Applied to [lastHealth] only once the node becomes the paired pod,
     * so a freshly adopted or paired pod shows its status without waiting for its next HEALTH.
     */
    private val lastPodHealthReading = HashMap<Long, HealthReading>()

    private fun applyRememberedReadingLocked(node: Long) {
        if (lastHealth?.node == node) return
        lastPodHealthReading[node]?.let { lastHealth = it }
    }

    /**
     * The frame that adopted this pod is already past [onPodTraffic], which only records
     * build evidence once [pairedPod] is set. Recording it here covers that frame.
     * A backlog HEALTH from the adopted node is recorded too. A second note of the same
     * frame does not change the result.
     */
    private fun notePairedEvidenceLocked(frame: P.Frame, meta: BtrxClient.RadioMeta) {
        if (meta.backlog && frame.type != P.HEALTH) return
        val pod = pairedPod ?: return
        if (meta.fromNode != pod.node) return
        when (frame.type) {
            P.HEALTH -> runCatching { P.parseHealth(frame.payload) }.getOrNull()?.let {
                podBuild.onHealth(it.buildHash, meta.arrivalMs)
            }
            P.SRC_REPORT, P.NEW_SIGNAL -> podBuild.onSrcReportOrNewSignal(meta.arrivalMs)
            P.STEER, P.DETECT2, P.DETECT, P.GATTQ_GET, P.GATTQ_RES -> podBuild.onRetired(frame.type, meta.arrivalMs)
        }
    }

    private fun notePodHeard(frame: P.Frame, meta: BtrxClient.RadioMeta) {
        val prev = podHeard[meta.fromNode]
        val podId = if (frame.podId != 0L) frame.podId else prev?.podId ?: 0L
        podHeard[meta.fromNode] = HeardPod(meta.fromNode, meta.arrivalMs, podId)
        if (podKeysOnThisLink || frame.type != P.HEALTH || frame.podId == 0L) return
        val health = try {
            P.parseHealth(frame.payload)
        } catch (_: P.PayloadException) {
            return
        }
        if (health.confirmed == 1) confirmedHealth[meta.fromNode] = HeardPod(meta.fromNode, meta.arrivalMs, frame.podId)
    }

    /** Adopt only while idle, with nothing paired, on a READY link the user accepted. A new pod gets SCAN_CFG. */
    private fun considerAdoption() {
        if (pairedPod != null && !pairedFromHealth) return
        if (adoptionSuppressed || pairing.step in ACTIVE_STEPS) return
        // localNode == null: the frame is kept (confirmedHealth / podHeard) and adopted when
        // configuration finishes, or when setLink(READY) runs again after the node is known.
        if (link.phase != LinkPhase.READY || sender == null || localNode == null) return
        // Only the Desk Pod's POD_KEYS table (state 0/1) adopts a pod. A confirmed HEALTH on the
        // unpaired Channel 0, or a saved hint before the table, never adopts one.
        if (!podKeysOnThisLink || pairedPod != null) return
        adoptFromTable()
    }

    /** State 0 or 1, heard, non-zero pod_id. Most recently heard wins; a tie takes the lower node. */
    private fun adoptFromTable() {
        var best: HeardPod? = null
        for (node in podChannels.keys) {
            val heard = podHeard[node] ?: continue
            if (heard.podId == 0L) continue
            val chosen = best
            if (chosen == null || heard.lastHeardMs > chosen.lastHeardMs ||
                (heard.lastHeardMs == chosen.lastHeardMs && heard.node < chosen.node)
            ) best = heard
        }
        val pick = best ?: return
        adoptPod(pick.node, pick.podId, fromHealth = false)
    }

    /**
     * No POD_KEYS on this link: adopt when exactly one node has a confirmed HEALTH inside
     * [OTHER_POD_HEARD_MS]. Two or more is ambiguous, so a health-only adoption is dropped.
     */
    /** Read-only. dev_a and dev_b stay 0 unless the saved hint is this same node and pod id. */
    private fun adoptPod(node: Long, podId: Long, fromHealth: Boolean, fromHint: Boolean = false) {
        if (podId == 0L || pairedPod != null) return
        val hint = pairedHint
        val sameNode = hint != null && hint.node == node
        val devA = if (hint != null && hint.node == node && hint.podId == podId) hint.devA else 0L
        val devB = if (hint != null && hint.node == node && hint.podId == podId) hint.devB else 0L
        val pod = PairedPod(node, podId, devA, devB)
        steering.reset()
        imuCal.reset()
        clearMountEvidenceLocked()
        steerImuOk = null
        steerImuCal = null
        steerAtMs = null
        steerRecAgeMs = null
        steerAttGapMs = null
        steerRollX2 = null
        steerPitchX2 = null
        savedIgnores.clear()
        if (sameNode) savedIgnores += pairedHintIgnores
        resetPodBuildLocked()
        // The adopting frame may not be a HEALTH. Use the latest HEALTH already seen from this node.
        lastPodHealthBuild[node]?.let { (build, atMs) -> podBuild.onHealth(build, atMs) }
        pairedPod = pod
        applyRememberedReadingLocked(node)
        pairedAtMs = clock()
        pairedVia = localNode
        pairedFromHealth = fromHealth
        pairedFromHint = fromHint
        pairedSeenInTable = !fromHealth && !fromHint && node in podChannels
        pairedHint = pod
        pairedHintIgnores = savedIgnores.toList()
        otherPods.clear()
        podIdMismatches = 0
        lastMismatchPodId = null
        quietWatchSinceMs = clock()
        lastPairedHeardMs = podHeard[node]?.lastHeardMs ?: clock()
        val how = when {
            fromHealth -> "confirmed HEALTH"
            fromHint -> "saved hint"
            else -> "the Desk Pod key table"
        }
        log.debug("pairing: adopted Drone Pod ${BtrxClient.nodeName(node)} pod_id=%08x from $how".format(podId))
        if (sameNode) onSavedIgnores(savedIgnores.toList())
        notePodAdoptedLocked()
        onPaired(pod)
    }

    private fun trimDetects(now: Long) {
        while (detectTimes.isNotEmpty() && now - detectTimes.first() > DETECT_WINDOW_MS) detectTimes.removeFirst()
    }

    fun applySearcherIntents(
        adds: List<Int>,
        removes: List<Int>,
        nowMs: Long,
        mapping: (Int) -> BtrxSignalBook.Addr?,
    ) = synchronized(this) {
        for (id in removes) sessionIgnore.queueRemove(id, vo = true)
        for (id in adds) {
            val addr = mapping(id) ?: continue
            sessionIgnore.queueAdd(id, BtrxSessionIgnoreSync.Addr(addr.type, addr.mac), nowMs)
        }
    }

    fun queueSessionRemove(srcId: Int) = synchronized(this) { sessionIgnore.queueRemove(srcId, vo = true) }

    fun clearSessionIgnore() = synchronized(this) {
        sessionIgnore.queueClear()
    }

    private fun onSessionIgnoreAckLocked(frame: P.Frame) {
        val ack = runCatching { P.parseSessionIgnoreAck(frame.payload) }.getOrNull() ?: return
        sessionIgnore.onAck(ack, clock())
        sessionIgnore.takeLogs().forEach { log.debug(it) }
    }

    private fun flushSessionIgnoreLocked() {
        val now = clock()
        while (muteFramesWindow.isNotEmpty() && now - muteFramesWindow.first() >= 1_000L) muteFramesWindow.removeFirst()
        val frame = sessionIgnore.tick(now, muteFramesWindow.size) ?: return
        val pod = pairedPod ?: return
        if (!srcReportPodLocked() || !scanLinkReadyLocked()) return
        enqueue(pod.node, channel0 = false) { seq ->
            P.sessionIgnoreFrame(seq, pod.podId, frame.op, frame.batchSeq, frame.ttlMin, frame.ids)
        }
        muteFramesWindow.addLast(now)
        sessionIgnore.takeLogs().forEach { log.debug(it) }
    }

    companion object {
        const val BEARING_FROM_OTHER = 0
        const val BEARING_FROM_POD = 1
        const val BEARING_FROM_DESK = 2
        const val WINDOW_OPEN_WAIT_MS = 20_000L
        const val ACK_TIMEOUT_MS = 30_000L
        /** KEY_ACK status 0 must arrive within this long of the first PAIR_CONFIRM. */
        const val KEY_WAIT_MS = 60_000L
        const val MAX_CONFIRM_TRIES = 8
        const val DETECT_WINDOW_MS = 60_000L
        /** PAIR_REQ repeats every 2 s while the pod's own window is open. */
        const val POD_REQUEST_STALE_MS = 7_000L
        /** A stale candidate ends the flow this long after it was found, even with the window open. */
        const val POD_FOUND_MAX_MS = 120_000L
        /** No live frame from the paired pod for this long: the paired pod is quiet. */
        const val PAIRED_QUIET_MS = 120_000L
        /**
         * Another Drone Pod stays on the air this long after its last live frame.
         * Same window as [PAIRED_QUIET_MS]: HEALTH is about every 60 s, so a HEALTH-only pod
         * still counts, and the window matches the quiet threshold already shown.
         */
        const val OTHER_POD_HEARD_MS = 120_000L
        const val MISMATCH_LOG_EVERY = 50
        /** Re-pair: the Desk Pod answers DESK_PAIR at once; a manual tap also counts until then. */
        const val REPAIR_WINDOW_WAIT_MS = 30_000L
        const val FILTER_ACK_TIMEOUT_MS = 10_000L
        /** SCAN_CFG_ACK must arrive within this long. One retry, then a warning. */
        const val SCAN_ACK_TIMEOUT_MS = 10_000L
        /** Op 3 / 4 requests that may wait for FILTER_ACK at once (one per src_id). */
        const val MAX_PENDING_FILTERS = 4
        /** Saved ignore list (BTRX_FILTER_MAX) is 32, separate from the RAM mute table. */
        const val FILTER_LIST_MAX = 32
        const val REPAIR_KEPT = "The Drone Pod stays paired as it was."
        const val REPAIR_NOT_PAIRED = "No Drone Pod is paired. Use Pair drone pod."
        const val REPAIR_OPENING = "Opening the pairing windows on the Desk Pod and the Drone Pod…"
        const val OPENING_WINDOW = "Opening the Desk Pod's pairing window."
        const val WINDOW_NOT_OPEN = "The Desk Pod did not open its pairing window. Try again."
        const val WINDOW_CLOSED_EARLY = "The Desk Pod closed its pairing window before a Drone Pod asked to pair. Tap Pair drone pod, then nod the drone pod again."
        const val STALE_ENDED_MESSAGE = "The Drone Pod stopped asking to pair and its pairing window is over. Tap Pair drone pod and nod the drone pod twice again."
        const val STALE_MESSAGE = "The Drone Pod stopped asking to pair; its own pairing window has probably closed. Nod the drone pod twice again, then confirm."
        val ACTIVE_STEPS = setOf(PairStep.OPEN_WINDOW, PairStep.WAIT_NOD, PairStep.POD_FOUND, PairStep.CONFIRMING, PairStep.WAIT_KEY)
    }
}
