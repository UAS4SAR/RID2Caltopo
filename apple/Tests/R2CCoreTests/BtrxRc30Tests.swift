import CBtrxBearing
import XCTest
@testable import R2CCore

/// RC-30: pod mute sync, labels, own-aircraft auto-resolve, Show, recent sources, direction cue.
final class BtrxRc30Tests: XCTestCase {
    private let launch = UInt32(BTRX_BEARING_SRC_LAUNCH)
    private let muted = UInt32(BTRX_BEARING_SRC_MUTED)
    private let suspect = UInt32(BTRX_BEARING_SRC_OWN_SUSPECT)
    private let ignored = UInt32(BTRX_BEARING_SRC_IGNORED)
    private let ownCleared = UInt32(BTRX_BEARING_SRC_OWN_CLEARED)

    private func src(_ key: UInt64, srcId: Int = 1, flags: UInt32 = 0, first: Int64 = 0, last: Int64 = 0,
                     logical: Int = 0, link: Int = 0, company: Int = 0, make: Int = 0x004C, reports: Int = 4,
                     ray: BtrxBearingRay? = nil, est: BtrxBearingEstimate? = nil, effective: Float = 0,
                     name: String? = nil) -> BtrxBearingSource {
        var s = BtrxBearingSource(index: 0, key: key, shortID: "AbCdEf", provisional: false, devClass: 2, rgb: 1, flags: flags,
                                  firstHeardUs: first, lastHeardUs: last, reportsIn: reports, reportsUsed: reports, reportsInWindow: reports,
                                  peakAlpha: 0.5, estimate: est, latestRay: ray, srcId: srcId, companyId: company, make: make,
                                  modelKind: BtrxIdentText.modelMfgType, model: 0x10, instance: 1, linkState: link, logicalId: logical,
                                  makeName: make == 0 ? nil : "Apple")
        s.effectiveReports = effective
        if let name { s.shortLabel = name }
        return s
    }

    private func row(_ srcId: Int, logical: Int = 0, label: String = "L", ageMs: Int64 = 0, first: Int64 = 0, prio: String?) -> BtrxPodMuteSync.Source {
        BtrxPodMuteSync.Source(srcId: srcId, logicalId: logical, label: label, ageMs: ageMs, firstHeardUs: first, prio: prio)
    }

    private func ray(centre: Float, t: Int64, ambiguous: Bool = false) -> BtrxBearingRay {
        BtrxBearingRay(apexLat: 0, apexLon: 0, centreTrueDeg: centre, halfWidthDeg: 12, lengthM: 80,
                       mirrorTrueDeg: ambiguous ? centre + 180 : nil, tUs: t, ambiguous: ambiguous)
    }

    func testMutePriorityLimitAndOverflowWarning() {
        var rows: [BtrxPodMuteSync.Source] = [row(1, label: "own", first: 1, prio: "own")]
        rows += (2...3).map { row($0, label: "user", first: Int64($0), prio: "user") }
        rows += (4...9).map { row($0, label: "launch", first: Int64($0), prio: "launch") }
        let pick = BtrxPodMuteSync.desired(rows)
        XCTAssertEqual(pick.kept.map(\.srcId), [1, 2, 3, 4, 5, 6, 7, 8])
        XCTAssertEqual(pick.overflow, 1)
        var planner = BtrxPodMutePlanner()
        let step = planner.push(nowMs: 0, sources: rows)
        XCTAssertEqual(step.logs.first, "BBMUTE full n=8 app_only=1")
        XCTAssertEqual(step.warnings, ["Drone Pod mute list full: 1 lower-priority source(s) muted in the app only."])
        XCTAssertFalse(BtrxPodMuteSync.overflow(1).contains("(8)"))
        XCTAssertEqual(step.frames.count, 4)
        XCTAssertEqual(step.frames.map(\.srcId), [1, 2, 3, 4])
        let more = planner.push(nowMs: 1_000, sources: rows)
        XCTAssertFalse(more.logs.contains { $0.hasPrefix("BBMUTE overflow") })
        XCTAssertEqual(more.frames.count, 4)
    }

    /// 32 from 0x0110, 8 when the build is known and older, no number when the build is unknown.
    func testCapacityTextFollowsThePodBuild() {
        XCTAssertEqual(BtrxPodMuteSync.shownLimit(buildHash: 0x0110), 32)
        XCTAssertEqual(BtrxPodMuteSync.muteLimit(buildHash: 0x0110), 32)
        XCTAssertEqual(BtrxPodMuteSync.shownLimit(buildHash: 0x010F), 8)
        XCTAssertEqual(BtrxPodMuteSync.muteLimit(buildHash: 0x010F), 8)
        XCTAssertNil(BtrxPodMuteSync.shownLimit(buildHash: nil))
        XCTAssertEqual(BtrxPodMuteSync.muteLimit(buildHash: nil), 8)
        XCTAssertEqual(
            BtrxPodMuteSync.overflow(1, limit: 32),
            "Drone Pod mute list full (32): 1 lower-priority source(s) muted in the app only."
        )
        XCTAssertEqual(
            BtrxPodMuteSync.overflow(1, limit: 8),
            "Drone Pod mute list full (8): 1 lower-priority source(s) muted in the app only."
        )
        let unknown = BtrxPodMuteSync.overflow(1, limit: nil)
        XCTAssertEqual(unknown, "Drone Pod mute list full: 1 lower-priority source(s) muted in the app only.")
        XCTAssertFalse(unknown.contains("32"))
        XCTAssertFalse(unknown.contains("(8)"))
        XCTAssertTrue(BtrxDeskPodText.steerMuteHint(buildHash: 0x0110).contains("The pod holds up to 32 mutes"))
        XCTAssertFalse(BtrxDeskPodText.steerMuteHint(buildHash: 0x0110).contains("up to 8 mutes"))
        XCTAssertTrue(BtrxDeskPodText.steerMuteHint(buildHash: 0x010F).contains("The pod holds up to 8 mutes"))
        XCTAssertFalse(BtrxDeskPodText.steerMuteHint(buildHash: 0x010F).contains("32"))
        let hidden = BtrxDeskPodText.steerMuteHint(buildHash: nil)
        XCTAssertTrue(hidden.contains("The pod holds a limited number of mutes"))
        XCTAssertFalse(hidden.contains("up to 8"))
        XCTAssertFalse(hidden.contains("up to 32"))
        var wide = BtrxPodMutePlanner()
        wide.notePod(podId: 1, buildHash: 0x0110)
        let at32 = wide.push(nowMs: 0, sources: (1...33).map { row($0, label: "u", first: Int64($0), prio: BtrxPodMuteSync.prioUser) })
        XCTAssertTrue(at32.logs.contains("BBMUTE full n=32 app_only=1"))
        XCTAssertTrue(at32.warnings.contains(BtrxPodMuteSync.overflow(1, limit: 32)))
        var legacy = BtrxPodMutePlanner()
        legacy.notePod(podId: 1, buildHash: 0x010F)
        let at8 = legacy.push(nowMs: 0, sources: (1...9).map { row($0, label: "u", first: Int64($0), prio: BtrxPodMuteSync.prioUser) })
        XCTAssertTrue(at8.logs.contains("BBMUTE full n=8 app_only=1"))
        XCTAssertTrue(at8.warnings.contains(BtrxPodMuteSync.overflow(1, limit: 8)))
    }

    /// Mute queues STEER_MUTE op 1. The bearing hide is the same ignored flag Scan later clears.
    func testMuteAddsOp1() {
        var planner = BtrxPodMutePlanner()
        let step = planner.push(nowMs: 0, sources: [row(32, label: "A", first: 1, prio: BtrxPodMuteSync.prioUser)])
        XCTAssertEqual(step.frames.map(\.op), [BtrxProtocol.MUTE_ADD])
        XCTAssertEqual(step.frames.map(\.srcId), [32])
        XCTAssertTrue(step.logs.contains("BBMUTE send op=add src=32 label=A prio=user reason=new"))
    }

    func testMuteDiffAddRemoveAndLink() {
        var planner = BtrxPodMutePlanner()
        let first = planner.push(nowMs: 0, sources: [row(10, logical: 5, label: "A", prio: "user"), row(20, label: "B", prio: "launch")])
        XCTAssertEqual(first.frames.map(\.reason), ["new", "new"])
        let moved = planner.push(nowMs: 1_000, sources: [
            row(10, logical: 5, label: "A", ageMs: 0, prio: nil),
            row(11, logical: 5, label: "A", prio: "user"),
            row(20, label: "B", ageMs: 0, prio: nil),
        ])
        XCTAssertEqual(moved.frames.map { "\($0.op):\($0.srcId):\($0.reason)" }, ["2:10:link", "2:20:unmute", "1:11:new"])
    }

    func testMuteGoneAfter120sAndAbsent() {
        var planner = BtrxPodMutePlanner()
        _ = planner.push(nowMs: 0, sources: [row(7, label: "G", prio: "user")])
        let young = planner.push(nowMs: 1_000, sources: [row(7, label: "G", ageMs: 120_000, prio: nil)])
        XCTAssertEqual(young.frames.map(\.reason), ["unmute"])
        _ = planner.push(nowMs: 2_000, sources: [row(7, label: "G", prio: "user")])
        let old = planner.push(nowMs: 3_000, sources: [row(7, label: "G", ageMs: 120_001, prio: nil)])
        XCTAssertEqual(old.frames.map(\.reason), ["gone"])
        _ = planner.push(nowMs: 4_000, sources: [row(7, label: "G", prio: "user")])
        let absent = planner.push(nowMs: 5_000, sources: [])
        XCTAssertEqual(absent.frames.map(\.reason), ["gone"])
    }

    func testTakenMuteIsNotRemovedWhenTheSourceGoesQuiet() {
        var planner = BtrxPodMutePlanner()
        _ = planner.push(nowMs: 0, sources: [row(50203, label: "DJI UAV-16148C", prio: "launch")])
        let taken = planner.onSteer(nowMs: 3_000, mutedBit: true, fresh: [])
        XCTAssertEqual(taken.logs, ["BBMUTE taken src=50203"])
        let old = planner.push(nowMs: 130_000, sources: [row(50203, label: "DJI UAV-16148C", ageMs: 120_001, prio: nil)])
        XCTAssertFalse(old.frames.contains { $0.reason == "gone" })
        let absent = planner.push(nowMs: 131_000, sources: [])
        XCTAssertFalse(absent.frames.contains { $0.reason == "gone" })
        let louder = planner.push(nowMs: 132_000, sources: (1...8).map { row($0, label: "user", first: Int64($0), prio: "user") })
        XCTAssertTrue(louder.frames.contains { $0.srcId == 50203 && $0.reason == "unmute" })
        XCTAssertFalse(louder.frames.contains { $0.reason == "gone" })
    }

    func testRc36bMuteCapFollowsThePodBuildLearnsARefusalAndResets() {
        XCTAssertEqual(BtrxPodMuteSync.muteLimit(buildHash: nil), BtrxPodMuteSync.POD_MUTE_LIMIT_LEGACY)
        XCTAssertEqual(BtrxPodMuteSync.muteLimit(buildHash: 0x010F), 8)
        XCTAssertEqual(BtrxPodMuteSync.muteLimit(buildHash: BtrxPodMuteSync.MUTE32_FIRST_BUILD), 32)

        var legacy = BtrxPodMutePlanner()
        legacy.notePod(podId: 1, buildHash: 0x010F)
        let nine = (1...9).map { row($0, first: Int64($0), prio: "user") }
        var adds: [Int] = []
        for t in stride(from: 0, through: 4_000, by: 1_000) {
            adds += legacy.push(nowMs: Int64(t), sources: nine).frames.filter { $0.op == 1 }.map(\.srcId)
        }
        XCTAssertEqual(adds, Array(1...8))

        var wide = BtrxPodMutePlanner()
        wide.notePod(podId: 2, buildHash: 0x0110)
        let many = (1...33).map { row($0, first: Int64($0), prio: "user") }
        var wideAdds: [Int] = []
        for t in stride(from: 0, through: 12_000, by: 1_000) {
            wideAdds += wide.push(nowMs: Int64(t), sources: many).frames.filter { $0.op == 1 }.map(\.srcId)
        }
        XCTAssertEqual(wideAdds, Array(1...32))

        var learn = BtrxPodMutePlanner()
        learn.notePod(podId: 7, buildHash: 0x0110)
        let seven = (1...7).map { row($0, first: Int64($0), prio: "user") }
        _ = learn.push(nowMs: 0, sources: seven)
        _ = learn.push(nowMs: 1_000, sources: seven)
        var saw = ""
        for t in stride(from: 4_000, through: 12_000, by: 1) {
            let step = learn.onSteer(nowMs: Int64(t), mutedBit: true, fresh: [7])
            if let line = step.logs.first(where: { $0.hasPrefix("BBMUTE limit ") }) { saw = line; break }
        }
        XCTAssertEqual(saw, "BBMUTE limit n=6 learned=1")
        var later: [Int] = []
        for t in stride(from: 13_000, through: 20_000, by: 1_000) {
            later += learn.push(nowMs: Int64(t), sources: (1...9).map { row($0, first: Int64($0), prio: "user") })
                .frames.filter { $0.op == 1 }.map(\.srcId)
        }
        XCTAssertFalse(later.contains { $0 > 6 })

        learn.notePod(podId: 8, buildHash: 0x0110)
        var reset: [Int] = []
        for t in stride(from: 21_000, through: 28_000, by: 1_000) {
            reset += learn.push(nowMs: Int64(t), sources: (1...9).map { row($0, first: Int64($0), prio: "user") })
                .frames.filter { $0.op == 1 }.map(\.srcId)
        }
        XCTAssertTrue(reset.contains(8) && reset.contains(9))
    }

    func testDjiNameAndStrongestLaunchRssiIsOwnAircraft() {
        var dji = src(1, srcId: 50203, flags: launch | muted, name: "DJI UAV-16148C")
        dji.maxRssiDbm = -35
        dji.lastRssiDbm = -41
        var phone = src(2, srcId: 7, flags: launch | muted, name: "Phone")
        phone.maxRssiDbm = -60
        let own = BtrxPodMuteSync.classify([dji, phone], nowUs: 10, answers: BtrxOwnAnswers(),
                                           userKeys: [], userSrc: [], userLogical: [], djiTelemetry: true)
        XCTAssertEqual(own.first { $0.srcId == 50203 }?.prio, "own")
        var louder = phone
        louder.maxRssiDbm = -30
        let notOwn = BtrxPodMuteSync.classify([dji, louder], nowUs: 10, answers: BtrxOwnAnswers(),
                                              userKeys: [], userSrc: [], userLogical: [], djiTelemetry: true)
        XCTAssertEqual(notOwn.first { $0.srcId == 50203 }?.prio, "launch")
        let quiet = BtrxPodMuteSync.classify([dji, phone], nowUs: 10, answers: BtrxOwnAnswers(),
                                             userKeys: [], userSrc: [], userLogical: [])
        XCTAssertEqual(quiet.first { $0.srcId == 50203 }?.prio, "launch")
        var glued = dji
        glued.shortLabel = "DJIUAV-16148C"
        let spaced = BtrxPodMuteSync.classify([glued, phone], nowUs: 10, answers: BtrxOwnAnswers(),
                                              userKeys: [], userSrc: [], userLogical: [], djiTelemetry: true)
        XCTAssertEqual(spaced.first { $0.srcId == 50203 }?.prio, "launch")
    }

    func testReconnectAndPodRestartSendClearFirst() {
        var planner = BtrxPodMutePlanner()
        _ = planner.push(nowMs: 0, sources: [row(3, label: "C", prio: "own"), row(4, label: "D", prio: "user")])
        planner.noteSession("reconnect")
        let again = planner.push(nowMs: 5_000, sources: [row(3, label: "C", prio: "own"), row(4, label: "D", prio: "user")])
        XCTAssertEqual(again.frames.map { "\($0.op):\($0.srcId):\($0.reason)" }, ["0:0:reconnect", "1:3:reconnect", "1:4:reconnect"])
        XCTAssertEqual(again.frames[0].log, "BBMUTE send op=clear src=0 label=- prio=- reason=reconnect")
        planner.noteSession("pod_restart")
        let restarted = planner.push(nowMs: 6_000, sources: [row(3, label: "C", prio: "own")])
        XCTAssertEqual(restarted.frames.first?.op, 0)
        XCTAssertEqual(restarted.frames.first?.reason, "pod_restart")
        XCTAssertEqual(restarted.frames.dropFirst().map(\.reason), ["pod_restart"])
    }

    func testManualClearResendsWithoutAnotherClear() {
        var planner = BtrxPodMutePlanner()
        _ = planner.push(nowMs: 0, sources: [row(8, label: "H", prio: "launch")])
        let cleared = planner.onManualClear(nowMs: 1_000)
        XCTAssertEqual(cleared.frames.map { "\($0.op):\($0.reason)" }, ["1:resend"])
    }

    func testTakenResendNotTakenAndPodNoMutes() {
        var planner = BtrxPodMutePlanner()
        _ = planner.push(nowMs: 0, sources: [row(9, label: "Phone", prio: "user")])
        XCTAssertTrue(planner.onSteer(nowMs: 2_999, mutedBit: true, fresh: []).logs.isEmpty)
        let taken = planner.onSteer(nowMs: 3_000, mutedBit: true, fresh: [])
        XCTAssertEqual(taken.logs, ["BBMUTE taken src=9"])

        var fresh = BtrxPodMutePlanner()
        _ = fresh.push(nowMs: 0, sources: [row(9, label: "Phone", prio: "user")])
        XCTAssertTrue(fresh.onSteer(nowMs: 3_000, mutedBit: true, fresh: [9]).frames.isEmpty)
        let resent = fresh.onSteer(nowMs: 3_100, mutedBit: true, fresh: [9])
        XCTAssertTrue(resent.logs.contains("BBMUTE send op=add src=9 label=Phone prio=user reason=resend"))
        XCTAssertTrue(fresh.onSteer(nowMs: 6_100, mutedBit: true, fresh: [9]).frames.isEmpty)
        let failed = fresh.onSteer(nowMs: 6_200, mutedBit: true, fresh: [9])
        XCTAssertEqual(failed.logs, ["BBMUTE not_taken src=9", "BBMUTE limit n=1 learned=1"])
        XCTAssertEqual(failed.warnings, ["Drone Pod did not take the mute for Phone."])

        var quiet = BtrxPodMutePlanner()
        _ = quiet.push(nowMs: 0, sources: [row(9, label: "Phone", prio: "user")])
        var saw = false
        for i in 0..<5 {
            let step = quiet.onSteer(nowMs: 3_000 + Int64(i) * 100, mutedBit: false, fresh: [])
            if step.logs.contains("BBMUTE pod_no_mutes applied=1") { saw = true }
        }
        XCTAssertTrue(saw)
        XCTAssertTrue(quiet.warnings().contains("Drone Pod reports no mutes; the app is still muting 1 source(s)."))
    }

    func testClassifyOwnThenUserThenLaunch() {
        let own = src(1, srcId: 11, flags: suspect | muted, first: 5)
        let user = src(2, srcId: 22, flags: muted | launch, first: 1)
        let launchOnly = src(3, srcId: 33, flags: launch | muted, first: 2)
        let shown = src(4, srcId: 44, flags: launch, first: 3)
        let rows = BtrxPodMuteSync.classify([own, user, launchOnly, shown], nowUs: 10, answers: BtrxOwnAnswers(),
                                            userKeys: [2], userSrc: [], userLogical: [])
        XCTAssertEqual(rows.first { $0.srcId == 11 }?.prio, "own")
        XCTAssertEqual(rows.first { $0.srcId == 22 }?.prio, "user")
        XCTAssertEqual(rows.first { $0.srcId == 33 }?.prio, "launch")
        XCTAssertNil(rows.first { $0.srcId == 44 }?.prio)
        let kept = BtrxPodMuteSync.desired(rows).kept.map(\.srcId)
        XCTAssertEqual(kept, [11, 22, 33])
    }

    func testNotMineAnswerIsNotOwnMute() {
        let notMine = src(1, srcId: 11, flags: ownCleared)
        let own = src(2, srcId: 22, flags: ignored)
        let launchNotMine = src(3, srcId: 33, flags: launch | muted | ownCleared)
        let answers = BtrxOwnAnswers().plus(key: 1, srcId: 11).plus(key: 2, srcId: 22).plus(key: 3, srcId: 33)
        let rows = BtrxPodMuteSync.classify([notMine, own, launchNotMine], nowUs: 10, answers: answers,
                                            userKeys: [], userSrc: [], userLogical: [])
        XCTAssertNil(rows.first { $0.srcId == 11 }?.prio)
        XCTAssertEqual(rows.first { $0.srcId == 22 }?.prio, "own")
        XCTAssertEqual(rows.first { $0.srcId == 33 }?.prio, "launch")
        // Undo un-ignores and drops the answer. Un-ignored alone is enough: a leftover answer is not own.
        let undone = src(2, srcId: 22)
        let stillAnswered = BtrxPodMuteSync.classify([undone], nowUs: 10, answers: answers,
                                                     userKeys: [], userSrc: [], userLogical: [])
        XCTAssertNil(stillAnswered.first?.prio)
        let cleared = BtrxPodMuteSync.classify([undone], nowUs: 10, answers: answers.minus(key: 2, srcId: 22),
                                               userKeys: [], userSrc: [], userLogical: [])
        XCTAssertNil(cleared.first?.prio)
    }

    func testLabelsSanitizeCutUniquenessAndFallback() {
        XCTAssertEqual(BtrxSourceLabel.sanitize("  DJI\nUAV\u{0001}  "), "DJIUAV")
        XCTAssertEqual(BtrxSourceLabel.sanitize(String(repeating: "A", count: 21)), String(repeating: "A", count: 20) + "…")
        XCTAssertEqual(BtrxSourceLabel.sanitize(String(repeating: "B", count: 20)), String(repeating: "B", count: 20))
        let early = src(1, srcId: 1, first: 10, make: 0)
        let later = src(2, srcId: 2, first: 20, make: 0)
        let names = BtrxSourceLabel.assign([later, early]) { $0.key == 1 || $0.key == 2 ? "DJI UAV-16148C" : nil }
        XCTAssertEqual(names[1], "DJI UAV-16148C")
        XCTAssertEqual(names[2], "DJI UAV-16148C #2")
        let plain = src(3, srcId: 3, make: 0x004C)
        XCTAssertEqual(BtrxSourceLabel.base(plain, advertised: nil), plain.displayName)
        XCTAssertEqual(BtrxSourceLabel.base(plain, advertised: " \n "), plain.displayName)
    }

    func testAutoResolveRulesAndUndoBlocks() {
        XCTAssertEqual(BtrxOwnResolve.reason(advertised: "  DJI UAV-16148C", companyId: 0, heldUs: 0, blocked: false), "dji_name")
        XCTAssertEqual(BtrxOwnResolve.reason(advertised: "dji", companyId: 1, heldUs: 0, blocked: false), "dji_name")
        XCTAssertNil(BtrxOwnResolve.reason(advertised: "xdji", companyId: 1, heldUs: 0, blocked: false))
        XCTAssertEqual(BtrxOwnResolve.reason(advertised: "Phone", companyId: 0x08AA, heldUs: 0, blocked: false), "dji_company")
        XCTAssertEqual(BtrxOwnResolve.reason(advertised: "Phone", companyId: 0x108AA, heldUs: 0, blocked: false), "dji_company")
        XCTAssertNil(BtrxOwnResolve.reason(advertised: nil, companyId: 1, heldUs: 119_999_999, blocked: false))
        XCTAssertEqual(BtrxOwnResolve.reason(advertised: nil, companyId: 1, heldUs: 120_000_000, blocked: false), "held_120s")
        XCTAssertNil(BtrxOwnResolve.reason(advertised: "DJI", companyId: 0x08AA, heldUs: 120_000_000, blocked: true))
        XCTAssertEqual(BtrxOwnResolve.note("DJI UAV-16148C"), "Own aircraft muted automatically: DJI UAV-16148C. Undo")
        XCTAssertEqual(BtrxOwnResolve.log("G3NE4U", "dji_name"), "BBOWN G3NE4U auto-resolved (dji_name)")
        XCTAssertEqual(BtrxOwnResolve.dismissed("G3NE4U"), "BBOWN G3NE4U dismissed")
    }

    func testShowSkipsOwnAndOwnSuspect() {
        let plain = src(1, flags: launch | muted)
        let own = src(2, flags: launch | muted | suspect)
        let answered = src(3, srcId: 9, flags: launch | muted)
        let ignoredLaunch = src(4, flags: launch | muted | ignored)
        let answers = BtrxOwnAnswers().plus(key: 3, srcId: 9)
        let sources = [plain, own, answered, ignoredLaunch]
        XCTAssertEqual(BtrxShowLaunch.unmuteKeys(sources, answers: answers), [1])
        XCTAssertEqual(BtrxShowLaunch.counts(sources, answers: answers).muted, 1)
        XCTAssertEqual(BtrxShowLaunch.counts(sources, answers: answers).flagged, 1)
        XCTAssertTrue(BtrxShowLaunch.isOwn(own, answers: answers))
        XCTAssertFalse(BtrxShowLaunch.isOwn(plain, answers: BtrxOwnAnswers()))
    }

    func testRecentListWindowAndSort() {
        let now: Int64 = 1_000_000_000
        let fresh = src(1, last: now - 119_000_000, reports: 3)
        let quiet = src(2, last: now - 121_000_000, reports: 3)
        let brandNew = src(3, first: now - 179_000_000, last: now - 200_000_000, reports: 1)
        let oldNew = src(4, first: now - 181_000_000, last: now - 200_000_000)
        let ignoredSrc = src(5, flags: ignored, last: now)
        let gone = src(6, last: now, link: BtrxIdentText.linkSuperseded)
        let newest = src(7, last: now - 1_000_000)
        let list = BtrxRecentSources.list([quiet, fresh, brandNew, oldNew, ignoredSrc, gone, newest], nowUs: now)
        XCTAssertEqual(list.map { $0.key }, [7, 1, 3])
        XCTAssertEqual(BtrxRecentSources.heard(nowUs: now, lastUs: now - 5_000_000).text, "heard 5 s ago")
        XCTAssertFalse(BtrxRecentSources.heard(nowUs: now, lastUs: now - 5_000_000).dimmed)
        XCTAssertTrue(BtrxRecentSources.heard(nowUs: now, lastUs: now - 6_000_000).dimmed)
    }

    func testNewSourceChipLifetime() {
        let now: Int64 = 50_000_000
        func heard(_ key: UInt64, first: Int64, last: Int64, flags: UInt32 = 0) -> BtrxBearingSource {
            src(key, flags: flags, first: first, last: last)
        }
        let live = heard(1, first: 1, last: now)
        XCTAssertEqual(BtrxNewSourceChip.pick([live], nowUs: now, dismissed: [], focusKey: 0, labelOf: { $0.uiName })?.ageS, 0)
        XCTAssertNotNil(BtrxNewSourceChip.pick([heard(1, first: 1, last: now - 60_000_000)], nowUs: now, dismissed: [], focusKey: 0, labelOf: { _ in "N" }))
        XCTAssertNil(BtrxNewSourceChip.pick([heard(1, first: 1, last: now - 60_000_001)], nowUs: now, dismissed: [], focusKey: 0, labelOf: { _ in "N" }))
        XCTAssertNil(BtrxNewSourceChip.pick([heard(1, first: 1, last: now, flags: muted)], nowUs: now, dismissed: [], focusKey: 0, labelOf: { _ in "N" }))
        XCTAssertNil(BtrxNewSourceChip.pick([heard(1, first: 1, last: now, flags: suspect)], nowUs: now, dismissed: [], focusKey: 0, labelOf: { _ in "N" }))
        XCTAssertNil(BtrxNewSourceChip.pick([heard(1, first: 1, last: now, flags: launch)], nowUs: now, dismissed: [], focusKey: 0, labelOf: { _ in "N" }))
        XCTAssertNil(BtrxNewSourceChip.pick([live], nowUs: now, dismissed: [1], focusKey: 0, labelOf: { _ in "N" }))
        XCTAssertNil(BtrxNewSourceChip.pick([live], nowUs: now, dismissed: [], focusKey: 1, labelOf: { _ in "N" }))
        let older = heard(2, first: 10, last: now)
        let newer = heard(3, first: 20, last: now - 1_000_000)
        XCTAssertEqual(BtrxNewSourceChip.pick([older, newer], nowUs: now, dismissed: [], focusKey: 0, labelOf: { $0.shortID })?.key, 3)
        XCTAssertEqual(BtrxNewSourceChip.Chip(key: 3, label: "DJI", ageS: 4).text, "New: DJI · 4 s ago · Focus")
    }

    func testDirectionCueSectorsAmbiguousNeedKAndNoRay() {
        let now: Int64 = 10_000_000
        func line(_ rel: Float, ambiguous: Bool = false, effective: Float = 5.2, yaw: Double? = 0) -> String? {
            let s = src(1, ray: ray(centre: rel, t: now, ambiguous: ambiguous), effective: effective)
            return BtrxDirectionCue.line(s, yawDeg: yaw, nowUs: now)
        }
        XCTAssertEqual(line(0), "Direction: AHEAD (rough, 0 s ago)")
        XCTAssertEqual(line(22.5), "Direction: AHEAD (rough, 0 s ago)")
        XCTAssertEqual(line(-22.5), "Direction: AHEAD (rough, 0 s ago)")
        XCTAssertTrue(line(22.6)!.hasPrefix("Direction: RIGHT-AHEAD"))
        XCTAssertTrue(line(-22.6)!.hasPrefix("Direction: LEFT-AHEAD"))
        XCTAssertTrue(line(67.5)!.hasPrefix("Direction: RIGHT-AHEAD"))
        XCTAssertTrue(line(67.6)!.hasPrefix("Direction: RIGHT ("))
        XCTAssertTrue(line(-90)!.hasPrefix("Direction: LEFT ("))
        XCTAssertTrue(line(112.4)!.hasPrefix("Direction: RIGHT ("))
        XCTAssertTrue(line(112.5)!.hasPrefix("Direction: RIGHT-BEHIND"))
        XCTAssertTrue(line(-112.5)!.hasPrefix("Direction: LEFT-BEHIND"))
        XCTAssertTrue(line(157.4)!.hasPrefix("Direction: RIGHT-BEHIND"))
        XCTAssertTrue(line(157.5)!.hasPrefix("Direction: BEHIND"))
        XCTAssertTrue(line(180)!.hasPrefix("Direction: BEHIND"))
        XCTAssertTrue(line(-180)!.hasPrefix("Direction: BEHIND"))
        XCTAssertEqual(line(90, ambiguous: true), "Direction: RIGHT side, front or back unsure (rough, 0 s ago)")
        XCTAssertEqual(line(0, ambiguous: true), "Direction: ahead or behind (rough, 0 s ago)")
        XCTAssertEqual(line(0, effective: 8), "Direction: AHEAD (0 s ago)")
        XCTAssertEqual(line(0, effective: 0), "Direction: AHEAD (rough, 0 s ago)")
        XCTAssertFalse(line(0)!.contains("need ~"))
        let none = src(1, last: now, effective: 5.2)
        XCTAssertEqual(BtrxDirectionCue.line(none, yawDeg: 0, nowUs: now), "Heard, no direction yet")
        XCTAssertEqual(line(0, yaw: nil), "Heard, no direction yet")
        let old = src(1, ray: ray(centre: 0, t: now - 31_000_000), effective: 5.2)
        XCTAssertNil(BtrxDirectionCue.line(old, yawDeg: 0, nowUs: now))
        XCTAssertEqual(BtrxDirectionCue.rayMaxAgeS, 8)
        let est = src(1, est: BtrxBearingEstimate(lat: 1, lon: 2, axisMajor1sM: 9, axisMinor1sM: 4, axisMajorDeg: 10,
                                                  ambiguous: false, secondLat: 0, secondLon: 0, secondMass: 0))
        XCTAssertNil(BtrxDirectionCue.line(est, yawDeg: 0, nowUs: now))
        XCTAssertEqual(BtrxDirectionCue.cueField(est, yawDeg: 0, nowUs: now, focused: true), "cue=\"-\"")
    }

    func testDrawAndHeadingLogs() {
        let now: Int64 = 5_000_000
        let s = src(1, srcId: 60811, ray: ray(centre: 10, t: now), effective: 5.2, name: "Phone")
        var named = s
        named.shortLabel = "Phone"
        let line = BtrxBearingDrawLog.line(named, label: "Phone", focused: true, yawDeg: 90.04, rollDistrusted: true, nowUs: now)
        XCTAssertTrue(line.hasPrefix("BBDRAW src=60811 label=Phone focus=1 hdg=90.0 ray=10.0/12.0/80/0/- apex=0.000000 0.000000 rayt=5000000 est=0 maj2s=0 min2s=0 axis=0 eff=5.2 rssi=- roll=distrusted "))
        XCTAssertTrue(line.contains("cue=\"Direction:"))
        let empty = BtrxBearingDrawLog.line(src(7, srcId: 7), label: "Phone", focused: false, yawDeg: nil, rollDistrusted: true, nowUs: 0)
        XCTAssertTrue(empty.contains("ray=-/-/-/-/- apex=- - rayt=- est="))
        let drawn = src(1, ray: BtrxBearingRay(apexLat: 39.153069, apexLon: -121.131366, centreTrueDeg: 10,
                                               halfWidthDeg: 12, lengthM: 80, mirrorTrueDeg: nil, tUs: now, ambiguous: false))
        let withRay = BtrxBearingDrawLog.line(drawn, label: "Phone", focused: false, yawDeg: nil, rollDistrusted: false, nowUs: 0)
        XCTAssertTrue(withRay.contains("ray=10.0/12.0/80/0/- apex=39.153069 -121.131366 rayt=5000000 est="))
        XCTAssertTrue(BtrxBearingDrawLog.included(named, focusKey: 1))
        XCTAssertFalse(BtrxBearingDrawLog.included(src(2, flags: muted, ray: ray(centre: 1, t: now)), focusKey: 0))
        XCTAssertEqual(BtrxHeadingLog.line(tMs: 1_700_000_000_000, rawCamYawDeg: 123.4567, yawTrueDeg: 33.4567, stream: "R2C-1"),
                       "BBHDG t_ms=1700000000000 raw_cam_yaw=123.457 rule=cam_minus_90 yaw_true=33.457 stream=R2C-1")
    }

    func testWarningStringsExact() {
        XCTAssertEqual(BtrxDirectionCue.rollWarning(mountCalibrated: nil, airborne: false), BtrxReadiness.imuRollText)
        XCTAssertEqual(BtrxPodMuteSync.notTaken("Phone"), "Drone Pod did not take the mute for Phone.")
        XCTAssertEqual(BtrxPodMuteSync.noMutes(2), "Drone Pod reports no mutes; the app is still muting 2 source(s).")
        XCTAssertEqual(BtrxPodMuteSync.overflow(3), "Drone Pod mute list full: 3 lower-priority source(s) muted in the app only.")
        XCTAssertFalse(BtrxPodMuteSync.overflow(3).contains("(8)"))
        var input = BtrxBearingStatusInput(stats: nil, designator: "R2C-1", liveStreams: 1, steerAgeS: 0, yawAgeS: 0,
                                            positionAgeS: 0, drawing: true, allHidden: false)
        XCTAssertNil(BtrxBearingText.statusLine(input))
        var stats = BtrxBearingStats(reportsIn: 1, entriesIn: 1, used: 1, gated: 0, noHeading: 0, noPosition: 0, lateDropped: 0,
                                     ringDropped: 0, bucketsExpiredEarly: 0, ignored: 0, backlogHistory: 0, steerTruncated: 0,
                                     extrasUnresolved: 0, provisionalMerges: 0, deskLostKnown: false, deskLost: 0, deskLostSinceConnect: 0,
                                     podALost: 0, tilesInUse: 0, tilesTotal: 0, fadeTotalS: 0, fadeShapeP: 0, podOffsetMs: 0, podOffsetErrMs: 0,
                                     offsetSource: 0, podSession: 0, displayLagMs: 0, lag: [])
        stats.rollDistrusted = true
        input.stats = stats
        input.notices = ["Drone Pod did not take the mute for Phone."]
        XCTAssertEqual(BtrxBearingText.statusLine(input),
                       BtrxReadiness.imuRollText + "\nDrone Pod did not take the mute for Phone.")
    }
}
