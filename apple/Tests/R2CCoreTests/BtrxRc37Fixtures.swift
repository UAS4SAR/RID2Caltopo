import XCTest
@testable import R2CCore

/// SRC_REPORT / NEW_SIGNAL bytes the live-path tests feed instead of retired STEER / DETECT2.
enum BtrxRc37Fixtures {
    static func srcReport(rseq: Int = 1, tMs: Int64, srcId: Int, port: Int, stbd: Int,
                          flags: Int = BtrxProtocol.srcFAttOk, rollX2: Int = 0, pitchX2: Int = 0,
                          attAge: Int = 0, mute: Int = 0, age: Int = 0, nPort: Int? = nil, nStbd: Int? = nil) -> [UInt8] {
        let np = nPort ?? (port == BtrxRc37Wire.rssiNone ? 0 : 1)
        let ns = nStbd ?? (stbd == BtrxRc37Wire.rssiNone ? 0 : 1)
        var p = [UInt8](repeating: 0, count: 20)
        p[0] = UInt8(rseq & 0xFF)
        BtrxProtocol.putU32(&p, 1, UInt32(truncatingIfNeeded: tMs))
        p[5] = UInt8(flags & 0xFF)
        p[6] = UInt8(bitPattern: Int8(truncatingIfNeeded: rollX2))
        p[7] = UInt8(bitPattern: Int8(truncatingIfNeeded: pitchX2))
        p[8] = 0xFF; p[9] = 0xFF
        p[10] = UInt8(attAge & 0xFF)
        p[11] = UInt8(mute & 0xFF)
        p[14] = UInt8(srcId & 0xFF)
        p[15] = UInt8((srcId >> 8) & 0xFF)
        p[16] = UInt8(bitPattern: Int8(truncatingIfNeeded: port))
        p[17] = UInt8(bitPattern: Int8(truncatingIfNeeded: stbd))
        p[18] = UInt8(age & 0xFF)
        p[19] = UInt8(BtrxRc37Wire.counts(nPort: np, nStbd: ns))
        return p
    }

    /// Short NEW_SIGNAL so the engine will accept later SRC_REPORT records for `srcId`.
    static func newSignalShort(srcId: Int, mac: [UInt8] = [1, 2, 3, 4, 5, 6], addrType: Int = 0) -> [UInt8] {
        var p = [UInt8](repeating: 0, count: 12)
        p[0] = 11
        p[1] = UInt8(srcId & 0xFF)
        p[2] = UInt8((srcId >> 8) & 0xFF)
        p[3] = UInt8(addrType & 0x03)
        for i in 0..<min(6, mac.count) { p[4 + i] = mac[i] }
        return p
    }
}
