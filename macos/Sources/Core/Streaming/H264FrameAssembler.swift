import Foundation
#if os(macOS)
import CoreMedia
import AVFoundation

public final class H264FrameAssembler {
    private var formatDescription: CMVideoFormatDescription?
    private var sps: Data?
    private var pps: Data?
    private var frameCount: Int64 = 0

    public init() {}

    public func reset() {
        formatDescription = nil
        sps = nil
        pps = nil
        frameCount = 0
    }

    public var hasFormat: Bool { formatDescription != nil }

    public func sampleBuffer(fromAnnexB data: Data, keyframe: Bool) -> CMSampleBuffer? {
        let nals = Self.splitNalUnits(data)
        var slices: [Data] = []
        for nal in nals {
            guard let first = nal.first else { continue }
            switch first & 0x1F {
            case 7: sps = nal
            case 8: pps = nal
            case 9, 6: continue
            default: slices.append(nal)
            }
        }
        if keyframe || formatDescription == nil, let s = sps, let p = pps {
            updateFormat(sps: s, pps: p)
        }
        guard let format = formatDescription, !slices.isEmpty else { return nil }

        var avcc = Data()
        for slice in slices {
            var len = UInt32(slice.count).bigEndian
            avcc.append(Data(bytes: &len, count: 4))
            avcc.append(slice)
        }
        var blockBuffer: CMBlockBuffer?
        let count = avcc.count
        guard CMBlockBufferCreateWithMemoryBlock(allocator: kCFAllocatorDefault, memoryBlock: nil, blockLength: count, blockAllocator: kCFAllocatorDefault, customBlockSource: nil, offsetToData: 0, dataLength: count, flags: 0, blockBufferOut: &blockBuffer) == noErr, let block = blockBuffer else { return nil }
        avcc.withUnsafeBytes { ptr in
            _ = CMBlockBufferReplaceDataBytes(with: ptr.baseAddress!, blockBuffer: block, offsetIntoDestination: 0, dataLength: count)
        }
        frameCount += 1
        var timing = CMSampleTimingInfo(duration: CMTime(value: 1, timescale: 30), presentationTimeStamp: CMTime(value: frameCount, timescale: 30), decodeTimeStamp: .invalid)
        var sample: CMSampleBuffer?
        var sampleSize = count
        guard CMSampleBufferCreateReady(allocator: kCFAllocatorDefault, dataBuffer: block, formatDescription: format, sampleCount: 1, sampleTimingEntryCount: 1, sampleTimingArray: &timing, sampleSizeEntryCount: 1, sampleSizeArray: &sampleSize, sampleBufferOut: &sample) == noErr, let s = sample else { return nil }
        if let attachments = CMSampleBufferGetSampleAttachmentsArray(s, createIfNecessary: true) as? [CFMutableDictionary], let dict = attachments.first {
            CFDictionarySetValue(dict, Unmanaged.passUnretained(kCMSampleAttachmentKey_DisplayImmediately).toOpaque(), Unmanaged.passUnretained(kCFBooleanTrue).toOpaque())
        }
        return s
    }

    private func updateFormat(sps: Data, pps: Data) {
        sps.withUnsafeBytes { spsPtr in
            pps.withUnsafeBytes { ppsPtr in
                let sets: [UnsafePointer<UInt8>] = [spsPtr.baseAddress!.assumingMemoryBound(to: UInt8.self), ppsPtr.baseAddress!.assumingMemoryBound(to: UInt8.self)]
                let sizes = [sps.count, pps.count]
                var desc: CMVideoFormatDescription?
                sets.withUnsafeBufferPointer { setPtr in
                    sizes.withUnsafeBufferPointer { sizePtr in
                        let status = CMVideoFormatDescriptionCreateFromH264ParameterSets(allocator: kCFAllocatorDefault, parameterSetCount: 2, parameterSetPointers: setPtr.baseAddress!, parameterSetSizes: sizePtr.baseAddress!, nalUnitHeaderLength: 4, formatDescriptionOut: &desc)
                        if status == noErr { formatDescription = desc }
                    }
                }
            }
        }
    }

    public static func splitNalUnits(_ data: Data) -> [Data] {
        var units: [Data] = []
        let bytes = [UInt8](data)
        let n = bytes.count
        var i = 0
        var start = -1
        while i + 2 < n {
            if bytes[i] == 0 && bytes[i + 1] == 0 && (bytes[i + 2] == 1 || (bytes[i + 2] == 0 && i + 3 < n && bytes[i + 3] == 1)) {
                let scLen = bytes[i + 2] == 1 ? 3 : 4
                if start >= 0 { units.append(Data(bytes[start..<i])) }
                start = i + scLen
                i += scLen
            } else {
                i += 1
            }
        }
        if start >= 0 && start < n { units.append(Data(bytes[start..<n])) }
        return units
    }
}
#endif
