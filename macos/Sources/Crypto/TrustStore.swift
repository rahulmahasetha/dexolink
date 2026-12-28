import Foundation
import Security
import CryptoKit

public struct TrustedDevice: Codable, Equatable {
    public let deviceId: String
    public let deviceName: String
    public let publicKeyBase64: String
    public let pairedAt: Date
    public var certFingerprint: String?

    public init(deviceId: String, deviceName: String, publicKeyBase64: String, pairedAt: Date, certFingerprint: String? = nil) {
        self.deviceId = deviceId
        self.deviceName = deviceName
        self.publicKeyBase64 = publicKeyBase64
        self.pairedAt = pairedAt
        self.certFingerprint = certFingerprint
    }
}

public class TrustStore {
    public static let shared = TrustStore()
    private let queue = DispatchQueue(label: "com.macdroid.truststore")
    private let defaultsKey = "com.macdroid.trustedDevices"
    private let keychainService = "com.macdroid.pairing"
    private let keychainAccount = "paired_device"
    
    public init() {}
    
    private var isRunningInTests: Bool {
        return ProcessInfo.processInfo.environment["XCTestConfigurationFilePath"] != nil ||
               ProcessInfo.processInfo.processName.contains("xctest")
    }

    public var isMultiplePairedDevicesEnabled: Bool {
        get {
            UserDefaults.standard.bool(forKey: "dexolink_multiple_paired_devices_enabled")
        }
        set {
            UserDefaults.standard.set(newValue, forKey: "dexolink_multiple_paired_devices_enabled")
        }
    }

    /// Last list read from or written to storage. Reading the Keychain is slow, and the list is
    /// needed for every beacon and message.
    private var cachedDevices: [TrustedDevice]?

    private func loadDevicesInternal() -> [TrustedDevice] {
        if !isRunningInTests, let cached = cachedDevices {
            return isMultiplePairedDevicesEnabled ? cached : (cached.first.map { [$0] } ?? [])
        }
        // Bypass Keychain in headless/test environments to prevent SecurityServer GUI modal prompt blocking
        if !isRunningInTests, let data = loadFromKeychain(),
           let devices = try? JSONDecoder().decode([TrustedDevice].self, from: data) {
            cachedDevices = devices
            return isMultiplePairedDevicesEnabled ? devices : (devices.first.map { [$0] } ?? [])
        }
        
        // Fallback to defaults
        guard let data = UserDefaults.standard.data(forKey: defaultsKey),
              let devices = try? JSONDecoder().decode([TrustedDevice].self, from: data) else {
            return []
        }
        if !isRunningInTests { cachedDevices = devices }
        return isMultiplePairedDevicesEnabled ? devices : (devices.first.map { [$0] } ?? [])
    }

    public func getPairedDevice() -> TrustedDevice? {
        return queue.sync {
            return loadDevicesInternal().first
        }
    }

    public func hasPairedDevice() -> Bool {
        return queue.sync {
            return !loadDevicesInternal().isEmpty
        }
    }

    /// For showing and finding devices only. Names and ids are public, so this must never decide whether
    /// a connection is trusted; that is done with the certificate (`device(withFingerprint:)`).
    public func isPaired(deviceId: String, deviceName: String? = nil) -> Bool {
        return queue.sync {
            let devices = loadDevicesInternal()
            for paired in devices {
                if !deviceId.isEmpty && paired.deviceId == deviceId { return true }
                if let devName = deviceName, !devName.isEmpty {
                    if paired.deviceName.trimmingCharacters(in: .whitespacesAndNewlines).caseInsensitiveCompare(devName.trimmingCharacters(in: .whitespacesAndNewlines)) == .orderedSame {
                        return true
                    }
                }
            }
            return false
        }
    }

    public func setPairedDevice(_ device: TrustedDevice) {
        queue.sync {
            var devices: [TrustedDevice]
            if isMultiplePairedDevicesEnabled {
                devices = loadDevicesInternal().filter { $0.deviceId != device.deviceId }
                devices.insert(device, at: 0)
            } else {
                devices = [device]
            }
            if let data = try? JSONEncoder().encode(devices) {
                saveToKeychain(data: data)
                UserDefaults.standard.set(data, forKey: defaultsKey)
            }
        }
    }

    public func unpairDevice(deviceId: String? = nil) {
        if let id = deviceId {
            removeTrustedDevice(deviceId: id)
        } else {
            queue.sync {
                deleteFromKeychain()
                UserDefaults.standard.removeObject(forKey: defaultsKey)
            }
        }
    }

    public func fingerprint(for deviceId: String) -> String? {
        return queue.sync {
            loadDevicesInternal().first(where: { $0.deviceId == deviceId })?.certFingerprint
        }
    }

    public func updateFingerprint(deviceId: String, fingerprint: String) {
        guard !deviceId.isEmpty, !fingerprint.isEmpty else { return }
        queue.sync {
            var devices = loadDevicesInternal()
            guard let idx = devices.firstIndex(where: { $0.deviceId == deviceId }) else { return }
            if devices[idx].certFingerprint == fingerprint { return }
            devices[idx].certFingerprint = fingerprint
            if let data = try? JSONEncoder().encode(devices) {
                saveToKeychain(data: data)
                UserDefaults.standard.set(data, forKey: defaultsKey)
            }
        }
    }

    public func device(withFingerprint fingerprint: String) -> TrustedDevice? {
        guard !fingerprint.isEmpty else { return nil }
        return queue.sync {
            loadDevicesInternal().first(where: { $0.certFingerprint?.caseInsensitiveCompare(fingerprint) == .orderedSame })
        }
    }

    /// Same device (same certificate) that now reports a different id: keep the pairing, update the id.
    public func changeDeviceId(from oldId: String, to newId: String) {
        guard oldId != newId, !newId.isEmpty else { return }
        queue.sync {
            let devices = loadDevicesInternal()
            guard let old = devices.first(where: { $0.deviceId == oldId }) else { return }
            let renamed = TrustedDevice(deviceId: newId, deviceName: old.deviceName, publicKeyBase64: old.publicKeyBase64,
                                        pairedAt: old.pairedAt, certFingerprint: old.certFingerprint)
            let updated = devices.filter { $0.deviceId != newId }.map { $0.deviceId == oldId ? renamed : $0 }
            if let data = try? JSONEncoder().encode(updated) {
                saveToKeychain(data: data)
                UserDefaults.standard.set(data, forKey: defaultsKey)
            }
        }
    }

    public func getTrustedDevices() -> [TrustedDevice] {
        return queue.sync {
            return loadDevicesInternal()
        }
    }
    
    public func isTrusted(deviceId: String) -> Bool {
        return isPaired(deviceId: deviceId)
    }
    
    public func addTrustedDevice(_ device: TrustedDevice) {
        setPairedDevice(device)
    }
    
    public func removeTrustedDevice(deviceId: String) {
        queue.sync {
            let devices = loadDevicesInternal().filter { $0.deviceId != deviceId }
            if devices.isEmpty {
                deleteFromKeychain()
                UserDefaults.standard.removeObject(forKey: defaultsKey)
            } else if let data = try? JSONEncoder().encode(devices) {
                saveToKeychain(data: data)
                UserDefaults.standard.set(data, forKey: defaultsKey)
            }
        }
    }
    
    // MARK: - Keychain Operations
    
    private func saveToKeychain(data: Data) {
        cachedDevices = try? JSONDecoder().decode([TrustedDevice].self, from: data)
        guard !isRunningInTests else { return }
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: keychainService,
            kSecAttrAccount as String: keychainAccount,
            kSecValueData as String: data
        ]
        SecItemDelete(query as CFDictionary)
        SecItemAdd(query as CFDictionary, nil)
    }

    private func loadFromKeychain() -> Data? {
        guard !isRunningInTests else { return nil }
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: keychainService,
            kSecAttrAccount as String: keychainAccount,
            kSecReturnData as String: true,
            kSecUseAuthenticationUI as String: kSecUseAuthenticationUISkip
        ]
        var item: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &item)
        if status == errSecSuccess, let data = item as? Data {
            return data
        }
        return nil
    }

    private func deleteFromKeychain() {
        cachedDevices = nil
        guard !isRunningInTests else { return }
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: keychainService,
            kSecAttrAccount as String: keychainAccount
        ]
        SecItemDelete(query as CFDictionary)
    }
}
