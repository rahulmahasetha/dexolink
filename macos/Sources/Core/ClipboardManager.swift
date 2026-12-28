import Foundation
#if os(macOS)
import AppKit
#elseif os(iOS)
import UIKit
#endif
import Networking
import CryptoKit

public enum ClipboardDirection {
    case disabled
    case sendOnly
    case receiveOnly
    case bidirectional
}

public struct ClipboardHistoryItem: Identifiable, Codable, Equatable {
    public let id: String
    public let text: String
    public let timestamp: Date
    public let isOutgoing: Bool

    public init(id: String = UUID().uuidString, text: String, timestamp: Date = Date(), isOutgoing: Bool) {
        self.id = id
        self.text = text
        self.timestamp = timestamp
        self.isOutgoing = isOutgoing
    }
}

public struct PendingClipboardItem: Codable, Equatable {
    public let id: String
    public let type: String // "text" or "image"
    public let text: String?
    public let filePath: String?
    public let mimeType: String
    public let hash: String
    public let totalBytes: Int64
    public let timestamp: Date

    public init(
        id: String = UUID().uuidString,
        type: String,
        text: String? = nil,
        filePath: String? = nil,
        mimeType: String = "text/plain",
        hash: String,
        totalBytes: Int64,
        timestamp: Date = Date()
    ) {
        self.id = id
        self.type = type
        self.text = text
        self.filePath = filePath
        self.mimeType = mimeType
        self.hash = hash
        self.totalBytes = totalBytes
        self.timestamp = timestamp
    }
}

public protocol ClipboardManagerDelegate: AnyObject {
    func clipboardManager(_ manager: ClipboardManager, didReceiveText text: String)
    func clipboardManager(_ manager: ClipboardManager, didSendText text: String)
    func clipboardManagerDidUpdateHistory(_ manager: ClipboardManager)
}

public extension ClipboardManagerDelegate {
    func clipboardManager(_ manager: ClipboardManager, didSendText text: String) {}
    func clipboardManagerDidUpdateHistory(_ manager: ClipboardManager) {}
}

private struct IncomingImageTransfer {
    let id: String
    let hash: String
    let mimeType: String
    let totalBytes: Int64
    let tempURL: URL
    let fileHandle: FileHandle
    var bytesReceived: Int64
}

public class ClipboardManager {
    public static let shared = ClipboardManager()
    public weak var delegate: ClipboardManagerDelegate?
    
    #if os(macOS)
    private let pasteboard = NSPasteboard.general
    #elseif os(iOS)
    private let pasteboard = UIPasteboard.general
    #endif
    private var lastChangeCount: Int
    private var lastSentHash: String = ""
    private var lastReceivedHash: String = ""
    private var lastSentText: String? = nil

    // MARK: - Loop-prevention: short-window dedup for in-flight protocol echo suppression only.
    // These use a SHORT 5-second TTL (not 60s), so a user who genuinely re-copies
    // the same text within 60s is no longer silently blocked.
    // The recentEventIds window is kept at 30s to suppress duplicate protocol deliveries
    // from Android (e.g. retransmits).
    private var recentHashes: [(String, Date)] = []
    private var recentEventIds: [(String, Date)] = []

    // MARK: - Timer (background, always-on when direction is active)
    //
    // Design: we use a single stored `Timer?`.  All reads/writes are on the main queue
    // (ClipboardManager is main-actor-affine by caller convention).
    // The timer is added to RunLoop.main with mode .common so it fires even during
    // UI event tracking (scrolling menus, etc.) — unlike the default .default mode
    // used by Timer.scheduledTimer.
    private var timer: Timer?

    private static let maxImageBytes: Int64 = 64 * 1024 * 1024
    private static let maxIncomingImages = 4

    private let historyKey = "com.dexolink.clipboard_history"
    private let enhancedClipboardKey = "com.dexolink.enhanced_clipboard_enabled"
    private let pendingQueueKey = "dexolink_clipboard_pending_queue"
    public private(set) var history: [ClipboardHistoryItem] = []
    public private(set) var pendingQueue: [PendingClipboardItem] = []

    private var activeIncomingImageTransfers: [String: IncomingImageTransfer] = [:]

    public var isEnhancedClipboardEnabled: Bool {
        get {
            UserDefaults.standard.bool(forKey: enhancedClipboardKey)
        }
        set {
            UserDefaults.standard.set(newValue, forKey: enhancedClipboardKey)
        }
    }
    
    public var direction: ClipboardDirection = .disabled {
        didSet {
            if direction == .sendOnly || direction == .bidirectional {
                startMonitoring()
                flushPendingQueue()
            } else {
                stopMonitoring()
            }
        }
    }
    
    private var sequenceNumber: Int = 0
    private var connectionManager: ConnectionManager?
    
    // App-activation observer: resets adaptive polling to fast cadence when
    // the user switches to a new app, ensuring fresh clipboard is caught quickly.
    private var appActivationObserver: NSObjectProtocol?
    private var idleCheckCount: Int = 0
    
    public init() {
        self.lastChangeCount = pasteboard.changeCount
        loadHistory()
        loadPendingQueue()
    }

    public func getDeviceId() -> String {
        if let saved = UserDefaults.standard.string(forKey: "dexolink_mac_device_id"), !saved.isEmpty {
            return saved
        }
        let newId = UUID().uuidString
        UserDefaults.standard.set(newId, forKey: "dexolink_mac_device_id")
        return newId
    }

    // MARK: - Pending Queue Persistence & Flush (Safe Reconnection)

    private func loadPendingQueue() {
        guard let data = UserDefaults.standard.data(forKey: pendingQueueKey),
              let list = try? JSONDecoder().decode([PendingClipboardItem].self, from: data) else {
            return
        }
        self.pendingQueue = list
    }

    private func persistPendingQueue() {
        if let data = try? JSONEncoder().encode(Array(pendingQueue.prefix(15))) {
            UserDefaults.standard.set(data, forKey: pendingQueueKey)
        }
    }

    private func enqueuePending(_ item: PendingClipboardItem) {
        if pendingQueue.contains(where: { $0.id == item.id || (!item.hash.isEmpty && $0.hash == item.hash) }) {
            return
        }
        pendingQueue.append(item)
        if pendingQueue.count > 15 {
            let removed = pendingQueue.removeFirst()
            if let path = removed.filePath {
                try? FileManager.default.removeItem(atPath: path)
            }
        }
        persistPendingQueue()
    }

    public func removePendingItem(id: String?, hash: String?) {
        var removed = false
        pendingQueue.removeAll { item in
            let matchesId = (id != nil && !id!.isEmpty && item.id == id)
            let matchesHash = (hash != nil && !hash!.isEmpty && item.hash == hash)
            if matchesId || matchesHash {
                removed = true
                if let path = item.filePath {
                    try? FileManager.default.removeItem(atPath: path)
                }
                return true
            }
            return false
        }
        if removed {
            persistPendingQueue()
            print("[macOS Clipboard] Acknowledged and removed pending item (id: \(id ?? "n/a"), hash: \(hash?.prefix(8) ?? "n/a"))")
        }
    }

    public func flushPendingQueue() {
        guard connectionManager?.state.isConnected == true else { return }
        guard direction == .sendOnly || direction == .bidirectional else { return }
        guard !pendingQueue.isEmpty else { return }

        print("[macOS Clipboard Flush] Retrying \(pendingQueue.count) pending clipboard item(s) to Android...")
        let originId = getDeviceId()
        for item in pendingQueue {
            if item.type == "text", let text = item.text {
                sequenceNumber += 1
                let msg = ProtocolMessage.clipboardPush(
                    sequenceNumber: sequenceNumber,
                    content: text,
                    id: item.id,
                    hash: item.hash,
                    originDeviceId: originId,
                    timestamp: Int64(item.timestamp.timeIntervalSince1970 * 1000)
                )
                connectionManager?.send(message: msg)
                print("[macOS Clipboard Flush] Re-sent text to Android (\(text.count) chars, hash: \(item.hash.prefix(8)))")
            } else if item.type == "image", let path = item.filePath {
                let url = URL(fileURLWithPath: path)
                if FileManager.default.fileExists(atPath: path) {
                    streamImageFile(fileURL: url, id: item.id, hash: item.hash, originId: originId, mimeType: item.mimeType, totalBytes: item.totalBytes)
                    print("[macOS Clipboard Flush] Re-streaming image to Android (\(item.totalBytes) bytes, hash: \(item.hash.prefix(8)))")
                }
            }
        }
    }

    // MARK: - Loop Prevention Cache
    //
    // IMPORTANT: `recentHashes` is used ONLY for in-flight echo suppression (e.g. preventing
    // the Mac from echoing back a just-received Android clipboard push). It uses a SHORT TTL
    // of 5 seconds — enough to suppress a network echo, short enough that a user re-copying
    // the same content immediately after isn't blocked.
    //
    // `recentEventIds` has a 30s TTL to suppress duplicate protocol deliveries (Android
    // retransmit before receiving ACK), but NOT to block user-initiated re-syncs.

    private static let hashTTL: TimeInterval = 5.0
    private static let eventIdTTL: TimeInterval = 30.0

    private func recordSeen(id: String, hash: String) {
        let now = Date()
        recentHashes.removeAll { now.timeIntervalSince($0.1) > ClipboardManager.hashTTL }
        recentEventIds.removeAll { now.timeIntervalSince($0.1) > ClipboardManager.eventIdTTL }
        if !hash.isEmpty {
            recentHashes.append((hash, now))
            if recentHashes.count > 50 { recentHashes.removeFirst() }
        }
        if !id.isEmpty {
            recentEventIds.append((id, now))
            if recentEventIds.count > 50 { recentEventIds.removeFirst() }
        }
    }

    private func isRecentHash(_ hash: String) -> Bool {
        guard !hash.isEmpty else { return false }
        let now = Date()
        recentHashes.removeAll { now.timeIntervalSince($0.1) > ClipboardManager.hashTTL }
        return recentHashes.contains { $0.0 == hash }
    }

    private func isRecentId(_ id: String) -> Bool {
        guard !id.isEmpty else { return false }
        let now = Date()
        recentEventIds.removeAll { now.timeIntervalSince($0.1) > ClipboardManager.eventIdTTL }
        return recentEventIds.contains { $0.0 == id }
    }
    
    private func loadHistory() {
        guard let data = UserDefaults.standard.data(forKey: historyKey),
              let list = try? JSONDecoder().decode([ClipboardHistoryItem].self, from: data) else {
            return
        }
        self.history = list
    }

    private func persistHistory() {
        if let data = try? JSONEncoder().encode(Array(history.prefix(50))) {
            UserDefaults.standard.set(data, forKey: historyKey)
        }
        DispatchQueue.main.async { [weak self] in
            guard let self = self else { return }
            self.delegate?.clipboardManagerDidUpdateHistory(self)
        }
    }

    public func addToHistory(text: String, isOutgoing: Bool) {
        if let first = history.first, first.text == text {
            return
        }
        let item = ClipboardHistoryItem(text: text, isOutgoing: isOutgoing)
        history.insert(item, at: 0)
        if history.count > 50 {
            history = Array(history.prefix(50))
        }
        persistHistory()
    }

    public func deleteItem(id: String) {
        history.removeAll(where: { $0.id == id })
        persistHistory()
    }

    public func deleteItems(ids: Set<String>) {
        history.removeAll(where: { ids.contains($0.id) })
        persistHistory()
    }

    public func clearHistory() {
        history.removeAll()
        persistHistory()
    }
    
    public func setConnectionManager(_ manager: ConnectionManager?) {
        self.connectionManager = manager
    }

    /// Writes text to the general pasteboard with support for Enhanced Clipboard (plain + HTML representations).
    ///
    /// Moves the change-count baseline past our own write, so the polling timer doesn't send it back.
    public func applyTextToPasteboard(_ text: String) {
        #if os(macOS)
        pasteboard.clearContents()
        if isEnhancedClipboardEnabled {
            let sanitized = EnhancedClipboardHelper.sanitizePlainText(text)
            let html = EnhancedClipboardHelper.toHtmlRepresentation(sanitized)
            pasteboard.declareTypes([.string, .html], owner: nil)
            let strSuccess = pasteboard.setString(sanitized, forType: .string)
            let htmlSuccess = pasteboard.setString(html, forType: .html)
            print("[macOS Clipboard Applied] Enhanced multi-MIME applied (string: \(strSuccess), html: \(htmlSuccess))")
        } else {
            let success = pasteboard.setString(text, forType: .string)
            if success {
                print("[macOS Clipboard Applied] Successfully wrote text to NSPasteboard (\(text.count) chars)")
            } else {
                print("[macOS Clipboard Error] NSPasteboard.setString returned false")
            }
        }
        #elseif os(iOS)
        if isEnhancedClipboardEnabled {
            let sanitized = EnhancedClipboardHelper.sanitizePlainText(text)
            let html = EnhancedClipboardHelper.toHtmlRepresentation(sanitized)
            pasteboard.string = sanitized
            pasteboard.setValue(html, forPasteboardType: "public.html")
            print("[iOS Clipboard Applied] Enhanced multi-MIME applied")
        } else {
            pasteboard.string = text
            print("[iOS Clipboard Applied] Successfully wrote text to UIPasteboard")
        }
        #endif
        // Mark the new changeCount as ours so the polling timer skips it
        self.lastChangeCount = pasteboard.changeCount
    }
    
    // MARK: - Monitoring Lifecycle

    private func startMonitoring() {
        // The direction is set again on every connection event. Moving the baseline each time
        // would skip whatever the user copied since the last check.
        if timer != nil { return }

        // Sync the baseline change count so we don't immediately fire on existing content
        self.lastChangeCount = pasteboard.changeCount
        
        #if os(macOS)
        if appActivationObserver == nil {
            appActivationObserver = NSWorkspace.shared.notificationCenter.addObserver(
                forName: NSWorkspace.didActivateApplicationNotification,
                object: nil,
                queue: .main
            ) { [weak self] _ in
                // User switched to a new app — the clipboard may have been updated.
                // Reset idle counter and ramp the poller back to the fast cadence.
                self?.idleCheckCount = 0
                self?.rescheduleTimer(fast: true)
                self?.checkForChanges()
            }
        }
        #elseif os(iOS)
        if appActivationObserver == nil {
            appActivationObserver = NotificationCenter.default.addObserver(
                forName: UIApplication.didBecomeActiveNotification,
                object: nil,
                queue: .main
            ) { [weak self] _ in
                self?.idleCheckCount = 0
                self?.rescheduleTimer(fast: true)
                self?.checkForChanges()
            }
        }
        #endif

        // Install the timer immediately (on main RunLoop, .common mode so it fires
        // even during menu-tracking, popover animations, etc.)
        rescheduleTimer(fast: true)
    }
    
    private func stopMonitoring() {
        // Cancel the timer synchronously before releasing the observer.
        // Because this is always called on the main queue, there is no race between
        // the timer callback and this teardown path.
        cancelTimer()

        #if os(macOS)
        if let observer = appActivationObserver {
            NSWorkspace.shared.notificationCenter.removeObserver(observer)
            appActivationObserver = nil
        }
        #elseif os(iOS)
        if let observer = appActivationObserver {
            NotificationCenter.default.removeObserver(observer)
            appActivationObserver = nil
        }
        #endif
    }

    // MARK: - Timer Management (main-thread only)

    /// Cancels the current polling timer.
    private func cancelTimer() {
        timer?.invalidate()
        timer = nil
    }

    /// Replaces the current polling timer with a new one at the given cadence.
    ///
    /// - Uses `RunLoop.main.add(_:forMode:)` with `.common` so the timer fires even
    ///   during modal/event-tracking run loop modes (scrolling, menu tracking, etc.).
    /// - Called exclusively on the main thread — no dispatch needed here.
    private func rescheduleTimer(fast: Bool) {
        // Guard: only run when monitoring is desired
        guard direction == .sendOnly || direction == .bidirectional else { return }

        cancelTimer()

        let interval: TimeInterval = fast ? 0.25 : 0.75
        let tolerance: TimeInterval = fast ? 0.05 : 0.2

        let t = Timer(timeInterval: interval, repeats: true) { [weak self] _ in
            self?.timerFired(fast: fast)
        }
        t.tolerance = tolerance
        RunLoop.main.add(t, forMode: .common)
        self.timer = t

    }

    /// Called each time the polling timer fires.
    private func timerFired(fast: Bool) {
        let currentCount = pasteboard.changeCount
        guard currentCount != lastChangeCount else {
            // No change — increment idle counter and throttle if needed
            idleCheckCount += 1
            if fast && idleCheckCount > 240 {
                rescheduleTimer(fast: false)
            }
            return
        }

        let hadChange = checkForChanges()
        if hadChange {
            idleCheckCount = 0
            if !fast {
                // Activity detected while in slow mode → ramp back to fast
                rescheduleTimer(fast: true)
            }
        } else {
            idleCheckCount += 1
            if fast && idleCheckCount > 240 {
                rescheduleTimer(fast: false)
            }
        }
    }
    
    /// Password managers mark what they copy as concealed. It still syncs, but isn't stored or shown.
    private var isPasteboardConcealed: Bool {
        #if os(macOS)
        let marks: Set<String> = ["org.nspasteboard.ConcealedType", "org.nspasteboard.TransientType"]
        return pasteboard.types?.contains(where: { marks.contains($0.rawValue) }) == true
        #else
        return false
        #endif
    }

    @discardableResult
    private func checkForChanges() -> Bool {
        guard direction == .sendOnly || direction == .bidirectional else { return false }
        guard connectionManager?.state.isConnected == true else { return false }
        
        let currentCount = pasteboard.changeCount
        if currentCount != lastChangeCount {
            lastChangeCount = currentCount
            
            #if os(macOS)
            // Check for image copying first (PNG / TIFF)
            if let pngData = pasteboard.data(forType: .png) {
                if handleImageChange(data: pngData, mimeType: "image/png") {
                    return true
                }
            } else if let tiffData = pasteboard.data(forType: .tiff),
                      let rep = NSBitmapImageRep(data: tiffData),
                      let png = rep.representation(using: .png, properties: [:]) {
                if handleImageChange(data: png, mimeType: "image/png") {
                    return true
                }
            }
            
            let clipboardString = pasteboard.string(forType: .string)
            #elseif os(iOS)
            let clipboardString = pasteboard.string
            #else
            let clipboardString: String? = nil
            #endif
            
            if let text = clipboardString, !text.isEmpty {
                let textData = Data(text.utf8)
                if textData.count > 1024 * 1024 {
                    return false
                }
                
                let hash = computeHash(text)
                
                // Do not re-send if content is identical to what we just transmitted
                if text != lastSentText {
                    lastSentText = text
                    lastSentHash = hash
                    recordSeen(id: "", hash: hash)
                    sendClipboardText(text)
                    return true
                }
            }
        }
        return false
    }

    private func handleImageChange(data: Data, mimeType: String) -> Bool {
        guard data.count > 0 && data.count <= 50 * 1024 * 1024 else { return false }
        let hash = computeHash(data)
        if hash != lastSentHash {
            lastSentHash = hash
            recordSeen(id: "", hash: hash)
            sendClipboardImage(data: data, mimeType: mimeType, hash: hash)
            return true
        }
        return false
    }
    
    private func sendClipboardText(_ text: String) {
        sequenceNumber += 1
        let textToSend = isEnhancedClipboardEnabled ? EnhancedClipboardHelper.sanitizePlainText(text) : text
        let hash = computeHash(textToSend)
        let eventId = UUID().uuidString
        let originId = getDeviceId()
        
        // Privacy: Never log clipboard contents
        print("[macOS Clipboard Detect] Local pasteboard copied (\(textToSend.count) chars, hash: \(hash.prefix(8)), seq: \(sequenceNumber))")
        print("[macOS Clipboard Send] Transmitting to Android (mode: \(direction))...")
        let concealed = isPasteboardConcealed
        if !concealed {
            addToHistory(text: textToSend, isOutgoing: true)

            let pendingItem = PendingClipboardItem(
                id: eventId,
                type: "text",
                text: textToSend,
                hash: hash,
                totalBytes: Int64(Data(textToSend.utf8).count)
            )
            enqueuePending(pendingItem)
        }

        let message = ProtocolMessage.clipboardPush(
            sequenceNumber: sequenceNumber,
            content: textToSend,
            id: eventId,
            hash: hash,
            originDeviceId: originId,
            timestamp: Int64(Date().timeIntervalSince1970 * 1000)
        )
        connectionManager?.send(message: message)
        DispatchQueue.main.async { [weak self] in
            guard let self = self else { return }
            self.delegate?.clipboardManager(self, didSendText: concealed ? "Hidden text" : textToSend)
        }
    }

    private func sendClipboardImage(data: Data, mimeType: String, hash: String) {
        let eventId = UUID().uuidString
        let originId = getDeviceId()
        let tempURL = FileManager.default.temporaryDirectory.appendingPathComponent("dexolink_clip_\(eventId).png")
        try? data.write(to: tempURL)

        let pendingItem = PendingClipboardItem(
            id: eventId,
            type: "image",
            filePath: tempURL.path,
            mimeType: mimeType,
            hash: hash,
            totalBytes: Int64(data.count)
        )
        enqueuePending(pendingItem)
        addToHistory(text: "[Image: \(data.count / 1024) KB]", isOutgoing: true)

        print("[macOS Clipboard Image Detect] Local pasteboard copied image (\(data.count) bytes, hash: \(hash.prefix(8)))")
        streamImageFile(fileURL: tempURL, id: eventId, hash: hash, originId: originId, mimeType: mimeType, totalBytes: Int64(data.count))
    }

    private func streamImageFile(fileURL: URL, id: String, hash: String, originId: String, mimeType: String, totalBytes: Int64) {
        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            guard let self = self, let handle = try? FileHandle(forReadingFrom: fileURL) else { return }
            defer { try? handle.close() }

            let meta = ProtocolMessage.clipboardImageMeta(
                id: id,
                hash: hash,
                originDeviceId: originId,
                mimeType: mimeType,
                totalBytes: totalBytes,
                width: 0,
                height: 0
            )
            self.connectionManager?.send(message: meta)

            let chunkSize = 65536 // 64 KB memory-safe chunking
            var offset: Int64 = 0
            while true {
                let chunkData = handle.readData(ofLength: chunkSize)
                if chunkData.isEmpty { break }
                let base64 = chunkData.base64EncodedString()
                let chunkMsg = ProtocolMessage.clipboardImageChunk(id: id, offset: offset, data: base64)
                self.connectionManager?.send(message: chunkMsg)
                offset += Int64(chunkData.count)
            }

            let completeMsg = ProtocolMessage.clipboardImageComplete(id: id, hash: hash)
            self.connectionManager?.send(message: completeMsg)
            print("[macOS Clipboard Image Stream] Finished streaming chunks to Android (hash: \(hash.prefix(8)))")
        }
    }
    
    public func handleMessage(_ message: ProtocolMessage) {
        switch message {
        case let .clipboardPush(seq, content, id, incomingHash, originDeviceId, _):
            let eventId = id ?? UUID().uuidString
            let hash = incomingHash ?? computeHash(content)
            let myDeviceId = getDeviceId()

            // Loop prevention: check origin
            if let origin = originDeviceId, !origin.isEmpty, origin == myDeviceId || origin == Host.current().localizedName {
                print("[macOS Clipboard Loop Prevention] Dropped echo originating from this Mac")
                return
            }

            print("[macOS Clipboard Receive] Received text payload (seq: \(seq), chars: \(content.count), mode: \(direction))")
            guard direction == .receiveOnly || direction == .bidirectional else {
                print("[macOS Clipboard Sync] Dropped push: direction is \(direction), reverse sync prohibited")
                let ack = ProtocolMessage.clipboardAck(sequenceNumber: seq, id: eventId, hash: hash, originDeviceId: myDeviceId)
                self.connectionManager?.send(message: ack)
                return
            }
            
            // Check if current pasteboard already has this exact content
            #if os(macOS)
            let currentPasteboardText = pasteboard.string(forType: .string)
            #elseif os(iOS)
            let currentPasteboardText = pasteboard.string
            #else
            let currentPasteboardText: String? = nil
            #endif

            if currentPasteboardText == content {
                print("[macOS Clipboard Receive] Pasteboard already has received text, sending ACK")
                let ack = ProtocolMessage.clipboardAck(sequenceNumber: seq, id: eventId, hash: hash, originDeviceId: myDeviceId)
                self.connectionManager?.send(message: ack)
                return
            }

            self.lastSentText = content
            lastReceivedHash = hash
            recordSeen(id: eventId, hash: hash)
            let storedText = isEnhancedClipboardEnabled ? EnhancedClipboardHelper.sanitizePlainText(content) : content
            addToHistory(text: storedText, isOutgoing: false)
            
            DispatchQueue.main.async {
                self.applyTextToPasteboard(content)
                self.delegate?.clipboardManager(self, didReceiveText: storedText)
                
                let ack = ProtocolMessage.clipboardAck(sequenceNumber: seq, id: eventId, hash: hash, originDeviceId: myDeviceId)
                self.connectionManager?.send(message: ack)
            }

        case let .clipboardImageMeta(id, hash, originDeviceId, mimeType, totalBytes, _, _):
            let myDeviceId = getDeviceId()
            if originDeviceId == myDeviceId || originDeviceId == Host.current().localizedName {
                print("[macOS Clipboard Loop Prevention] Dropped image echo originating from this Mac")
                return
            }
            guard direction == .receiveOnly || direction == .bidirectional else {
                let ack = ProtocolMessage.clipboardAck(sequenceNumber: 0, id: id, hash: hash, originDeviceId: myDeviceId)
                self.connectionManager?.send(message: ack)
                return
            }
            if isRecentId(id) {
                print("[macOS Clipboard Loop Prevention] Ignored duplicate image meta (id: \(id))")
                let ack = ProtocolMessage.clipboardAck(sequenceNumber: 0, id: id, hash: hash, originDeviceId: myDeviceId)
                self.connectionManager?.send(message: ack)
                return
            }

            // The id becomes part of a file name, so it must not be able to point anywhere else.
            guard id.count <= 64, !id.isEmpty, id.allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "-" || $0 == "_") }),
                  totalBytes > 0, totalBytes <= Self.maxImageBytes else {
                print("[macOS Clipboard Image Error] Refused image with an invalid id or size")
                return
            }
            // Images that never finished (the connection dropped) must not add up.
            while activeIncomingImageTransfers.count >= Self.maxIncomingImages, let stale = activeIncomingImageTransfers.keys.first {
                dropIncomingImage(stale)
            }

            let tempURL = FileManager.default.temporaryDirectory.appendingPathComponent("incoming_clip_\(id).tmp")
            try? FileManager.default.removeItem(at: tempURL)
            FileManager.default.createFile(atPath: tempURL.path, contents: nil)
            guard let handle = try? FileHandle(forWritingTo: tempURL) else { return }

            activeIncomingImageTransfers[id] = IncomingImageTransfer(
                id: id,
                hash: hash,
                mimeType: mimeType,
                totalBytes: totalBytes,
                tempURL: tempURL,
                fileHandle: handle,
                bytesReceived: 0
            )
            print("[macOS Clipboard Image Meta] Incoming image from Android (\(totalBytes) bytes, hash: \(hash.prefix(8)))")

        case let .clipboardImageChunk(id, offset, data):
            guard var transfer = activeIncomingImageTransfers[id] else { return }
            guard let chunkData = Data(base64Encoded: data) else { return }
            guard offset >= 0, offset <= transfer.totalBytes - Int64(chunkData.count) else {
                print("[macOS Clipboard Image Error] Chunk outside the announced size")
                dropIncomingImage(id)
                return
            }
            try? transfer.fileHandle.seek(toOffset: UInt64(offset))
            try? transfer.fileHandle.write(contentsOf: chunkData)
            transfer.bytesReceived += Int64(chunkData.count)
            activeIncomingImageTransfers[id] = transfer

        case let .clipboardImageComplete(id, hash):
            guard let transfer = activeIncomingImageTransfers.removeValue(forKey: id) else { return }
            try? transfer.fileHandle.close()

            guard let fileData = try? Data(contentsOf: transfer.tempURL) else {
                try? FileManager.default.removeItem(at: transfer.tempURL)
                return
            }
            let actualHash = computeHash(fileData)
            guard actualHash.caseInsensitiveCompare(hash) == .orderedSame else {
                print("[macOS Clipboard Image Error] Hash mismatch on image receipt! Expected: \(hash.prefix(8)), actual: \(actualHash.prefix(8))")
                try? FileManager.default.removeItem(at: transfer.tempURL)
                return
            }

            lastReceivedHash = hash
            recordSeen(id: id, hash: hash)
            addToHistory(text: "[Image: \(fileData.count / 1024) KB]", isOutgoing: false)

            DispatchQueue.main.async { [weak self] in
                guard let self = self else { return }
                #if os(macOS)
                self.pasteboard.clearContents()
                self.pasteboard.setData(fileData, forType: .png)
                self.lastChangeCount = self.pasteboard.changeCount
                print("[macOS Clipboard Image Applied] Image set to NSPasteboard (\(fileData.count) bytes)")
                #endif

                let ack = ProtocolMessage.clipboardAck(sequenceNumber: 0, id: id, hash: hash, originDeviceId: self.getDeviceId())
                self.connectionManager?.send(message: ack)
                try? FileManager.default.removeItem(at: transfer.tempURL)
            }
            
        case let .clipboardAck(seq, id, hash, _):
            print("[macOS Clipboard ACK] Push acknowledged by peer (seq: \(seq), id: \(id ?? "n/a"), hash: \(hash?.prefix(8) ?? "n/a"))")
            removePendingItem(id: id, hash: hash)
            
        default:
            break
        }
    }
    
    private func dropIncomingImage(_ id: String) {
        guard let transfer = activeIncomingImageTransfers.removeValue(forKey: id) else { return }
        try? transfer.fileHandle.close()
        try? FileManager.default.removeItem(at: transfer.tempURL)
    }

    private func computeHash(_ text: String) -> String {
        let hash = SHA256.hash(data: Data(text.utf8))
        return hash.map { String(format: "%02x", $0) }.joined()
    }

    private func computeHash(_ data: Data) -> String {
        let hash = SHA256.hash(data: data)
        return hash.map { String(format: "%02x", $0) }.joined()
    }
}
