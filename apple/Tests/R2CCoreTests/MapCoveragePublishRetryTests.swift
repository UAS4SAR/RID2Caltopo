import XCTest
@testable import R2CCore
import Foundation

/// Scripted HTTP responses (status 0 = connection failure) and a request counter.
private final class CoverageScript: @unchecked Sendable {
    static let shared = CoverageScript()
    private let lock = NSLock()
    private var statuses: [Int] = []
    private var count = 0
    func set(_ s: [Int]) { lock.lock(); statuses = s; count = 0; lock.unlock() }
    func next() -> Int { lock.lock(); defer { lock.unlock() }; let s = statuses.isEmpty ? 200 : statuses[min(count, statuses.count - 1)]; count += 1; return s }
    func requests() -> Int { lock.lock(); defer { lock.unlock() }; return count }
}

private final class CoverageScriptTransport: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        let status = CoverageScript.shared.next()
        if status == 0 {
            client?.urlProtocol(self, didFailWithError: URLError(.timedOut))
            return
        }
        let data = Data(#"{"status":"ok","result":{"id":"job1"}}"#.utf8)
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: nil, headerFields: nil)!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: data); client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}

/// Coverage publish requests: 15 s timeout, up to 4 attempts on transient failures, never on 4xx.
final class MapCoveragePublishRetryTests: XCTestCase {
    private func makeClient() async throws -> (CaltopoLiveClient, URLSession) {
        let config = URLSessionConfiguration.ephemeral; config.protocolClasses = [CoverageScriptTransport.self]
        let session = URLSession(configuration: config)
        let client = try CaltopoLiveClient(configuration: CaltopoLiveConfiguration(mapID: "ABC123", credentialID: "fake", credentialSecretBase64: "dGVzdA=="),
                                           session: session, snapshotReads: CaltopoSnapshotReads())
        await client.setCoverageRetrySleep { _ in }
        return (client, session)
    }

    func testTimeoutMatchesAndroid() {
        XCTAssertEqual(CaltopoLiveClient.coverageRequestTimeoutSeconds, 15)
        XCTAssertEqual(CaltopoLiveClient.coverageMaxAttempts, 4)
    }

    func testTransientFailuresAreRetriedUntilSuccess() async throws {
        let (client, session) = try await makeClient(); defer { session.invalidateAndCancel() }
        CoverageScript.shared.set([0, 503, 200])
        let r = await client.coveragePublishTransport().post(path: MapCoveragePublisher.renderGeoPath, json: "{}")
        XCTAssertTrue(r.ok)
        XCTAssertEqual(r.httpCode, 200)
        XCTAssertEqual(CoverageScript.shared.requests(), 3)
    }

    func testTransientFailuresStopAfterFourAttempts() async throws {
        let (client, session) = try await makeClient(); defer { session.invalidateAndCancel() }
        CoverageScript.shared.set([0])
        let r = await client.coveragePublishTransport().get(path: MapCoveragePublisher.geoProgressPrefix + "job1")
        XCTAssertFalse(r.ok)
        XCTAssertEqual(r.httpCode, 0)
        XCTAssertEqual(CoverageScript.shared.requests(), 4)
    }

    func testClientErrorsAreNotRetried() async throws {
        let (client, session) = try await makeClient(); defer { session.invalidateAndCancel() }
        CoverageScript.shared.set([404])
        let r = await client.coveragePublishTransport().delete(path: "/api/v1/map/ABC123/MapGeoImage/sheet1")
        XCTAssertFalse(r.ok)
        XCTAssertEqual(r.httpCode, 404)
        XCTAssertEqual(CoverageScript.shared.requests(), 1)
    }
}
