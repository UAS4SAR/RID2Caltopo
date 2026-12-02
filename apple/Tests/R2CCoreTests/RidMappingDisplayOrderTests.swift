import Foundation
import Testing
@testable import R2CCore

private struct DisplayRow: Equatable {
    var owner: String
    var remoteID: String
    var designator: String = ""
}

private func displayOrder(_ rows: [DisplayRow]) -> [DisplayRow] {
    RidMappingDisplayOrder.sortedForDisplay(
        rows,
        ownerName: \.owner,
        remoteID: \.remoteID,
        designator: \.designator
    )
}

@Suite("RidMappingDisplayOrderTests")
struct RidMappingDisplayOrderTests {
    @Test func caseInsensitiveOwnerOrder() {
        let rows = [
            DisplayRow(owner: "  bob ", remoteID: "1"),
            DisplayRow(owner: "Alice", remoteID: "2"),
            DisplayRow(owner: "carol", remoteID: "3"),
        ]
        #expect(displayOrder(rows).map { $0.owner.trimmingCharacters(in: .whitespacesAndNewlines) } == ["Alice", "bob", "carol"])
    }

    @Test func blankOwnersSortLastAndThenByRemoteID() {
        let rows = [
            DisplayRow(owner: "   ", remoteID: "rid-b"),
            DisplayRow(owner: "Zoe", remoteID: "1"),
            DisplayRow(owner: "", remoteID: "RID-A"),
            DisplayRow(owner: " \n\t ", remoteID: "rid-c"),
            DisplayRow(owner: "Amy", remoteID: "2"),
            DisplayRow(owner: "  Zoe  ", remoteID: "0"),
        ]
        let sorted = displayOrder(rows)
        #expect(sorted.map(\.remoteID) == ["2", "0", "1", "RID-A", "rid-b", "rid-c"])
        let firstBlank = sorted.firstIndex { $0.owner.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
        #expect(firstBlank == 3)
        #expect(sorted.dropFirst(firstBlank ?? 0).allSatisfy { $0.owner.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty })
        #expect(sorted.prefix(firstBlank ?? 0).allSatisfy { !$0.owner.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty })
    }

    @Test func remoteIDTieBreakMatchesLocaleComparatorAndIgnoresCase() {
        let ordered = displayOrder([
            DisplayRow(owner: "Ann", remoteID: "id-2"),
            DisplayRow(owner: "Ann", remoteID: "ID-10"),
        ]).map(\.remoteID)
        let comparison = "id-2".localizedCaseInsensitiveCompare("ID-10")
        if comparison == .orderedAscending {
            #expect(ordered == ["id-2", "ID-10"])
        } else if comparison == .orderedDescending {
            #expect(ordered == ["ID-10", "id-2"])
        } else {
            #expect(ordered == ["id-2", "ID-10"])
        }
        let flipped = displayOrder([
            DisplayRow(owner: "Ann", remoteID: "ID-2"),
            DisplayRow(owner: "Ann", remoteID: "id-10"),
        ]).map(\.remoteID)
        #expect(ordered.map { $0.lowercased() } == flipped.map { $0.lowercased() })
        #expect("id-2".localizedCaseInsensitiveCompare("ID-2") == .orderedSame)

        let byDesignator = displayOrder([
            DisplayRow(owner: "Ann", remoteID: "id-2", designator: "zeta"),
            DisplayRow(owner: "ann", remoteID: "ID-2", designator: "alpha"),
        ]).map(\.designator)
        let designatorComparison = "zeta".localizedCaseInsensitiveCompare("alpha")
        #expect(byDesignator == (designatorComparison == .orderedDescending ? ["alpha", "zeta"] : ["zeta", "alpha"]))
    }

    @Test func stableWhenOwnerRemoteIDAndDesignatorMatch() {
        let rows = [
            DisplayRow(owner: "Sam", remoteID: "RID", designator: "one"),
            DisplayRow(owner: "sam", remoteID: "rid", designator: "ONE"),
            DisplayRow(owner: " SAM ", remoteID: "Rid", designator: "One"),
        ]
        #expect(displayOrder(rows) == rows)
    }

    @Test func emptyListStaysEmpty() {
        #expect(displayOrder([]).isEmpty)
    }

    @Test func namedOwnerIsNeverAfterABlankOwner() {
        let rows = [
            DisplayRow(owner: "", remoteID: "Z"),
            DisplayRow(owner: " ", remoteID: "A"),
            DisplayRow(owner: "nina", remoteID: "1"),
            DisplayRow(owner: "\t", remoteID: "M"),
            DisplayRow(owner: "Omar", remoteID: "2"),
        ]
        let sorted = displayOrder(rows)
        let firstBlank = sorted.firstIndex { $0.owner.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty } ?? sorted.endIndex
        #expect(sorted.prefix(firstBlank).map(\.owner) == ["nina", "Omar"])
        #expect(sorted.dropFirst(firstBlank).allSatisfy { $0.owner.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty })
    }
}
