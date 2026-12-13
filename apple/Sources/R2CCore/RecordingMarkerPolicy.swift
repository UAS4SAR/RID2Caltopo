import Foundation

/// The always-visible recording marker (Ken, Nov 25 2026: two searches were flown with stream
/// capture off and nothing on screen said so). Red "● REC" only while MediaMTX's recorder is
/// actually writing the stream; amber "NOT RECORDING" otherwise, with the reason. Same rules,
/// text and timings as Android's RecordingMarkerPolicy (video/RecordingMarker.kt).
public enum RecordingMarkerState: Equatable, Sendable { case hidden, recording, starting, notRecording }

public enum NotRecordingReason: CaseIterable, Equatable, Sendable {
    case captureOff, storageBlocked, archiveNotWritable, recorderStarting, recorderNotReady, recorderNotStarted

    /// Stable log token shared with Android (`RECORDER_STARTING`, …).
    public var logToken: String {
        switch self {
        case .captureOff: return "CAPTURE_OFF"
        case .storageBlocked: return "STORAGE_BLOCKED"
        case .archiveNotWritable: return "ARCHIVE_NOT_WRITABLE"
        case .recorderStarting: return "RECORDER_STARTING"
        case .recorderNotReady: return "RECORDER_NOT_READY"
        case .recorderNotStarted: return "RECORDER_NOT_STARTED"
        }
    }
}

public struct RecordingMarker: Equatable, Sendable {
    public let state: RecordingMarkerState
    public let reason: NotRecordingReason?
    public init(_ state: RecordingMarkerState, reason: NotRecordingReason? = nil) { self.state = state; self.reason = reason }

    public var label: String? {
        switch state {
        case .hidden: return nil
        case .recording: return RecordingMarkerPolicy.recLabel
        case .starting: return RecordingMarkerPolicy.startingLabel
        case .notRecording: return RecordingMarkerPolicy.notRecordingLabel
        }
    }
}

/// What the media server and storage say about recording right now.
public struct RecordingInputs: Equatable, Sendable {
    public var serverRunning: Bool
    public var captureEnabled: Bool
    public var storageBlocked: Bool
    public var recorderReady: Bool
    public var archiveWritable: Bool
    /// True from server start until recording-storage preparation finishes, success or failure.
    public var recorderPreparing: Bool
    public init(serverRunning: Bool = false, captureEnabled: Bool = true, storageBlocked: Bool = false,
                recorderReady: Bool = false, archiveWritable: Bool = true, recorderPreparing: Bool = false) {
        self.serverRunning = serverRunning; self.captureEnabled = captureEnabled; self.storageBlocked = storageBlocked
        self.recorderReady = recorderReady; self.archiveWritable = archiveWritable; self.recorderPreparing = recorderPreparing
    }
}

public enum RecordingMarkerPolicy {
    public static let recLabel = "● REC"
    public static let startingLabel = "● REC…"
    public static let notRecordingLabel = "NOT RECORDING"
    public static let spokenPhrase = "Video not recording"
    public static let promptTitle = "Video is not being recorded"
    public static let turnOn = "Turn on"
    public static let notNow = "Not now"
    public static let ok = "OK"
    /// The recorder normally starts within a second of a publish; wait this long before saying it did not.
    public static let startGraceSeconds: TimeInterval = 10

    /// Time the not-started decision has been waiting. Preparation can take longer than
    /// `startGraceSeconds`, so the window restarts when it finishes: the later of `waitStart`
    /// (stream went live, or the recorder last stopped) and `recorderPreparedAt`.
    public static func waitingFor(now: TimeInterval, waitStart: TimeInterval, recorderPreparedAt: TimeInterval?) -> TimeInterval {
        let anchor = recorderPreparedAt.map { max(waitStart, $0) } ?? waitStart
        return max(0, now - anchor)
    }

    /// `waitingFor`: time since the stream went live or the recorder last stopped, whichever is later,
    /// and not before recorder preparation finished.
    public static func marker(live: Bool, localPlayback: Bool, recorderActive: Bool,
                              inputs: RecordingInputs, waitingFor: TimeInterval) -> RecordingMarker {
        guard live, !localPlayback else { return RecordingMarker(.hidden) }
        if recorderActive { return RecordingMarker(.recording) }
        let reason: NotRecordingReason
        if !inputs.captureEnabled { reason = .captureOff }
        else if inputs.storageBlocked && !inputs.archiveWritable { reason = .archiveNotWritable }
        else if inputs.storageBlocked { reason = .storageBlocked }
        else if waitingFor < startGraceSeconds { return RecordingMarker(.starting) }
        else if !inputs.recorderReady && inputs.recorderPreparing { reason = .recorderStarting }
        else if !inputs.recorderReady { reason = .recorderNotReady }
        else { reason = .recorderNotStarted }
        return RecordingMarker(.notRecording, reason: reason)
    }

    /// Tapping the amber marker: the setting can be turned on in place; anything else is explained.
    public static func tapTurnsOnCapture(_ marker: RecordingMarker) -> Bool {
        marker.state == .notRecording && marker.reason == .captureOff
    }

    public static func reasonText(_ reason: NotRecordingReason) -> String {
        switch reason {
        case .captureOff: return "Capture Streams is off, so this video is not being saved."
        case .storageBlocked: return "Flight storage is full or at its limit, so recording is paused. Free space in Manage Storage."
        case .archiveNotWritable: return "The archive folder cannot be written and tablet storage is low, so recording is paused. Free space or choose another folder in Manage Storage."
        case .recorderStarting: return "Recording is starting: the app is still preparing recording storage. This video is not saved yet; it will record automatically when ready."
        case .recorderNotReady: return "Recording storage could not be prepared, so this video is not being saved. Check Manage Storage."
        case .recorderNotStarted: return "The media server has not started recording this stream. Close and reopen the stream, or restart the media server."
        }
    }

    public static func notRecordingLog(designator: String, reason: NotRecordingReason) -> String {
        "RecordingWarning Live stream \(designator) is not being recorded reason=\(reason.logToken)"
    }

    public static func recordingStartedLog(designator: String, afterS: Int) -> String {
        "RecordingWarning Live stream \(designator) recording started after \(afterS) s"
    }

    public static func promptText(designator: String, reason: NotRecordingReason) -> String {
        "\(designator): \(reasonText(reason))"
    }

    /// Map status chip: the worst state across live streams (NOT RECORDING, then starting, then REC).
    public static func aggregate(_ markers: [(designator: String, marker: RecordingMarker)]) -> (designator: String?, marker: RecordingMarker)? {
        let shown = markers.filter { $0.marker.state != .hidden }
        guard !shown.isEmpty else { return nil }
        if let bad = shown.first(where: { $0.marker.state == .notRecording }) {
            return (shown.count > 1 ? bad.designator : nil, bad.marker)
        }
        if let starting = shown.first(where: { $0.marker.state == .starting }) { return (nil, starting.marker) }
        return (nil, shown[0].marker)
    }
}

/// Recorder state per stream path, fed by MediaMTX recorder log lines. Pure so it is tested
/// the same way as Android's RecordingStatus.
public struct RecordingStatusSnapshot: Equatable, Sendable {
    public private(set) var inputs = RecordingInputs()
    public private(set) var recordingPaths: Set<String> = []
    public private(set) var waitingSince: [String: TimeInterval] = [:]
    /// When recorder preparation last finished, per path that was already waiting.
    public private(set) var recorderPreparedAt: [String: TimeInterval] = [:]
    public init() {}

    public static func key(_ path: String) -> String { path.trimmingCharacters(in: CharacterSet(charactersIn: "/ ")) }

    /// `now` is the clock used when preparation finishes (`recorderPreparing` true → false).
    public mutating func update(_ inputs: RecordingInputs, now: TimeInterval = 0) {
        let finishedPreparing = self.inputs.recorderPreparing && !inputs.recorderPreparing
        self.inputs = inputs
        if !inputs.serverRunning { recordingPaths.removeAll() }
        if finishedPreparing {
            for path in waitingSince.keys { recorderPreparedAt[path] = now }
        }
    }
    public mutating func streamStarted(_ path: String, at now: TimeInterval) { waitingSince[Self.key(path)] = now }
    public mutating func recorderStarted(_ path: String) { recordingPaths.insert(Self.key(path)) }
    public mutating func recorderStopped(_ path: String, at now: TimeInterval) {
        recordingPaths.remove(Self.key(path)); waitingSince[Self.key(path)] = now
    }
    public mutating func serverStarted(at now: TimeInterval) {
        recordingPaths.removeAll()
        for path in waitingSince.keys { waitingSince[path] = now }
    }

    public func marker(sourcePath: String, live: Bool, localPlayback: Bool = false, now: TimeInterval) -> RecordingMarker {
        let key = Self.key(sourcePath)
        let since = waitingSince[key] ?? now
        let waiting = RecordingMarkerPolicy.waitingFor(now: now, waitStart: since, recorderPreparedAt: recorderPreparedAt[key])
        return RecordingMarkerPolicy.marker(live: live, localPlayback: localPlayback,
                                            recorderActive: recordingPaths.contains(key),
                                            inputs: inputs, waitingFor: waiting)
    }
}

/// When a live publish gets the spoken warning and prompt: once per publish (path and publisher
/// connection), as soon as the marker says NOT RECORDING. Same as Android's RecordingConnectWarningPolicy.
public struct RecordingConnectWarningPolicy: Sendable {
    public struct Stream: Equatable, Sendable {
        public let key: String; public let designator: String; public let marker: RecordingMarker
        public init(key: String, designator: String, marker: RecordingMarker) { self.key = key; self.designator = designator; self.marker = marker }
    }
    public struct Warning: Equatable, Sendable {
        public let key: String; public let designator: String; public let reason: NotRecordingReason
        /// False for `RECORDER_STARTING`: keep the amber marker and the log, with no prompt.
        public var showPrompt: Bool
        public init(key: String, designator: String, reason: NotRecordingReason, showPrompt: Bool = true) {
            self.key = key; self.designator = designator; self.reason = reason; self.showPrompt = showPrompt
        }
    }

    public struct Started: Equatable, Sendable {
        public let key: String
        public let designator: String
        public let afterS: Int
        public init(key: String, designator: String, afterS: Int) {
            self.key = key; self.designator = designator; self.afterS = afterS
        }
    }

    public struct Outcome: Equatable, Sendable {
        public var warnings: [Warning]
        public var started: [Started]
        public init(warnings: [Warning], started: [Started]) { self.warnings = warnings; self.started = started }
    }

    private var settled: Set<String> = []
    private var startingAt: [String: TimeInterval] = [:]
    public init() {}

    public mutating func evaluate(_ streams: [Stream], now: TimeInterval = 0) -> Outcome {
        let liveKeys = Set(streams.filter { $0.marker.state != .hidden }.map(\.key))
        settled.formIntersection(liveKeys)
        startingAt = startingAt.filter { liveKeys.contains($0.key) }
        var warnings: [Warning] = []
        var started: [Started] = []
        for stream in streams where !settled.contains(stream.key) {
            switch stream.marker.state {
            case .recording:
                settled.insert(stream.key)
                if let began = startingAt.removeValue(forKey: stream.key) {
                    started.append(Started(key: stream.key, designator: stream.designator, afterS: max(0, Int((now - began).rounded(.down)))))
                }
            case .notRecording:
                settled.insert(stream.key)
                let reason = stream.marker.reason ?? .recorderNotStarted
                if reason == .recorderStarting {
                    if startingAt[stream.key] == nil { startingAt[stream.key] = now }
                    warnings.append(Warning(key: stream.key, designator: stream.designator, reason: reason, showPrompt: false))
                } else {
                    warnings.append(Warning(key: stream.key, designator: stream.designator, reason: reason, showPrompt: true))
                }
            case .starting, .hidden: break
            }
        }
        for stream in streams where stream.marker.state == .recording && settled.contains(stream.key) {
            if let began = startingAt.removeValue(forKey: stream.key) {
                started.append(Started(key: stream.key, designator: stream.designator, afterS: max(0, Int((now - began).rounded(.down)))))
            }
        }
        return Outcome(warnings: warnings, started: started)
    }

    /// Prompts follow the current marker. A stream that is recording drops its prompt;
    /// another stream's prompt stays. A tap explanation stays until that stream records or leaves.
    public static func retainedPrompts(_ prompts: [RecordingPromptRetention], streams: [Stream]) -> [RecordingPromptRetention] {
        let stateByKey = Dictionary(streams.map { ($0.key, $0.marker.state) }, uniquingKeysWith: { first, _ in first })
        let liveKeys = Set(stateByKey.filter { $0.value != .hidden }.map(\.key))
        return prompts.filter { prompt in
            stateByKey[prompt.key] != .recording && (prompt.fromTap || liveKeys.contains(prompt.key))
        }
    }
}

/// Key and origin of a "Video is not being recorded" prompt. The app keeps the displayed row.
public struct RecordingPromptRetention: Equatable, Sendable {
    public var key: String
    public var fromTap: Bool
    public init(key: String, fromTap: Bool = false) {
        self.key = key
        self.fromTap = fromTap
    }
}
