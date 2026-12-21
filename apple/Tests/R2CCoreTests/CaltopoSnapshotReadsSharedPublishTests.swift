import XCTest
@testable import R2CCore
import Foundation

private final class PathLog: @unchecked Sendable {
    static let shared = PathLog()
    private let lock = NSLock()
    private var paths: [String] = []
    func add(_ p: String) { lock.lock(); paths.append(p); lock.unlock() }
    func reset() { lock.lock(); paths = []; lock.unlock() }
    func all() -> [String] { lock.lock(); defer { lock.unlock() }; return paths }
}

private final class PathLogTransport: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        PathLog.shared.add(request.url!.path)
        let ts = Int64(Date().timeIntervalSince1970 * 1000)
        let data = Data(#"{"status":"ok","timestamp":\#(ts),"result":{"state":{"type":"FeatureCollection","features":[]}}}"#.utf8)
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: nil, headerFields: nil)!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: data); client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}

private final class SnapClock: @unchecked Sendable {
    private let lock = NSLock()
    private var t: TimeInterval = 1000
    func now() -> TimeInterval { lock.lock(); defer { lock.unlock() }; return t }
    func advance(_ s: TimeInterval) { lock.lock(); t += s; lock.unlock() }
}

private final class NoWaitClock: @unchecked Sendable {
    private let lock = NSLock()
    private var time: TimeInterval = 0
    private var waits: [TimeInterval] = []
    func now() -> TimeInterval { lock.lock(); defer { lock.unlock() }; return time }
    func advance(_ s: TimeInterval) { lock.lock(); time += s; waits.append(s); lock.unlock() }
    func delays() -> [TimeInterval] { lock.lock(); defer { lock.unlock() }; return waits }
}

/// Publish Both creates one client per mode; sharing CaltopoSnapshotReads makes the second read a delta.
final class CaltopoSnapshotReadsSharedPublishTests: XCTestCase {
    private func makeSession() -> URLSession {
        let config = URLSessionConfiguration.ephemeral; config.protocolClasses = [PathLogTransport.self]
        return URLSession(configuration: config)
    }

    func testSequentialClientsSharingSnapshotReadsUseDeltaOnSecondRead() async throws {
        let clock = NoWaitClock()
        let gate = CaltopoFullMapReads(now: { clock.now() }, sleep: { s in clock.advance(s) })
        let snapClock = SnapClock()
        let snapshots = CaltopoSnapshotReads(now: { snapClock.now() })
        let session = makeSession(); defer { session.invalidateAndCancel() }
        PathLog.shared.reset()
        let settings = CaltopoLiveConfiguration(mapID: "ABC123", credentialID: "fake", credentialSecretBase64: "dGVzdA==")
        // Visual publish, then IR publish: separate clients, same snapshot cache.
        let visual = try CaltopoLiveClient(configuration: settings, session: session, fullMapReads: gate, snapshotReads: snapshots)
        _ = try await visual.fetchMapArtifacts()
        snapClock.advance(30) // past the 20 s fresh-cache window, so the next read is a delta
        let ir = try CaltopoLiveClient(configuration: settings, session: session, fullMapReads: gate, snapshotReads: snapshots)
        _ = try await ir.fetchMapArtifacts()
        let paths = PathLog.shared.all()
        XCTAssertEqual(paths.count, 2, "\(paths)")
        XCTAssertTrue(paths.first?.hasSuffix("/since/0") ?? false, "\(paths)")
        XCTAssertFalse(paths.last?.hasSuffix("/since/0") ?? true, "second read should be a delta: \(paths)")
        XCTAssertEqual(clock.delays(), [], "no full-read cooldown wait")
    }

    func testSequentialClientsWithPrivateSnapshotReadsHitFullReadTwice() async throws {
        let clock = NoWaitClock()
        let gate = CaltopoFullMapReads(now: { clock.now() }, sleep: { s in clock.advance(s) })
        let session = makeSession(); defer { session.invalidateAndCancel() }
        PathLog.shared.reset()
        let settings = CaltopoLiveConfiguration(mapID: "ABC123", credentialID: "fake", credentialSecretBase64: "dGVzdA==")
        let visual = try CaltopoLiveClient(configuration: settings, session: session, fullMapReads: gate, snapshotReads: CaltopoSnapshotReads())
        _ = try await visual.fetchMapArtifacts()
        let ir = try CaltopoLiveClient(configuration: settings, session: session, fullMapReads: gate, snapshotReads: CaltopoSnapshotReads())
        _ = try await ir.fetchMapArtifacts()
        XCTAssertEqual(PathLog.shared.all().filter { $0.hasSuffix("/since/0") }.count, 2)
        XCTAssertEqual(clock.delays().count, 1, "second full read waits for the 90 s cooldown")
    }

    /// Production-style clients (ephemeral session, no explicit snapshotReads) share CaltopoSnapshotReads.shared,
    /// so the second client's read reuses the first client's snapshot instead of a second gated full read.
    func testDefaultInitializedClientsShareSnapshotReadsWithoutCooldown() async throws {
        let clock = NoWaitClock()
        let gate = CaltopoFullMapReads(now: { clock.now() }, sleep: { s in clock.advance(s) })
        let session = makeSession(); defer { session.invalidateAndCancel() }
        PathLog.shared.reset()
        let settings = CaltopoLiveConfiguration(mapID: "DEFAULTSHARE1", credentialID: "fake", credentialSecretBase64: "dGVzdA==")
        let mapView = try CaltopoLiveClient(configuration: settings, session: session, fullMapReads: gate)
        _ = try await mapView.fetchMapArtifacts()
        let coverage = try CaltopoLiveClient(configuration: settings, session: session, fullMapReads: gate)
        _ = try await coverage.fetchMapArtifacts()
        let paths = PathLog.shared.all()
        XCTAssertEqual(paths.filter { $0.hasSuffix("/since/0") }.count, 1, "second default client reuses the shared snapshot: \(paths)")
        XCTAssertEqual(clock.delays(), [], "no 90 s full-read cooldown wait")
    }
}
