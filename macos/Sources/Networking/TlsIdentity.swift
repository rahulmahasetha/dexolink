import Foundation
import Network
import Security
import CryptoKit

public enum TlsIdentityError: Error {
    case keyGeneration(String)
    case certificateBuild
    case keychain(OSStatus)
    case identityLookup
}

public final class TlsIdentity {
    public static let shared = TlsIdentity()

    private let keyTag = "com.dexolink.tls.identity.key.v2"
    private let certLabel = "DexoLink TLS Identity v2"
    private let queue = DispatchQueue(label: "com.dexolink.tls")
    private let callbackQueue = DispatchQueue(label: "com.dexolink.tls.callbacks", attributes: .concurrent)
    private var cachedIdentity: SecIdentity?
    private var cachedFingerprint: String = ""
    private var lastError: String?

    private var isRunningInTests: Bool {
        ProcessInfo.processInfo.environment["XCTestConfigurationFilePath"] != nil ||
        ProcessInfo.processInfo.processName.contains("xctest")
    }

    public var localFingerprint: String {
        _ = try? identity()
        return cachedFingerprint
    }

    public var errorDescription: String? { lastError }

    public func identity() throws -> SecIdentity {
        return try queue.sync {
            if let cached = cachedIdentity { return cached }
            if isRunningInTests { throw TlsIdentityError.identityLookup }
            do {
                let id = try loadOrCreateIdentity()
                cachedIdentity = id
                lastError = nil
                return id
            } catch {
                lastError = "\(error)"
                throw error
            }
        }
    }

    public static func fingerprint(of certificate: SecCertificate) -> String {
        let data = SecCertificateCopyData(certificate) as Data
        return SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
    }

    // MARK: - NWParameters

    public func parameters(server: Bool) throws -> NWParameters {
        let identity = try identity()
        let tcp = NWProtocolTCP.Options()
        tcp.enableKeepalive = true
        tcp.keepaliveIdle = 10
        tcp.keepaliveInterval = 5
        tcp.keepaliveCount = 3
        tcp.noDelay = true

        let tls = NWProtocolTLS.Options()
        let opts = tls.securityProtocolOptions
        guard let secIdentity = sec_identity_create(identity) else {
            throw TlsIdentityError.identityLookup
        }
        sec_protocol_options_set_local_identity(opts, secIdentity)
        sec_protocol_options_set_min_tls_protocol_version(opts, .TLSv12)
        sec_protocol_options_set_peer_authentication_required(opts, true)
        sec_protocol_options_set_verify_block(opts, { _, trustRef, complete in
            let trust = sec_trust_copy_ref(trustRef).takeRetainedValue()
            var leaf: SecCertificate?
            if let chain = SecTrustCopyCertificateChain(trust) as? [SecCertificate] {
                leaf = chain.first
            }
            complete(leaf != nil)
        }, callbackQueue)
        // Android servers ask for a client certificate; answer the request explicitly or
        // Network.framework can stall the TLS 1.3 handshake waiting for one.
        sec_protocol_options_set_challenge_block(opts, { _, complete in
            complete(secIdentity)
        }, callbackQueue)

        let params = NWParameters(tls: tls, tcp: tcp)
        params.includePeerToPeer = true
        return params
    }

    public static func peerFingerprint(of connection: NWConnection) -> String {
        guard let metadata = connection.metadata(definition: NWProtocolTLS.definition) as? NWProtocolTLS.Metadata else {
            return ""
        }
        var result = ""
        _ = sec_protocol_metadata_access_peer_certificate_chain(metadata.securityProtocolMetadata) { cert in
            if result.isEmpty {
                let ref = sec_certificate_copy_ref(cert).takeRetainedValue()
                result = TlsIdentity.fingerprint(of: ref)
            }
        }
        return result
    }

    // MARK: - Storage
    //
    // The key lives in a private file rather than the login keychain. Keychain keys are bound
    // to the exact build that created them, so every app update used to pop a
    // "DexoLink wants to use key" dialog. A file-backed identity never prompts.

    private var storeDirectory: URL {
        if let custom = ProcessInfo.processInfo.environment["DEXOLINK_TLS_DIR"], !custom.isEmpty {
            return URL(fileURLWithPath: custom, isDirectory: true)
        }
        let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first!
        return support.appendingPathComponent("DexoLink/tls", isDirectory: true)
    }

    private var keyFile: URL { storeDirectory.appendingPathComponent("identity.key") }
    private var certFile: URL { storeDirectory.appendingPathComponent("identity.crt") }

    private func loadOrCreateIdentity() throws -> SecIdentity {
        if let stored = loadStoredIdentity() { return stored }

        let skipKeychain = ProcessInfo.processInfo.environment["DEXOLINK_TLS_DIR"] != nil
        if !skipKeychain, let existing = findIdentity(), let cert = certificate(of: existing), certificateIsValid(cert) {
            // One-time move out of the keychain, keeping the same key so pairings stay valid.
            var key: SecKey?
            SecIdentityCopyPrivateKey(existing, &key)
            if let key = key, let raw = SecKeyCopyExternalRepresentation(key, nil) as Data?,
               save(key: raw, cert: SecCertificateCopyData(cert) as Data), let migrated = loadStoredIdentity() {
                return migrated
            }
            cachedFingerprint = TlsIdentity.fingerprint(of: cert)
            return existing
        }

        let attrs: [String: Any] = [
            kSecAttrKeyType as String: kSecAttrKeyTypeECSECPrimeRandom,
            kSecAttrKeySizeInBits as String: 256,
            kSecPrivateKeyAttrs as String: [kSecAttrIsPermanent as String: false]
        ]
        var error: Unmanaged<CFError>?
        guard let key = SecKeyCreateRandomKey(attrs as CFDictionary, &error),
              let raw = SecKeyCopyExternalRepresentation(key, nil) as Data? else {
            throw TlsIdentityError.keyGeneration(error?.takeRetainedValue().localizedDescription ?? "unknown")
        }
        let certData = try SelfSignedCertificate.build(privateKey: key, commonName: "DexoLink Mac")
        if save(key: raw, cert: certData), let created = loadStoredIdentity() {
            return created
        }
        return try legacyKeychainIdentity()
    }

    private func loadStoredIdentity() -> SecIdentity? {
        guard let raw = try? Data(contentsOf: keyFile), let der = try? Data(contentsOf: certFile),
              let cert = SecCertificateCreateWithData(nil, der as CFData), certificateIsValid(cert) else { return nil }
        let attrs: [String: Any] = [
            kSecAttrKeyType as String: kSecAttrKeyTypeECSECPrimeRandom,
            kSecAttrKeyClass as String: kSecAttrKeyClassPrivate,
            kSecAttrKeySizeInBits as String: 256
        ]
        guard let key = SecKeyCreateWithData(raw as CFData, attrs as CFDictionary, nil),
              let identity = TlsIdentity.makeIdentity(certificate: cert, key: key) else { return nil }
        cachedFingerprint = TlsIdentity.fingerprint(of: cert)
        return identity
    }

    private func save(key: Data, cert: Data) -> Bool {
        let fm = FileManager.default
        do {
            try fm.createDirectory(at: storeDirectory, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
            try key.write(to: keyFile, options: [.atomic, .completeFileProtection])
            try cert.write(to: certFile, options: .atomic)
            try fm.setAttributes([.posixPermissions: 0o600], ofItemAtPath: keyFile.path)
            return true
        } catch {
            lastError = "Could not save TLS identity: \(error.localizedDescription)"
            return false
        }
    }

    private typealias IdentityCreate = @convention(c) (CFAllocator?, SecCertificate, SecKey) -> Unmanaged<SecIdentity>?

    /// Pairs a certificate with an in-memory key without touching any keychain.
    static func makeIdentity(certificate: SecCertificate, key: SecKey) -> SecIdentity? {
        guard let handle = dlopen("/System/Library/Frameworks/Security.framework/Security", RTLD_NOW),
              let symbol = dlsym(handle, "SecIdentityCreate") else { return nil }
        let create = unsafeBitCast(symbol, to: IdentityCreate.self)
        return create(nil, certificate, key)?.takeRetainedValue()
    }

    // MARK: - Keychain (fallback)

    private func legacyKeychainIdentity() throws -> SecIdentity {
        if let existing = findIdentity(), let cert = certificate(of: existing), certificateIsValid(cert) {
            cachedFingerprint = TlsIdentity.fingerprint(of: cert)
            return existing
        }
        removeStaleItems()
        let key = try generateKey()
        let certData = try SelfSignedCertificate.build(privateKey: key, commonName: "DexoLink Mac")
        guard let cert = SecCertificateCreateWithData(nil, certData as CFData) else {
            throw TlsIdentityError.certificateBuild
        }
        let add: [String: Any] = [
            kSecClass as String: kSecClassCertificate,
            kSecValueRef as String: cert,
            kSecAttrLabel as String: certLabel
        ]
        let status = SecItemAdd(add as CFDictionary, nil)
        guard status == errSecSuccess || status == errSecDuplicateItem else {
            throw TlsIdentityError.keychain(status)
        }
        guard let identity = findIdentity(matching: certData) else {
            throw TlsIdentityError.identityLookup
        }
        cachedFingerprint = TlsIdentity.fingerprint(of: cert)
        return identity
    }

    private func openAccess() -> SecAccess? {
        var access: SecAccess?
        let status = SecAccessCreate(certLabel as CFString, [] as CFArray, &access)
        return status == errSecSuccess ? access : nil
    }

    private func generateKey() throws -> SecKey {
        var attrs: [String: Any] = [
            kSecAttrKeyType as String: kSecAttrKeyTypeECSECPrimeRandom,
            kSecAttrKeySizeInBits as String: 256,
            kSecAttrLabel as String: certLabel,
            kSecPrivateKeyAttrs as String: [
                kSecAttrIsPermanent as String: true,
                kSecAttrApplicationTag as String: keyTag.data(using: .utf8)!,
                kSecAttrLabel as String: certLabel
            ]
        ]
        if let access = openAccess() {
            attrs[kSecAttrAccess as String] = access
        }
        var error: Unmanaged<CFError>?
        guard let key = SecKeyCreateRandomKey(attrs as CFDictionary, &error) else {
            throw TlsIdentityError.keyGeneration(error?.takeRetainedValue().localizedDescription ?? "unknown")
        }
        return key
    }

    private func findIdentity(matching certData: Data? = nil) -> SecIdentity? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassIdentity,
            kSecAttrLabel as String: certLabel,
            kSecMatchLimit as String: kSecMatchLimitAll,
            kSecReturnRef as String: true
        ]
        var result: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess else { return nil }
        let items = (result as? [SecIdentity]) ?? []
        for identity in items {
            guard let cert = certificate(of: identity) else { continue }
            let data = SecCertificateCopyData(cert) as Data
            if let certData = certData {
                if data == certData { return identity }
            } else if SelfSignedCertificate.isDexoLinkCertificate(data) {
                return identity
            }
        }
        return nil
    }

    private func certificate(of identity: SecIdentity) -> SecCertificate? {
        var cert: SecCertificate?
        SecIdentityCopyCertificate(identity, &cert)
        return cert
    }

    private func certificateIsValid(_ cert: SecCertificate) -> Bool {
        let data = SecCertificateCopyData(cert) as Data
        guard let notAfter = SelfSignedCertificate.notAfter(from: data) else { return true }
        return notAfter > Date().addingTimeInterval(86400 * 30)
    }

    private func removeStaleItems() {
        let certQuery: [String: Any] = [kSecClass as String: kSecClassCertificate, kSecAttrLabel as String: certLabel]
        SecItemDelete(certQuery as CFDictionary)
        let keyQuery: [String: Any] = [kSecClass as String: kSecClassKey, kSecAttrApplicationTag as String: keyTag.data(using: .utf8)!]
        SecItemDelete(keyQuery as CFDictionary)
    }
}

public enum SelfSignedCertificate {
    private static let oidEcPublicKey: [UInt8] = [0x2A, 0x86, 0x48, 0xCE, 0x3D, 0x02, 0x01]
    private static let oidPrime256v1: [UInt8] = [0x2A, 0x86, 0x48, 0xCE, 0x3D, 0x03, 0x01, 0x07]
    private static let oidEcdsaSha256: [UInt8] = [0x2A, 0x86, 0x48, 0xCE, 0x3D, 0x04, 0x03, 0x02]
    private static let oidCommonName: [UInt8] = [0x55, 0x04, 0x03]
    private static let oidOrganization: [UInt8] = [0x55, 0x04, 0x0A]
    private static let organization = "DexoLink"

    public static func build(privateKey: SecKey, commonName: String, validYears: Int = 20) throws -> Data {
        guard let publicKey = SecKeyCopyPublicKey(privateKey),
              let point = SecKeyCopyExternalRepresentation(publicKey, nil) as Data? else {
            throw TlsIdentityError.certificateBuild
        }
        var serialBytes = [UInt8](repeating: 0, count: 8)
        _ = SecRandomCopyBytes(kSecRandomDefault, serialBytes.count, &serialBytes)
        serialBytes[0] &= 0x7F
        if serialBytes[0] == 0 { serialBytes[0] = 1 }

        let now = Date()
        let notBefore = now.addingTimeInterval(-86400)
        let notAfter = Calendar.current.date(byAdding: .year, value: validYears, to: now) ?? now.addingTimeInterval(86400 * 365 * 20)
        let name = encodeName(commonName: commonName)
        let algorithm = sequence([oid(oidEcdsaSha256)])
        let spki = sequence([
            sequence([oid(oidEcPublicKey), oid(oidPrime256v1)]),
            bitString(point)
        ])
        let tbs = sequence([
            explicit(0, integer([2])),
            integer(serialBytes),
            algorithm,
            name,
            sequence([utcTime(notBefore), utcTime(notAfter)]),
            name,
            spki
        ])
        var error: Unmanaged<CFError>?
        guard let signature = SecKeyCreateSignature(privateKey, .ecdsaSignatureMessageX962SHA256, tbs as CFData, &error) as Data? else {
            throw TlsIdentityError.certificateBuild
        }
        return sequence([tbs, algorithm, bitString(signature)])
    }

    public static func isDexoLinkCertificate(_ der: Data) -> Bool {
        guard let marker = organization.data(using: .utf8) else { return false }
        return der.range(of: marker) != nil && der.range(of: "DexoLink Mac".data(using: .utf8)!) != nil
    }

    public static func notAfter(from der: Data) -> Date? {
        let bytes = [UInt8](der)
        var times: [Date] = []
        var i = 0
        let formatter = DateFormatter()
        formatter.dateFormat = "yyMMddHHmmss'Z'"
        formatter.timeZone = TimeZone(identifier: "UTC")
        formatter.locale = Locale(identifier: "en_US_POSIX")
        while i + 2 < bytes.count && times.count < 2 {
            if bytes[i] == 0x17 && bytes[i + 1] == 13 && i + 15 <= bytes.count {
                let str = String(decoding: bytes[(i + 2)..<(i + 15)], as: UTF8.self)
                if let d = formatter.date(from: str) { times.append(d) }
                i += 15
            } else {
                i += 1
            }
        }
        return times.count == 2 ? times[1] : nil
    }

    private static func encodeName(commonName: String) -> Data {
        sequence([
            set([sequence([oid(oidOrganization), utf8(organization)])]),
            set([sequence([oid(oidCommonName), utf8(commonName)])])
        ])
    }

    private static func tlv(_ tag: UInt8, _ content: Data) -> Data {
        var out = Data([tag])
        let len = content.count
        if len < 0x80 {
            out.append(UInt8(len))
        } else if len < 0x100 {
            out.append(contentsOf: [0x81, UInt8(len)])
        } else if len < 0x10000 {
            out.append(contentsOf: [0x82, UInt8(len >> 8), UInt8(len & 0xFF)])
        } else {
            out.append(contentsOf: [0x83, UInt8(len >> 16), UInt8((len >> 8) & 0xFF), UInt8(len & 0xFF)])
        }
        out.append(content)
        return out
    }

    private static func sequence(_ parts: [Data]) -> Data { tlv(0x30, parts.reduce(Data(), +)) }
    private static func set(_ parts: [Data]) -> Data { tlv(0x31, parts.reduce(Data(), +)) }
    private static func explicit(_ n: UInt8, _ content: Data) -> Data { tlv(0xA0 | n, content) }
    private static func oid(_ bytes: [UInt8]) -> Data { tlv(0x06, Data(bytes)) }
    private static func utf8(_ s: String) -> Data { tlv(0x0C, Data(s.utf8)) }
    private static func bitString(_ d: Data) -> Data { tlv(0x03, Data([0]) + d) }
    private static func integer(_ bytes: [UInt8]) -> Data {
        var b = bytes
        if let first = b.first, first & 0x80 != 0 { b.insert(0, at: 0) }
        return tlv(0x02, Data(b))
    }
    private static func utcTime(_ date: Date) -> Data {
        let f = DateFormatter()
        f.dateFormat = "yyMMddHHmmss'Z'"
        f.timeZone = TimeZone(identifier: "UTC")
        f.locale = Locale(identifier: "en_US_POSIX")
        return tlv(0x17, Data(f.string(from: date).utf8))
    }
}
