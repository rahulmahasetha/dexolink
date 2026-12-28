import SwiftUI
import AppKit
import Carbon.HIToolbox
import Core

public class ScreenStreamViewModel: ObservableObject {
    @Published public var currentImage: NSImage? = nil
    @Published public var deviceName: String = "Remote Device"
    @Published public var resolutionText: String = ""
    @Published public var fps: Int = 0
    @Published public var isLive: Bool = false
    @Published public var streamId: String = ""
    @Published public var isH264: Bool = false
    @Published public var videoSize: CGSize = .zero
    @Published public var hudVisible: Bool = true
    @Published public var statusText: String? = nil
    public let h264Feed = H264Feed()

    private var frameCount = 0
    private var lastFpsTime = Date()
    private var hideHudWork: DispatchWorkItem?

    public var onStopRequested: (() -> Void)?
    public var onToggleFullScreen: (() -> Void)?
    /// eventType, x, y, button, key, modifiers, dx, dy, text
    public var onInput: ((String, Double, Double, Int, String?, Int, Double, Double, String?) -> Void)?

    public init() {}

    public func reset(streamId: String, deviceName: String) {
        self.streamId = streamId
        self.deviceName = deviceName
        currentImage = nil
        isH264 = false
        isLive = false
        fps = 0
        videoSize = .zero
        statusText = nil
        h264Feed.reset()
        showHud()
    }

    public func updateH264(data: Data, keyframe: Bool, width: Int, height: Int) {
        if !isH264 { isH264 = true }
        noteFrame(width: width, height: height)
        h264Feed.push(data: data, keyframe: keyframe)
    }

    public func updateFrame(_ image: NSImage, width: Int, height: Int) {
        currentImage = image
        noteFrame(width: width, height: height)
    }

    private func noteFrame(width: Int, height: Int) {
        let size = CGSize(width: width, height: height)
        if videoSize != size {
            videoSize = size
            resolutionText = "\(width) × \(height)"
        }
        if !isLive { isLive = true; scheduleHudHide() }
        frameCount += 1
        let now = Date()
        let elapsed = now.timeIntervalSince(lastFpsTime)
        if elapsed >= 1.0 {
            fps = Int(Double(frameCount) / elapsed)
            frameCount = 0
            lastFpsTime = now
        }
    }

    public func showHud() {
        if !hudVisible { withAnimation(.easeOut(duration: 0.15)) { hudVisible = true } }
        scheduleHudHide()
    }

    private func scheduleHudHide() {
        hideHudWork?.cancel()
        let work = DispatchWorkItem { [weak self] in
            guard let self = self, self.isLive else { return }
            withAnimation(.easeIn(duration: 0.3)) { self.hudVisible = false }
        }
        hideHudWork = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 2.5, execute: work)
    }

    /// Where the video actually sits inside a view of `bounds`, after aspect-fit.
    public func videoRect(in bounds: CGRect) -> CGRect {
        guard videoSize.width > 0, videoSize.height > 0, bounds.width > 0, bounds.height > 0 else { return bounds }
        let scale = min(bounds.width / videoSize.width, bounds.height / videoSize.height)
        let w = videoSize.width * scale
        let h = videoSize.height * scale
        return CGRect(x: bounds.midX - w / 2, y: bounds.midY - h / 2, width: w, height: h)
    }
}

/// Transparent layer over the video that turns Mac mouse, trackpad and keyboard input
/// into touch, scroll and key events for the phone.
final class RemoteInputView: NSView {
    weak var model: ScreenStreamViewModel?
    private var tracking: NSTrackingArea?

    override var acceptsFirstResponder: Bool { true }
    override func acceptsFirstMouse(for event: NSEvent?) -> Bool { true }

    override func updateTrackingAreas() {
        super.updateTrackingAreas()
        if let t = tracking { removeTrackingArea(t) }
        let t = NSTrackingArea(rect: bounds, options: [.mouseMoved, .activeAlways, .inVisibleRect], owner: self, userInfo: nil)
        addTrackingArea(t)
        tracking = t
    }

    override func viewDidMoveToWindow() {
        super.viewDidMoveToWindow()
        window?.makeFirstResponder(self)
    }

    private func normalized(_ event: NSEvent) -> (Double, Double)? {
        guard let model = model else { return nil }
        let p = convert(event.locationInWindow, from: nil)
        let rect = model.videoRect(in: bounds)
        guard rect.width > 0, rect.height > 0 else { return nil }
        let x = (p.x - rect.minX) / rect.width
        let y = 1 - (p.y - rect.minY) / rect.height
        return (min(max(Double(x), 0), 1), min(max(Double(y), 0), 1))
    }

    private func send(_ type: String, _ event: NSEvent?, button: Int = 0, key: String? = nil, dx: Double = 0, dy: Double = 0, text: String? = nil) {
        var x = 0.0, y = 0.0
        if let event = event, let n = normalized(event) { x = n.0; y = n.1 }
        model?.onInput?(type, x, y, button, key, modifierBits(NSEvent.modifierFlags), dx, dy, text)
    }

    override func mouseMoved(with event: NSEvent) {
        let p = convert(event.locationInWindow, from: nil)
        if p.y > bounds.height - 60 { model?.showHud() }
    }

    override func mouseDown(with event: NSEvent) {
        window?.makeFirstResponder(self)
        send("mouse_down", event)
    }

    override func mouseDragged(with event: NSEvent) { send("mouse_move", event) }
    override func mouseUp(with event: NSEvent) { send("mouse_up", event) }
    override func rightMouseDown(with event: NSEvent) { send("key_press", event, key: "back") }
    override func otherMouseDown(with event: NSEvent) { send("key_press", event, key: "home") }

    override func scrollWheel(with event: NSEvent) {
        var dx = Double(event.scrollingDeltaX)
        var dy = Double(event.scrollingDeltaY)
        if !event.hasPreciseScrollingDeltas { dx *= 40; dy *= 40 }
        guard abs(dx) + abs(dy) > 0.5 else { return }
        send("scroll", event, dx: dx, dy: dy)
    }

    override func keyDown(with event: NSEvent) {
        let flags = event.modifierFlags
        if flags.contains(.command), let chars = event.charactersIgnoringModifiers?.lowercased() {
            if chars == "v" {
                if let text = NSPasteboard.general.string(forType: .string) { send("text", nil, text: text) }
                return
            }
            if chars == "f" && flags.contains(.control) {
                model?.onToggleFullScreen?()
                return
            }
            super.keyDown(with: event)
            return
        }
        if let name = Self.specialKey(event.keyCode) {
            send("key_press", nil, key: name)
            return
        }
        if let chars = event.characters, !chars.isEmpty, !flags.contains(.control) {
            send("text", nil, text: chars)
        }
    }

    private func modifierBits(_ flags: NSEvent.ModifierFlags) -> Int {
        var bits = 0
        if flags.contains(.shift) { bits |= KeystrokeTyper.modShift }
        if flags.contains(.control) { bits |= KeystrokeTyper.modControl }
        if flags.contains(.option) { bits |= KeystrokeTyper.modOption }
        if flags.contains(.command) { bits |= KeystrokeTyper.modCommand }
        return bits
    }

    static func specialKey(_ code: UInt16) -> String? {
        switch Int(code) {
        case kVK_Return, kVK_ANSI_KeypadEnter: return "return"
        case kVK_Delete: return "backspace"
        case kVK_ForwardDelete: return "delete"
        case kVK_Escape: return "back"
        case kVK_Tab: return "tab"
        case kVK_LeftArrow: return "left"
        case kVK_RightArrow: return "right"
        case kVK_UpArrow: return "up"
        case kVK_DownArrow: return "down"
        case kVK_Home: return "home"
        case kVK_F3: return "recents"
        default: return nil
        }
    }
}

struct RemoteInputLayer: NSViewRepresentable {
    let model: ScreenStreamViewModel

    func makeNSView(context: Context) -> RemoteInputView {
        let v = RemoteInputView()
        v.model = model
        return v
    }

    func updateNSView(_ nsView: RemoteInputView, context: Context) { nsView.model = model }
}

public struct ScreenStreamView: View {
    @ObservedObject var viewModel: ScreenStreamViewModel

    public var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()

            if viewModel.isH264 {
                H264DisplayView(feed: viewModel.h264Feed).ignoresSafeArea()
            } else if let image = viewModel.currentImage {
                Image(nsImage: image)
                    .resizable()
                    .interpolation(.high)
                    .aspectRatio(contentMode: .fit)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .ignoresSafeArea()
            }

            RemoteInputLayer(model: viewModel).ignoresSafeArea()

            if !viewModel.isLive {
                VStack(spacing: 12) {
                    if let status = viewModel.statusText {
                        Image(systemName: "exclamationmark.triangle.fill").font(.system(size: 26)).foregroundColor(.orange)
                        Text(status).font(.callout).foregroundColor(.white.opacity(0.85)).multilineTextAlignment(.center).frame(maxWidth: 420)
                    } else {
                        ProgressView().controlSize(.large)
                        Text("Connecting to \(viewModel.deviceName)…").font(.headline).foregroundColor(.white.opacity(0.85))
                    }
                }
                .allowsHitTesting(false)
            }

            VStack {
                if viewModel.hudVisible {
                    hud.transition(.move(edge: .top).combined(with: .opacity))
                }
                Spacer()
            }
        }
        .frame(minWidth: 320, minHeight: 360)
    }

    private var hud: some View {
        HStack(spacing: 10) {
            Circle().fill(viewModel.isLive ? Color.green : Color.gray).frame(width: 7, height: 7)
            Text(viewModel.deviceName).font(.system(size: 12, weight: .semibold)).foregroundColor(.white).lineLimit(1)
            if viewModel.isLive {
                Text("\(viewModel.resolutionText) · \(viewModel.fps) fps")
                    .font(.system(size: 11, design: .monospaced)).foregroundColor(.white.opacity(0.6)).lineLimit(1)
            }
            Spacer(minLength: 8)
            hudButton("chevron.backward", "Back (Esc or right-click)") { viewModel.onInput?("key_press", 0, 0, 0, "back", 0, 0, 0, nil) }
            hudButton("circle", "Home (middle-click)") { viewModel.onInput?("key_press", 0, 0, 0, "home", 0, 0, 0, nil) }
            hudButton("square.on.square", "Recent apps (F3)") { viewModel.onInput?("key_press", 0, 0, 0, "recents", 0, 0, 0, nil) }
            hudButton("arrow.up.left.and.arrow.down.right", "Full screen (⌃⌘F)") { viewModel.onToggleFullScreen?() }
            hudButton("xmark", "End session") { viewModel.onStopRequested?() }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 8)
        .background(Capsule().fill(Color.black.opacity(0.55)))
        .padding(.top, 10)
        .padding(.horizontal, 12)
    }

    private func hudButton(_ symbol: String, _ help: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: symbol).font(.system(size: 12, weight: .semibold)).foregroundColor(.white).frame(width: 26, height: 22)
        }
        .buttonStyle(.plain)
        .help(help)
    }
}

public class ScreenStreamWindowController: NSWindowController, NSWindowDelegate {
    public static let shared = ScreenStreamWindowController()

    public let viewModel = ScreenStreamViewModel()
    public var onClose: (() -> Void)?
    private var fittedSize: CGSize = .zero

    private init() {
        let window = NSWindow(
            contentRect: NSRect(x: 0, y: 0, width: 480, height: 900),
            styleMask: [.titled, .closable, .miniaturizable, .resizable, .fullSizeContentView],
            backing: .buffered,
            defer: false
        )
        window.titleVisibility = .hidden
        window.titlebarAppearsTransparent = true
        window.backgroundColor = .black
        window.isReleasedWhenClosed = false
        window.collectionBehavior = [.fullScreenPrimary]
        window.center()

        super.init(window: window)
        window.delegate = self
        window.contentView = NSHostingView(rootView: ScreenStreamView(viewModel: viewModel))

        viewModel.onStopRequested = { [weak self] in self?.close() }
        viewModel.onToggleFullScreen = { [weak self] in self?.window?.toggleFullScreen(nil) }
    }

    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    public func showStream(streamId: String, deviceName: String) {
        if viewModel.streamId != streamId { viewModel.reset(streamId: streamId, deviceName: deviceName) }
        window?.title = deviceName
        window?.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
    }

    public func showError(_ text: String) {
        viewModel.isLive = false
        viewModel.statusText = text
    }

    public func updateFrame(_ image: NSImage, width: Int, height: Int) {
        viewModel.updateFrame(image, width: width, height: height)
        fitWindow(to: CGSize(width: width, height: height))
    }

    public func updateH264Frame(_ data: Data, keyframe: Bool, width: Int, height: Int) {
        viewModel.updateH264(data: data, keyframe: keyframe, width: width, height: height)
        fitWindow(to: CGSize(width: width, height: height))
    }

    /// Sizes the window to the phone's aspect ratio once, so there are no black bars.
    private func fitWindow(to size: CGSize) {
        guard size != fittedSize, size.width > 0, size.height > 0, let window = window,
              !window.styleMask.contains(.fullScreen), let screen = window.screen ?? NSScreen.main else { return }
        fittedSize = size
        window.contentAspectRatio = size
        let visible = screen.visibleFrame
        let scale = min(visible.width * 0.9 / size.width, visible.height * 0.9 / size.height, 1.0)
        let content = NSRect(x: 0, y: 0, width: (size.width * scale).rounded(), height: (size.height * scale).rounded())
        var frame = window.frameRect(forContentRect: content)
        frame.origin = NSPoint(x: visible.midX - frame.width / 2, y: visible.midY - frame.height / 2)
        window.setFrame(frame, display: true, animate: true)
    }

    public override func close() {
        if window?.styleMask.contains(.fullScreen) == true { window?.toggleFullScreen(nil) }
        super.close()
    }

    public func windowWillClose(_ notification: Notification) {
        fittedSize = .zero
        onClose?()
        viewModel.streamId = ""
    }
}
