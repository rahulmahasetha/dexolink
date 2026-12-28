import SwiftUI
import AppKit
import AVFoundation
import Core

public final class H264PlayerView: NSView {
    let displayLayer = AVSampleBufferDisplayLayer()
    private let assembler = H264FrameAssembler()
    private var awaitingKeyframe = true

    public override init(frame frameRect: NSRect) {
        super.init(frame: frameRect)
        wantsLayer = true
        layer = CALayer()
        layer?.backgroundColor = NSColor.black.cgColor
        displayLayer.videoGravity = .resizeAspect
        displayLayer.backgroundColor = NSColor.black.cgColor
        layer?.addSublayer(displayLayer)
    }

    public required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    public override func layout() {
        super.layout()
        displayLayer.frame = bounds
    }

    public func reset() {
        assembler.reset()
        awaitingKeyframe = true
        displayLayer.flush()
    }

    public func enqueue(data: Data, keyframe: Bool) {
        if awaitingKeyframe && !keyframe { return }
        awaitingKeyframe = false
        if displayLayer.status == .failed {
            displayLayer.flush()
            assembler.reset()
            awaitingKeyframe = true
            return
        }
        guard let sample = assembler.sampleBuffer(fromAnnexB: data, keyframe: keyframe) else { return }
        if displayLayer.isReadyForMoreMediaData {
            displayLayer.enqueue(sample)
        }
    }
}

struct H264DisplayView: NSViewRepresentable {
    @ObservedObject var feed: H264Feed

    func makeNSView(context: Context) -> H264PlayerView {
        let view = H264PlayerView(frame: .zero)
        feed.attach(view)
        return view
    }

    func updateNSView(_ nsView: H264PlayerView, context: Context) {}
}

public final class H264Feed: ObservableObject {
    private weak var view: H264PlayerView?

    public init() {}
    @Published public var frameCount = 0

    public func attach(_ v: H264PlayerView) {
        view = v
        v.reset()
    }

    public func push(data: Data, keyframe: Bool) {
        view?.enqueue(data: data, keyframe: keyframe)
    }

    public func reset() {
        view?.reset()
    }
}
