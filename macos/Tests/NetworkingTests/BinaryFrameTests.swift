import XCTest
import Security
@testable import Networking

final class BinaryFrameTests: XCTestCase {
    let codec = ProtocolCodec()

    private func roundTrip(_ message: ProtocolMessage) throws -> ProtocolMessage {
        let data = try codec.encode(message: message)
        let result = try XCTUnwrap(try codec.decodePayload(from: data))
        XCTAssertEqual(result.consumedBytes, data.count)
        return try codec.decodeMessage(from: result.payload)
    }

    func testFileChunkIsRawBinary() throws {
        let bytes = Data((0..<(1024 * 1024)).map { UInt8($0 % 251) })
        let encoded = try codec.encode(message: .fileChunkBinary(fileId: "file-1", offset: 5 * 1024 * 1024, bytes: bytes))
        XCTAssertEqual(encoded[4], ProtocolCodec.binaryMarker)
        XCTAssertEqual(encoded[5], ProtocolCodec.frameFileChunk)
        XCTAssertLessThan(encoded.count, bytes.count + 64)

        let decoded = try roundTrip(.fileChunkBinary(fileId: "file-1", offset: 5 * 1024 * 1024, bytes: bytes))
        guard case let .fileChunkBinary(fileId, offset, payload) = decoded else { return XCTFail("wrong case") }
        XCTAssertEqual(fileId, "file-1")
        XCTAssertEqual(offset, 5 * 1024 * 1024)
        XCTAssertEqual(payload, bytes)
    }

    func testStreamFrameKeepsCodecAndKeyframe() throws {
        let nal = Data([0, 0, 0, 1, 0x65, 9, 9, 9])
        let decoded = try roundTrip(.streamFrameBinary(streamId: "s", sequence: 77, codec: "h264", width: 1280, height: 720, keyframe: true, bytes: nal))
        guard case let .streamFrameBinary(id, seq, codec, w, h, key, bytes) = decoded else { return XCTFail("wrong case") }
        XCTAssertEqual(id, "s")
        XCTAssertEqual(seq, 77)
        XCTAssertEqual(codec, "h264")
        XCTAssertEqual(w, 1280)
        XCTAssertEqual(h, 720)
        XCTAssertTrue(key)
        XCTAssertEqual(bytes, nal)
    }

    func testBinaryFrameMatchesAndroidLayout() throws {
        let encoded = try codec.encode(message: .fileChunkBinary(fileId: "ab", offset: 1, bytes: Data([7])))
        let expected: [UInt8] = [0, 0, 0, 15, 0x00, 0x01, 0x00, 0x02, 0x61, 0x62, 0, 0, 0, 0, 0, 0, 0, 1, 7]
        XCTAssertEqual([UInt8](encoded), expected)
    }

    func testHelloCarriesCapabilitiesAndStaysCompatible() throws {
        let decoded = try roundTrip(.hello(version: 3, deviceId: "abc", deviceName: "Pixel", caps: PeerCaps.local, platform: "android"))
        guard case let .hello(_, _, _, caps, platform) = decoded else { return XCTFail("wrong case") }
        XCTAssertEqual(caps, PeerCaps.local)
        XCTAssertEqual(platform, "android")

        let legacy = Data(#"{"type":"HELLO","version":1,"deviceId":"x","deviceName":"Old"}"#.utf8)
        guard case let .hello(_, _, _, oldCaps, oldPlatform) = try codec.decodeMessage(from: legacy) else { return XCTFail("wrong case") }
        XCTAssertTrue(oldCaps.isEmpty)
        XCTAssertEqual(oldPlatform, "")
    }

    func testInputEventWithModifiersAndText() throws {
        let decoded = try roundTrip(.desktopInputEvent(streamId: "s", eventType: "scroll", x: 0.5, y: 0.5, button: 0, modifiers: 8, dx: -12.5, dy: 30, text: "héllo"))
        guard case let .desktopInputEvent(_, type, _, _, _, _, mods, dx, dy, text) = decoded else { return XCTFail("wrong case") }
        XCTAssertEqual(type, "scroll")
        XCTAssertEqual(mods, 8)
        XCTAssertEqual(dx, -12.5)
        XCTAssertEqual(dy, 30)
        XCTAssertEqual(text, "héllo")
    }

    func testStreamIdRouting() {
        XCTAssertEqual(ProtocolMessage.streamStop(streamId: "q").streamId, "q")
        XCTAssertEqual(ProtocolMessage.desktopInputEvent(streamId: "z", eventType: "click", x: 0, y: 0, button: 0).streamId, "z")
        XCTAssertNil(ProtocolMessage.ping.streamId)
        XCTAssertTrue(ProtocolMessage.fileChunkBinary(fileId: "f", offset: 0, bytes: Data()).isBulk)
        XCTAssertFalse(ProtocolMessage.pong.isBulk)
    }

    func testSelfSignedCertificateParses() throws {
        let attrs: [String: Any] = [
            kSecAttrKeyType as String: kSecAttrKeyTypeECSECPrimeRandom,
            kSecAttrKeySizeInBits as String: 256
        ]
        var error: Unmanaged<CFError>?
        let key = try XCTUnwrap(SecKeyCreateRandomKey(attrs as CFDictionary, &error))
        let der = try SelfSignedCertificate.build(privateKey: key, commonName: "DexoLink Mac")
        let cert = try XCTUnwrap(SecCertificateCreateWithData(nil, der as CFData))
        XCTAssertTrue(SelfSignedCertificate.isDexoLinkCertificate(der))
        let notAfter = try XCTUnwrap(SelfSignedCertificate.notAfter(from: der))
        XCTAssertGreaterThan(notAfter, Date().addingTimeInterval(86400 * 365 * 10))
        let publicKey = try XCTUnwrap(SecCertificateCopyKey(cert))
        let expected = SecKeyCopyExternalRepresentation(SecKeyCopyPublicKey(key)!, nil)! as Data
        let actual = SecKeyCopyExternalRepresentation(publicKey, nil)! as Data
        XCTAssertEqual(actual, expected)
        XCTAssertEqual(TlsIdentity.fingerprint(of: cert).count, 64)
    }
}
