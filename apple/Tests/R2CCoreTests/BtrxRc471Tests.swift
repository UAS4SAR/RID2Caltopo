import CBtrxBearing
import XCTest
@testable import R2CCore

/// SPEC-471: BBDRAW, BBELL, and the BBv1 P position line never carry a coordinate.
final class BtrxRc471Tests: XCTestCase {
    func testDrawEllipseAndPoseLinesOmitCoordinates() {
        let lat = 39.153069
        let lon = -121.131366
        let ray = BtrxBearingRay(apexLat: lat, apexLon: lon, centreTrueDeg: 10, halfWidthDeg: 12, lengthM: 80,
                                  mirrorTrueDeg: nil, tUs: 5_000_000, ambiguous: false)
        var src = BtrxBearingSource(index: 0, key: 1, shortID: "AbCdEf", provisional: false, devClass: 2, rgb: 1, flags: 0,
                                     firstHeardUs: 0, lastHeardUs: 0, reportsIn: 1, reportsUsed: 1, reportsInWindow: 1,
                                     peakAlpha: 0.5, estimate: nil, latestRay: ray, srcId: 7)
        src.shortLabel = "Phone"
        let draw = BtrxBearingDrawLog.line(src, label: "Phone", focused: false, yawDeg: 90, rollDistrusted: false, nowUs: 0)
        let bell = BtrxRayFit.logLine(src: 7, rays: 3, spread: 22.4, major: 14.6, minor: 9.2, kind: "est", d2: 0, lat: lat, lon: lon)
        let pose = BtrxPoseTrace.position(tUs: 1_700_000_000_000_000, mask: UInt32(BTRX_BEARING_POSE_POSITION), lat: lat, lon: lon, agl: Float(42.5))
        let literals = ["39.153069", "-121.131366", "121.131366", "39.1530690"]
        for line in [draw, bell, pose] {
            XCTAssertNil(coordinateLeak(line, literals), line)
        }
        XCTAssertTrue(draw.contains("apex=<redacted>"))
        XCTAssertTrue(draw.contains("ray=10.0/12.0/80/0/-"))
        XCTAssertTrue(draw.contains("rayt=5000000"))
        XCTAssertTrue(bell.contains("ctr=<redacted>"))
        XCTAssertTrue(bell.contains("maj2s=15"))
        XCTAssertFalse(bell.contains("39.15"))
        XCTAssertEqual(pose.split(separator: " ").map(String.init),
                       ["BBv1", "P", "1700000000000000", "1", "<redacted>", "<redacted>", "42.5", "0", "0", "0"])
    }

    private func coordinateLeak(_ line: String, _ literals: [String]) -> String? {
        for lit in literals where line.contains(lit) { return lit }
        guard let re = try? NSRegularExpression(pattern: #"[-+]?\d+\.\d{4,}"#) else { return "regex" }
        let ns = line as NSString
        for m in re.matches(in: line, range: NSRange(location: 0, length: ns.length)) {
            let token = ns.substring(with: m.range)
            if let v = Double(token), abs(v) <= 180 { return token }
        }
        return nil
    }
}
