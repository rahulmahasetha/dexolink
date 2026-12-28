import Foundation
import CoreMediaIO
import CoreMedia
import CoreVideo
import CoreGraphics
import CoreText
import IOSurface

let kFrameWidth = 1280
let kFrameHeight = 720
let kFrameRate: Int32 = 30
let kDeviceUID = "com.dexolink.camera.virtual"
let kDeviceName = "DexoLink Camera"
let kSourceStreamUID = "com.dexolink.camera.source"
let kSinkStreamUID = "com.dexolink.camera.sink"

final class DexoProviderSource: NSObject, CMIOExtensionProviderSource {
    private(set) var provider: CMIOExtensionProvider!
    private var deviceSource: DexoDeviceSource!

    init(clientQueue: DispatchQueue?) {
        super.init()
        provider = CMIOExtensionProvider(source: self, clientQueue: clientQueue)
        deviceSource = DexoDeviceSource(localizedName: kDeviceName)
        try? provider.addDevice(deviceSource.device)
    }

    func connect(to client: CMIOExtensionClient) throws {}
    func disconnect(from client: CMIOExtensionClient) {}

    var availableProperties: Set<CMIOExtensionProperty> {
        [.providerManufacturer]
    }

    func providerProperties(forProperties properties: Set<CMIOExtensionProperty>) throws -> CMIOExtensionProviderProperties {
        let props = CMIOExtensionProviderProperties(dictionary: [:])
        if properties.contains(.providerManufacturer) {
            props.manufacturer = "DexoLink"
        }
        return props
    }

    func setProviderProperties(_ providerProperties: CMIOExtensionProviderProperties) throws {}
}

final class DexoDeviceSource: NSObject, CMIOExtensionDeviceSource {
    private(set) var device: CMIOExtensionDevice!
    private var sourceStream: DexoSourceStream!
    private var sinkStream: DexoSinkStream!
    private var bufferPool: CVPixelBufferPool!
    private var formatDescription: CMFormatDescription!
    private var timer: DispatchSourceTimer?
    private let timerQueue = DispatchQueue(label: "com.dexolink.camera.timer", qos: .userInteractive)
    private var frameCount: UInt64 = 0
    private var streamingClients = 0
    private var sinkClients = 0
    private let lock = NSLock()
    private var latestSinkBuffer: CMSampleBuffer?
    private var lastSinkFrameAt = Date.distantPast

    init(localizedName: String) {
        super.init()
        let deviceID = UUID()
        device = CMIOExtensionDevice(localizedName: localizedName, deviceID: deviceID, legacyDeviceID: kDeviceUID, source: self)

        let dims = CMVideoDimensions(width: Int32(kFrameWidth), height: Int32(kFrameHeight))
        CMVideoFormatDescriptionCreate(allocator: kCFAllocatorDefault, codecType: kCVPixelFormatType_32BGRA, width: dims.width, height: dims.height, extensions: nil, formatDescriptionOut: &formatDescription)
        let attrs: [String: Any] = [
            kCVPixelBufferWidthKey as String: kFrameWidth,
            kCVPixelBufferHeightKey as String: kFrameHeight,
            kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA,
            kCVPixelBufferIOSurfacePropertiesKey as String: [:]
        ]
        CVPixelBufferPoolCreate(kCFAllocatorDefault, nil, attrs as CFDictionary, &bufferPool)

        let format = CMIOExtensionStreamFormat(formatDescription: formatDescription, maxFrameDuration: CMTime(value: 1, timescale: kFrameRate), minFrameDuration: CMTime(value: 1, timescale: kFrameRate), validFrameDurations: nil)
        sourceStream = DexoSourceStream(localizedName: "DexoLink Camera Stream", streamID: UUID(), streamFormat: format, device: self)
        sinkStream = DexoSinkStream(localizedName: "DexoLink Camera Sink", streamID: UUID(), streamFormat: format, device: self)
        try? device.addStream(sourceStream.stream)
        try? device.addStream(sinkStream.stream)
    }

    var availableProperties: Set<CMIOExtensionProperty> {
        [.deviceTransportType, .deviceModel]
    }

    func deviceProperties(forProperties properties: Set<CMIOExtensionProperty>) throws -> CMIOExtensionDeviceProperties {
        let props = CMIOExtensionDeviceProperties(dictionary: [:])
        if properties.contains(.deviceTransportType) {
            props.transportType = 0x76697274
        }
        if properties.contains(.deviceModel) {
            props.model = "DexoLink Virtual Camera"
        }
        return props
    }

    func setDeviceProperties(_ deviceProperties: CMIOExtensionDeviceProperties) throws {}

    func startStreaming() {
        lock.lock()
        streamingClients += 1
        let shouldStart = streamingClients == 1
        lock.unlock()
        guard shouldStart else { return }
        let t = DispatchSource.makeTimerSource(flags: .strict, queue: timerQueue)
        t.schedule(deadline: .now(), repeating: 1.0 / Double(kFrameRate), leeway: .milliseconds(1))
        t.setEventHandler { [weak self] in self?.tick() }
        t.resume()
        timer = t
    }

    func stopStreaming() {
        lock.lock()
        streamingClients = max(0, streamingClients - 1)
        let shouldStop = streamingClients == 0
        lock.unlock()
        if shouldStop {
            timer?.cancel()
            timer = nil
        }
    }

    func startSink(client: CMIOExtensionClient) {
        lock.lock()
        sinkClients += 1
        lock.unlock()
        consumeSink(client: client)
    }

    func stopSink() {
        lock.lock()
        sinkClients = max(0, sinkClients - 1)
        lock.unlock()
    }

    private func consumeSink(client: CMIOExtensionClient) {
        sinkStream.stream.consumeSampleBuffer(from: client) { [weak self] buffer, _, _, _, error in
            guard let self = self else { return }
            if let buffer = buffer, error == nil {
                self.lock.lock()
                self.latestSinkBuffer = buffer
                self.lastSinkFrameAt = Date()
                self.lock.unlock()
            }
            self.lock.lock()
            let keepGoing = self.sinkClients > 0
            self.lock.unlock()
            if keepGoing { self.consumeSink(client: client) }
        }
    }

    private func tick() {
        frameCount += 1
        let now = CMClockGetTime(CMClockGetHostTimeClock())
        lock.lock()
        let sinkBuffer = Date().timeIntervalSince(lastSinkFrameAt) < 2 ? latestSinkBuffer : nil
        lock.unlock()

        if let sample = sinkBuffer, let image = CMSampleBufferGetImageBuffer(sample) {
            var timing = CMSampleTimingInfo(duration: CMTime(value: 1, timescale: kFrameRate), presentationTimeStamp: now, decodeTimeStamp: .invalid)
            var out: CMSampleBuffer?
            if CMSampleBufferCreateReadyWithImageBuffer(allocator: kCFAllocatorDefault, imageBuffer: image, formatDescription: formatDescription, sampleTiming: &timing, sampleBufferOut: &out) == noErr, let s = out {
                sourceStream.stream.send(s, discontinuity: [], hostTimeInNanoseconds: UInt64(now.seconds * 1_000_000_000))
            }
            return
        }

        var pixelBuffer: CVPixelBuffer?
        CVPixelBufferPoolCreatePixelBuffer(kCFAllocatorDefault, bufferPool, &pixelBuffer)
        guard let buffer = pixelBuffer else { return }
        CVPixelBufferLockBaseAddress(buffer, [])
        if let base = CVPixelBufferGetBaseAddress(buffer) {
            drawStandby(into: base, stride: CVPixelBufferGetBytesPerRow(buffer), frame: frameCount)
        }
        CVPixelBufferUnlockBaseAddress(buffer, [])
        var timing = CMSampleTimingInfo(duration: CMTime(value: 1, timescale: kFrameRate), presentationTimeStamp: now, decodeTimeStamp: .invalid)
        var sample: CMSampleBuffer?
        if CMSampleBufferCreateReadyWithImageBuffer(allocator: kCFAllocatorDefault, imageBuffer: buffer, formatDescription: formatDescription, sampleTiming: &timing, sampleBufferOut: &sample) == noErr, let s = sample {
            sourceStream.stream.send(s, discontinuity: [], hostTimeInNanoseconds: UInt64(now.seconds * 1_000_000_000))
        }
    }

    private func drawStandby(into base: UnsafeMutableRawPointer, stride: Int, frame: UInt64) {
        let space = CGColorSpaceCreateDeviceRGB()
        guard let ctx = CGContext(data: base, width: kFrameWidth, height: kFrameHeight, bitsPerComponent: 8, bytesPerRow: stride, space: space, bitmapInfo: CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.premultipliedFirst.rawValue) else { return }
        let colors = [CGColor(red: 0.06, green: 0.08, blue: 0.12, alpha: 1), CGColor(red: 0.12, green: 0.15, blue: 0.22, alpha: 1)] as CFArray
        if let gradient = CGGradient(colorsSpace: space, colors: colors, locations: nil) {
            ctx.drawLinearGradient(gradient, start: .zero, end: CGPoint(x: 0, y: kFrameHeight), options: [])
        }
        let pulse = 0.5 + 0.5 * sin(Double(frame) * 0.1)
        ctx.setStrokeColor(CGColor(red: 0, green: 0.4 + 0.3 * pulse, blue: 1, alpha: 0.8))
        ctx.setLineWidth(4)
        ctx.strokeEllipse(in: CGRect(x: Double(kFrameWidth) / 2 - 60, y: Double(kFrameHeight) / 2 + 20, width: 120, height: 120))
        ctx.setFillColor(CGColor(red: 0, green: 0.5, blue: 1, alpha: 0.9))
        ctx.fillEllipse(in: CGRect(x: Double(kFrameWidth) / 2 - 24, y: Double(kFrameHeight) / 2 + 56, width: 48, height: 48))
        drawText("DexoLink Camera", size: 34, at: CGPoint(x: Double(kFrameWidth) / 2 - 140, y: Double(kFrameHeight) / 2 - 40), in: ctx, white: 1)
        drawText("Open DexoLink and start Camera Sharing from your phone", size: 18, at: CGPoint(x: Double(kFrameWidth) / 2 - 240, y: Double(kFrameHeight) / 2 - 75), in: ctx, white: 0.75)
    }

    private func drawText(_ text: String, size: CGFloat, at point: CGPoint, in ctx: CGContext, white: CGFloat) {
        let font = CTFontCreateWithName("HelveticaNeue-Medium" as CFString, size, nil)
        let attrs: [NSAttributedString.Key: Any] = [
            NSAttributedString.Key(kCTFontAttributeName as String): font,
            NSAttributedString.Key(kCTForegroundColorAttributeName as String): CGColor(gray: white, alpha: 1)
        ]
        let line = CTLineCreateWithAttributedString(NSAttributedString(string: text, attributes: attrs))
        ctx.textPosition = point
        CTLineDraw(line, ctx)
    }
}

final class DexoSourceStream: NSObject, CMIOExtensionStreamSource {
    private(set) var stream: CMIOExtensionStream!
    private let format: CMIOExtensionStreamFormat
    private unowned let device: DexoDeviceSource

    init(localizedName: String, streamID: UUID, streamFormat: CMIOExtensionStreamFormat, device: DexoDeviceSource) {
        self.format = streamFormat
        self.device = device
        super.init()
        stream = CMIOExtensionStream(localizedName: localizedName, streamID: streamID, direction: .source, clockType: .hostTime, source: self)
    }

    var formats: [CMIOExtensionStreamFormat] { [format] }
    var activeFormatIndex: Int = 0

    var availableProperties: Set<CMIOExtensionProperty> {
        [.streamActiveFormatIndex, .streamFrameDuration]
    }

    func streamProperties(forProperties properties: Set<CMIOExtensionProperty>) throws -> CMIOExtensionStreamProperties {
        let props = CMIOExtensionStreamProperties(dictionary: [:])
        if properties.contains(.streamActiveFormatIndex) { props.activeFormatIndex = 0 }
        if properties.contains(.streamFrameDuration) { props.frameDuration = CMTime(value: 1, timescale: kFrameRate) }
        return props
    }

    func setStreamProperties(_ streamProperties: CMIOExtensionStreamProperties) throws {}

    func authorizedToStartStream(for client: CMIOExtensionClient) -> Bool { true }

    func startStream() throws { device.startStreaming() }
    func stopStream() throws { device.stopStreaming() }
}

final class DexoSinkStream: NSObject, CMIOExtensionStreamSource {
    private(set) var stream: CMIOExtensionStream!
    private let format: CMIOExtensionStreamFormat
    private unowned let device: DexoDeviceSource
    private var client: CMIOExtensionClient?

    init(localizedName: String, streamID: UUID, streamFormat: CMIOExtensionStreamFormat, device: DexoDeviceSource) {
        self.format = streamFormat
        self.device = device
        super.init()
        stream = CMIOExtensionStream(localizedName: localizedName, streamID: streamID, direction: .sink, clockType: .hostTime, source: self)
    }

    var formats: [CMIOExtensionStreamFormat] { [format] }
    var activeFormatIndex: Int = 0

    var availableProperties: Set<CMIOExtensionProperty> {
        [.streamActiveFormatIndex, .streamFrameDuration, .streamSinkBufferQueueSize, .streamSinkBuffersRequiredForStartup, .streamSinkBufferUnderrunCount, .streamSinkEndOfData]
    }

    func streamProperties(forProperties properties: Set<CMIOExtensionProperty>) throws -> CMIOExtensionStreamProperties {
        let props = CMIOExtensionStreamProperties(dictionary: [:])
        if properties.contains(.streamActiveFormatIndex) { props.activeFormatIndex = 0 }
        if properties.contains(.streamFrameDuration) { props.frameDuration = CMTime(value: 1, timescale: kFrameRate) }
        if properties.contains(.streamSinkBufferQueueSize) { props.sinkBufferQueueSize = 8 }
        if properties.contains(.streamSinkBuffersRequiredForStartup) { props.sinkBuffersRequiredForStartup = 1 }
        if properties.contains(.streamSinkBufferUnderrunCount) { props.sinkBufferUnderrunCount = 0 }
        if properties.contains(.streamSinkEndOfData) { props.sinkEndOfData = 0 }
        return props
    }

    func setStreamProperties(_ streamProperties: CMIOExtensionStreamProperties) throws {}

    func authorizedToStartStream(for client: CMIOExtensionClient) -> Bool {
        self.client = client
        return true
    }

    func startStream() throws {
        guard let client = client else { return }
        device.startSink(client: client)
    }

    func stopStream() throws {
        device.stopSink()
        client = nil
    }
}
