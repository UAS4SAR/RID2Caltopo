import Combine
@preconcurrency import CoreBluetooth
import Foundation
import R2CCore

/// Writes btrx log lines to the app's diagnostic log (AppleLog installs the writer).
final class BtrxAppleLogger: BtrxLogger, @unchecked Sendable {
    init() {
        BtrxYawLog.sink = { message in
            OperationalBridgePacketLog.write?("DEBUG", "Btrx", message)
        }
    }
    func info(_ message: String) { OperationalBridgePacketLog.write?("INFO", "Btrx", message) }
    func warn(_ message: String) { OperationalBridgePacketLog.write?("WARN", "Btrx", message) }
    func debug(_ message: String) { OperationalBridgePacketLog.write?("DEBUG", "Btrx", message) }
}

/// The btrx Desk Pod over Bluetooth on the iPad: the Meshtastic phone API service, one
/// GATT operation at a time, FromRadio drained until empty after want_config and each
/// FromNum notification, reconnect backoff 2-30 s. Same behaviour, timeouts and
/// messages as Android's BtrxBleLink.kt + BtrxManager.kt. The iPad has no USB link, so
/// there is no USB/Bluetooth arbiter here.
///
/// The link never connects until the user chooses a Desk Pod this app session
/// (``BtrxDeskPodChoice``). The saved peripheral is only the last-used marker.
/// There is no CoreBluetooth state restoration: a restored central would reconnect
/// without a Yes. Do not add `CBCentralManagerOptionRestoreIdentifierKey`.
///
/// That Yes lasts for this process. Turning the in-app Bluetooth link off, the system
/// Bluetooth adapter off and on, or leaving the app stops or resumes the radio and does
/// not ask again. Forget Desk Pod, Look for Desk Pods, and No/None clear it.
///
/// A role-3 board with pairing held is a faulted Drone Pod (cable or IMU), not a new
/// Desk Pod. That link stays open. Only a role other than 3 is closed.
///
/// Everything (CoreBluetooth delegate, client, model) is confined to ``queue``; the
/// main actor only receives ``BtrxDeskPodModel/Snapshot`` values. Runs while the iPad is
/// locked through the `bluetooth-central` background mode. Nothing here makes a clue.
final class BtrxBleCentral: NSObject, @unchecked Sendable {
    typealias Model = BtrxDeskPodModel

    struct Events: Sendable {
        var snapshot: @Sendable (Model.Snapshot) -> Void
        var rememberPeripheral: @Sendable (UUID, String?) -> Void
        /// The Desk Pod saved before this session, so a faulted board can be un-saved.
        var rememberedPeripheral: @Sendable () -> UUID? = { nil }
        var rememberedName: @Sendable () -> String? = { nil }
        /// A role-3 board with pairing held is not a Desk Pod. If `id` was just saved,
        /// put the previous Desk Pod back, or forget it when there was none.
        var forgetFaultedPeripheral: @Sendable (UUID, UUID?, String?) -> Void = { _, _, _ in }
        var paired: @Sendable (Model.PairedPod) -> Void
        /// The Desk Pod dropped the paired pod. Clear the same UserDefaults keys Forget clears.
        var forgotten: @Sendable () -> Void = {}
        /// The saved-ignore src ids changed (build 0x0106; persisted with the paired pod).
        var savedIgnores: @Sendable ([Int]) -> Void = { _ in }
        /// Active Bluetooth scanning changed. Persisted by the center (`btrx.activeScan`).
        var onActiveScanChanged: @Sendable (Bool) -> Void = { _ in }
        /// Learned node number for this peripheral, if a session here has reached READY.
        var learnedNode: @Sendable (UUID) -> UInt32? = { _ in nil }
        /// Last READY contact, epoch ms, or nil when this tablet has never connected to it.
        var lastConnectedMs: @Sendable (UUID) -> Int64? = { _ in nil }
        /// READY, every 60 s while READY, and when that session ends. `node` is the learned node number.
        var noteDeskPodContact: @Sendable (UUID, UInt32?, Int64) -> Void = { _, _, _ in }
        /// Forget Desk Pod: drop the learned node and last-connected time for this peripheral.
        var forgetDeskPodContact: @Sendable (UUID) -> Void = { _ in }
    }

    private enum Op {
        case enableNotify
        case write([UInt8])
        case readFromRadio
    }

    static let scanSeconds: TimeInterval = 12
    static let scanGapSeconds: TimeInterval = 3
    static let scanRounds = 3
    static let directTries = 2
    static let connectTimeout: TimeInterval = 30
    /// While a patient connect waits: one Meshtastic-UUID scan this often. Same as Android.
    static let patientScanSeconds: TimeInterval = 60
    static let opTimeout: TimeInterval = 10
    /// First connection to a Desk Pod: iPadOS shows its PIN sheet when FromNum
    /// notifications are enabled (an encrypted write) and waits for the operator.
    static let pinEntryTimeout: TimeInterval = 90
    static let heartbeatSeconds: TimeInterval = 300
    static let summarySeconds: TimeInterval = 60

    private static let service = CBUUID(string: MeshtasticPhoneAPI.serviceUUID)
    private static let toRadioUUID = CBUUID(string: MeshtasticPhoneAPI.toRadioUUID)
    private static let fromRadioUUID = CBUUID(string: MeshtasticPhoneAPI.fromRadioUUID)
    private static let fromNumUUID = CBUUID(string: MeshtasticPhoneAPI.fromNumUUID)

    private let queue = DispatchQueue(label: "org.ncssar.rid2caltopo.apple.btrx-ble", qos: .userInitiated)
    private let log = BtrxAppleLogger()
    private let events: Events
    /// Main-actor sink for the pinpoint panel, picker rows, and bulk-mute line. BTRX queue calls it.
    var onPinpointUi: (@Sendable (BtrxPinpoint.View?, Bool, [BtrxPinpoint.PickerRow], Int, BtrxPinpoint.BulkMuteSummary) -> Void)?
    /// Snapshot-less Nearby rows. BTRX queue calls it, at most once a second while that panel is shown.
    var onNearbyRows: (@Sendable ([BtrxPinpoint.PickerRow], Int) -> Void)?
    private var model: Model!
    private var manager: CBCentralManager?

    private var enabled = false
    /// True while an update is using the Desk Pod radio. Connect attempts do not run.
    private var otaHold = false
    /// Last-used marker only. Never a connect target by itself. Not cleared by a dropout.
    private var remembered: UUID?
    /// The Desk Pod the user said Yes to this process. Nil at every launch. Not persisted.
    private var approved: UUID?
    /// Forget is clearing the saved contact; the session-end write must not put it back.
    private var suppressContact = false
    private var rejected = Set<UUID>()
    private var backoff = BtrxReconnectBackoff()
    private var directTriesUsed = 0
    /// Saved Desk Pod before this session's onReady, so a faulted board can be un-saved.
    private var savedIdBeforeSession: UUID?
    private var savedNameBeforeSession: String?
    private var capturedPriorRemember = false
    /// ROLE_REPORT role 3 with pairing held: do not save this board as the Desk Pod.
    private var faultedAppearingAsDesk = false
    /// A patient connect (no timeout) to the remembered Desk Pod is pending (Nov 16 field test:
    /// after a drop the Desk Pod stopped advertising for minutes). Same as Android.
    private var patient = false
    /// The running scan is a patient-wait scan (no status change, one round).
    private var patientScanning = false
    private var patientWork: DispatchWorkItem?
    private let poweredOffLock = NSLock()
    private var poweredOff = false
    private var scanRound = 0
    private var scanning = false
    private var found: [UUID: (CBPeripheral, Int)] = [:]
    private var foundNames: [UUID: String] = [:]
    private var detection = BtrxDeskPodDetection()
    /// Found or a connection started (true), or that session flag was cleared (false). BLE queue.
    var onDetection: (@Sendable (Bool) -> Void)?

    private var peripheral: CBPeripheral?
    /// Desk Pod node of the last completed configuration in this process (kept across link drops).
    private var lastConfiguredDeskNode: UInt32?
    private var toRadio: CBCharacteristic?
    private var fromRadio: CBCharacteristic?
    private var fromNum: CBCharacteristic?
    private var gattQueue: BtrxGattQueue<Op>?
    private var drain: BtrxFromRadioDrain?
    private var client: BtrxClient?
    private var handshakeWritten = false
    private var attMtu = 23
    private var sessionSerial = 0
    private var completedSessions = Set<UUID>()

    private var attemptWork: DispatchWorkItem?
    private var scanWork: DispatchWorkItem?
    private var connectWork: DispatchWorkItem?
    private var opWork: DispatchWorkItem?
    private var sessionTimers: [DispatchWorkItem] = []
    private var tickTimer: DispatchSourceTimer?
    /// The BTRX bearing layer (Developer Tools); confined to ``queue`` like the model.
    private(set) var bearing: BtrxBearingLayer!
    let searcher = BtrxSearcherRuntime()
    private var bearingTimer: DispatchSourceTimer?

    init(events: Events, paired: Model.PairedPod?, savedIgnores: [Int] = [], activeScan: Bool = true) {
        self.events = events
        super.init()
        let log = self.log
        if let line = BtrxListenSession.shared.beginLaunch() { log.debug(line) }
        let layer = BtrxBearingLayer(log: { log.debug($0) }, traceLog: { log.info($0) }, debugLog: { log.debug($0) })
        bearing = layer
        queue.sync {
            let m = Model(log: log, onPaired: { pod in
                layer.notePairedPod(node: pod.node, podId: pod.podId)
                events.paired(pod)
            }, onSavedIgnores: { ids in events.savedIgnores(ids) },
                          onForgotten: {
                layer.notePairedPod(node: 0, podId: 0)
                events.forgotten()
            }, activeScan: activeScan, onActiveScanChanged: { events.onActiveScanChanged($0) })
            model = m
            layer.muteContext = { [weak m, weak layer] in
                guard let m, let layer else { return BtrxRc476.MuteContext() }
                return BtrxRc476.MuteContext(userMutedSrc: m.podMuteHeld().kept,
                                             tempAudibleSrc: m.pinpointTempSrcIds(), pinpointSrc: layer.pinpoint.srcId)
            }
            layer.sendSignalAck = { [weak m] op, pairs in m?.sendSignalAck(op: op, pairs: pairs) ?? false }
            layer.onSrcSample = { [weak m] sample, report, arrival in m?.onSrcSample(sample, report, arrivalMs: arrival) }
            layer.onDeviceLink = { [weak m] op, srcId in m?.carryDeviceLink(op: op, srcId: srcId) }
            layer.onFingerprintLink = { [weak self] newId, oldId in self?.searcher.noteFingerprint(newId: newId, oldId: oldId) }
            layer.onSrcRemapped = { [weak self] srcId in
                self?.searcher.noteRemap(srcId)
                self?.model.queueSessionRemove(srcId)
            }
            layer.onGroundRssi = { [weak self] srcId, rssi in self?.searcher.noteGroundRssi(srcId: srcId, rssi: rssi) }
            BtrxSearcherHub.runtime = searcher
            BtrxSearcherHub.apply = { [weak self] features, deleted, full, now in
                self?.queue.async { self?.searcher.applyArtifactDelta(featuresByID: features, deleted: deleted, full: full, nowMs: now) }
            }
            BtrxSearcherHub.clear = { [weak self] in self?.queue.async { self?.searcher.clearContext() } }
            BtrxSearcherHub.setMapId = { [weak self] id in self?.queue.async { self?.searcher.mapId = id; self?.searcher.context.setMapId(id) } }
            if !BtrxSearcherHub.mapId.isEmpty {
                searcher.mapId = BtrxSearcherHub.mapId
                searcher.context.setMapId(BtrxSearcherHub.mapId)
            }
            layer.onFreshSrcId = { [weak m] srcId in m?.notePinpointFresh(srcId: srcId, rssiDbm: nil) }
            layer.onDevInfoResult = { [weak m] entries in m?.onQueryDetailsSignal(entries) }
            m.enginePicksTarget = true
            m.onOwnOp3 = { [weak layer] srcId in layer?.noteOwnOp3(srcId) }
            m.onOwnSaved = { [weak layer] srcId in
                guard let layer else { return }
                let sources = layer.currentSnapshot()?.sources ?? []
                if let s = sources.first(where: { $0.srcId == srcId }) { layer.answerOwnSuggestion(s, own: true) }
            }
            layer.onReportFed = { [weak self] view, lines in
                guard let self else { return }
                self.bearing.logPinpoint(lines)
                guard self.model.notePinpointReport() else { return }
                self.publishPinpoint(view: view, updateView: view != nil, rebuild: true, resort: false)
            }
            layer.onPublished = { [weak self] snap in
                guard let self else { return }
                let exempt = self.bearing.pinpoint.exemptSrc().first ?? 0
                BtrxIgnoreStore.shared.setPinpointExempt(exempt)
                self.model.setPinpointExempt(exempt)
                self.refreshQuiet(snap, rebase: false)
                let warnings = self.model.noteBearingMutes(self.bearing.podMuteSources(snap))
                self.bearing.setStatusNotices(warnings)
                if self.model.pinpointListsOpen {
                    let now = Int64(Date().timeIntervalSince1970 * 1000)
                    self.publishPinpoint(view: self.bearing.pinpoint.view(now), updateView: self.bearing.pinpoint.isOpen, rebuild: true, resort: false)
                } else if self.signalsPanelShown {
                    self.publishPinpoint(view: nil, updateView: false, rebuild: false, resort: false)
                }
                self.publish()
                let now = Int64(Date().timeIntervalSince1970 * 1000)
                self.searcher.noteSrcReport(nowMs: now)
                let scan = BtrxListenSession.shared.mode == .scan
                let result = self.searcher.onPublished(
                    snap: snap, nowMs: now, nowUs: snap.tUs, airborne: self.bearing.airborne, listenScan: scan,
                    pinpointSrcId: self.bearing.pinpoint.srcId, continuity: [],
                    rotation: CoreFlags.btrxSearcher
                        ? BtrxRc34.rotationLinks(snap.sources, nowUs: snap.tUs).filter(\.confirmed).map { ($0.newSrc, $0.oldSrc) }
                        : [],
                    droneLat: nil, droneLon: nil, podSync: self.model.sessionIgnore.podSync,
                    rays: { self.bearing.ellipseRays(srcId: $0) }, log: { self.log.debug($0) })
                self.model.applySearcherIntents(adds: result.pendingAdds, removes: result.pendingRemoves, nowMs: now) {
                    self.bearing.signalMapping($0)
                }
                let incident = BtrxIncidentScope.hasIncidentMap(self.searcher.mapId)
                let active = incident && self.searcher.btrxActive(layerRunning: true, airborne: self.bearing.airborne, listenScan: scan, nowMs: now)
                TrackerCoordinationWire.btrxActive = active
                let peers = 0
                let relayOn = BtrxIncidentScope.relayEnabled(mapId: self.searcher.mapId, localBtrxActive: active, onlinePeerBtrxCount: max(peers, BtrxSearcherHub.onlinePeerBtrxCount))
                if let digest = self.searcher.relay.maybeDigest(
                    nowMs: now, nowUs: snap.tUs, sources: snap.sources,
                    tiers: result.byKey.mapValues(\.tier),
                    excluded: { $0.ignored || $0.superseded || $0.srcId == 0 },
                    ownSrcIds: Array(self.bearing.ownSrcIds()), drone: self.bearing.steeringDesignator,
                    relayEnabled: relayOn, forceFull: false
                ) {
                    BtrxSearcherHub.sendDigest?(self.searcher.relay.encode(digest, mapId: self.searcher.mapId, zoneId: BtrxSearcherHub.zoneId))
                }
            }
            // The saved pod is a hint (ignores, dev ids). The Desk Pod's table adopts the live pod.
            m.restorePairedPod(paired, savedIgnoreIds: savedIgnores)
            m.setLink(Model.LinkStatus(kind: .none, phase: .off, detail: "Bluetooth link is off."))
            _ = BtrxIgnoreStore.shared
            if BtrxIgnoreStore.deletedStalePrefs { log.info("BTRX: deleted saved ignore prefs") }
            BtrxScanIgnoreClear.install { [weak self] appCount, _ in
                self?.queue.async { [weak self] in
                    guard let self else { return }
                    let snap = self.bearing.currentSnapshot()
                    let sources = snap.map { self.bearing.podMuteSources($0) } ?? []
                    self.model.clearPodMutesForScan(sources, appCount: appCount)
                    self.bearing.clearSessionHides()
                    self.bearing.resetForScan()
                    self.publishPinpoint(view: nil, updateView: true, rebuild: self.model.pinpointListsOpen, resort: false)
                    self.publish()
                }
            }
        }
        let timer = DispatchSource.makeTimerSource(queue: queue)
        timer.schedule(deadline: .now() + 1, repeating: 1)
        timer.setEventHandler { [weak self] in self?.tick() }
        timer.resume()
        tickTimer = timer
    }

    deinit { tickTimer?.cancel(); bearingTimer?.cancel() }

    // MARK: bearing map layer (docs/btrx/BEARING-LAYER-spec.md section 7)

    /// Turns the layer on or off on ``queue``; `done(false)` when it could not start.
    func setBearing(_ on: Bool, settings: BtrxBearingSettings, trace: Bool, steering: String?, liveStreams: Int,
                    onSnapshot: @escaping @Sendable (BtrxBearingSnapshot?) -> Void,
                    onStatus: @escaping @Sendable (BtrxBearingStatus?) -> Void,
                    done: @escaping @Sendable (Bool, String?) -> Void) {
        queue.async { [self] in
            if on {
                bearing.steeringDesignator = steering
                bearing.liveStreamCount = liveStreams
                bearing.onSnapshot = onSnapshot
                bearing.onStatus = onStatus
                guard bearing.start(settings: settings, trace: trace, linkUp: model.snapshot().link.phase == .ready) else {
                    done(false, bearing.lastError); return
                }
                BtrxBearingFeed.sink = bearing
                if bearingTimer == nil {
                    let t = DispatchSource.makeTimerSource(queue: queue)
                    let ms = BtrxBearingLayer.tickMs
                    t.schedule(deadline: .now() + .milliseconds(ms), repeating: .milliseconds(ms), leeway: .milliseconds(20))
                    t.setEventHandler { [weak self] in
                        guard let self else { return }
                        self.bearing.tick { seq, t1 in self.model.sendTimePing(pingSeq: seq, t1Ms: t1) }
                    }
                    t.resume()
                    bearingTimer = t
                }
                done(true, nil)
            } else {
                bearingTimer?.cancel()
                bearingTimer = nil
                BtrxBearingFeed.sink = nil
                bearing.stop()
                done(false, nil)
            }
        }
    }

    func setBearingFade(_ settings: BtrxBearingSettings) { queue.async { [self] in bearing.setFade(settings) } }
    func setBearingLinkConfirm(_ confirmS: Float) { queue.async { [self] in bearing.setLinkConfirm(confirmS) } }
    func setBearingSteering(_ id: String?, liveStreams: Int) {
        if bearing.steeringDesignator != id { log.debug("bearing: pose stream \(id ?? "none")") }
        bearing.steeringDesignator = id
        bearing.liveStreamCount = liveStreams
    }

    // The map chip's "No Drone Pod reports" (Ken, Nov 16): last live frame from the paired pod.
    private let frameClockLock = NSLock()
    private var lastDronePodReportUptimeNs: UInt64 = 0
    /// Seconds since the last Drone Pod report (`BtrxMapStatus.isDronePodReport`, any thread); nil = none yet.
    func secondsSinceDronePodReport() -> Double? {
        frameClockLock.lock(); defer { frameClockLock.unlock() }
        guard lastDronePodReportUptimeNs != 0 else { return nil }
        return Double(DispatchTime.now().uptimeNanoseconds &- lastDronePodReportUptimeNs) / 1e9
    }

    // MARK: actions (any thread)

    func setEnabled(_ on: Bool, remembered id: UUID?) {
        queue.async { [self] in
            remembered = id
            guard on != enabled else { return }
            enabled = on
            log.info("Desk Pod Bluetooth link turned \(on ? "on" : "off")")
            if on {
                backoff.reset()
                if manager == nil {
                    // Creating the manager shows the Bluetooth permission prompt the first time.
                    // No restore identifier: state restoration would connect without a Yes.
                    manager = CBCentralManager(delegate: self, queue: queue, options: [CBCentralManagerOptionShowPowerAlertKey: false])
                } else {
                    attempt()
                }
            } else {
                // The switch stops the radio only. The Yes stays for this process, so turning
                // it back on reconnects to that Desk Pod and does not scan-and-ask. Forget,
                // Look for Desk Pods, and No/None still clear it. Do not call resetDeskPodChoice.
                stop(reason: "turned off", phase: .off, detail: "Bluetooth link is off.")
            }
            publish()
        }
    }

    func forgetDeskPod() {
        queue.async { [self] in
            if let id = remembered { events.forgetDeskPodContact(id) }
            remembered = nil
            approved = nil
            rejected.removeAll()
            model.resetDeskPodChoice()
            log.info("Desk Pod forgotten; scanning so a Desk Pod can be chosen")
            if enabled {
                suppressContact = true
                stop(reason: "Desk Pod forgotten", phase: .scanning, detail: "")
                suppressContact = false
                enabled = true
                attempt()
            }
            publish()
        }
    }

    /// "Look for Desk Pods": drop the choice and any pending connect, then scan again.
    func lookForDeskPods() {
        queue.async { [self] in
            approved = nil
            rejected.removeAll()
            model.resetDeskPodChoice()
            model.noteLookForDeskPods()
            log.info("Look for Desk Pods")
            guard enabled else { publish(); return }
            attemptWork?.cancel(); attemptWork = nil
            stopScan()
            scanRound = 0
            directTriesUsed = 0
            closeSession("Look for Desk Pods")
            attempt()
            publish()
        }
    }

    func answerDeskPodChoice(_ answer: BtrxDeskPodChoice.Answer) {
        queue.async { [self] in
            switch answer {
            case .no:
                _ = model.answerDeskPodChoice(answer)
                approved = nil
                attemptWork?.cancel(); attemptWork = nil
                stopScan()
                if peripheral != nil || client != nil { closeSession("Desk Pod choice declined") }
                status(.declined, BtrxDeskPodChoice.declinedDetail)
            case .yes, .pick:
                guard let id = model.answerDeskPodChoice(answer), let uuid = UUID(uuidString: id) else { publish(); return }
                approved = uuid
                directTriesUsed = 0
                attemptWork?.cancel(); attemptWork = nil
                log.info("Desk Pod chosen \(id)")
                attempt()
            }
            publish()
        }
    }

    func forgetPairedPod() { queue.async { [self] in model.forgetPairedPod(); publish() } }
    func replacePairedPod() { queue.async { [self] in model.replacePairedPod(); publish() } }
    func startPairing() { queue.async { [self] in model.startPairing(); publish() } }
    func confirmPod() { queue.async { [self] in model.confirmPod(); publish() } }
    func repairDronePod() { queue.async { [self] in model.repairDronePod(); publish() } }
    func answerButtonConfirm(_ confirm: Bool) { queue.async { [self] in model.answerButtonConfirm(confirm); publish() } }
    func setButtonPanelAvailable(_ available: Bool) { queue.async { [self] in model.setButtonPanelAvailable(available); publish() } }
    func dismissIgnoreWarning() { queue.async { [self] in model.dismissIgnoreWarning(); publish() } }
    func dismissScanWarning() { queue.async { [self] in model.dismissScanWarning(); publish() } }
    func setActiveScan(_ on: Bool) { queue.async { [self] in model.setActiveScan(on); publish() } }
    func setSearcherFiltering(_ on: Bool) {
        queue.async { [self] in
            searcher.setEnabled(on)
            if !on { model.clearSessionIgnore() }
        }
    }
    func setShowSearchers(_ on: Bool) {
        queue.async { [self] in searcher.setShowSearchers(on) }
    }
    func sweepLaunchIcp() {
        queue.async { [self] in
            guard let snap = bearing.currentSnapshot() else { return }
            let now = Int64(Date().timeIntervalSince1970 * 1000)
            let sources = snap.sources.map { s in
                BtrxSearcherClassifier.SourceIn(
                    key: s.key, srcId: s.srcId, logicalId: s.logicalId, label: s.uiName, rgb: Int(s.rgb),
                    fingerprint: .init(companyId: s.companyId, make: s.make, modelKind: s.modelKind, model: s.model, addrType: s.addrType, devClass: s.devClass),
                    estimate: s.estimate, lastRssiDbm: s.lastRssiDbm, maxRssiDbm: s.maxRssiDbm,
                    lastHeardMs: now, firstHeardMs: now, effectiveReports: s.effectiveReports,
                    launch: s.launch, ignored: s.ignored, superseded: s.superseded, provisional: s.provisional,
                    muted: s.muted, ownSuspect: s.ownSuspect, ownCleared: s.ownCleared, linkState: s.linkState)
            }
            _ = searcher.classifier.sweepNow(.init(nowMs: now, sources: sources, context: searcher.context.snapshot(nowMs: now), airborne: bearing.airborne))
        }
    }
    func markSearcherSubject(_ src: BtrxBearingSource) {
        queue.async { [self] in
            searcher.setOverride(srcId: src.srcId, logicalId: src.logicalId, override: .subject)
            model.queueSessionRemove(src.srcId)
        }
    }
    func markSearcherTeam(_ src: BtrxBearingSource) {
        queue.async { [self] in
            searcher.setOverride(srcId: src.srcId, logicalId: src.logicalId, override: .team)
        }
    }
    func setReadDeviceInfo(_ on: Bool) { queue.async { [self] in model.setReadDeviceInfo(on); publish() } }
    func runQueryDetails(srcId: Int, done: @escaping @Sendable (String) -> Void) {
        queue.async { [self] in done(model.queryDetails(srcId: srcId)) }
    }
    func setQueryDetailsNotice(_ handler: @escaping @Sendable (String) -> Void) {
        queue.async { [self] in model.onQueryDetailsNotice = handler }
    }
    func setIncludePrivateAddresses(_ on: Bool) { queue.async { [self] in model.setIncludePrivateAddresses(on); publish() } }
    func ignoreSourceSaved(_ srcId: Int) { queue.async { [self] in model.ignoreSourceSaved(srcId); publish() } }
    func ignoreAllExcept(_ srcIds: [Int], keepId: String, localCount: Int) {
        queue.async { [self] in model.ignoreAllExcept(srcIds, keepId: keepId, localCount: localCount); publish() }
    }
    func restoreIgnoreAll() { queue.async { [self] in model.restoreIgnoreAll(); publish() } }
    /// Opens pinpoint for `srcId`, or for the snapshot source with `key` when `srcId` is 0.
    /// A muted source is unmuted first. BTRX queue.
    func openPinpoint(srcId: Int, key: UInt64) {
        queue.async { [self] in
            let snap = bearing.currentSnapshot()
            let sources = snap?.sources ?? []
            let byKey = key != 0 ? sources.first { $0.key == key } : nil
            let source = byKey ?? sources.first { srcId != 0 && $0.srcId == srcId }
            let id: Int = {
                if let source, source.srcId != 0 { return source.srcId }
                if srcId != 0 { return srcId }
                return 0
            }()
            guard id != 0 else { return }
            let held = model.podMuteHeld()
            let wasPod = held.kept.contains(id) || held.acked.contains(id)
            bearing.logPinpoint(bearing.pinpoint.open(id))
            let store = BtrxIgnoreStore.shared
            var cleared = false
            var ruleHit = false
            if let source {
                cleared = store.releaseSessionMute(srcId: source.srcId, logicalId: source.logicalId, key: source.key)
                if source.muted { bearing.setMuted([source.key], muted: false) }
                if let snap, source.key != snap.focusKey, !source.focusMatch {
                    let subject = BtrxIgnoreSubject(source: source, info: bearing.deviceInfoFor(source: source, sources: sources))
                    ruleHit = store.activeRules().contains { BtrxIgnoreMatch.matches(rule: $0, subject: subject) }
                }
            } else {
                cleared = store.releaseSessionMuteSrc(id)
            }
            store.setPinpointExempt(id)
            model.setPinpointExempt(id)
            model.armPinpointTemp(target: id)
            if let snap {
                refreshQuiet(snap, rebase: false)
                bearing.applySessionHides()
                let warnings = model.noteBearingMutes(bearing.podMuteSources(snap))
                bearing.setStatusNotices(warnings)
            } else {
                model.rebasePinpointExempt()
            }
            let pod = model.takePinpointRemove(id)
            if cleared || ruleHit || pod || wasPod { bearing.logPinpoint([BtrxPinpoint.unmuteLog(id, podSent: pod)]) }
            let rebuild = model.setPinpointPanelOpen(true)
            let now = Int64(Date().timeIntervalSince1970 * 1000)
            publishPinpoint(view: bearing.pinpoint.view(now), updateView: true, rebuild: rebuild, resort: false)
            publish()
        }
    }

    /// Closes the panel, stops the BBPIN line, and lets category rules mute the source again.
    func closePinpoint() {
        queue.async { [self] in
            bearing.logPinpoint(bearing.pinpoint.close())
            BtrxIgnoreStore.shared.clearPinpointExempt()
            model.setPinpointExempt(0)
            model.endPinpointTemp(BtrxPodMuteSync.reasonClosed)
            if let snap = bearing.currentSnapshot() {
                bearing.applySessionHides()
                let warnings = model.noteBearingMutes(bearing.podMuteSources(snap))
                bearing.setStatusNotices(warnings)
            } else {
                model.rebasePinpointExempt()
            }
            _ = model.setPinpointPanelOpen(false)
            publishPinpoint(view: nil, updateView: true, rebuild: model.pinpointListsOpen, resort: true)
            publishNearby(force: true)
            publish()
        }
    }

    /// Nearby Signals is on screen. The bulk-mute line is counted only then, and only when a rule is on.
    private var signalsPanelShown = false
    /// Snapshot-less Nearby list or its summary chip. Rows rebuild at most once a second.
    private var nearbyShown = false
    private let nearbyOrder = BtrxListOrder()
    private var nearbyToken = 0
    private var nearbyAtMs: Int64 = 0

    func setSignalsPanelShown(_ shown: Bool) {
        queue.async { [self] in
            signalsPanelShown = shown
            publishPinpoint(view: nil, updateView: false, rebuild: false, resort: false)
        }
    }

    /// Snapshot-less Nearby Signals is on screen. Builds the seen-signal rows once.
    /// `token` is that appearance. A later appearance's stop does not clear an older one's flag.
    func setNearbyPanelShown(_ shown: Bool, token: Int) {
        queue.async { [self] in
            if shown {
                nearbyToken = token
                nearbyShown = true
                publishNearby(force: true)
            } else if nearbyToken == token {
                nearbyShown = false
                nearbyOrder.reset()
            }
        }
    }

    /// Refresh on the snapshot-less list. No-op while that list is not shown.
    func refreshNearbyRows() {
        queue.async { [self] in publishNearby(force: true) }
    }

    /// One-second tick. Skipped when the last build was under a second ago.
    func tickNearbyRows() {
        queue.async { [self] in publishNearby(force: false) }
    }

    private func publishNearby(force: Bool) {
        guard nearbyShown else { return }
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        if !force && now - nearbyAtMs < 1_000 { return }
        nearbyAtMs = now
        let held = model.podMuteHeld()
        let ranked = BtrxPinpoint.rowsWithoutBearing(
            seen: bearing.seenSignals(),
            podMuted: held.kept.union(held.acked).subtracting(model.pinpointTempSrcIds()),
            sessionSrc: BtrxIgnoreStore.shared.sessionSrcIds(),
            wallMs: now)
        let ids = ranked.map(\.key)
        if force || !nearbyOrder.frozen { nearbyOrder.refresh(ids) } else { nearbyOrder.update(ids) }
        let byKey = Dictionary(ranked.map { ($0.key, $0) }, uniquingKeysWith: { a, _ in a })
        onNearbyRows?(nearbyOrder.frozenIds.compactMap { byKey[$0] }, nearbyOrder.heldNewCount)
    }

    /// New process. Drops display state. Paired pod, saved keys, and preferences stay.
    func beginSession() {
        queue.async { [self] in
            _ = BtrxIgnoreStore.shared.clearAllForScan()
            nearbyOrder.reset()
            model.endPinpointTemp(BtrxPodMuteSync.reasonReset)
            bearing.clearDisplayedSession()
            publishPinpoint(view: nil, updateView: true, rebuild: false, resort: false)
        }
    }

    func setPinpointPickerOpen(_ open: Bool) {
        queue.async { [self] in
            let build = model.setPinpointPickerOpen(open)
            publishPinpoint(view: nil, updateView: false, rebuild: build, resort: true)
        }
    }

    func setMuteMenuOpen(_ open: Bool) {
        queue.async { [self] in
            let build = model.setMuteMenuOpen(open)
            if build { publishPinpoint(view: nil, updateView: false, rebuild: true, resort: false) }
        }
    }

    func refreshPinpointPicker() {
        queue.async { [self] in
            guard model.notePinpointRefresh() else { return }
            publishPinpoint(view: nil, updateView: false, rebuild: true, resort: true)
        }
    }

    private func publishPinpoint(view: BtrxPinpoint.View?, updateView: Bool, rebuild: Bool, resort: Bool) {
        if rebuild {
            model.storePinpointRanked(rankPickerRows(), resort: resort)
        }
        let bulk = signalsPanelShown ? signalsBulkNow() : .empty
        onPinpointUi?(view, updateView, model.pinpointPickerRows, model.pinpointPendingNew, bulk)
    }

    /// Bearing snapshot unioned with signal, name, and pod-mute src ids. Called only while a list surface is open.
    private func rankPickerRows() -> [BtrxPinpoint.PickerRow] {
        let snap = bearing.currentSnapshot()
        let store = BtrxIgnoreStore.shared
        let exempt = bearing.pinpoint.exemptSrc()
        let rules = store.activeRules()
        let focus = snap?.focusKey ?? 0
        let sources = snap?.sources ?? []
        var byKey: [UInt64: BtrxIgnoreSubject] = [:]
        for s in sources {
            var subject = BtrxIgnoreSubject(source: s, info: bearing.deviceInfoFor(source: s, sources: sources))
            subject.focus = s.focusMatch || s.key == focus
            byKey[s.key] = subject
        }
        let nowUs = snap?.tUs ?? 0
        let held = model.podMuteHeld()
        let podMuted = held.kept.union(held.acked).subtracting(model.pinpointTempSrcIds())
        let bearingRows = sources.map { s -> BtrxPinpoint.RankSource in
            let info = bearing.deviceInfoFor(source: s, sources: sources)
            let subject = byKey[s.key]
            let rule = subject.map { sub in rules.contains { BtrxIgnoreMatch.matches(rule: $0, subject: sub) } } ?? false
            let focused = s.focusMatch || s.key == focus
            let exempted = s.srcId != 0 && exempt.contains(s.srcId)
            let session = subject.map { store.sessionMatches($0) } ?? false
            return BtrxPinpoint.RankSource(
                key: s.key, srcId: s.srcId, uiName: s.uiName, shortId: s.shortID, className: s.className,
                maker: s.maker ?? s.makeName, deviceInfoLine: BtrxPinpoint.deviceInfoLine(info),
                lastRssiDbm: s.lastRssiDbm, maxRssiDbm: s.maxRssiDbm,
                rssiPortDbm: info?.rssiPortDbm, rssiStbdDbm: info?.rssiStbdDbm,
                lastHeardUs: s.lastHeardUs, reportsInWindow: s.reportsInWindow,
                muted: s.muted || session || (rule && !focused && !exempted) || (s.srcId != 0 && podMuted.contains(s.srcId)),
                focused: focused, own: s.ownSuspect,
                fresh: snap != nil && BtrxStaleness.isNew(s, nowUs: nowUs),
                launch: s.launch)
        }
        let wall = Int64(Date().timeIntervalSince1970 * 1000)
        let merged = BtrxPinpoint.withOutside(bearingRows, seen: bearing.seenSignals(), podMuted: podMuted,
                                             sessionSrc: store.sessionSrcIds(), wallMs: wall)
        return BtrxPinpoint.rank(merged, nowUs: nowUs)
    }

    /// Category-rule line for Nearby Signals. Empty when no rule is on. Not called from a closed panel.
    private func signalsBulkNow() -> BtrxPinpoint.BulkMuteSummary {
        let snap = bearing.currentSnapshot()
        let store = BtrxIgnoreStore.shared
        let rules = store.activeRules()
        if rules.isEmpty || snap == nil { return .empty }
        let focus = snap?.focusKey ?? 0
        let sources = snap?.sources ?? []
        let subjects: [BtrxIgnoreSubject] = sources.map { s in
            var subject = BtrxIgnoreSubject(source: s, info: bearing.deviceInfoFor(source: s, sources: sources))
            subject.focus = s.focusMatch || s.key == focus
            return subject
        }
        let held = model.podMuteHeld()
        return BtrxPinpoint.bulkSummary(rulesOn: rules, subjects: subjects, focusKey: focus,
                                        exemptSrc: bearing.pinpoint.exemptSrc(), keptSrc: held.kept, ackedSrc: held.acked)
    }

    /// Session mutes just changed. Hide them and send the planner diff (STEER_MUTE op 1, MUTE_ACK).
    func syncSessionMutes() {
        queue.async { [self] in
            if let snap = bearing.currentSnapshot() {
                let warnings = model.noteBearingMutes(bearing.podMuteSources(snap))
                bearing.setStatusNotices(warnings)
                bearing.applySessionHides()
            }
            if model.pinpointListsOpen {
                publishPinpoint(view: nil, updateView: false, rebuild: true, resort: false)
            } else if signalsPanelShown {
                publishPinpoint(view: nil, updateView: false, rebuild: false, resort: false)
            }
            publish()
        }
    }
    func unignoreSourceSaved(_ srcId: Int) { queue.async { [self] in model.unignoreSourceSaved(srcId); publish() } }
    func cancelPairing() { queue.async { [self] in model.cancelPairing(); publish() } }
    func clearPairingResult() { queue.async { [self] in model.clearPairingResult(); publish() } }
    func muteSteeringSource() { queue.async { [self] in model.muteSteeringSource(); publish() } }
    func clearSteeringMutes() { queue.async { [self] in model.clearSteeringMutes(); publish() } }
    func setSteeringRollCorrection(_ on: Bool) { queue.async { [self] in model.setSteeringRollCorrection(on); publish() } }
    func startImuCal() { queue.async { [self] in model.startImuCal(); publish() } }
    func startImuCalStarboard() { queue.async { [self] in model.startImuCalStarboard(); publish() } }
    func checkImuCal() { queue.async { [self] in model.checkImuCal(); publish() } }
    func clearImuCal() { queue.async { [self] in model.clearImuCal(); publish() } }
    func cancelImuCal() { queue.async { [self] in model.cancelImuCal(); publish() } }
    func closeImuCalResult() { queue.async { [self] in model.closeImuCalResult(); publish() } }
    /// "Start compass session". Airframe tag omitted: this app has no airframe concept yet.
    func startImuCalCompass() { queue.async { [self] in model.startImuCalCompass(); publish() } }
    func endImuCalCompass(logTap: Bool = true) { queue.async { [self] in model.endImuCalCompass(logTap: logTap); publish() } }
    func logUiTap(_ id: String) { queue.async { [self] in model.logUiTap(id) } }
    func closeImuCalCompass() { queue.async { [self] in model.closeImuCalCompass(); publish() } }

    // MARK: connection

    private func status(_ phase: Model.LinkPhase, _ detail: String, _ name: String? = nil) {
        // Build 483: a phase change alone does not count as a Desk Pod seen.
        model.setLink(Model.LinkStatus(kind: phase == .off ? .none : .bluetooth, phase: phase, detail: detail,
                                       deviceName: name ?? peripheral?.name,
                                       failedAttempts: backoff.failures, lastFailure: backoff.lastFailure))
        publish()
    }

    /// Update mode owns the radio. Stops Desk Pod scans, direct connects, background connects
    /// and retries. An open app GATT stays up so the GO write and the RESTARTING ack can finish.
    /// `otaCloseDeskGatt` closes it after RESTARTING, or when the board is already in the bootloader.
    func otaHoldDeskLink() {
        queue.async { [weak self] in
            guard let self, !self.otaHold else { return }
            self.otaHold = true
            self.attemptWork?.cancel(); self.attemptWork = nil
            self.patientWork?.cancel(); self.patientWork = nil
            self.connectWork?.cancel(); self.connectWork = nil
            self.stopScan()
            if self.client == nil, self.peripheral != nil {
                self.closeSession("desk link hold dropped a pending connect")
            }
        }
    }

    /// Desk Pod reconnect may run again.
    func otaReleaseDeskLink() {
        queue.async { [weak self] in
            guard let self, self.otaHold else { return }
            self.otaHold = false
            if self.enabled { self.attempt() }
        }
    }

    /// Close the app GATT if the reboot has not dropped it yet.
    func otaCloseDeskGatt() {
        queue.async { [weak self] in
            guard let self else { return }
            if self.peripheral != nil || self.client != nil { self.closeSession("desk link closed before update") }
        }
    }

    private func attempt() {
        attemptWork?.cancel(); attemptWork = nil
        guard !otaHold else { return }
        guard enabled, peripheral == nil, !scanning, let manager else { return }
        switch manager.state {
        case .poweredOn: break
        case .unauthorized:
            status(.noPermission, "RID2Caltopo needs Bluetooth permission. Turn it on in Settings > RID2Caltopo.")
            return
        case .unsupported:
            status(.unavailable, "This iPad has no Bluetooth Low Energy.")
            return
        case .poweredOff:
            status(.unavailable, "Bluetooth is off.")
            return
        default:
            status(.unavailable, "Waiting for Bluetooth.")
            return
        }
        if approved == nil {
            switch model.deskPodChoiceNow() {
            case .asking:
                status(.awaitingChoice, BtrxDeskPodChoice.awaitingChoiceDetail)
                return
            case .declined:
                status(.declined, BtrxDeskPodChoice.declinedDetail)
                return
            case .notAsked, .approved:
                break
            }
            directTriesUsed = 0
            scan()
            return
        }
        let id = approved!
        if rejected.contains(id) {
            // Still only this Desk Pod. Never a different one.
            let why = backoff.lastFailure ?? "Not a Desk Pod."
            retryLater(.retryWait, why, failure: why)
            return
        }
        if let p = knownPeripheral(id) {
            if directTriesUsed < Self.directTries {
                directTriesUsed += 1
                connect(p, name: foundNames[id] ?? p.name)
            } else {
                // Direct tries used up: one pending connect, no timeout, until it connects or the link stops.
                log.debug("ble: \(Self.directTries) direct connects failed; patient connect to \(foundNames[id] ?? p.name ?? "the Desk Pod") "
                    + "pending until it advertises (scan every \(Int(Self.patientScanSeconds)) s)")
                connect(p, name: foundNames[id] ?? p.name, patientWait: true)
            }
            return
        }
        directTriesUsed = 0
        scan()
    }

    /// A peripheral already seen this session, or one the system can retrieve for a direct connect.
    private func knownPeripheral(_ id: UUID) -> CBPeripheral? {
        if let p = found[id]?.0 { return p }
        return manager?.retrievePeripherals(withIdentifiers: [id]).first
    }

    /// `patientRound`: one scan while a patient connect is pending; it keeps the CONNECTING
    /// status and the pending connect unless it finds a Desk Pod.
    private func scan(patientRound: Bool = false) {
        guard let manager else { return }
        found.removeAll()
        scanning = true
        patientScanning = patientRound
        manager.scanForPeripherals(withServices: [Self.service], options: nil)
        if patientRound {
            log.debug("ble: scanning for the Desk Pod while the patient connect waits")
        } else {
            scanRound += 1
            status(.scanning, "Looking for the Desk Pod (scan \(scanRound) of \(Self.scanRounds)).", nil)
        }
        let w = DispatchWorkItem { [weak self] in self?.finishScan() }
        scanWork = w
        queue.asyncAfter(deadline: .now() + Self.scanSeconds, execute: w)
    }

    private func stopScan() {
        scanWork?.cancel(); scanWork = nil
        guard scanning else { return }
        scanning = false
        manager?.stopScan()
    }

    private func finishScan() {
        guard scanning else { return }
        let wasPatient = patientScanning
        patientScanning = false
        stopScan()
        guard enabled, !otaHold else { return }
        if wasPatient {
            guard patient, let id = approved, let pick = found[id]?.0 else {
                if patient {
                    log.debug("ble: Desk Pod not advertising; the patient connect keeps waiting")
                    schedulePatientScan()
                }
                return
            }
            log.debug("ble: \(foundNames[pick.identifier] ?? "Desk Pod") advertising again; connecting directly")
            closeSession("patient connect replaced by a direct connect")
            connect(pick, name: foundNames[pick.identifier] ?? pick.name)
            return
        }
        if let id = approved {
            guard let pick = found[id]?.0 else {
                if scanRound < Self.scanRounds {
                    let w = DispatchWorkItem { [weak self] in self?.scan() }
                    scanWork = w
                    queue.asyncAfter(deadline: .now() + Self.scanGapSeconds, execute: w)
                } else {
                    scanRound = 0
                    retryLater(.retryWait, "The chosen Desk Pod was not found. Check that it is powered and nearby.")
                }
                return
            }
            scanRound = 0
            connect(pick, name: foundNames[pick.identifier] ?? pick.name)
            return
        }
        if found.isEmpty {
            if scanRound < Self.scanRounds {
                let w = DispatchWorkItem { [weak self] in self?.scan() }
                scanWork = w
                queue.asyncAfter(deadline: .now() + Self.scanGapSeconds, execute: w)
            } else {
                scanRound = 0
                retryLater(.retryWait, "No Desk Pod found. Check that it is powered and nearby.")
            }
            return
        }
        scanRound = 0
        let seen = found.map { id, pair in
            BtrxDeskPodChoice.Seen(address: id.uuidString, rssi: pair.1, advertisedName: foundNames[id],
                                   learnedNode: events.learnedNode(id), lastConnectedMs: events.lastConnectedMs(id))
        }
        model.offerDeskPodChoice(seen: seen, rememberedAddress: remembered?.uuidString)
        switch model.deskPodChoiceNow() {
        case .asking:
            log.info("ble: \(found.count) Desk Pod(s) found; waiting for a choice")
            status(.awaitingChoice, BtrxDeskPodChoice.awaitingChoiceDetail)
        case .declined:
            status(.declined, BtrxDeskPodChoice.declinedDetail)
        case .notAsked, .approved:
            status(.awaitingChoice, BtrxDeskPodChoice.awaitingChoiceDetail)
        }
    }

    /// `patientWait`: no timeout (an iOS connect stays pending until the peripheral
    /// advertises), with a scan every `patientScanSeconds`.
    private func connect(_ p: CBPeripheral, name: String?, patientWait: Bool = false) {
        guard !otaHold, let manager else { return }
        guard BtrxDeskPodChoice.mayConnect(approved: approved?.uuidString, address: p.identifier.uuidString) else {
            log.warn("ble: not connecting to \(p.identifier.uuidString); no Desk Pod was chosen")
            return
        }
        peripheral = p
        p.delegate = self
        handshakeWritten = false
        sessionSerial += 1
        status(.connecting, patientWait
               ? "Waiting for \(name ?? "the Desk Pod") to come back; it reconnects as soon as the Desk Pod advertises."
               : "Connecting to \(name ?? "the Desk Pod").", name)
        manager.connect(p, options: nil)
        if patientWait {
            patient = true
            schedulePatientScan()
            return
        }
        let serial = sessionSerial
        let w = DispatchWorkItem { [weak self] in
            guard let self, self.sessionSerial == serial else { return }
            self.sessionLost("no connection after \(Int(Self.connectTimeout)) s")
        }
        connectWork = w
        queue.asyncAfter(deadline: .now() + Self.connectTimeout, execute: w)
    }

    private func schedulePatientScan() {
        patientWork?.cancel()
        let w = DispatchWorkItem { [weak self] in
            guard let self, self.enabled, self.patient, self.client == nil, !self.scanning else { return }
            self.scan(patientRound: true)
        }
        patientWork = w
        queue.asyncAfter(deadline: .now() + Self.patientScanSeconds, execute: w)
    }

    /// The device's Bluetooth is turned off (any thread); for the map status chip.
    func bluetoothPoweredOff() -> Bool {
        poweredOffLock.lock(); defer { poweredOffLock.unlock() }
        return poweredOff
    }

    /// `failure`: short reason for the Desk Pod screen's "reconnecting" line (default: the detail).
    private func retryLater(_ phase: Model.LinkPhase, _ detail: String, failure: String? = nil) {
        guard enabled, !otaHold else { return }
        let delay = backoff.nextDelayMs(failure: failure ?? (detail.hasSuffix(".") ? String(detail.dropLast()) : detail))
        status(phase, "\(detail) Retrying in \(delay / 1000) s.")
        attemptWork?.cancel()
        let w = DispatchWorkItem { [weak self] in self?.attempt() }
        attemptWork = w
        queue.asyncAfter(deadline: .now() + .milliseconds(Int(delay)), execute: w)
    }

    private func onConnected(_ p: CBPeripheral) {
        connectWork?.cancel(); connectWork = nil
        patientWork?.cancel(); patientWork = nil
        if patient { log.debug("ble: patient connect succeeded") }
        patient = false
        log.info("ble: connected to \(p.name ?? "Desk Pod")")
        status(.configuring, "Connected; reading the Desk Pod's configuration.")
        let q = BtrxGattQueue<Op>(start: { [unowned self] in self.startOp($0) },
                                  onStartFailed: { [weak self] _ in
                                      guard let self else { return }
                                      // Leave the queue's call stack before tearing the session down.
                                      self.queue.async { [self] in self.sessionLost("iPadOS refused a Bluetooth operation") }
                                  })
        gattQueue = q
        drain = BtrxFromRadioDrain { q.enqueue(.readFromRadio) }
        p.discoverServices([Self.service])
        armOpTimeout("service discovery")
    }

    private func onCharacteristics(_ p: CBPeripheral, _ error: Error?) {
        opWork?.cancel(); opWork = nil
        let chars = p.services?.first { $0.uuid == Self.service }?.characteristics ?? []
        toRadio = chars.first { $0.uuid == Self.toRadioUUID }
        fromRadio = chars.first { $0.uuid == Self.fromRadioUUID }
        fromNum = chars.first { $0.uuid == Self.fromNumUUID }
        guard error == nil, toRadio != nil, fromRadio != nil, fromNum != nil else {
            sessionLost("the device does not offer the Meshtastic phone API (\(error?.localizedDescription ?? "characteristics missing"))")
            return
        }
        // The Desk Pod rejects long writes, so a ToRadio must fit one ATT write (MTU - 3).
        // iPadOS reports MTU - 3 as the without-response length.
        attMtu = p.maximumWriteValueLength(for: .withoutResponse) + 3
        log.info("ble: ATT MTU \(attMtu)")
        if attMtu < BtrxClient.minUsableMTU { log.warn("ERROR: ble: negotiated MTU \(attMtu) is below \(BtrxClient.minUsableMTU); btrx writes may not fit") }
        gattQueue?.enqueue(.enableNotify)
    }

    private func startClient() {
        let c = BtrxClient(send: { [weak self] bytes in self?.gattQueue?.enqueue(.write(bytes)) }, log: log, listener: self,
                           framing: .packet)
        client = c
        c.setAttMtu(attMtu)
        model.attach(c)
        c.start()
        let serial = sessionSerial
        schedule(Double(BtrxClient.rolePollMs) / 1000, serial) { [weak self] in self?.checkRole(c, retried: false) }
        scheduleRepeating(Self.heartbeatSeconds, serial) { [weak self] in self?.client?.sendHeartbeat() }
        scheduleRepeating(Self.summarySeconds, serial) { [weak self] in
            if let c = self?.client { self?.log.info("ble summary: \(c.summary())") }
        }
    }

    private func onReady() {
        backoff.reset()
        directTriesUsed = 0
        guard let p = peripheral else { return }
        completedSessions.insert(p.identifier)
        if faultedAppearingAsDesk {
            dropFaultedRemember()
            status(.ready, "Connected over Bluetooth.")
            return
        }
        if !capturedPriorRemember {
            savedIdBeforeSession = events.rememberedPeripheral()
            savedNameBeforeSession = events.rememberedName()
            capturedPriorRemember = true
        }
        remembered = p.identifier
        events.rememberPeripheral(p.identifier, p.name)
        status(.ready, "Connected over Bluetooth.")
        recordContactIfReady()
        let serial = sessionSerial
        scheduleRepeating(60, serial) { [weak self] in self?.recordContactIfReady() }
    }

    /// Writes the last-connected time (and the learned node, once known) for the live Desk Pod.
    private func recordContactIfReady() {
        guard !suppressContact, !faultedAppearingAsDesk else { return }
        guard model.snapshot().link.phase == .ready, let id = peripheral?.identifier else { return }
        events.noteDeskPodContact(id, model.snapshot().localNode, Self.nowMs())
    }

    private static func nowMs() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) }

    /// Do not keep a faulted Drone Pod (role 3, pairing held) as the saved Desk Pod.
    private func dropFaultedRemember() {
        guard let id = peripheral?.identifier else { return }
        let restore = savedIdBeforeSession.flatMap { $0 != id ? $0 : nil }
        let restoreName = restore != nil ? savedNameBeforeSession : nil
        if remembered == id { remembered = restore }
        events.forgetFaultedPeripheral(id, restore, restoreName)
        events.forgetDeskPodContact(id)
    }

    /// The ROLE_REPORT wait (timing in ``BtrxClient/roleCheck(retried:)``: from ROLE_GET, after the connect backlog).
    private func checkRole(_ c: BtrxClient, retried: Bool) {
        guard client === c else { return }
        let r = c.roleCheck(retried: retried)
        switch r.action {
        case .done: break
        case .wait:
            schedule(Double(r.delayMs) / 1000, sessionSerial) { [weak self] in self?.checkRole(c, retried: retried) }
        case .retry:
            log.warn("ble: no ROLE_REPORT from the Desk Pod within \(BtrxClient.roleTimeoutMs / 1000) s of ROLE_GET; asked again")
            schedule(Double(r.delayMs) / 1000, sessionSerial) { [weak self] in self?.checkRole(c, retried: true) }
        case .giveUp:
            log.warn("ble: no ROLE_REPORT from the Desk Pod after a retry; keeping the link open and decoding frames.")
        case .noConfig:
            log.warn("ble: no Meshtastic config_complete after \(BtrxClient.configTimeoutMs / 1000)s")
        }
    }

    // MARK: GATT operations

    private func startOp(_ op: Op) -> Bool {
        guard let p = peripheral, p.state == .connected else { return false }
        switch op {
        case .enableNotify:
            guard let c = fromNum else { return false }
            p.setNotifyValue(true, for: c)
            if firstSession(with: p) {
                // Until a session with this Desk Pod has completed, the PIN sheet may be up.
                status(.bonding, BtrxDeskPodText.enterPIN)
                armOpTimeout("enabling FromNum notifications (PIN entry)", seconds: Self.pinEntryTimeout)
            } else {
                armOpTimeout("enabling FromNum notifications")
            }
        case .write(let bytes):
            guard let c = toRadio else { return false }
            p.writeValue(Data(bytes), for: c, type: .withResponse)
            armOpTimeout("a ToRadio write")
        case .readFromRadio:
            guard let c = fromRadio else { return false }
            p.readValue(for: c)
            armOpTimeout("a FromRadio read")
        }
        return true
    }

    private func armOpTimeout(_ what: String, seconds: TimeInterval = BtrxBleCentral.opTimeout) {
        opWork?.cancel()
        let serial = sessionSerial
        let w = DispatchWorkItem { [weak self] in
            guard let self, self.sessionSerial == serial else { return }
            self.sessionLost("\(what) got no answer in \(Int(seconds)) s")
        }
        opWork = w
        queue.asyncAfter(deadline: .now() + seconds, execute: w)
    }

    /// True until a session with this peripheral reached READY (it is then remembered).
    private func firstSession(with p: CBPeripheral) -> Bool {
        !completedSessions.contains(p.identifier) && remembered != p.identifier
    }

    private func completeOp() {
        opWork?.cancel(); opWork = nil
        gattQueue?.complete()
    }

    private func authHint(_ error: Error, _ what: String) -> String {
        let ns = error as NSError
        if ns.domain == CBATTErrorDomain,
           ns.code == CBATTError.insufficientAuthentication.rawValue || ns.code == CBATTError.insufficientEncryption.rawValue {
            return "\(what): not paired. Enter the PIN printed on the Desk Pod (\(MeshtasticPhoneAPI.defaultPIN) by default); if it was re-flashed, forget it in iPad Settings > Bluetooth first"
        }
        if ns.domain == CBErrorDomain, ns.code == CBError.peerRemovedPairingInformation.rawValue {
            return "\(what): the Desk Pod lost its pairing. Forget it in iPad Settings > Bluetooth, then connect again"
        }
        return "\(what) (\(error.localizedDescription))"
    }

    // MARK: session end

    private func sessionLost(_ reason: String) {
        guard peripheral != nil || client != nil else { return }
        log.warn("ble: session ended: \(reason)")
        closeSession(reason)
        retryLater(.retryWait, "Bluetooth link lost: \(reason).", failure: reason)
    }

    private func closeSession(_ reason: String) {
        recordContactIfReady()
        opWork?.cancel(); opWork = nil
        connectWork?.cancel(); connectWork = nil
        patientWork?.cancel(); patientWork = nil
        patient = false
        if patientScanning { patientScanning = false; stopScan() }
        sessionTimers.forEach { $0.cancel() }
        sessionTimers.removeAll()
        gattQueue?.clear(); gattQueue = nil
        drain?.reset(); drain = nil
        sessionSerial += 1
        faultedAppearingAsDesk = false
        capturedPriorRemember = false
        savedIdBeforeSession = nil
        savedNameBeforeSession = nil
        if let c = client {
            log.info("ble close (\(reason)); \(c.summary())")
            c.close()
            model.detach(c, reason: reason)
        }
        client = nil
        if let p = peripheral { manager?.cancelPeripheralConnection(p) }
        peripheral = nil
        toRadio = nil; fromRadio = nil; fromNum = nil
    }

    /// Stops the radio. Does not clear the accepted Desk Pod.
    private func stop(reason: String, phase: Model.LinkPhase, detail: String) {
        enabled = false
        attemptWork?.cancel(); attemptWork = nil
        stopScan()
        scanRound = 0
        directTriesUsed = 0
        closeSession(reason)
        status(phase, detail, nil)
    }

    // MARK: timers and publishing

    private func schedule(_ seconds: TimeInterval, _ serial: Int, _ block: @escaping () -> Void) {
        let w = DispatchWorkItem { [weak self] in
            guard let self, self.sessionSerial == serial else { return }
            block()
        }
        sessionTimers.append(w)
        queue.asyncAfter(deadline: .now() + seconds, execute: w)
    }

    private func scheduleRepeating(_ seconds: TimeInterval, _ serial: Int, _ block: @escaping () -> Void) {
        schedule(seconds, serial) { [weak self] in
            block()
            self?.scheduleRepeating(seconds, serial, block)
        }
    }

    private var lastQuietKind: String?

    private func tick() {
        model.tick()
        noteQuietReason()
        refreshQuiet(bearing.currentSnapshot(), rebase: true)
        publish()
    }

    /// One debug line each time the watched source's quiet reason changes. No address.
    private func noteQuietReason() {
        let snap = bearing.currentSnapshot()
        let pod = model.snapshot()
        let reason: String?
        if let snap {
            let health = pod.dronePodHealth
            let conn = BtrxRc39Display.fromSnapshot(pod, reportsIgnored: BtrxListenSession.shared.mode == .ignore)
            reason = BtrxQuietReason.fromSnapshots(
                snap.sources, focusKey: snap.focusKey,
                nowMonoUs: bearing.nowUs(), nowWallMs: Int64(Date().timeIntervalSince1970 * 1000),
                lastPodFrameWallMs: pod.lastPairedHeardMs,
                healthAdvSum: health.map { $0.health.advPerSPort + $0.health.advPerSStbd },
                healthAtWallMs: health?.arrivalMs, othersIgnored: !bearing.ignoredByAll.isEmpty,
                deskConnected: conn.desk, droneConnected: conn.drone, reportsIgnored: conn.ignored)
        } else {
            reason = nil
        }
        let kind = reason.map { BtrxQuietReason.kind($0) }
        if kind == lastQuietKind { return }
        lastQuietKind = kind
        if let reason { log.debug("watched source quiet: \(reason)") }
    }

    /// Update flow: run on the link queue, where the model and the client live.
    func otaOnQueue(_ body: @escaping (BtrxDeskPodModel) -> Void) {
        queue.async { [self] in body(model) }
    }

    /// DFU_ACK and STOP's CTRL_ACK, already off the backlog. Invoked on the link queue.
    var onOtaWire: ((BtrxOtaWire) -> Void)?

    private func publish() {
        events.snapshot(model.snapshot())
        onPinpointTemp?(model.pinpointTempActive)
    }

    private func noteDeskPodDetected() {
        guard !detection.foundThisSession else { return }
        detection.noteDetected()
        onDetection?(true)
    }

    /// Link off or Desk Pod forgotten. The next find or connect sets the flag again.
    func forgetDetection() {
        queue.async { [self] in
            guard detection.foundThisSession else { return }
            detection.forget()
            onDetection?(false)
        }
    }

    /// The app left the foreground, or is being terminated. Ends Pinpoint's temporary mutes.
    func endPinpointTemp(_ reason: String) {
        queue.async { [self] in
            let open = bearing.pinpoint.isOpen || model.pinpointTempActive
            if !open && reason != BtrxPodMuteSync.reasonReset { return }
            if reason != BtrxPodMuteSync.reasonDisconnect {
                bearing.logPinpoint(bearing.pinpoint.close())
                BtrxIgnoreStore.shared.clearPinpointExempt()
                model.setPinpointExempt(0)
            }
            model.endPinpointTemp(reason)
            refreshQuiet(bearing.currentSnapshot(), rebase: false)
            if reason != BtrxPodMuteSync.reasonDisconnect {
                publishPinpoint(view: nil, updateView: true, rebuild: model.pinpointListsOpen, resort: true)
            }
            publishNearby(force: true)
            publish()
        }
    }

    var onPinpointTemp: ((Bool) -> Void)?
    var onTrackAlias: (([UInt64: UInt64]) -> Void)?

    /// Suggestion rows are gone. A carried track keeps its list place, and an open Pinpoint follows it.
    private func refreshQuiet(_ snap: BtrxBearingSnapshot?, rebase: Bool) {
        if let step = bearing.takeContinuity() {
            nearbyOrder.retarget(step.alias)
            model.retargetTrack(step.alias)
            onTrackAlias?(step.alias)
            for c in step.fresh where bearing.pinpoint.isOpen && c.oldSrc != 0 && bearing.pinpoint.srcId == c.oldSrc {
                model.armPinpointTemp(target: c.newSrc)
                bearing.logPinpoint(bearing.pinpoint.open(c.newSrc))
                let now = Int64(Date().timeIntervalSince1970 * 1000)
                publishPinpoint(view: bearing.pinpoint.view(now), updateView: true, rebuild: true, resort: false)
            }
        }
        if model.setRotateExempt([]) && rebase && model.pinpointTempActive { model.rebasePinpointExempt() }
    }
}

// MARK: - CBCentralManagerDelegate

extension BtrxBleCentral: CBCentralManagerDelegate {
    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        poweredOffLock.lock(); poweredOff = central.state == .poweredOff; poweredOffLock.unlock()
        // System Bluetooth off/on keeps the Yes. Do not clear `approved` here.
        if central.state == .poweredOn {
            attempt()
        } else {
            stopScan()
            if peripheral != nil { closeSession("Bluetooth state \(central.state.rawValue)") }
            attempt() // reports unavailable / permission
        }
    }

    func centralManager(_ central: CBCentralManager, didDiscover p: CBPeripheral, advertisementData: [String: Any], rssi: NSNumber) {
        guard scanning, !rejected.contains(p.identifier) else { return }
        let name = advertisementData[CBAdvertisementDataLocalNameKey] as? String ?? p.name
        // Debug level, as Android: the session log keeps debug lines.
        if found[p.identifier] == nil { log.debug("ble: found \(name ?? "unnamed") rssi=\(rssi.intValue)") }
        if BtrxDeskPodIdentity.scanResultIsDeskPod(id: p.identifier, name: name, knownIds: [approved, remembered, events.rememberedPeripheral()]) {
            noteDeskPodDetected()
        }
        found[p.identifier] = (p, rssi.intValue)
        if let name { foundNames[p.identifier] = name }
        if let id = approved, p.identifier == id { finishScan() }
    }

    func centralManager(_ central: CBCentralManager, didConnect p: CBPeripheral) {
        guard p === peripheral else { return }
        onConnected(p)
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect p: CBPeripheral, error: Error?) {
        guard p === peripheral else { return }
        sessionLost(error.map { authHint($0, "connection failed") } ?? "connection failed")
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral p: CBPeripheral, error: Error?) {
        guard p === peripheral else { return }
        sessionLost(error.map { authHint($0, "disconnected") } ?? "disconnected")
    }
}

// MARK: - CBPeripheralDelegate

extension BtrxBleCentral: CBPeripheralDelegate {
    func peripheral(_ p: CBPeripheral, didDiscoverServices error: Error?) {
        guard p === peripheral else { return }
        guard error == nil, let s = p.services?.first(where: { $0.uuid == Self.service }) else {
            opWork?.cancel(); opWork = nil
            sessionLost("the device does not offer the Meshtastic phone API (\(error?.localizedDescription ?? "service missing"))")
            return
        }
        p.discoverCharacteristics([Self.toRadioUUID, Self.fromRadioUUID, Self.fromNumUUID], for: s)
        armOpTimeout("characteristic discovery")
    }

    func peripheral(_ p: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        guard p === peripheral else { return }
        onCharacteristics(p, error)
    }

    func peripheral(_ p: CBPeripheral, didUpdateNotificationStateFor c: CBCharacteristic, error: Error?) {
        guard p === peripheral, c.uuid == Self.fromNumUUID else { return }
        completeOp()
        if let error { sessionLost(authHint(error, "FromNum notifications could not be enabled")); return }
        status(.configuring, "Connected; reading the Desk Pod's configuration.")
        startClient()
    }

    func peripheral(_ p: CBPeripheral, didWriteValueFor c: CBCharacteristic, error: Error?) {
        guard p === peripheral else { return }
        completeOp()
        if let error { sessionLost(authHint(error, "a ToRadio write failed")); return }
        if !handshakeWritten { handshakeWritten = true; drain?.kick() }
    }

    func peripheral(_ p: CBPeripheral, didUpdateValueFor c: CBCharacteristic, error: Error?) {
        guard p === peripheral else { return }
        if c.uuid == Self.fromNumUUID {
            if error == nil { drain?.kick() }
            return
        }
        guard c.uuid == Self.fromRadioUUID else { return }
        completeOp()
        guard let d = drain else { return }
        if let error {
            d.reset()
            sessionLost(authHint(error, "a FromRadio read failed"))
            return
        }
        let value = [UInt8](c.value ?? Data())
        _ = d.onRead(value)
        // Empty reads too: the first one after config_complete ends the connect backlog.
        client?.onFromRadio(value)
    }
}

// MARK: - BtrxClientListener

extension BtrxBleCentral: BtrxClientListener {
    func onConfigured(localNode: UInt32) {
        // Dec 22 2026: a reconnect to the same Desk Pod keeps the displayed BTRX state.
        let clearDisplay = BtrxDisplaySession.reconnectClearsDisplay(previousNode: lastConfiguredDeskNode, connectedNode: localNode)
        lastConfiguredDeskNode = localNode
        if clearDisplay { model.endPinpointTemp(BtrxPodMuteSync.reasonReset) }
        model.onConfigured(localNode: localNode)
        bearing.onConnected(clearDisplay: clearDisplay)
        publishPinpoint(view: nil, updateView: true, rebuild: false, resort: false)
        onPinpointTemp?(false)
        onReady()
    }

    func onLocalRoleReport(_ report: BtrxProtocol.RoleReport) {
        model.onLocalRoleReport(report)
        // Build 483: the connected node answered ROLE_REPORT role desk-pod: it is a BTRX Desk Pod.
        if BtrxDeskPodIdentity.confirmedByFrame(
            ready: model.snapshot().link.phase == .ready, fromConnectedNode: true, role: report.role,
            faultedDronePod: BtrxProtocol.isFaultedDronePodAppearingAsDesk(report)) {
            noteDeskPodDetected()
        }
        if BtrxProtocol.isFaultedDronePodAppearingAsDesk(report) {
            // Role 3 with pairing held: a faulted Drone Pod, not a new Desk Pod.
            // Keep the link. Do not reject it and do not remember it.
            faultedAppearingAsDesk = true
            dropFaultedRemember()
            publish()
            return
        }
        if report.role != BtrxProtocol.roleDeskPod {
            if let id = peripheral?.identifier { rejected.insert(id) }
            // Leave the client's call stack before tearing the session down.
            let reason = BtrxProtocol.notDeskPodReason(report)
            queue.async { [weak self] in self?.sessionLost(reason) }
        }
        publish()
    }

    func onFrame(_ frame: BtrxProtocol.Frame, meta: BtrxRadioMeta) {
        let origin = model.bearingOrigin(frame, meta: meta)
        if BtrxMapStatus.isDronePodReport(frameType: frame.type, backlog: meta.backlog, fromPairedPod: origin == Model.bearingFromPod) {
            frameClockLock.lock(); lastDronePodReportUptimeNs = DispatchTime.now().uptimeNanoseconds; frameClockLock.unlock()
        }
        model.onFrame(frame, meta: meta)
        if !meta.backlog {
            if frame.type == BtrxProtocol.DFU_ACK, let ack = try? BtrxProtocol.parseDfuAck(frame.payload) {
                onOtaWire?(.ack(ack))
            } else if frame.type == BtrxProtocol.CTRL_ACK, let ack = try? BtrxProtocol.parseCtrlAck(frame.payload),
                      ack.ackedType == BtrxProtocol.STOP {
                onOtaWire?(.stopAck)
            }
        }
        noteDeskPodConfirmed(frame, meta: meta)
        // STEER moves the overlay. An IMU_CAL_ACK refreshes readiness in the same publish,
        // so a Part A save is not stuck on the previous HEALTH until the 1 s tick.
        if !meta.backlog && (frame.type == BtrxProtocol.SRC_REPORT || frame.type == BtrxProtocol.IMU_CAL_ACK) { publish() }
        if bearing.isRunning,
           frame.type == BtrxProtocol.SRC_REPORT || frame.type == BtrxProtocol.NEW_SIGNAL
            || frame.type == BtrxProtocol.TIME_PONG || frame.type == BtrxProtocol.HEALTH {
            if origin != Model.bearingFromOther {
                bearing.onFrame(frame, meta: meta, fromPairedPod: origin == Model.bearingFromPod, fromDeskPod: origin == Model.bearingFromDesk)
            }
        }
    }

    /// Build 483: the connected node sent a BTRX HEALTH with role desk-pod. Only then does an unidentified scan result count.
    private func noteDeskPodConfirmed(_ frame: BtrxProtocol.Frame, meta: BtrxRadioMeta) {
        guard frame.type == BtrxProtocol.HEALTH, !detection.foundThisSession else { return }
        let snap = model.snapshot()
        let fromNode = snap.localNode != nil && meta.fromNode == snap.localNode
        let health = try? BtrxProtocol.parseHealth(frame.payload)
        // A role-3 HEALTH with pairing held is a faulted Drone Pod, not a Desk Pod.
        let faulted = health.map { $0.role == BtrxProtocol.roleDeskPod && $0.flags & BtrxProtocol.FLAG_PAIRING_HELD != 0 } ?? false
        if BtrxDeskPodIdentity.confirmedByFrame(ready: snap.link.phase == .ready, fromConnectedNode: fromNode, role: health?.role, faultedDronePod: faulted) {
            noteDeskPodDetected()
        }
    }

    func onVersionRefused(fromNode: UInt32, version: Int) {}

    func onPacketDropped(encrypted: Bool) { model.onPacketDropped(encrypted: encrypted) }
    func onDeskDeviceMetrics(_ metrics: MeshtasticPhoneAPI.DeviceMetrics, source: String) { model.onDeskDeviceMetrics(metrics, source: source) }
    func onConnectBacklogEnded() {
        model.onConnectBacklogEnded()
        bearing.finishBacklog()
    }
}

/// UserDefaults is safe to touch from the Bluetooth queue. This wrapper is what the
/// link's sendable callbacks capture, so a faulted board can be un-saved before the
/// next read of the saved Desk Pod.
private struct DeskPodMemory: @unchecked Sendable {
    let defaults: UserDefaults
    let keyPeripheral: String
    let keyName: String
    let keyLastConnected: String
    let keyNodes: String

    func id() -> UUID? { defaults.string(forKey: keyPeripheral).flatMap(UUID.init(uuidString:)) }
    func name() -> String? { defaults.string(forKey: keyName) }

    func learnedNode(_ id: UUID) -> UInt32? {
        let hex = BtrxDeskPodChoice.parseMap(defaults.string(forKey: keyNodes))[id.uuidString]
        return hex.flatMap(BtrxDeskPodChoice.nodeNumber)
    }

    func lastConnectedMs(_ id: UUID) -> Int64? {
        BtrxDeskPodChoice.parseEpochMs(defaults.string(forKey: keyLastConnected))[id.uuidString]
    }

    func noteContact(_ id: UUID, node: UInt32?, atMs: Int64) {
        var stamps = BtrxDeskPodChoice.parseEpochMs(defaults.string(forKey: keyLastConnected))
        stamps[id.uuidString] = atMs
        defaults.set(BtrxDeskPodChoice.serializeEpochMs(stamps), forKey: keyLastConnected)
        guard let node else { return }
        var nodes = BtrxDeskPodChoice.parseMap(defaults.string(forKey: keyNodes))
        nodes[id.uuidString] = String(format: "%08x", node)
        defaults.set(BtrxDeskPodChoice.serializeMap(nodes), forKey: keyNodes)
    }

    func forgetContact(_ id: UUID) {
        var stamps = BtrxDeskPodChoice.parseEpochMs(defaults.string(forKey: keyLastConnected))
        stamps = BtrxDeskPodChoice.forgetEpochMs(stamps, address: id.uuidString)
        defaults.set(BtrxDeskPodChoice.serializeEpochMs(stamps), forKey: keyLastConnected)
        var nodes = BtrxDeskPodChoice.parseMap(defaults.string(forKey: keyNodes))
        nodes.removeValue(forKey: id.uuidString)
        defaults.set(BtrxDeskPodChoice.serializeMap(nodes), forKey: keyNodes)
    }

    /// True when the saved Desk Pod changed.
    func remember(_ id: UUID, _ name: String?) -> Bool {
        let newPod = defaults.string(forKey: keyPeripheral) != id.uuidString
        defaults.set(id.uuidString, forKey: keyPeripheral)
        if let name { defaults.set(name, forKey: keyName) }
        return newPod
    }

    /// True when `id` was the saved Desk Pod and was replaced or cleared.
    func forgetFaulted(_ id: UUID, restore: UUID?, name: String?) -> Bool {
        guard defaults.string(forKey: keyPeripheral) == id.uuidString else { return false }
        if let restore {
            defaults.set(restore.uuidString, forKey: keyPeripheral)
            if let name { defaults.set(name, forKey: keyName) } else { defaults.removeObject(forKey: keyName) }
        } else {
            defaults.removeObject(forKey: keyPeripheral)
            defaults.removeObject(forKey: keyName)
        }
        return true
    }
}

/// Main-actor face of the Desk Pod link for SwiftUI: the published snapshot, the
/// opt-in Bluetooth toggle (default off) and the remembered Desk Pod and paired pod.
@MainActor
public final class BtrxDeskPodCenter: ObservableObject {
    public typealias Model = BtrxDeskPodModel

    @Published public private(set) var snapshot = Model.Snapshot()
    @Published public private(set) var bluetoothEnabled: Bool
    /// Where BTRX telemetry is drawn (Ken, Nov 23): the map's bearing layer or the stream's
    /// steering overlay, whichever window is primary (BtrxTelemetryRoute). Always shown while
    /// BTRX is enabled; there is no on/off (the old "Show steering overlay on the stream" and
    /// "Show bearing layer on map" switches are gone, and the saved overlay choice is dropped).
    /// Same as Android.
    @Published public private(set) var telemetryWindow: BtrxTelemetryWindow = .map
    @Published public private(set) var searcher = BtrxSearcherUiState()
    @Published public var searcherFiltering = true

    private static let keyEnabled = "btrx.desk_pod.ble_enabled"
    /// Old "Show steering overlay on the stream" choice; removed at launch (Nov 23).
    private static let keyOverlayShown = "btrx.steer_overlay_shown"
    private static let keyPeripheral = "btrx.desk_pod.peripheral"
    private static let keyName = "btrx.desk_pod.name"
    private static let keyLastConnected = "btrx.desk_pod.last_connected"
    private static let keyNodes = "btrx.desk_pod.learned_nodes"
    private static let keyPaired = "btrx.desk_pod.paired_pod"
    /// src ids the paired Drone Pod saved on its ignore list (build 0x0106). Same as Android.
    private static let keySavedIgnores = "btrx.desk_pod.paired_pod_saved_ignores"

    private let defaults: UserDefaults
    private var central: BtrxBleCentral!

    public init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        bluetoothEnabled = defaults.bool(forKey: Self.keyEnabled)
        if defaults.object(forKey: "btrx.searcher_filtering") != nil {
            searcherFiltering = defaults.bool(forKey: "btrx.searcher_filtering")
        }
        // Ken, Nov 23: no way to hide BTRX telemetry any more; drop the old saved choice.
        if let old = defaults.object(forKey: Self.keyOverlayShown) as? Bool {
            defaults.removeObject(forKey: Self.keyOverlayShown)
            OperationalBridgePacketLog.write?("INFO", "Btrx", "steering overlay: dropped the saved show/hide choice (\(old)); telemetry follows the primary window")
        }
        bearingSettings = (defaults.data(forKey: Self.keyBearingSettings).flatMap { try? JSONDecoder().decode(BtrxBearingSettings.self, from: $0) } ?? BtrxBearingSettings()).clamped()
        bearingLagTrace = defaults.bool(forKey: Self.keyBearingLagTrace)
        bearingDisplay = (defaults.data(forKey: Self.keyBearingDisplay).flatMap { try? JSONDecoder().decode(BtrxBearingDisplay.self, from: $0) } ?? BtrxBearingDisplay()).clamped()
        let paired = defaults.data(forKey: Self.keyPaired).flatMap { try? JSONDecoder().decode(Model.PairedPod.self, from: $0) }
        let memory = DeskPodMemory(defaults: defaults, keyPeripheral: Self.keyPeripheral, keyName: Self.keyName,
                                   keyLastConnected: Self.keyLastConnected, keyNodes: Self.keyNodes)
        let events = BtrxBleCentral.Events(
            snapshot: { [weak self] s in Task { @MainActor in self?.apply(s) } },
            rememberPeripheral: { [weak self] id, name in
                let newPod = memory.remember(id, name)
                if newPod { Task { @MainActor in self?.requestChipConnect() } }
            },
            rememberedPeripheral: { memory.id() },
            rememberedName: { memory.name() },
            forgetFaultedPeripheral: { id, restore, name in
                guard memory.forgetFaulted(id, restore: restore, name: name) else { return }
                if restore != nil {
                    OperationalBridgePacketLog.write?("INFO", "Btrx", "pairing held: not saving this board as the Desk Pod; restored the previous one")
                } else {
                    OperationalBridgePacketLog.write?("INFO", "Btrx", "pairing held: not saving this board as the Desk Pod")
                }
            },
            paired: { [weak self] pod in Task { @MainActor in self?.savePaired(pod) } },
            forgotten: { [weak self] in Task { @MainActor in self?.clearPairedStore() } },
            savedIgnores: { [weak self] ids in Task { @MainActor in self?.saveSavedIgnores(ids) } },
            onActiveScanChanged: { [weak self] on in Task { @MainActor in self?.defaults.set(on, forKey: BtrxScan.defaultsKey) } },
            learnedNode: { memory.learnedNode($0) },
            lastConnectedMs: { memory.lastConnectedMs($0) },
            noteDeskPodContact: { memory.noteContact($0, node: $1, atMs: $2) },
            forgetDeskPodContact: { memory.forgetContact($0) }
        )
        let savedIgnores = (defaults.array(forKey: Self.keySavedIgnores) as? [Int]) ?? []
        let activeScan = BtrxScan.readActiveScan(defaults)
        central = BtrxBleCentral(events: events, paired: paired, savedIgnores: savedIgnores, activeScan: activeScan)
        central.setQueryDetailsNotice { [weak self] text in
            Task { @MainActor in self?.queryDetailsNotice = text }
        }
        central.onDetection = { [weak self] found in
            Task { @MainActor in
                guard let self else { return }
                self.deskPodDetected = found
                self.updateFirmwareOffer()
                self.updateMapStatus()
            }
        }
        central.onPinpointTemp = { [weak self] on in
            Task { @MainActor in self?.pinpointOthersMuted = on }
        }
        central.onTrackAlias = { [weak self] alias in
            Task { @MainActor in self?.trackAlias = alias }
        }
        central.onPinpointUi = { [weak self] view, updateView, rows, pending, bulk in
            Task { @MainActor in
                guard let self else { return }
                if updateView { self.pinpoint = view }
                self.pickerRows = rows
                self.pinpointPendingNew = pending
                self.bulkMuteSummary = bulk
            }
        }
        central.onNearbyRows = { [weak self] rows, held in
            Task { @MainActor in
                self?.nearbyRows = rows
                self?.nearbyHeldNew = held
            }
        }
        central.setReadDeviceInfo(BtrxScan.readDeviceInfo(defaults))
        central.setIncludePrivateAddresses(BtrxScan.readIncludePrivate(defaults))
        ota.bind(central)
        central.onOtaWire = { [weak self] wire in
            Task { @MainActor in self?.ota.wire(wire) }
        }
    }

    /// Over-the-air pod firmware update. The sheet state lives here; the view observes it.
    public let ota = BtrxOtaSession()
    /// Desk Pod screen is covering the map. The map does not also present the update sheet.
    @Published public private(set) var deskPodCover = 0

    public func noteDeskPodCover(_ visible: Bool) {
        deskPodCover += visible ? 1 : -1
        if deskPodCover < 0 { deskPodCover = 0 }
    }

    /// Bundled `fwBuild`, once the manifest has been read. Nil until then.
    public var bundledFirmwareBuild: Int? { bundledFirmware }

    /// Firmware rows for the map strip, the Desk Pod screen, and the status sheet.
    /// Link READY and pairing accepted. Readiness fails do not hide them.
    public var firmwareRows: [BtrxFirmwareOffer.Row] {
        let ready = snapshot.link.phase == .ready && !snapshot.bluetoothPausedForUSB
        let accepted = BtrxReadinessStripGate.accepted(
            choiceApproved: BtrxReadinessStripGate.choiceApproved(choice: snapshot.deskPodChoice, linkKind: snapshot.link.kind),
            linkReady: BtrxReadinessStripGate.linkReady(phase: snapshot.link.phase))
        return BtrxFirmwareOffer.rows(linkReady: ready, pairingAccepted: accepted, portBuild: snapshot.portBuild,
                                      starboardBuild: snapshot.gateDroneBuild, deskBuild: snapshot.deskBuild,
                                      bundledBuild: bundledFirmware, readinessFailing: !snapshot.readiness.fails.isEmpty)
    }

    /// "BTRX: Active" / "BTRX: Inactive - <reason>" for the chip at the top of the map;
    /// nil (no chip) until BTRX is set up. Same as Android.
    @Published public private(set) var mapStatus: BtrxMapStatus.Status?
    /// A Desk Pod advertisement or connection this session. The readiness strip stays hidden until this is set.
    @Published public private(set) var deskPodDetected = false
    /// Desk Pod "update available" line while the link is READY and its build is older than the bundle.
    @Published public private(set) var firmwareOffer: String?
    /// Drone Pod "update available" line. Nil unless READY, paired, and the pod build is older than the bundle.
    @Published public private(set) var droneFirmwareOffer: String?
    private var chipSession = BtrxMapStatus.Session()
    private var bundledFirmware: Int?
    private var bundledLoadStarted = false
    private var lastBbota: String?
    private var stripGateShow: Bool?

    /// Map readiness strip: set up, detected this session, and pairing accepted or the link is up.
    public var readinessStripVisible: Bool { stripGate().show }

    /// Explicit link-on, connect or pair action: two minutes of "Connecting", then hide if no Desk Pod.
    private func requestChipConnect() {
        chipSession.request(now: ProcessInfo.processInfo.systemUptime)
        updateMapStatus()
        DispatchQueue.main.asyncAfter(deadline: .now() + BtrxMapStatus.connectingWindow + 1) { [weak self] in self?.updateMapStatus() }
    }

    private func forgetChipSession() {
        chipSession.forget()
        central.forgetDetection()
        updateMapStatus()
        noteStripGate()
    }

    private func apply(_ s: Model.Snapshot) {
        snapshot = s
        searcher = central.searcher.state
        ota.note(snapshot: s)
        updateMapStatus()
        ensureBundledFirmware()
        updateFirmwareOffer()
        noteStripGate()
    }

    private func ensureBundledFirmware() {
        if bundledLoadStarted { return }
        bundledLoadStarted = true
        DispatchQueue.global(qos: .utility).async { [weak self] in
            let build = Self.readBundledFirmware()
            Task { @MainActor in
                guard let self else { return }
                self.bundledFirmware = build
                self.updateFirmwareOffer()
            }
        }
    }

    /// The app bundle's `btrx-firmware/manifest.json`. Missing or unreadable: no notice.
    /// Nonisolated: one small file read on a background queue, not the main actor.
    nonisolated private static func readBundledFirmware() -> Int? {
        let named = Bundle.main.url(forResource: "manifest", withExtension: "json", subdirectory: "btrx-firmware")
        let nested = Bundle.main.resourceURL?.appendingPathComponent("btrx-firmware/manifest.json")
        guard let url = named ?? nested, let text = try? String(contentsOf: url, encoding: .utf8) else { return nil }
        return BtrxFirmwareOffer.bundledBuild(manifestJSON: text)
    }

    private func updateFirmwareOffer() {
        let ready = snapshot.link.phase == .ready && !snapshot.bluetoothPausedForUSB
        let desk = BtrxFirmwareOffer.notice(ready: ready, detected: deskPodDetected, deskBuild: snapshot.deskBuild, bundledBuild: bundledFirmware)
        let droneBuild = snapshot.gateDroneBuild
        let drone = BtrxFirmwareOffer.droneNotice(ready: ready, paired: snapshot.pairedPod != nil, droneBuild: droneBuild, bundledBuild: bundledFirmware)
        if firmwareOffer != desk { firmwareOffer = desk }
        if droneFirmwareOffer != drone { droneFirmwareOffer = drone }
        guard snapshot.deskBuild != nil || bundledFirmware != nil || droneBuild != nil else { return }
        let line = BtrxFirmwareOffer.logLine(drone: droneBuild, desk: snapshot.deskBuild, bundled: bundledFirmware, offer: desk != nil, droneOffer: drone != nil)
        guard line != lastBbota else { return }
        lastBbota = line
        OperationalBridgePacketLog.write?("DEBUG", "Btrx", line)
    }

    /// Strip and map chip stay hidden until the user accepts the Desk Pod, or the link is already up.
    private func stripGate() -> (setUp: Bool, detected: Bool, accepted: Bool, show: Bool) {
        let setUp = BtrxMapStatus.setUp(bluetoothLinkEnabled: bluetoothEnabled, deskPodRemembered: rememberedPeripheral != nil)
        let detected = deskPodDetected
        let choiceApproved = BtrxReadinessStripGate.choiceApproved(choice: snapshot.deskPodChoice, linkKind: snapshot.link.kind)
        let linkUp = BtrxReadinessStripGate.linkReady(phase: snapshot.link.phase)
        let accepted = BtrxReadinessStripGate.accepted(choiceApproved: choiceApproved, linkReady: linkUp)
        let show = BtrxReadinessStripGate.show(setUp: setUp, detected: detected, accepted: accepted)
        return (setUp, detected, accepted, show)
    }

    private func noteStripGate() {
        let gate = stripGate()
        guard gate.show != stripGateShow else { return }
        stripGateShow = gate.show
        OperationalBridgePacketLog.write?("DEBUG", "Btrx", "BBREADY strip gate setUp=\(gate.setUp ? 1 : 0) detected=\(gate.detected ? 1 : 0) accepted=\(gate.accepted ? 1 : 0) show=\(gate.show ? 1 : 0)")
    }

    private func updateMapStatus() {
        chipSession.observe(ready: snapshot.link.phase == .ready && !snapshot.bluetoothPausedForUSB)
        let setUp = BtrxMapStatus.setUp(bluetoothLinkEnabled: bluetoothEnabled, deskPodRemembered: rememberedPeripheral != nil)
        let next = BtrxMapStatus.status(setUp: setUp, link: snapshot.link, bluetoothOff: setUp && central.bluetoothPoweredOff(),
                                        pausedForUSB: snapshot.bluetoothPausedForUSB,
                                        dronePodReporting: BtrxMapStatus.dronePodReporting(secondsSinceReport: central.secondsSinceDronePodReport()),
                                        deskPodSilent: snapshot.deskSilent, deskPodNotice: snapshot.deskRestartNotice,
                                        linkEnabled: bluetoothEnabled, readyEarlier: chipSession.readyEarlier,
                                        requestedAt: chipSession.requestedAt, now: ProcessInfo.processInfo.systemUptime,
                                        deskPodPowerOk: snapshot.deskSilentPowerOk)
        let published = stripGate().show ? next : nil
        noteStripGate()
        guard published != mapStatus else { return }
        mapStatus = published
        OperationalBridgePacketLog.write?("DEBUG", "Btrx", "map status: \(published?.text ?? "hidden")")
    }

    /// The BTRX status chip: opens the Desk Pod view whatever the link state.
    public func openDeskPodScreenFromStatus() {
        OperationalBridgePacketLog.write?("DEBUG", "Btrx", "map status tap: Desk Pod view")
        deskPodScreenRequest += 1
    }

    /// Call once at launch; connects only when the operator turned Bluetooth on (and then
    /// turns the bearing layer on, Nov 23).
    /// Dec 22 2026: the UI `.task` can run again when the app returns to the front; only the
    /// first call in this process begins a new display session.
    public func start() {
        if BtrxDisplaySession.claimDeskPodStart() { central.beginSession() }
        if bluetoothEnabled { central.setEnabled(true, remembered: rememberedPeripheral) }
        if bluetoothEnabled { autoBearingOn("BTRX enabled at launch") }
    }

    public var rememberedPeripheral: UUID? { defaults.string(forKey: Self.keyPeripheral).flatMap(UUID.init(uuidString:)) }

    /// The live view reports its panes' on-screen areas (0 = not shown) on every layout change
    /// and divider drag; telemetry moves to the larger one, with BtrxTelemetryRoute.hysteresis.
    public func reportPaneAreas(mapArea: Double, streamArea: Double) {
        let next = BtrxTelemetryRoute.primary(mapArea: mapArea, streamArea: streamArea, previous: telemetryWindow)
        guard next != telemetryWindow else { return }
        telemetryWindow = next
        OperationalBridgePacketLog.write?("INFO", "Btrx", String(format: "BTRX telemetry now on the %@ (primary view; map area %.0f, stream area %.0f)",
                                                                  BtrxTelemetryRoute.windowName(next).lowercased(), mapArea, streamArea))
    }

    public func setBluetoothEnabled(_ on: Bool) {
        bluetoothEnabled = on
        defaults.set(on, forKey: Self.keyEnabled)
        central.setEnabled(on, remembered: rememberedPeripheral)
        if on { requestChipConnect() } else {
            forgetChipSession()
            ota.btrxStopped()
        }
        if on { autoBearingOn("Desk Pod Bluetooth link turned on") }
    }

    /// BTRX enabled, so the bearing layer goes on (unless it already is). Ken, Nov 23.
    private func autoBearingOn(_ reason: String) {
        guard BtrxBearingAutoOn.shouldTurnOn(btrxEnabled: true, bearingOn: bearingOn) else { return }
        OperationalBridgePacketLog.write?("INFO", "Btrx", "bearing layer on: \(reason)")
        setBearingOn(true)
    }

    public func forgetDeskPod() {
        defaults.removeObject(forKey: Self.keyPeripheral)
        defaults.removeObject(forKey: Self.keyName)
        central.forgetDeskPod()
        forgetChipSession()
    }

    public func forgetPairedPod() {
        defaults.removeObject(forKey: Self.keyPaired)
        defaults.removeObject(forKey: Self.keySavedIgnores)
        central.forgetPairedPod()
    }

    /// "Replace Drone Pod" after its confirmation: unpair the current pod here, then pair.
    public func replacePairedPod() {
        defaults.removeObject(forKey: Self.keyPaired)
        defaults.removeObject(forKey: Self.keySavedIgnores)
        requestChipConnect()
        central.replacePairedPod()
    }

    public func startPairing() { requestChipConnect(); central.startPairing() }
    /// Yes, No, or one row on the Desk Pod choice card.
    public func answerDeskPodChoice(_ answer: BtrxDeskPodChoice.Answer) { central.answerDeskPodChoice(answer) }
    /// Clears the choice and scans again. Shown when there is no READY session.
    public func lookForDeskPods() { central.lookForDeskPods() }
    public func confirmPod() { requestChipConnect(); central.confirmPod() }
    /// "Re-pair Drone Pod" after its confirmation: PAIR_OPEN plus the Desk Pod window (build 0x0106).
    public func repairDronePod() { requestChipConnect(); central.repairDronePod() }
    /// Desk Pod button panel (firmware 0x0108): Confirm / Cancel. Same as Android.
    public func answerButtonConfirm(_ confirm: Bool) { central.answerButtonConfirm(confirm) }
    /// The button panel can be seen (app active): keepalive and "shown" go out only then.
    public func setButtonPanelAvailable(_ available: Bool) { central.setButtonPanelAvailable(available) }
    /// "Own aircraft (saved)" / "Remove" on a source (STEER_MUTE op 3 / 4, build 0x0106).
    public func dismissIgnoreWarning() { central.dismissIgnoreWarning() }
    /// Dismiss the scanning-change notice. A notice is dismissed, not closed.
    public func dismissScanWarning() { central.dismissScanWarning() }
    /// Active Bluetooth scanning. Default on. Persisted under `btrx.activeScan`.
    public func setActiveScan(_ on: Bool) { central.setActiveScan(on) }
    public func setShowSearchers(_ on: Bool) { central.setShowSearchers(on) }
    public func sweepLaunchIcp() { central.sweepLaunchIcp() }
    public func markSearcherSubject(_ src: BtrxBearingSource) { central.markSearcherSubject(src) }
    public func markSearcherTeam(_ src: BtrxBearingSource) { central.markSearcherTeam(src) }
    public func setSearcherFiltering(_ on: Bool) {
        searcherFiltering = on
        defaults.set(on, forKey: "btrx.searcher_filtering")
        central.setSearcherFiltering(on)
    }
    /// Latest Query Details feedback (result or timeout). The map shows it in an alert.
    @Published public var queryDetailsNotice: String?

    /// Query Details for one source. Runs on the Bluetooth queue, never the main thread.
    /// `feedback` gets the immediate text (in flight, or why not) on the main actor.
    public func queryDetails(srcId: Int, feedback: @escaping @MainActor (String) -> Void) {
        central.runQueryDetails(srcId: srcId) { text in
            Task { @MainActor in feedback(text) }
        }
    }

    /// "Read device info". Default on. Persisted under `btrx_read_device_info`.
    public func setReadDeviceInfo(_ on: Bool) {
        defaults.set(on, forKey: BtrxScan.readDeviceInfoKey)
        central.setReadDeviceInfo(on)
    }
    /// "Include private addresses". Default off. Persisted under `btrx_include_private_addresses`.
    public func setIncludePrivateAddresses(_ on: Bool) {
        defaults.set(on, forKey: BtrxScan.includePrivateKey)
        central.setIncludePrivateAddresses(on)
    }
    public func ignoreSourceSaved(_ srcId: Int) { central.ignoreSourceSaved(srcId) }
    /// Own-aircraft suggestion answers, published so the banner closes at once (Nov 17).
    @Published public private(set) var ownAnswers = BtrxOwnAnswers()
    /// The own-aircraft suggestion answered: recorded in the layer (never shown again for this
    /// source); "Own aircraft" is ignored here at once and saved on the pod when it keeps a list.
    public func answerOwnSuggestion(_ src: BtrxBearingSource, own: Bool) {
        bearing.answerOwnSuggestion(src, own: own)
        ownAnswers = bearing.ownAnswers
        // Build 492: own aircraft is a reversible Mute; nothing is sent to the pod.
    }
    public func unignoreSourceSaved(_ srcId: Int) { central.unignoreSourceSaved(srcId) }
    /// Keys "Ignore all except this" ignored here, published so "Restore ignored" shows at once (Nov 17).
    @Published public private(set) var ignoredByAll: Set<UInt64> = []
    /// "Mute all except this": each other planned source is a session mute (in-memory row or session
    /// key, bearing hide, STEER_MUTE op 1). Not FILTER_LIST.
    public func ignoreAllExcept(_ plan: BtrxIgnoreAllPlan) {
        if let snap = bearing.currentSnapshot() {
            let sources = snap.sources
            for key in plan.localKeys {
                guard let source = sources.first(where: { $0.key == key }) else { continue }
                let info = bearing.deviceInfoFor(source: source, sources: sources)
                BtrxIgnoreStore.shared.muteSource(BtrxIgnoreSubject(source: source, info: info))
            }
        }
        ignoredByAll = []
        central.syncSessionMutes()
    }
    /// Mute… rule toggles. Sends the planner diff and, while a list surface or Nearby Signals is open, refreshes that line.
    public func syncSessionMutes() { central.syncSessionMutes() }
    /// No-op. Session mutes are not restored. The name stays so the map UI still compiles.
    public func restoreIgnoreAll() {
        bearing.restoreIgnoreAll()
        ignoredByAll = []
        central.restoreIgnoreAll()
    }
    public func cancelPairing() { central.cancelPairing() }
    public func clearPairingResult() { central.clearPairingResult() }
    /// Header "Pinpoint" shows ``pickerRows`` and does not open the panel.
    /// Selecting a row calls this: session mute cleared, category rules skip this src,
    /// STEER_MUTE MUTE_REMOVE when the pod holds it, then the panel opens.
    public func openPinpoint(srcId: Int) { central.openPinpoint(srcId: srcId, key: 0) }

    /// Same unmute rule as ``openPinpoint(srcId:)``, looked up by snapshot key.
    public func openPinpoint(key: UInt64) { central.openPinpoint(srcId: 0, key: key) }

    /// Picker row. `key` may be a bearing key or, for a src only in the other stores, that src id.
    /// A miss on the key still unmutes `srcId`.
    public func openPinpoint(key: UInt64, srcId: Int) { central.openPinpoint(srcId: srcId, key: key) }

    /// Row "Pinpoint this". Same as ``openPinpoint(key:)``.
    public func selectPinpoint(_ source: BtrxBearingSource) { openPinpoint(key: source.key) }

    /// Closes the panel, stops the BBPIN line, and lets category rules mute the source again.
    public func closePinpoint() { central.closePinpoint() }

    /// Background, termination, or a lost source closing the panel. Restores temporary mutes.
    public func endPinpointTemp(_ reason: String) { central.endPinpointTemp(reason) }

    /// Picker opened or closed. Opening ranks once. Reports while it stays open keep that order.
    public func setPinpointPickerOpen(_ open: Bool) { central.setPinpointPickerOpen(open) }

    /// Mute… menu. Opening builds the lists once.
    public func setMuteMenuOpen(_ open: Bool) { central.setMuteMenuOpen(open) }

    /// Re-rank. Does nothing while the picker is closed.
    public func refreshPinpointPicker() { central.refreshPinpointPicker() }

    /// Nearby Signals panel visibility. The bulk-mute line is counted only while this is shown.
    public func setSignalsPanelShown(_ shown: Bool) { central.setSignalsPanelShown(shown) }

    /// If the Drone Pod is stopped (NOT_SCANNING), send START (0x40) on the Bluetooth queue.
    public func resumePodScanningIfStopped() {
        central.otaOnQueue { model in
            if model.resumePodScanningIfStopped() {
                OperationalBridgePacketLog.write?("DEBUG", "Btrx", "BBUI scan start_pod sent")
            }
        }
    }

    /// Snapshot-less Nearby list or summary chip. Builds seen-signal rows, then at most once a second.
    public func setNearbyPanelShown(_ shown: Bool, token: Int) { central.setNearbyPanelShown(shown, token: token) }
    /// Refresh on the snapshot-less list. No-op while that list is not shown.
    public func refreshNearbyRows() { central.refreshNearbyRows() }
    /// One-second tick from the snapshot-less panel.
    public func tickNearbyRows() { central.tickNearbyRows() }

    /// "Mute" on the stream-view steering overlay.
    public func muteSteeringSource() { central.muteSteeringSource() }
    /// "Clear mutes" on the Desk Pod screen.
    public func clearSteeringMutes() { central.clearSteeringMutes() }
    /// Debug: steering roll correction (off until the bench roll check).
    public func setSteeringRollCorrection(_ on: Bool) { central.setSteeringRollCorrection(on) }
    /// Drone Pod IMU calibration (Desk Pod screen; design doc section 29.3).
    public func startImuCal() { central.startImuCal() }
    public func startImuCalStarboard() { central.startImuCalStarboard() }
    public func checkImuCal() { central.checkImuCal() }
    public func clearImuCal() { central.clearImuCal() }
    public func cancelImuCal() { central.cancelImuCal() }
    public func closeImuCalResult() { central.closeImuCalResult() }
    /// "Start compass session". Airframe tag omitted: this app has no airframe concept yet.
    public func startImuCalCompass() { central.startImuCalCompass() }
    public func endImuCalCompass(logTap: Bool = true) { central.endImuCalCompass(logTap: logTap) }
    public func logUiTap(_ id: String) { central.logUiTap(id) }
    public func closeImuCalCompass() { central.closeImuCalCompass() }

    /// The stream the operator marked "Drone Pod is on this drone" (see BtrxSteeringTarget).
    @Published public private(set) var steeringStreamID: String?
    /// Live stream ids last reported by the app (the tiles that can carry the overlay).
    @Published public private(set) var liveSteeringStreams: Set<String> = []

    public func chooseSteeringStream(_ id: String?) {
        if steeringStreamID != id { OperationalBridgePacketLog.write?("INFO", "Btrx", "steering: overlay drone \(id ?? "cleared")") }
        steeringStreamID = id
        central.setBearingSteering(bearingSteeringStreamID, liveStreams: liveSteeringStreams.count)
    }

    /// The bearing layer's pose stream: the "Drone Pod is on this drone" choice, else the
    /// only live stream (the overlay's own rule, `BtrxSteeringTarget.effective`).
    public var bearingSteeringStreamID: String? { BtrxSteeringTarget.effective(steeringStreamID, live: liveSteeringStreams) }

    /// Increments when a map or stream double tap asks for the Desk Pod view (while it is talking).
    @Published public private(set) var deskPodScreenRequest = 0

    /// The Desk Pod link is READY. (Until Nov 16 this also needed a Desk Pod frame within 10 s,
    /// which flapped with no Drone Pod reporting: the Desk Pod's own HEALTH comes every 30 s.)
    public func deskPodTalking() -> Bool { snapshot.link.phase == .ready }

    /// Map or stream double tap: opens the Desk Pod view and returns true only while it is talking.
    @discardableResult
    public func openDeskPodScreenFromMap() -> Bool {
        guard deskPodTalking() else { return false }
        OperationalBridgePacketLog.write?("DEBUG", "Btrx", "double tap: Desk Pod view")
        deskPodScreenRequest += 1
        return true
    }

    // MARK: bearing map layer (Developer Tools > BTRX; docs/btrx/BEARING-LAYER-spec.md)

    private static let keyBearingSettings = "btrx.bearing.fade"
    private static let keyBearingLagTrace = "btrx.bearing.lag_trace"
    private static let keyBearingDisplay = "btrx.bearing.display"

    /// The bearing engine. Ken, Nov 23: on whenever BTRX is enabled (at launch with the link on,
    /// and when the link is turned on), with no switch; the map draws it only while the map is
    /// the primary window (`telemetryWindow`). Not persisted, so no install keeps it off.
    @Published public private(set) var bearingOn = false
    @Published public private(set) var bearingSettings = BtrxBearingSettings()
    @Published public private(set) var bearingLagTrace = false
    /// Map thresholds and launch auto mute (Developer Tools > BTRX, Nov 20).
    @Published public private(set) var bearingDisplay = BtrxBearingDisplay()
    @Published public private(set) var bearingSnapshot: BtrxBearingSnapshot?
    @Published public private(set) var bearingError: String?
    /// Why the layer draws nothing, about once a second while it is on (nil while off).
    @Published public private(set) var bearingStatus: BtrxBearingStatus?
    /// The layer itself, for the map's tap query, mute and render notes (main-thread calls).
    public var bearing: BtrxBearingLayer { central.bearing }
    /// Open pinpoint panel. Nil when the panel is closed.
    @Published public private(set) var pinpoint: BtrxPinpoint.View?
    /// True while other sources are temporarily muted for the open Pinpoint panel.
    @Published public private(set) var pinpointOthersMuted = false
    /// Old source key to the address that continued its track. Frozen lists keep that row's place.
    @Published public private(set) var trackAlias: [UInt64: UInt64] = [:]
    /// Bearing sources unioned with signal, name, and pod-mute src ids. Order freezes while the picker is open.
    @Published public private(set) var pickerRows: [BtrxPinpoint.PickerRow] = []
    /// Seen-signal rows when the bearing engine has no view. At most one rebuild a second while shown.
    @Published public private(set) var nearbyRows: [BtrxPinpoint.PickerRow] = []
    /// Sources heard since the picker froze its order. Cleared on Refresh and when the picker closes.
    @Published public private(set) var pinpointPendingNew = 0
    /// Fresh Nearby rows waiting for Refresh.
    @Published public private(set) var nearbyHeldNew = 0
    /// Category rules that are on, how many sources they match, and how many of those are muted
    /// in the app but not held on the pod. `text` is nil when no rule is on.
    @Published public private(set) var bulkMuteSummary = BtrxPinpoint.BulkMuteSummary.empty

    /// "Try again" after the bearing layer failed to start (its error shows in the Desk Pod
    /// view). Only turns it on: there is no way to turn BTRX telemetry off (Ken, Nov 23).
    public func retryBearingLayer() {
        OperationalBridgePacketLog.write?("INFO", "Btrx", "bearing layer on: try again after: \(bearingError ?? "no error")")
        setBearingOn(true)
    }

    private func setBearingOn(_ on: Bool) {
        bearingOn = on
        central.setBearing(on, settings: bearingSettings, trace: bearingLagTrace, steering: bearingSteeringStreamID,
            liveStreams: liveSteeringStreams.count,
            onSnapshot: { [weak self] snap in Task { @MainActor in self?.bearingSnapshot = snap } },
            onStatus: { [weak self] status in Task { @MainActor in
                if self?.bearingStatus != status { self?.bearingStatus = status }
            } },
            done: { [weak self] running, error in Task { @MainActor in
                guard let self else { return }
                if on && !running { self.bearingOn = false }
                self.bearingError = error
                if !running { self.bearingSnapshot = nil; self.bearingStatus = nil; self.pinpoint = nil; self.pinpointOthersMuted = false; self.trackAlias = [:]; self.pickerRows = []; self.nearbyRows = []; self.pinpointPendingNew = 0; self.bulkMuteSummary = .empty }
            } })
    }

    /// Fade time, fade shape, and rotation confirmation: applied at once (next tick) and saved. No layer restart.
    public func setBearingSettings(_ settings: BtrxBearingSettings) {
        let s = settings.clamped()
        bearingSettings = s
        if let data = try? JSONEncoder().encode(s) { defaults.set(data, forKey: Self.keyBearingSettings) }
        central.setBearingFade(s)
        central.setBearingLinkConfirm(s.linkConfirmS)
    }

    /// Display thresholds: applied at once and saved.
    public func setBearingDisplay(_ display: BtrxBearingDisplay) {
        let d = display.clamped()
        bearingDisplay = d
        if let data = try? JSONEncoder().encode(d) { defaults.set(data, forKey: Self.keyBearingDisplay) }
    }

    /// Lag trace (BBv1/BBLAG/BBRND lines in the session log); restarts a running layer.
    public func setBearingLagTrace(_ on: Bool) {
        bearingLagTrace = on
        defaults.set(on, forKey: Self.keyBearingLagTrace)
        if bearingOn { setBearingOn(false); setBearingOn(true) }
    }

    private var lastBearingPointID: UUID?

    /// RID track point of the "Drone Pod is on this drone" aircraft (ContentView), with its AGL.
    public func bearingRIDPoint(pointID: UUID, latitude: Double, longitude: Double, aglFeet: Double?, fixTime: Date) {
        guard bearingOn, let stream = bearingSteeringStreamID, pointID != lastBearingPointID else { return }
        lastBearingPointID = pointID
        let layer = central.bearing!
        layer.noteAgl(designator: stream, aglM: aglFeet.map { $0 * 0.3048 })
        layer.onPosition(designator: stream, lat: latitude, lon: longitude, fixWallMs: Int64(fixTime.timeIntervalSince1970 * 1000))
    }

    /// Called about once a second with the live stream ids; the choice ends with its stream.
    public func updateLiveSteeringStreams(_ live: Set<String>) {
        if live != liveSteeringStreams { liveSteeringStreams = live }
        if let chosen = steeringStreamID, BtrxSteeringTarget.retained(chosen, live: live) == nil {
            OperationalBridgePacketLog.write?("INFO", "Btrx", "steering: stream \(chosen) ended; overlay drone choice cleared")
            steeringStreamID = nil
        }
        central.setBearingSteering(bearingSteeringStreamID, liveStreams: live.count)
    }

    private func savePaired(_ pod: Model.PairedPod) {
        if let data = try? JSONEncoder().encode(pod) { defaults.set(data, forKey: Self.keyPaired) }
    }

    /// Same keys as ``forgetPairedPod()``. The model calls this when the Desk Pod drops the paired pod.
    private func clearPairedStore() {
        defaults.removeObject(forKey: Self.keyPaired)
        defaults.removeObject(forKey: Self.keySavedIgnores)
    }

    private func saveSavedIgnores(_ ids: [Int]) {
        if ids.isEmpty { defaults.removeObject(forKey: Self.keySavedIgnores) } else { defaults.set(ids, forKey: Self.keySavedIgnores) }
    }
}
