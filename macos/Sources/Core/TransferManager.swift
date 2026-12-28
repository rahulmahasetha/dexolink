import Foundation
import Networking
import Crypto
import CryptoKit

public enum TransferState: Equatable {
    case pending
    case transferring(progress: Double)
    case paused(progress: Double)
    case verifying
    case completed
    case failed(String)
    case cancelled

    public static func == (lhs: TransferState, rhs: TransferState) -> Bool {
        switch (lhs, rhs) {
        case (.pending, .pending): return true
        case let (.transferring(p1), .transferring(p2)): return abs(p1 - p2) < 0.001
        case let (.paused(p1), .paused(p2)): return abs(p1 - p2) < 0.001
        case (.verifying, .verifying): return true
        case (.completed, .completed): return true
        case let (.failed(e1), .failed(e2)): return e1 == e2
        case (.cancelled, .cancelled): return true
        default: return false
        }
    }
}

public struct TransferItem: Identifiable, Equatable {
    public let id: String
    public let fileId: String
    public let name: String
    public let size: Int64
    public var bytesTransferred: Int64
    public var progress: Double
    public var isOutgoing: Bool
    public var state: TransferState
    public var localURL: URL?
    public var startTime: Date
    public var speedBytesPerSec: Double
    public var peerId: String?
    public var peerName: String?

    public init(
        id: String,
        fileId: String,
        name: String,
        size: Int64,
        bytesTransferred: Int64 = 0,
        progress: Double = 0.0,
        isOutgoing: Bool,
        state: TransferState = .pending,
        localURL: URL? = nil,
        startTime: Date = Date(),
        speedBytesPerSec: Double = 0.0,
        peerId: String? = nil,
        peerName: String? = nil
    ) {
        self.id = id
        self.fileId = fileId
        self.name = name
        self.size = size
        self.bytesTransferred = bytesTransferred
        self.progress = progress
        self.isOutgoing = isOutgoing
        self.state = state
        self.localURL = localURL
        self.startTime = startTime
        self.speedBytesPerSec = speedBytesPerSec
        self.peerId = peerId
        self.peerName = peerName
    }

    public var etaSeconds: Int {
        guard speedBytesPerSec > 1024, size > bytesTransferred else { return 0 }
        return Int(Double(size - bytesTransferred) / speedBytesPerSec)
    }
}

public protocol TransferManagerDelegate: AnyObject {
    func transferManager(_ manager: TransferManager, didUpdateItem item: TransferItem)
    func transferManager(_ manager: TransferManager, didCompleteItem item: TransferItem)
    func transferManager(_ manager: TransferManager, didFailItem item: TransferItem, error: String)
}

public class TransferManager {
    public static let maxFileSize: Int64 = 10 * 1024 * 1024 * 1024
    public static let chunkSize = 1024 * 1024
    private static let progressReportBytes: Int64 = 4 * 1024 * 1024
    private static let answerTimeout: TimeInterval = 120
    private static let maxFinishedItems = 200

    public weak var delegate: TransferManagerDelegate?

    private let connectionManager: ConnectionManager

    // Changed on `queue` and read by the UI, so every access goes through a lock.
    private let listLock = NSLock()
    private var activeStore: [String: TransferItem] = [:]
    private var completedStore: [TransferItem] = []
    public private(set) var activeTransfers: [String: TransferItem] {
        get { listLock.lock(); defer { listLock.unlock() }; return activeStore }
        set { listLock.lock(); defer { listLock.unlock() }; activeStore = newValue }
    }
    public private(set) var completedTransfers: [TransferItem] {
        get { listLock.lock(); defer { listLock.unlock() }; return completedStore }
        set { listLock.lock(); defer { listLock.unlock() }; completedStore = Array(newValue.prefix(Self.maxFinishedItems)) }
    }

    public let downloadDirectory: URL
    private let queue = DispatchQueue(label: "com.macdroid.transfermanager", qos: .userInitiated)
    private let senderQueue = DispatchQueue(label: "com.macdroid.transfer.sender", qos: .userInitiated, attributes: .concurrent)

    private final class Receiver {
        let transferId: String
        let peer: PeerConnection
        let url: URL
        let handle: FileHandle
        var hasher = SHA256()
        let expectedSize: Int64
        var received: Int64 = 0
        var lastReported: Int64 = 0
        var lastNotify = Date()
        var windowStart = Date()
        var windowBytes: Int64 = 0

        init(transferId: String, peer: PeerConnection, url: URL, handle: FileHandle, expectedSize: Int64) {
            self.transferId = transferId
            self.peer = peer
            self.url = url
            self.handle = handle
            self.expectedSize = expectedSize
        }
    }

    private var receivers: [String: Receiver] = [:]
    private var pausedTransferIds: Set<String> = []
    private var outgoingPeers: [String: PeerConnection] = [:]
    private let historyKey = "com.dexolink.transfer_history"

    private struct CachedTransferItem: Codable {
        let id: String
        let fileId: String
        let name: String
        let size: Int64
        let isOutgoing: Bool
        let stateDescription: String
        let localPath: String?
        let startTime: Date
        let peerName: String?
    }

    private var activityToken: NSObjectProtocol?

    public init(connectionManager: ConnectionManager) {
        self.connectionManager = connectionManager
        let urls = FileManager.default.urls(for: .downloadsDirectory, in: .userDomainMask)
        let baseDir = urls.first ?? URL(fileURLWithPath: NSHomeDirectory()).appendingPathComponent("Downloads")
        let dexoDir = baseDir.appendingPathComponent("DexoLink", isDirectory: true)
        try? FileManager.default.createDirectory(at: dexoDir, withIntermediateDirectories: true)
        self.downloadDirectory = dexoDir
        loadCompletedTransfers()
    }

    private func beginActivity() {
        if activityToken == nil {
            activityToken = ProcessInfo.processInfo.beginActivity(options: [.userInitiated, .idleSystemSleepDisabled], reason: "DexoLink file transfer")
        }
    }

    private func endActivityIfIdle() {
        if activeTransfers.isEmpty && receivers.isEmpty, let token = activityToken {
            ProcessInfo.processInfo.endActivity(token)
            activityToken = nil
        }
    }

    private func loadCompletedTransfers() {
        guard let data = UserDefaults.standard.data(forKey: historyKey),
              let list = try? JSONDecoder().decode([CachedTransferItem].self, from: data) else { return }
        completedTransfers = list.map { c in
            let st: TransferState
            switch c.stateDescription {
            case "completed": st = .completed
            case "cancelled": st = .cancelled
            default: st = .failed(c.stateDescription)
            }
            return TransferItem(id: c.id, fileId: c.fileId, name: c.name, size: c.size, bytesTransferred: c.size, progress: 1.0,
                                isOutgoing: c.isOutgoing, state: st, localURL: c.localPath.map { URL(fileURLWithPath: $0) },
                                startTime: c.startTime, peerName: c.peerName)
        }
    }

    public func persistCompletedTransfers() {
        let cached = completedTransfers.prefix(50).map { item -> CachedTransferItem in
            let desc: String
            switch item.state {
            case .completed: desc = "completed"
            case .cancelled: desc = "cancelled"
            case let .failed(msg): desc = msg
            default: desc = "completed"
            }
            return CachedTransferItem(id: item.id, fileId: item.fileId, name: item.name, size: item.size, isOutgoing: item.isOutgoing,
                                      stateDescription: desc, localPath: item.localURL?.path, startTime: item.startTime, peerName: item.peerName)
        }
        if let data = try? JSONEncoder().encode(cached) {
            UserDefaults.standard.set(data, forKey: historyKey)
        }
    }

    // MARK: - Sender API

    public func sendFile(url: URL, to peer: PeerConnection? = nil) {
        queue.async { [weak self] in
            guard let self = self else { return }
            guard let target = peer ?? self.connectionManager.primary, target.isReady, target.isAuthenticated else {
                self.refuse(url: url, reason: "Not connected")
                return
            }
            do {
                guard FileManager.default.fileExists(atPath: url.path) else { throw FileStreamerError.fileNotFound }
                let (size, _) = try FileStreamer.getFileMetadata(url: url)
                guard size > 0 else { throw NSError(domain: "DexoLink", code: 400, userInfo: [NSLocalizedDescriptionKey: "File is empty"]) }
                guard size <= Self.maxFileSize else { throw NSError(domain: "DexoLink", code: 413, userInfo: [NSLocalizedDescriptionKey: "File exceeds 10 GB limit"]) }

                let transferId = UUID().uuidString
                let fileId = UUID().uuidString
                let item = TransferItem(id: transferId, fileId: fileId, name: url.lastPathComponent, size: size, isOutgoing: true,
                                        state: .pending, localURL: url, peerId: target.deviceId, peerName: target.deviceName)
                self.activeTransfers[transferId] = item
                self.outgoingPeers[transferId] = target
                self.beginActivity()
                self.notifyDelegate(item)
                self.connectionManager.send(message: .transferRequest(transferId: transferId, totalFiles: 1, totalSize: size), to: target)
                self.queue.asyncAfter(deadline: .now() + Self.answerTimeout) { [weak self] in
                    guard let self = self, self.activeTransfers[transferId]?.state == .pending else { return }
                    self.connectionManager.send(message: .cancel(transferId: transferId), to: target)
                    self.fail(transferId, reason: "No answer from \(target.deviceName)")
                }
            } catch {
                self.refuse(url: url, reason: error.localizedDescription)
            }
        }
    }

    /// Shows a file that could not be sent as a failed transfer instead of dropping it silently.
    private func refuse(url: URL, reason: String) {
        print("[Transfer] Cannot send \(url.lastPathComponent): \(reason)")
        let id = UUID().uuidString
        activeTransfers[id] = TransferItem(id: id, fileId: "", name: url.lastPathComponent, size: 0, isOutgoing: true, localURL: url)
        fail(id, reason: reason)
    }

    /// Ends a transfer as failed, frees its resources and reports why. Runs on `queue`.
    private func fail(_ id: String, reason: String) {
        guard var item = activeTransfers.removeValue(forKey: id) else { return }
        pausedTransferIds.remove(id)
        outgoingPeers.removeValue(forKey: id)
        item.state = .failed(reason)
        completedTransfers.insert(item, at: 0)
        persistCompletedTransfers()
        dropReceivers(for: id)
        endActivityIfIdle()
        notifyDelegate(item)
        let failed = item
        DispatchQueue.main.async { [weak self] in
            guard let self = self else { return }
            self.delegate?.transferManager(self, didFailItem: failed, error: reason)
        }
    }

    /// The transfer, but only for the device it belongs to.
    private func activeItem(_ id: String, for peer: PeerConnection) -> TransferItem? {
        guard let item = activeTransfers[id], item.peerId == nil || item.peerId == peer.deviceId else { return nil }
        return item
    }

    public func cancelTransfer(id: String) {
        queue.async { [weak self] in
            guard let self = self else { return }
            self.pausedTransferIds.remove(id)
            if let peer = self.outgoingPeers[id] ?? self.receivers.values.first(where: { $0.transferId == id })?.peer {
                self.connectionManager.send(message: .cancel(transferId: id), to: peer)
            } else {
                self.connectionManager.send(message: .cancel(transferId: id))
            }
            if var item = self.activeTransfers.removeValue(forKey: id) {
                item.state = .cancelled
                self.completedTransfers.insert(item, at: 0)
                self.persistCompletedTransfers()
                self.notifyDelegate(item)
            }
            self.dropReceivers(for: id)
            self.outgoingPeers.removeValue(forKey: id)
            self.endActivityIfIdle()
        }
    }

    public func cancelAll() {
        queue.async { [weak self] in
            guard let self = self else { return }
            for id in Array(self.activeTransfers.keys) { self.cancelTransfer(id: id) }
        }
    }

    /// - Parameter deviceGone: false when the same device is still connected through another session, which
    ///   happens when both sides dial at once. Only what ran over the closed session fails then.
    public func failTransfers(for peer: PeerConnection, deviceGone: Bool = true) {
        queue.async { [weak self] in
            guard let self = self else { return }
            let receiving = Set(self.receivers.values.filter { $0.peer === peer }.map { $0.transferId })
            let ids = self.activeTransfers.values.filter { item in
                (deviceGone && item.peerId == peer.deviceId) || self.outgoingPeers[item.id] === peer || receiving.contains(item.id)
            }.map { $0.id }
            for id in ids { self.fail(id, reason: "Device disconnected") }
            self.endActivityIfIdle()
        }
    }

    public func resumeTransfer(id: String) {
        queue.async { [weak self] in
            guard let self = self else { return }
            if let item = self.completedTransfers.first(where: { $0.id == id }), item.isOutgoing, let url = item.localURL {
                self.completedTransfers.removeAll(where: { $0.id == id })
                self.persistCompletedTransfers()
                let peer = item.peerId.flatMap { self.connectionManager.peer(forDevice: $0) }
                self.sendFile(url: url, to: peer)
            }
        }
    }

    public func pauseTransfer(id: String) {
        queue.async { [weak self] in
            guard let self = self else { return }
            guard var item = self.activeTransfers[id], case .transferring = item.state else { return }
            self.pausedTransferIds.insert(id)
            self.sendControl(.pause(transferId: id), transferId: id)
            item.state = .paused(progress: item.progress)
            item.speedBytesPerSec = 0
            self.activeTransfers[id] = item
            self.notifyDelegate(item)
        }
    }

    public func unpauseTransfer(id: String) {
        queue.async { [weak self] in
            guard let self = self else { return }
            self.pausedTransferIds.remove(id)
            self.sendControl(.resume(transferId: id), transferId: id)
            if var item = self.activeTransfers[id], case .paused = item.state {
                item.state = .transferring(progress: item.progress)
                self.activeTransfers[id] = item
                self.notifyDelegate(item)
            }
        }
    }

    private func sendControl(_ message: ProtocolMessage, transferId: String) {
        if let peer = outgoingPeers[transferId] ?? receivers.values.first(where: { $0.transferId == transferId })?.peer {
            connectionManager.send(message: message, to: peer)
        } else {
            connectionManager.send(message: message)
        }
    }

    public func deleteCompletedTransfer(id: String) {
        queue.async { [weak self] in
            guard let self = self else { return }
            self.completedTransfers.removeAll(where: { $0.id == id })
            self.persistCompletedTransfers()
        }
    }

    public func deleteCompletedTransfers(ids: Set<String>) {
        queue.async { [weak self] in
            guard let self = self else { return }
            self.completedTransfers.removeAll(where: { ids.contains($0.id) })
            self.persistCompletedTransfers()
        }
    }

    public func clearCompletedTransfers() {
        queue.async { [weak self] in
            guard let self = self else { return }
            self.completedTransfers.removeAll()
            self.persistCompletedTransfers()
        }
    }

    private func dropReceivers(for transferId: String) {
        for (fileId, r) in receivers where r.transferId == transferId {
            try? r.handle.close()
            try? FileManager.default.removeItem(at: r.url)
            receivers.removeValue(forKey: fileId)
        }
    }

    // MARK: - Incoming messages

    public func handleMessage(_ message: ProtocolMessage, from peer: PeerConnection) {
        if case let .fileChunkBinary(fileId, offset, bytes) = message {
            queue.sync { self.writeChunk(fileId: fileId, offset: offset, data: bytes, from: peer) }
            return
        }
        if case let .fileChunk(fileId, offset, base64) = message {
            guard let data = Data(base64Encoded: base64) else { return }
            queue.sync { self.writeChunk(fileId: fileId, offset: offset, data: data, from: peer) }
            return
        }
        queue.async { [weak self] in
            guard let self = self else { return }
            switch message {
            case let .transferRequest(transferId, _, totalSize):
                self.handleTransferRequest(transferId: transferId, totalSize: totalSize, from: peer)
            case let .transferResponse(transferId, accepted):
                self.handleTransferResponse(transferId: transferId, accepted: accepted, from: peer)
            case let .fileMeta(transferId, fileId, name, size, _):
                self.handleFileMeta(transferId: transferId, fileId: fileId, name: name, size: size, from: peer)
            case let .fileComplete(fileId, sha):
                self.handleFileComplete(fileId: fileId, declared: sha, from: peer)
            case let .fileAck(fileId, verified):
                self.handleFileAck(fileId: fileId, verified: verified, from: peer)
            case let .progress(transferId, _, bytesReceived):
                if var item = self.activeItem(transferId, for: peer), item.isOutgoing {
                    item.bytesTransferred = max(item.bytesTransferred, bytesReceived)
                    self.activeTransfers[transferId] = item
                }
            case let .cancel(transferId):
                guard var item = self.activeItem(transferId, for: peer) else { return }
                self.activeTransfers.removeValue(forKey: transferId)
                self.pausedTransferIds.remove(transferId)
                item.state = .cancelled
                self.completedTransfers.insert(item, at: 0)
                self.persistCompletedTransfers()
                self.notifyDelegate(item)
                self.dropReceivers(for: transferId)
                self.outgoingPeers.removeValue(forKey: transferId)
                self.endActivityIfIdle()
            case let .pause(transferId):
                if var item = self.activeItem(transferId, for: peer), case .transferring = item.state {
                    self.pausedTransferIds.insert(transferId)
                    item.state = .paused(progress: item.progress)
                    item.speedBytesPerSec = 0
                    self.activeTransfers[transferId] = item
                    self.notifyDelegate(item)
                }
            case let .resume(transferId):
                if var item = self.activeItem(transferId, for: peer), case .paused = item.state {
                    self.pausedTransferIds.remove(transferId)
                    item.state = .transferring(progress: item.progress)
                    self.activeTransfers[transferId] = item
                    self.notifyDelegate(item)
                }
            default:
                break
            }
        }
    }

    private func handleTransferRequest(transferId: String, totalSize: Int64, from peer: PeerConnection) {
        guard peer.isAuthenticated, activeTransfers[transferId] == nil else {
            connectionManager.send(message: .transferResponse(transferId: transferId, accepted: false), to: peer)
            return
        }
        guard totalSize > 0 && totalSize <= Self.maxFileSize else {
            connectionManager.send(message: .transferResponse(transferId: transferId, accepted: false), to: peer)
            return
        }
        if let values = try? downloadDirectory.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]),
           let free = values.volumeAvailableCapacityForImportantUsage, free < totalSize + 100 * 1024 * 1024 {
            print("[Transfer] Not enough disk space for \(totalSize) bytes")
            connectionManager.send(message: .transferResponse(transferId: transferId, accepted: false), to: peer)
            return
        }
        let item = TransferItem(id: transferId, fileId: "", name: "Incoming file...", size: totalSize, isOutgoing: false,
                                state: .transferring(progress: 0), peerId: peer.deviceId, peerName: peer.deviceName)
        activeTransfers[transferId] = item
        beginActivity()
        notifyDelegate(item)
        connectionManager.send(message: .transferResponse(transferId: transferId, accepted: true), to: peer)
    }

    private func handleTransferResponse(transferId: String, accepted: Bool, from peer: PeerConnection) {
        // Only the first answer to our own request counts.
        guard var item = activeItem(transferId, for: peer), item.isOutgoing, item.state == .pending else { return }
        if accepted {
            item.state = .transferring(progress: 0)
            activeTransfers[transferId] = item
            notifyDelegate(item)
            guard let url = item.localURL else { return }
            outgoingPeers[transferId] = peer
            senderQueue.async { [weak self] in
                self?.streamFile(transferId: transferId, fileId: item.fileId, url: url, size: item.size, to: peer)
            }
        } else {
            item.state = .failed("Transfer declined by \(peer.deviceName)")
            activeTransfers.removeValue(forKey: transferId)
            outgoingPeers.removeValue(forKey: transferId)
            completedTransfers.insert(item, at: 0)
            persistCompletedTransfers()
            endActivityIfIdle()
            notifyDelegate(item)
        }
    }

    private func handleFileMeta(transferId: String, fileId: String, name: String, size: Int64, from peer: PeerConnection) {
        // A file may only follow a request that was accepted, and may not be bigger than announced.
        guard let accepted = activeItem(transferId, for: peer), !accepted.isOutgoing, accepted.localURL == nil,
              size > 0, size <= accepted.size, receivers[fileId] == nil else {
            connectionManager.send(message: .cancel(transferId: transferId), to: peer)
            return
        }
        let cleanName = FileStreamer.sanitizeFilename(name)
        do {
            let destURL = try FileStreamer.getSafeDestinationURL(baseDirectory: downloadDirectory, filename: cleanName)
            guard destURL.path.hasPrefix(downloadDirectory.path) else { throw FileStreamerError.invalidPath }
            FileManager.default.createFile(atPath: destURL.path, contents: nil)
            try? FileManager.default.setAttributes([.posixPermissions: 0o644], ofItemAtPath: destURL.path)
            let handle = try FileHandle(forWritingTo: destURL)
            receivers[fileId] = Receiver(transferId: transferId, peer: peer, url: destURL, handle: handle, expectedSize: size)
            beginActivity()
            let item = TransferItem(id: transferId, fileId: fileId, name: cleanName, size: size, isOutgoing: false,
                                    state: .transferring(progress: 0), localURL: destURL, peerId: peer.deviceId, peerName: peer.deviceName)
            activeTransfers[transferId] = item
            notifyDelegate(item)
        } catch {
            print("[Transfer] Cannot create \(cleanName): \(error.localizedDescription)")
            connectionManager.send(message: .cancel(transferId: transferId), to: peer)
            fail(transferId, reason: "Could not save the file: \(error.localizedDescription)")
        }
    }

    private func writeChunk(fileId: String, offset: Int64, data: Data, from peer: PeerConnection) {
        guard let r = receivers[fileId], r.peer === peer else { return }
        if r.received + Int64(data.count) > r.expectedSize || offset != r.received {
            print("[Transfer] Chunk out of order for \(r.url.lastPathComponent); aborting")
            connectionManager.send(message: .cancel(transferId: r.transferId), to: peer)
            fail(r.transferId, reason: "The file arrived damaged")
            return
        }
        do {
            try r.handle.write(contentsOf: data)
            r.hasher.update(data: data)
            r.received += Int64(data.count)
            r.windowBytes += Int64(data.count)
            let now = Date()
            if var item = activeTransfers[r.transferId] {
                item.bytesTransferred = r.received
                item.progress = r.expectedSize > 0 ? Double(r.received) / Double(r.expectedSize) : 0
                let window = now.timeIntervalSince(r.windowStart)
                if window >= 1 {
                    item.speedBytesPerSec = Double(r.windowBytes) / window
                    r.windowStart = now
                    r.windowBytes = 0
                }
                activeTransfers[r.transferId] = item
                if now.timeIntervalSince(r.lastNotify) >= 0.15 || r.received >= r.expectedSize {
                    r.lastNotify = now
                    notifyDelegate(item)
                }
            }
            if r.received - r.lastReported >= Self.progressReportBytes || r.received >= r.expectedSize {
                r.lastReported = r.received
                connectionManager.send(message: .progress(transferId: r.transferId, fileId: fileId, bytesReceived: r.received), to: peer)
            }
        } catch {
            print("[Transfer] Write failed: \(error.localizedDescription)")
            connectionManager.send(message: .cancel(transferId: r.transferId), to: peer)
            fail(r.transferId, reason: "Could not save the file: \(error.localizedDescription)")
        }
    }

    private func handleFileComplete(fileId: String, declared: String, from peer: PeerConnection) {
        guard let r = receivers[fileId], r.peer === peer else { return }
        receivers.removeValue(forKey: fileId)
        try? r.handle.close()
        let computed = r.hasher.finalize().map { String(format: "%02x", $0) }.joined()
        let verified = computed.lowercased() == declared.lowercased() && r.received == r.expectedSize
        connectionManager.send(message: .fileAck(fileId: fileId, verified: verified), to: r.peer)
        guard var item = activeTransfers.removeValue(forKey: r.transferId) else { endActivityIfIdle(); return }
        endActivityIfIdle()
        if verified {
            item.state = .completed
            item.progress = 1
            item.bytesTransferred = item.size
            completedTransfers.insert(item, at: 0)
            persistCompletedTransfers()
            notifyDelegate(item)
            DispatchQueue.main.async { [weak self] in
                guard let self = self else { return }
                self.delegate?.transferManager(self, didCompleteItem: item)
            }
        } else {
            try? FileManager.default.removeItem(at: r.url)
            item.state = .failed("Checksum mismatch")
            completedTransfers.insert(item, at: 0)
            persistCompletedTransfers()
            notifyDelegate(item)
            DispatchQueue.main.async { [weak self] in
                guard let self = self else { return }
                self.delegate?.transferManager(self, didFailItem: item, error: "Checksum mismatch")
            }
        }
    }

    private func handleFileAck(fileId: String, verified: Bool, from peer: PeerConnection) {
        guard let (tId, found) = activeTransfers.first(where: { $0.value.isOutgoing && $0.value.fileId == fileId }),
              activeItem(tId, for: peer) != nil else { return }
        var item = found
        activeTransfers.removeValue(forKey: tId)
        outgoingPeers.removeValue(forKey: tId)
        endActivityIfIdle()
        if verified {
            item.state = .completed
            item.progress = 1
            item.bytesTransferred = item.size
            completedTransfers.insert(item, at: 0)
            persistCompletedTransfers()
            notifyDelegate(item)
            DispatchQueue.main.async { [weak self] in
                guard let self = self else { return }
                self.delegate?.transferManager(self, didCompleteItem: item)
            }
        } else {
            item.state = .failed("Peer reported a checksum mismatch")
            completedTransfers.insert(item, at: 0)
            persistCompletedTransfers()
            notifyDelegate(item)
            DispatchQueue.main.async { [weak self] in
                guard let self = self else { return }
                self.delegate?.transferManager(self, didFailItem: item, error: "Peer checksum mismatch")
            }
        }
    }

    // MARK: - Sender loop

    private func streamFile(transferId: String, fileId: String, url: URL, size: Int64, to peer: PeerConnection) {
        do {
            let (declaredSize, mimeType) = try FileStreamer.getFileMetadata(url: url)
            connectionManager.send(message: .fileMeta(transferId: transferId, fileId: fileId, name: url.lastPathComponent, size: declaredSize, mimeType: mimeType), to: peer)

            let handle = try FileHandle(forReadingFrom: url)
            defer { try? handle.close() }

            var offset: Int64 = 0
            var hasher = SHA256()
            var lastNotify = Date()
            var windowStart = Date()
            var windowBytes: Int64 = 0
            // Keep a few chunks queued in the socket so the link never idles while we read the next one.
            let inFlightLimit = 6
            let inFlight = DispatchSemaphore(value: 0)
            for _ in 0..<inFlightLimit { inFlight.signal() }
            let sendFailed = ManagedAtomicFlag()

            while offset < declaredSize {
                while activeTransfers[transferId] != nil, queue.sync(execute: { pausedTransferIds.contains(transferId) }) {
                    usleep(100_000)
                }
                // Cancelled, or the other device went away.
                guard activeTransfers[transferId] != nil else {
                    queue.async { self.endActivityIfIdle() }
                    return
                }
                let readLength = min(Int(declaredSize - offset), Self.chunkSize)
                guard let chunk = try handle.read(upToCount: readLength), !chunk.isEmpty else { break }
                hasher.update(data: chunk)
                guard inFlight.wait(timeout: .now() + 30) == .success, !sendFailed.isSet else {
                    throw NSError(domain: "DexoLink", code: 500, userInfo: [NSLocalizedDescriptionKey: "Connection dropped during transfer"])
                }
                connectionManager.send(message: .fileChunkBinary(fileId: fileId, offset: offset, bytes: chunk), to: peer) { ok in
                    if !ok { sendFailed.set() }
                    inFlight.signal()
                }
                offset += Int64(chunk.count)
                windowBytes += Int64(chunk.count)

                let now = Date()
                queue.sync {
                    guard var item = activeTransfers[transferId] else { return }
                    item.bytesTransferred = offset
                    item.progress = declaredSize > 0 ? min(0.99, Double(offset) / Double(declaredSize)) : 0
                    let window = now.timeIntervalSince(windowStart)
                    if window >= 1 {
                        item.speedBytesPerSec = Double(windowBytes) / window
                        windowStart = now
                        windowBytes = 0
                    }
                    activeTransfers[transferId] = item
                    if now.timeIntervalSince(lastNotify) >= 0.15 || offset >= declaredSize {
                        lastNotify = now
                        notifyDelegate(item)
                    }
                }
            }

            for _ in 0..<inFlightLimit { _ = inFlight.wait(timeout: .now() + 30) }
            if sendFailed.isSet {
                throw NSError(domain: "DexoLink", code: 500, userInfo: [NSLocalizedDescriptionKey: "Connection dropped during transfer"])
            }
            let sha256 = hasher.finalize().map { String(format: "%02x", $0) }.joined()
            connectionManager.send(message: .fileComplete(fileId: fileId, sha256: sha256), to: peer)
            queue.async {
                self.pausedTransferIds.remove(transferId)
                if var item = self.activeTransfers[transferId] {
                    item.state = .verifying
                    self.activeTransfers[transferId] = item
                    self.notifyDelegate(item)
                }
            }
        } catch {
            print("[Transfer] Streaming failed: \(error.localizedDescription)")
            queue.async {
                guard self.activeTransfers[transferId] != nil else { return }
                self.connectionManager.send(message: .cancel(transferId: transferId), to: peer)
                self.fail(transferId, reason: error.localizedDescription)
            }
        }
    }

    private func notifyDelegate(_ item: TransferItem) {
        DispatchQueue.main.async { [weak self] in
            guard let self = self else { return }
            self.delegate?.transferManager(self, didUpdateItem: item)
        }
    }
}

final class ManagedAtomicFlag {
    private let lock = NSLock()
    private var value = false
    var isSet: Bool { lock.lock(); defer { lock.unlock() }; return value }
    func set() { lock.lock(); value = true; lock.unlock() }
}
