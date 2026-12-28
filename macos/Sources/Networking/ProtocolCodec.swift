import Foundation

public enum ProtocolCodecError: Error {
    case invalidLength
    case messageTooLarge
    case invalidJSON
    case insufficientData
    case unsupportedBinaryFrame
}

public class ProtocolCodec {
    public static let maxMessageSize: Int = 16 * 1024 * 1024
    public static let binaryMarker: UInt8 = 0x00
    public static let frameFileChunk: UInt8 = 1
    public static let frameStream: UInt8 = 2
    public static let codecJpeg: UInt8 = 1
    public static let codecH264: UInt8 = 2

    private let encoder = JSONEncoder()
    private let decoder = JSONDecoder()

    public init() {}

    public func encode(message: ProtocolMessage) throws -> Data {
        switch message {
        case let .fileChunkBinary(fileId, offset, bytes):
            return try encode(payload: Self.encodeFileChunk(fileId: fileId, offset: offset, bytes: bytes))
        case let .streamFrameBinary(streamId, sequence, codec, width, height, keyframe, bytes):
            return try encode(payload: Self.encodeStreamFrame(streamId: streamId, sequence: sequence, codec: codec, width: width, height: height, keyframe: keyframe, bytes: bytes))
        default:
            let jsonData = try encoder.encode(message)
            return try encode(payload: jsonData)
        }
    }

    public func encode(payload: Data) throws -> Data {
        guard payload.count <= ProtocolCodec.maxMessageSize else {
            throw ProtocolCodecError.messageTooLarge
        }
        var data = Data(capacity: 4 + payload.count)
        var bigEndianLength = UInt32(payload.count).bigEndian
        data.append(Data(bytes: &bigEndianLength, count: 4))
        data.append(payload)
        return data
    }

    public func decodePayload(from buffer: Data) throws -> (payload: Data, consumedBytes: Int)? {
        guard buffer.count >= 4 else { return nil }
        let start = buffer.startIndex
        let length = UInt32(buffer[start]) << 24 |
                     UInt32(buffer[start + 1]) << 16 |
                     UInt32(buffer[start + 2]) << 8 |
                     UInt32(buffer[start + 3])
        guard length <= ProtocolCodec.maxMessageSize else {
            throw ProtocolCodecError.messageTooLarge
        }
        let totalRequired = 4 + Int(length)
        guard buffer.count >= totalRequired else { return nil }
        let payload = buffer.subdata(in: start + 4 ..< start + totalRequired)
        return (payload, totalRequired)
    }

    public func decodeMessage(from payload: Data) throws -> ProtocolMessage {
        if let first = payload.first, first == ProtocolCodec.binaryMarker {
            return try Self.decodeBinary(payload)
        }
        return try decoder.decode(ProtocolMessage.self, from: payload)
    }

    // MARK: - Binary frames

    static func encodeFileChunk(fileId: String, offset: Int64, bytes: Data) -> Data {
        let id = Data(fileId.utf8)
        var out = Data(capacity: 12 + id.count + bytes.count)
        out.append(binaryMarker)
        out.append(frameFileChunk)
        out.append(UInt16(id.count).bigEndianBytes)
        out.append(id)
        out.append(offset.bigEndianBytes)
        out.append(bytes)
        return out
    }

    static func encodeStreamFrame(streamId: String, sequence: Int64, codec: String, width: Int, height: Int, keyframe: Bool, bytes: Data) -> Data {
        let id = Data(streamId.utf8)
        var out = Data(capacity: 22 + id.count + bytes.count)
        out.append(binaryMarker)
        out.append(frameStream)
        out.append(UInt16(id.count).bigEndianBytes)
        out.append(id)
        out.append(sequence.bigEndianBytes)
        out.append(codec.lowercased() == "h264" ? codecH264 : codecJpeg)
        out.append(keyframe ? 1 : 0)
        out.append(Int32(width).bigEndianBytes)
        out.append(Int32(height).bigEndianBytes)
        out.append(bytes)
        return out
    }

    static func decodeBinary(_ payload: Data) throws -> ProtocolMessage {
        var reader = ByteReader(payload)
        _ = try reader.u8()
        let type = try reader.u8()
        let idLen = Int(try reader.u16())
        let id = String(decoding: try reader.bytes(idLen), as: UTF8.self)
        switch type {
        case frameFileChunk:
            let offset = try reader.i64()
            return .fileChunkBinary(fileId: id, offset: offset, bytes: reader.rest())
        case frameStream:
            let seq = try reader.i64()
            let codec = try reader.u8()
            let flags = try reader.u8()
            let w = Int(try reader.i32())
            let h = Int(try reader.i32())
            return .streamFrameBinary(streamId: id, sequence: seq, codec: codec == codecH264 ? "h264" : "jpeg", width: w, height: h, keyframe: flags & 1 == 1, bytes: reader.rest())
        default:
            throw ProtocolCodecError.unsupportedBinaryFrame
        }
    }
}

struct ByteReader {
    private let data: Data
    private var cursor: Int

    init(_ data: Data) {
        self.data = data
        self.cursor = data.startIndex
    }

    mutating func u8() throws -> UInt8 {
        guard cursor < data.endIndex else { throw ProtocolCodecError.insufficientData }
        let v = data[cursor]
        cursor += 1
        return v
    }

    mutating func u16() throws -> UInt16 {
        let b = try bytes(2)
        return UInt16(b[b.startIndex]) << 8 | UInt16(b[b.startIndex + 1])
    }

    mutating func i32() throws -> Int32 {
        let b = try bytes(4)
        var v: UInt32 = 0
        for i in 0..<4 { v = v << 8 | UInt32(b[b.startIndex + i]) }
        return Int32(bitPattern: v)
    }

    mutating func i64() throws -> Int64 {
        let b = try bytes(8)
        var v: UInt64 = 0
        for i in 0..<8 { v = v << 8 | UInt64(b[b.startIndex + i]) }
        return Int64(bitPattern: v)
    }

    mutating func bytes(_ n: Int) throws -> Data {
        guard n >= 0, cursor + n <= data.endIndex else { throw ProtocolCodecError.insufficientData }
        let out = data.subdata(in: cursor ..< cursor + n)
        cursor += n
        return out
    }

    mutating func rest() -> Data {
        let out = data.subdata(in: cursor ..< data.endIndex)
        cursor = data.endIndex
        return out
    }
}

extension FixedWidthInteger {
    var bigEndianBytes: Data {
        var v = self.bigEndian
        return Data(bytes: &v, count: MemoryLayout<Self>.size)
    }
}
