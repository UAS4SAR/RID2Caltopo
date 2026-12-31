import AVFoundation
import Combine
import CoreVideo
import CoreImage
import Dispatch
import QuartzCore
import R2CCore
import UIKit

private struct PixelBufferTransfer: @unchecked Sendable {
    let value: CVPixelBuffer
}

private final class WeakVideoDisplayLayer {
    weak var value: AVSampleBufferDisplayLayer?

    init(_ value: AVSampleBufferDisplayLayer) {
        self.value = value
    }
}

struct AppleVideoSnapshot: Sendable, Equatable {
    let jpegData: Data
    let capturedAt: Date
    let width: Int
    let height: Int
    let frameSequence: Int
    let sourceTimestampMicroseconds: Int64?
    let djiCameraTelemetry: AppleDJICameraTelemetry?
    /// Frame time on the drone's stream clock (PTS anchored by StreamDroneClock); nil when unknown.
    var droneCapturedAtMs: Int64? = nil
}

protocol AppleDecodedVideoFrameConsumer: AnyObject {
    func consumeDecodedVideoFrame(
        _ pixelBuffer: CVPixelBuffer,
        timestampNanoseconds: Int64
    )
}

enum AppleVideoSnapshotError: LocalizedError {
    case noDecodedFrame
    case conversionFailed

    var errorDescription: String? {
        switch self {
        case .noDecodedFrame: "No decoded video frame is available yet."
        case .conversionFailed: "The decoded frame could not be converted to a snapshot."
        }
    }
}

struct AppleAnomalyBox: Sendable, Equatable, Identifiable {
    let id: Int
    let left: Double
    let top: Double
    let right: Double
    let bottom: Double
    let weight: Double
    let red: UInt8
    let green: UInt8
    let blue: UInt8
    let drawsCrosshair: Bool
    let algorithm: Int
}

struct AppleAnomalyResult: Sendable {
    let frameOrdinal: Int64
    let rawBoxCount: Int
    let stableBoxCount: Int
    let annotationCount: Int
    let boxes: [AppleAnomalyBox]
    let hotOverlay: AppleAnomalyHotOverlay?
}

struct AppleAnomalyHotOverlay: Sendable, Equatable {
    let centerX: Double
    let centerY: Double
    let radius: Double
    let stroke: Double
}

enum AppleAnomalyMode: String, CaseIterable, Identifiable, Sendable {
    case off
    case colorUniqueness
    case targetColors
    case infrared

    var id: String { rawValue }

    var label: String {
        switch self {
        case .off: "Off"
        case .colorUniqueness: "Color Uniqueness"
        case .targetColors: "Target Colors"
        case .infrared: "Infrared"
        }
    }

    var compactLabel: String {
        switch self {
        case .off: "Off"
        case .colorUniqueness: "Color"
        case .targetColors: "Target"
        case .infrared: "Infrared"
        }
    }

    var algorithmMask: Int32 {
        switch self {
        case .off: 0
        case .colorUniqueness, .targetColors: R2C_ANOMALY_ALGORITHM_COLOR
        case .infrared: R2C_ANOMALY_ALGORITHM_THERMAL
        }
    }
}

/// Owns the non-Sendable C runtime and processes at most one frame at a time.
/// When analysis cannot keep up, the live path drops analysis work instead of
/// building latency while video rendering continues.
final class AppleAnomalyProcessor: @unchecked Sendable {
    private static let queueKey = DispatchSpecificKey<UInt8>()
    private let queue: DispatchQueue
    private let stateLock = NSLock()
    private var busy = false
    private var mode: AppleAnomalyMode
    private var configuration: AppleAnomalyConfiguration
    private var runtime: OpaquePointer?
    private let imageContext = CIContext(options: [.cacheIntermediates: false])
    private var conversionBuffer: CVPixelBuffer?

    init(mode: AppleAnomalyMode, configuration: AppleAnomalyConfiguration) {
        let queue = DispatchQueue(label: "org.ncssar.rid2caltopo.anomaly", qos: .userInitiated)
        queue.setSpecific(key: Self.queueKey, value: 1)
        self.queue = queue
        self.mode = mode
        self.configuration = configuration
        runtime = R2CAnomalyCreate(configuration.algorithmMask(for: mode), 30)
        applyConfiguration()
    }

    deinit {
        // Drain outstanding submit/configure/reset before freeing the C runtime.
        // Strong [self] captures mean the last release can happen while already on
        // this queue (block teardown) — never queue.sync onto a queue we own.
        if DispatchQueue.getSpecific(key: Self.queueKey) != nil {
            R2CAnomalyDestroy(runtime)
            runtime = nil
        } else {
            queue.sync {
                R2CAnomalyDestroy(runtime)
                runtime = nil
            }
        }
    }

    func submit(
        pixelBuffer: CVPixelBuffer,
        timestampMicroseconds: Int64,
        completion: @escaping @MainActor @Sendable (AppleAnomalyResult) -> Void
    ) -> Bool {
        stateLock.lock()
        guard !busy else {
            stateLock.unlock()
            return false
        }
        busy = true
        stateLock.unlock()

        let transfer = PixelBufferTransfer(value: pixelBuffer)
        queue.async { [self, transfer] in
            let result = process(pixelBuffer: transfer.value, timestampMicroseconds: timestampMicroseconds)
            stateLock.lock()
            busy = false
            stateLock.unlock()
            guard let result else { return }
            Task { @MainActor in
                completion(result)
            }
        }
        return true
    }

    func configure(mode: AppleAnomalyMode, configuration: AppleAnomalyConfiguration) {
        queue.async { [self] in
            self.mode = mode
            self.configuration = configuration
            R2CAnomalyDestroy(runtime)
            runtime = R2CAnomalyCreate(configuration.algorithmMask(for: mode), 30)
            applyConfiguration()
        }
    }

    func reset() {
        queue.async { [self] in
            R2CAnomalyDestroy(runtime)
            runtime = R2CAnomalyCreate(configuration.algorithmMask(for: mode), 30)
            applyConfiguration()
        }
    }

    private func applyConfiguration() {
        guard let runtime else { return }
        var native = configuration.nativeConfiguration(for: mode)
        R2CAnomalyApplyConfiguration(runtime, &native)
    }

    private func process(
        pixelBuffer: CVPixelBuffer,
        timestampMicroseconds: Int64
    ) -> AppleAnomalyResult? {
        guard let runtime, let analysisBuffer = bgraBuffer(from: pixelBuffer) else { return nil }

        CVPixelBufferLockBaseAddress(analysisBuffer, .readOnly)
        defer { CVPixelBufferUnlockBaseAddress(analysisBuffer, .readOnly) }
        guard let baseAddress = CVPixelBufferGetBaseAddress(analysisBuffer) else { return nil }

        var result = R2CAnomalyFrameResult()
        let status = R2CAnomalyProcessBGRA(
            runtime,
            baseAddress.assumingMemoryBound(to: UInt8.self),
            Int32(CVPixelBufferGetBytesPerRow(analysisBuffer)),
            Int32(CVPixelBufferGetWidth(analysisBuffer)),
            Int32(CVPixelBufferGetHeight(analysisBuffer)),
            timestampMicroseconds,
            &result
        )
        guard status == 0 else { return nil }
        var boxes: [AppleAnomalyBox] = []
        for index in 0 ..< Int(result.annotation_count) {
            var box = R2CAnomalyBox()
            guard R2CAnomalyFrameResultCopyBox(&result, Int32(index), &box) == 0 else { continue }
            boxes.append(AppleAnomalyBox(
                id: index,
                left: Double(box.left),
                top: Double(box.top),
                right: Double(box.right),
                bottom: Double(box.bottom),
                weight: Double(box.weight),
                red: box.red,
                green: box.green,
                blue: box.blue,
                drawsCrosshair: box.draw_crosshair != 0,
                algorithm: Int(box.algorithm)
            ))
        }
        let hotOverlay = result.hot_overlay_valid != 0
            ? AppleAnomalyHotOverlay(
                centerX: Double(result.hot_center_x),
                centerY: Double(result.hot_center_y),
                radius: Double(result.hot_radius),
                stroke: Double(result.hot_stroke)
            )
            : nil
        return AppleAnomalyResult(
            frameOrdinal: result.frame_ordinal,
            rawBoxCount: Int(result.raw_box_count),
            stableBoxCount: Int(result.stable_box_count),
            annotationCount: Int(result.annotation_count),
            boxes: boxes,
            hotOverlay: hotOverlay
        )
    }

    private func bgraBuffer(from source: CVPixelBuffer) -> CVPixelBuffer? {
        if CVPixelBufferGetPixelFormatType(source) == kCVPixelFormatType_32BGRA {
            return source
        }
        let width = CVPixelBufferGetWidth(source)
        let height = CVPixelBufferGetHeight(source)
        if conversionBuffer.map({
            CVPixelBufferGetWidth($0) != width || CVPixelBufferGetHeight($0) != height
        }) ?? true {
            var buffer: CVPixelBuffer?
            let attributes = [
                kCVPixelBufferCGImageCompatibilityKey: true,
                kCVPixelBufferCGBitmapContextCompatibilityKey: true,
                kCVPixelBufferIOSurfacePropertiesKey: [:],
            ] as CFDictionary
            guard CVPixelBufferCreate(
                kCFAllocatorDefault,
                width,
                height,
                kCVPixelFormatType_32BGRA,
                attributes,
                &buffer
            ) == kCVReturnSuccess else { return nil }
            conversionBuffer = buffer
        }
        guard let conversionBuffer else { return nil }
        let image = CIImage(cvPixelBuffer: source)
        imageContext.render(
            image,
            to: conversionBuffer,
            bounds: CGRect(x: 0, y: 0, width: width, height: height),
            colorSpace: CGColorSpace(name: CGColorSpace.sRGB)
        )
        return conversionBuffer
    }
}

/// Owns the live native session pointer and DispatchSource timer on a dedicated
/// queue so the event handler is never a @MainActor-isolated closure (which
/// traps via swift_task_isCurrentExecutor when Dispatch runs it off-main).
private final class NativeDisplayFeed: @unchecked Sendable {
    struct Sample: @unchecked Sendable {
        let pixelBuffer: CVPixelBuffer
        let sequence: UInt64
        let presentationTimeMicroseconds: Int64
        let djiTelemetry: AppleDJICameraTelemetry?
        let djiTelemetrySequence: UInt64
        /// Build 494: the SEI tag-4 azimuth exactly as decoded (not normalized), for the BTRX bearing feed.
        let djiRawAzimuthDegrees: Double?
        let gimbalPitchDegrees: Double?
        let cameraYawDegrees: Double?
        let streamHeadingDegrees: Double?
    }

    private final class SinkBox: @unchecked Sendable {
        weak var source: AppleVideoFrameSource?
    }

    struct TimingSnapshot: Sendable {
        var submitted: UInt64
        var busyDrops: UInt64
        var callbackCount: Int
        var callbackWorkSeconds: TimeInterval
        var callbackMaxGapSeconds: TimeInterval
        var windowSeconds: TimeInterval
    }

    let queue = DispatchQueue(label: "org.ncssar.video.display-feed", qos: .userInteractive)
    private let lock = NSLock()
    private var session: OpaquePointer?
    private var timer: DispatchSourceTimer?
    private var lastConsumedSequence: UInt64 = 0
    private var lastDJITelemetrySequence: UInt64 = 0
    private var pendingSample: Sample?
    private var deliveryScheduled = false
    private var renderingSuspended = false
    private var renderers: [RendererBox] = []
    private var frameConsumer: AppleDecodedVideoFrameConsumer?
    private var displaySubmissionCount: UInt64 = 0
    private var displayBusyDrops: UInt64 = 0
    private var callbackCount = 0
    private var callbackWorkSeconds: TimeInterval = 0
    private var callbackWindowStartedAt: TimeInterval = 0
    private var callbackLastAt: TimeInterval = 0
    private var callbackMaxGapSeconds: TimeInterval = 0
    private var loggedNativeFrameFormat = false
    private var loggedNativeDisplayFailure = false
    private let sink = SinkBox()

    private final class RendererBox: @unchecked Sendable {
        weak var value: AVSampleBufferVideoRenderer?
        init(_ value: AVSampleBufferVideoRenderer) { self.value = value }
    }

    func bind(source: AppleVideoFrameSource) {
        sink.source = source
    }

    func setRenderingSuspended(_ suspended: Bool) {
        lock.lock()
        renderingSuspended = suspended
        lock.unlock()
    }

    func setFrameConsumer(_ consumer: AppleDecodedVideoFrameConsumer?) {
        lock.lock()
        frameConsumer = consumer
        lock.unlock()
    }

    func addRenderer(_ renderer: AVSampleBufferVideoRenderer) {
        let box = RendererBox(renderer)
        queue.async { [self, box] in
            let current = box.value
            renderers.removeAll { $0.value == nil || $0.value === current }
            current?.flush(removingDisplayedImage: true, completionHandler: nil)
            if current != nil {
                renderers.append(box)
            }
        }
    }

    func removeRenderer(_ renderer: AVSampleBufferVideoRenderer) {
        let box = RendererBox(renderer)
        queue.async { [self, box] in
            let current = box.value
            renderers.removeAll { $0.value == nil || $0.value === current }
        }
    }

    /// File/AVPlayer frames are not on this queue yet. Live ticks call `present` directly.
    func presentAsync(_ pixelBuffer: CVPixelBuffer) {
        let transfer = PixelBufferTransfer(value: pixelBuffer)
        queue.async { [self] in
            present(transfer.value)
        }
    }

    func copyTimingAndResetWindow() -> TimingSnapshot {
        let now = CACurrentMediaTime()
        lock.lock()
        let elapsed = callbackWindowStartedAt > 0 ? max(0.001, now - callbackWindowStartedAt) : 0.001
        let snapshot = TimingSnapshot(
            submitted: displaySubmissionCount,
            busyDrops: displayBusyDrops,
            callbackCount: callbackCount,
            callbackWorkSeconds: callbackWorkSeconds,
            callbackMaxGapSeconds: callbackMaxGapSeconds,
            windowSeconds: elapsed
        )
        callbackCount = 0
        callbackWorkSeconds = 0
        callbackWindowStartedAt = now
        callbackMaxGapSeconds = 0
        lock.unlock()
        return snapshot
    }

    func resetTiming() {
        lock.lock()
        displaySubmissionCount = 0
        displayBusyDrops = 0
        callbackCount = 0
        callbackWorkSeconds = 0
        callbackWindowStartedAt = 0
        callbackLastAt = 0
        callbackMaxGapSeconds = 0
        loggedNativeFrameFormat = false
        loggedNativeDisplayFailure = false
        lock.unlock()
    }

    func start(session: OpaquePointer) {
        // Schedule on the feed queue so setEventHandler's closure is formed in a
        // nonisolated context (not inherited from @MainActor callers).
        queue.async { [self] in
            invalidateTimer()
            lock.lock()
            self.session = session
            pendingSample = nil
            deliveryScheduled = false
            lastConsumedSequence = 0
            lastDJITelemetrySequence = 0
            callbackCount = 0
            callbackWorkSeconds = 0
            callbackWindowStartedAt = 0
            callbackLastAt = 0
            callbackMaxGapSeconds = 0
            lock.unlock()

            let timer = DispatchSource.makeTimerSource(queue: queue)
            timer.schedule(deadline: .now(), repeating: 1.0 / 90.0, leeway: .milliseconds(2))
            let handler: @Sendable () -> Void = { [weak self] in
                self?.handleTick()
            }
            timer.setEventHandler(handler: handler)
            self.timer = timer
            timer.resume()
        }
    }

    func stop() {
        // Async on the feed queue — never queue.sync from MainActor.
        queue.async { [self] in
            invalidateTimer()
            clearSessionState()
        }
    }

    /// Stop the timer then destroy the native session on the feed queue so an
    /// in-flight pop cannot use a freed pointer (serial with handleTick).
    func stopAndDestroy(_ sessionToDestroy: OpaquePointer?) {
        queue.async { [self] in
            invalidateTimer()
            clearSessionState()
            if let sessionToDestroy {
                R2CFFmpegSessionDestroy(sessionToDestroy)
            }
        }
    }

    private func invalidateTimer() {
        timer?.setEventHandler {}
        timer?.cancel()
        timer = nil
    }

    private func clearSessionState() {
        lock.lock()
        session = nil
        pendingSample = nil
        deliveryScheduled = false
        lastConsumedSequence = 0
        lastDJITelemetrySequence = 0
        lock.unlock()
    }

    private func handleTick() {
        guard let sample = popSample() else { return }
        let started = CACurrentMediaTime()
        lock.lock()
        if callbackWindowStartedAt == 0 { callbackWindowStartedAt = started }
        if callbackLastAt > 0 {
            callbackMaxGapSeconds = max(callbackMaxGapSeconds, started - callbackLastAt)
        }
        callbackLastAt = started
        callbackCount += 1
        let suspended = renderingSuspended
        let consumer = frameConsumer
        lock.unlock()
        // Pixels enqueue here. A stalled MainActor must not replace them.
        let plan = LiveFramePresentation.plan(hasFrame: true, renderingSuspended: suspended)
        if plan.enqueueOnDisplayQueue {
            present(sample.pixelBuffer)
        }
        consumer?.consumeDecodedVideoFrame(
            sample.pixelBuffer,
            timestampNanoseconds: Int64(CACurrentMediaTime() * 1_000_000_000)
        )
        if plan.coalesceTelemetryOnMain {
            scheduleTelemetry(sample)
        }
        lock.lock()
        callbackWorkSeconds += CACurrentMediaTime() - started
        lock.unlock()
    }

    /// Latest telemetry only. Display samples are already enqueued and are not held here.
    private func scheduleTelemetry(_ sample: Sample) {
        lock.lock()
        pendingSample = sample
        let shouldSchedule = !deliveryScheduled
        if shouldSchedule { deliveryScheduled = true }
        lock.unlock()
        guard shouldSchedule else { return }
        Task { @MainActor [sink] in
            while let sample = self.takePending() {
                sink.source?.consumeNativeDisplaySample(sample)
            }
        }
    }

    /// Caller is the display-feed queue. Uses AVSampleBufferVideoRenderer, which may enqueue off the main thread.
    private func present(_ pixelBuffer: CVPixelBuffer) {
        renderers.removeAll { $0.value == nil }
        let targets = renderers.compactMap(\.value)
        guard !targets.isEmpty else { return }
        if !loggedNativeFrameFormat {
            loggedNativeFrameFormat = true
            let pixelFormat = CVPixelBufferGetPixelFormatType(pixelBuffer)
            let format = String(format: "%c%c%c%c",
                (pixelFormat >> 24) & 0xff,
                (pixelFormat >> 16) & 0xff,
                (pixelFormat >> 8) & 0xff,
                pixelFormat & 0xff
            )
            AppleLog.info(
                "Video",
                "Native first frame \(CVPixelBufferGetWidth(pixelBuffer))x\(CVPixelBufferGetHeight(pixelBuffer)) format='\(format)'"
            )
        }
        guard let sampleBuffer = Self.displaySampleBuffer(from: pixelBuffer) else {
            logNativeDisplayFailureOnce("Could not create display sample")
            return
        }
        var submitted = 0
        var busy = 0
        for renderer in targets {
            if renderer.status == .failed {
                renderer.flush()
            }
            guard renderer.isReadyForMoreMediaData else {
                busy += 1
                continue
            }
            renderer.enqueue(sampleBuffer)
            submitted += 1
            if renderer.status == .failed {
                logNativeDisplayFailureOnce(
                    "Display renderer rejected native frame: \(renderer.error?.localizedDescription ?? "unknown error")"
                )
            }
        }
        guard submitted > 0 || busy > 0 else { return }
        lock.lock()
        displaySubmissionCount += UInt64(submitted)
        displayBusyDrops += UInt64(busy)
        lock.unlock()
    }

    private func logNativeDisplayFailureOnce(_ message: String) {
        lock.lock()
        let already = loggedNativeDisplayFailure
        if !already { loggedNativeDisplayFailure = true }
        lock.unlock()
        guard !already else { return }
        AppleLog.warning("Video", message)
    }

    private static func displaySampleBuffer(from pixelBuffer: CVPixelBuffer) -> CMSampleBuffer? {
        var formatDescription: CMVideoFormatDescription?
        let formatStatus = CMVideoFormatDescriptionCreateForImageBuffer(
            allocator: kCFAllocatorDefault,
            imageBuffer: pixelBuffer,
            formatDescriptionOut: &formatDescription
        )
        guard formatStatus == noErr, let formatDescription else { return nil }
        var timing = CMSampleTimingInfo(
            duration: .invalid,
            presentationTimeStamp: CMClockGetTime(CMClockGetHostTimeClock()),
            decodeTimeStamp: .invalid
        )
        var sampleBuffer: CMSampleBuffer?
        let sampleStatus = CMSampleBufferCreateReadyWithImageBuffer(
            allocator: kCFAllocatorDefault,
            imageBuffer: pixelBuffer,
            formatDescription: formatDescription,
            sampleTiming: &timing,
            sampleBufferOut: &sampleBuffer
        )
        guard sampleStatus == noErr, let sampleBuffer else { return nil }
        guard let attachments = CMSampleBufferGetSampleAttachmentsArray(sampleBuffer, createIfNecessary: true),
              CFArrayGetCount(attachments) > 0
        else { return nil }
        let attachment = unsafeBitCast(CFArrayGetValueAtIndex(attachments, 0), to: CFMutableDictionary.self)
        CFDictionarySetValue(
            attachment,
            Unmanaged.passUnretained(kCMSampleAttachmentKey_DisplayImmediately).toOpaque(),
            Unmanaged.passUnretained(kCFBooleanTrue).toOpaque()
        )
        return sampleBuffer
    }

    private func takePending() -> Sample? {
        lock.lock()
        defer { lock.unlock() }
        guard let sample = pendingSample else {
            deliveryScheduled = false
            return nil
        }
        pendingSample = nil
        return sample
    }

    private func popSample() -> Sample? {
        lock.lock()
        let ffmpegSession = session
        let priorSequence = lastConsumedSequence
        let priorTelemetrySequence = lastDJITelemetrySequence
        lock.unlock()
        guard let ffmpegSession else { return nil }

        var sequence: UInt64 = 0
        var presentationTimeMicroseconds: Int64 = 0
        var cameraValues = [Double](repeating: .nan, count: 20)
        var djiSourceTimestampMicroseconds: Int64 = 0
        var djiTelemetrySequence: UInt64 = 0
        let retainedPixelBuffer = cameraValues.withUnsafeMutableBufferPointer { values in
            R2CFFmpegSessionCopyFrameWithCamera(
                ffmpegSession,
                &sequence,
                &presentationTimeMicroseconds,
                values.baseAddress,
                Int32(values.count),
                &djiSourceTimestampMicroseconds,
                &djiTelemetrySequence
            )
        }
        guard let retainedPixelBuffer else { return nil }
        let pixelBuffer = retainedPixelBuffer.takeRetainedValue()
        guard sequence != priorSequence else { return nil }

        lock.lock()
        lastConsumedSequence = sequence
        lock.unlock()

        var djiTelemetry: AppleDJICameraTelemetry?
        if djiTelemetrySequence > 0, djiTelemetrySequence != priorTelemetrySequence {
            lock.lock()
            lastDJITelemetrySequence = djiTelemetrySequence
            lock.unlock()
            djiTelemetry = Self.makeDJITelemetry(
                session: ffmpegSession,
                cameraValues: cameraValues,
                djiSourceTimestampMicroseconds: djiSourceTimestampMicroseconds
            )
        }

        var gimbalPitchDegrees: Double?
        var rawGimbal = 0.0
        if R2CFFmpegSessionCopyLatestGimbalPitchDegrees(ffmpegSession, &rawGimbal) {
            gimbalPitchDegrees = OperationalClueGeometry.selectedGimbalAngleDegrees(
                streamPitchDegrees: rawGimbal
            )
        }
        var cameraYawDegrees: Double?
        var rawYaw = 0.0
        if R2CFFmpegSessionCopyLatestCameraYawDegrees(ffmpegSession, &rawYaw),
           let normalized = RidHeading.normalized(rawYaw) {
            cameraYawDegrees = normalized
        }
        var streamHeadingDegrees: Double?
        var rawHeading = 0.0
        if R2CFFmpegSessionCopyLatestHeadingDegrees(ffmpegSession, &rawHeading),
           let normalized = RidHeading.normalized(rawHeading) {
            streamHeadingDegrees = normalized
        }

        return Sample(
            pixelBuffer: pixelBuffer,
            sequence: sequence,
            presentationTimeMicroseconds: presentationTimeMicroseconds,
            djiTelemetry: djiTelemetry,
            djiTelemetrySequence: djiTelemetrySequence,
            djiRawAzimuthDegrees: djiTelemetry == nil ? nil : cameraValues[0],
            gimbalPitchDegrees: gimbalPitchDegrees,
            cameraYawDegrees: cameraYawDegrees,
            streamHeadingDegrees: streamHeadingDegrees
        )
    }

    private static func makeDJITelemetry(
        session: OpaquePointer,
        cameraValues: [Double],
        djiSourceTimestampMicroseconds: Int64
    ) -> AppleDJICameraTelemetry {
        let djiAzimuthDegrees = cameraValues[0]
        let djiTiltDegrees = cameraValues[1]
        let djiHorizontalFovDegrees = cameraValues[2]
        let djiVerticalFovDegrees = cameraValues[3]
        let djiAttitudeAngles = Array(cameraValues[4..<13])
        let djiPositionValues = Array(cameraValues[13..<20])
        var payload = [UInt8](repeating: 0, count: 128)
        var payloadSize: Int32 = 0
        var northMillimeters: Int32 = 0
        var eastMillimeters: Int32 = 0
        var downMillimeters: Int32 = 0
        var payloadTimestampMicroseconds: Int64 = 0
        var payloadSequence: UInt64 = 0
        let copiedPayload = payload.withUnsafeMutableBufferPointer { bytes in
            R2CFFmpegSessionCopyLatestDJISEIPayload(
                session,
                bytes.baseAddress,
                Int32(bytes.count),
                &payloadSize,
                &northMillimeters,
                &eastMillimeters,
                &downMillimeters,
                &payloadTimestampMicroseconds,
                &payloadSequence
            )
        }
        return AppleDJICameraTelemetry(
            rawAzimuthCandidateDegrees: RidHeading.normalized(djiAzimuthDegrees) ?? djiAzimuthDegrees,
            cameraAzimuthDegrees: OperationalClueGeometry.djiControllerCameraAzimuthDegrees(
                seiCameraAzimuthDegrees: djiAzimuthDegrees
            ),
            courseDegrees: RidHeading.normalized(djiPositionValues[6]),
            rawTiltDegrees: djiTiltDegrees,
            tiltDegrees: OperationalClueGeometry.djiCalibratedTiltDegrees(
                rawTiltDegrees: djiTiltDegrees
            ) ?? min(90, max(-90, djiTiltDegrees)),
            horizontalFovDegrees: djiHorizontalFovDegrees,
            verticalFovDegrees: djiVerticalFovDegrees,
            attitudeAnglesDegrees: djiAttitudeAngles,
            latitudeDegrees: djiPositionValues[0].isFinite ? djiPositionValues[0] : nil,
            longitudeDegrees: djiPositionValues[1].isFinite ? djiPositionValues[1] : nil,
            altitudeMeters: nil,
            relativeUpMeters: djiPositionValues[2].isFinite ? djiPositionValues[2] : nil,
            referenceLatitudeDegrees: djiPositionValues[3].isFinite ? djiPositionValues[3] : nil,
            referenceLongitudeDegrees: djiPositionValues[4].isFinite ? djiPositionValues[4] : nil,
            referenceAltitudeMeters: djiPositionValues[5].isFinite ? djiPositionValues[5] : nil,
            relativeNorthMillimeters: copiedPayload ? northMillimeters : nil,
            relativeEastMillimeters: copiedPayload ? eastMillimeters : nil,
            downMillimeters: copiedPayload ? downMillimeters : nil,
            sourceTimestampMicroseconds: djiSourceTimestampMicroseconds > 0
                ? djiSourceTimestampMicroseconds
                : nil,
            receivedAt: Date(),
            droneTime: nil
        )
    }
}

struct AppleDJICameraTelemetry: Sendable, Equatable {
    /** Raw tag-4 azimuth encoder retained alongside the calibrated azimuth. */
    let rawAzimuthCandidateDegrees: Double
    let cameraAzimuthDegrees: Double?
    let courseDegrees: Double?
    let rawTiltDegrees: Double
    let tiltDegrees: Double
    let horizontalFovDegrees: Double
    let verticalFovDegrees: Double
    let attitudeAnglesDegrees: [Double]
    let latitudeDegrees: Double?
    let longitudeDegrees: Double?
    let altitudeMeters: Double?
    let relativeUpMeters: Double?
    let referenceLatitudeDegrees: Double?
    let referenceLongitudeDegrees: Double?
    let referenceAltitudeMeters: Double?
    let relativeNorthMillimeters: Int32?
    let relativeEastMillimeters: Int32?
    let downMillimeters: Int32?
    let sourceTimestampMicroseconds: Int64?
    let receivedAt: Date
    /// SEI sample time on the drone's stream clock; nil when the PTS clock is not established.
    var droneTime: Date? = nil

    func replacingRelativeUpMeters(_ value: Double?) -> AppleDJICameraTelemetry {
        AppleDJICameraTelemetry(
            rawAzimuthCandidateDegrees: rawAzimuthCandidateDegrees,
            cameraAzimuthDegrees: cameraAzimuthDegrees,
            courseDegrees: courseDegrees,
            rawTiltDegrees: rawTiltDegrees,
            tiltDegrees: tiltDegrees,
            horizontalFovDegrees: horizontalFovDegrees,
            verticalFovDegrees: verticalFovDegrees,
            attitudeAnglesDegrees: attitudeAnglesDegrees,
            latitudeDegrees: latitudeDegrees,
            longitudeDegrees: longitudeDegrees,
            altitudeMeters: altitudeMeters,
            relativeUpMeters: value,
            referenceLatitudeDegrees: referenceLatitudeDegrees,
            referenceLongitudeDegrees: referenceLongitudeDegrees,
            referenceAltitudeMeters: referenceAltitudeMeters,
            relativeNorthMillimeters: relativeNorthMillimeters,
            relativeEastMillimeters: relativeEastMillimeters,
            downMillimeters: downMillimeters,
            sourceTimestampMicroseconds: sourceTimestampMicroseconds,
            receivedAt: receivedAt,
            droneTime: droneTime
        )
    }
}

/// Pulls decoded BGRA frames from an AVFoundation HLS player at display cadence.
/// Consumers can render the player while the same decoded CVPixelBuffers feed
/// the portable anomaly detector boundary.
@MainActor
final class AppleVideoFrameSource: ObservableObject {
    enum State: Equatable {
        case idle
        case connecting
        case streaming
        case waitingForPublisher(String)
        case failed(String)
    }

    @Published private(set) var state: State = .idle
    @Published private(set) var frameCount = 0
    private var consumedFrameCount = 0
    private var lastFrameUIUpdateAt: TimeInterval = 0
    @Published private(set) var dimensions = "--"
    @Published private(set) var sourceWidth = 0
    @Published private(set) var sourceHeight = 0
    @Published private(set) var sourceFrameRate = 0.0
    @Published private(set) var videoAspectRatio = 16.0 / 9.0
    @Published private(set) var analyzedFrameCount = 0
    @Published private(set) var droppedAnalysisFrameCount = 0
    @Published private(set) var anomalyCount = 0
    @Published private(set) var anomalyBoxes: [AppleAnomalyBox] = []
    @Published private(set) var anomalyHotOverlay: AppleAnomalyHotOverlay?
    @Published private(set) var anomalyThermallySuspended = false
    @Published private(set) var anomalyMode: AppleAnomalyMode
    @Published private(set) var anomalyConfiguration: AppleAnomalyConfiguration
    @Published private(set) var player: AVPlayer?
    @Published private(set) var usesNativeVideoSurface = false
    @Published private(set) var decoderBackend = "None"
    @Published private(set) var streamDesignator = "--"

    var activeSourcePath: String? { currentPath }
    @Published private(set) var renderDelayMilliseconds: Int64?
    @Published private(set) var decoderDelayMilliseconds: Int64?
    @Published private(set) var decodedFrameAgeSeconds: Double?
    @Published private(set) var recoveryCount = 0
    @Published private(set) var lastRecoveryReason = "None"
    @Published private(set) var nextRetryDelaySeconds: Double?
    @Published private(set) var mediaPublisherStatus = "Unknown"
    @Published private(set) var latestGimbalPitchDegrees: Double?
    @Published private(set) var latestCameraYawDegrees: Double?
    @Published private(set) var latestStreamHeadingDegrees: Double?
    var crosshairReadoutActive = false
    private(set) var latestDJICameraTelemetry: AppleDJICameraTelemetry?

    func freshDJICameraTelemetry(
        now: Date = Date(),
        maximumAge: TimeInterval = 3
    ) -> AppleDJICameraTelemetry? {
        latestDJICameraTelemetry.flatMap {
            let age = now.timeIntervalSince($0.receivedAt)
            return age >= 0 && age <= maximumAge ? $0 : nil
        }
    }

    /// Prefer frame-associated pose; missing frame metadata must not erase live map corners.
    func freshCameraFootprintTelemetry(now: Date = Date()) -> AppleDJICameraTelemetry? {
        if usesNativeVideoSurface, let capturedAt = latestFrameCapturedAt,
           now.timeIntervalSince(capturedAt) >= 0, now.timeIntervalSince(capturedAt) <= 3,
           let sample = latestFrameDJICameraTelemetry,
           now.timeIntervalSince(sample.receivedAt) >= 0, now.timeIntervalSince(sample.receivedAt) <= 3 {
            return sample
        }
        return freshDJICameraTelemetry(now: now)
    }

    private var videoOutput: AVPlayerItemVideoOutput?
    private var ffmpegSession: OpaquePointer?
    private var ffmpegFrameSequence: UInt64 = 0
    private var ffmpegDJICameraTelemetrySequence: UInt64 = 0
    private var loggedNativeFrameFormat = false
    private var loggedNativeDisplayFailure = false
    private var nativeFailureHandled = false
    private var nativeEndHandled = false
    private var displayLink: CADisplayLink?
    /// Live native display feed pops and enqueues off the main actor so a map or
    /// presence hitch cannot blank the picture. Telemetry UI still coalesces onto
    /// MainActor. Queue-owned timer closures stay nonisolated.
    private let displayFeed = NativeDisplayFeed()
    /// CADisplayLink stops while the display is locked. In background a timer
    /// keeps pulling decoded frames so DJI SEI telemetry, lag measurement, and
    /// the managed (WebRTC) video consumer continue; only on-screen rendering
    /// and GPU anomaly analysis are paused.
    private var backgroundFrameTimer: Timer?
    private var renderingSuspended = false
    private static let backgroundFramePullInterval: TimeInterval = 1.0 / 30.0
    private var itemStatusObservation: NSKeyValueObservation?
    private var notificationObservers: [NSObjectProtocol] = []
    private var retryTask: Task<Void, Never>?
    private var watchdogTask: Task<Void, Never>?
    private var currentURL: URL?
    private var currentPath: String?
    private var playerGeneration = 0
    private var recoveryPolicy = LiveVideoRecoveryPolicy()
    private var decoderSelectionPolicy = LiveVideoDecoderSelectionPolicy()
    private var latestPixelBuffer: CVPixelBuffer?
    private var latestFrameCapturedAt: Date?
    private var latestFrameSourceTimestampMicroseconds: Int64?
    private var latestFrameDroneTimeMs: Int64?
    private var droneClock = StreamDroneClock()
    private var latestFrameDJICameraTelemetry: AppleDJICameraTelemetry?
    private weak var managedVideoFrameConsumer: AppleDecodedVideoFrameConsumer?
    private var frameRateWindowStartedAt: CFTimeInterval?
    private var frameRateWindowFrameCount = 0
    private var displayLayers: [ObjectIdentifier: WeakVideoDisplayLayer] = [:]
    private var lagEstimator = LiveVideoLagEstimator()
    private var sessionLagEstimator = LiveVideoSessionLagEstimator()
    private let defaults: UserDefaults
    private let anomalyProcessor: AppleAnomalyProcessor

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        defaults.removeObject(forKey: "video.anomalyMode")
        let mode = AppleAnomalyMode.off
        let configuration = AppleAnomalyConfiguration.load(from: defaults)
        anomalyMode = mode
        anomalyConfiguration = configuration
        anomalyProcessor = AppleAnomalyProcessor(mode: mode, configuration: configuration)
        displayFeed.bind(source: self)
        renderingSuspended = UIApplication.shared.applicationState == .background
        displayFeed.setRenderingSuspended(renderingSuspended)
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(applicationDidEnterBackground),
            name: UIApplication.didEnterBackgroundNotification,
            object: nil
        )
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(applicationWillEnterForeground),
            name: UIApplication.willEnterForegroundNotification,
            object: nil
        )
    }

    @objc private func applicationDidEnterBackground() {
        guard !renderingSuspended else { return }
        renderingSuspended = true
        displayFeed.setRenderingSuspended(true)
        let hadLiveFeed = displayLink != nil || (ffmpegSession != nil && currentURL?.isFileURL != true)
        guard hadLiveFeed else { return }
        displayLink?.invalidate()
        displayLink = nil
        // Live native: pop and enqueue stay on the display-feed queue. Only the
        // picture is suspended. File/AVPlayer still needs a main timer.
        if let ffmpegSession, currentURL?.isFileURL != true {
            displayFeed.start(session: ffmpegSession)
        } else {
            displayFeed.stop()
            installBackgroundFrameTimer()
        }
        AppleLog.info("Video", "Display locked or app in background; frame pull continues, rendering paused path=\(currentPath ?? "unknown")")
    }

    @objc private func applicationWillEnterForeground() {
        guard renderingSuspended else { return }
        renderingSuspended = false
        displayFeed.setRenderingSuspended(false)
        backgroundFrameTimer?.invalidate()
        backgroundFrameTimer = nil
        installDisplayLink()
        AppleLog.info("Video", "Foreground; display rendering resumed path=\(currentPath ?? "unknown")")
    }

    private func installBackgroundFrameTimer() {
        backgroundFrameTimer?.invalidate()
        let timer = Timer(timeInterval: Self.backgroundFramePullInterval, repeats: true) { [weak self] _ in
            Task { @MainActor in
                self?.pullFrame(hostTime: CACurrentMediaTime())
            }
        }
        RunLoop.main.add(timer, forMode: .common)
        backgroundFrameTimer = timer
    }

    func setManagedVideoFrameConsumer(_ consumer: AppleDecodedVideoFrameConsumer?) {
        managedVideoFrameConsumer = consumer
        displayFeed.setFrameConsumer(consumer)
    }

    func setAnomalyMode(_ mode: AppleAnomalyMode) {
        guard mode != anomalyMode else { return }
        let transitionedConfiguration = anomalyConfiguration.transitioning(to: mode)
        anomalyMode = mode
        anomalyConfiguration = transitionedConfiguration
        analyzedFrameCount = 0
        droppedAnalysisFrameCount = 0
        anomalyCount = 0
        anomalyBoxes = []
        anomalyHotOverlay = nil
        anomalyProcessor.configure(mode: mode, configuration: transitionedConfiguration)
        AppleLog.info(
            "Anomaly",
            "Detector configured \(transitionedConfiguration.diagnosticSummary(for: mode))"
        )
    }

    func applyAnomalyConfiguration(_ configuration: AppleAnomalyConfiguration) {
        let normalized = configuration.normalized
        anomalyConfiguration = normalized
        analyzedFrameCount = 0
        droppedAnalysisFrameCount = 0
        anomalyCount = 0
        anomalyBoxes = []
        anomalyHotOverlay = nil
        anomalyProcessor.configure(mode: anomalyMode, configuration: normalized)
        AppleLog.info(
            "Anomaly",
            "Detector configured \(normalized.diagnosticSummary(for: anomalyMode))"
        )
    }

    func start(url: URL) {
        stop()
        currentURL = url
        currentPath = Self.streamPath(from: url)
        streamDesignator = Self.designator(from: currentPath)
        renderDelayMilliseconds = nil
        decoderDelayMilliseconds = nil
        lagEstimator.reset()
        recoveryPolicy.reset(at: Self.now)
        decoderSelectionPolicy.reset()
        startWatchdog()
        installPreferredDecoder(hlsURL: url)
        AppleLog.info(
            "Video",
            "Decoder session requested url=\(url.absoluteString) path=\(currentPath ?? "unknown") " +
                "networkSnapshotId=\(AppleNetworkDiagnosticCenter.shared.currentSnapshotID)"
        )
    }

    func startPlayback(url: URL) {
        stop()
        currentURL = url
        currentPath = url.lastPathComponent
        streamDesignator = url.deletingLastPathComponent().lastPathComponent
        renderDelayMilliseconds = nil
        decoderDelayMilliseconds = nil
        lagEstimator.reset()
        recoveryPolicy.reset(at: Self.now)
        decoderSelectionPolicy.reset()
        startWatchdog()
        installNativePlayback(url: url)
        AppleLog.info("Video", "Local managed-video playback requested file=\(url.lastPathComponent)")
    }

    private func installNativePlayback(url: URL) {
        tearDownPlayer()
        tearDownNativeDecoder()
        playerGeneration &+= 1
        recoveryPolicy.beginRecoveryAttempt(at: Self.now)
        state = .connecting
        nextRetryDelaySeconds = nil
        nativeFailureHandled = false
        nativeEndHandled = false
        ffmpegFrameSequence = 0
        ffmpegDJICameraTelemetrySequence = 0
        displaySubmissionCount = 0
        displayBusyDrops = 0
        lastRenderDiagnosticAt = 0
        loggedNativeFrameFormat = false
        loggedNativeDisplayFailure = false

        guard let session = url.absoluteString.withCString({
            R2CFFmpegSessionCreatePlayback($0)
        }) else {
            AppleLog.warning("Video", "Native recording decoder could not start; using AVPlayer fallback")
            installPlayer(url: url, beginsRecoveryAttempt: false)
            return
        }
        ffmpegSession = session
        usesNativeVideoSurface = true
        decoderBackend = "FFmpeg \(String(cString: R2CFFmpegVersion())) / VideoToolbox recording playback"
        flushDisplayLayers(removeImage: true)
        installDisplayLink()
        AppleLog.info(
            "Video",
            "Native recording decoder opening \(url.lastPathComponent) backend=\(decoderBackend)"
        )
    }

    private func installPreferredDecoder(hlsURL: URL) {
        tearDownPlayer()
        tearDownNativeDecoder()
        playerGeneration &+= 1
        recoveryPolicy.beginRecoveryAttempt(at: Self.now)
        state = .connecting
        nextRetryDelaySeconds = nil
        nativeFailureHandled = false
        nativeEndHandled = false
        ffmpegFrameSequence = 0
        ffmpegDJICameraTelemetrySequence = 0
        displaySubmissionCount = 0
        displayBusyDrops = 0
        lastRenderDiagnosticAt = 0
        loggedNativeFrameFormat = false
        loggedNativeDisplayFailure = false

        if decoderSelectionPolicy.requiresHLSFallback {
            AppleLog.info("Video", "Using HLS fallback after native decoder incompatibility path=\(currentPath ?? "unknown")")
            installPlayer(url: hlsURL, beginsRecoveryAttempt: false)
            return
        }

        guard let rtspURL = Self.rtspURL(fromHLSURL: hlsURL),
              let session = rtspURL.absoluteString.withCString({ R2CFFmpegSessionCreate($0) })
        else {
            AppleLog.warning("Video", "FFmpeg/VideoToolbox decoder could not start; using HLS fallback")
            installPlayer(url: hlsURL, beginsRecoveryAttempt: false)
            return
        }
        ffmpegSession = session
        usesNativeVideoSurface = true
        decoderBackend = "FFmpeg \(String(cString: R2CFFmpegVersion())) / VideoToolbox"
        flushDisplayLayers(removeImage: true)
        installDisplayLink()
        AppleLog.info("Video", "Native adaptive-buffer decoder opening \(rtspURL.absoluteString) backend=\(decoderBackend)")
    }

    private func installPlayer(url: URL, beginsRecoveryAttempt: Bool = true) {
        tearDownPlayer()
        playerGeneration &+= 1
        let generation = playerGeneration
        if beginsRecoveryAttempt {
            recoveryPolicy.beginRecoveryAttempt(at: Self.now)
        }
        state = .connecting
        nextRetryDelaySeconds = nil
        usesNativeVideoSurface = false
        decoderBackend = "AVPlayer HLS fallback"

        let attributes: [String: any Sendable] = [
            kCVPixelBufferPixelFormatTypeKey as String: Int(kCVPixelFormatType_32BGRA),
        ]
        let output = AVPlayerItemVideoOutput(pixelBufferAttributes: attributes)
        let item = AVPlayerItem(url: url)
        item.preferredForwardBufferDuration = 0
        item.add(output)

        let player = AVPlayer(playerItem: item)
        player.automaticallyWaitsToMinimizeStalling = false
        self.videoOutput = output
        self.player = player

        itemStatusObservation = item.observe(\.status, options: [.initial, .new]) { [weak self] item, _ in
            Task { @MainActor [weak self] in
                guard let self, generation == self.playerGeneration else { return }
                switch item.status {
                case .readyToPlay:
                    AppleLog.info("Video", "AVPlayer ready path=\(self.currentPath ?? "unknown")")
                    player.playImmediately(atRate: 1)
                case .failed:
                    self.handleRecoveryDecision(self.recoveryPolicy.playerFailed(
                        detail: item.error?.localizedDescription ?? "unknown failure"
                    ))
                case .unknown:
                    break
                @unknown default:
                    break
                }
            }
        }

        installDisplayLink()

        let stalled = NotificationCenter.default.addObserver(
            forName: AVPlayerItem.playbackStalledNotification,
            object: item,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self, generation == self.playerGeneration else { return }
                AppleLog.warning(
                    "Video",
                    "AVPlayer reported playback stalled path=\(self.currentPath ?? "unknown"); " +
                        "awaiting decoded-frame watchdog networkSnapshotId=\(AppleNetworkDiagnosticCenter.shared.currentSnapshotID)"
                )
            }
        }
        let failedToEnd = NotificationCenter.default.addObserver(
            forName: AVPlayerItem.failedToPlayToEndTimeNotification,
            object: item,
            queue: .main
        ) { [weak self] notification in
            let failureDetail = (notification.userInfo?[AVPlayerItemFailedToPlayToEndTimeErrorKey] as? Error)?
                .localizedDescription ?? "failed before live edge"
            Task { @MainActor [weak self] in
                guard let self, generation == self.playerGeneration else { return }
                self.handleRecoveryDecision(self.recoveryPolicy.playerFailed(
                    detail: failureDetail
                ))
            }
        }
        notificationObservers = [stalled, failedToEnd]
    }

    func stop() {
        retryTask?.cancel()
        retryTask = nil
        watchdogTask?.cancel()
        watchdogTask = nil
        playerGeneration &+= 1
        tearDownPlayer()
        tearDownNativeDecoder()
        currentURL = nil
        currentPath = nil
        streamDesignator = "--"
        renderDelayMilliseconds = nil
        decoderDelayMilliseconds = nil
        lagEstimator.reset()
        sessionLagEstimator.reset()
        frameCount = 0
        consumedFrameCount = 0
        lastFrameUIUpdateAt = 0
        dimensions = "--"
        sourceWidth = 0
        sourceHeight = 0
        sourceFrameRate = 0
        frameRateWindowStartedAt = nil
        frameRateWindowFrameCount = 0
        videoAspectRatio = 16.0 / 9.0
        analyzedFrameCount = 0
        droppedAnalysisFrameCount = 0
        anomalyCount = 0
        anomalyBoxes = []
        anomalyHotOverlay = nil
        decodedFrameAgeSeconds = nil
        recoveryCount = 0
        decoderSelectionPolicy.reset()
        lastRecoveryReason = "None"
        nextRetryDelaySeconds = nil
        mediaPublisherStatus = "Unknown"
        latestGimbalPitchDegrees = nil
        latestCameraYawDegrees = nil
        latestStreamHeadingDegrees = nil
        latestDJICameraTelemetry = nil
        ffmpegDJICameraTelemetrySequence = 0
        latestPixelBuffer = nil
        latestFrameCapturedAt = nil
        latestFrameSourceTimestampMicroseconds = nil
        latestFrameDroneTimeMs = nil
        droneClock = StreamDroneClock()
        latestFrameDJICameraTelemetry = nil
        usesNativeVideoSurface = false
        decoderBackend = "None"
        flushDisplayLayers(removeImage: true)
        anomalyProcessor.reset()
        state = .idle
    }

    func handleMediaServerEvent(_ event: MediaServerEvent) {
        let eventPath: String?
        let publisherAvailable: Bool?
        switch event {
        case let .streamStarted(path, _), let .streamPublisherHandoff(path, _):
            eventPath = path
            publisherAvailable = true
            if currentPath == nil || currentPath == path {
                sessionLagEstimator.publisherStarted(atMilliseconds: Self.nowMilliseconds)
            }
        case .hlsStreamStarted:
            // On-demand HLS muxer creation is not proof an RTMP publisher exists.
            // Treating it as Publishing caused reconnect/HLS loops after path destroy.
            return
        case let .streamStopped(path, _):
            eventPath = path
            publisherAvailable = false
        case let .streamError(path, _, _):
            eventPath = path
            publisherAvailable = false
        default:
            return
        }
        guard currentURL != nil else { return }
        guard eventPath == currentPath, let publisherAvailable else { return }
        mediaPublisherStatus = publisherAvailable ? "Publishing" : "Unavailable"
        AppleLog.info("Video", "MediaMTX publisher path=\(eventPath ?? "unknown") status=\(mediaPublisherStatus)")
        if !publisherAvailable {
            retryTask?.cancel()
            retryTask = nil
            nextRetryDelaySeconds = nil
            // Keep the decoder and managed WebRTC session alive for the
            // recovery grace period, but never present an offline publisher's
            // last decoded image as though it were still live.
            latestPixelBuffer = nil
            latestFrameCapturedAt = nil
            latestFrameSourceTimestampMicroseconds = nil
            latestFrameDroneTimeMs = nil
            latestFrameDJICameraTelemetry = nil
            flushDisplayLayers(removeImage: true)
        }
        handleRecoveryDecision(recoveryPolicy.setPublisherAvailable(publisherAvailable))
    }

    private func startWatchdog() {
        watchdogTask?.cancel()
        watchdogTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(1))
                guard !Task.isCancelled, let self else { return }
                let now = Self.now
                decodedFrameAgeSeconds = recoveryPolicy.decodedFrameAge(at: now)
                if inspectNativeDecoderStatus() {
                    continue
                }
                handleRecoveryDecision(recoveryPolicy.evaluate(at: now))
            }
        }
    }

    private func handleRecoveryDecision(_ decision: LiveVideoRecoveryPolicy.Decision?) {
        guard let decision else { return }
        switch decision {
        case let .waitForPublisher(trigger):
            retryTask?.cancel()
            retryTask = nil
            nextRetryDelaySeconds = nil
            lastRecoveryReason = trigger.diagnosticDescription
            state = .waitingForPublisher(trigger.diagnosticDescription)
            logPlayerFailureContext(prefix: "Waiting for MediaMTX publisher", trigger: trigger)
        case let .reconnect(delay, trigger):
            recoveryCount += 1
            lastRecoveryReason = trigger.diagnosticDescription
            nextRetryDelaySeconds = delay
            state = .failed("\(trigger.diagnosticDescription); retry in \(Self.secondsLabel(delay))")
            logPlayerFailureContext(prefix: "Scheduling decoder recovery in \(Self.secondsLabel(delay))", trigger: trigger)
            scheduleReconnect(after: delay)
        }
    }

    private func scheduleReconnect(after delay: TimeInterval) {
        retryTask?.cancel()
        let generation = playerGeneration
        retryTask = Task { [weak self] in
            if delay > 0 {
                try? await Task.sleep(for: .seconds(delay))
            }
            guard !Task.isCancelled,
                  let self,
                  generation == self.playerGeneration,
                  let url = self.currentURL
            else { return }
            if url.isFileURL {
                self.installNativePlayback(url: url)
            } else {
                self.installPreferredDecoder(hlsURL: url)
            }
        }
    }

    private func installDisplayLink() {
        displayLink?.invalidate()
        displayLink = nil
        if renderingSuspended {
            // Prefer off-main feed for live native; main timer only for file/AVPlayer.
            if let ffmpegSession, currentURL?.isFileURL != true {
                displayFeed.start(session: ffmpegSession)
            } else {
                displayFeed.stop()
                installBackgroundFrameTimer()
            }
            return
        }
        displayFeed.stop()
        // Live native: pop/decode-feed off main. File/AVPlayer keeps CADisplayLink.
        if let ffmpegSession, currentURL?.isFileURL != true {
            displayFeed.start(session: ffmpegSession)
            return
        }
        let displayLink = CADisplayLink(target: self, selector: #selector(pullFrame(_:)))
        // Poll above the source rate so adaptive deadlines can pace 30 fps without
        // rounding every slightly-slower frame to a 66 ms display callback.
        displayLink.preferredFrameRateRange = currentURL?.isFileURL == true
            ? CAFrameRateRange(minimum: 10, maximum: 30, preferred: 30)
            : CAFrameRateRange(minimum: 60, maximum: 120, preferred: 120)
        displayLink.add(to: .main, forMode: .common)
        self.displayLink = displayLink
    }

    /// BTRX bearing layer (Developer Tools): aircraft yaw of this stream; the layer keeps it only for
    /// the "Drone Pod is on this drone" stream. Non-blocking. Also records the SEI yaw line (sei_t_ms).
    /// Shared by pullFrame and the live display path (build 494).
    /// Mirrors Android StreamCameraTelemetryRegistry.update: the raw SEI tag-4 azimuth (not normalized),
    /// yaw = azimuth - 90 normalized, then gimbal pitch as the raw SEI tilt and the tag-4 roll word
    /// attitudeAngles[1]. Stamped with the wall time at decode. Same for live and file playback.
    private func feedBearingFromSei(rawAzimuthDegrees: Double, rawTiltDegrees: Double?, attitudeAnglesDegrees: [Double]) {
        let tMs = Int64(Date().timeIntervalSince1970 * 1000)
        if let yaw = OperationalClueGeometry.djiAircraftYawTrueNorthDegrees(seiCameraAzimuthDegrees: rawAzimuthDegrees) {
            BtrxYawLog.noteSei(tMs: tMs, yawTrueDeg: yaw, stream: streamDesignator)
            BtrxBearingFeed.sink?.onYaw(designator: streamDesignator, yawTrueDeg: yaw, decodedAtWallMs: tMs, rawCamYawDeg: rawAzimuthDegrees)
        }
        let gimbalRoll = attitudeAnglesDegrees.count > 1 ? attitudeAnglesDegrees[1] : nil
        BtrxBearingFeed.sink?.onStreamPose(
            designator: streamDesignator,
            atMs: tMs,
            gimbalPitchDeg: rawTiltDegrees.flatMap { $0.isFinite ? $0 : nil },
            gimbalRollDeg: gimbalRoll.flatMap { $0.isFinite ? $0 : nil })
    }

    /// MainActor telemetry apply. The sample was already enqueued on the display-feed queue.
    fileprivate func consumeNativeDisplaySample(_ sample: NativeDisplayFeed.Sample) {
        let applyStarted = CACurrentMediaTime()
        if mainApplyWindowStartedAt == 0 { mainApplyWindowStartedAt = applyStarted }
        if mainApplyLastAt > 0 {
            mainApplyMaxGapSeconds = max(mainApplyMaxGapSeconds, applyStarted - mainApplyLastAt)
        }
        mainApplyLastAt = applyStarted
        mainApplyCount += 1
        guard sample.sequence != ffmpegFrameSequence else { return }
        ffmpegFrameSequence = sample.sequence
        if let telemetry = sample.djiTelemetry,
           sample.djiTelemetrySequence != ffmpegDJICameraTelemetrySequence {
            ffmpegDJICameraTelemetrySequence = sample.djiTelemetrySequence
            var applied = telemetry
            applied.droneTime = observeDroneClock(ptsMicroseconds: telemetry.sourceTimestampMicroseconds)
                .map { Date(timeIntervalSince1970: Double($0) / 1_000) }
            latestDJICameraTelemetry = applied
            // Build 494: live streams use this display path; feed the BTRX bearing layer as pullFrame does.
            if let rawAzimuth = sample.djiRawAzimuthDegrees {
                feedBearingFromSei(
                    rawAzimuthDegrees: rawAzimuth,
                    rawTiltDegrees: telemetry.rawTiltDegrees,
                    attitudeAnglesDegrees: telemetry.attitudeAnglesDegrees)
            }
        }
        if let gimbal = sample.gimbalPitchDegrees, latestGimbalPitchDegrees != gimbal {
            latestGimbalPitchDegrees = gimbal
        }
        if let yaw = sample.cameraYawDegrees, latestCameraYawDegrees != yaw {
            latestCameraYawDegrees = yaw
        }
        if let heading = sample.streamHeadingDegrees, latestStreamHeadingDegrees != heading {
            latestStreamHeadingDegrees = heading
        }
        let itemTime = sample.presentationTimeMicroseconds > Int64.min / 2
            ? CMTime(value: sample.presentationTimeMicroseconds, timescale: 1_000_000)
            : CMClockGetTime(CMClockGetHostTimeClock())
        consumeDecodedFrame(
            sample.pixelBuffer,
            itemTime: itemTime,
            sourceTimestampMicroseconds: sample.presentationTimeMicroseconds > 0
                ? sample.presentationTimeMicroseconds
                : nil,
            renderNatively: true,
            displayAlreadyPresented: true
        )
    }

    private func tearDownPlayer() {
        displayLink?.invalidate()
        displayLink = nil
        displayFeed.stop()
        backgroundFrameTimer?.invalidate()
        backgroundFrameTimer = nil
        itemStatusObservation = nil
        for observer in notificationObservers {
            NotificationCenter.default.removeObserver(observer)
        }
        notificationObservers.removeAll()
        player?.pause()
        player = nil
        videoOutput = nil
    }

    private func tearDownNativeDecoder() {
        let session = ffmpegSession
        ffmpegSession = nil
        displayFeed.stopAndDestroy(session)
        displayFeed.resetTiming()
        ffmpegFrameSequence = 0
        ffmpegDJICameraTelemetrySequence = 0
        displaySubmissionCount = 0
        displayBusyDrops = 0
        lastRenderDiagnosticAt = 0
        callbackCount = 0
        callbackWorkSeconds = 0
        callbackWindowStartedAt = 0
        callbackLastAt = 0
        callbackMaxGapSeconds = 0
        mainApplyCount = 0
        mainApplyMaxGapSeconds = 0
        mainApplyLastAt = 0
        mainApplyWindowStartedAt = 0
    }

    private var mainApplyCount = 0
    private var mainApplyMaxGapSeconds: TimeInterval = 0
    private var mainApplyLastAt: TimeInterval = 0
    private var mainApplyWindowStartedAt: TimeInterval = 0

    private var callbackCount = 0
    private var callbackWorkSeconds: TimeInterval = 0
    private var callbackWindowStartedAt: TimeInterval = 0
    private var callbackLastAt: TimeInterval = 0
    private var callbackMaxGapSeconds: TimeInterval = 0

    @objc private func pullFrame(_ displayLink: CADisplayLink) {
        pullFrame(hostTime: displayLink.timestamp + displayLink.duration)
    }

    private func pullFrame(hostTime: CFTimeInterval) {
        let callbackStarted = CACurrentMediaTime()
        if callbackWindowStartedAt == 0 { callbackWindowStartedAt = callbackStarted }
        if callbackLastAt > 0 { callbackMaxGapSeconds = max(callbackMaxGapSeconds, callbackStarted - callbackLastAt) }
        callbackLastAt = callbackStarted
        callbackCount += 1
        defer { callbackWorkSeconds += CACurrentMediaTime() - callbackStarted }
        if let ffmpegSession {
            var sequence: UInt64 = 0
            var presentationTimeMicroseconds: Int64 = 0
            var cameraValues = [Double](repeating: .nan, count: 20)
            var djiSourceTimestampMicroseconds: Int64 = 0
            var djiTelemetrySequence: UInt64 = 0
            let retainedPixelBuffer = cameraValues.withUnsafeMutableBufferPointer { values in
                R2CFFmpegSessionCopyFrameWithCamera(ffmpegSession, &sequence,
                    &presentationTimeMicroseconds, values.baseAddress, Int32(values.count),
                    &djiSourceTimestampMicroseconds, &djiTelemetrySequence)
            }
            guard let retainedPixelBuffer else { return }
            let pixelBuffer = retainedPixelBuffer.takeRetainedValue()
            guard sequence != ffmpegFrameSequence else { return }
            ffmpegFrameSequence = sequence
            let djiAzimuthDegrees = cameraValues[0]
            let djiTiltDegrees = cameraValues[1]
            let djiHorizontalFovDegrees = cameraValues[2]
            let djiVerticalFovDegrees = cameraValues[3]
            let djiAttitudeAngles = Array(cameraValues[4..<13])
            let djiPositionValues = Array(cameraValues[13..<20])
            let copiedDJITelemetry = djiTelemetrySequence > 0
            if copiedDJITelemetry,
               djiTelemetrySequence != ffmpegDJICameraTelemetrySequence {
                ffmpegDJICameraTelemetrySequence = djiTelemetrySequence
                var payload = [UInt8](repeating: 0, count: 128)
                var payloadSize: Int32 = 0
                var northMillimeters: Int32 = 0
                var eastMillimeters: Int32 = 0
                var downMillimeters: Int32 = 0
                var payloadTimestampMicroseconds: Int64 = 0
                var payloadSequence: UInt64 = 0
                let copiedPayload = payload.withUnsafeMutableBufferPointer { bytes in
                    R2CFFmpegSessionCopyLatestDJISEIPayload(
                        ffmpegSession,
                        bytes.baseAddress,
                        Int32(bytes.count),
                        &payloadSize,
                        &northMillimeters,
                        &eastMillimeters,
                        &downMillimeters,
                        &payloadTimestampMicroseconds,
                        &payloadSequence
                    )
                }
                latestDJICameraTelemetry = AppleDJICameraTelemetry(
                    rawAzimuthCandidateDegrees: RidHeading.normalized(djiAzimuthDegrees) ?? djiAzimuthDegrees,
                    cameraAzimuthDegrees: OperationalClueGeometry.djiControllerCameraAzimuthDegrees(
                        seiCameraAzimuthDegrees: djiAzimuthDegrees
                    ),
                    courseDegrees: RidHeading.normalized(djiPositionValues[6]),
                    rawTiltDegrees: djiTiltDegrees,
                    tiltDegrees: OperationalClueGeometry.djiCalibratedTiltDegrees(
                        rawTiltDegrees: djiTiltDegrees
                    ) ?? min(90, max(-90, djiTiltDegrees)),
                    horizontalFovDegrees: djiHorizontalFovDegrees,
                    verticalFovDegrees: djiVerticalFovDegrees,
                    attitudeAnglesDegrees: djiAttitudeAngles,
                    latitudeDegrees: djiPositionValues[0].isFinite ? djiPositionValues[0] : nil,
                    longitudeDegrees: djiPositionValues[1].isFinite ? djiPositionValues[1] : nil,
                    altitudeMeters: nil,
                    relativeUpMeters: djiPositionValues[2].isFinite ? djiPositionValues[2] : nil,
                    referenceLatitudeDegrees: djiPositionValues[3].isFinite ? djiPositionValues[3] : nil,
                    referenceLongitudeDegrees: djiPositionValues[4].isFinite ? djiPositionValues[4] : nil,
                    referenceAltitudeMeters: djiPositionValues[5].isFinite ? djiPositionValues[5] : nil,
                    relativeNorthMillimeters: copiedPayload ? northMillimeters : nil,
                    relativeEastMillimeters: copiedPayload ? eastMillimeters : nil,
                    downMillimeters: copiedPayload ? downMillimeters : nil,
                    sourceTimestampMicroseconds: djiSourceTimestampMicroseconds > 0
                        ? djiSourceTimestampMicroseconds
                        : nil,
                    receivedAt: Date(),
                    droneTime: observeDroneClock(ptsMicroseconds: djiSourceTimestampMicroseconds)
                        .map { Date(timeIntervalSince1970: Double($0) / 1_000) }
                )
                // BTRX bearing layer (Developer Tools): aircraft yaw of this stream; the layer
                // keeps it only for the "Drone Pod is on this drone" stream. Non-blocking.
                // Also record a machine-readable SEI yaw line for the 0x010C gyro-yaw drift test.
                feedBearingFromSei(
                    rawAzimuthDegrees: djiAzimuthDegrees,
                    rawTiltDegrees: djiTiltDegrees,
                    attitudeAnglesDegrees: djiAttitudeAngles)
            }
            var gimbalPitchDegrees = 0.0
            if R2CFFmpegSessionCopyLatestGimbalPitchDegrees(
                ffmpegSession,
                &gimbalPitchDegrees
            ) {
                let selected = OperationalClueGeometry.selectedGimbalAngleDegrees(
                    streamPitchDegrees: gimbalPitchDegrees
                )
                if latestGimbalPitchDegrees != selected { latestGimbalPitchDegrees = selected }
            }
            var cameraYawDegrees = 0.0
            if R2CFFmpegSessionCopyLatestCameraYawDegrees(
                ffmpegSession,
                &cameraYawDegrees
            ), let normalized = RidHeading.normalized(cameraYawDegrees) {
                if latestCameraYawDegrees != normalized { latestCameraYawDegrees = normalized }
            }
            var streamHeadingDegrees = 0.0
            if R2CFFmpegSessionCopyLatestHeadingDegrees(
                ffmpegSession,
                &streamHeadingDegrees
            ), let normalized = RidHeading.normalized(streamHeadingDegrees) {
                if latestStreamHeadingDegrees != normalized { latestStreamHeadingDegrees = normalized }
            }
            let itemTime = presentationTimeMicroseconds > Int64.min / 2
                ? CMTime(value: presentationTimeMicroseconds, timescale: 1_000_000)
                : CMClockGetTime(CMClockGetHostTimeClock())
            consumeDecodedFrame(
                pixelBuffer,
                itemTime: itemTime,
                sourceTimestampMicroseconds: presentationTimeMicroseconds > 0 ? presentationTimeMicroseconds : nil,
                renderNatively: true
            )
            return
        }
        guard let output = videoOutput else { return }
        let itemTime = output.itemTime(forHostTime: hostTime)
        guard output.hasNewPixelBuffer(forItemTime: itemTime),
              let pixelBuffer = output.copyPixelBuffer(forItemTime: itemTime, itemTimeForDisplay: nil)
        else { return }

        let itemSeconds = CMTimeGetSeconds(itemTime)
        consumeDecodedFrame(
            pixelBuffer,
            itemTime: itemTime,
            sourceTimestampMicroseconds: itemSeconds.isFinite && itemSeconds > 0
                ? Int64(itemSeconds * 1_000_000)
                : nil,
            renderNatively: false
        )
    }

    /// Feeds the stream clock and returns the drone-clock time of `ptsMicroseconds`.
    private func observeDroneClock(ptsMicroseconds: Int64?) -> Int64? {
        droneClock.observe(ptsMicroseconds: ptsMicroseconds,
                           receivedAtMs: Int64((Date().timeIntervalSince1970 * 1_000).rounded()))
        return droneClock.droneTimeMs(ptsMicroseconds: ptsMicroseconds)
    }

    private func consumeDecodedFrame(
        _ pixelBuffer: CVPixelBuffer,
        itemTime: CMTime,
        sourceTimestampMicroseconds: Int64?,
        renderNatively: Bool,
        displayAlreadyPresented: Bool = false
    ) {
        consumedFrameCount += 1
        let uiNow = CACurrentMediaTime()
        if uiNow - lastFrameUIUpdateAt >= 0.25 {
            frameCount = consumedFrameCount
            lastFrameUIUpdateAt = uiNow
        }
        recoveryPolicy.recordDecodedFrame(at: Self.now)
        if decodedFrameAgeSeconds != 0 { decodedFrameAgeSeconds = 0 }
        if nextRetryDelaySeconds != nil { nextRetryDelaySeconds = nil }
        let width = CVPixelBufferGetWidth(pixelBuffer)
        let height = CVPixelBufferGetHeight(pixelBuffer)
        if sourceWidth != width || sourceHeight != height {
            dimensions = "\(width) x \(height)"
            sourceWidth = width
            sourceHeight = height
        }
        recordSourceFrameForRateMeasurement()
        if height > 0, videoAspectRatio != Double(width) / Double(height) {
            videoAspectRatio = Double(width) / Double(height)
        }
        latestPixelBuffer = pixelBuffer
        latestFrameCapturedAt = Date()
        latestFrameSourceTimestampMicroseconds = sourceTimestampMicroseconds
        // Only the native decoder's PTS comes from the drone encoder; AVPlayer item time does not.
        latestFrameDroneTimeMs = renderNatively ? observeDroneClock(ptsMicroseconds: sourceTimestampMicroseconds) : nil
        latestFrameDJICameraTelemetry = latestDJICameraTelemetry.flatMap { sample in
            guard renderNatively, let framePTS = sourceTimestampMicroseconds,
                  let cameraPTS = sample.sourceTimestampMicroseconds,
                  framePTS == cameraPTS else { return nil }
            return sample
        }
        if !displayAlreadyPresented {
            managedVideoFrameConsumer?.consumeDecodedVideoFrame(
                pixelBuffer,
                timestampNanoseconds: Int64(CACurrentMediaTime() * 1_000_000_000)
            )
        }
        let decoderDelay = lagEstimator.observe(
            sourceTimestampMicroseconds: sourceTimestampMicroseconds,
            observedAtMilliseconds: Self.nowMilliseconds
        )
        let sessionDelay = sessionLagEstimator.observe(
            sourceTimestampMicroseconds: sourceTimestampMicroseconds,
            observedAtMilliseconds: Self.nowMilliseconds
        )
        if let decoderDelay {
            let delay = LiveVideoLagEstimator.quantize(milliseconds: decoderDelay)
            if decoderDelayMilliseconds != delay { decoderDelayMilliseconds = delay }
        }
        let bufferedAge: Int64? = renderNatively ? ffmpegSession.map {
            R2CFFmpegSessionRenderAgeMilliseconds($0)
        } : nil
        if let effectiveDelay = [decoderDelay, sessionDelay, bufferedAge].compactMap({ $0 }).max() {
            let delay = LiveVideoLagEstimator.quantize(milliseconds: effectiveDelay)
            if renderDelayMilliseconds != delay { renderDelayMilliseconds = delay }
        }
        if !renderingSuspended {
            if renderNatively && !displayAlreadyPresented {
                displayFeed.presentAsync(pixelBuffer)
            }
            // GPU work is not permitted in background; analysis resumes with the display.
            submitForAnomalyAnalysis(pixelBuffer: pixelBuffer, itemTime: itemTime)
        }
        if state != .streaming { state = .streaming }
    }

    private func recordSourceFrameForRateMeasurement() {
        let now = CACurrentMediaTime()
        guard let startedAt = frameRateWindowStartedAt else {
            frameRateWindowStartedAt = now
            frameRateWindowFrameCount = 1
            return
        }
        frameRateWindowFrameCount += 1
        let elapsed = now - startedAt
        guard elapsed >= 2 else { return }
        sourceFrameRate = Double(frameRateWindowFrameCount - 1) / elapsed
        frameRateWindowStartedAt = now
        frameRateWindowFrameCount = 1
    }

    func registerDisplayLayer(_ layer: AVSampleBufferDisplayLayer) {
        displayLayers[ObjectIdentifier(layer)] = WeakVideoDisplayLayer(layer)
        // sampleBufferRenderer enqueues off the main thread. Do not also use the layer's enqueue.
        displayFeed.addRenderer(layer.sampleBufferRenderer)
        AppleLog.info("Video", "Attached native video surface count=\(displayLayers.count)")
    }

    func unregisterDisplayLayer(_ layer: AVSampleBufferDisplayLayer) {
        displayLayers.removeValue(forKey: ObjectIdentifier(layer))
        displayFeed.removeRenderer(layer.sampleBufferRenderer)
        AppleLog.info("Video", "Detached native video surface count=\(displayLayers.count)")
    }

    private func flushDisplayLayers(removeImage: Bool) {
        displayLayers = displayLayers.filter { $0.value.value != nil }
        for entry in displayLayers.values {
            entry.value?.sampleBufferRenderer.flush(removingDisplayedImage: removeImage, completionHandler: nil)
        }
    }

    private func logNativeDisplayFailureOnce(_ message: String) {
        guard !loggedNativeDisplayFailure else { return }
        loggedNativeDisplayFailure = true
        AppleLog.warning("Video", message)
    }

    private var displaySubmissionCount: UInt64 = 0
    private var displayBusyDrops: UInt64 = 0
    private var lastRenderDiagnosticAt: TimeInterval = 0

    private func inspectNativeDecoderStatus() -> Bool {
        guard let ffmpegSession else { return false }
        var detail = [CChar](repeating: 0, count: 256)
        let status = R2CFFmpegSessionGetStatus(ffmpegSession, &detail, Int32(detail.count))
        if currentURL?.isFileURL != true {
            let age = R2CFFmpegSessionRenderAgeMilliseconds(ffmpegSession)
            if age > 0 {
                renderDelayMilliseconds = LiveVideoLagEstimator.quantize(milliseconds: max(age, renderDelayMilliseconds ?? 0))
            }
        }
        let diagnosticNow = CACurrentMediaTime()
        if diagnosticNow - lastRenderDiagnosticAt >= 60 {
            lastRenderDiagnosticAt = diagnosticNow
            var renderDetail = [CChar](repeating: 0, count: 512)
            if R2CFFmpegSessionCopyRenderDiagnostics(ffmpegSession, &renderDetail, Int32(renderDetail.count)) {
                let text = String(decoding: renderDetail.prefix { $0 != 0 }.map(UInt8.init(bitPattern:)), as: UTF8.self)
                let present = displayFeed.copyTimingAndResetWindow()
                let ingress = LiveIngressTimingStore.shared.latest(path: currentPath)
                let ingressText = ingress.map {
                    " socketWaitMs=\($0.socketWaitMs) afterMediaMs=\($0.afterMediaMs) maxSocketWaitMs=\($0.maxSocketWaitMs) maxAfterMediaMs=\($0.maxAfterMediaMs) maxMediaGapMs=\($0.maxMediaGapMs)"
                } ?? " socketWaitMs=none afterMediaMs=none"
                let timing = String(
                    format: " callbackHz=%.1f callbackWorkMeanMs=%.2f callbackMaxGapMs=%.1f mainApplyMaxGapMs=%.1f hitchRecent=%@%@",
                    Double(present.callbackCount) / present.windowSeconds,
                    present.callbackCount > 0 ? present.callbackWorkSeconds * 1000 / Double(present.callbackCount) : 0,
                    present.callbackMaxGapSeconds * 1000,
                    mainApplyMaxGapSeconds * 1000,
                    ClueTerrainDiagnostics.recentMainWorkSummary(),
                    ingressText
                )
                AppleLog.info("Video", "Render buffer path=\(currentPath ?? "unknown") \(text) displaySubmitted=\(present.submitted) surfaceBusyDrops=\(present.busyDrops)\(timing)")
                mainApplyCount = 0
                mainApplyMaxGapSeconds = 0
                mainApplyLastAt = 0
                mainApplyWindowStartedAt = diagnosticNow
            }
        }
        if status == R2C_FFMPEG_STATUS_ENDED {
            if !nativeEndHandled {
                nativeEndHandled = true
                nextRetryDelaySeconds = nil
                state = .idle
                AppleLog.info("Video", "Native recording playback completed path=\(currentPath ?? "unknown")")
            }
            return true
        }
        guard status == R2C_FFMPEG_STATUS_FAILED, !nativeFailureHandled else { return false }
        nativeFailureHandled = true
        let message = String(decoding: detail.prefix { $0 != 0 }.map(UInt8.init(bitPattern:)), as: UTF8.self)
        let nativeDecodedFrames = R2CFFmpegSessionDecodedFrameCount(ffmpegSession)
        decoderSelectionPolicy.nativeDecoderFailed(
            decodedFramesThisAttempt: nativeDecodedFrames,
            detail: message
        )
        AppleLog.warning(
            "Video",
            "Native decoder failed path=\(currentPath ?? "unknown") detail=\(message) " +
                "networkSnapshotId=\(AppleNetworkDiagnosticCenter.shared.currentSnapshotID)"
        )
        if decoderSelectionPolicy.publisherPathAbsent {
            mediaPublisherStatus = "Unavailable"
            tearDownNativeDecoder()
            handleRecoveryDecision(recoveryPolicy.setPublisherAvailable(false))
            handleRecoveryDecision(recoveryPolicy.playerFailed(detail: message))
        } else if decoderSelectionPolicy.requiresHLSFallback, let currentURL {
            tearDownNativeDecoder()
            installPlayer(url: currentURL, beginsRecoveryAttempt: false)
        } else {
            handleRecoveryDecision(recoveryPolicy.playerFailed(detail: message))
        }
        return true
    }

    func captureSnapshot(
        zoomScale: Double = 1,
        normalizedPan: CGPoint = .zero,
        encodeTimeoutSeconds: Double = 0.45
    ) async throws -> AppleVideoSnapshot {
        // Never wait on decoder recovery. Use whatever frame is already available.
        guard let latestPixelBuffer, let capturedAt = latestFrameCapturedAt else {
            throw AppleVideoSnapshotError.noDecodedFrame
        }
        let width = CVPixelBufferGetWidth(latestPixelBuffer)
        let height = CVPixelBufferGetHeight(latestPixelBuffer)
        let frameSequence = consumedFrameCount
        let frameTimestampMicroseconds = latestFrameSourceTimestampMicroseconds
        let frameTelemetry = latestFrameDJICameraTelemetry
        let frameDroneTimeMs = latestFrameDroneTimeMs
        let viewport = OperationalVideoViewport(
            scale: zoomScale,
            normalizedPanX: normalizedPan.x,
            normalizedPanY: normalizedPan.y
        )
        let encodeStarted = Date()
        // Keep all pixel conversion off the main actor. The decoder buffer is
        // retained for the detached operation and the frame metadata above is
        // captured at the camera event. A hard timeout keeps the clue form from
        // waiting on a stalled CIContext encode during decoder thrash.
        let transfer = PixelBufferTransfer(value: latestPixelBuffer)
        let data: Data
        do {
            data = try await withThrowingTaskGroup(of: Data.self) { group in
                // Detached: task-group children inherit @MainActor from captureSnapshot.
                group.addTask(priority: .userInitiated) {
                    try await Task.detached(priority: .userInitiated) {
                        try Self.encodeJPEG(
                            pixelBuffer: transfer.value,
                            width: width,
                            height: height,
                            viewport: viewport,
                            quality: 0.85
                        )
                    }.value
                }
                group.addTask {
                    try await Task.sleep(for: .seconds(encodeTimeoutSeconds))
                    throw CancellationError()
                }
                let first = try await group.next()!
                group.cancelAll()
                return first
            }
        } catch {
            // Timed out or cancelled: downscale aggressively so the form still opens.
            data = try await Task.detached(priority: .userInitiated) {
                try Self.encodeJPEG(
                    pixelBuffer: transfer.value,
                    width: width,
                    height: height,
                    viewport: viewport,
                    quality: 0.55,
                    maxEdge: 640
                )
            }.value
            AppleLog.warning(
                "Clue",
                "Clue capture stage=jpeg-fallback elapsedMs=\(Int(Date().timeIntervalSince(encodeStarted) * 1_000))"
            )
        }
        AppleLog.info(
            "Clue",
            "Clue capture stage=jpeg elapsedMs=\(Int(Date().timeIntervalSince(encodeStarted) * 1_000)) bytes=\(data.count) \(width)x\(height)"
        )
        return AppleVideoSnapshot(
            jpegData: data,
            capturedAt: capturedAt,
            width: width,
            height: height,
            frameSequence: frameSequence,
            sourceTimestampMicroseconds: frameTimestampMicroseconds,
            djiCameraTelemetry: frameTelemetry,
            droneCapturedAtMs: frameDroneTimeMs
        )
    }

    /// Small catalog/LiveTrack preview JPEG. The caller copies the current buffer;
    /// scale and JPEG encode run off Main. Never use clue-quality full-frame encode
    /// for the refresh loop.
    func captureCatalogThumbnail(maxEdge: Int = 320, quality: Double = 0.72) async -> Data? {
        guard let latestPixelBuffer else { return nil }
        let width = CVPixelBufferGetWidth(latestPixelBuffer)
        let height = CVPixelBufferGetHeight(latestPixelBuffer)
        let transfer = PixelBufferTransfer(value: latestPixelBuffer)
        let encodeStarted = Date()
        do {
            let data = try await Task.detached(priority: .utility) {
                try Self.encodeJPEG(
                    pixelBuffer: transfer.value,
                    width: width,
                    height: height,
                    viewport: OperationalVideoViewport(scale: 1, normalizedPanX: 0, normalizedPanY: 0),
                    quality: quality,
                    maxEdge: maxEdge
                )
            }.value
            AppleLog.debug(
                "TrackerPeer",
                "Managed video thumbnail encode elapsedMs=\(Int(Date().timeIntervalSince(encodeStarted) * 1_000)) bytes=\(data.count) src=\(width)x\(height)"
            )
            return data
        } catch {
            return nil
        }
    }

    private nonisolated static func encodeJPEG(
        pixelBuffer: CVPixelBuffer,
        width: Int,
        height: Int,
        viewport: OperationalVideoViewport,
        quality: Double,
        maxEdge: Int? = nil
    ) throws -> Data {
        let context = CIContext(options: [.cacheIntermediates: false])
        let extent = CGRect(x: 0, y: 0, width: width, height: height)
        var image = CIImage(cvPixelBuffer: pixelBuffer)
        if viewport.needsTransform {
            let transform = CGAffineTransform(
                a: viewport.scale,
                b: 0,
                c: 0,
                d: viewport.scale,
                tx: viewport.translationX(width: Double(width)),
                ty: viewport.translationY(height: Double(height))
            )
            let background = CIImage(color: .black).cropped(to: extent)
            image = image.transformed(by: transform).composited(over: background).cropped(to: extent)
        }
        if let maxEdge, max(width, height) > maxEdge {
            let scale = Double(maxEdge) / Double(max(width, height))
            image = image.transformed(by: CGAffineTransform(scaleX: scale, y: scale))
        }
        guard let colorSpace = CGColorSpace(name: CGColorSpace.sRGB),
              let jpeg = context.jpegRepresentation(
                of: image,
                colorSpace: colorSpace,
                options: [kCGImageDestinationLossyCompressionQuality as CIImageRepresentationOption: quality]
              )
        else { throw AppleVideoSnapshotError.conversionFailed }
        return jpeg
    }

    private func logPlayerFailureContext(prefix: String, trigger: LiveVideoRecoveryPolicy.Trigger) {
        let item = player?.currentItem
        let errorEvent = item?.errorLog()?.events.last
        let accessEvent = item?.accessLog()?.events.last
        let errorDetail = errorEvent.map {
            "errorDomain=\($0.errorDomain) errorCode=\($0.errorStatusCode) comment=\($0.errorComment ?? "none") uri=\($0.uri ?? "none")"
        } ?? "errorLog=none"
        let accessDetail = accessEvent.map {
            "observedBitrate=\(Int($0.observedBitrate)) indicatedBitrate=\(Int($0.indicatedBitrate)) stalls=\($0.numberOfStalls) server=\($0.serverAddress ?? "unknown")"
        } ?? "accessLog=none"
        AppleLog.warning(
            "Video",
            "\(prefix) reason=\(trigger.diagnosticDescription) frames=\(frameCount) frameAge=\(decodedFrameAgeSeconds.map { String(format: "%.1fs", $0) } ?? "none") media=\(mediaPublisherStatus) \(errorDetail) \(accessDetail) " +
                "networkSnapshotId=\(AppleNetworkDiagnosticCenter.shared.currentSnapshotID)"
        )
    }

    private static var now: TimeInterval { ProcessInfo.processInfo.systemUptime }
    private static var nowMilliseconds: Int64 { Int64(now * 1_000) }

    private static func secondsLabel(_ seconds: TimeInterval) -> String {
        String(format: "%.0fs", seconds)
    }

    private static func streamPath(from url: URL) -> String? {
        let components = url.pathComponents.filter { $0 != "/" }
        guard !components.isEmpty else { return nil }
        return components.last == "index.m3u8"
            ? components.dropLast().joined(separator: "/")
            : components.joined(separator: "/")
    }

    private static func rtspURL(fromHLSURL url: URL) -> URL? {
        guard let path = streamPath(from: url), !path.isEmpty else { return nil }
        return MediaStreamEndpoint(designator: path).loopbackRtspURL
    }

    private static func designator(from path: String?) -> String {
        guard let path, !path.isEmpty else { return "--" }
        let segments = path.split(separator: "/").map(String.init)
        let controllerProfiles = ["RC2", "RCPRO2", "RCPRO1", "ENTERPRISE2", "AUTEL"]
        if let first = segments.first, controllerProfiles.contains(first.uppercased()) {
            let designator = segments.dropFirst().joined(separator: "/")
            return designator.isEmpty ? path : designator
        }
        return path
    }

    private func submitForAnomalyAnalysis(pixelBuffer: CVPixelBuffer, itemTime: CMTime) {
        guard anomalyMode != .off else {
            anomalyCount = 0
            anomalyBoxes = []
            anomalyHotOverlay = nil
            anomalyThermallySuspended = false
            return
        }
        switch ProcessInfo.processInfo.thermalState {
        case .serious, .critical:
            if !anomalyThermallySuspended {
                anomalyThermallySuspended = true
                anomalyCount = 0
                anomalyBoxes = []
                anomalyHotOverlay = nil
                AppleLog.warning("Anomaly", "Analysis suspended due to \(ProcessInfo.processInfo.thermalState) thermal state")
            }
            return
        case .nominal, .fair:
            if anomalyThermallySuspended {
                anomalyThermallySuspended = false
                AppleLog.info("Anomaly", "Analysis resumed after thermal state recovered")
            }
        @unknown default:
            return
        }
        let timestampSeconds = CMTimeGetSeconds(itemTime)
        let accepted = anomalyProcessor.submit(
            pixelBuffer: pixelBuffer,
            timestampMicroseconds: Int64(timestampSeconds * 1_000_000)
        ) { [weak self] result in
            guard let self else { return }
            self.analyzedFrameCount += 1
            self.anomalyCount = result.annotationCount
            self.anomalyBoxes = result.boxes
            self.anomalyHotOverlay = result.hotOverlay
            if self.anomalyConfiguration.troubleshootingDebug {
                let summary = result.boxes.map {
                    String(
                        format: "algo=%d l=%.3f t=%.3f r=%.3f b=%.3f weight=%.2f rgb=%d,%d,%d crosshair=%d",
                        $0.algorithm,
                        $0.left,
                        $0.top,
                        $0.right,
                        $0.bottom,
                        $0.weight,
                        $0.red,
                        $0.green,
                        $0.blue,
                        $0.drawsCrosshair ? 1 : 0
                    )
                }.joined(separator: " | ")
                AppleLog.info(
                    "Anomaly",
                    "frame result designator=\(self.streamDesignator) frame=\(result.frameOrdinal) raw=\(result.rawBoxCount) stable=\(result.stableBoxCount) annotations=\(result.annotationCount) \(summary)"
                )
            }
        }
        if !accepted {
            droppedAnalysisFrameCount += 1
        }
    }
}
