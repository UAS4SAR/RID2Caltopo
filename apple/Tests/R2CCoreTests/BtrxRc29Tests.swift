import XCTest
@testable import R2CCore

/// RC-29: rotation confirmation window is a saved setting (10...120 s, step 5, default 20).
final class BtrxRc29Tests: XCTestCase {
    func testClampSnapDefaultAndText() {
        XCTAssertEqual(BtrxBearingSettings().linkConfirmS, 20)
        XCTAssertEqual(BtrxBearingSettings(fadeTotalS: 60, fadeShapeP: 2).linkConfirmS, 20)
        let cases: [(Float, Float)] = [
            (13, 15), (12, 10), (12.5, 15), (17.5, 20), (5, 10), (200, 120), (20, 20), (10, 10), (120, 120),
        ]
        for (raw, want) in cases {
            XCTAssertEqual(BtrxBearingSettings(linkConfirmS: raw).clamped().linkConfirmS, want, "\(raw)")
        }
        XCTAssertEqual(BtrxBearingSettings(linkConfirmS: .nan).clamped().linkConfirmS, 20)
        let faded = BtrxBearingSettings(fadeTotalS: 5, fadeShapeP: 9, linkConfirmS: 13).clamped()
        XCTAssertEqual(faded.fadeTotalS, BtrxBearingSettings.minTotalS)
        XCTAssertEqual(faded.fadeShapeP, BtrxBearingSettings.maxShapeP)
        XCTAssertEqual(faded.linkConfirmS, 15)
        XCTAssertEqual(BtrxBearingText.rotationConfirm, "Rotation confirmation")
        XCTAssertEqual(BtrxBearingText.seconds(20), "20 s")
        XCTAssertEqual(BtrxBearingText.seconds(1), "1 s")
        XCTAssertEqual(BtrxBearingText.rotationConfirmHint,
                       "How long the old address must stay silent before the new one takes over its identity.")
    }

    func testOldFadeJsonDefaultsLinkConfirmAndRoundTrips() throws {
        let old = Data(#"{"fadeTotalS":600,"fadeShapeP":1.5}"#.utf8)
        let decoded = try JSONDecoder().decode(BtrxBearingSettings.self, from: old)
        XCTAssertEqual(decoded.fadeTotalS, 600)
        XCTAssertEqual(decoded.fadeShapeP, 1.5)
        XCTAssertEqual(decoded.linkConfirmS, 20)
        let missingNull = Data(#"{"fadeTotalS":120,"fadeShapeP":2,"linkConfirmS":null}"#.utf8)
        XCTAssertEqual(try JSONDecoder().decode(BtrxBearingSettings.self, from: missingNull).linkConfirmS, 20)
        let again = try JSONDecoder().decode(BtrxBearingSettings.self,
                                              from: JSONEncoder().encode(BtrxBearingSettings(linkConfirmS: 40)))
        XCTAssertEqual(again.linkConfirmS, 40)
        XCTAssertEqual(again.fadeTotalS, BtrxBearingSettings.defaultTotalS)
        XCTAssertEqual(again.fadeShapeP, BtrxBearingSettings.defaultShapeP)
    }

    func testStartWritesTheWindowAndSetLinkConfirmLogsChangesOnly() {
        let clock = Clock()
        var lines: [String] = []
        let layer = withUnsafeMutablePointer(to: &lines) { lines in
            BtrxBearingLayer(monoUs: { clock.us }, wallMs: { 1_790_000_000_000 + clock.us / 1000 },
                             log: { lines.pointee.append($0) }, incidentKey: { [UInt8](repeating: 7, count: 16) })
        }
        layer.setLinkConfirm(12.5)
        XCTAssertEqual(lines, ["bearing: rotation confirmation 15 s"])
        layer.setLinkConfirm(15)
        XCTAssertEqual(lines.count, 1, "same clamped value is not logged again")
        XCTAssertTrue(layer.start(settings: BtrxBearingSettings(linkConfirmS: 40), trace: false, linkUp: true))
        XCTAssertEqual(lines.filter { $0 == "bearing: rotation confirmation 40 s" }.count, 1)
        layer.setLinkConfirm(40)
        XCTAssertEqual(lines.filter { $0 == "bearing: rotation confirmation 40 s" }.count, 1)
        layer.setLinkConfirm(9)
        XCTAssertTrue(lines.contains("bearing: rotation confirmation 10 s"))
        for _ in 0..<5 { layer.tick { _, _ in true }; clock.us += 200_000 }
        layer.stop()
    }

    private final class Clock: @unchecked Sendable { var us: Int64 = 100_000_000 }
}
