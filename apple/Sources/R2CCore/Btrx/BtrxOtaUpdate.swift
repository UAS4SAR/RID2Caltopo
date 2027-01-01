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
    public static let portBeforeStarboard = "Update the Port board before Starboard. Starboard first would leave Port unreachable over the air."
    public static let cancelled = "Update cancelled."
    public static let stepCheck = "Checking the bundled firmware."
    public static let adviceAda = "Use Finish update if it stays in update mode. Power-cycle it if it does not come back. Flash over USB if Finish update does not work."

    public static func hex4(_ v: Int) -> String { String(format: "0x%04x", v) }
    public static func refused(_ node: String) -> String { "The \(node) refused the update request." }
    public static func rejectedToken(_ node: String) -> String { "The \(node) rejected the update token." }
    public static func busy(_ node: String) -> String { "The \(node) is busy (scanning, pairing or calibration)." }
    public static func noAnswer(_ node: String) -> String { "No answer from the \(node)." }
    public static func noBoot(_ node: String) -> String { "Could not find the \(node) in update mode." }
    public static func progress(_ node: String, _ percent: Int, _ index: Int = 1, _ count: Int = 1) -> String {
        "Updating \(node) (\(index) of \(count)): \(percent)%"
    }
    public static func overall(_ index: Int, _ count: Int) -> String { "(\(index) of \(count))" }
    public static func noReport(_ node: String) -> String { "The \(node) did not report back after the update." }
    public static func wrongBuild(_ node: String, _ build: Int) -> String { "The \(node) reports \(hex4(build)) after the update." }
    public static func bootloaderLeft(_ node: String) -> String {
        "\(node) may be in update mode; power-cycle it if it does not come back. Use Finish update if it stays in update mode."
    }
    public static func stalled(_ node: String) -> String { "The \(node) update stopped making progress." }
    public static let recovery = "A board is in update mode (AdaDFU)."
    public static let finishUpdate = "Finish update"
    public static func done(_ build: Int) -> String { "All pods updated to \(hex4(build))." }
    /// A successful run that did not include every node, and did not prove the others are already current.
    public static let finished = "Update finished."
    public static func updated(_ node: String, _ build: Int) -> String { "\(node) updated to \(hex4(build))." }
    public static func stepStop(_ node: String, _ index: Int, _ count: Int) -> String {
        "Stopping Drone Pod scanning for \(node) (\(index) of \(count))."
    }
    public static func rowUpdate(_ node: String, _ from: Int, _ to: Int) -> String { "\(node) firmware \(hex4(from)) -> \(hex4(to))" }
    public static func rowUsb(_ node: String, _ from: Int) -> String {
        "\(node) firmware \(hex4(from)): update over USB required (build >= 0x0119 needed for over-the-air)"
    }
    public static func stepArm(_ node: String, _ index: Int = 1, _ count: Int = 1) -> String {
        "Asking the \(node) to prepare the update (\(index) of \(count))."
    }
    public static func stepGo(_ node: String, _ index: Int = 1, _ count: Int = 1) -> String {
        "Starting the \(node) update (\(index) of \(count))."
    }
    public static func stepFind(_ node: String, _ index: Int = 1, _ count: Int = 1) -> String {
        "Looking for the \(node) in update mode (\(index) of \(count))."
    }
    public static func stepRejoin(_ node: String, _ index: Int = 1, _ count: Int = 1) -> String {
        "Waiting for the \(node) to report back (\(index) of \(count))."
    }
    public static func stepDeskLink(_ index: Int = 1, _ count: Int = 1) -> String {
        "Waiting for the Desk Pod to reconnect (\(index) of \(count))."
    }
    public static func stepLink(_ node: String, _ index: Int, _ count: Int) -> String {
        "Waiting for the Desk Pod link for \(node) (\(index) of \(count))."
    }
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
    case sendStart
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
    public static let stopSettleMs: Int64 = 1_500
    /// Drone-board settle. A missing CTRL_ACK does not block the arm.
    public static let stopTimeoutMs: Int64 = 1_500
    public static let deskStopTimeoutMs: Int64 = 10_000
    public static let bootloaderTimeoutMs: Int64 = 30_000
    public static let rejoinTimeoutMs: Int64 = 120_000
    public static let linkWaitMs: Int64 = 120_000
    public static let busyWaitMs: Int64 = 2_000
    public static let busyBudgetMs: Int64 = 60_000
    public static let portRetryMs: Int64 = 5_000
    public static let tokenValidMs: Int64 = 30_000
    public static let bootloaderPauseMs: Int64 = 2_000
    public static let transferStallMs: Int64 = 45_000
    public static let maxArms = 3
    public static let maxBusy = 10
    public static let maxTransfer = 3
    public static let maxPort = 3
    public static let maxBootRetry = 2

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
        case linkWait(Int)
        case finished
    }

    private var stage = Stage.idle
    private var bundled = 0
    /// Build 488: the bundled build of this run.
    public var bundledBuild: Int { bundled }
    private var ground = false
    private var airborne = false
    private var confirmLines: [String] = []
    private var nodes: [Item] = []
    private var pendingIndex = 0
    private var succeeded: [BtrxOtaNode] = []
    private var health = BtrxOtaHealth()
    private var needDeskStop = false
    private var starboardStopped = false
    private var deadlineOn = false
    private var deadline: Int64 = 0
    private var arms = 0
    private var timeouts = 0
    private var armTimeouts = 0
    private var goTries = 0
    private var goLost = 0
    private var portSilentCount = 0
    private var transferTries = 0
    private var bootScans = 0
    private var bootRetries = 0
    private var oldRetries = 0
    private var busyCount = 0
    private var nodeStartedAt: Int64 = 0
    private var armedAt: Int64 = 0
    private var sentArm = false
    private var sawOldApp = false
    private var rejoinSawAda = false
    private var linkDownAt: Int64 = 0
    private var leftNotedDroneAt: Int64 = 0
    private var leftNotedDeskAt: Int64 = 0
    private var failedAt: Int? = nil
    private var failedText = ""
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
        nodes = Self.ordered(rows.filter { $0.action == .update }.map { Item(node: $0.node, build: $0.build) })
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
        if case .confirm = stage {
            sheet = confirmSheet()
            return []
        }
        guard on, !sentArm else { return [] }
        switch stage {
        case .stopScan:
            guard pendingIndex < nodes.count, nodes[pendingIndex].node != .desk else { return [] }
            return failNode(pendingIndex, message: BtrxOtaText.airborne, nowMs: 0)
        case .linkWait(let index):
            guard nodes[index].node != .desk else { return [] }
            return failNode(index, message: BtrxOtaText.airborne, nowMs: 0)
        default:
            return []
        }
    }

    /// The same AdaDFU is advertising during rejoin. The transfer is retried when rejoin times out.
    public mutating func noteBootloaderSeen() {
        if case .rejoin = stage { rejoinSawAda = true }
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
        if readyBootloader == nil || readyBootloader != leftInBootloader {
            leftInBootloader = nil
        }
        nodes = Self.ordered(nodes)
        if starboardBlockedByPort() {
            stage = .finished
            sheet = BtrxOtaSheet(mode: .finished, title: BtrxOtaText.title, lines: [BtrxOtaText.portBeforeStarboard],
                                 step: "", progress: nil, overall: nil, groundOn: ground, airborneReason: nil,
                                 startEnabled: false, showsStart: false, showsCancel: false, showsClose: true)
            return [.log("BBOTA start refused: port before starboard")]
        }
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
        let wasReady = health.deskLinkReady
        let ack = health.stopCtrlAck
        health = next
        if ack { health.stopCtrlAck = true }
        clearStaleBootloader()
        if !health.deskLinkReady && wasReady, let dropped = onLinkLost(nowMs: nowMs) {
            return dropped
        }
        if health.deskLinkReady, case .linkWait(let index) = stage {
            return resumeAfterLink(index, nowMs: nowMs)
        }
        switch stage {
        case .idle, .confirm, .finished, .linkWait:
            return []
        case .stopScan:
            return considerStop(nowMs: nowMs)
        case .find(let index):
            noteOldApp(index)
            return []
        case .rejoin(let index, var sawDown):
            if !health.deskLinkReady, nodes[index].node != .desk, !recoverAny {
                if linkDownAt == 0 { linkDownAt = nowMs }
                return []
            }
            if !recoverAny, nodes[index].node == .desk, !health.deskLinkReady {
                sawDown = true
                stage = .rejoin(index, true)
                sheet = progressSheet(step: BtrxOtaText.stepDeskLink(index + 1, nodes.count), progress: nil, overall: nil)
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
        if needDeskStop { return considerStop(nowMs: nowMs) }
        return [.log("BBOTA stop_scan ack")] + beginArm(pendingIndex, nowMs: nowMs)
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
            armedAt = nowMs
            armTimeouts = 0
            goTries = 1
            stage = .go(index, ack.token)
            bootloaderRisk = true
            armDeadline(nowMs, Self.ackTimeoutMs)
            sheet = progressSheet(step: BtrxOtaText.stepGo(node.title, index + 1, nodes.count), progress: nil, overall: nil)
            cmds.append(.log(String(format: "BBOTA \(node.logName) arm token=0x%08x", ack.token)))
            cmds.append(.sendDfu(target: node.rawValue, op: BtrxProtocol.dfuOpGo, token: ack.token))
            if node == .desk { cmds.append(contentsOf: holdDesk()) }
            return cmds
        case BtrxProtocol.dfuRestarting where expectOp == BtrxProtocol.dfuOpGo:
            bootloaderRisk = true
            leftInBootloader = node
            leftFromBuild = nodes[index].build
            leftNotedDroneAt = health.droneHealthAtMs
            leftNotedDeskAt = health.deskHealthAtMs
            sawOldApp = false
            bootScans = 0
            stage = .pause(index, ack.addr)
            armDeadline(nowMs, Self.bootloaderPauseMs)
            sheet = progressSheet(step: BtrxOtaText.stepFind(node.title, index + 1, nodes.count), progress: nil, overall: nil)
            if node == .desk { cmds.append(.closeDeskGatt) }
            return cmds
        case BtrxProtocol.dfuBadRequest:
            cmds.append(contentsOf: failNode(index, message: BtrxOtaText.refused(display(node)), nowMs: nowMs))
            return cmds
        case BtrxProtocol.dfuBadToken:
            let n = arms
            cmds.append(.log("BBOTA \(node.logName) token retry=\(n)"))
            if n >= Self.maxArms {
                cmds.append(contentsOf: failNode(index, message: BtrxOtaText.rejectedToken(display(node)), nowMs: nowMs))
                return cmds
            }
            cmds.append(contentsOf: beginArm(index, nowMs: nowMs))
            return cmds
        case BtrxProtocol.dfuBusy:
            let stepName = expectOp == BtrxProtocol.dfuOpGo ? "go" : "arm"
            busyCount += 1
            cmds.append(.log("BBOTA \(node.logName) \(stepName) busy retry=\(busyCount)"))
            if busyCount > Self.maxBusy || nowMs - nodeStartedAt >= Self.busyBudgetMs {
                cmds.append(contentsOf: failNode(index, message: BtrxOtaText.busy(display(node)), nowMs: nowMs))
                return cmds
            }
            if node != .desk { cmds.append(.sendStop(desk: false)) }
            stage = .busyWait(index)
            armDeadline(nowMs, Self.busyWaitMs)
            sheet = progressSheet(step: BtrxOtaText.busy(display(node)), progress: nil, overall: nil)
            return cmds
        case BtrxProtocol.dfuPortSilent:
            portSilentCount += 1
            cmds.append(.log("BBOTA \(node.logName) arm port_silent retry=\(portSilentCount)"))
            if portSilentCount >= Self.maxPort {
                cmds.append(contentsOf: failNode(index, message: BtrxOtaText.portSilent, nowMs: nowMs))
                return cmds
            }
            stage = .busyWait(index)
            armDeadline(nowMs, Self.portRetryMs)
            sheet = progressSheet(step: BtrxOtaText.portSilent, progress: nil, overall: nil)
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
        sheet = progressSheet(step: BtrxOtaText.progress(title, clamped, index + 1, nodes.count), progress: nil, overall: nil)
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
        rejoinSawAda = false
        linkDownAt = health.deskLinkReady ? 0 : nowMs
        let step = recoverAny ? "Waiting for the board to report back." : (saw ? BtrxOtaText.stepDeskLink(index + 1, nodes.count) : BtrxOtaText.stepRejoin(node.title, index + 1, nodes.count))
        sheet = progressSheet(step: step, progress: nil, overall: nil)
        var cmds = releaseDesk()
        cmds.append(contentsOf: [.watchRejoin, .releaseBootloader])
        return cmds
    }

    public mutating func dfuFailed(_ message: String, nowMs: Int64) -> [BtrxOtaCommand] {
        guard case .transfer(let index) = stage else { return [] }
        let text = message.isEmpty ? "The update failed." : message
        return retryTransfer(index, reason: "connect", error: text, nowMs: nowMs)
    }

    public mutating func tick(nowMs: Int64) -> [BtrxOtaCommand] {
        guard deadlineOn, nowMs >= deadline else { return [] }
        switch stage {
        case .stopScan:
            var cmds: [BtrxOtaCommand] = [.log("BBOTA stop_scan unconfirmed; continuing")]
            cmds.append(contentsOf: beginArm(pendingIndex, nowMs: nowMs))
            return cmds
        case .transfer(let index):
            return retryTransfer(index, reason: "stall", error: nil, nowMs: nowMs)
        case .arm(let index):
            armTimeouts += 1
            if armTimeouts >= Self.maxArms {
                return failNode(index, message: BtrxOtaText.noAnswer(display(nodes[index].node)), nowMs: nowMs)
            }
            return [.log("BBOTA \(nodes[index].node.logName) arm timeout retry=\(armTimeouts)")] + beginArm(index, nowMs: nowMs)
        case .go(let index, let token):
            let lost = nowMs - armedAt >= Self.tokenValidMs || goTries >= Self.maxArms
            if !lost {
                goTries += 1
                armDeadline(nowMs, Self.ackTimeoutMs)
                return [.log("BBOTA \(nodes[index].node.logName) go timeout retry=\(goTries - 1)"),
                        .sendDfu(target: nodes[index].node.rawValue, op: BtrxProtocol.dfuOpGo, token: token)]
            }
            goLost += 1
            return [.log("BBOTA \(nodes[index].node.logName) go lost retry=\(goLost)")] + (
                goLost >= Self.maxArms
                    ? failNode(index, message: BtrxOtaText.noAnswer(display(nodes[index].node)), nowMs: nowMs)
                    : beginArm(index, nowMs: nowMs)
            )
        case .busyWait(let index):
            if nowMs - nodeStartedAt >= Self.busyBudgetMs, busyCount > 0 {
                return failNode(index, message: BtrxOtaText.busy(display(nodes[index].node)), nowMs: nowMs)
            }
            return beginArm(index, nowMs: nowMs)
        case .pause(let index, _):
            stage = .find(index)
            bootScans = 1
            armDeadline(nowMs, Self.bootloaderTimeoutMs)
            let node = nodes[index].node
            sheet = progressSheet(step: BtrxOtaText.stepFind(display(node), index + 1, nodes.count), progress: nil, overall: nil)
            return [.findBootloader]
        case .find(let index):
            if sawOldApp && bootRetries < Self.maxBootRetry {
                bootRetries += 1
                return [.log("BBOTA \(nodes[index].node.logName) boot old retry=\(bootRetries)")] + enterStop(nowMs: nowMs)
            }
            if bootScans < 2 {
                bootScans += 1
                armDeadline(nowMs, Self.bootloaderTimeoutMs)
                return [.log("BBOTA \(nodes[index].node.logName) boot rescan=\(bootScans)"), .findBootloader]
            }
            return failNode(index, message: BtrxOtaText.noBoot(display(nodes[index].node)), nowMs: nowMs)
        case .rejoin(let index, _):
            if !health.deskLinkReady, nodes[index].node != .desk, !recoverAny {
                if linkDownAt == 0 { linkDownAt = nowMs }
                if nowMs - linkDownAt >= Self.linkWaitMs {
                    return failNode(index, message: linkLost(index), nowMs: nowMs)
                }
                armDeadline(nowMs, Self.linkWaitMs)
                return []
            }
            if rejoinSawAda {
                return [.log("BBOTA \(nodes[index].node.logName) rejoin adadfu")] + retryTransfer(index, reason: "rejoin", error: nil, nowMs: nowMs)
            }
            let who = recoverAny ? "the board" : nodes[index].node.title
            return failNode(index, message: BtrxOtaText.noReport(who), nowMs: nowMs)
        case .linkWait(let index):
            return failNode(index, message: linkLost(index), nowMs: nowMs)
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
        case .verify, .stopScan, .busyWait, .arm, .linkWait:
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
        guard nodes.indices.contains(pendingIndex) else {
            return finish(ok: false, message: BtrxOtaText.checksum, warn: nil, log: "BBOTA done ok=none fail=plan")
        }
        if nodeStartedAt == 0 { nodeStartedAt = nowMs }
        let node = nodes[pendingIndex].node
        sentArm = false
        armTimeouts = 0
        goTries = 0
        goLost = 0
        portSilentCount = 0
        sawOldApp = false
        health.stopCtrlAck = false
        if node != .desk && airborne {
            return failNode(pendingIndex, message: BtrxOtaText.airborne, nowMs: nowMs)
        }
        if !health.deskLinkReady {
            return enterLinkWait(pendingIndex, nowMs: nowMs)
        }
        let place = BtrxOtaText.stepStop(display(node), pendingIndex + 1, nodes.count)
        if node == .desk {
            needDeskStop = health.deskScanning == 1
            if !needDeskStop { return beginArm(pendingIndex, nowMs: nowMs) }
            starboardStopped = true
            stage = .stopScan
            armDeadline(nowMs, Self.deskStopTimeoutMs)
            sheet = progressSheet(step: place, progress: nil, overall: nil)
            return [.sendStop(desk: true), .log("BBOTA stop_scan sent")]
        }
        needDeskStop = false
        starboardStopped = true
        stage = .stopScan
        armDeadline(nowMs, Self.stopSettleMs)
        sheet = progressSheet(step: place, progress: nil, overall: nil)
        return [.sendStop(desk: false), .log("BBOTA stop_scan sent")]
    }

    private mutating func considerStop(nowMs: Int64) -> [BtrxOtaCommand] {
        guard needDeskStop, health.deskScanning == 0 else { return [] }
        return beginArm(pendingIndex, nowMs: nowMs)
    }

    private mutating func beginArm(_ index: Int, nowMs: Int64) -> [BtrxOtaCommand] {
        guard nodes.indices.contains(index) else {
            return finish(ok: false, message: BtrxOtaText.checksum, warn: nil, log: "BBOTA done ok=none fail=plan")
        }
        let node = nodes[index].node
        if node != .desk && airborne {
            return failNode(index, message: BtrxOtaText.airborne, nowMs: nowMs)
        }
        if !health.deskLinkReady {
            return enterLinkWait(index, nowMs: nowMs)
        }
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
        sentArm = true
        stage = .arm(index)
        bootloaderRisk = false
        armDeadline(nowMs, Self.ackTimeoutMs)
        sheet = progressSheet(step: BtrxOtaText.stepArm(display(node), index + 1, nodes.count), progress: nil, overall: nil)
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
        if build == item.build {
            oldRetries += 1
            if oldRetries > 1 {
                return failNode(index, message: BtrxOtaText.wrongBuild(display(item.node), build), nowMs: nowMs)
            }
            return [.log("BBOTA \(item.node.logName) rejoin old retry=\(oldRetries)")] + enterStop(nowMs: nowMs)
        }
        return failNode(index, message: BtrxOtaText.wrongBuild(display(item.node), build), nowMs: nowMs)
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
        if node == .starboard { starboardStopped = false }
        if leftInBootloader == node || recoverAny { leftInBootloader = nil }
        succeeded.append(node)
        let name = recoverAny ? "board" : node.logName
        var cmds: [BtrxOtaCommand] = [.log("BBOTA \(name) rejoined build=\(BtrxOtaText.hex4(build))")]
        let next = index + 1
        if next < nodes.count {
            pendingIndex = next
            resetAttempts()
            nodeStartedAt = 0
            cmds.append(contentsOf: enterStop(nowMs: nowMs))
            return cmds
        }
        let okNames = succeeded.map(\.logName).joined(separator: ",")
        cmds.append(contentsOf: finish(ok: true, message: nil, warn: nil, log: "BBOTA done ok=\(okNames)"))
        return cmds
    }

    private mutating func failNode(_ index: Int, message: String, nowMs: Int64) -> [BtrxOtaCommand] {
        _ = nowMs
        failedAt = index
        failedText = message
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
        var resume: [BtrxOtaCommand] = []
        if starboardStopped {
            starboardStopped = false
            resume = [.sendStart, .log("BBOTA start_scan sent")]
        }
        deadlineOn = false
        stage = .finished
        var lines: [String] = []
        if ok { lines.append(successHeadline()) }
        if let message { lines.append(message) }
        if ok || failedAt != nil, !nodes.isEmpty { lines.append(contentsOf: summaryLines()) }
        if let warn { lines.append(warn) }
        sheet = BtrxOtaSheet(mode: .finished, title: BtrxOtaText.title, lines: lines, step: "", progress: nil, overall: nil,
                             groundOn: ground, airborneReason: nil, startEnabled: false,
                             showsStart: false, showsCancel: false, showsClose: true)
        return released + resume + [.log(log)]
    }

    /// "All pods updated" only when this run included every node, or each node left out already
    /// reports the bundled build or newer. A nameless recovery does not count as covering Desk Pod.
    /// Build 0 is unknown and is not current.
    private func successHeadline() -> String {
        claimAllUpdated() ? BtrxOtaText.done(bundled) : BtrxOtaText.finished
    }

    private func claimAllUpdated() -> Bool {
        if recoverAny {
            return BtrxOtaNode.allCases.allSatisfy { knownCurrent($0) }
        }
        let ran = Set(nodes.map(\.node))
        if ran.count >= BtrxOtaNode.allCases.count { return true }
        return BtrxOtaNode.allCases.allSatisfy { ran.contains($0) || knownCurrent($0) }
    }

    private func knownCurrent(_ node: BtrxOtaNode) -> Bool {
        guard let build = reported(node), build != 0 else { return false }
        return build >= bundled
    }

    private func summaryLines() -> [String] {
        nodes.enumerated().map { i, item in
            let title = recoverAny ? "A board" : item.node.title
            if succeeded.contains(item.node) {
                return "\(title) updated to \(BtrxOtaText.hex4(bundled))."
            }
            if failedAt == i {
                if bootloaderRisk {
                    return "\(title) not updated: still \(BtrxOtaText.hex4(item.build)), in update mode (AdaDFU). \(BtrxOtaText.adviceAda)"
                }
                return "\(title) not updated: \(failedText)"
            }
            return "\(title) not updated: not started."
        }
    }

    private mutating func enterTransfer(_ index: Int, nowMs: Int64) -> [BtrxOtaCommand] {
        stage = .transfer(index)
        lastProgress = -1
        armDeadline(nowMs, Self.transferStallMs)
        let title = recoverAny ? "the board" : nodes[index].node.title
        let count = max(nodes.count, 1)
        sheet = progressSheet(step: BtrxOtaText.progress(title, 0, index + 1, count), progress: nil, overall: nil)
        return [.startTransfer]
    }

    private mutating func retryTransfer(_ index: Int, reason: String, error: String?, nowMs: Int64) -> [BtrxOtaCommand] {
        transferTries += 1
        let name = recoverAny ? "board" : nodes[index].node.logName
        var cmds: [BtrxOtaCommand] = [.abortTransfer, .log("BBOTA \(name) transfer \(reason) retry=\(transferTries)")]
        if transferTries >= Self.maxTransfer {
            let text: String
            if reason == "stall" {
                text = recoverAny ? "The board update stopped making progress." : BtrxOtaText.stalled(nodes[index].node.title)
            } else if let error, !error.isEmpty {
                text = error
            } else {
                text = recoverAny ? "The board update stopped making progress." : BtrxOtaText.stalled(nodes[index].node.title)
            }
            cmds.append(contentsOf: failNode(index, message: text, nowMs: nowMs))
            return cmds
        }
        cmds.append(contentsOf: enterTransfer(index, nowMs: nowMs))
        return cmds
    }

    private mutating func enterLinkWait(_ index: Int, nowMs: Int64) -> [BtrxOtaCommand] {
        stage = .linkWait(index)
        armDeadline(nowMs, Self.linkWaitMs)
        let title = recoverAny ? "the board" : nodes[index].node.title
        sheet = progressSheet(step: BtrxOtaText.stepLink(title, index + 1, nodes.count), progress: nil, overall: nil)
        let name = recoverAny ? "board" : nodes[index].node.logName
        return [.log("BBOTA \(name) link wait")]
    }

    private mutating func resumeAfterLink(_ index: Int, nowMs: Int64) -> [BtrxOtaCommand] {
        pendingIndex = index
        let name = recoverAny ? "board" : nodes[index].node.logName
        return [.log("BBOTA \(name) link back")] + enterStop(nowMs: nowMs)
    }

    /// Non-nil when the drop was handled. Nil means this stage does not wait on the Desk Pod link.
    private mutating func onLinkLost(nowMs: Int64) -> [BtrxOtaCommand]? {
        switch stage {
        case .stopScan:
            return enterLinkWait(pendingIndex, nowMs: nowMs)
        case .arm(let index), .go(let index, _), .busyWait(let index):
            return enterLinkWait(index, nowMs: nowMs)
        case .rejoin:
            if linkDownAt == 0 { linkDownAt = nowMs }
            return nil
        default:
            return nil
        }
    }

    private mutating func noteOldApp(_ index: Int) {
        let item = nodes[index]
        guard let build = reported(item.node), build == item.build else { return }
        let fresh = item.node == .desk ? health.deskHealthAtMs > leftNotedDeskAt : health.droneHealthAtMs > leftNotedDroneAt
        if fresh { sawOldApp = true }
    }

    private mutating func clearStaleBootloader() {
        guard let left = leftInBootloader else { return }
        let fresh = left == .desk ? health.deskHealthAtMs > leftNotedDeskAt : health.droneHealthAtMs > leftNotedDroneAt
        guard fresh, let build = reported(left), build != 0 else { return }
        if currentNode == left {
            switch stage {
            case .go, .pause, .find, .transfer, .rejoin:
                return
            default:
                break
            }
        }
        leftInBootloader = nil
    }

    private func display(_ node: BtrxOtaNode) -> String {
        recoverAny ? "the board" : node.title
    }

    private func linkLost(_ index: Int) -> String {
        let who = recoverAny ? "The board" : "The \(nodes[index].node.title)"
        return "\(who) was not updated: the Desk Pod link did not return. Move closer to the Desk Pod and try again."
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
        armTimeouts = 0
        goTries = 0
        goLost = 0
        portSilentCount = 0
        transferTries = 0
        bootRetries = 0
        oldRetries = 0
        busyCount = 0
        sentArm = false
        lastProgress = -1
    }

    private mutating func armDeadline(_ now: Int64, _ ms: Int64) {
        deadline = now + ms
        deadlineOn = true
    }

    /// Node the bootloader scan should bind to. Nil while idle.
    public var activeNode: BtrxOtaNode? { currentNode }

    private var currentNode: BtrxOtaNode? {
        let index: Int?
        switch stage {
        case .arm(let i), .go(let i, _), .busyWait(let i), .pause(let i, _), .find(let i), .transfer(let i), .rejoin(let i, _), .linkWait(let i):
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

    /// Port (Pod B) before starboard (Pod A) before the Desk Pod. 0x0120 raises the inter-board cable baud.
    private static func ordered(_ items: [Item]) -> [Item] {
        if CoreFlags.btrxProtocol, let order = R2cNative.otaOrderedNodes(items.map { UInt8($0.node.rawValue) }) {
            var left = items
            var out: [Item] = []
            for wire in order {
                if let i = left.firstIndex(where: { UInt8($0.node.rawValue) == wire }) {
                    out.append(left.remove(at: i))
                }
            }
            return out
        }
        return items.sorted { rank($0.node) < rank($1.node) }
    }

    private static func rank(_ node: BtrxOtaNode) -> Int {
        switch node {
        case .port: return 0
        case .starboard: return 1
        case .desk: return 2
        }
    }

    /// Starboard OTA is refused unless port is in this run or already at the bundled build.
    private func starboardBlockedByPort() -> Bool {
        if CoreFlags.btrxProtocol, let rust = R2cNative.otaStarboardBlocked(nodes: nodes.map { UInt8($0.node.rawValue) }, portBuild: health.portBuild.map { UInt16(truncatingIfNeeded: $0) }, bundled: UInt16(truncatingIfNeeded: bundled)) {
            return rust
        }
        if !nodes.contains(where: { $0.node == .starboard }) { return false }
        if nodes.contains(where: { $0.node == .port }) { return false }
        guard let port = health.portBuild else { return true }
        return port < bundled
    }

    private func progressSheet(step: String, progress: String?, overall: String?) -> BtrxOtaSheet {
        BtrxOtaSheet(mode: .progress, title: BtrxOtaText.title, lines: [], step: step, progress: progress, overall: overall,
                     groundOn: ground, airborneReason: nil, startEnabled: false,
                     showsStart: false, showsCancel: true, showsClose: false)
    }
}

/// Build 488: the recovery watch after a failed or cancelled OTA ends when the watched node is back in normal mode.
public enum BtrxOtaRecovery {
    /// The Desk Pod link is READY and a Desk Pod HEALTH arrived (Desk Pod watched), or the watched node's build
    /// is at least the bundled build.
    public static func backInNormalMode(
        node: BtrxOtaNode?,
        linkReady: Bool,
        deskHealthSeen: Bool,
        deskBuild: Int?,
        portBuild: Int?,
        starboardBuild: Int?,
        bundled: Int
    ) -> Bool {
        func updated(_ build: Int?) -> Bool {
            guard let build, bundled > 0 else { return false }
            return build >= bundled
        }
        switch node {
        case .desk: return (linkReady && deskHealthSeen) || updated(deskBuild)
        case .port: return updated(portBuild)
        case .starboard: return updated(starboardBuild)
        case nil: return updated(deskBuild) && updated(portBuild) && updated(starboardBuild)
        }
    }
}
