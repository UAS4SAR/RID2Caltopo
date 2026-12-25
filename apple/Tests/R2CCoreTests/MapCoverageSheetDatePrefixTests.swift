import XCTest
@testable import R2CCore

final class MapCoverageSheetDatePrefixTests: XCTestCase {
    let la = TimeZone(identifier: "America/Los_Angeles")!
    let dec25 = Date(timeIntervalSince1970: 1_798_220_760)

    func testTitlesCarryLocalDayPrefix() {
        XCTAssertEqual(MapCoveragePublisher.dayPrefix(now: dec25, timeZone: la), "25Dec")
        XCTAssertEqual(MapCoveragePublisher.datedSheetTitle(deviceName: "Ken T.'s Samsung SM-X350", mode: .ir, now: dec25, timeZone: la),
                       "25Dec Ken T.'s Samsung SM-X350 IR Coverage")
        XCTAssertEqual(MapCoveragePublisher.datedSheetTitle(deviceName: "Ken T.'s Samsung SM-X350", mode: .visual, now: dec25, timeZone: la),
                       "25Dec Ken T.'s Samsung SM-X350 Visual Coverage")
    }

    func testPrefixUsesLocalDayNotUtcAndPadsSingleDigitDays() {
        let utcNextDay = dec25.addingTimeInterval(7 * 3600 + 34 * 60)
        XCTAssertEqual(MapCoveragePublisher.dayPrefix(now: utcNextDay, timeZone: la), "25Dec")
        XCTAssertEqual(MapCoveragePublisher.dayPrefix(now: utcNextDay, timeZone: TimeZone(identifier: "UTC")!), "26Dec")
        XCTAssertEqual(MapCoveragePublisher.dayPrefix(now: dec25.addingTimeInterval(-23 * 86400), timeZone: la), "02Dec")
    }

    func testPrefixIsIdempotent() {
        let base = MapCoveragePublisher.sheetTitle(deviceName: "Ken T.'s Samsung SM-X350", mode: .ir)
        let once = MapCoveragePublisher.datedSheetTitle(deviceName: "Ken T.'s Samsung SM-X350", mode: .ir, now: dec25, timeZone: la)
        XCTAssertEqual(once, "25Dec " + base)
        // Re-dating an already prefixed title replaces the prefix instead of stacking another.
        let nextDay = MapCoveragePublisher.datedSheetTitle(deviceName: once, mode: .ir, now: dec25.addingTimeInterval(86400), timeZone: la)
        XCTAssertEqual(nextDay, "26Dec " + base)
        XCTAssertEqual(MapCoveragePublisher.datedSheetTitle(deviceName: once, mode: .ir, now: dec25, timeZone: la), once)
    }

    func testSameDayKeepsSheetIDAndNewDayGetsNewSheetID() {
        let d25 = MapCoveragePublisher.dayPrefix(now: dec25, timeZone: la)
        let d25Later = MapCoveragePublisher.dayPrefix(now: dec25.addingTimeInterval(3600), timeZone: la)
        let d26 = MapCoveragePublisher.dayPrefix(now: dec25.addingTimeInterval(86400), timeZone: la)
        let a = MapCoveragePublisher.datedDeterministicSheetID(deviceID: "dev", mapID: "MAP", mode: .ir, dayPrefix: d25)
        XCTAssertEqual(a, MapCoveragePublisher.datedDeterministicSheetID(deviceID: "dev", mapID: "MAP", mode: .ir, dayPrefix: d25Later))
        XCTAssertNotEqual(a, MapCoveragePublisher.datedDeterministicSheetID(deviceID: "dev", mapID: "MAP", mode: .ir, dayPrefix: d26))
        XCTAssertNotEqual(a, MapCoveragePublisher.datedDeterministicSheetID(deviceID: "dev", mapID: "MAP", mode: .visual, dayPrefix: d25))
        XCTAssertNotEqual(a, MapCoveragePublisher.deterministicSheetID(deviceID: "dev", mapID: "MAP", mode: .ir))
    }

    func testStoredSheetFromEarlierDayIsNotReused() {
        let today = "26Dec Ken T.'s Samsung SM-X350 IR Coverage"
        let sheets = [MapCoveragePublisher.MapSheet(id: "y1", title: "25Dec Ken T.'s Samsung SM-X350 IR Coverage"),
                      MapCoveragePublisher.MapSheet(id: "t1", title: today)]
        XCTAssertNil(MapCoveragePublisher.storedSheetIDForTitle(sheets, storedID: "y1", title: today))
        XCTAssertEqual(MapCoveragePublisher.storedSheetIDForTitle(sheets, storedID: "t1", title: today), "t1")
        XCTAssertNil(MapCoveragePublisher.matchExistingSheet(sheets.filter { $0.id != "t1" }, deterministicID: "det-26",
                                                            storedID: MapCoveragePublisher.storedSheetIDForTitle(sheets, storedID: "y1", title: today), title: today))
    }
}
