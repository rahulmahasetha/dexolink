import Foundation
#if os(macOS)
import CoreMedia
import VideoToolbox

public struct EncodedFrame {
    public let data: Data
    public let keyframe: Bool
    public let width: Int
    public let height: Int
}

/// Low-latency hardware H.264 encoder that emits Annex-B frames, with SPS/PPS in front
/// of every keyframe so a decoder can join at any keyframe.
public final class H264Encoder {
    public let width: Int
    public let height: Int
    public var onFrame: ((EncodedFrame) -> Void)?

    private var session: VTCompressionSession?
    private let queue = DispatchQueue(label: "com.dexolink.h264encode", qos: .userInteractive)
    private let fps: Int
    private var forceKeyframe = true

    public init(width: Int, height: Int, fps: Int) throws {
        self.width = width
        self.height = height
        self.fps = fps
        var created: VTCompressionSession?
        let spec: [CFString: Any] = [kVTVideoEncoderSpecification_EnableLowLatencyRateControl: true]
        var status = VTCompressionSessionCreate(allocator: nil, width: Int32(width), height: Int32(height),
                                                codecType: kCMVideoCodecType_H264, encoderSpecification: spec as CFDictionary,
                                                imageBufferAttributes: nil, compressedDataAllocator: nil,
                                                outputCallback: nil, refcon: nil, compressionSessionOut: &created)
        if status != noErr {
            status = VTCompressionSessionCreate(allocator: nil, width: Int32(width), height: Int32(height),
                                                codecType: kCMVideoCodecType_H264, encoderSpecification: nil,
                                                imageBufferAttributes: nil, compressedDataAllocator: nil,
                                                outputCallback: nil, refcon: nil, compressionSessionOut: &created)
        }
        guard status == noErr, let s = created else {
            throw NSError(domain: "DexoLink", code: Int(status), userInfo: [NSLocalizedDescriptionKey: "H.264 encoder unavailable"])
        }
        let bitrate = Self.bitrate(width: width, height: height, fps: fps)
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_RealTime, value: kCFBooleanTrue)
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_ProfileLevel, value: kVTProfileLevel_H264_High_AutoLevel)
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_AllowFrameReordering, value: kCFBooleanFalse)
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_AverageBitRate, value: bitrate as CFNumber)
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_ExpectedFrameRate, value: fps as CFNumber)
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_MaxKeyFrameInterval, value: (fps * 2) as CFNumber)
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_MaxKeyFrameIntervalDuration, value: 2 as CFNumber)
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_DataRateLimits, value: [bitrate / 8 * 2, 1] as CFArray)
        VTCompressionSessionPrepareToEncodeFrames(s)
        session = s
    }

    deinit { invalidate() }

    /// Roughly 0.12 bits per pixel per frame: crisp text without saturating 5 GHz Wi-Fi.
    public static func bitrate(width: Int, height: Int, fps: Int) -> Int {
        let raw = Double(width * height * fps) * 0.12
        return Int(min(max(raw, 4_000_000), 30_000_000))
    }

    public func requestKeyframe() {
        queue.async { self.forceKeyframe = true }
    }

    public func encode(_ pixelBuffer: CVPixelBuffer, pts: CMTime) {
        queue.async { [weak self] in
            guard let self = self, let session = self.session else { return }
            var props: [CFString: Any] = [:]
            if self.forceKeyframe {
                props[kVTEncodeFrameOptionKey_ForceKeyFrame] = kCFBooleanTrue
                self.forceKeyframe = false
            }
            VTCompressionSessionEncodeFrame(session, imageBuffer: pixelBuffer, presentationTimeStamp: pts,
                                            duration: CMTime(value: 1, timescale: CMTimeScale(self.fps)),
                                            frameProperties: props as CFDictionary, infoFlagsOut: nil) { [weak self] status, _, sample in
                guard status == noErr, let sample = sample, let self = self else { return }
                if let frame = Self.annexB(from: sample, width: self.width, height: self.height) {
                    self.onFrame?(frame)
                }
            }
        }
    }

    public func invalidate() {
        queue.sync {
            if let s = session {
                VTCompressionSessionCompleteFrames(s, untilPresentationTimeStamp: .invalid)
                VTCompressionSessionInvalidate(s)
                session = nil
            }
        }
    }

    static func annexB(from sample: CMSampleBuffer, width: Int, height: Int) -> EncodedFrame? {
        guard let dataBuffer = CMSampleBufferGetDataBuffer(sample) else { return nil }
        var keyframe = true
        if let attachments = CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: false) as? [[CFString: Any]],
           let notSync = attachments.first?[kCMSampleAttachmentKey_NotSync] as? Bool {
            keyframe = !notSync
        }
        var out = Data()
        let startCode = Data([0, 0, 0, 1])
        if keyframe, let desc = CMSampleBufferGetFormatDescription(sample) {
            var count = 0
            CMVideoFormatDescriptionGetH264ParameterSetAtIndex(desc, parameterSetIndex: 0, parameterSetPointerOut: nil,
                                                               parameterSetSizeOut: nil, parameterSetCountOut: &count, nalUnitHeaderLengthOut: nil)
            for i in 0..<count {
                var ptr: UnsafePointer<UInt8>?
                var size = 0
                if CMVideoFormatDescriptionGetH264ParameterSetAtIndex(desc, parameterSetIndex: i, parameterSetPointerOut: &ptr,
                                                                      parameterSetSizeOut: &size, parameterSetCountOut: nil,
                                                                      nalUnitHeaderLengthOut: nil) == noErr, let p = ptr {
                    out.append(startCode)
                    out.append(p, count: size)
                }
            }
        }
        var length = 0
        var pointer: UnsafeMutablePointer<Int8>?
        guard CMBlockBufferGetDataPointer(dataBuffer, atOffset: 0, lengthAtOffsetOut: nil, totalLengthOut: &length, dataPointerOut: &pointer) == noErr,
              let base = pointer else { return nil }
        var offset = 0
        while offset + 4 <= length {
            let nalLength = Int(UInt32(bigEndian: UnsafeRawPointer(base + offset).loadUnaligned(as: UInt32.self)))
            offset += 4
            guard nalLength > 0, offset + nalLength <= length else { break }
            out.append(startCode)
            out.append(UnsafeRawPointer(base + offset).assumingMemoryBound(to: UInt8.self), count: nalLength)
            offset += nalLength
        }
        return out.isEmpty ? nil : EncodedFrame(data: out, keyframe: keyframe, width: width, height: height)
    }
}
#endif
