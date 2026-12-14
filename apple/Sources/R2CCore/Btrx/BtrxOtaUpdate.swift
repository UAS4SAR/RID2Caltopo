import CryptoKit
import Foundation

/// Which board an over-the-air update talks to. Raw values are the DFU_REQ targets.
public enum BtrxOtaNode: Int, Sendable, Equatable, CaseIterable {
    case port = 1
    case starboard = 2
    case desk = 3

    public var title: String {
        switch self {
        case .port: return "Port"
        case .starboard: return "Starboard"
        case .desk: return "Desk Pod"
        }
    }

    /// Log token: `port`, `starboard`, `desk`.
    public var logName: String {
        switch self {
        case .port: return "port"
        case .starboard: return "starboard"
        case .desk: return "desk"
        }
    }
}

/// Sentences the update sheets share with Android. Hex builds are `0x` plus four lower-case digits.
public enum BtrxOtaText {
    public static let title = "Update pod firmware"
    public static let ground = "The drone is on the ground and powered."
    public static let start = "Start update"
    public static let cancel = "Cancel"
    public static let close = "Close"
    public static let updateButton = "Update"
    /// Shown while live telemetry says the aircraft is airborne. Start stays disabled.
    public static let airborne = "The drone is airborne."
    public static let checksum = "Bundled firmware failed its checksum. Update not started."
    public static let scan = "Could not stop Drone Pod scanning. Update not started."
    public static let portSilent = "The starboard board cannot hear the port board."
    public static let cancelled = "Update cancelled."
    public static let stepCheck = "Checking the bundled firmware."
    public static let stepStop = "Stopping Drone Pod scanning."

    public static func hex4(_ v: Int) -> String { String(format: "0x%04x", v) }
    public static func refused(_ node: String) -> String { "The \(node) refused the update request." }
    public static func busy(_ node: String) -> String { "The \(node) is busy (scanning, pairing or calibration)." }
    public static func noAnswer(_ node: String) -> String { "No answer from the \(node)." }
    public static func noBoot(_ node: String) -> String { "Could not find the \(node) in update mode." }
    public static func progress(_ node: String, _ percent: Int) -> String { "Updating \(node): \(percent)%" }
    public static func overall(_ index: Int, _ count: Int) -> String { "Node \(index) of \(count)" }
    public static func noReport(_ node: String) -> String { "The \(node) did not report back after the update." }
    public static func wrongBuild(_ node: String, _ build: Int) -> String { "The \(node) reports \(hex4(build)) after the update." }
    public static func bootloaderLeft(_ node: String) -> String {
        "\(node) may be in update mode; power-cycle it if it does not come back. Use Finish update if it stays in update mode."
    }
    public static func stalled(_ node: String) -> String { "The \(node) update stopped making progress." }
    public static let recovery = "A board is in update mode (AdaDFU)."
    public static let finishUpdate = "Finish update"
    public static func done(_ build: Int) -> String { "Pod firmware updated to \(hex4(build))." }
    public static func updated(_ node: String, _ build: Int) -> String { "\(node) updated to \(hex4(build))." }
    public static func rowUpdate(_ node: String, _ from: Int, _ to: Int) -> String { "\(node) firmware \(hex4(from)) -> \(hex4(to))" }
    public static func rowUsb(_ node: String, _ from: Int) -> String {
        "\(node) firmware \(hex4(from)): update over USB required (build >= 0x0119 needed for over-the-air)"
    }
    public static func stepArm(_ node: String) -> String { "Asking the \(node) to prepare the update." }
    public static func stepGo(_ node: String) -> String { "Starting the \(node) update." }
    public static func stepFind(_ node: String) -> String { "Looking for the \(node) in update mode." }
    public static func stepRejoin(_ node: String) -> String { "Waiting for the \(node) to report back." }
    public static let stepDeskLink = "Waiting for the Desk Pod to reconnect."
}

/// sha256 of the bundled zip against `manifest.json` (`sha256`, and `size` when present).
public enum BtrxOtaZip {
    public static func sha256Hex(_ data: Data) -> String {
        SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
    }

    /// True when the zip's sha256 equals the manifest and, if `size` is present, the byte count matches.
    public static func matches(zip: Data, manifestJSON: String?) -> Bool {
        guard let manifestJSON,
              let regex = try? NSRegularExpression(pattern: #""sha256"\s*:\s*"([0-9a-fA-F]+)""#),
              let match = regex.firstMatch(in: manifestJSON, range: NSRange(manifestJSON.startIndex..., in: manifestJSON)),
              match.numberOfRanges > 1, let range = Range(match.range(at: 1), in: manifestJSON) else { return false }
        let expect = String(manifestJSON[range])
        guard sha256Hex(zip).caseInsensitiveCompare(expect) == .orderedSame else { return false }
        if let sizeRegex = try? NSRegularExpression(pattern: #""size"\s*:\s*(\d+)"#),
           let sizeMatch = sizeRegex.firstMatch(in: manifestJSON, range: NSRange(manifestJSON.startIndex..., in: manifestJSON)),
           sizeMatch.numberOfRanges > 1, let sizeRange = Range(sizeMatch.range(at: 1), in: manifestJSON),
           let size = Int(manifestJSON[sizeRange]) {
            if size != zip.count { return false }
        }
        return true
    }
}

/// Latest radio facts the update machine reads. No BLE types.
public struct BtrxOtaHealth: Sendable, Equatable {
    public var starboardPresent = false
    public var starboardScanning: Int?
    public var portScanning: Int?
    public var deskScanning: Int?
    public var portBuild: Int?
    public var starboardBuild: Int?
    public var deskBuild: Int?
    public var deskLinkReady = true
    public var stopCtrlAck = false
    /// Arrival time of the starboard HEALTH that carried `portBuild` / `starboardBuild`.
    public var droneHealthAtMs: Int64 = 0
    /// Arrival time of the Desk Pod HEALTH that carried `deskBuild`.
    public var deskHealthAtMs: Int64 = 0
    public init() {}
}

public enum BtrxOtaWire: Sendable, Equatable {
    case ack(BtrxProtocol.DfuAck)
    case stopAck
}

public enum BtrxOtaCommand: Sendable, Equatable {
    case log(String)
    case verifyZip
    case setListenIgnore
    case sendStop(desk: Bool)
    case sendDfu(target: Int, op: Int, token: UInt32)
    case findBootloader
    case startTransfer
    case abortTransfer
    case releaseBootloader
    case watchRejoin
    case holdDeskLink
    case releaseDeskLink
    case closeDeskGatt
}

public struct BtrxOtaSheet: Sendable, Equatable {
    public enum Mode: Sendable, Equatable { case hidden, confirm, progress, finished }
    public var mode: Mode
    public var title: String
    public var lines: [String]
    public var step: String
    public var progress: String?
    public var overall: String?
    public var groundOn: Bool
    public var airborneReason: String?
    public var startEnabled: Bool
    public var showsStart: Bool
    public var showsCancel: Bool
    public var showsClose: Bool

    public static let hidden = BtrxOtaSheet(mode: .hidden, title: "", lines: [], step: "", progress: nil, overall: nil,
                                            groundOn: false, airborneReason: nil, startEnabled: false,
                                            showsStart: false, showsCancel: false, showsClose: false)
}

/// Over-the-air update, driven by events. Timeouts are checked from `tick(nowMs:)`.
/// The host performs `BtrxOtaCommand`s. This type does not touch the radio, the zip, or the UI.
public struct BtrxOtaUpdate: Sendable {
    public static let ackTimeoutMs: Int64 = 10_000
    public static let stopTimeoutMs: Int64 = 10_000
    public static let bootloaderTimeoutMs: Int64 = 30_000
    public static let rejoinTimeoutMs: Int64 = 120_000
    public static let busyWaitMs: Int64 = 3_000
    public static let bootloaderPauseMs: Int64 = 2_000
    public static let transferStallMs: Int64 = 45_000
    public static let maxArms = 3

    public private(set) var sheet = BtrxOtaSheet.hidden

    private struct Item: Equatable {
        let node: BtrxOtaNode
        let build: Int
    }

    private enum Stage: Equatable {
        case idle
        case confirm
        case verify
        case stopScan
        case busyWait(Int)
        case arm(Int)
        case go(Int, UInt32)
        case pause(Int, [UInt8])
        case find(Int)
        case transfer(Int)
        case rejoin(Int, Bool)
        case finished
    }

    private var stage = Stage.idle
    private var bundled = 0
    private var ground = false
    private var airborne = false
    private var confirmLines: [String] = []
    private var nodes: [Item] = []
    private var pendingIndex = 0
    private var succeeded: [BtrxOtaNode] = []
    private var health = BtrxOtaHealth()
    private var needDeskStop = false
    private var deadlineOn = false
    private var deadline: Int64 = 0
    private var arms = 0
    private var timeouts = 0
    private var busyCount = 0
    private var bootloaderRisk = false
    private var lastProgress = -1
    private var rejoinDroneMark: Int64 = 0
    private var rejoinDeskMark: Int64 = 0
    private var deskHeld = false
    private var recoverAny = false
    private var recoveryPending = false
    /// Set when this node is already advertising AdaDFU, so its arm and go are skipped.
    public var readyBootloader: BtrxOtaNode?
    /// Node that reached RESTARTING and has not rejoined. Kept across cancel and failure.
    public private(set) var leftInBootloader: BtrxOtaNode?
    public private(set) var leftFromBuild = 0
    /// The confirmation sheet is Finish update, not the normal node list.
    public private(set) var recoveryConfirm = false

    public init() {}

    public mutating func open(rows: [BtrxFirmwareOffer.Row], bundled: Int, airborne: Bool) -> [BtrxOtaCommand] {
        switch stage {
        case .idle, .finished, .confirm: break
        default: return []
        }
        self.bundled = bundled
        self.airborne = airborne
        ground = false
        confirmLines = rows.map(\.text)
        recoveryConfirm = false
        nodes = rows.filter { $0.action == .update }.map { Item(node: $0.node, build: $0.build) }
        succeeded = []
        pendingIndex = 0
        bootloaderRisk = false
        stage = .confirm
        sheet = confirmSheet()
        return []
    }

    public mutating func setGround(_ on: Bool) -> [BtrxOtaCommand] {
        guard case .confirm = stage else { return [] }
        ground = on
        sheet = confirmSheet()
        return []
    }

    public mutating func setAirborne(_ on: Bool) -> [BtrxOtaCommand] {
        airborne = on
        guard case .confirm = stage else { return [] }
        sheet = confirmSheet()
        return []
    }

    /// Ground confirmation for Finish update. Start then runs the recovery transfer.
    public mutating func showRecoveryConfirm(bundled: Int, airborne: Bool) -> [BtrxOtaCommand] {
        switch stage {
        case .idle, .finished, .confirm: break
        default: return []
        }
        self.bundled = bundled
        self.airborne = airborne
        ground = false
        recoveryConfirm = true
        confirmLines = [BtrxOtaText.recovery]
        nodes = []
        stage = .confirm
        sheet = confirmSheet()
        return []
    }

    public mutating func start(nowMs: Int64, health: BtrxOtaHealth) -> [BtrxOtaCommand] {
        if recoveryConfirm {
            recoveryConfirm = false
            guard case .confirm = stage, ground, !airborne else { return [] }
            return startRecovery(node: leftInBootloader, fromBuild: leftFromBuild, bundled: bundled, nowMs: nowMs)
        }
        guard case .confirm = stage, ground, !airborne, !nodes.isEmpty else { return [] }
        self.health = health
        let names = nodes.map(\.node.logName).joined(separator: ",")
        stage = .verify
        deadlineOn = false
        sheet = progressSheet(step: BtrxOtaText.stepCheck, progress: nil, overall: nil)
        return [.log("BBOTA start nodes=\(names) bundled=\(BtrxOtaText.hex4(bundled))"), .verifyZip]
    }

    public mutating func zip(ok: Bool, nowMs: Int64) -> [BtrxOtaCommand] {
        guard case .verify = stage else { return [] }
        guard ok else { return finish(ok: false, message: BtrxOtaText.checksum, warn: nil, log: "BBOTA sha256 mismatch") }
        var cmds: [BtrxOtaCommand] = [.log("BBOTA sha256 ok"), .setListenIgnore]
        if recoveryPending {
            recoveryPending = false
            if recoverAny || nodes.first?.node == .desk {
                cmds.append(contentsOf: holdDesk())
                cmds.append(.closeDeskGatt)
            }
            cmds.append(contentsOf: enterTransfer(0, nowMs: nowMs))
            return cmds
        }
        cmds.append(contentsOf: enterStop(nowMs: nowMs))
        return cmds
    }

    public mutating func health(_ next: BtrxOtaHealth, nowMs: Int64) -> [BtrxOtaCommand] {
        let ack = health.stopCtrlAck
        health = next
        if ack { health.stopCtrlAck = true }
        switch stage {
        case .idle, .confirm, .finished:
            return []
        case .stopScan:
            return considerStop(nowMs: nowMs)
        case .rejoin(let index, var sawDown):
            if !recoverAny, nodes[index].node == .desk, !health.deskLinkReady {
                sawDown = true
                stage = .rejoin(index, true)
                sheet = progressSheet(step: BtrxOtaText.stepDeskLink, progress: nil, overall: BtrxOtaText.overall(index + 1, nodes.count))
                return []
            }
            stage = .rejoin(index, sawDown)
            return considerRejoin(index, sawDown: sawDown, nowMs: nowMs)
        default:
            return []
        }
    }

    public mutating func stopAck(nowMs: Int64) -> [BtrxOtaCommand] {
        guard case .stopScan = stage else { return [] }
        health.stopCtrlAck = true
        return considerStop(nowMs: nowMs)
    }

    public mutating func ack(_ ack: BtrxProtocol.DfuAck, nowMs: Int64) -> [BtrxOtaCommand] {
        let index: Int
        let expectOp: Int
        switch stage {
        case .arm(let i): index = i; expectOp = BtrxProtocol.dfuOpArm
        case .go(let i, _): index = i; expectOp = BtrxProtocol.dfuOpGo
        default: return []
        }
        let node = nodes[index].node
        guard ack.target == node.rawValue, ack.op == expectOp else { return [] }
        var cmds: [BtrxOtaCommand] = [.log("BBOTA \(node.logName) ack status=\(BtrxProtocol.dfuStatusName(ack.status))")]
        switch ack.status {
        case BtrxProtocol.dfuArmed where expectOp == BtrxProtocol.dfuOpArm:
            stage = .go(index, ack.token)
            bootloaderRisk = true
            armDeadline(nowMs, Self.ackTimeoutMs)
            sheet = progressSheet(step: BtrxOtaText.stepGo(node.title), progress: nil, overall: BtrxOtaText.overall(index + 1, nodes.count))
            cmds.append(.log(String(format: "BBOTA \(node.logName) arm token=0x%08x", ack.token)))
            cmds.append(.sendDfu(target: node.rawValue, op: BtrxProtocol.dfuOpGo, token: ack.token))
            if node == .desk { cmds.append(contentsOf: holdDesk()) }
            return cmds
        case BtrxProtocol.dfuRestarting where expectOp == BtrxProtocol.dfuOpGo:
            bootloaderRisk = true
            leftInBootloader = node
            leftFromBuild = nodes[index].build
            stage = .pause(index, ack.addr)
            armDeadline(nowMs, Self.bootloaderPauseMs)
            sheet = progressSheet(step: BtrxOtaText.stepFind(node.title), progress: nil, overall: BtrxOtaText.overall(index + 1, nodes.count))
            if node == .desk { cmds.append(.closeDeskGatt) }
            return cmds
        case BtrxProtocol.dfuBadRequest:
            cmds.append(contentsOf: failNode(index, message: BtrxOtaText.refused(node.title), nowMs: nowMs))
            return cmds
        case BtrxProtocol.dfuBadToken:
            if arms >= Self.maxArms {
                cmds.append(contentsOf: failNode(index, message: BtrxOtaText.refused(node.title), nowMs: nowMs))
                return cmds
            }
            cmds.append(contentsOf: beginArm(index, nowMs: nowMs))
            return cmds
        case BtrxProtocol.dfuBusy:
            if busyCount >= Self.maxArms || arms >= Self.maxArms {
                cmds.append(contentsOf: failNode(index, message: BtrxOtaText.busy(node.title), nowMs: nowMs))
                return cmds
            }
            busyCount += 1
            stage = .busyWait(index)
            armDeadline(nowMs, Self.busyWaitMs)
            sheet = progressSheet(step: BtrxOtaText.busy(node.title), progress: nil, overall: BtrxOtaText.overall(index + 1, nodes.count))
            return cmds
        case BtrxProtocol.dfuPortSilent:
            cmds.append(contentsOf: failNode(index, message: BtrxOtaText.portSilent, nowMs: nowMs))
            return cmds
        default:
            return []
        }
    }

    public mutating func bootloaderFound(nowMs: Int64) -> [BtrxOtaCommand] {
        guard case .find(let index) = stage else { return [] }
        return enterTransfer(index, nowMs: nowMs)
    }

    public mutating func dfuProgress(_ percent: Int, nowMs: Int64) -> [BtrxOtaCommand] {
        guard case .transfer(let index) = stage else { return [] }
        let clamped = min(100, max(0, percent))
        guard clamped != lastProgress else { return [] }
        lastProgress = clamped
        armDeadline(nowMs, Self.transferStallMs)
        let node = nodes[index].node
        let title = recoverAny ? "the board" : node.title
        let name = recoverAny ? "board" : node.logName
        sheet = progressSheet(step: BtrxOtaText.progress(title, clamped), progress: nil,
                              overall: BtrxOtaText.overall(index + 1, nodes.count))
        return [.log("BBOTA \(name) dfu progress=\(clamped)")]
    }

    public mutating func dfuFinished(nowMs: Int64) -> [BtrxOtaCommand] {
        guard case .transfer(let index) = stage else { return [] }
        bootloaderRisk = false
        rejoinDroneMark = health.droneHealthAtMs
        rejoinDeskMark = health.deskHealthAtMs
        let saw = nodes[index].node == .desk && !health.deskLinkReady && !recoverAny
        stage = .rejoin(index, saw)
        armDeadline(nowMs, Self.rejoinTimeoutMs)
        let node = nodes[index].node
        let step = recoverAny ? "Waiting for the board to come back." : (saw ? BtrxOtaText.stepDeskLink : BtrxOtaText.stepRejoin(node.title))
        sheet = progressSheet(step: step, progress: nil, overall: BtrxOtaText.overall(index + 1, nodes.count))
        var cmds = releaseDesk()
        cmds.append(contentsOf: [.watchRejoin, .releaseBootloader])
        return cmds
    }

    public mutating func dfuFailed(_ message: String, nowMs: Int64) -> [BtrxOtaCommand] {
        guard case .transfer(let index) = stage else { return [] }
        let text = message.isEmpty ? "The update failed." : message
        return failNode(index, message: text, nowMs: nowMs)
    }

    public mutating func tick(nowMs: Int64) -> [BtrxOtaCommand] {
        guard deadlineOn, nowMs >= deadline else { return [] }
        switch stage {
        case .stopScan:
            var cmds: [BtrxOtaCommand] = [.log("BBOTA stop_scan unconfirmed; continuing")]
            cmds.append(contentsOf: beginArm(pendingIndex, nowMs: nowMs))
            return cmds
        case .transfer(let index):
            let name = recoverAny ? "board" : nodes[index].node.logName
            var cmds: [BtrxOtaCommand] = [.abortTransfer, .log("BBOTA \(name) dfu stall")]
            let message = recoverAny ? "The board update stopped making progress." : BtrxOtaText.stalled(nodes[index].node.title)
            cmds.append(contentsOf: failNode(index, message: message, nowMs: nowMs))
            return cmds
        case .arm(let index), .go(let index, _):
            if timeouts >= 1 {
                return failNode(index, message: BtrxOtaText.noAnswer(nodes[index].node.title), nowMs: nowMs)
            }
            timeouts += 1
            return beginArm(index, nowMs: nowMs)
        case .busyWait(let index):
            return beginArm(index, nowMs: nowMs)
        case .pause(let index, _):
            stage = .find(index)
            armDeadline(nowMs, Self.bootloaderTimeoutMs)
            let node = nodes[index].node
            sheet = progressSheet(step: BtrxOtaText.stepFind(node.title), progress: nil, overall: BtrxOtaText.overall(index + 1, nodes.count))
            return [.findBootloader]
        case .find(let index):
            return failNode(index, message: BtrxOtaText.noBoot(nodes[index].node.title), nowMs: nowMs)
        case .rejoin(let index, _):
            return failNode(index, message: BtrxOtaText.noReport(nodes[index].node.title), nowMs: nowMs)
        default:
            deadlineOn = false
            return []
        }
    }

    /// Confirmation Cancel hides the sheet. Progress Cancel aborts between steps.
    public mutating func cancel() -> [BtrxOtaCommand] {
        switch stage {
        case .idle, .finished:
            return []
        case .confirm:
            recoveryConfirm = false
            stage = .idle
            sheet = .hidden
            return []
        case .verify, .stopScan, .busyWait, .arm:
            return finish(ok: false, message: BtrxOtaText.cancelled, warn: nil, log: "BBOTA cancelled")
        case .go, .pause, .find, .transfer:
            var cmds: [BtrxOtaCommand] = []
            if case .transfer = stage { cmds.append(.abortTransfer) }
            cmds.append(.releaseBootloader)
            let node = currentNode
            let warn = bootloaderRisk ? node.map { BtrxOtaText.bootloaderLeft($0.title) } : nil
            cmds.append(contentsOf: finish(ok: false, message: BtrxOtaText.cancelled, warn: warn, log: "BBOTA cancelled"))
            return cmds
        case .rejoin:
            return finish(ok: false, message: BtrxOtaText.cancelled, warn: nil, log: "BBOTA cancelled")
        }
    }

    /// Finish an update for a board already in the bootloader. Skips STOP, arm and go.
    /// `node` nil waits for whichever board next reports `bundled`.
    public mutating func startRecovery(node: BtrxOtaNode?, fromBuild: Int, bundled: Int, nowMs: Int64) -> [BtrxOtaCommand] {
        switch stage {
        case .idle, .finished, .confirm, .verify: break
        default: return []
        }
        self.bundled = bundled
        recoverAny = node == nil
        recoveryPending = true
        let itemNode = node ?? .desk
        nodes = [Item(node: itemNode, build: fromBuild)]
        succeeded = []
        pendingIndex = 0
        bootloaderRisk = true
        leftInBootloader = itemNode
        leftFromBuild = fromBuild
        ground = true
        stage = .verify
        sheet = progressSheet(step: BtrxOtaText.stepCheck, progress: nil, overall: nil)
        return [.log("BBOTA recovery start"), .verifyZip]
    }

    public mutating func close() -> [BtrxOtaCommand] {
        guard case .finished = stage else { return [] }
        stage = .idle
        sheet = .hidden
        return []
    }

    // MARK: steps

    private mutating func enterStop(nowMs: Int64) -> [BtrxOtaCommand] {
        health.stopCtrlAck = false
        needDeskStop = health.deskScanning == 1
        stage = .stopScan
        armDeadline(nowMs, Self.stopTimeoutMs)
        sheet = progressSheet(step: BtrxOtaText.stepStop, progress: nil, overall: nodes.isEmpty ? nil : BtrxOtaText.overall(pendingIndex + 1, nodes.count))
        var cmds: [BtrxOtaCommand] = []
        if health.starboardPresent || needDeskStop {
            cmds.append(.sendStop(desk: needDeskStop))
            cmds.append(.log("BBOTA stop_scan sent"))
        }
        if scanIsClear() {
            cmds.append(contentsOf: beginArm(pendingIndex, nowMs: nowMs))
        }
        return cmds
    }

    private mutating func considerStop(nowMs: Int64) -> [BtrxOtaCommand] {
        guard scanIsClear() else { return [] }
        return beginArm(pendingIndex, nowMs: nowMs)
    }

    private func scanIsClear() -> Bool {
        if health.starboardPresent {
            guard health.starboardScanning == 0 else { return false }
            if let port = health.portScanning, port != 0, !health.stopCtrlAck { return false }
        }
        if needDeskStop, health.deskScanning != 0 { return false }
        return true
    }

    private mutating func beginArm(_ index: Int, nowMs: Int64) -> [BtrxOtaCommand] {
        guard nodes.indices.contains(index) else {
            return finish(ok: false, message: BtrxOtaText.checksum, warn: nil, log: "BBOTA done ok=none fail=plan")
        }
        let node = nodes[index].node
        if readyBootloader == node {
            readyBootloader = nil
            bootloaderRisk = true
            leftInBootloader = node
            leftFromBuild = nodes[index].build
            var cmds: [BtrxOtaCommand] = [.log("BBOTA \(node.logName) already AdaDFU")]
            if node == .desk {
                cmds.append(contentsOf: holdDesk())
                cmds.append(.closeDeskGatt)
            }
            cmds.append(contentsOf: enterTransfer(index, nowMs: nowMs))
            return cmds
        }
        arms += 1
        stage = .arm(index)
        bootloaderRisk = false
        armDeadline(nowMs, Self.ackTimeoutMs)
        sheet = progressSheet(step: BtrxOtaText.stepArm(node.title), progress: nil, overall: BtrxOtaText.overall(index + 1, nodes.count))
        return [.log("BBOTA \(node.logName) arm"), .sendDfu(target: node.rawValue, op: BtrxProtocol.dfuOpArm, token: 0)]
    }

    private mutating func considerRejoin(_ index: Int, sawDown: Bool, nowMs: Int64) -> [BtrxOtaCommand] {
        if recoverAny {
            let builds = [health.portBuild, health.starboardBuild, health.deskBuild]
            if builds.contains(where: { $0 == bundled }) { return succeed(index, build: bundled, nowMs: nowMs) }
            return []
        }
        let item = nodes[index]
        // A fresh Desk Pod HEALTH with its build after the transfer counts, whether or not this
        // machine saw the link drop (a fast reconnect can hide the drop between snapshots).
        if item.node == .desk {
            guard health.deskLinkReady else { return [] }
        }
        guard sampleFresh(item.node) else { return [] }
        guard let build = reported(item.node), build != 0 else { return [] }
        if build == bundled {
            return succeed(index, build: build, nowMs: nowMs)
        }
        let rebooted = item.node == .desk ? sawDown : health.starboardScanning == 1
        if build == item.build && !rebooted { return [] }
        return failNode(index, message: BtrxOtaText.wrongBuild(item.node.title, build), nowMs: nowMs)
    }

    private func sampleFresh(_ node: BtrxOtaNode) -> Bool {
        switch node {
        case .desk: return health.deskHealthAtMs > rejoinDeskMark
        case .port, .starboard: return health.droneHealthAtMs > rejoinDroneMark
        }
    }

    private func reported(_ node: BtrxOtaNode) -> Int? {
        switch node {
        case .port: return health.portBuild
        case .starboard: return health.starboardBuild
        case .desk: return health.deskBuild
        }
    }

    private mutating func succeed(_ index: Int, build: Int, nowMs: Int64) -> [BtrxOtaCommand] {
        let node = nodes[index].node
        if leftInBootloader == node || recoverAny { leftInBootloader = nil }
        succeeded.append(node)
        let name = recoverAny ? "board" : node.logName
        var cmds: [BtrxOtaCommand] = [.log("BBOTA \(name) rejoined build=\(BtrxOtaText.hex4(build))")]
        let next = index + 1
        if next < nodes.count {
            pendingIndex = next
            resetAttempts()
            cmds.append(contentsOf: enterStop(nowMs: nowMs))
            return cmds
        }
        let okNames = succeeded.map(\.logName).joined(separator: ",")
        cmds.append(contentsOf: finish(ok: true, message: nil, warn: nil, log: "BBOTA done ok=\(okNames)"))
        return cmds
    }

    private mutating func failNode(_ index: Int, message: String, nowMs: Int64) -> [BtrxOtaCommand] {
        _ = nowMs
        var cmds: [BtrxOtaCommand] = []
        if bootloaderRisk { cmds.append(.releaseBootloader) }
        let okNames = succeeded.map(\.logName).joined(separator: ",")
        let fail = recoverAny ? "board" : nodes[index].node.logName
        let warn = bootloaderRisk && !recoverAny ? BtrxOtaText.bootloaderLeft(nodes[index].node.title) : nil
        cmds.append(contentsOf: finish(ok: false, message: message, warn: warn,
                                       log: "BBOTA done ok=\(okNames.isEmpty ? "none" : okNames) fail=\(fail)"))
        return cmds
    }

    private mutating func finish(ok: Bool, message: String?, warn: String?, log: String) -> [BtrxOtaCommand] {
        let released = releaseDesk()
        deadlineOn = false
        stage = .finished
        var lines: [String] = []
        if ok { lines.append(BtrxOtaText.done(bundled)) }
        if let message { lines.append(message) }
        lines.append(contentsOf: succeeded.map { BtrxOtaText.updated($0.title, bundled) })
        if let warn { lines.append(warn) }
        sheet = BtrxOtaSheet(mode: .finished, title: BtrxOtaText.title, lines: lines, step: "", progress: nil, overall: nil,
                             groundOn: ground, airborneReason: nil, startEnabled: false,
                             showsStart: false, showsCancel: false, showsClose: true)
        return released + [.log(log)]
    }

    private mutating func enterTransfer(_ index: Int, nowMs: Int64) -> [BtrxOtaCommand] {
        stage = .transfer(index)
        lastProgress = -1
        armDeadline(nowMs, Self.transferStallMs)
        let title = recoverAny ? "the board" : nodes[index].node.title
        sheet = progressSheet(step: BtrxOtaText.progress(title, 0), progress: nil,
                              overall: nodes.isEmpty ? nil : BtrxOtaText.overall(index + 1, nodes.count))
        return [.startTransfer]
    }

    private mutating func holdDesk() -> [BtrxOtaCommand] {
        guard !deskHeld else { return [] }
        deskHeld = true
        return [.log("BBOTA desk link hold"), .holdDeskLink]
    }

    private mutating func releaseDesk() -> [BtrxOtaCommand] {
        guard deskHeld else { return [] }
        deskHeld = false
        return [.log("BBOTA desk link release"), .releaseDeskLink]
    }

    private mutating func resetAttempts() {
        arms = 0
        timeouts = 0
        busyCount = 0
        lastProgress = -1
    }

    private mutating func armDeadline(_ now: Int64, _ ms: Int64) {
        deadline = now + ms
        deadlineOn = true
    }

    private var currentNode: BtrxOtaNode? {
        let index: Int?
        switch stage {
        case .arm(let i), .go(let i, _), .busyWait(let i), .pause(let i, _), .find(let i), .transfer(let i), .rejoin(let i, _):
            index = i
        default:
            index = nil
        }
        guard let index, nodes.indices.contains(index) else { return nil }
        return nodes[index].node
    }

    private func confirmSheet() -> BtrxOtaSheet {
        BtrxOtaSheet(mode: .confirm, title: BtrxOtaText.title, lines: confirmLines, step: "", progress: nil, overall: nil,
                     groundOn: ground, airborneReason: airborne ? BtrxOtaText.airborne : nil,
                     startEnabled: ground && !airborne && (recoveryConfirm || !nodes.isEmpty),
                     showsStart: true, showsCancel: true, showsClose: false)
    }

    private func progressSheet(step: String, progress: String?, overall: String?) -> BtrxOtaSheet {
        BtrxOtaSheet(mode: .progress, title: BtrxOtaText.title, lines: [], step: step, progress: progress, overall: overall,
                     groundOn: ground, airborneReason: nil, startEnabled: false,
                     showsStart: false, showsCancel: true, showsClose: false)
    }
}
