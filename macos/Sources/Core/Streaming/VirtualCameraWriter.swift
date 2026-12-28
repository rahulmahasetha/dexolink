import Foundation
#if os(macOS)
import AppKit
import CoreGraphics
import CoreVideo
import CoreMedia
import CoreMediaIO
import SystemExtensions
import AVFoundation

public let DEXOLINK_CAMERA_SHM_NAME = "/dexolink_camera_shm"
public let DEXOLINK_CAMERA_MAGIC: UInt32 = 0x4445584F
public let DEXOLINK_CAM_MAX_WIDTH: Int = 1920
public let DEXOLINK_CAM_MAX_HEIGHT: Int = 1080
public let DEXOLINK_CAM_MAX_PIXELS: Int = DEXOLINK_CAM_MAX_WIDTH * DEXOLINK_CAM_MAX_HEIGHT * 4
public let DEXOLINK_CAMERA_EXTENSION_ID = "com.dexolink.macos.camera"
public let DEXOLINK_CAMERA_DEVICE_UID = "com.dexolink.camera.virtual"
public let DEXOLINK_CAMERA_FRAME_WIDTH = 1280
public let DEXOLINK_CAMERA_FRAME_HEIGHT = 720

public struct DexoCameraShmHeader {
    public var magic: UInt32
    public var version: UInt32
    public var width: UInt32
    public var height: UInt32
    public var stride: UInt32
    public var sequenceNumber: UInt64
    public var timestampNs: UInt64
    public var isLive: UInt32
    public var dataSize: UInt32
}

public final class VirtualCameraWriter {
    public static let shared = VirtualCameraWriter()

    private let lock = NSLock()
    private let colorSpace = CGColorSpaceCreateDeviceRGB()
    private let bitmapInfo = CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.premultipliedFirst.rawValue
    private var sequence: UInt64 = 0
    private var scratch: CVPixelBuffer?

    private var shmFd: Int32 = -1
    private var shmPtr: UnsafeMutableRawPointer?
    private let shmTotalSize = MemoryLayout<DexoCameraShmHeader>.stride + DEXOLINK_CAM_MAX_PIXELS

    private var sinkDevice: CMIODeviceID = 0
    private var sinkStream: CMIOStreamID = 0
    private var sinkQueue: CMSimpleQueue?
    private var sinkStarted = false
    private var lastSinkLookup = Date.distantPast
    private var formatDescription: CMVideoFormatDescription?

    public private(set) var isDeliveringToExtension = false

    private init() {
        setupSharedMemory()
        var allow: UInt32 = 1
        var address = CMIOObjectPropertyAddress(mSelector: CMIOObjectPropertySelector(kCMIOHardwarePropertyAllowScreenCaptureDevices), mScope: CMIOObjectPropertyScope(kCMIOObjectPropertyScopeGlobal), mElement: CMIOObjectPropertyElement(kCMIOObjectPropertyElementMain))
        CMIOObjectSetPropertyData(CMIOObjectID(kCMIOObjectSystemObject), &address, 0, nil, UInt32(MemoryLayout<UInt32>.size), &allow)
    }

    deinit {
        if let ptr = shmPtr { munmap(ptr, shmTotalSize) }
        if shmFd >= 0 { close(shmFd) }
    }

    // MARK: - Public

    public func setLive(_ live: Bool) {
        lock.lock()
        defer { lock.unlock() }
        if let ptr = shmPtr {
            var header = ptr.load(as: DexoCameraShmHeader.self)
            header.isLive = live ? 1 : 0
            header.timestampNs = DispatchTime.now().uptimeNanoseconds
            ptr.storeBytes(of: header, as: DexoCameraShmHeader.self)
        }
        if !live { stopSink() }
    }

    public func writeFrame(image: NSImage, width: Int = DEXOLINK_CAMERA_FRAME_WIDTH, height: Int = DEXOLINK_CAMERA_FRAME_HEIGHT) {
        guard let cgImage = image.cgImage(forProposedRect: nil, context: nil, hints: nil) else { return }
        lock.lock()
        defer { lock.unlock() }
        sequence &+= 1
        let w = DEXOLINK_CAMERA_FRAME_WIDTH
        let h = DEXOLINK_CAMERA_FRAME_HEIGHT
        if let buffer = renderToPixelBuffer(cgImage, width: w, height: h) {
            if deliverToSink(buffer) {
                isDeliveringToExtension = true
            } else {
                isDeliveringToExtension = false
            }
            writeToSharedMemory(buffer, width: w, height: h)
        }
    }

    // MARK: - Pixel buffer rendering

    private func renderToPixelBuffer(_ cgImage: CGImage, width: Int, height: Int) -> CVPixelBuffer? {
        if scratch == nil || CVPixelBufferGetWidth(scratch!) != width || CVPixelBufferGetHeight(scratch!) != height {
            var buffer: CVPixelBuffer?
            let attrs: [CFString: Any] = [kCVPixelBufferIOSurfacePropertiesKey: [:], kCVPixelBufferCGImageCompatibilityKey: true, kCVPixelBufferCGBitmapContextCompatibilityKey: true]
            CVPixelBufferCreate(kCFAllocatorDefault, width, height, kCVPixelFormatType_32BGRA, attrs as CFDictionary, &buffer)
            scratch = buffer
        }
        guard let buffer = scratch else { return nil }
        CVPixelBufferLockBaseAddress(buffer, [])
        defer { CVPixelBufferUnlockBaseAddress(buffer, []) }
        guard let base = CVPixelBufferGetBaseAddress(buffer),
              let ctx = CGContext(data: base, width: width, height: height, bitsPerComponent: 8, bytesPerRow: CVPixelBufferGetBytesPerRow(buffer), space: colorSpace, bitmapInfo: bitmapInfo) else { return nil }
        ctx.setFillColor(CGColor(red: 0, green: 0, blue: 0, alpha: 1))
        ctx.fill(CGRect(x: 0, y: 0, width: width, height: height))
        let srcW = CGFloat(cgImage.width)
        let srcH = CGFloat(cgImage.height)
        let scale = min(CGFloat(width) / srcW, CGFloat(height) / srcH)
        let drawW = srcW * scale
        let drawH = srcH * scale
        ctx.interpolationQuality = .medium
        ctx.draw(cgImage, in: CGRect(x: (CGFloat(width) - drawW) / 2, y: (CGFloat(height) - drawH) / 2, width: drawW, height: drawH))
        return buffer
    }

    // MARK: - Camera extension sink

    private func deliverToSink(_ buffer: CVPixelBuffer) -> Bool {
        if sinkStream == 0 {
            guard Date().timeIntervalSince(lastSinkLookup) > 3 else { return false }
            lastSinkLookup = Date()
            guard findSinkStream() else { return false }
        }
        if !sinkStarted {
            var queue: Unmanaged<CMSimpleQueue>?
            let status = CMIOStreamCopyBufferQueue(sinkStream, { _, _, _ in }, nil, &queue)
            guard status == noErr, let q = queue?.takeRetainedValue() else { sinkStream = 0; return false }
            sinkQueue = q
            guard CMIODeviceStartStream(sinkDevice, sinkStream) == noErr else { sinkStream = 0; return false }
            sinkStarted = true
        }
        guard let queue = sinkQueue else { return false }
        if CMSimpleQueueGetCount(queue) >= CMSimpleQueueGetCapacity(queue) { return true }
        if formatDescription == nil {
            CMVideoFormatDescriptionCreateForImageBuffer(allocator: kCFAllocatorDefault, imageBuffer: buffer, formatDescriptionOut: &formatDescription)
        }
        guard let format = formatDescription else { return false }
        var timing = CMSampleTimingInfo(duration: CMTime(value: 1, timescale: 30), presentationTimeStamp: CMClockGetTime(CMClockGetHostTimeClock()), decodeTimeStamp: .invalid)
        var sample: CMSampleBuffer?
        guard CMSampleBufferCreateReadyWithImageBuffer(allocator: kCFAllocatorDefault, imageBuffer: buffer, formatDescription: format, sampleTiming: &timing, sampleBufferOut: &sample) == noErr, let s = sample else { return false }
        return CMSimpleQueueEnqueue(queue, element: Unmanaged.passRetained(s).toOpaque()) == noErr
    }

    private func findSinkStream() -> Bool {
        var address = CMIOObjectPropertyAddress(mSelector: CMIOObjectPropertySelector(kCMIOHardwarePropertyDevices), mScope: CMIOObjectPropertyScope(kCMIOObjectPropertyScopeGlobal), mElement: CMIOObjectPropertyElement(kCMIOObjectPropertyElementMain))
        var dataSize: UInt32 = 0
        guard CMIOObjectGetPropertyDataSize(CMIOObjectID(kCMIOObjectSystemObject), &address, 0, nil, &dataSize) == noErr else { return false }
        let count = Int(dataSize) / MemoryLayout<CMIOObjectID>.size
        var devices = [CMIOObjectID](repeating: 0, count: count)
        var used: UInt32 = 0
        guard CMIOObjectGetPropertyData(CMIOObjectID(kCMIOObjectSystemObject), &address, 0, nil, dataSize, &used, &devices) == noErr else { return false }
        for device in devices {
            guard stringProperty(device, selector: kCMIODevicePropertyDeviceUID) == DEXOLINK_CAMERA_DEVICE_UID else { continue }
            var streamsAddress = CMIOObjectPropertyAddress(mSelector: CMIOObjectPropertySelector(kCMIODevicePropertyStreams), mScope: CMIOObjectPropertyScope(kCMIODevicePropertyScopeInput), mElement: CMIOObjectPropertyElement(kCMIOObjectPropertyElementMain))
            var streamsSize: UInt32 = 0
            guard CMIOObjectGetPropertyDataSize(device, &streamsAddress, 0, nil, &streamsSize) == noErr else { continue }
            let streamCount = Int(streamsSize) / MemoryLayout<CMIOStreamID>.size
            var streams = [CMIOStreamID](repeating: 0, count: streamCount)
            guard CMIOObjectGetPropertyData(device, &streamsAddress, 0, nil, streamsSize, &used, &streams) == noErr else { continue }
            for stream in streams {
                var dirAddress = CMIOObjectPropertyAddress(mSelector: CMIOObjectPropertySelector(kCMIOStreamPropertyDirection), mScope: CMIOObjectPropertyScope(kCMIOObjectPropertyScopeGlobal), mElement: CMIOObjectPropertyElement(kCMIOObjectPropertyElementMain))
                var direction: UInt32 = 0
                var dirUsed: UInt32 = 0
                if CMIOObjectGetPropertyData(stream, &dirAddress, 0, nil, UInt32(MemoryLayout<UInt32>.size), &dirUsed, &direction) == noErr, direction == 0 {
                    sinkDevice = device
                    sinkStream = stream
                    return true
                }
            }
        }
        return false
    }

    private func stringProperty(_ object: CMIOObjectID, selector: Int) -> String? {
        var address = CMIOObjectPropertyAddress(mSelector: CMIOObjectPropertySelector(selector), mScope: CMIOObjectPropertyScope(kCMIOObjectPropertyScopeGlobal), mElement: CMIOObjectPropertyElement(kCMIOObjectPropertyElementMain))
        var size = UInt32(MemoryLayout<CFString?>.size)
        var used: UInt32 = 0
        var value: Unmanaged<CFString>?
        guard CMIOObjectGetPropertyData(object, &address, 0, nil, size, &used, &value) == noErr, let v = value else { return nil }
        return v.takeRetainedValue() as String
    }

    private func stopSink() {
        if sinkStarted {
            CMIODeviceStopStream(sinkDevice, sinkStream)
            sinkStarted = false
        }
        sinkQueue = nil
        sinkStream = 0
        sinkDevice = 0
        formatDescription = nil
        isDeliveringToExtension = false
    }

    // MARK: - Legacy DAL shared memory

    private typealias ShmOpenFn = @convention(c) (UnsafePointer<CChar>, Int32, mode_t) -> Int32

    private func setupSharedMemory() {
        guard let handle = dlopen(nil, RTLD_NOW), let sym = dlsym(handle, "shm_open") else { return }
        let fn = unsafeBitCast(sym, to: ShmOpenFn.self)
        shmFd = DEXOLINK_CAMERA_SHM_NAME.withCString { fn($0, O_CREAT | O_RDWR, 0o666) }
        guard shmFd >= 0, ftruncate(shmFd, off_t(shmTotalSize)) == 0 else { return }
        let ptr = mmap(nil, shmTotalSize, PROT_READ | PROT_WRITE, MAP_SHARED, shmFd, 0)
        guard ptr != MAP_FAILED else { return }
        shmPtr = ptr
        var header = DexoCameraShmHeader(magic: DEXOLINK_CAMERA_MAGIC, version: 1, width: 1280, height: 720, stride: 1280 * 4, sequenceNumber: 0, timestampNs: DispatchTime.now().uptimeNanoseconds, isLive: 0, dataSize: 1280 * 720 * 4)
        memcpy(ptr, &header, MemoryLayout<DexoCameraShmHeader>.stride)
    }

    private func writeToSharedMemory(_ buffer: CVPixelBuffer, width: Int, height: Int) {
        guard let ptr = shmPtr else { return }
        CVPixelBufferLockBaseAddress(buffer, .readOnly)
        defer { CVPixelBufferUnlockBaseAddress(buffer, .readOnly) }
        guard let src = CVPixelBufferGetBaseAddress(buffer) else { return }
        let srcStride = CVPixelBufferGetBytesPerRow(buffer)
        let dstStride = width * 4
        let dest = ptr.advanced(by: MemoryLayout<DexoCameraShmHeader>.stride)
        for row in 0..<height {
            memcpy(dest.advanced(by: row * dstStride), src.advanced(by: row * srcStride), dstStride)
        }
        let header = DexoCameraShmHeader(magic: DEXOLINK_CAMERA_MAGIC, version: 1, width: UInt32(width), height: UInt32(height), stride: UInt32(dstStride), sequenceNumber: sequence, timestampNs: DispatchTime.now().uptimeNanoseconds, isLive: 1, dataSize: UInt32(dstStride * height))
        ptr.storeBytes(of: header, as: DexoCameraShmHeader.self)
    }
}

public final class CameraExtensionManager: NSObject, OSSystemExtensionRequestDelegate {
    public static let shared = CameraExtensionManager()

    public enum Status: Equatable {
        case notInstalled
        case installing
        case needsApproval
        case installed
        case failed(String)
        case unavailable(String)
    }

    public private(set) var status: Status = .notInstalled
    public var onStatusChanged: ((Status) -> Void)?

    private override init() {
        super.init()
        refresh()
    }

    public var bundledExtensionURL: URL? {
        let url = Bundle.main.bundleURL.appendingPathComponent("Contents/Library/SystemExtensions/\(DEXOLINK_CAMERA_EXTENSION_ID).systemextension")
        return FileManager.default.fileExists(atPath: url.path) ? url : nil
    }

    public var isLegacyPluginInstalled: Bool {
        FileManager.default.fileExists(atPath: "/Library/CoreMediaIO/Plug-Ins/DAL/DexoLinkCamera.plugin")
    }

    public func refresh() {
        if isExtensionDeviceVisible() {
            update(.installed)
        } else if case .installing = status {
        } else if case .needsApproval = status {
        } else if bundledExtensionURL == nil {
            update(.unavailable("The camera extension is not bundled in this build"))
        } else {
            update(.notInstalled)
        }
    }

    public func install() {
        guard bundledExtensionURL != nil else {
            update(.unavailable("Camera extension missing from app bundle"))
            return
        }
        guard Bundle.main.bundleURL.path.hasPrefix("/Applications") else {
            update(.failed("Move DexoLink to the Applications folder, then install the camera again"))
            return
        }
        update(.installing)
        let request = OSSystemExtensionRequest.activationRequest(forExtensionWithIdentifier: DEXOLINK_CAMERA_EXTENSION_ID, queue: .main)
        request.delegate = self
        OSSystemExtensionManager.shared.submitRequest(request)
    }

    public func uninstall() {
        let request = OSSystemExtensionRequest.deactivationRequest(forExtensionWithIdentifier: DEXOLINK_CAMERA_EXTENSION_ID, queue: .main)
        request.delegate = self
        OSSystemExtensionManager.shared.submitRequest(request)
    }

    public func openExtensionSettings() {
        if let url = URL(string: "x-apple.systempreferences:com.apple.LoginItems-Settings.extension") {
            NSWorkspace.shared.open(url)
        }
    }

    private func update(_ s: Status) {
        status = s
        DispatchQueue.main.async { [weak self] in self?.onStatusChanged?(s) }
    }

    private func isExtensionDeviceVisible() -> Bool {
        let types: [AVCaptureDevice.DeviceType]
        if #available(macOS 14.0, *) {
            types = [.external]
        } else {
            types = [.externalUnknown]
        }
        let discovery = AVCaptureDevice.DiscoverySession(deviceTypes: types, mediaType: .video, position: .unspecified)
        return discovery.devices.contains { $0.uniqueID == DEXOLINK_CAMERA_DEVICE_UID || $0.localizedName.contains("DexoLink") }
    }

    public func request(_ request: OSSystemExtensionRequest, actionForReplacingExtension existing: OSSystemExtensionProperties, withExtension ext: OSSystemExtensionProperties) -> OSSystemExtensionRequest.ReplacementAction {
        .replace
    }

    public func requestNeedsUserApproval(_ request: OSSystemExtensionRequest) {
        update(.needsApproval)
    }

    public func request(_ request: OSSystemExtensionRequest, didFinishWithResult result: OSSystemExtensionRequest.Result) {
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) { [weak self] in
            guard let self = self else { return }
            if self.isExtensionDeviceVisible() || result == .completed {
                self.update(.installed)
            } else {
                self.update(.needsApproval)
            }
        }
    }

    public func request(_ request: OSSystemExtensionRequest, didFailWithError error: Error) {
        update(.failed(error.localizedDescription))
    }
}

#endif
