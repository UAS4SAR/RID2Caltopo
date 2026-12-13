import XCTest
@testable import R2CCore

/// Recorder preparation must not consume the 10 s start grace, and a recording
/// marker must clear that stream's "not recorded" prompt. Mirrors Android RecordingGraceTest.
final class RecordingGraceTests: XCTestCase {
    private let ready = RecordingInputs(
        serverRunning: true, captureEnabled: true, storageBlocked: false, recorderReady: true, archiveWritable: true)

    func testGraceRestartsWhenPreparationFinishes() {
        let waitStart: TimeInterval = 1
        let preparedAt: TimeInterval = 25
        let at = preparedAt + 1
        XCTAssertEqual(RecordingMarkerPolicy.waitingFor(now: at, waitStart: waitStart, recorderPreparedAt: preparedAt), 1)
        XCTAssertEqual(RecordingMarkerPolicy.waitingFor(now: at, waitStart: waitStart, recorderPreparedAt: nil), 25)
    }

    func testNoRecorderNotStartedWithin10sOfPrepare() {
        let preparedAt: TimeInterval = 40
        let waiting = RecordingMarkerPolicy.waitingFor(
            now: preparedAt + RecordingMarkerPolicy.startGraceSeconds - 0.001,
            waitStart: 0,
            recorderPreparedAt: preparedAt)
        let marker = RecordingMarkerPolicy.marker(
            live: true, localPlayback: false, recorderActive: false, inputs: ready, waitingFor: waiting)
        XCTAssertEqual(marker.state, .starting)
    }

    func testRecorderNotStartedAfter10sWithoutRecording() {
        let preparedAt: TimeInterval = 40
        let waiting = RecordingMarkerPolicy.waitingFor(
            now: preparedAt + RecordingMarkerPolicy.startGraceSeconds,
            waitStart: 0,
            recorderPreparedAt: preparedAt)
        let marker = RecordingMarkerPolicy.marker(
            live: true, localPlayback: false, recorderActive: false, inputs: ready, waitingFor: waiting)
        XCTAssertEqual(marker.state, .notRecording)
        XCTAssertEqual(marker.reason, .recorderNotStarted)
    }

    func testPreparationFinishRestartsTheWaitingStreamsGrace() {
        var now: TimeInterval = 5
        var status = RecordingStatusSnapshot()
        status.update(
            RecordingInputs(serverRunning: true, captureEnabled: true, recorderReady: false, recorderPreparing: true),
            now: now)
        status.streamStarted("alpha", at: now)
        now = 40
        XCTAssertEqual(status.marker(sourcePath: "alpha", live: true, now: now).reason, .recorderStarting)
        status.update(
            RecordingInputs(serverRunning: true, captureEnabled: true, recorderReady: true, recorderPreparing: false),
            now: now)
        XCTAssertEqual(status.marker(sourcePath: "alpha", live: true, now: now).state, .starting)
        now = 40 + RecordingMarkerPolicy.startGraceSeconds - 0.001
        XCTAssertEqual(status.marker(sourcePath: "alpha", live: true, now: now).state, .starting)
        now = 40 + RecordingMarkerPolicy.startGraceSeconds
        XCTAssertEqual(status.marker(sourcePath: "alpha", live: true, now: now).reason, .recorderNotStarted)
    }

    func testRecordingMarkerClearsThatStreamsPromptOnly() {
        let alpha = RecordingPromptRetention(key: "a#1", fromTap: false)
        let bravo = RecordingPromptRetention(key: "b#1", fromTap: false)
        let streams = [
            RecordingConnectWarningPolicy.Stream(key: "a#1", designator: "Alpha", marker: RecordingMarker(.recording)),
            RecordingConnectWarningPolicy.Stream(
                key: "b#1",
                designator: "Bravo",
                marker: RecordingMarker(.notRecording, reason: .recorderNotStarted)),
        ]
        XCTAssertEqual(
            RecordingConnectWarningPolicy.retainedPrompts([alpha, bravo], streams: streams),
            [bravo])
    }
}
