import Foundation
import Network
import Security
import Utilities

public enum ConnectionState {
    case disconnected
    case connecting
    case connected
    case authenticated
    case transferring
    case failed(Error)

    public var isConnected: Bool {
        switch self {
        case .connected, .authenticated, .transferring:
            return true
        default:
            return false
        }
    }
}

public struct PeerInfo: Identifiable, Equatable {
    public let id: String
    public var deviceId: String
    public var deviceName: String
    public var address: String
    public var isIncoming: Bool
    public var isAuthenticated: Bool
    public var platform: String
    public var caps: [String]
    public var latencyMs: Int?
    public var fingerprint: String

    public func supports(_ cap: String) -> Bool { caps.contains(cap) }
}

public extension ProtocolMessage {
    /// Messages allowed before a device has proven that it is a paired one.
    var isHandshake: Bool {
        switch self {
        case .hello, .helloAck, .pairRequest, .pairResponse, .ping, .pong, .error, .disconnect:
            return true
        default:
            return false
        }
    }
}

public final class PeerConnection {
    public let id: String = UUID().uuidString
    public let connection: NWConnection
    public let isIncoming: Bool
    public var deviceId: String = ""
    public var deviceName: String = ""
    public var platform: String = ""
    public var caps: [String] = []
    public var isAuthenticated = false
    public var isPairing = false
    public var fingerprint: String = ""
    /// True while a pairing request we sent is waiting for its answer.
    public var pairRequestSent = false
    /// True when the user asked for this connection; only then may we ask the device to pair.
    public let userInitiated: Bool
    /// True when we dialled to reach a device that is already paired.
    public let expectsPairedDevice: Bool
    public let openedAt = Date()
    public var lastReceived = Date()
    var unansweredPings = 0
    public var pingSentAt: Date?
    public var latencyMs: Int?
    public var isReady = false
    var goodbyeSent = false
    var buffer = Data()
    var inflightBulk = 0

    init(connection: NWConnection, isIncoming: Bool, userInitiated: Bool = false, expectsPairedDevice: Bool = false) {
        self.connection = connection
        self.isIncoming = isIncoming
        self.userInitiated = userInitiated
        self.expectsPairedDevice = expectsPairedDevice
    }

    public var address: String {
        if case let .hostPort(host, _) = connection.endpoint { return PeerConnection.plainAddress(host) }
        return "\(connection.endpoint)"
    }

    /// The address without the interface suffix macOS adds ("192.168.1.5%en0").
    static func plainAddress(_ host: NWEndpoint.Host) -> String {
        String("\(host)".split(separator: "%", maxSplits: 1).first ?? "")
    }

    public func supports(_ cap: String) -> Bool { caps.contains(cap) }

    public var info: PeerInfo {
        PeerInfo(id: id, deviceId: deviceId, deviceName: deviceName, address: address, isIncoming: isIncoming,
                 isAuthenticated: isAuthenticated, platform: platform, caps: caps, latencyMs: latencyMs, fingerprint: fingerprint)
    }
}

public protocol ConnectionManagerDelegate: AnyObject {
    func connectionManager(_ manager: ConnectionManager, didChangeState state: ConnectionState)
    func connectionManager(_ manager: ConnectionManager, didReceiveMessage message: ProtocolMessage, from peer: PeerConnection)
    func connectionManager(_ manager: ConnectionManager, peerDidConnect peer: PeerConnection)
    func connectionManager(_ manager: ConnectionManager, peerDidDisconnect peer: PeerConnection, reason: String?)
    func connectionManagerPeersDidChange(_ manager: ConnectionManager)
}

public extension ConnectionManagerDelegate {
    func connectionManager(_ manager: ConnectionManager, peerDidConnect peer: PeerConnection) {}
    func connectionManager(_ manager: ConnectionManager, peerDidDisconnect peer: PeerConnection, reason: String?) {}
    func connectionManagerPeersDidChange(_ manager: ConnectionManager) {}
}

public class ConnectionManager {
    public static let maxInflightBulk = 4
    public static let errorIdentityMismatch = 4010
    public static let errorSingleDevice = 4011

    private static let connectTimeout: TimeInterval = 10
    private static let maxUnauthenticatedPeers = 8
    private static let maxUnauthenticatedFrame = 2 * 1024 * 1024
    private static let unauthenticatedLifetime: TimeInterval = 60
    private static let pairingLifetime: TimeInterval = 180

    private let codec = ProtocolCodec()
    private let queue = DispatchQueue(label: "com.macdroid.connection")

    // Changed on `queue`, but read from the UI and the transfer queue as well. A lock (instead of
    // queue.sync) keeps those reads safe without the two queues ever waiting for each other.
    private let tableLock = NSLock()
    private var peerTable: [String: PeerConnection] = [:]
    private var routeTable: [String: String] = [:]
    private var primaryPeerId: String?

    private var peers: [String: PeerConnection] {
        get { tableLock.lock(); defer { tableLock.unlock() }; return peerTable }
        set { tableLock.lock(); defer { tableLock.unlock() }; peerTable = newValue }
    }
    private var streamRoutes: [String: String] {
        get { tableLock.lock(); defer { tableLock.unlock() }; return routeTable }
        set { tableLock.lock(); defer { tableLock.unlock() }; routeTable = newValue }
    }
    private var primaryId: String? {
        get { tableLock.lock(); defer { tableLock.unlock() }; return primaryPeerId }
        set { tableLock.lock(); defer { tableLock.unlock() }; primaryPeerId = newValue }
    }
    private var heartbeat: DispatchSourceTimer?

    public weak var delegate: ConnectionManagerDelegate?
    public var requireTLS = true

    public private(set) var state: ConnectionState = .disconnected {
        didSet {
            DispatchQueue.main.async { [weak self] in
                guard let self = self else { return }
                self.delegate?.connectionManager(self, didChangeState: self.state)
            }
        }
    }

    public var isIncoming: Bool { primary?.isIncoming ?? false }

    public init() {
        startHeartbeat()
    }

    // MARK: - Peer access

    public var primary: PeerConnection? {
        let current = peers
        if let id = primaryId, let p = current[id], p.isAuthenticated || p.isPairing { return p }
        return current.values.first(where: { $0.isAuthenticated }) ?? current.values.first
    }

    public var connectedPeers: [PeerInfo] {
        peers.values.filter { $0.isReady }.map { $0.info }
    }

    public var authenticatedPeers: [PeerInfo] {
        connectedPeers.filter { $0.isAuthenticated }
    }

    public func peer(forDevice deviceId: String) -> PeerConnection? {
        let matching = peers.values.filter { $0.deviceId == deviceId && $0.isReady }
        return matching.first(where: { $0.isAuthenticated }) ?? matching.first
    }

    public func peer(withId id: String) -> PeerConnection? {
        peers[id]
    }

    public func isConnected(toDevice deviceId: String) -> Bool {
        peer(forDevice: deviceId)?.isAuthenticated == true
    }

    public func makePrimary(_ peer: PeerConnection) {
        queue.async { [weak self] in
            self?.primaryId = peer.id
            self?.refreshState()
        }
    }

    public func bindStream(_ streamId: String, to peer: PeerConnection) {
        tableLock.lock(); defer { tableLock.unlock() }
        routeTable[streamId] = peer.id
    }

    public func unbindStream(_ streamId: String) {
        tableLock.lock(); defer { tableLock.unlock() }
        routeTable.removeValue(forKey: streamId)
    }

    public func peerForStream(_ streamId: String) -> PeerConnection? {
        streamRoutes[streamId].flatMap { peers[$0] }
    }

    // MARK: - Connecting

    /// - Parameters:
    ///   - userInitiated: false for automatic reconnects, which never ask a device to pair.
    ///   - expectsPaired: the user picked a paired phone, so nobody else may answer in its place.
    public func connect(to endpoint: NWEndpoint, userInitiated: Bool = true, expectsPaired: Bool = false) {
        queue.async { [weak self] in
            guard let self = self else { return }
            for existing in Array(self.peers.values) {
                if !existing.isReady {
                    if existing.connection.endpoint == endpoint { return }
                    continue
                }
                guard case let .hostPort(host, _) = endpoint, existing.address == PeerConnection.plainAddress(host) else { continue }
                if existing.isAuthenticated || existing.isPairing || !userInitiated { return }
                // The user is trying again on a connection that never got paired: start it over.
                self.close(existing, reason: "reconnecting")
            }
            guard let params = self.makeParameters(server: false) else { return }
            let connection = NWConnection(to: endpoint, using: params)
            let peer = PeerConnection(connection: connection, isIncoming: false, userInitiated: userInitiated, expectsPairedDevice: expectsPaired)
            self.register(peer)
            if self.peers.count == 1 { self.state = .connecting }
            connection.start(queue: self.queue)
        }
    }

    public func accept(connection: NWConnection) {
        queue.async { [weak self] in
            guard let self = self else { return }
            guard self.peers.values.filter({ $0.isIncoming && !$0.isAuthenticated }).count < Self.maxUnauthenticatedPeers else {
                connection.cancel()
                return
            }
            let peer = PeerConnection(connection: connection, isIncoming: true)
            self.register(peer)
            if self.peers.count == 1 { self.state = .connecting }
            connection.start(queue: self.queue)
        }
    }

    public func listenerParameters() -> NWParameters? {
        makeParameters(server: true)
    }

    private func makeParameters(server: Bool) -> NWParameters? {
        do {
            return try TlsIdentity.shared.parameters(server: server)
        } catch {
            print("[TLS] Could not build TLS identity: \(error). Refusing plaintext connections.")
            state = .failed(error)
            return nil
        }
    }

    private func register(_ peer: PeerConnection) {
        peers[peer.id] = peer
        if primaryId == nil { primaryId = peer.id }
        peer.connection.stateUpdateHandler = { [weak self, weak peer] newState in
            guard let self = self, let peer = peer else { return }
            self.handleStateUpdate(newState, for: peer)
        }
        // An unreachable phone leaves the connection "waiting" for good, which would block every later attempt.
        queue.asyncAfter(deadline: .now() + Self.connectTimeout) { [weak self, weak peer] in
            guard let self = self, let peer = peer, !peer.isReady else { return }
            self.close(peer, reason: "connection timed out")
        }
    }

    private func handleStateUpdate(_ newState: NWConnection.State, for peer: PeerConnection) {
        switch newState {
        case .ready:
            peer.isReady = true
            peer.lastReceived = Date()
            peer.fingerprint = TlsIdentity.peerFingerprint(of: peer.connection)
            if requireTLS && peer.fingerprint.isEmpty {
                print("[TLS] Peer \(peer.address) presented no certificate; dropping")
                close(peer, reason: "no TLS certificate")
                return
            }
            print("[TLS] Session ready with \(peer.address) (peer cert \(peer.fingerprint.prefix(12)))")
            if !peers.values.contains(where: { $0.isAuthenticated || $0.isPairing }) { state = .connected }
            receiveLoop(peer)
            notifyPeersChanged()
            DispatchQueue.main.async { [weak self] in
                guard let self = self else { return }
                self.delegate?.connectionManager(self, peerDidConnect: peer)
            }
        case .failed(let error):
            close(peer, reason: error.localizedDescription)
        case .cancelled:
            close(peer, reason: nil)
        case .waiting(let error):
            print("[Connection] waiting: \(error.localizedDescription)")
        default:
            break
        }
    }

    /// Ends every session. With `notifyPeers`, each peer is told first so it shows
    /// "disconnected" right away and does not try to reconnect on its own.
    public func disconnect(notifyPeers: Bool = true) {
        queue.async { [weak self] in
            guard let self = self else { return }
            for peer in Array(self.peers.values) {
                if notifyPeers { self.sayGoodbye(to: peer) }
                self.close(peer, reason: "disconnected")
            }
            self.peers.removeAll()
            self.streamRoutes.removeAll()
            self.primaryId = nil
            self.state = .disconnected
            self.notifyPeersChanged()
        }
    }

    public func disconnect(peer: PeerConnection, reason: String? = nil, notifyPeer: Bool = false) {
        queue.async { [weak self] in
            guard let self = self else { return }
            if notifyPeer { self.sayGoodbye(to: peer) }
            self.close(peer, reason: reason)
        }
    }

    public func disconnect(device deviceId: String, notifyPeer: Bool = true) {
        queue.async { [weak self] in
            guard let self = self else { return }
            for peer in self.peers.values where peer.deviceId == deviceId {
                if notifyPeer { self.sayGoodbye(to: peer) }
                self.close(peer, reason: "disconnected")
            }
        }
    }

    /// Queues a DISCONNECT frame ahead of the TLS close so the peer learns the reason.
    /// The socket itself is torn down by `close` right after, without waiting.
    private func sayGoodbye(to peer: PeerConnection) {
        guard peer.isReady, let data = try? codec.encode(message: .disconnect(reason: "user")) else { return }
        peer.goodbyeSent = true
        let connection = peer.connection
        connection.send(content: data, completion: .contentProcessed({ _ in
            connection.cancel()
        }))
    }

    private func close(_ peer: PeerConnection, reason: String?) {
        guard peers[peer.id] != nil else { return }
        peers.removeValue(forKey: peer.id)
        streamRoutes = streamRoutes.filter { $0.value != peer.id }
        peer.connection.stateUpdateHandler = nil
        let connection = peer.connection
        if !peer.goodbyeSent { connection.cancel() }
        queue.asyncAfter(deadline: .now() + 0.3) {
            if connection.state != .cancelled { connection.forceCancel() }
        }
        peer.isReady = false
        if primaryId == peer.id {
            primaryId = peers.values.first(where: { $0.isAuthenticated })?.id ?? peers.keys.first
        }
        refreshState()
        notifyPeersChanged()
        DispatchQueue.main.async { [weak self] in
            guard let self = self else { return }
            self.delegate?.connectionManager(self, peerDidDisconnect: peer, reason: reason)
        }
    }

    private func refreshState() {
        if peers.isEmpty {
            state = .disconnected
        } else if peers.values.contains(where: { $0.isAuthenticated }) {
            state = .authenticated
        } else if peers.values.contains(where: { $0.isReady }) {
            state = .connected
        } else {
            state = .connecting
        }
    }

    private func notifyPeersChanged() {
        DispatchQueue.main.async { [weak self] in
            guard let self = self else { return }
            self.delegate?.connectionManagerPeersDidChange(self)
        }
    }

    public func markAuthenticated(_ peer: PeerConnection) {
        peer.isAuthenticated = true
        peer.isPairing = false
        queue.async { [weak self] in
            // It may have been closed in the meantime, for example as a duplicate.
            guard let self = self, self.peers[peer.id] != nil else { return }
            self.primaryId = peer.id
            self.refreshState()
            self.notifyPeersChanged()
        }
    }

    public func updatePeer(_ peer: PeerConnection, deviceId: String, deviceName: String, caps: [String], platform: String) {
        peer.deviceId = deviceId
        peer.deviceName = deviceName
        peer.caps = caps
        peer.platform = platform
        notifyPeersChanged()
    }

    /// Call once the device behind `peer` has been verified; an unproven one must never push out the real session.
    public func settleDuplicates(of peer: PeerConnection) {
        queue.async { [weak self] in
            self?.resolveDuplicates(of: peer)
        }
    }

    /// Both ends often dial each other at once. Each side keeps the session opened by the
    /// device with the smaller id, so they always agree and never close both sessions.
    private func resolveDuplicates(of peer: PeerConnection) {
        guard !peer.deviceId.isEmpty, peers[peer.id] != nil else { return }
        let mine = localDeviceId
        for other in Array(peers.values) where other !== peer && other.deviceId == peer.deviceId {
            let loser: PeerConnection
            if other.isIncoming == peer.isIncoming {
                loser = other
            } else {
                let iShouldDial = mine < peer.deviceId
                let keepIncoming = !iShouldDial
                loser = (peer.isIncoming == keepIncoming) ? other : peer
            }
            close(loser, reason: "duplicate session")
            if loser === peer { return }
        }
    }

    public var localDeviceId: String = ""

    // MARK: - Sending

    public func send(message: ProtocolMessage) {
        queue.async { [weak self] in
            guard let self = self else { return }
            if let streamId = message.streamId, let routed = self.streamRoutes[streamId].flatMap({ self.peers[$0] }) {
                self.deliver(message, to: routed)
                return
            }
            for peer in self.peers.values where peer.isReady && peer.isAuthenticated { self.deliver(message, to: peer) }
        }
    }

    public func send(message: ProtocolMessage, to peer: PeerConnection) {
        queue.async { [weak self] in self?.deliver(message, to: peer) }
    }

    /// Sends and reports when the bytes were handed to the network, so callers can pace
    /// themselves (used to drop stale video frames instead of queueing them).
    public func send(message: ProtocolMessage, to peer: PeerConnection, completion: @escaping (Bool) -> Void) {
        queue.async { [weak self] in
            guard let self = self, self.peers[peer.id] != nil, peer.isReady, peer.isAuthenticated || message.isHandshake else {
                completion(false)
                return
            }
            self.write(message, to: peer, completion: completion)
        }
    }

    public func send(message: ProtocolMessage, toDevice deviceId: String) {
        queue.async { [weak self] in
            guard let self = self, let peer = self.peer(forDevice: deviceId) else { return }
            self.deliver(message, to: peer)
        }
    }

    public func sendBulk(message: ProtocolMessage, to peer: PeerConnection, timeout: TimeInterval = 30) -> Bool {
        let semaphore = DispatchSemaphore(value: 0)
        var ok = false
        queue.async { [weak self] in
            guard let self = self, self.peers[peer.id] != nil, peer.isReady, peer.isAuthenticated || message.isHandshake else {
                semaphore.signal()
                return
            }
            self.write(message, to: peer) { success in
                ok = success
                semaphore.signal()
            }
        }
        _ = semaphore.wait(timeout: .now() + timeout)
        return ok
    }

    private func deliver(_ message: ProtocolMessage, to peer: PeerConnection) {
        guard peers[peer.id] != nil, peer.isReady, peer.isAuthenticated || message.isHandshake else { return }
        write(message, to: peer, completion: nil)
    }

    private func write(_ message: ProtocolMessage, to peer: PeerConnection, completion: ((Bool) -> Void)?) {
        let outgoing = adapt(message, for: peer)
        do {
            let data = try codec.encode(message: outgoing)
            peer.connection.send(content: data, completion: .contentProcessed({ [weak self, weak peer] error in
                guard let self = self, let peer = peer else { completion?(false); return }
                if let error = error {
                    print("[Connection] send failed to \(peer.deviceName): \(error.localizedDescription)")
                    self.queue.async { self.close(peer, reason: error.localizedDescription) }
                    completion?(false)
                } else {
                    completion?(true)
                }
            }))
        } catch {
            print("[Connection] encode failed: \(error.localizedDescription)")
            completion?(false)
        }
    }

    private func adapt(_ message: ProtocolMessage, for peer: PeerConnection) -> ProtocolMessage {
        guard !peer.supports(PeerCaps.binary) else { return message }
        switch message {
        case let .fileChunkBinary(fileId, offset, bytes):
            return .fileChunk(fileId: fileId, offset: offset, data: bytes.base64EncodedString())
        case let .streamFrameBinary(streamId, sequence, codec, width, height, keyframe, bytes):
            return .streamFrame(streamId: streamId, sequence: sequence, format: codec, width: width, height: height, data: bytes.base64EncodedString(), keyframe: keyframe)
        default:
            return message
        }
    }

    // MARK: - Receiving

    private func receiveLoop(_ peer: PeerConnection) {
        peer.connection.receive(minimumIncompleteLength: 1, maximumLength: 2 * 1024 * 1024) { [weak self, weak peer] content, _, isComplete, error in
            guard let self = self, let peer = peer, self.peers[peer.id] != nil else { return }
            if let data = content, !data.isEmpty {
                peer.lastReceived = Date()
                peer.unansweredPings = 0
                peer.buffer.append(data)
                self.drain(peer)
            }
            if let error = error {
                self.close(peer, reason: error.localizedDescription)
                return
            }
            if isComplete {
                self.close(peer, reason: "closed by peer")
                return
            }
            self.receiveLoop(peer)
        }
    }

    private func drain(_ peer: PeerConnection) {
        var consumed = 0
        while true {
            let available = peer.buffer.count - consumed
            guard available >= 4 else { break }
            let start = peer.buffer.startIndex + consumed
            let length = peer.buffer[start ..< start + 4].reduce(0) { ($0 << 8) | Int($1) }
            // Close instead of buffering without end when a peer announces more than we accept.
            guard length > 0, length <= (peer.isAuthenticated ? ProtocolCodec.maxMessageSize : Self.maxUnauthenticatedFrame) else {
                close(peer, reason: "invalid frame length \(length)")
                return
            }
            // Wait for the whole frame before copying anything out of the buffer.
            if available < 4 + length { break }
            let slice = peer.buffer[start...]
            guard let result = (try? codec.decodePayload(from: slice)) ?? nil else { break }
            consumed += result.consumedBytes
            do {
                let message = try codec.decodeMessage(from: result.payload)
                dispatch(message, from: peer)
                guard peers[peer.id] != nil else { return }
            } catch {
                print("[Connection] undecodable frame from \(peer.deviceName): \(error)")
            }
        }
        if consumed > 0 {
            if consumed == peer.buffer.count {
                peer.buffer.removeAll(keepingCapacity: true)
            } else {
                peer.buffer = peer.buffer.subdata(in: consumed ..< peer.buffer.count)
            }
        }
    }

    private func dispatch(_ message: ProtocolMessage, from peer: PeerConnection) {
        switch message {
        case .ping:
            deliver(.pong, to: peer)
            return
        case .pong:
            if let sent = peer.pingSentAt {
                peer.latencyMs = Int(Date().timeIntervalSince(sent) * 1000)
                peer.pingSentAt = nil
            }
        case let .streamRequest(streamId, _, _), let .streamResponse(streamId, _, _, _):
            guard peer.isAuthenticated else { return }
            streamRoutes[streamId] = peer.id
        case let .streamStop(streamId, _):
            guard peer.isAuthenticated else { return }
            streamRoutes.removeValue(forKey: streamId)
        default:
            break
        }
        if message.isBulk {
            delegate?.connectionManager(self, didReceiveMessage: message, from: peer)
        } else {
            DispatchQueue.main.async { [weak self] in
                guard let self = self else { return }
                self.delegate?.connectionManager(self, didReceiveMessage: message, from: peer)
            }
        }
    }

    // MARK: - Heartbeat

    private func startHeartbeat() {
        let timer = DispatchSource.makeTimerSource(queue: queue)
        timer.schedule(deadline: .now() + 10, repeating: 10, leeway: .seconds(2))
        timer.setEventHandler { [weak self] in
            guard let self = self else { return }
            let now = Date()
            for peer in Array(self.peers.values) where peer.isReady {
                let idle = now.timeIntervalSince(peer.lastReceived)
                let lifetime = peer.isPairing ? Self.pairingLifetime : Self.unauthenticatedLifetime
                if !peer.isAuthenticated && now.timeIntervalSince(peer.openedAt) >= lifetime {
                    self.close(peer, reason: "not paired")
                } else if idle >= 30 && peer.unansweredPings >= 3 {
                    // Counting pings (not just time) keeps links alive when the Mac itself was asleep.
                    self.close(peer, reason: "no heartbeat for \(Int(idle))s")
                } else if idle >= 9 {
                    peer.unansweredPings += 1
                    peer.pingSentAt = now
                    self.deliver(.ping, to: peer)
                }
            }
        }
        timer.resume()
        heartbeat = timer
    }

    public func sendPing() {
        queue.async { [weak self] in
            guard let self = self else { return }
            for peer in self.peers.values where peer.isReady {
                peer.pingSentAt = Date()
                self.deliver(.ping, to: peer)
            }
        }
    }
}
