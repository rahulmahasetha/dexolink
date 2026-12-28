import Foundation
#if os(macOS)
import AppKit
import CoreMedia
import ScreenCaptureKit

public enum ScreenCaptureFailure: Error, LocalizedError {
    case permissionDenied
    case noDisplay
    case other(String)

    public var errorDescription: String? {
        switch self {
        case .permissionDenied: return "Screen Recording is turned off for DexoLink on this Mac. Turn it on in System Settings > Privacy & Security > Screen & System Audio Recording."
        case .noDisplay: return "No display is available to share."
        case .other(let msg): return msg
        }
    }
}

/// Captures the main display with ScreenCaptureKit at native pixel resolution
/// (capped by what the viewer asked for) and encodes it to H.264.
public final class ScreenCaptureStreamer: NSObject, SCStreamOutput, SCStreamDelegate {
    public var onFrame: ((EncodedFrame) -> Void)?
    public var onStopped: ((String?) -> Void)?

    private var stream: SCStream?
    private var encoder: H264Encoder?
    private let queue = DispatchQueue(label: "com.dexolink.screencapture", qos: .userInteractive)
    private var running = false

    public private(set) var targetSize = FrameSize(width: 0, height: 0)
    public var isRunning: Bool { running }

    public func start(maxEdge: Int, fps: Int = 30, completion: @escaping (Error?) -> Void) {
        let rate = max(15, min(fps, 60))
        Task {
            do {
                let content: SCShareableContent
                do {
                    content = try await SCShareableContent.excludingDesktopWindows(false, onScreenWindowsOnly: true)
                } catch {
                    completion(Self.isPermissionError(error) ? ScreenCaptureFailure.permissionDenied : error)
                    return
                }
                guard let display = content.displays.first(where: { $0.displayID == CGMainDisplayID() }) ?? content.displays.first else {
                    completion(ScreenCaptureFailure.noDisplay)
                    return
                }
                let native = Self.nativePixelSize(of: display)
                let size = ScreenDisplayHelper.calculateProportionalTargetSize(sourceWidth: native.width, sourceHeight: native.height, maxEdge: min(maxEdge, 3840))
                self.targetSize = size

                let encoder = try H264Encoder(width: size.width, height: size.height, fps: rate)
                encoder.onFrame = { [weak self] frame in self?.onFrame?(frame) }
                self.encoder = encoder

                let config = SCStreamConfiguration()
                config.width = size.width
                config.height = size.height
                config.minimumFrameInterval = CMTime(value: 1, timescale: CMTimeScale(rate))
                config.queueDepth = 4
                config.showsCursor = true
                config.pixelFormat = kCVPixelFormatType_32BGRA
                config.scalesToFit = true
                config.capturesAudio = false

                let filter = SCContentFilter(display: display, excludingWindows: [])
                let stream = SCStream(filter: filter, configuration: config, delegate: self)
                try stream.addStreamOutput(self, type: .screen, sampleHandlerQueue: self.queue)
                try await stream.startCapture()
                self.stream = stream
                self.running = true
                completion(nil)
            } catch {
                completion(Self.isPermissionError(error) ? ScreenCaptureFailure.permissionDenied : error)
            }
        }
    }

    public func stop() {
        running = false
        let s = stream
        stream = nil
        Task { try? await s?.stopCapture() }
        encoder?.invalidate()
        encoder = nil
    }

    public func requestKeyframe() {
        encoder?.requestKeyframe()
    }

    static func nativePixelSize(of display: SCDisplay) -> (width: Int, height: Int) {
        if let mode = CGDisplayCopyDisplayMode(display.displayID), mode.pixelWidth > 0 {
            return (mode.pixelWidth, mode.pixelHeight)
        }
        return (display.width, display.height)
    }

    static func isPermissionError(_ error: Error) -> Bool {
        let ns = error as NSError
        if ns.domain == SCStreamErrorDomain && ns.code == SCStreamError.userDeclined.rawValue { return true }
        return ns.domain == "com.apple.ScreenCaptureKit.SCStreamErrorDomain" && ns.code == -3801
    }

    public func stream(_ stream: SCStream, didOutputSampleBuffer sampleBuffer: CMSampleBuffer, of type: SCStreamOutputType) {
        guard type == .screen, running, sampleBuffer.isValid,
              let attachments = CMSampleBufferGetSampleAttachmentsArray(sampleBuffer, createIfNecessary: false) as? [[SCStreamFrameInfo: Any]],
              let statusRaw = attachments.first?[.status] as? Int,
              let status = SCFrameStatus(rawValue: statusRaw), status == .complete,
              let pixelBuffer = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }
        encoder?.encode(pixelBuffer, pts: CMSampleBufferGetPresentationTimeStamp(sampleBuffer))
    }

    public func stream(_ stream: SCStream, didStopWithError error: Error) {
        running = false
        DispatchQueue.main.async { [weak self] in self?.onStopped?(error.localizedDescription) }
    }
}
#endif
