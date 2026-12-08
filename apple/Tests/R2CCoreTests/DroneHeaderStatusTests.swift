import Foundation
import Testing
@testable import R2CCore

/// RC-44 header: five fixed fields, a five-second hold, then a steady em dash.
private let headerT0 = Date(timeIntervalSince1970: 1_000_000)

private func headerStatus(
    ato: Double? = 6,
    agl: Double? = 9,
    aolFeet: Double? = -2,
    aolStatus: OperationalMeasurementStatus? = nil,
    range: Double? = 42,
    heading: Double? = 7,
    headingLabel: String = "HDG",
    positionStale: Bool = false,
    atoStatus: OperationalMeasurementStatus = .available,
    aglStatus: OperationalMeasurementStatus = .available,
    now: Date = headerT0,
    key: String = "drone-a",
    hold: DroneHeaderHold
) -> String {
    let status = aolStatus ?? (aolFeet == nil ? .unknown : .available)
    return OperationalAircraftDisplay.headerStatus(
        droneKey: key,
        atoFeet: ato,
        aglFeet: agl,
        aglStale: false,
        rangeFeet: range,
        headingDegrees: heading,
        headingLabel: headingLabel,
        positionStale: positionStale,
        aol: OperationalAOLState(feet: aolFeet, status: status),
        atoStatus: atoStatus,
        aglStatus: aglStatus,
        now: now,
        hold: hold
    )
}

@Test func droneHeaderKeepsFiveFieldsInDrawnOrder() throws {
    let text = headerStatus(hold: DroneHeaderHold())
    var at = text.startIndex
    for label in ["ATO:", "AGL:", "AOL:", "HDG:", "RNG:"] {
        let next = try #require(text.range(of: label, range: at..<text.endIndex))
        at = next.upperBound
    }
    #expect(!text.contains("?"))
}

@Test func droneHeaderHeadingSlotStaysBeforeRange() throws {
    let text = headerStatus(heading: 91, headingLabel: "CAM", hold: DroneHeaderHold())
    let camera = try #require(text.range(of: "CAM:"))
    let range = try #require(text.range(of: "RNG:"))
    #expect(camera.lowerBound < range.lowerBound)
    #expect(!text.contains("HDG:"))
    #expect(!text.contains("?"))
}

@Test func droneHeaderHoldsThenDashesThenRecovers() {
    let hold = DroneHeaderHold()
    let good = headerStatus(now: headerT0, hold: hold)
    #expect(good.contains("6'"))
    let started = headerStatus(
        ato: nil, agl: nil, aolFeet: nil, range: nil, heading: nil,
        positionStale: true, now: headerT0, hold: hold
    )
    #expect(started == good)
    let within = headerStatus(
        ato: nil, agl: nil, aolFeet: nil, range: nil, heading: nil,
        positionStale: true, now: headerT0.addingTimeInterval(DroneHeaderHold.holdSeconds), hold: hold
    )
    #expect(within == good)
    #expect(!within.contains("?"))
    let expired = headerStatus(
        ato: nil, agl: nil, aolFeet: nil, range: nil, heading: nil,
        positionStale: true, now: headerT0.addingTimeInterval(DroneHeaderHold.holdSeconds + 0.001), hold: hold
    )
    #expect(expired.contains("\u{2014}"))
    #expect(!expired.contains("6'"))
    #expect(!expired.contains("?"))
    #expect(!expired.contains("POS?"))
    let back = headerStatus(ato: 66, now: headerT0.addingTimeInterval(DroneHeaderHold.holdSeconds + 1), hold: hold)
    #expect(back.contains("66'"))
    #expect(!back.contains("\u{2014}"))
}

@Test func droneHeaderFixedWidthsDoNotMoveLaterFields() throws {
    let narrow = headerStatus(ato: 6, agl: 9, aolFeet: -5, range: 42, heading: 7, hold: DroneHeaderHold())
    let wide = headerStatus(ato: 125, agl: 90, aolFeet: -25, range: 4200, heading: 273, hold: DroneHeaderHold())
    let hold = DroneHeaderHold()
    _ = headerStatus(now: headerT0, hold: hold)
    _ = headerStatus(ato: nil, agl: nil, aolFeet: nil, range: nil, heading: nil, now: headerT0, hold: hold)
    let dashed = headerStatus(
        ato: nil, agl: nil, aolFeet: nil, range: nil, heading: nil,
        now: headerT0.addingTimeInterval(DroneHeaderHold.holdSeconds + 0.001), hold: hold
    )
    for label in [" AGL:", " AOL:", " HDG:", " RNG:"] {
        let narrowAt = try #require(narrow.range(of: label)).lowerBound
        let wideAt = try #require(wide.range(of: label)).lowerBound
        let dashedAt = try #require(dashed.range(of: label)).lowerBound
        #expect(narrow.distance(from: narrow.startIndex, to: narrowAt) == wide.distance(from: wide.startIndex, to: wideAt))
        #expect(narrow.distance(from: narrow.startIndex, to: narrowAt) == dashed.distance(from: dashed.startIndex, to: dashedAt))
    }
}

@Test func droneHeaderHoldIsPerDrone() {
    let hold = DroneHeaderHold()
    _ = headerStatus(now: headerT0, key: "a", hold: hold)
    let other = headerStatus(
        ato: nil, agl: nil, aolFeet: nil, range: nil, heading: nil,
        now: headerT0, key: "b", hold: hold
    )
    #expect(!other.contains("6'"))
    #expect(other.contains("\u{2014}"))
}

@Test func droneHeaderStatusWordsNeverBecomeQuestionMarks() {
    let text = headerStatus(
        agl: 12,
        aolFeet: nil,
        aolStatus: .pending,
        range: nil,
        heading: nil,
        atoStatus: .calibrationRequired,
        aglStatus: .pending,
        hold: DroneHeaderHold()
    )
    #expect(!text.contains("?"))
    #expect(!text.contains("CAL"))
    #expect(!text.contains("Unk"))
    #expect(!text.contains("--"))
    for label in ["ATO:", "AGL:", "AOL:", "HDG:", "RNG:"] {
        #expect(text.contains(label))
    }
}
