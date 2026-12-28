import Foundation
import CoreGraphics
import AppKit
import AVFoundation
import CoreMedia
import ScreenCaptureKit
import Networking
import Utilities

public enum StreamType: String {
    case camera = "camera"
    case screen = "screen"
    case desktopMode = "desktop_mode"
}

/// Tracks which privacy prompts DexoLink has already shown so a new phone connection
/// never brings them back. macOS only asks again if the user revokes access.
public enum CapturePermissions {
    private static let screenGrantedKey = "dexolink_screen_capture_confirmed"
    private static var askedScreenThisLaunch = false
    private static var askedAccessibilityThisLaunch = false

    public static var screenRecordingConfirmed: Bool {
        get { UserDefaults.standard.bool(forKey: screenGrantedKey) }
        set { UserDefaults.standard.set(newValue, forKey: screenGrantedKey) }
    }

    public static var hasScreenRecording: Bool {
        CGPreflightScreenCaptureAccess() || screenRecordingConfirmed
    }

    public static var hasAccessibility: Bool { AXIsProcessTrusted() }

    /// Called only from an explicit user action (a settings toggle or button).
    public static func requestScreenRecording() {
        if CGPreflightScreenCaptureAccess() { return }
        if askedScreenThisLaunch {
            openPrivacyPane("Privacy_ScreenCapture")
            return
        }
        askedScreenThisLaunch = true
        CGRequestScreenCaptureAccess()
    }

    /// Shows the system Accessibility prompt at most once per launch.
    @discardableResult
    public static func requestAccessibility(userInitiated: Bool) -> Bool {
        if AXIsProcessTrusted() { return true }
        if askedAccessibilityThisLaunch {
            if userInitiated { openPrivacyPane("Privacy_Accessibility") }
            return false
        }
        askedAccessibilityThisLaunch = true
        let options: NSDictionary = [kAXTrustedCheckOptionPrompt.takeUnretainedValue() as String: true]
        return AXIsProcessTrustedWithOptions(options)
    }

    public static func openPrivacyPane(_ anchor: String) {
        if let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?\(anchor)") {
            NSWorkspace.shared.open(url)
        }
    }
}

public class StreamManager: NSObject, AVCaptureVideoDataOutputSampleBufferDelegate {
    public static let shared = StreamManager()

    public var isCameraSharingEnabled: Bool {
        didSet {
            UserDefaults.standard.set(isCameraSharingEnabled, forKey: "dexolink_camera_sharing_enabled")
            if !isCameraSharingEnabled {
                stopStreamType(.camera)
                stopCameraSession()
            }
        }
    }

    public var isScreenSharingEnabled: Bool {
        didSet {
            UserDefaults.standard.set(isScreenSharingEnabled, forKey: "dexolink_screen_sharing_enabled")
            if !isScreenSharingEnabled { stopStreamType(.screen); stopStreamType(.desktopMode) }
        }
    }

    public var isDesktopModeEnabled: Bool {
        didSet {
            UserDefaults.standard.set(isDesktopModeEnabled, forKey: "dexolink_desktop_mode_enabled")
            if !isDesktopModeEnabled { stopStreamType(.desktopMode) }
        }
    }

    private final class Outbound {
        let type: StreamType
        let peer: PeerConnection?
        var timer: Timer?
        var sequence: Int64 = 0
        var inflight = 0
        var waitingForKeyframe = false
        let lock = NSLock()

        init(type: StreamType, peer: PeerConnection?) {
            self.type = type
            self.peer = peer
        }
    }

    private let tableLock = NSLock()
    private var outbound: [String: Outbound] = [:]
    private var inboundTypes: [String: StreamType] = [:]
    private weak var connectionManager: ConnectionManager?

    private var screenStreamer: ScreenCaptureStreamer?
    private var latestScreenJpeg: CapturedFrameData?

    private var captureSession: AVCaptureSession?
    private var videoOutput: AVCaptureVideoDataOutput?
    private var latestCameraJpeg: Data?
    private let cameraQueue = DispatchQueue(label: "com.dexolink.camera.capture", qos: .userInteractive)
    private let ciContext = CIContext()

    private var mouseButtonsDown: Set<Int> = []
    private var inputBlockedReported = false
    private var inputDisabledReported = false

    public var onRemoteFrameReceived: ((_ streamId: String, _ image: NSImage, _ width: Int, _ height: Int) -> Void)?
    public var onRemoteCameraFrameReceived: ((_ streamId: String, _ image: NSImage, _ width: Int, _ height: Int) -> Void)?
    public var onRemoteScreenFrameReceived: ((_ streamId: String, _ image: NSImage, _ width: Int, _ height: Int) -> Void)?
    public var onRemoteH264FrameReceived: ((_ streamId: String, _ data: Data, _ keyframe: Bool, _ width: Int, _ height: Int) -> Void)?
    public var onRemoteStreamStarted: ((_ streamId: String, _ streamType: String) -> Void)?
    public var onRemoteStreamStopped: ((_ streamId: String) -> Void)?
    /// A stream this Mac was sending could not start or ended on its own.
    public var onOutboundFailed: ((_ streamId: String, _ peer: PeerConnection?, _ reason: String) -> Void)?
    /// Remote input arrived but macOS has not granted Accessibility yet.
    public var onInputBlocked: ((_ peer: PeerConnection?) -> Void)?
    /// Remote input arrived while Desktop Mode, the switch that allows control, is off.
    public var onInputDisabled: ((_ peer: PeerConnection?) -> Void)?

    public override init() {
        self.isCameraSharingEnabled = UserDefaults.standard.bool(forKey: "dexolink_camera_sharing_enabled")
        self.isScreenSharingEnabled = UserDefaults.standard.bool(forKey: "dexolink_screen_sharing_enabled")
        self.isDesktopModeEnabled = UserDefaults.standard.bool(forKey: "dexolink_desktop_mode_enabled")
        super.init()
    }

    public func setConnectionManager(_ cm: ConnectionManager) {
        self.connectionManager = cm
    }

    public var hasActiveOutboundScreen: Bool {
        tableLock.lock(); defer { tableLock.unlock() }
        return outbound.values.contains { $0.type != .camera }
    }

    // MARK: - Permissions (explicit user actions only)

    @discardableResult
    public func checkCameraPermission(completion: ((Bool) -> Void)? = nil) -> Bool {
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized:
            completion?(true)
            return true
        case .notDetermined:
            AVCaptureDevice.requestAccess(for: .video) { granted in DispatchQueue.main.async { completion?(granted) } }
            return false
        default:
            DispatchQueue.main.async {
                CapturePermissions.openPrivacyPane("Privacy_Camera")
                completion?(false)
            }
            return false
        }
    }

    public func hasScreenCaptureAccess() -> Bool { CapturePermissions.hasScreenRecording }

    @discardableResult
    public func checkScreenCapturePermission() -> Bool {
        if CapturePermissions.hasScreenRecording { return true }
        CapturePermissions.requestScreenRecording()
        return CGPreflightScreenCaptureAccess()
    }

    @discardableResult
    public func checkAccessibilityPermission() -> Bool {
        CapturePermissions.requestAccessibility(userInitiated: true)
    }

    // MARK: - Mac camera

    private func startCameraSessionIfNeeded() {
        if let session = captureSession {
            if !session.isRunning { cameraQueue.async { session.startRunning() } }
            return
        }
        cameraQueue.async { [weak self] in
            guard let self = self else { return }
            let session = AVCaptureSession()
            session.sessionPreset = .hd1280x720
            guard let device = AVCaptureDevice.default(for: .video),
                  let input = try? AVCaptureDeviceInput(device: device), session.canAddInput(input) else { return }
            session.addInput(input)
            let output = AVCaptureVideoDataOutput()
            output.alwaysDiscardsLateVideoFrames = true
            output.videoSettings = [kCVPixelBufferPixelFormatTypeKey as String: Int(kCVPixelFormatType_32BGRA)]
            output.setSampleBufferDelegate(self, queue: self.cameraQueue)
            if session.canAddOutput(output) { session.addOutput(output) }
            session.startRunning()
            self.captureSession = session
            self.videoOutput = output
        }
    }

    private func stopCameraSession() {
        cameraQueue.async { [weak self] in
            self?.captureSession?.stopRunning()
            self?.captureSession = nil
            self?.videoOutput = nil
            self?.latestCameraJpeg = nil
        }
    }

    public func captureOutput(_ output: AVCaptureOutput, didOutput sampleBuffer: CMSampleBuffer, from connection: AVCaptureConnection) {
        guard let imageBuffer = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }
        let ciImage = CIImage(cvPixelBuffer: imageBuffer)
        if let cgImage = ciContext.createCGImage(ciImage, from: ciImage.extent) {
            latestCameraJpeg = NSBitmapImageRep(cgImage: cgImage).representation(using: .jpeg, properties: [.compressionFactor: NSNumber(value: 0.6)])
        }
    }

    // MARK: - Inbound streams (phone to Mac)

    public func registerActiveStream(streamId: String, type: StreamType) {
        tableLock.lock(); inboundTypes[streamId] = type; tableLock.unlock()
    }

    public func getStreamType(streamId: String) -> StreamType? {
        tableLock.lock(); defer { tableLock.unlock() }
        return inboundTypes[streamId] ?? outbound[streamId]?.type
    }

    public func handleIncomingFrame(streamId: String, codec: String, width: Int, height: Int, keyframe: Bool, bytes: Data) {
        let type = getStreamType(streamId: streamId)
        if codec == "h264" {
            DispatchQueue.main.async { [weak self] in
                self?.onRemoteH264FrameReceived?(streamId, bytes, keyframe, width, height)
            }
            return
        }
        guard let image = NSImage(data: bytes) else { return }
        DispatchQueue.main.async { [weak self] in
            self?.onRemoteFrameReceived?(streamId, image, width, height)
            if type == .screen || type == .desktopMode {
                self?.onRemoteScreenFrameReceived?(streamId, image, width, height)
            } else {
                self?.onRemoteCameraFrameReceived?(streamId, image, width, height)
            }
        }
    }

    public func handleIncomingStreamFrame(streamId: String, sequence: Int64, format: String, width: Int, height: Int, data: String) {
        guard let bytes = Data(base64Encoded: data, options: .ignoreUnknownCharacters) else { return }
        handleIncomingFrame(streamId: streamId, codec: format, width: width, height: height, keyframe: true, bytes: bytes)
    }

    // MARK: - Stream requests

    public func handleIncomingStreamRequest(streamId: String, streamType: String, options: [String: String]?, from peer: PeerConnection?) -> ProtocolMessage? {
        guard let type = StreamType(rawValue: streamType) else {
            return .streamResponse(streamId: streamId, streamType: streamType, accepted: false, reason: "Unsupported stream type")
        }
        switch options?["action"] {
        case "request_keyframe":
            screenStreamer?.requestKeyframe()
            return nil
        case "switch_camera":
            return nil
        default:
            break
        }

        let remoteSendsFeed = options?["direction"] == "outgoing" && options?["action"] != "request_stream"
        switch type {
        case .camera:
            guard isCameraSharingEnabled else {
                return .streamResponse(streamId: streamId, streamType: streamType, accepted: false, reason: "Camera Sharing is turned off on the Mac")
            }
            if remoteSendsFeed {
                registerActiveStream(streamId: streamId, type: type)
                DispatchQueue.main.async { [weak self] in self?.onRemoteStreamStarted?(streamId, streamType) }
                return .streamResponse(streamId: streamId, streamType: streamType, accepted: true, reason: nil)
            }
            checkCameraPermission()
            startCameraSessionIfNeeded()
        case .screen, .desktopMode:
            guard isScreenSharingEnabled || isDesktopModeEnabled else {
                return .streamResponse(streamId: streamId, streamType: streamType, accepted: false,
                                       reason: "Screen Sharing is turned off on the Mac. Turn it on in DexoLink Settings > Advanced.")
            }
            if remoteSendsFeed {
                registerActiveStream(streamId: streamId, type: type)
                DispatchQueue.main.async { [weak self] in self?.onRemoteStreamStarted?(streamId, streamType) }
                return .streamResponse(streamId: streamId, streamType: streamType, accepted: true, reason: nil)
            }
        }

        let wantsH264 = type != .camera && (peer?.supports(PeerCaps.h264) ?? false) && options?["codec"]?.lowercased() != "jpeg"
        let maxEdge = Int(options?["maxEdge"] ?? "") ?? 1920
        let fps = Int(options?["fps"] ?? "") ?? 30
        startOutbound(streamId: streamId, type: type, peer: peer, h264: wantsH264, maxEdge: maxEdge, fps: fps)
        return .streamResponse(streamId: streamId, streamType: streamType, accepted: true, reason: nil)
    }

    private func startOutbound(streamId: String, type: StreamType, peer: PeerConnection?, h264: Bool, maxEdge: Int, fps: Int) {
        stopStream(streamId: streamId, notifyViewer: false)
        let entry = Outbound(type: type, peer: peer)
        tableLock.lock(); outbound[streamId] = entry; tableLock.unlock()

        if type == .camera || !h264 {
            entry.timer = Timer.scheduledTimer(withTimeInterval: 1.0 / Double(min(fps, 20)), repeats: true) { [weak self] t in
                guard let self = self, self.outboundEntry(streamId) != nil else { t.invalidate(); return }
                let frame = self.captureCurrentFrame(for: type)
                guard !frame.jpeg.isEmpty else { return }
                self.deliver(streamId: streamId, entry: entry, codec: "jpeg", width: frame.width, height: frame.height, keyframe: true, bytes: frame.jpeg)
            }
            if type != .camera { startScreenJpegLoop(streamId: streamId, maxEdge: maxEdge) }
            return
        }

        let streamer = ScreenCaptureStreamer()
        streamer.onFrame = { [weak self] frame in
            self?.deliver(streamId: streamId, entry: entry, codec: "h264", width: frame.width, height: frame.height, keyframe: frame.keyframe, bytes: frame.data)
        }
        streamer.onStopped = { [weak self] reason in
            self?.failOutbound(streamId: streamId, reason: reason ?? "Screen capture stopped")
        }
        screenStreamer?.stop()
        screenStreamer = streamer
        streamer.start(maxEdge: maxEdge, fps: fps) { [weak self] error in
            DispatchQueue.main.async {
                guard let self = self, self.outboundEntry(streamId) != nil else { return }
                if let error = error {
                    if case ScreenCaptureFailure.permissionDenied = error {
                        CapturePermissions.screenRecordingConfirmed = false
                    }
                    print("[Screen] Capture failed: \(error.localizedDescription)")
                    self.failOutbound(streamId: streamId, reason: error.localizedDescription)
                } else {
                    CapturePermissions.screenRecordingConfirmed = true
                }
            }
        }
    }

    private func outboundEntry(_ streamId: String) -> Outbound? {
        tableLock.lock(); defer { tableLock.unlock() }
        return outbound[streamId]
    }

    private func failOutbound(streamId: String, reason: String) {
        let peer = outboundEntry(streamId)?.peer
        stopStream(streamId: streamId, notifyViewer: false)
        onOutboundFailed?(streamId, peer, reason)
    }

    /// Sends one frame unless the link is backed up. When frames pile up we skip ahead
    /// to the next keyframe, so the viewer stays live instead of drifting seconds behind.
    private func deliver(streamId: String, entry: Outbound, codec: String, width: Int, height: Int, keyframe: Bool, bytes: Data) {
        guard let cm = connectionManager, let peer = entry.peer ?? cm.primary else { return }
        entry.lock.lock()
        if entry.waitingForKeyframe && !keyframe {
            entry.lock.unlock()
            return
        }
        if entry.inflight >= 3 {
            let alreadyWaiting = entry.waitingForKeyframe
            entry.waitingForKeyframe = true
            entry.lock.unlock()
            if !alreadyWaiting { screenStreamer?.requestKeyframe() }
            return
        }
        entry.waitingForKeyframe = false
        entry.inflight += 1
        entry.sequence += 1
        let sequence = entry.sequence
        entry.lock.unlock()

        let message = ProtocolMessage.streamFrameBinary(streamId: streamId, sequence: sequence, codec: codec, width: width, height: height, keyframe: keyframe, bytes: bytes)
        cm.send(message: message, to: peer) { _ in
            entry.lock.lock()
            entry.inflight -= 1
            entry.lock.unlock()
        }
    }

    private func startScreenJpegLoop(streamId: String, maxEdge: Int) {
        Task { [weak self] in
            while let self = self, self.outboundEntry(streamId) != nil {
                if let frame = await self.captureScreenshot(maxEdge: maxEdge) {
                    self.latestScreenJpeg = frame
                }
                try? await Task.sleep(nanoseconds: 66_000_000)
            }
        }
    }

    private func captureScreenshot(maxEdge: Int) async -> CapturedFrameData? {
        guard #available(macOS 14.0, *) else { return nil }
        do {
            let content = try await SCShareableContent.excludingDesktopWindows(false, onScreenWindowsOnly: true)
            guard let display = content.displays.first(where: { $0.displayID == CGMainDisplayID() }) ?? content.displays.first else { return nil }
            let size = ScreenDisplayHelper.calculateProportionalTargetSize(sourceWidth: display.width, sourceHeight: display.height, maxEdge: maxEdge)
            let config = SCStreamConfiguration()
            config.width = size.width
            config.height = size.height
            config.showsCursor = true
            let cgImage = try await SCScreenshotManager.captureImage(contentFilter: SCContentFilter(display: display, excludingWindows: []), configuration: config)
            if let jpeg = NSBitmapImageRep(cgImage: cgImage).representation(using: .jpeg, properties: [.compressionFactor: NSNumber(value: 0.65)]) {
                return CapturedFrameData(jpeg: jpeg, width: size.width, height: size.height)
            }
        } catch {
        }
        return nil
    }

    public struct CapturedFrameData {
        public let jpeg: Data
        public let width: Int
        public let height: Int
    }

    public func captureCurrentFrame(for type: StreamType) -> CapturedFrameData {
        switch type {
        case .screen, .desktopMode:
            if let cached = latestScreenJpeg { return cached }
            return banner(title: "DexoLink Screen Sharing", subtitle: "Starting display stream...")
        case .camera:
            if let jpeg = latestCameraJpeg { return CapturedFrameData(jpeg: jpeg, width: 1280, height: 720) }
            return banner(title: "DexoLink Camera", subtitle: "Starting Mac camera...")
        }
    }

    private func banner(title: String, subtitle: String) -> CapturedFrameData {
        let size = NSSize(width: 960, height: 540)
        let image = NSImage(size: size)
        image.lockFocus()
        NSColor(calibratedRed: 0.08, green: 0.11, blue: 0.18, alpha: 1).setFill()
        NSRect(origin: .zero, size: size).fill()
        let style = NSMutableParagraphStyle()
        style.alignment = .center
        (title as NSString).draw(in: NSRect(x: 20, y: 280, width: size.width - 40, height: 40), withAttributes: [.font: NSFont.boldSystemFont(ofSize: 24), .foregroundColor: NSColor.white, .paragraphStyle: style])
        (subtitle as NSString).draw(in: NSRect(x: 20, y: 240, width: size.width - 40, height: 30), withAttributes: [.font: NSFont.systemFont(ofSize: 14), .foregroundColor: NSColor(calibratedRed: 0.6, green: 0.7, blue: 0.85, alpha: 1), .paragraphStyle: style])
        image.unlockFocus()
        if let tiff = image.tiffRepresentation, let rep = NSBitmapImageRep(data: tiff),
           let jpeg = rep.representation(using: .jpeg, properties: [.compressionFactor: NSNumber(value: 0.6)]) {
            return CapturedFrameData(jpeg: jpeg, width: Int(size.width), height: Int(size.height))
        }
        return CapturedFrameData(jpeg: Data(), width: Int(size.width), height: Int(size.height))
    }

    // MARK: - Remote control of this Mac

    /// Applies input from a phone, but only for a screen session that phone itself opened.
    public func handleDesktopInput(streamId: String, eventType: String, x: Double, y: Double, button: Int, key: String?,
                                   modifiers: Int, dx: Double, dy: Double, text: String?, from peer: PeerConnection?) {
        guard let entry = outboundEntry(streamId), entry.type != .camera else { return }
        if let owner = entry.peer, let sender = peer, owner !== sender { return }
        // Screen Sharing only lets the phone look; controlling this Mac needs Desktop Mode.
        guard isDesktopModeEnabled else {
            if !inputDisabledReported {
                inputDisabledReported = true
                onInputDisabled?(peer)
            }
            return
        }
        inputDisabledReported = false
        guard AXIsProcessTrusted() else {
            CapturePermissions.requestAccessibility(userInitiated: false)
            if !inputBlockedReported {
                inputBlockedReported = true
                onInputBlocked?(peer)
            }
            return
        }
        inputBlockedReported = false

        let bounds = CGDisplayBounds(CGMainDisplayID())
        let point = CGPoint(x: bounds.origin.x + bounds.width * CGFloat(min(max(x, 0), 1)),
                            y: bounds.origin.y + bounds.height * CGFloat(min(max(y, 0), 1)))
        let flags = KeystrokeTyper.cgFlags(modifiers)

        switch eventType {
        case "mouse_move":
            let type: CGEventType = mouseButtonsDown.contains(0) ? .leftMouseDragged
                : (mouseButtonsDown.contains(1) ? .rightMouseDragged : (mouseButtonsDown.contains(2) ? .otherMouseDragged : .mouseMoved))
            let dragButton: CGMouseButton = mouseButtonsDown.contains(1) ? .right : (mouseButtonsDown.contains(2) ? .center : .left)
            post(CGEvent(mouseEventSource: nil, mouseType: type, mouseCursorPosition: point, mouseButton: dragButton), flags: flags)
        case "mouse_down":
            mouseButtonsDown.insert(button)
            post(CGEvent(mouseEventSource: nil, mouseType: downType(button), mouseCursorPosition: point, mouseButton: cgButton(button)), flags: flags)
        case "mouse_up":
            mouseButtonsDown.remove(button)
            post(CGEvent(mouseEventSource: nil, mouseType: upType(button), mouseCursorPosition: point, mouseButton: cgButton(button)), flags: flags)
        case "click", "double_click":
            let clicks = eventType == "double_click" ? 2 : 1
            post(CGEvent(mouseEventSource: nil, mouseType: .mouseMoved, mouseCursorPosition: point, mouseButton: .left), flags: [])
            for i in 1...clicks {
                let down = CGEvent(mouseEventSource: nil, mouseType: downType(button), mouseCursorPosition: point, mouseButton: cgButton(button))
                down?.setIntegerValueField(.mouseEventClickState, value: Int64(i))
                post(down, flags: flags)
                let up = CGEvent(mouseEventSource: nil, mouseType: upType(button), mouseCursorPosition: point, mouseButton: cgButton(button))
                up?.setIntegerValueField(.mouseEventClickState, value: Int64(i))
                post(up, flags: flags)
            }
        case "click2":
            // Second tap of a double-click: same point, click count 2.
            for type in [downType(button), upType(button)] {
                let e = CGEvent(mouseEventSource: nil, mouseType: type, mouseCursorPosition: point, mouseButton: cgButton(button))
                e?.setIntegerValueField(.mouseEventClickState, value: 2)
                post(e, flags: flags)
            }
        case "scroll":
            let vertical = Int32(dy.rounded())
            let horizontal = Int32(dx.rounded())
            guard vertical != 0 || horizontal != 0 else { return }
            post(CGEvent(scrollWheelEvent2Source: nil, units: .pixel, wheelCount: 2, wheel1: vertical, wheel2: horizontal, wheel3: 0), flags: flags)
        case "text", "text_input", "write":
            if let t = text ?? key, !t.isEmpty { KeystrokeTyper.type(t) }
        case "key_press":
            if let name = key { _ = KeystrokeTyper.pressKey(named: name, modifiers: modifiers) }
        case "key_down", "key_up":
            if let name = key, let code = KeystrokeTyper.keyCode(for: name) ?? KeystrokeTyper.keyCode(forCharacter: name) {
                KeystrokeTyper.keyEvent(code: code, modifiers: modifiers, down: eventType == "key_down")
            }
        default:
            break
        }
    }

    private func post(_ event: CGEvent?, flags: CGEventFlags) {
        guard let event = event else { return }
        if !flags.isEmpty { event.flags = flags }
        event.post(tap: .cghidEventTap)
    }

    private func cgButton(_ b: Int) -> CGMouseButton { b == 1 ? .right : (b == 2 ? .center : .left) }
    private func downType(_ b: Int) -> CGEventType { b == 1 ? .rightMouseDown : (b == 2 ? .otherMouseDown : .leftMouseDown) }
    private func upType(_ b: Int) -> CGEventType { b == 1 ? .rightMouseUp : (b == 2 ? .otherMouseUp : .leftMouseUp) }

    // MARK: - Stop

    public func stopStream(streamId: String, notifyViewer: Bool = true) {
        tableLock.lock()
        let entry = outbound.removeValue(forKey: streamId)
        inboundTypes.removeValue(forKey: streamId)
        let screenStillUsed = outbound.values.contains { $0.type != .camera }
        let cameraStillUsed = outbound.values.contains { $0.type == .camera }
        tableLock.unlock()

        if let entry = entry {
            entry.timer?.invalidate()
            if entry.type != .camera, !screenStillUsed {
                screenStreamer?.stop()
                screenStreamer = nil
                latestScreenJpeg = nil
                releaseHeldInput()
            }
            if entry.type == .camera, !cameraStillUsed { stopCameraSession() }
        }
        if notifyViewer {
            DispatchQueue.main.async { [weak self] in self?.onRemoteStreamStopped?(streamId) }
        }
    }

    /// Lets go of any mouse button a disconnected phone was still holding down.
    private func releaseHeldInput() {
        guard AXIsProcessTrusted() else { mouseButtonsDown.removeAll(); return }
        let location = CGEvent(source: nil)?.location ?? .zero
        for button in mouseButtonsDown {
            CGEvent(mouseEventSource: nil, mouseType: upType(button), mouseCursorPosition: location, mouseButton: cgButton(button))?.post(tap: .cghidEventTap)
        }
        mouseButtonsDown.removeAll()
    }

    public func stopStreamType(_ type: StreamType) {
        tableLock.lock()
        let ids = outbound.filter { $0.value.type == type }.map { $0.key } + inboundTypes.filter { $0.value == type }.map { $0.key }
        tableLock.unlock()
        for id in ids { stopStream(streamId: id) }
    }

    public func stopStreams(for peer: PeerConnection) {
        tableLock.lock()
        let ids = outbound.filter { $0.value.peer === peer }.map { $0.key }
        tableLock.unlock()
        for id in ids { stopStream(streamId: id) }
    }

    public func stopAllStreams() {
        tableLock.lock()
        let ids = Array(outbound.keys) + Array(inboundTypes.keys)
        tableLock.unlock()
        for id in ids { stopStream(streamId: id, notifyViewer: false) }
        stopCameraSession()
    }
}
