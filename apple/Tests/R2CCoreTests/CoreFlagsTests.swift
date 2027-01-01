import XCTest
@testable import R2CCore

final class CoreFlagsTests: XCTestCase {
    override func setUp() {
        CoreFlags.resetToShippingDefaults()
    }

    func testShippingDefaultsKeepLegacyPath() {
        let expected = CoreFlags.allFlagsRequested()
        XCTAssertEqual(expected, CoreFlags.ping)
        XCTAssertEqual(expected, CoreFlags.btrxDisplayGate)
        XCTAssertEqual(expected, CoreFlags.mapCoverage)
    }

    func testDisplayGateLegacyUnchangedWhenFlagOff() {
        XCTAssertTrue(BtrxEstimateDisplayGate.allows(plusMinus2sM: 100, previouslyShown: false))
        XCTAssertFalse(BtrxEstimateDisplayGate.allows(plusMinus2sM: 100.1, previouslyShown: false))
        XCTAssertTrue(BtrxEstimateDisplayGate.allows(plusMinus2sM: 110, previouslyShown: true))
        XCTAssertFalse(BtrxEstimateDisplayGate.allows(plusMinus2sM: 110.1, previouslyShown: true))
    }

    func testRustPingWhenBindingsPresent() throws {
        guard let pong = R2cNative.ping("stage0") else {
            throw XCTSkip("R2CCoreFFI is not linked in this build")
        }
        XCTAssertEqual(pong, "r2c-core:stage0")
    }
}
