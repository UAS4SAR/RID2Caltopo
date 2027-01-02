import Foundation

/// Pre-flight readiness (RC-31). Pure: no radio, disk, or UI. Same check ids, numbers, and
/// sentences as Android's BtrxReadiness. Unknown checks still inside the pair grace are not
/// fails. Advisories never block ``Report/ready``. Does not block takeoff, arming, or the link.
public enum BtrxReadiness {
    public static let readyBadge = "BTRX ready"
    public static let notReadyTitle = "BTRX is not ready for flight"
    public static let graceMs: Int64 = 3_000
    public static let steerFreshS = 10.0
    public static let yawStaleS = 3.0
    public static let linkWeakRssi = -110
    public static let cableStaleS = 10
    /// Drone Pod HEALTH older than this makes `imu_ok` unknown. HEALTH is about once a minute.
    public static let healthStaleS = 150.0
    public static let firmwareCal = 0x0102
    public static let firmwareHealth = 0x010F
    public static let deskFirmwareMin = 0x0100
    /// Checks that can offer Calibrate IMU. `imu_roll` only while the uncalibrated sentence is showing
    /// (the in-flight advisory and the on-ground calibrated fail do not). Compass has its own button.
    public static let calibrateIds: Set<String> = ["imu_mount", "imu_roll", "imu_remount"]
    public static let advisoryTitle = "BTRX advisory"

    public static let deskLinkShort = "Desk Pod not connected"
    public static let deskLinkText = "Desk Pod not connected. Turn the Desk Pod on and wait until the link is ready."
    /// Desk Pod was READY earlier this session and is not READY now.
    public static let deskLinkLostText = "Desk Pod link lost. Reconnecting..."
    public static let podPairShort = "no Drone Pod"
    public static let podPairText = "No Drone Pod is paired. Pair or adopt the Drone Pod on the Desk Pod screen before flight."
    public static let firmwareShort = "pod firmware too old"
    /// Map chip when the paired pod is older than build 0x0111.
    public static let podFirmwareShort = "Pod firmware too old"
    public static let firmwareOldShort = "pod firmware older than 0x010f"
    public static let deskFirmwareShort = "Desk Pod firmware too old"
    public static let imuOkShort = "IMU not answering"
    public static let imuOkText = "The Drone Pod IMU is not answering. Bearings cannot use attitude. Check the IMU board."
    public static let imuMountShort = "IMU not calibrated"
    public static let imuMountText = "Drone Pod IMU is not calibrated (mount). Bearings will be less accurate. On the Desk Pod screen, set the pod level and still, tap Calibrate, then tip the starboard side down 15–30° when asked. Do this once after the lid goes on, and again if the IMU board is refitted. Motors off, on the bench — not in flight."
    public static let imuRemountShort = "repeat IMU mount cal"
    public static let imuRemountText = "The Drone Pod asks you to repeat the level and starboard steps (the chip's accelerometer offsets moved). Use Calibrate on the Desk Pod screen."
    public static let imuRollShort = "pod roll looks wrong"
    /// Uncalibrated (or not-yet-known) roll sentence. A calibrated mount uses the ground or flight sentence.
    public static let imuRollText = "Drone Pod roll looks wrong (IMU not calibrated?). Roll is ignored for bearings. Calibrate the IMU on the Desk Pod screen: pod level and still, tap Calibrate, then tip the starboard side down 15–30° when asked."
    public static let rollIgnoredShort = "pod roll ignored"
    public static let rollFlightText = "Drone Pod roll data unusable in flight (likely vibration); bearings use heading only. Recalibrating won't fix this."
    public static let rollGroundText = "Drone Pod roll data looks wrong with the aircraft on the ground (pod loose or tipped?). Check the pod is fitted flat and still. Recalibrating is only needed if the IMU board was refitted."
    public static let headingShort = "no aircraft heading"
    public static let headingNoVideo = "No heading from the aircraft: no live drone video is on. Open the live stream of the drone carrying the Drone Pod; bearings need that heading."
    public static let headingNoDesignator = "No heading from the aircraft. On the live stream of the drone carrying the Drone Pod, tap \"Drone Pod is on this drone\"."
    public static let headingNoYaw = "No heading from the aircraft (the live video has no yaw). Keep that camera stream on; bearings need that heading."
    public static let scanNoAckShort = "scan not confirmed"
    public static let scanNoAckText = "The Drone Pod did not confirm the scanning change; it may still scan the other way. On the Desk Pod screen, turn Active scanning on and wait for the pod to confirm."
    public static let scanRefusedShort = "scan refused"
    public static let scanRefusedText = "The Drone Pod refused the scanning change. On the Desk Pod screen, turn Active scanning on again."
    public static let scanOffShort = "active scan off"
    public static let scanOffText = "The Drone Pod is not using active scanning, so some Remote ID advertisements may be missed. On the Desk Pod screen, turn Active scanning on and wait for the pod to confirm."
    public static let scanMismatchShort = "scan mismatch"
    public static let scanMismatchText = "The Drone Pod reports active scanning, not the passive scanning you chose."
    public static let mutesShort = "pod mute not accepted"
    public static let linkShort = "no Drone Pod reports"
    public static let linkYetText = "No reports from the Drone Pod yet. Check that the Drone Pod is on, in range of the Desk Pod, and paired."
    public static let linkWeakShort = "radio link weak"
    public static let cableShort = "pod boards not talking"
    public static let cableText = "The Drone Pod's port board (IMU) is not answering the starboard board. Check the cable between the two boards."
    public static let clockShort = "pod clock not synced"
    public static let clockText = "The Drone Pod clock is not synced to the Desk Pod. Bearings may be mistimed. Wait a few seconds; if it stays unsynced, re-pair the pods."
    public static let compassShort = "compass not calibrated"
    public static let compassText = "Drone Pod compass is not calibrated. On the Desk Pod screen, start a compass session with the pod fitted to the drone, outdoors, motors off, away from vehicles and steel, then slowly turn the drone through figure-eights and quarter turns until it saves (about 2 minutes)."
    public static let compassLiveShort = "compass disturbed"
    public static let compassAirText = "Drone Pod compass reading is disturbed in flight (motors and battery). Heading from the drone video is used for bearings."
    public static let compassGroundText = "Drone Pod compass reading is disturbed here. Move away from vehicles and steel. Heading from the drone video is used for bearings either way."

    /// The sentence ``BtrxDirectionCue/rollWarning`` and the bearing status line both use.
    public static func rollText(mountCalibrated: Bool?, airborne: Bool) -> String {
        if mountCalibrated == true && airborne { return rollFlightText }
        if mountCalibrated == true { return rollGroundText }
        return imuRollText
    }

    public enum Severity: String, Sendable, Equatable {
        case fail, advisory
    }

    public struct Item: Sendable, Equatable {
        public let id: String
        public let severity: Severity
        public let short: String
        public let text: String
        public init(id: String, severity: Severity, short: String, text: String) {
            self.id = id; self.severity = severity; self.short = short; self.text = text
        }
    }

    /// One check's result, kept so the next ``evaluate`` logs only changes.
    public struct Check: Sendable, Equatable {
        public let id: String
        public let result: String
        public let text: String
        public init(id: String, result: String, text: String) {
            self.id = id; self.result = result; self.text = text
        }
    }

    public struct Report: Sendable, Equatable {
        public let ready: Bool
        public let fails: [Item]
        public let advisories: [Item]
        public let badge: String
        public let bannerTitle: String?
        public let bannerBody: String?
        /// `BBREADY …` lines for results that changed, including the first observation, then a
        /// `ready=` line when `ready` flips (also on the first observation).
        public let logTransitions: [String]
        public let checks: [Check]
        public let beforeFlight: [BeforeFlight]
        public let cardButton: CardButton
        public let airborne: Bool
        public init(ready: Bool, fails: [Item], advisories: [Item], badge: String, bannerTitle: String?, bannerBody: String?,
                    logTransitions: [String], checks: [Check], beforeFlight: [BeforeFlight] = [],
                    cardButton: CardButton = .none, airborne: Bool = false) {
            self.ready = ready; self.fails = fails; self.advisories = advisories; self.badge = badge
            self.bannerTitle = bannerTitle; self.bannerBody = bannerBody; self.logTransitions = logTransitions; self.checks = checks
            self.beforeFlight = beforeFlight; self.cardButton = cardButton; self.airborne = airborne
        }

        public var failIds: [String] { fails.map(\.id) }
        /// Fail ids, or advisory ids when nothing fails. The map banner dismisses this set.
        public var bannerIds: [String] {
            var seen = Set<String>()
            return (fails.isEmpty ? advisories : fails).map(\.id).filter { seen.insert($0).inserted }
        }
        public var needsCalibrate: Bool { cardButton == .calibrate }
    }

    public struct BeforeFlight: Sendable, Equatable {
        public let line: String
        /// True check, false cross, nil while the check is still unknown.
        public let ok: Bool?
        public let detail: String?
        public init(line: String, ok: Bool?, detail: String? = nil) {
            self.line = line; self.ok = ok; self.detail = detail
        }
    }

    public enum CardButton: String, Sendable, Equatable {
        case none
        case calibrate
        case compass
        public var title: String {
            switch self {
            case .none: return ""
            case .calibrate: return "Calibrate IMU"
            case .compass: return "Start compass session"
            }
        }
    }

    public struct Input: Sendable, Equatable {
        public var nowMs: Int64 = 0
        /// Desk Pod link READY and not paused.
        public var deskReady = false
        /// The link was READY earlier this session and is not READY now. Short text stays ``deskLinkShort``.
        public var deskLinkLost = false
        public var paired = false
        /// Milliseconds since pair/adopt. 0 if unpaired.
        public var pairedAgeMs: Int64 = 0
        public var droneBuild: Int? = nil
        /// RC-38. Nil keeps the older ``droneBuild`` rule for callers that do not set it.
        /// When set, `firmware` follows this and an unknown build is never a fail.
        public var podBuild: BtrxPodBuild.Status? = nil
        public var deskBuild: Int? = nil
        /// Nil when no STEER has arrived.
        public var steerAgeS: Double? = nil
        public var steerImuOk: Bool? = nil
        /// STEER bit 6. Nil when no STEER has arrived.
        public var steerImuCal: Bool? = nil
        public var rollDistrusted = false
        /// Freshest of ACK bit 0, HEALTH bit 0, and usable STEER bit 6, by arrival time. Nil when not known.
        public var mountCalibrated: Bool? = nil
        /// Freshest of ACK bit 4 and HEALTH bit 4, by arrival time. Nil when not known.
        public var compassSaved: Bool? = nil
        /// Kept for the Desk Pod compass line. The readiness check does not use it.
        public var compassTrusted: Bool? = nil
        /// ORIENT live trust. Does not make ``ready`` false.
        public var compassLive = BtrxCompassTrust.Live.unknown
        /// A position sample no older than 5 s has shown AGL ≥ 3 m, and landing has not held.
        public var airborne = false
        public var repeatPartA: Bool? = nil
        public var hasBno055 = false
        public var yawAgeS: Double? = nil
        public var hasDesignator = false
        public var liveStreams = 0
        public var activeScanRequested = false
        public var scanWarning: String? = nil
        public var healthScanMode = BtrxScanMode.UNKNOWN
        /// Last SCAN_CFG_ACK said active. Nil when no ack has been accepted.
        public var scanAckedActive: Bool? = nil
        /// True while SCAN_CFG is still inside its ack timeout (including the one retry) and no warning is set yet.
        public var scanAwaitingAck = false
        public var muteWarnings: [String] = []
        /// Desk Pod HEALTH LoRa. 0 means nothing heard yet. Not the phone's BLE RSSI.
        public var deskLoraRssi: Int? = nil
        public var deskLoraSnr: Int? = nil
        public var podBMissing = false
        /// Nil when unknown or 0xFFFF (never).
        public var bLinkAgeS: Int? = nil
        public var cableLiveClear: Bool = false
        public var clockUnsynced = false
        /// Informational. A missing Drone Pod HEALTH is not itself a fail.
        public var droneHealthAgeS: Double? = nil
        /// Nil when no Drone Pod HEALTH. False when that HEALTH says `imu_ok == 0`.
        public var healthImuOk: Bool? = nil
        /// HEALTH flags IMU-missing. Separate from ``healthImuOk``.
        public var healthImuMissing = false
        /// RC-39: both pods connected and Scan/Ignore is Ignore. Banner text only; checks stay.
        public var deskConnected = false
        public var droneConnected = false
        public var reportsIgnored = false
        /// Age of the chosen target's SRC_REPORT record, ms. Nil when that record is absent.
        public var recAgeMs: Int64? = nil
        /// Chosen-target record time minus the attitude sample time, ms. Nil when either is absent.
        public var attGapMs: Int64? = nil

        public init() {}

        public var steerFresh: Bool { steerAgeS.map { $0 <= steerFreshS } ?? false }
        /// No STEER yet, and still inside the 3 s after pair.
        public var graceNoSteer: Bool { paired && steerAgeS == nil && pairedAgeMs < graceMs }
    }

    /// `previous` is the last report (the caller keeps it). First call logs every check.
    public static func evaluate(_ input: Input, previous: Report? = nil) -> Report {
        let pod = input.deskReady && input.paired
        let bit6Usable = input.droneBuild == nil || input.droneBuild! >= firmwareCal
        let bit6Clear = bit6Usable && input.steerAgeS != nil && input.steerImuCal == false
        var fails: [Item] = []
        var advisories: [Item] = []
        var checks: [Check] = []

        func item(_ id: String, _ severity: Severity, _ short: String, _ text: String) -> Item {
            Item(id: id, severity: severity, short: short, text: text)
        }
        func note(_ id: String, _ result: String, _ text: String) {
            checks.append(Check(id: id, result: result, text: result == "pass" || result == "unknown" ? "-" : text))
        }
        func fail(_ id: String, _ short: String, _ text: String) {
            fails.append(item(id, .fail, short, text))
            note(id, "fail", text)
        }
        func advisory(_ id: String, _ short: String, _ text: String) {
            advisories.append(item(id, .advisory, short, text))
            note(id, "advisory", text)
        }

        if input.deskReady { note("desk_link", "pass", "-") }
        else { fail("desk_link", deskLinkShort, input.deskLinkLost ? deskLinkLostText : deskLinkText) }

        if !input.deskReady { note("pod_pair", "unknown", "-") }
        else if input.paired { note("pod_pair", "pass", "-") }
        else { fail("pod_pair", podPairShort, podPairText) }

        if !pod {
            note("firmware", "unknown", "-")
        } else if let status = input.podBuild {
            switch status {
            case .UNKNOWN:
                note("firmware", "unknown", "-")
            case .OLD(let build):
                fail("firmware", podFirmwareShort, BtrxPodBuild.oldText(build))
            case .OK:
                note("firmware", "pass", "-")
            }
        } else if let build = input.droneBuild, build < BtrxProtocol.buildSrcReport {
            fail("firmware", podFirmwareShort, BtrxPodBuild.oldText(build))
        } else if input.droneBuild != nil {
            note("firmware", "pass", "-")
        } else {
            note("firmware", "unknown", "-")
        }

        let freshBuild: Int? = {
            if let status = input.podBuild {
                if case .OK(let build) = status { return build }
                return nil
            }
            return input.droneBuild
        }()
        if pod, let build = freshBuild, build >= BtrxProtocol.buildSrcReport, build < firmwareHealth {
            let text = String(format: "Drone Pod firmware 0x%04x works, but 0x010f or later reports IMU calibration in HEALTH. Update when you can.", build)
            advisory("firmware_old", firmwareOldShort, text)
        } else {
            note("firmware_old", "unknown", "-")
        }

        if let desk = input.deskBuild, desk < deskFirmwareMin {
            let text = String(format: "Desk Pod firmware 0x%04x is older than this app supports. Update the Desk Pod to 0x0100 or later.", desk)
            fail("desk_firmware", deskFirmwareShort, text)
        } else if input.deskBuild != nil {
            note("desk_firmware", "pass", "-")
        } else {
            note("desk_firmware", "unknown", "-")
        }

        if !pod || input.graceNoSteer {
            note("imu_ok", "unknown", "-")
        } else if !healthImuFresh(input) {
            note("imu_ok", "unknown", "-")
        } else if input.healthImuOk == false || input.healthImuMissing {
            fail("imu_ok", imuOkShort, imuOkText)
        } else if input.healthImuOk == true {
            note("imu_ok", "pass", "-")
        } else {
            note("imu_ok", "unknown", "-")
        }

        let mountKnownBad = input.mountCalibrated == false || bit6Clear
        if !pod || input.graceNoSteer {
            note("imu_mount", "unknown", "-")
        } else if mountKnownBad {
            fail("imu_mount", imuMountShort, imuMountText)
        } else if input.mountCalibrated == true || (bit6Usable && input.steerImuCal == true) {
            note("imu_mount", "pass", "-")
        } else {
            note("imu_mount", "unknown", "-")
        }

        let mountPassed = checks.last?.id == "imu_mount" && checks.last?.result == "pass"
        if pod && input.repeatPartA == true && mountPassed {
            advisory("imu_remount", imuRemountShort, imuRemountText)
        } else {
            note("imu_remount", "unknown", "-")
        }

        if !pod { note("imu_roll", "unknown", "-") }
        else if !input.rollDistrusted { note("imu_roll", "pass", "-") }
        else if input.mountCalibrated == true && input.airborne {
            advisory("imu_roll", rollIgnoredShort, rollFlightText)
        } else if input.mountCalibrated == true {
            fail("imu_roll", imuRollShort, rollGroundText)
        } else {
            fail("imu_roll", imuRollShort, imuRollText)
        }

        if !pod {
            note("heading", "unknown", "-")
        } else if let age = input.yawAgeS, age.isFinite, age <= yawStaleS {
            note("heading", "pass", "-")
        } else if input.liveStreams == 0 {
            fail("heading", headingShort, headingNoVideo)
        } else if !input.hasDesignator {
            fail("heading", headingShort, headingNoDesignator)
        } else {
            fail("heading", headingShort, headingNoYaw)
        }

        noteScan(input, pod: pod, fail: fail, note: note)

        if !pod {
            note("mutes", "unknown", "-")
        } else {
            note("mutes", "pass", "-")
        }

        if !pod || input.graceNoSteer {
            note("link", "unknown", "-")
        } else if input.steerAgeS == nil {
            fail("link", linkShort, linkYetText)
        } else if input.steerAgeS! > steerFreshS {
            let seconds = Int(input.steerAgeS!.rounded(.down))
            fail("link", linkShort, "No reports from the Drone Pod for \(seconds) s. Check that the Drone Pod is on, in range of the Desk Pod, and paired.")
        } else {
            note("link", "pass", "-")
        }

        let weakRssi = input.deskLoraRssi
        let weak = weakRssi != nil && weakRssi != 0 && (weakRssi! <= linkWeakRssi || (input.deskLoraSnr != nil && input.deskLoraSnr! <= 0))
        if !pod {
            note("link_weak", "unknown", "-")
        } else if weak, let rssi = weakRssi {
            fail("link_weak", linkWeakShort, "The radio link to the Drone Pod is weak (RSSI \(rssi) dBm). Stay closer, or check the antennas, before relying on detections.")
        } else if input.deskLoraRssi != nil {
            note("link_weak", "pass", "-")
        } else {
            note("link_weak", "unknown", "-")
        }

        let cableBad = (input.podBMissing || (input.bLinkAgeS != nil && input.bLinkAgeS! > cableStaleS)) && !input.cableLiveClear
        if !pod {
            note("cable", "unknown", "-")
        } else if cableBad {
            fail("cable", cableShort, cableText)
        } else if input.droneHealthAgeS == nil && input.bLinkAgeS == nil && !input.podBMissing {
            note("cable", "unknown", "-")
        } else {
            note("cable", "pass", "-")
        }

        if !pod {
            note("clock", "unknown", "-")
        } else if input.clockUnsynced {
            fail("clock", clockShort, clockText)
        } else if input.droneHealthAgeS == nil {
            note("clock", "unknown", "-")
        } else {
            note("clock", "pass", "-")
        }

        let mountBlocksCompass = checks.contains { $0.id == "imu_mount" && $0.result == "fail" }
        if !pod || !input.hasBno055 || mountBlocksCompass {
            note("imu_compass", "unknown", "-")
        } else if input.compassSaved == false {
            fail("imu_compass", compassShort, compassText)
        } else if input.compassSaved == true {
            note("imu_compass", "pass", "-")
        } else {
            note("imu_compass", "unknown", "-")
        }

        if !pod || !input.hasBno055 || input.compassSaved != true {
            note("imu_compass_live", "unknown", "-")
        } else if input.compassLive == .disturbed {
            let text = input.airborne ? compassAirText : compassGroundText
            advisory("imu_compass_live", compassLiveShort, text)
        } else if input.compassLive == .good {
            note("imu_compass_live", "pass", "-")
        } else {
            note("imu_compass_live", "unknown", "-")
        }

        var ready = fails.isEmpty
        if CoreFlags.btrxProtocol, let rust = R2cNative.readinessEvaluate(deskReady: input.deskReady, paired: input.paired, pairedAgeMs: input.pairedAgeMs, droneBuild: input.droneBuild.map { UInt16(truncatingIfNeeded: $0) }, deskBuild: input.deskBuild.map { UInt16(truncatingIfNeeded: $0) }, steerAgeS: input.steerAgeS.map { Float($0) }, healthImuOk: input.healthImuOk, healthImuMissing: input.healthImuMissing, droneHealthAgeS: input.droneHealthAgeS.map { Float($0) }) {
            if !rust.ready { ready = false }
        }
        var badge = ready ? readyBadge : "BTRX: \(fails[0].short)"
        if ready, let roll = advisories.first(where: { $0.id == "imu_roll" }) {
            badge = "BTRX: \(roll.short)"
        } else if ready, input.airborne, let live = advisories.first(where: { $0.id == "imu_compass_live" }) {
            badge = "BTRX: \(live.short)"
        }
        let bannerItems = (fails.isEmpty ? advisories : fails).compactMap {
            BtrxRc39Display.omitQuietBanner($0.text, deskConnected: input.deskConnected, droneConnected: input.droneConnected,
                                           reportsIgnored: input.reportsIgnored)
        }
        let body = bannerItems.isEmpty ? nil : bannerItems.joined(separator: "\n")
        let title: String? = fails.isEmpty ? (advisories.isEmpty ? nil : advisoryTitle) : notReadyTitle
        var lines: [String] = []
        let prev = Dictionary(uniqueKeysWithValues: (previous?.checks ?? []).map { ($0.id, $0) })
        for check in checks {
            let before = prev[check.id]
            if before == nil || before!.result != check.result || before!.text != check.text {
                lines.append("BBREADY check=\(check.id) result=\(check.result) text=\(check.text)")
                if check.id == "imu_ok" {
                    lines.append(imuOkTrace(input, result: check.result))
                }
            }
        }
        if previous == nil || previous!.ready != ready {
            var seen = Set<String>()
            let ids = fails.map(\.id).filter { seen.insert($0).inserted }
            lines.append("BBREADY ready=\(ready ? 1 : 0) fails=\(ids.isEmpty ? "-" : ids.joined(separator: ","))")
        }
        let button = cardButton(fails: fails, advisories: advisories)
        return Report(ready: ready, fails: fails, advisories: advisories, badge: badge,
                      bannerTitle: title, bannerBody: body, logTransitions: lines, checks: checks,
                      beforeFlight: beforeFlight(input, checks: checks, fails: fails), cardButton: button, airborne: input.airborne)
    }

    /// One line when `imu_ok` changes. Numbers only: no coordinates.
    private static func imuOkTrace(_ input: Input, result: String) -> String {
        let health: String
        if let ok = input.healthImuOk { health = ok ? "1" : "0" } else { health = "-" }
        let missing = input.healthImuMissing ? "1" : "0"
        let age: String
        if let seconds = input.droneHealthAgeS, seconds.isFinite { age = String(Int(seconds)) } else { age = "-" }
        let rec = input.recAgeMs.map { String($0) } ?? "-"
        let gap = input.attGapMs.map { String($0) } ?? "-"
        return "BBREADY imu_ok=\(result) health_imu_ok=\(health) imu_missing=\(missing) health_age_s=\(age) rec_age_ms=\(rec) att_gap_ms=\(gap)"
    }

    private static func healthImuFresh(_ input: Input) -> Bool {
        guard let age = input.droneHealthAgeS, age.isFinite else { return false }
        return age <= healthStaleS
    }

    private static func cardButton(fails: [Item], advisories: [Item]) -> CardButton {
        let shown = fails + advisories
        if shown.contains(where: { $0.id == "imu_mount" || $0.id == "imu_remount" }) { return .calibrate }
        if fails.contains(where: { $0.id == "imu_roll" && $0.text == imuRollText }) { return .calibrate }
        if Set(fails.map(\.id)) == ["imu_compass"] { return .compass }
        return .none
    }

    private static func beforeFlight(_ input: Input, checks: [Check], fails: [Item]) -> [BeforeFlight] {
        func result(_ id: String) -> String? { checks.first { $0.id == id }?.result }
        func mark(_ result: String?) -> (String, Bool?) {
            switch result {
            case "pass": return ("done", true)
            case "fail": return ("needed", false)
            default: return ("checking", nil)
            }
        }
        let mount = mark(result("imu_mount"))
        let step1 = BeforeFlight(line: "1. Drone Pod IMU mount calibration (Part A): \(mount.0)", ok: mount.1)
        let step2: BeforeFlight
        if !input.hasBno055 {
            step2 = BeforeFlight(line: "2. Compass calibration (Part B): not needed (this Drone Pod has no compass)", ok: true)
        } else {
            let compass = mark(result("imu_compass"))
            step2 = BeforeFlight(line: "2. Compass calibration (Part B): \(compass.0)", ok: compass.1)
        }
        let headingPass = result("heading") == "pass"
        let detail = headingPass ? nil : fails.first { $0.id == "heading" }?.text
        let step3 = BeforeFlight(line: "3. Live drone video on, and the Drone Pod is on this drone: \(headingPass ? "done" : "needed")",
                                 ok: headingPass, detail: detail)
        return [step1, step2, step3]
    }

    private static func noteScan(_ input: Input, pod: Bool,
                                 fail: (String, String, String) -> Void,
                                 note: (String, String, String) -> Void) {
        guard pod else { note("scan", "unknown", "-"); return }
        if input.scanWarning == BtrxScan.warnNoAck { fail("scan", scanNoAckShort, scanNoAckText); return }
        if input.scanWarning == BtrxScan.warnRefused { fail("scan", scanRefusedShort, scanRefusedText); return }
        let healthFresh = input.droneHealthAgeS.map { $0.isFinite && $0 <= healthStaleS } ?? false
        let linkDown = input.steerAgeS == nil || input.steerAgeS! > steerFreshS
        let passive = input.healthScanMode == .PASSIVE || (input.healthScanMode == .NOT_SCANNING && !linkDown)
        let settled = !input.scanAwaitingAck && input.scanAckedActive != nil
        if input.scanWarning == BtrxScan.warnMismatchPassive || (input.activeScanRequested && healthFresh && passive && settled) {
            fail("scan", scanOffShort, scanOffText); return
        }
        if input.scanWarning == BtrxScan.warnMismatchActive
            || (!input.activeScanRequested && healthFresh && input.healthScanMode == .ACTIVE && settled) {
            fail("scan", scanMismatchShort, scanMismatchText); return
        }
        if input.scanAwaitingAck { note("scan", "unknown", "-"); return }
        if input.activeScanRequested && input.scanAckedActive != true && input.healthScanMode != .ACTIVE {
            note("scan", "unknown", "-"); return
        }
        note("scan", "pass", "-")
    }

    /// Overlay on ``BtrxMapStatus/status()``. Does not change that function.
    /// Hidden stays hidden. Inactive and Connecting keep their text. An active desk-restart
    /// notice stays while ready; any active chip with fails uses the readiness badge.
    public static func chip(existing: BtrxMapStatus.Status?, report: Report) -> BtrxMapStatus.Status? {
        guard let existing else { return nil }
        if !existing.active { return existing }
        let onlyLink = report.fails.count == 1 && report.fails[0].id == "link"
        let firmwareUnknown = report.checks.first { $0.id == "firmware" }?.result == "unknown"
        if onlyLink && firmwareUnknown {
            if existing.text == BtrxMapStatus.active {
                return BtrxMapStatus.Status(text: BtrxMapStatus.activeNoReports, active: true, warning: true)
            }
            return existing
        }
        if !report.fails.isEmpty || (report.ready && report.badge != readyBadge) {
            return BtrxMapStatus.Status(text: report.badge, active: true, warning: true)
        }
        if existing.text == BtrxMapStatus.active {
            return BtrxMapStatus.Status(text: readyBadge, active: true, warning: false)
        }
        return existing
    }

    /// Session dismiss of the map banner. The Desk Pod card is never dismissed.
    /// Hide while the current fail ids are a subset of the ids stored at dismiss.
    /// Ready clears the set. An id that leaves is dropped, so the same id returning shows again.
    public struct BannerDismiss: Sendable, Equatable {
        public var ids: Set<String>
        public init() { ids = [] }

        public mutating func observe(failIds: Set<String>) {
            if failIds.isEmpty { ids = [] }
            else { ids = ids.intersection(failIds) }
        }

        public mutating func dismiss(_ failIds: Set<String>) { ids = failIds }

        public func hidden(_ failIds: Set<String>) -> Bool {
            failIds.isEmpty || failIds.isSubset(of: ids)
        }
    }
}

/// Yaw, designator, stream count, and roll trust for ``BtrxReadiness``, written by the bearing
/// layer about once a second and read by ``BtrxDeskPodModel`` on its own tick. Ages are already
/// in seconds. Empty when the layer is off.
public struct BtrxReadinessFlight: Sendable, Equatable {
    public var yawAgeS: Double?
    public var hasDesignator: Bool
    public var liveStreams: Int
    public var rollDistrusted: Bool
    public var airborne: Bool
    public init(yawAgeS: Double? = nil, hasDesignator: Bool = false, liveStreams: Int = 0, rollDistrusted: Bool = false, airborne: Bool = false) {
        self.yawAgeS = yawAgeS
        self.hasDesignator = hasDesignator
        self.liveStreams = liveStreams
        self.rollDistrusted = rollDistrusted
        self.airborne = airborne
    }
}

/// Mount calibration the bearing status line should agree with. Written by the Desk Pod model.
public enum BtrxMountCalFeed {
    private static let lock = NSLock()
    nonisolated(unsafe) private static var value: Bool?

    public static func publish(_ mount: Bool?) {
        lock.lock(); value = mount; lock.unlock()
    }

    public static func read() -> Bool? {
        lock.lock(); defer { lock.unlock() }; return value
    }
}

public enum BtrxReadinessFlightFeed {
    private static let lock = NSLock()
    nonisolated(unsafe) private static var sample = BtrxReadinessFlight()

    public static func publish(_ flight: BtrxReadinessFlight) {
        lock.lock(); sample = flight; lock.unlock()
    }

    public static func read() -> BtrxReadinessFlight {
        lock.lock(); defer { lock.unlock() }; return sample
    }
}
