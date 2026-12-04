import XCTest
@testable import R2CCore

/// Desk Pod choice: labels, sort, identifier, the ask-once state machine, who may be
/// connected, and the last-connected map. Same cases as Android's BtrxDeskPodChoiceTest.
final class BtrxDeskPodChoiceTests: XCTestCase {
    typealias Choice = BtrxDeskPodChoice

    func testHoursText() {
        XCTAssertEqual(Choice.singleLine(identifier: "0xfeedface", lastConnectedMs: nil, nowMs: 0),
                       "Pair with BTRX 0xfeedface - never paired")
        let now: Int64 = 10_000_000_000
        XCTAssertEqual(Choice.singleLine(identifier: "0xfeedface", lastConnectedMs: now - 12_600_000, nowMs: now),
                       "Pair with BTRX 0xfeedface - last paired 3.5 hours ago")
        XCTAssertEqual(Choice.hoursText(nowMs: 100, lastConnectedMs: 0), "0.0")
        XCTAssertEqual(Choice.singleLine(identifier: "0xfeedface", lastConnectedMs: now - 100, nowMs: now),
                       "Pair with BTRX 0xfeedface - last paired 0.0 hours ago")
        XCTAssertEqual(Choice.hoursText(nowMs: 3_600_000, lastConnectedMs: 0), "1.0")
        XCTAssertEqual(Choice.singleLine(identifier: "0xfeedface", lastConnectedMs: now - 3_600_000, nowMs: now),
                       "Pair with BTRX 0xfeedface - last paired 1.0 hours ago")
        XCTAssertEqual(Choice.hoursText(nowMs: 0, lastConnectedMs: 5_000), "0.0")
        XCTAssertEqual(Choice.hoursText(nowMs: 131_040_000, lastConnectedMs: 0), "36.4")
        XCTAssertTrue(Choice.hoursText(nowMs: 12_600_000, lastConnectedMs: 0).contains("."))
    }

    func testSortStrongestFirstTiesByIdentifierAtMostFive() {
        let seen = [
            seen("b", rssi: -40, node: 0x0000_0002),
            seen("a", rssi: -40, node: 0x0000_0001),
            seen("strong", rssi: -30, node: 0x0000_00aa),
            seen("w1", rssi: -70, node: 0x10),
            seen("w2", rssi: -80, node: 0x11),
            seen("w3", rssi: -90, node: 0x12),
            seen("w4", rssi: -100, node: 0x13),
        ]
        let prompt = Choice.makePrompt(seen: seen, rememberedAddress: nil, nowMs: 0)
        XCTAssertNil(prompt.singleLine)
        XCTAssertEqual(prompt.rows.map(\.address), ["strong", "a", "b", "w1", "w2"])
        XCTAssertEqual(prompt.rows.map(\.text), [
            "0x000000aa  -30 dBm",
            "0x00000001  -40 dBm",
            "0x00000002  -40 dBm",
            "0x00000010  -70 dBm",
            "0x00000011  -80 dBm",
        ])
        XCTAssertTrue(prompt.rows.allSatisfy { !$0.lastUsed })
    }

    func testLastUsedIsTheNewestTimestampOnly() {
        let now: Int64 = 50_000_000
        let seen = [
            seen("old", rssi: -40, node: 0x1, last: now - 10_000_000),
            seen("new", rssi: -60, node: 0xfeedface, last: now - 1_000),
            seen("never", rssi: -20, node: 0x3, last: nil),
        ]
        let prompt = Choice.makePrompt(seen: seen, rememberedAddress: "old", nowMs: now)
        XCTAssertEqual(prompt.rows.map(\.lastUsed), [false, false, true])
        XCTAssertEqual(prompt.rows.map(\.text)[2], "0xfeedface  -60 dBm (last used)")
        XCTAssertEqual(prompt.rows.filter(\.lastUsed).count, 1)
    }

    func testLastUsedFallsBackToTheRememberedAddress() {
        let seen = [
            seen("other", rssi: -30, node: 0x1),
            seen("saved", rssi: -50, node: 0x2),
        ]
        let prompt = Choice.makePrompt(seen: seen, rememberedAddress: "saved", nowMs: 0)
        XCTAssertEqual(prompt.rows.map(\.lastUsed), [false, true])
        XCTAssertEqual(prompt.rows[1].text, "0x00000002  -50 dBm (last used)")
    }

    func testNeverConnectedIsNotMarked() {
        let seen = [seen("a", rssi: -40, node: 0x1), seen("b", rssi: -50, node: 0x2)]
        let prompt = Choice.makePrompt(seen: seen, rememberedAddress: nil, nowMs: 0)
        XCTAssertTrue(prompt.rows.allSatisfy { !$0.lastUsed })
        let missed = Choice.makePrompt(seen: seen, rememberedAddress: "not-in-the-list", nowMs: 0)
        XCTAssertTrue(missed.rows.allSatisfy { !$0.lastUsed })
    }

    func testOneDeskPodUsesTheYesNoLine() {
        let prompt = Choice.makePrompt(seen: [seen("only", rssi: -55, node: 0xfeedface)], rememberedAddress: "only", nowMs: 0)
        XCTAssertEqual(prompt.rows.count, 1)
        XCTAssertEqual(prompt.singleLine, "Pair with BTRX 0xfeedface - never paired")
        XCTAssertEqual(prompt.rows[0].text, "0xfeedface  -55 dBm (last used)")
    }

    func testIdentifier() {
        XCTAssertEqual(Choice.hexID(0xfeedface), "0xfeedface")
        XCTAssertEqual(Choice.identifier(learnedNode: 0xfeedface, mac: "AA:BB:CC:DD:EE:FF", advertisedName: "Meshtastic_a1b2", peripheralUUID: "AABBCCDD-1111-2222-3333-444444444444"),
                       "0xfeedface")
        XCTAssertEqual(Choice.identifier(mac: "AA:BB:CC:DD:EE:FF"), "0xccddeeff" as String?)
        XCTAssertEqual(Choice.identifier(advertisedName: "Meshtastic_a1b2"), "0x0000a1b2" as String?)
        XCTAssertEqual(Choice.identifier(advertisedName: "BTRX_feedface"), "0xfeedface" as String?)
        XCTAssertEqual(Choice.identifier(learnedNode: nil, advertisedName: "Desk Pod", peripheralUUID: "AABBCCDD-1111-2222-3333-444444444444"),
                       "0xaabbccdd")
        XCTAssertEqual(Choice.identifier(learnedNode: nil, advertisedName: "Meshtastic_a1b2", peripheralUUID: "FFFFFFFF-1111-2222-3333-444444444444"),
                       "0x0000a1b2")
    }

    func testStateMachineAsksOnceAndDoesNotSwitchItself() {
        let first = Choice.makePrompt(seen: [seen("a", rssi: -40, node: 0x1)], rememberedAddress: nil, nowMs: 0)
        var state = Choice.offer(.notAsked, first)
        guard case .asking(let asked) = state else { return XCTFail("\(state)") }
        XCTAssertEqual(asked.rows[0].address, "a")

        let stronger = Choice.makePrompt(seen: [seen("b", rssi: -10, node: 0x2)], rememberedAddress: nil, nowMs: 0)
        state = Choice.answered(state, .yes)
        XCTAssertEqual(state, .approved("a"))
        state = Choice.offer(state, stronger)
        XCTAssertEqual(state, .approved("a"))

        var declined = Choice.offer(.notAsked, first)
        declined = Choice.answered(declined, .no)
        XCTAssertEqual(declined, .declined)
        declined = Choice.offer(declined, stronger)
        XCTAssertEqual(declined, .declined)

        var again = Choice.reset(declined)
        XCTAssertEqual(again, .notAsked)
        again = Choice.offer(again, stronger)
        guard case .asking = again else { return XCTFail("look again") }
        again = Choice.reset(again)
        again = Choice.offer(again, first)
        guard case .asking(let afterForget) = again else { return XCTFail("forget") }
        XCTAssertEqual(afterForget.rows[0].address, "a")
        let fresh = Choice.reset(.approved("a"))
        XCTAssertEqual(fresh, .notAsked)
        XCTAssertEqual(Choice.offer(fresh, first), .asking(first))
    }

    func testPickApprovesThatDeskPodNotTheStrongest() {
        let prompt = Choice.makePrompt(seen: [
            seen("strong", rssi: -20, node: 0x1),
            seen("other", rssi: -70, node: 0x2),
        ], rememberedAddress: nil, nowMs: 0)
        let asking = Choice.offer(.notAsked, prompt)
        XCTAssertEqual(Choice.answered(asking, .pick("other")), .approved("other"))
        XCTAssertEqual(Choice.answered(asking, .yes), asking)
        XCTAssertEqual(Choice.answered(asking, .pick("missing")), asking)
    }

    func testASecondScanDoesNotReplaceTheListOnScreen() {
        let first = Choice.makePrompt(seen: [seen("a", rssi: -40, node: 0x1)], rememberedAddress: nil, nowMs: 0)
        let second = Choice.makePrompt(seen: [seen("b", rssi: -10, node: 0x2)], rememberedAddress: nil, nowMs: 0)
        let asking = Choice.offer(.notAsked, first)
        XCTAssertEqual(Choice.offer(asking, second), asking)
    }

    /// The Yes holds for later scans. No/None, Look for Desk Pods, and Forget clear it.
    /// The in-app Bluetooth switch is not a ``Choice/reset``; the model test covers phase OFF.
    func testAcceptanceHoldsUntilTheUserChoosesAgain() {
        let first = Choice.makePrompt(seen: [seen("a", rssi: -40, node: 0x1)], rememberedAddress: nil, nowMs: 0)
        var state = Choice.answered(Choice.offer(.notAsked, first), .yes)
        XCTAssertEqual(state, .approved("a"))
        let other = Choice.makePrompt(seen: [seen("b", rssi: -10, node: 0x2)], rememberedAddress: nil, nowMs: 0)
        state = Choice.offer(state, other)
        XCTAssertEqual(state, .approved("a"))

        var declined = Choice.answered(Choice.offer(.notAsked, first), .no)
        XCTAssertEqual(declined, .declined)
        declined = Choice.offer(declined, other)
        XCTAssertEqual(declined, .declined)

        let looked = Choice.reset(.approved("a"))
        XCTAssertEqual(looked, .notAsked)
        guard case .asking = Choice.offer(looked, first) else { return XCTFail("Look for Desk Pods asks again") }
        XCTAssertEqual(Choice.reset(.approved("a")), .notAsked)
    }

    func testMayConnect() {
        XCTAssertFalse(Choice.mayConnect(approved: nil, address: "AA"))
        XCTAssertFalse(Choice.mayConnect(approved: "AA", address: "BB"))
        XCTAssertTrue(Choice.mayConnect(approved: "AA", address: "AA"))
    }

    func testLastConnectedMap() {
        let raw = Choice.serializeEpochMs(["b": 2, "a": 1])
        XCTAssertEqual(Choice.parseEpochMs(raw), ["a": 1, "b": 2])
        let garbage = raw + "\nnot a pair\n\naddr\tnope\n\t5\nneg\t-3\nok\t12\nbad\t12\textra"
        let parsed = Choice.parseEpochMs(garbage)
        XCTAssertEqual(parsed["a"], 1)
        XCTAssertEqual(parsed["b"], 2)
        XCTAssertEqual(parsed["ok"], 12)
        XCTAssertNil(parsed["addr"])
        XCTAssertNil(parsed["neg"])
        XCTAssertNil(parsed["bad"])
        XCTAssertEqual(Choice.forgetEpochMs(parsed, address: "a")["a"], nil)
        XCTAssertEqual(Choice.forgetEpochMs(parsed, address: "a")["b"], 2)
        XCTAssertEqual(Choice.parseEpochMs(nil), [:])
        XCTAssertEqual(Choice.parseEpochMs(""), [:])
    }

    private func seen(_ address: String, rssi: Int, node: UInt32, last: Int64? = nil) -> Choice.Seen {
        Choice.Seen(address: address, rssi: rssi, learnedNode: node, lastConnectedMs: last)
    }
}
