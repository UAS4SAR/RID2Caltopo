import Testing
@testable import R2CCore

@Suite struct MaximumIdlePolicyTests {
    @Test func absentLoadsAsThirty() {
        #expect(MaximumIdlePolicy.resolve(stored: nil, neverConfirmed: false, legacyMigrationPending: false) == 30)
    }

    @Test func negativeLoadsAsThirty() {
        #expect(MaximumIdlePolicy.resolve(stored: -5, neverConfirmed: false, legacyMigrationPending: false) == 30)
    }

    @Test func unconfirmedZeroLoadsAsThirty() {
        #expect(MaximumIdlePolicy.resolve(stored: 0, neverConfirmed: false, legacyMigrationPending: false) == 30)
    }

    @Test func confirmedZeroStaysDisabled() {
        #expect(MaximumIdlePolicy.resolve(stored: 0, neverConfirmed: true, legacyMigrationPending: false) == 0)
    }

    @Test func explicitPositivePreserved() {
        #expect(MaximumIdlePolicy.resolve(stored: 45, neverConfirmed: false, legacyMigrationPending: false) == 45)
    }

    @Test func legacyOneHundredTwentyMigratesWhenPending() {
        #expect(MaximumIdlePolicy.resolve(stored: 120, neverConfirmed: false, legacyMigrationPending: true) == 30)
        #expect(MaximumIdlePolicy.resolve(stored: 120, neverConfirmed: false, legacyMigrationPending: false) == 120)
    }

    @Test func normalizeForStoreRejectsUnconfirmedZero() {
        let rejected = MaximumIdlePolicy.normalizeForStore(value: 0, neverConfirmed: false)
        #expect(rejected.minutes == 30)
        #expect(rejected.neverConfirmed == false)
        let accepted = MaximumIdlePolicy.normalizeForStore(value: 0, neverConfirmed: true)
        #expect(accepted.minutes == 0)
        #expect(accepted.neverConfirmed == true)
        let negative = MaximumIdlePolicy.normalizeForStore(value: -3, neverConfirmed: true)
        #expect(negative.minutes == 30)
        #expect(negative.neverConfirmed == false)
    }

    @Test func transferSnapshotRequiresConfirmedFlagForZero() {
        #expect(MaximumIdlePolicy.resolveTransferSnapshot(minutes: nil, neverConfirmed: false) == 30)
        #expect(MaximumIdlePolicy.resolveTransferSnapshot(minutes: -1, neverConfirmed: true) == 30)
        #expect(MaximumIdlePolicy.resolveTransferSnapshot(minutes: 0, neverConfirmed: false) == 30)
        #expect(MaximumIdlePolicy.resolveTransferSnapshot(minutes: 0, neverConfirmed: true) == 0)
        #expect(MaximumIdlePolicy.resolveTransferSnapshot(minutes: 45, neverConfirmed: false) == 45)
    }
}
