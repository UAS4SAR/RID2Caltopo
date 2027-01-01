import Foundation

/// Whether a 2-sigma semi-major may be drawn. A hidden estimate appears at
/// ``BtrxRc35/ellipseMaxEstimateMajorM`` or below. A visible estimate stays until it
/// exceeds ``BtrxRc35/ellipseEstimateHysteresisMajorM``.
public enum BtrxEstimateDisplayGate {
    public static func allows(plusMinus2sM: Double, previouslyShown: Bool) -> Bool {
        let limit = previouslyShown
            ? BtrxRc35.ellipseEstimateHysteresisMajorM
            : BtrxRc35.ellipseMaxEstimateMajorM
        if (CoreFlags.btrxDisplayGate || CoreFlags.btrxFits), let rust = R2cNative.estimateDisplayAllows(plusMinus2sM: plusMinus2sM, previouslyShown: previouslyShown) {
            return rust
        }
        return plusMinus2sM.isFinite && plusMinus2sM <= limit
    }

    /// Cap used for this decision: 100 m to appear, 110 m to stay.
    public static func capM(previouslyShown: Bool) -> Double {
        previouslyShown ? BtrxRc35.ellipseEstimateHysteresisMajorM : BtrxRc35.ellipseMaxEstimateMajorM
    }
}

/// Per-source display memory for the estimate gate. Map drawing and labels share it.
public final class BtrxEstimateDisplayState: @unchecked Sendable {
    public static let shared = BtrxEstimateDisplayState()
    private let lock = NSLock()
    private var shown: [UInt64: Bool] = [:]

    public init() {}

    public func previouslyShown(key: UInt64) -> Bool {
        lock.lock(); defer { lock.unlock() }
        return shown[key] == true
    }

    /// Updates and returns whether this source's estimate may be drawn.
    public func allows(key: UInt64, plusMinus2sM: Double) -> Bool {
        lock.lock(); defer { lock.unlock() }
        let next = BtrxEstimateDisplayGate.allows(
            plusMinus2sM: plusMinus2sM,
            previouslyShown: shown[key] == true
        )
        shown[key] = next
        return next
    }

    public func forget(key: UInt64) {
        lock.lock(); shown.removeValue(forKey: key); lock.unlock()
    }

    public func reset() {
        lock.lock(); shown.removeAll(); lock.unlock()
    }
}
