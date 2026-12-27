import Combine
@preconcurrency import CoreBluetooth
import Foundation
import R2CCore

/// Sends the bundled zip to a bootloader peripheral. The app target supplies the Nordic library.
/// The core state machine never sees this type.
public protocol BtrxOtaImageTransfer: AnyObject {
    func transfer(peripheral: CBPeripheral, firmwareURL: URL, progress: @escaping (Int) -> Void, log: @escaping (String) -> Void, completion: @escaping (String?) -> Void)
    func abort()
}

/// Drives ``BtrxOtaUpdate`` from the Desk Pod link. Frames go out on the link queue.
/// The zip check and the bootloader scan stay off the main thread's waiting path: the main
/// thread only applies the machine's next step.
@MainActor
public final class BtrxOtaSession: ObservableObject {
    /// The app installs this before a pilot can start an update. Nil fails the transfer with a plain error.
    nonisolated(unsafe) public static var transferFactory: (() -> BtrxOtaImageTransfer)?

    @Published public private(set) var sheet = BtrxOtaSheet.hidden
    /// Bumps when the flow switches listen mode to Ignore. The view mirrors that onto the status sheet.
    /// The previous mode is kept and is not put back.
    @Published public private(set) var ignoreEpoch = 0
    /// An AdaDFU advertisement was seen while no update is running.
    @Published public private(set) var recoveryVisible = false
    public private(set) var previousListen: BtrxListenMode?

    private var machine = BtrxOtaUpdate()
    private weak var central: BtrxBleCentral?
    private var timer: DispatchSourceTimer?
    private var transfer: BtrxOtaImageTransfer?
    private var transferActive = false
    private var zipURL: URL?
    private let scanner = BtrxAdaDfuScanner()
    private var lastSnapshot = BtrxDeskPodModel.Snapshot()
    private var recoveryLogged = false
    private var watching = false
    private var watchLimit: DispatchWorkItem?
    /// Sheet mode last seen by `apply`. The machine updates its sheet before `apply` runs.
    private var appliedMode = BtrxOtaSheet.Mode.hidden
    /// AdaDFU peripheral used for a node. CoreBluetooth has no MAC, so a retry accepts only this one.
    private var bootloaderIDs: [BtrxOtaNode: UUID] = [:]
    private static let recoveryWatchSeconds: TimeInterval = 10 * 60

    public init() {}

    func bind(_ central: BtrxBleCentral) {
        self.central = central
    }

    public func note(snapshot: BtrxDeskPodModel.Snapshot) {
        lastSnapshot = snapshot
        apply(machine.health(health(from: snapshot), nowMs: nowMs()))
        clearRecoveryIfNormal(snapshot)
        apply(machine.setAirborne(BtrxReadinessFlightFeed.read().airborne))
    }

    public func wire(_ event: BtrxOtaWire) {
        switch event {
        case .ack(let ack):
            apply(machine.ack(ack, nowMs: nowMs()))
        case .stopAck:
            apply(machine.stopAck(nowMs: nowMs()))
        }
    }

    public func open(rows: [BtrxFirmwareOffer.Row], bundled: Int) {
        ensureTimer()
        apply(machine.open(rows: rows, bundled: bundled, airborne: BtrxReadinessFlightFeed.read().airborne))
    }

    public func setGround(_ on: Bool) {
        apply(machine.setGround(on))
    }

    public func start() {
        ensureTimer()
        let claimed = recoveryVisible ? scanner.currentChosen() : nil
        let bootNode = machine.leftInBootloader
        let recovery = machine.recoveryConfirm
        stopRecoveryWatch()
        if let claimed { scanner.claim(claimed) }
        if !recovery { machine.readyBootloader = claimed == nil ? nil : bootNode }
        apply(machine.setAirborne(BtrxReadinessFlightFeed.read().airborne))
        apply(machine.start(nowMs: nowMs(), health: health(from: lastSnapshot)))
    }

    /// Ground confirmation, then the bundled zip to the AdaDFU already found.
    public func openRecovery(bundled: Int) {
        ensureTimer()
        apply(machine.showRecoveryConfirm(bundled: bundled, airborne: BtrxReadinessFlightFeed.read().airborne))
    }

    public func cancel() { apply(machine.cancel()) }
    public func close() { apply(machine.close()) }

    /// Bluetooth link turned off. The recovery scan stops with it.
    public func btrxStopped() { stopRecoveryWatch() }

    private func tick() {
        apply(machine.setAirborne(BtrxReadinessFlightFeed.read().airborne))
        apply(machine.tick(nowMs: nowMs()))
        if machine.sheet.mode == .hidden {
            timer?.cancel()
            timer = nil
        }
    }

    private func ensureTimer() {
        guard timer == nil else { return }
        let timer = DispatchSource.makeTimerSource(queue: .main)
        timer.schedule(deadline: .now() + 0.25, repeating: 0.25)
        timer.setEventHandler { [weak self] in
            MainActor.assumeIsolated { self?.tick() }
        }
        timer.resume()
        self.timer = timer
    }

    private func nowMs() -> Int64 { Int64(ProcessInfo.processInfo.systemUptime * 1000) }

    private func health(from snapshot: BtrxDeskPodModel.Snapshot) -> BtrxOtaHealth {
        var h = BtrxOtaHealth()
        h.starboardPresent = snapshot.pairedPod != nil
        h.starboardScanning = snapshot.dronePodHealth?.health.scanning ?? snapshot.starboardScanning
        h.portBuild = snapshot.portBuild
        h.starboardBuild = snapshot.gateDroneBuild
        h.deskBuild = snapshot.deskHealthBuildOnly
        h.deskScanning = snapshot.deskScanning
        h.deskLinkReady = snapshot.link.phase == .ready && !snapshot.bluetoothPausedForUSB
        h.droneHealthAtMs = snapshot.dronePodHealth?.arrivalMs ?? 0
        h.deskHealthAtMs = snapshot.deskHealthAtMs
        return h
    }

    private func apply(_ commands: [BtrxOtaCommand]) {
        let was = appliedMode
        for command in commands { perform(command) }
        let now = machine.sheet.mode
        appliedMode = now
        if sheet != machine.sheet { sheet = machine.sheet }
        if machine.leftInBootloader == nil, watching { stopRecoveryWatch() }
        if was == .progress && now != .progress {
            if machine.leftInBootloader != nil {
                startRecoveryWatch()
            } else {
                stopRecoveryWatch()
            }
        }
    }

    private func perform(_ command: BtrxOtaCommand) {
        switch command {
        case .log(let line):
            OperationalBridgePacketLog.write?("DEBUG", "Btrx", line)
        case .verifyZip:
            DispatchQueue.global(qos: .utility).async {
                let loaded = BtrxOtaSession.loadZip()
                Task { @MainActor [weak self] in
                    guard let self else { return }
                    self.zipURL = loaded.ok ? loaded.url : nil
                    self.apply(self.machine.zip(ok: loaded.ok, nowMs: self.nowMs()))
                }
            }
        case .setListenIgnore:
            central?.otaOnQueue { model in
                let previous = model.listenMode
                model.otaUseIgnore()
                Task { @MainActor [weak self] in
                    guard let self else { return }
                    self.previousListen = previous
                    OperationalBridgePacketLog.write?("DEBUG", "Btrx", "BBOTA listen previous=\(previous.rawValue)")
                    self.ignoreEpoch += 1
                }
            }
        case .sendStop(let desk):
            central?.otaOnQueue { $0.otaSendStop(includeDesk: desk) }
        case .sendStart:
            central?.otaOnQueue { $0.otaSendStart() }
        case .sendDfu(let target, let op, let token):
            central?.otaOnQueue { $0.otaSendDfu(target: target, op: op, token: token) }
        case .findBootloader:
            let node = machine.activeNode
            let remembered = node.flatMap { bootloaderIDs[$0] }
            scanner.start(only: remembered) { [weak self] peripheral in
                guard let self else { return }
                if let node = self.machine.activeNode {
                    self.bootloaderIDs[node] = peripheral.identifier
                }
                self.scanner.claim(peripheral)
                self.apply(self.machine.bootloaderFound(nowMs: self.nowMs()))
            }
        case .startTransfer:
            guard let peripheral = scanner.currentChosen(), let url = zipURL else {
                apply(machine.dfuFailed("Could not read the bundled firmware.", nowMs: nowMs()))
                return
            }
            let worker = transfer ?? Self.transferFactory?()
            transfer = worker
            guard let worker else {
                apply(machine.dfuFailed("The update library is not available.", nowMs: nowMs()))
                return
            }
            transferActive = true
            worker.transfer(peripheral: peripheral, firmwareURL: url, progress: { percent in
                Task { @MainActor [weak self] in
                    guard let self else { return }
                    self.apply(self.machine.dfuProgress(percent, nowMs: self.nowMs()))
                }
            }, log: { line in
                OperationalBridgePacketLog.write?("DEBUG", "Btrx", "BBOTA dfu: \(line)")
            }, completion: { error in
                Task { @MainActor [weak self] in
                    guard let self else { return }
                    self.transferActive = false
                    if let error {
                        self.apply(self.machine.dfuFailed(error, nowMs: self.nowMs()))
                    } else {
                        self.apply(self.machine.dfuFinished(nowMs: self.nowMs()))
                    }
                }
            })
        case .abortTransfer:
            transferActive = false
            transfer?.abort()
        case .releaseBootloader:
            scanner.close()
            if transferActive {
                transferActive = false
                transfer?.abort()
            }
        case .watchRejoin:
            let node = machine.activeNode
            let remembered = node.flatMap { bootloaderIDs[$0] }
            scanner.watch(only: remembered) { [weak self] _ in
                guard let self else { return }
                self.apply([.log("BBOTA rejoin adadfu seen")])
                self.machine.noteBootloaderSeen()
            }
        case .holdDeskLink:
            central?.otaHoldDeskLink()
        case .releaseDeskLink:
            central?.otaReleaseDeskLink()
        case .closeDeskGatt:
            central?.otaCloseDeskGatt()
        }
    }

    /// Build 488: the watched node is back in normal mode, so the recovery notice and watch end before the 10-minute limit.
    private func clearRecoveryIfNormal(_ snapshot: BtrxDeskPodModel.Snapshot) {
        guard watching else { return }
        let h = health(from: snapshot)
        let normal = BtrxOtaRecovery.backInNormalMode(
            node: machine.leftInBootloader, linkReady: h.deskLinkReady, deskHealthSeen: snapshot.deskHealthAtMs > 0,
            deskBuild: h.deskBuild, portBuild: h.portBuild, starboardBuild: h.starboardBuild, bundled: machine.bundledBuild)
        guard normal else { return }
        stopRecoveryWatch()
        OperationalBridgePacketLog.write?("DEBUG", "Btrx", "BBOTA recovery cleared: node back in normal mode")
    }

    /// Scan only after cancel or failure once RESTARTING was seen. Stops itself after 10 minutes.
    /// `only` is the AdaDFU remembered for the node left in the bootloader. Nil accepts any AdaDFU.
    private func startRecoveryWatch() {
        guard !watching else { return }
        watching = true
        scanner.watch(only: machine.leftInBootloader.flatMap { bootloaderIDs[$0] }) { [weak self] _ in
            guard let self, self.watching else { return }
            if !self.recoveryLogged {
                self.recoveryLogged = true
                OperationalBridgePacketLog.write?("DEBUG", "Btrx", "BBOTA recovery found")
            }
            self.recoveryVisible = true
        }
        let work = DispatchWorkItem { [weak self] in
            MainActor.assumeIsolated { self?.stopRecoveryWatch() }
        }
        watchLimit = work
        DispatchQueue.main.asyncAfter(deadline: .now() + Self.recoveryWatchSeconds, execute: work)
    }

    private func stopRecoveryWatch() {
        watchLimit?.cancel()
        watchLimit = nil
        watching = false
        recoveryLogged = false
        recoveryVisible = false
        scanner.stopWatch()
    }

    /// One small read of the bundled zip and its manifest. Called off the main thread.
    nonisolated private static func loadZip() -> (ok: Bool, url: URL?) {
        let manifest = Bundle.main.url(forResource: "manifest", withExtension: "json", subdirectory: "btrx-firmware")
            ?? Bundle.main.resourceURL?.appendingPathComponent("btrx-firmware/manifest.json")
        let zip = Bundle.main.url(forResource: "btrx-rak4631-dfu", withExtension: "zip", subdirectory: "btrx-firmware")
            ?? Bundle.main.resourceURL?.appendingPathComponent("btrx-firmware/btrx-rak4631-dfu.zip")
        guard let manifest, let zip,
              let text = try? String(contentsOf: manifest, encoding: .utf8),
              let data = try? Data(contentsOf: zip),
              BtrxOtaZip.matches(zip: data, manifestJSON: text) else { return (false, nil) }
        return (true, zip)
    }
}

/// Scans for the Adafruit bootloader name "AdaDFU" and keeps the peripheral with the strongest RSSI.
/// iOS does not expose the address from DFU_ACK. One board is updated at a time.
/// Queue-confined. The callback box is the only value that crosses to the main actor.
final class BtrxAdaDfuScanner: NSObject, CBCentralManagerDelegate, @unchecked Sendable {
    private final class Deliver: @unchecked Sendable {
        let call: (CBPeripheral) -> Void
        init(_ call: @escaping (CBPeripheral) -> Void) { self.call = call }
    }
    private let queue = DispatchQueue(label: "btrx.ota.scan")
    private var manager: CBCentralManager?
    private var best: (CBPeripheral, Int)?
    private var wait: DispatchWorkItem?
    private var onFound: Deliver?
    private var closed = false
    private var watchOnly = false
    private var reported = false
    private let sightLock = NSLock()
    private var sighting = 0
    private var pinned = false
    private var chosen: CBPeripheral?
    /// When set, advertisements from any other peripheral are ignored.
    private var onlyIdentifier: UUID?

    func currentChosen() -> CBPeripheral? {
        sightLock.lock(); defer { sightLock.unlock() }
        return chosen
    }

    /// Keep this peripheral for the run that just started. A watch stop already in flight will not clear it.
    func claim(_ peripheral: CBPeripheral) {
        sightLock.lock()
        sighting += 1
        pinned = true
        chosen = peripheral
        sightLock.unlock()
    }

    /// Idle scan for any AdaDFU. One report, no duplicate advertisements. Does not connect.
    func watch(only: UUID? = nil, onFound: @escaping (CBPeripheral) -> Void) {
        queue.async { [weak self] in
            guard let self else { return }
            self.watchOnly = true
            self.onlyIdentifier = only
            self.reported = false
            self.closed = false
            self.onFound = Deliver(onFound)
            if self.manager == nil {
                self.manager = CBCentralManager(delegate: self, queue: self.queue)
            } else if self.manager?.state == .poweredOn {
                self.beginScan()
            }
        }
    }

    /// Stop the idle scan and drop the remembered peripheral so a later run cannot reuse it.
    func stopWatch() {
        sightLock.lock()
        sighting += 1
        let gen = sighting
        pinned = false
        chosen = nil
        sightLock.unlock()
        queue.async { [weak self] in
            guard let self else { return }
            self.watchOnly = false
            self.manager?.stopScan()
            self.onFound = nil
            self.sightLock.lock()
            if self.sighting == gen {
                self.chosen = nil
                self.pinned = false
            }
            self.sightLock.unlock()
        }
    }

    /// `only` limits a retry or recovery to the peripheral already used for this node.
    func start(only: UUID? = nil, onFound: @escaping (CBPeripheral) -> Void) {
        queue.async { [weak self] in
            guard let self else { return }
            self.watchOnly = false
            self.onlyIdentifier = only
            self.closed = false
            self.best = nil
            self.onFound = Deliver(onFound)
            if self.manager == nil {
                self.manager = CBCentralManager(delegate: self, queue: self.queue)
            } else if self.manager?.state == .poweredOn {
                self.beginScan()
            }
        }
    }

    func close() {
        queue.async { [weak self] in
            guard let self else { return }
            self.closed = true
            self.wait?.cancel()
            self.wait = nil
            self.onFound = nil
            self.manager?.stopScan()
            self.manager = nil
            self.best = nil
        }
        sightLock.lock()
        sighting += 1
        pinned = false
        chosen = nil
        sightLock.unlock()
    }

    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        guard central.state == .poweredOn, !closed else { return }
        guard watchOnly || onFound != nil else { return }
        beginScan()
    }

    /// Idle recovery reports each advertisement once. The in-update search still wants duplicates so the strongest RSSI wins.
    private func beginScan() {
        let options: [String: Any]? = watchOnly ? nil : [CBCentralManagerScanOptionAllowDuplicatesKey: true]
        manager?.scanForPeripherals(withServices: nil, options: options)
    }

    func centralManager(_ central: CBCentralManager, didDiscover peripheral: CBPeripheral,
                        advertisementData: [String: Any], rssi RSSI: NSNumber) {
        let local = advertisementData[CBAdvertisementDataLocalNameKey] as? String
        guard (local ?? peripheral.name) == "AdaDFU" else { return }
        if let onlyIdentifier, peripheral.identifier != onlyIdentifier { return }
        if watchOnly {
            sightLock.lock()
            if !pinned { chosen = peripheral }
            sightLock.unlock()
            guard !reported, let onFound else { return }
            reported = true
            DispatchQueue.main.async { onFound.call(peripheral) }
            return
        }
        let score = RSSI.intValue
        if best == nil || score > (best?.1 ?? Int.min) { best = (peripheral, score) }
        armWait()
    }

    private func armWait() {
        guard wait == nil else { return }
        let work = DispatchWorkItem { [weak self] in
            guard let self, !self.closed, let best = self.best, let onFound = self.onFound else { return }
            self.manager?.stopScan()
            let deliver = self.onFound
            let peripheral = best.0
            self.onFound = nil
            self.wait = nil
            DispatchQueue.main.async { deliver?.call(peripheral) }
        }
        wait = work
        queue.asyncAfter(deadline: .now() + 1.2, execute: work)
    }
}
