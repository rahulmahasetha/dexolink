package com.macdroid.networking

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.net.Uri
import com.macdroid.MacDroidApplication
import com.macdroid.core.ClipboardSyncMode
import com.macdroid.core.MacDroidClipboardManager
import com.macdroid.core.TransferManager
import com.macdroid.security.CryptoService
import com.macdroid.security.PairingManager
import com.macdroid.storage.TrustStore
import com.macdroid.storage.DexoLinkSettings
import com.macdroid.service.NotificationHelper
import com.macdroid.service.DexoLinkTileService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.SSLServerSocket

sealed class ConnectionState {
    object Disconnected : ConnectionState()
    data class Connecting(val target: String) : ConnectionState()
    data class Connected(val peerName: String, val peerAddress: String) : ConnectionState()
    data class Pairing(val pin: String, val peerName: String, val peerId: String) : ConnectionState()
    data class Authenticated(val peerName: String, val peerId: String) : ConnectionState()
    data class Failed(val reason: String) : ConnectionState()
}

interface ConnectionEventListener {
    fun onStateChanged(state: ConnectionState)
    fun onMessageReceived(message: ProtocolMessage)
    fun onLog(log: String)
    fun onPeersChanged(peers: List<PeerInfo>) {}
}

class ConnectionManager(private val context: Context) {
    companion object {
        private const val TAG = "ConnectionManager"
        private const val CONNECT_TIMEOUT_MS = 8000
        private const val PREFS_NAME = "macdroid_connection_prefs"
        private const val KEY_LAST_HOST = "last_host"
        private const val KEY_LAST_PORT = "last_port"
        private const val KEY_KNOWN_TARGETS = "known_targets"
        private const val MAX_UNAUTHENTICATED_SESSIONS = 8
        private const val UNAUTHENTICATED_LIFETIME_MS = 60_000L
        private const val PAIRING_LIFETIME_MS = 180_000L
        private const val AUTO_RECONNECT_MIN_INTERVAL_MS = 10_000L
        const val ERROR_IDENTITY_MISMATCH = 4010
        const val ERROR_SINGLE_DEVICE = 4011
        const val ERROR_CONTROL_OFF = 4022
    }

    private val codec = ProtocolCodec()
    val clipboardManager = MacDroidClipboardManager(context)
    val cryptoService = CryptoService.getInstance(context)
    val trustStore = TrustStore.getInstance(context)
    val pairingManager = PairingManager.getInstance(context)
    val transferManager = TransferManager(context, trustStore, { id -> if (id == null) hasAuthenticatedPeer() else isAuthenticatedWith(id) }) { msg, target ->
        if (target != null) sendMessage(msg, target) else sendMessage(msg)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val sessions = ConcurrentHashMap<String, PeerSession>()
    private val streamTargets = ConcurrentHashMap<String, String>()
    private val reconnectJobs = ConcurrentHashMap<String, Job>()
    private val connectingHosts = ConcurrentHashMap.newKeySet<String>()
    private val knownTargets = ConcurrentHashMap<String, Pair<String, Int>>()

    @Volatile private var serverSocket: SSLServerSocket? = null
    private var listenJob: Job? = null
    private var heartbeatJob: Job? = null
    @Volatile private var pairingSessionId: String? = null
    @Volatile private var primarySessionId: String? = null
    @Volatile private var lastAutoReconnectAt = 0L

    /** Macs that hung up on purpose. We don't dial them again until the user reconnects. */
    private val heldDeviceIds = ConcurrentHashMap.newKeySet<String>()
    private val flushedAt = ConcurrentHashMap<String, Long>()

    private val _peerNotice = MutableStateFlow<String?>(null)
    /** Latest problem reported by the Mac (for example a missing macOS permission). */
    val peerNotice: StateFlow<String?> = _peerNotice.asStateFlow()

    fun clearPeerNotice() { _peerNotice.value = null }

    private val _peers = MutableStateFlow<List<PeerInfo>>(emptyList())
    val peers: StateFlow<List<PeerInfo>> = _peers.asStateFlow()

    val deviceId: String get() = cryptoService.deviceId
    var deviceName: String = prefs.getString("custom_device_name", null) ?: "${Build.MANUFACTURER} ${Build.MODEL}"
        private set

    val isIncomingConnection: Boolean get() = primary()?.isIncoming ?: false
    val currentPeerId: String? get() = primary()?.peerId?.takeIf { it.isNotEmpty() }
    val currentPeerName: String? get() = primary()?.peerName?.takeIf { it.isNotEmpty() }

    private val listeners = CopyOnWriteArrayList<ConnectionEventListener>()

    var lastConnectedHost: String? = prefs.getString(KEY_LAST_HOST, null)
        private set
    var lastConnectedPort: Int = prefs.getInt(KEY_LAST_PORT, 0)
        private set

    var autoReconnect: Boolean = true
    var userExplicitlyDisconnected: Boolean = false
    var lastPingLatency: Long? = null
        private set

    var state: ConnectionState = ConnectionState.Disconnected
        private set(value) {
            if (field == value) return
            field = value
            mainHandler.post {
                for (listener in listeners) listener.onStateChanged(value)
                try {
                    DexoLinkTileService.requestUpdate(context.applicationContext)
                    DexoLinkTileService.onServiceStateChanged()
                } catch (e: Exception) {
                }
            }
        }

    init {
        loadKnownTargets()
        startHeartbeat()
    }

    fun setDeviceName(name: String) {
        val trimmed = name.trim()
        if (trimmed.isNotEmpty()) {
            deviceName = trimmed
            prefs.edit().putString("custom_device_name", trimmed).apply()
            log("Updated local device name to: $trimmed")
        }
    }

    fun addListener(listener: ConnectionEventListener) {
        if (!listeners.contains(listener)) {
            listeners.add(listener)
            listener.onStateChanged(state)
            listener.onPeersChanged(_peers.value)
        }
    }

    fun removeListener(listener: ConnectionEventListener) {
        listeners.remove(listener)
    }

    val listeningPort: Int
        get() = serverSocket?.takeIf { !it.isClosed }?.localPort ?: 0

    // Server

    @Synchronized
    fun startServer(port: Int = 0): Int {
        serverSocket?.takeIf { !it.isClosed }?.let { return it.localPort }
        return try {
            val server = TlsIdentity.serverSocket(context, port)
            serverSocket = server
            val boundPort = server.localPort
            log("TLS server listening on port $boundPort (identity ${TlsIdentity.localFingerprint(context).take(12)})")
            listenJob = scope.launch {
                while (isActive) {
                    val client = try {
                        server.accept()
                    } catch (e: Exception) {
                        if (isActive && !server.isClosed) log("Accept failed: ${e.message}")
                        if (server.isClosed) break
                        delay(500L)
                        continue
                    }
                    if (sessions.values.count { it.isIncoming && !it.authenticated } >= MAX_UNAUTHENTICATED_SESSIONS) {
                        try { client.close() } catch (e: Exception) {}
                        continue
                    }
                    launch {
                        try {
                            (client as? javax.net.ssl.SSLSocket)?.apply {
                                soTimeout = CONNECT_TIMEOUT_MS
                                startHandshake()
                            }
                            handleNewSocket(client, isIncoming = true)
                        } catch (e: Exception) {
                            log("Rejected incoming connection from ${client.inetAddress?.hostAddress}: ${e.message}")
                            try { client.close() } catch (ex: Exception) {}
                        }
                    }
                }
            }
            boundPort
        } catch (e: Exception) {
            log("Failed to start server: ${e.message}")
            -1
        }
    }

    @Synchronized
    fun stopServer() {
        listenJob?.cancel()
        try { serverSocket?.close() } catch (e: Exception) {}
        serverSocket = null
    }

    // Outgoing connections

    /** [expectsPaired]: the user picked a Mac that is already paired, so nobody else may answer in its place. */
    fun connect(host: String, port: Int, expectsPaired: Boolean = false) =
        dial(host, port, userInitiated = true, expectsPaired = expectsPaired)

    private fun dial(host: String, port: Int, userInitiated: Boolean, deviceId: String? = null, expectsPaired: Boolean = false) {
        if (host.isBlank() || port !in 1..65535) return
        val existing = sessions.values.filter { it.isOpen && it.address == host }
        if (existing.any { it.authenticated || it.pairing || !userInitiated }) {
            log("Already connected to $host, skipping")
            return
        }
        // The user is trying again on a connection that never got paired: start it over.
        existing.forEach { it.close("reconnecting") }
        val key = "$host:$port"
        if (!connectingHosts.add(key)) return

        if (userInitiated) {
            userExplicitlyDisconnected = false
            heldDeviceIds.clear()
            autoReconnect = true
            cancelReconnect(deviceId, host, port)
        }
        lastConnectedHost = host
        lastConnectedPort = port
        prefs.edit().putString(KEY_LAST_HOST, host).putInt(KEY_LAST_PORT, port).apply()

        if (sessions.isEmpty()) state = ConnectionState.Connecting(key)
        log("Connecting to $key over TLS...")

        scope.launch {
            try {
                val socket = TlsIdentity.clientSocket(context, host, port, CONNECT_TIMEOUT_MS)
                if (userExplicitlyDisconnected) {
                    try { socket.close() } catch (e: Exception) {}
                } else {
                    handleNewSocket(socket, isIncoming = false, userInitiated = userInitiated, expectsPaired = expectsPaired)
                }
            } catch (e: Exception) {
                log("Connection to $key failed: ${e.message}")
                if (sessions.isEmpty() && !userExplicitlyDisconnected) {
                    state = ConnectionState.Failed(e.localizedMessage ?: "Connection failed")
                }
                scheduleReconnect(host, port, userInitiated, deviceId, expectsPaired)
            } finally {
                connectingHosts.remove(key)
            }
        }
    }

    /** Background auto-connect from discovery: skips Macs the user (or the Mac) disconnected. */
    fun connectAutomatically(deviceId: String, host: String, port: Int) {
        if (userExplicitlyDisconnected || !autoReconnect || heldDeviceIds.contains(deviceId)) return
        if (sessions.values.any { it.isOpen && (it.peerId == deviceId || it.address == host) }) return
        if (host.isBlank() || port !in 1..65535) return
        val key = "$host:$port"
        if (!connectingHosts.add(key)) return
        scope.launch {
            try {
                val socket = TlsIdentity.clientSocket(context, host, port, CONNECT_TIMEOUT_MS)
                if (userExplicitlyDisconnected) {
                    try { socket.close() } catch (e: Exception) {}
                } else {
                    handleNewSocket(socket, isIncoming = false)
                }
            } catch (e: Exception) {
                log("Auto-connect to $key failed: ${e.message}")
            } finally {
                connectingHosts.remove(key)
            }
        }
    }

    /**
     * Dials the paired Macs. Automatic calls leave alone any Mac that hung up on purpose;
     * [userInitiated] is for a "Connect" button, which always tries.
     */
    fun connectKnownDevices(userInitiated: Boolean = false) {
        if (userInitiated) {
            userExplicitlyDisconnected = false
            autoReconnect = true
            heldDeviceIds.clear()
        } else if (userExplicitlyDisconnected || !autoReconnect) {
            return
        }
        val trusted = trustStore.getTrustedDevices()
        val multi = DexoLinkSettings.getInstance(context).multiPairedDevices.value
        var attempted = false
        for (device in trusted) {
            if (sessions.values.any { it.peerId == device.deviceId && it.isOpen }) continue
            if (heldDeviceIds.contains(device.deviceId)) continue
            val target = knownTargets[device.deviceId] ?: continue
            dialKnown(target.first, target.second, userInitiated, device.deviceId, true)
            attempted = true
            if (!multi) break
        }
        if (!attempted && sessions.isEmpty() && trusted.none { heldDeviceIds.contains(it.deviceId) }) {
            val host = lastConnectedHost
            if (!host.isNullOrBlank() && lastConnectedPort > 0) dialKnown(host, lastConnectedPort, userInitiated, null, trusted.isNotEmpty())
        }
    }

    /** Connects to one paired Mac because the user asked to, even if it was disconnected before. */
    fun connectDevice(deviceId: String): Boolean {
        val target = knownTargets[deviceId] ?: return false
        dial(target.first, target.second, userInitiated = true, deviceId = deviceId, expectsPaired = true)
        return true
    }

    private fun dialKnown(host: String, port: Int, userInitiated: Boolean, deviceId: String?, expectsPaired: Boolean) {
        // A retry loop is already working on this address; don't dial it twice.
        if (!userInitiated && (reconnectJobs["$host:$port"]?.isActive == true || deviceId?.let { reconnectJobs[it] }?.isActive == true)) return
        dial(host, port, userInitiated, deviceId, expectsPaired)
    }

    /** The phone got a network again: forget the back-off and try right away. */
    fun onNetworkAvailable() {
        if (userExplicitlyDisconnected || !autoReconnect) return
        if (sessions.values.any { it.authenticated && it.isOpen }) return
        reconnectJobs.values.forEach { it.cancel() }
        reconnectJobs.clear()
        lastAutoReconnectAt = 0L
        triggerAutoReconnect()
    }

    private fun handleNewSocket(socket: Socket, isIncoming: Boolean, userInitiated: Boolean = false, expectsPaired: Boolean = false) {
        socket.tcpNoDelay = true
        socket.keepAlive = true
        socket.sendBufferSize = 4 * 1024 * 1024
        socket.receiveBufferSize = 4 * 1024 * 1024
        val session = PeerSession(socket, isIncoming, codec, ::onSessionMessage, ::onSessionClosed)
        session.userInitiated = userInitiated
        session.expectsPairedDevice = expectsPaired
        sessions[session.sessionId] = session
        if (primarySessionId == null) primarySessionId = session.sessionId
        session.start()
        log("TLS session ${session.sessionId.take(6)} with ${session.address} (incoming: $isIncoming, peer cert ${session.peerFingerprint.take(12)})")
        // Someone else connecting must not close the pairing question that is on screen.
        val pairingNow = pairingSessionId?.let { sessions[it] }?.isOpen == true
        if (!pairingNow && !sessions.values.any { it.authenticated }) {
            state = ConnectionState.Connected(peerName = "Device", peerAddress = session.address)
        }
        session.send(HelloMessage(version = 3, deviceId = deviceId, deviceName = deviceName, caps = PeerCaps.local, platform = "android"))
        publishPeers()
    }

    private fun onSessionClosed(session: PeerSession, reason: String?) {
        sessions.remove(session.sessionId)
        val orphanedStreams = streamTargets.filterValues { it == session.sessionId }.keys.toList()
        streamTargets.entries.removeAll { it.value == session.sessionId }
        for (id in orphanedStreams) {
            val stop = StreamStopMessage(id, "Disconnected from ${session.peerName.ifEmpty { "the Mac" }}")
            try {
                com.macdroid.streaming.ScreenStreamManager.getInstance(context).handleIncomingStreamStop(stop)
                com.macdroid.streaming.CameraStreamManager.getInstance(context).handleIncomingStreamStop(stop)
            } catch (e: Exception) {}
        }
        if (pairingSessionId == session.sessionId) pairingSessionId = null
        if (primarySessionId == session.sessionId) {
            primarySessionId = sessions.values.firstOrNull { it.authenticated }?.sessionId ?: sessions.keys.firstOrNull()
        }
        log("Session with ${session.peerName.ifEmpty { session.address }} closed${reason?.let { ": $it" } ?: ""}")
        // When both sides dial at once one of the two links is dropped; the other one carries on.
        val stillConnected = sessions.values.any { it.isOpen && it.authenticated && it.peerId == session.peerId }
        if (session.authenticated && !stillConnected) {
            try { transferManager.handlePeerDisconnected(session.peerId) } catch (e: Exception) {}
        }
        refreshState()
        publishPeers()
        if (session.authenticated && !stillConnected && !userExplicitlyDisconnected && autoReconnect &&
            !heldDeviceIds.contains(session.peerId) && trustStore.isTrusted(session.peerId)) {
            val target = knownTargets[session.peerId]
            if (target != null) scheduleReconnect(target.first, target.second, false, session.peerId, true)
        }
    }

    private fun scheduleReconnect(firstHost: String, firstPort: Int, userInitiated: Boolean, deviceId: String?, expectsPaired: Boolean) {
        if (!autoReconnect || userExplicitlyDisconnected || firstPort <= 0) return
        val key = deviceId ?: "$firstHost:$firstPort"
        if (reconnectJobs[key]?.isActive == true) return
        reconnectJobs[key] = scope.launch {
            var attempt = 1
            while (isActive && autoReconnect && !userExplicitlyDisconnected) {
                if (deviceId != null && heldDeviceIds.contains(deviceId)) break
                // The Mac may have moved to another address since we started.
                val (host, port) = deviceId?.let { knownTargets[it] } ?: Pair(firstHost, firstPort)
                fun connected() = sessions.values.any { it.isOpen && (it.address == host || (deviceId != null && it.peerId == deviceId)) }
                if (connected()) break
                val delayMs = when (attempt) {
                    1 -> 300L
                    2 -> 1000L
                    3, 4 -> 2500L
                    in 5..8 -> 6000L
                    in 9..12 -> 15_000L
                    in 13..20 -> 60_000L
                    else -> 300_000L
                }
                if (sessions.isEmpty()) state = ConnectionState.Connecting("Reconnecting to $host:$port ($attempt)...")
                delay(delayMs)
                if (!isActive || !autoReconnect || userExplicitlyDisconnected) break
                if (connected() || (deviceId != null && heldDeviceIds.contains(deviceId))) break
                try {
                    val socket = TlsIdentity.clientSocket(context, host, port, CONNECT_TIMEOUT_MS)
                    if (!isActive || userExplicitlyDisconnected) {
                        try { socket.close() } catch (e: Exception) {}
                        break
                    }
                    handleNewSocket(socket, isIncoming = false, userInitiated = userInitiated, expectsPaired = expectsPaired)
                    log("Reconnected to $host:$port")
                    break
                } catch (e: Exception) {
                    log("Reconnect attempt $attempt to $host:$port failed: ${e.message}")
                    attempt++
                }
            }
            val self = coroutineContext[Job]
            if (self != null) reconnectJobs.remove(key, self)
        }
    }

    private fun cancelReconnect(deviceId: String?, host: String, port: Int) {
        reconnectJobs.remove("$host:$port")?.cancel()
        if (deviceId != null) reconnectJobs.remove(deviceId)?.cancel()
    }

    fun updateTargetIfChanged(host: String, port: Int) {
        if (lastConnectedHost != host || lastConnectedPort != port) {
            lastConnectedHost = host
            lastConnectedPort = port
            prefs.edit().putString(KEY_LAST_HOST, host).putInt(KEY_LAST_PORT, port).apply()
        }
    }

    fun rememberTarget(deviceId: String, host: String, port: Int) {
        if (deviceId.isBlank() || host.isBlank() || port <= 0) return
        knownTargets[deviceId] = Pair(host, port)
        saveKnownTargets()
    }

    private fun loadKnownTargets() {
        try {
            val json = JSONObject(prefs.getString(KEY_KNOWN_TARGETS, null) ?: return)
            json.keys().forEach { id ->
                val obj = json.getJSONObject(id)
                knownTargets[id] = Pair(obj.getString("host"), obj.getInt("port"))
            }
        } catch (e: Exception) {
        }
    }

    private fun saveKnownTargets() {
        val json = JSONObject()
        knownTargets.forEach { (id, t) -> json.put(id, JSONObject().put("host", t.first).put("port", t.second)) }
        prefs.edit().putString(KEY_KNOWN_TARGETS, json.toString()).apply()
    }

    private fun startHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive) {
                delay(10_000L)
                val now = System.currentTimeMillis()
                for (session in sessions.values) {
                    val idle = now - session.lastReceived
                    val age = now - session.openedAt
                    if (!session.authenticated && age >= (if (session.pairing) PAIRING_LIFETIME_MS else UNAUTHENTICATED_LIFETIME_MS)) {
                        session.close("not paired")
                    } else if (idle >= 30_000L && session.unansweredPings >= 3) {
                        // Counting pings (not just time) keeps a link alive when the phone itself was asleep.
                        session.close("no heartbeat for ${idle / 1000}s")
                    } else if (idle >= 9_000L) {
                        session.unansweredPings++
                        session.pingStartedAt = now
                        session.send(PingMessage)
                    }
                }
            }
        }
    }

    // Session bookkeeping

    private fun primary(): PeerSession? {
        primarySessionId?.let { sessions[it] }?.takeIf { it.authenticated || it.pairing }?.let { return it }
        return sessions.values.firstOrNull { it.authenticated } ?: sessions.values.firstOrNull()
    }

    fun sessionForDevice(deviceId: String): PeerSession? {
        val open = sessions.values.filter { it.peerId == deviceId && it.isOpen }
        return open.firstOrNull { it.authenticated } ?: open.firstOrNull()
    }

    fun connectedPeers(): List<PeerInfo> = sessions.values.filter { it.isOpen }.map { it.info() }

    fun isConnected(): Boolean = sessions.values.any { it.isOpen }

    /** True when a paired device is connected and has proven its identity, so data can be sent. */
    fun hasAuthenticatedPeer(): Boolean = sessions.values.any { it.isOpen && it.authenticated }

    fun isAuthenticatedWith(deviceId: String): Boolean = sessionForDevice(deviceId)?.authenticated == true

    private fun publishPeers() {
        val list = connectedPeers()
        _peers.value = list
        mainHandler.post { for (l in listeners) l.onPeersChanged(list) }
    }

    private fun refreshState() {
        val p = primary()
        state = when {
            // Keep a failure reason on screen instead of replacing it with a plain "Disconnected".
            p == null && sessions.isEmpty() -> if (state is ConnectionState.Failed || (state is ConnectionState.Connecting && connectingHosts.isNotEmpty())) state else ConnectionState.Disconnected
            p == null -> ConnectionState.Disconnected
            p.pairing -> state
            p.authenticated -> ConnectionState.Authenticated(p.peerName, p.peerId)
            else -> ConnectionState.Connected(p.peerName.ifEmpty { "Device" }, p.address)
        }
    }

    // Sending

    fun sendMessage(message: ProtocolMessage) {
        val streamId = streamIdOf(message)
        if (streamId != null) {
            streamTargets[streamId]?.let { sessions[it] }?.let { session ->
                deliver(session, message)
                return
            }
        }
        for (s in sessions.values) {
            if (s.isOpen && s.authenticated) deliver(s, message)
        }
    }

    fun sendMessage(message: ProtocolMessage, deviceId: String) {
        val session = sessionForDevice(deviceId) ?: sessions[deviceId] ?: return
        deliver(session, message)
    }

    private fun deliver(session: PeerSession, message: ProtocolMessage) {
        if (!session.authenticated && !isHandshake(message)) return
        val bulk = (message is FileChunkMessage) || (message is StreamFrameMessage)
        if (bulk) {
            val legacy = !session.supports(PeerCaps.BINARY)
            val toSend = if (legacy) downgrade(message) else message
            session.sendBlocking(toSend)
        } else {
            session.send(message)
        }
    }

    private fun downgrade(message: ProtocolMessage): ProtocolMessage = when (message) {
        is FileChunkMessage -> if (message.bytes != null) FileChunkMessage(message.fileId, message.offset, android.util.Base64.encodeToString(message.bytes, android.util.Base64.NO_WRAP)) else message
        is StreamFrameMessage -> if (message.bytes != null) StreamFrameMessage(message.streamId, message.sequence, message.format, message.width, message.height, android.util.Base64.encodeToString(message.bytes, android.util.Base64.NO_WRAP), message.keyframe) else message
        else -> message
    }

    private fun streamIdOf(message: ProtocolMessage): String? = when (message) {
        is StreamFrameMessage -> message.streamId
        is StreamResponseMessage -> message.streamId
        is StreamStopMessage -> message.streamId
        is StreamRequestMessage -> message.streamId
        is DesktopInputEventMessage -> message.streamId
        is WebRtcSignalMessage -> message.streamId
        else -> null
    }

    fun bindStream(streamId: String, deviceId: String) {
        sessionForDevice(deviceId)?.takeIf { it.authenticated }?.let { streamTargets[streamId] = it.sessionId }
    }

    fun peerSupports(deviceId: String?, cap: String): Boolean {
        val s = if (deviceId == null) primary() else sessionForDevice(deviceId)
        return s?.supports(cap) == true
    }

    // Incoming messages

    private fun isHandshake(message: ProtocolMessage) = message is HelloMessage || message is HelloAckMessage ||
        message is PairRequestMessage || message is PairResponseMessage || message is PingMessage ||
        message is PongMessage || message is ErrorMessage || message is DisconnectMessage

    private fun onSessionMessage(session: PeerSession, message: ProtocolMessage) {
        val settings = DexoLinkSettings.getInstance(context)
        if (!session.authenticated && !isHandshake(message)) {
            log("Ignoring ${message.type} from unpaired device ${session.address}")
            return
        }
        when (message) {
            is DisconnectMessage -> {
                val name = session.peerName.ifEmpty { "The Mac" }
                log("$name ended the connection")
                if (session.authenticated) {
                    heldDeviceIds.add(session.peerId)
                    _peerNotice.value = "$name ended the connection"
                }
                session.close("disconnected by $name")
            }

            is HelloMessage -> {
                if (message.deviceId == deviceId) {
                    session.close("connected to itself")
                    return
                }
                if (!identifyPeer(session, message.deviceId, message.deviceName, message.caps, message.platform)) return
                val trusted = when (checkTrust(session)) {
                    Trust.TRUSTED -> true
                    Trust.UNKNOWN -> false
                    Trust.MISMATCH -> { refuseIdentity(session); return }
                }
                if (!admitPeer(session, trusted)) return
                if (trusted && session.isIncoming) heldDeviceIds.remove(message.deviceId)
                val ack = HelloAckMessage(3, deviceId, deviceName, trusted, PeerCaps.local, "android")
                if (trusted) {
                    markAuthenticated(session)
                    session.send(ack)
                    session.send(ClipboardModeMessage(clipboardManager.syncMode.id))
                    flushPendingClipboard()
                } else {
                    log("${message.deviceName} is not paired; awaiting pairing")
                    session.send(ack)
                    refreshState()
                }
                publishPeers()
            }

            is HelloAckMessage -> {
                if (!identifyPeer(session, message.deviceId, message.deviceName, message.caps, message.platform)) return
                val trusted = session.authenticated || when (checkTrust(session)) {
                    Trust.TRUSTED -> true
                    Trust.UNKNOWN -> false
                    Trust.MISMATCH -> { refuseIdentity(session); return }
                }
                if (!admitPeer(session, trusted)) return
                // The peer saying "we are paired" is not proof: this phone must know its certificate too.
                if (message.paired && trusted) {
                    if (!session.authenticated) {
                        markAuthenticated(session)
                        session.send(ClipboardModeMessage(clipboardManager.syncMode.id))
                        flushPendingClipboard()
                    }
                } else if (!session.isIncoming) {
                    if (!session.userInitiated || (session.expectsPairedDevice && !trusted)) {
                        // Never ask an unexpected device to pair; whoever answers would become trusted.
                        log("${message.deviceName} is no longer paired; waiting for the user to pair again")
                        heldDeviceIds.add(message.deviceId)
                        session.authenticated = false
                        _peerNotice.value = if (trusted) {
                            "${message.deviceName} is no longer paired with this phone. Tap Connect to pair again."
                        } else {
                            "${message.deviceName} isn't the Mac you paired earlier. Unpair it, then pair again."
                        }
                        state = ConnectionState.Failed("Not paired with ${message.deviceName}")
                        session.closeAfterSend("not paired")
                    } else if (settings.multiPairedDevices.value || !trustStore.hasPairedDevice() || trusted) {
                        log("Sending pairing request to ${message.deviceName}")
                        session.authenticated = false
                        sendPairRequest(session)
                    } else {
                        log("Cannot pair with ${message.deviceName}: already paired with '${trustStore.getPairedDevice()?.deviceName}'")
                        refreshState()
                    }
                } else {
                    refreshState()
                }
                publishPeers()
            }

            is PairRequestMessage -> {
                val peerName = session.peerName.ifEmpty { "Device" }
                val peerId = session.peerId
                if (peerId.isEmpty()) {
                    session.close("pairing request before hello")
                    return
                }
                val busy = pairingSessionId?.takeIf { it != session.sessionId }?.let { sessions[it] }?.isOpen == true
                if (busy) {
                    session.send(PairResponseMessage(false, "", "Another device is being paired right now. Try again in a moment."))
                    return
                }
                val existing = trustStore.getPairedDevice()
                if (!settings.multiPairedDevices.value && existing != null && existing.deviceId != peerId && !existing.deviceName.equals(peerName, true)) {
                    session.send(PairResponseMessage(false, "", "Device is already paired with '${existing.deviceName}'. Unpair first or enable Multiple Paired Devices in Settings."))
                    state = ConnectionState.Failed("Rejected pairing: already paired with ${existing.deviceName}")
                    return
                }
                val pin = pairingManager.initiatePairing(peerId, peerName, message.publicKey)
                pairingSessionId = session.sessionId
                session.pairing = true
                primarySessionId = session.sessionId
                state = ConnectionState.Pairing(pin, peerName, peerId)
            }

            is PairResponseMessage -> {
                if (!session.pairRequestSent) {
                    log("Ignoring a pairing answer from ${session.address}: this phone never asked")
                    return
                }
                session.pairRequestSent = false
                session.pairing = false
                if (message.accepted) {
                    val peerName = session.peerName.ifEmpty { "Device" }
                    val peerId = session.peerId
                    pairingManager.initiatePairing(peerId, peerName, message.publicKey)
                    pairingManager.confirmPairing()
                    trustStore.updateFingerprint(peerId, session.peerFingerprint)
                    markAuthenticated(session)
                    NotificationHelper.showPairedNotification(context, peerName)
                    session.send(ClipboardModeMessage(clipboardManager.syncMode.id))
                    try { MacDroidApplication.discoveryService.stopBrowsing() } catch (e: Exception) {}
                } else {
                    val reason = message.reason.ifBlank { "Pairing rejected by peer" }
                    log("Pairing rejected: $reason")
                    heldDeviceIds.add(session.peerId)
                    state = ConnectionState.Failed(reason)
                    session.close("pairing rejected")
                    try { MacDroidApplication.discoveryService.startBrowsing() } catch (e: Exception) {}
                }
                pairingSessionId = null
                publishPeers()
            }

            is UnpairMessage -> {
                val name = session.peerName.ifEmpty { trustStore.getPairedDevice()?.deviceName ?: "Device" }
                log("$name requested unpair")
                trustStore.unpairDevice(session.peerId)
                knownTargets.remove(session.peerId)
                saveKnownTargets()
                try { transferManager.cancelAll() } catch (e: Exception) {}
                session.close("unpaired")
                NotificationHelper.showUnpairedNotification(context, name)
            }

            is PingMessage -> session.send(PongMessage)

            is PongMessage -> {
                if (session.pingStartedAt > 0L) {
                    val latency = System.currentTimeMillis() - session.pingStartedAt
                    session.latencyMs = latency
                    lastPingLatency = latency
                }
            }

            is ClipboardPushMessage -> {
                val hash = message.hash.ifEmpty { clipboardManager.computeHash(message.content) }
                val applied = clipboardManager.handleTextMessage(message.content, message.id, message.hash, message.originDeviceId)
                log(if (applied) "Clipboard updated from ${session.peerName} (${message.content.length} chars)" else "Clipboard push ignored (duplicate or blocked by mode)")
                session.send(ClipboardAckMessage(message.sequenceNumber, message.id, hash, clipboardManager.getDeviceId()))
                if (applied) relayClipboard(message, session)
            }

            is ClipboardImageMetaMessage -> clipboardManager.handleImageMetaMessage(message)
            is ClipboardImageChunkMessage -> clipboardManager.handleImageChunkMessage(message)
            is ClipboardImageCompleteMessage -> {
                clipboardManager.handleImageCompleteMessage(message)
                session.send(ClipboardAckMessage(0, message.id, message.hash, clipboardManager.getDeviceId()))
            }

            is ClipboardAckMessage -> clipboardManager.removePendingItem(message.id, message.hash)

            is DeviceNotificationMessage -> {
                if (settings.deviceNotificationsEnabled.value) {
                    val mine = clipboardManager.getDeviceId()
                    if (message.originDeviceId.isNullOrEmpty() || message.originDeviceId != mine) {
                        com.macdroid.service.MacDroidService.showDeviceNotification(context, message)
                    }
                }
                session.send(DeviceNotificationAckMessage(message.id))
            }

            is DeviceNotificationAckMessage -> {}

            is DeviceNotificationDismissMessage -> {
                com.macdroid.service.DexoLinkNotificationListenerService.dismissFromPeer(context, message.id)
            }

            is ErrorMessage -> {
                log("Peer error [${message.code}]: ${message.message.take(200)}")
                // A stranger that dialled us doesn't get to put text on the screen.
                if (session.authenticated || !session.isIncoming) _peerNotice.value = message.message.take(200)
            }

            is TransferRequestMessage, is TransferResponseMessage, is FileMetaMessage,
            is FileChunkMessage, is FileCompleteMessage, is FileAckMessage,
            is CancelMessage, is ProgressMessage, is PauseMessage, is ResumeMessage -> {
                transferManager.handleIncomingMessage(message, session.peerId)
            }

            is ContinuityActivityMessage, is ContinuityAckMessage, is ContinuityDismissMessage, is ContinuityStateMessage -> {
                try {
                    com.macdroid.continuity.ContinuityManager.getInstance(context).handleMessage(message)
                } catch (e: Exception) {
                    log("Continuity error: ${e.message}")
                }
            }

            is StreamRequestMessage -> {
                streamTargets[message.streamId] = session.sessionId
                try {
                    if (message.streamType == "screen" || message.streamType == "desktop_mode") {
                        com.macdroid.streaming.ScreenStreamManager.getInstance(context).handleIncomingStreamRequest(message, session.supports(PeerCaps.H264))
                    } else {
                        com.macdroid.streaming.CameraStreamManager.getInstance(context).handleIncomingStreamRequest(message)
                    }
                } catch (e: Exception) {
                    log("Stream request error: ${e.message}")
                }
            }

            is StreamResponseMessage -> {
                streamTargets[message.streamId] = session.sessionId
                try {
                    if (message.accepted) {
                        val peerName = session.peerName.ifEmpty { "Remote Device" }
                        if (message.streamType == "screen" || message.streamType == "desktop_mode") {
                            com.macdroid.streaming.ScreenStreamManager.getInstance(context).startViewingRemoteScreen(message.streamId, peerName)
                        } else if (message.streamType == "camera") {
                            com.macdroid.streaming.CameraStreamManager.getInstance(context).startViewingRemoteCamera(message.streamId, peerName)
                        }
                    } else {
                        log("Stream rejected by ${session.peerName}: ${message.reason}")
                        com.macdroid.streaming.ScreenStreamManager.getInstance(context).onRemoteStreamRejected(message.streamId, message.reason)
                    }
                } catch (e: Exception) {
                    log("Stream response error: ${e.message}")
                }
            }

            is StreamFrameMessage -> {
                try {
                    val screen = com.macdroid.streaming.ScreenStreamManager.getInstance(context)
                    if (!screen.handleIncomingStreamFrame(message)) {
                        com.macdroid.streaming.CameraStreamManager.getInstance(context).handleIncomingStreamFrame(message)
                    }
                } catch (e: Exception) {
                    log("Stream frame error: ${e.message}")
                }
            }

            is StreamStopMessage -> {
                streamTargets.remove(message.streamId)
                try {
                    com.macdroid.streaming.CameraStreamManager.getInstance(context).handleIncomingStreamStop(message)
                    com.macdroid.streaming.ScreenStreamManager.getInstance(context).handleIncomingStreamStop(message)
                } catch (e: Exception) {
                }
            }

            is DesktopInputEventMessage -> {
                val screen = com.macdroid.streaming.ScreenStreamManager.getInstance(context)
                if (screen.isStreamOwned(message.streamId) && !settings.desktopMode.value) {
                    if (!session.inputUnavailableReported) {
                        session.inputUnavailableReported = true
                        session.send(ErrorMessage(ERROR_CONTROL_OFF, "To control this phone, turn on \"Allow Mac to control this phone\" in DexoLink settings on the phone."))
                    }
                } else if (screen.isStreamOwned(message.streamId)) {
                    val handled = com.macdroid.service.RemoteInputInjector.handle(context, message)
                    if (!handled && !session.inputUnavailableReported) {
                        session.inputUnavailableReported = true
                        session.send(ErrorMessage(4021, "To control this phone from the Mac, install the Full edition of DexoLink and turn on its Accessibility service."))
                    }
                }
            }

            is WebRtcSignalMessage -> {
                try {
                    com.macdroid.streaming.WebRtcSignalingManager.getInstance(context).handleIncomingSignal(message)
                } catch (e: Exception) {
                }
            }

            else -> log("Unhandled message type: ${message.type}")
        }

        if (message !is FileChunkMessage && message !is StreamFrameMessage) {
            mainHandler.post { for (l in listeners) l.onMessageReceived(message) }
        }
    }

    private enum class Trust { TRUSTED, UNKNOWN, MISMATCH }

    /** Records who the peer says it is. The id can't change during a session. */
    private fun identifyPeer(session: PeerSession, id: String, name: String, caps: Set<String>, platform: String): Boolean {
        if (id.isBlank() || (session.peerId.isNotEmpty() && session.peerId != id)) {
            session.close("invalid device id")
            return false
        }
        session.peerId = id
        session.peerName = name.take(100)
        session.caps = caps
        session.platform = platform
        return true
    }

    /**
     * Decides trust from the TLS certificate the peer proved it owns. Device ids and names are
     * announced on the network, so matching those alone would let anyone pose as the paired Mac.
     */
    private fun checkTrust(session: PeerSession): Trust {
        val fingerprint = session.peerFingerprint
        if (fingerprint.isEmpty()) return Trust.UNKNOWN
        val pinned = trustStore.findByFingerprint(fingerprint)
        if (pinned != null) {
            if (pinned.deviceId != session.peerId) {
                trustStore.changeDeviceId(pinned.deviceId, session.peerId)
                knownTargets.remove(pinned.deviceId)?.let { knownTargets[session.peerId] = it }
                saveKnownTargets()
            }
            return Trust.TRUSTED
        }
        val byId = trustStore.getDevice(session.peerId) ?: return Trust.UNKNOWN
        if (byId.certFingerprint.isEmpty()) {
            // Paired by a version that didn't store certificates yet: remember it now.
            trustStore.updateFingerprint(session.peerId, fingerprint)
            return Trust.TRUSTED
        }
        return Trust.MISMATCH
    }

    private fun refuseIdentity(session: PeerSession) {
        log("Identity mismatch for ${session.peerName}: certificate changed since pairing. Refusing session.")
        session.send(ErrorMessage(ERROR_IDENTITY_MISMATCH, "Certificate does not match the device paired earlier. Unpair and pair again."))
        if (!hasAuthenticatedPeer()) state = ConnectionState.Failed("Identity mismatch for ${session.peerName}. Re-pair required.")
        NotificationHelper.showIdentityMismatchNotification(context, session.peerName)
        session.closeAfterSend("identity mismatch")
    }

    private fun admitPeer(session: PeerSession, trusted: Boolean): Boolean {
        val settings = DexoLinkSettings.getInstance(context)
        val duplicate = sessions.values.firstOrNull { it !== session && it.peerId == session.peerId && it.isOpen }
        if (duplicate != null) {
            // An unproven connection must never push out the real one.
            if (duplicate.authenticated && !trusted) {
                session.close("duplicate session")
                return false
            }
            // Both ends may dial at once. Keep the session opened by the device with the
            // smaller id; the Mac applies the same rule, so both sides drop the same one.
            val loser = if (duplicate.isIncoming == session.isIncoming) {
                duplicate
            } else {
                val iShouldDial = deviceId < session.peerId
                if (session.isIncoming == !iShouldDial) duplicate else session
            }
            loser.close("duplicate session")
            if (loser === session) return false
        }
        if (!settings.multiPairedDevices.value) {
            val other = sessions.values.firstOrNull { it !== session && it.authenticated && it.peerId != session.peerId }
            if (other != null) {
                session.send(ErrorMessage(ERROR_SINGLE_DEVICE, "This phone is connected to ${other.peerName}. Enable Multiple Paired Devices on the phone to connect more devices."))
                session.closeAfterSend("single device mode")
                return false
            }
        }
        return true
    }

    private fun markAuthenticated(session: PeerSession) {
        userExplicitlyDisconnected = false
        session.authenticated = true
        session.pairing = false
        primarySessionId = session.sessionId
        if (session.peerId.isNotEmpty()) {
            val port = if (session.isIncoming) knownTargets[session.peerId]?.second ?: 52840 else socketPort(session)
            cancelReconnect(session.peerId, session.address, port)
            knownTargets[session.peerId] = Pair(session.address, port)
            saveKnownTargets()
        }
        state = ConnectionState.Authenticated(session.peerName, session.peerId)
        log("Authenticated session with ${session.peerName}")
        com.macdroid.service.DexoLinkNotificationListenerService.flushPending(this)
    }

    private fun socketPort(session: PeerSession): Int = session.socket.port.takeIf { it > 0 } ?: 52840

    private fun relayClipboard(message: ClipboardPushMessage, from: PeerSession) {
        val others = sessions.values.filter { it !== from && it.authenticated && it.isOpen }
        if (others.isEmpty()) return
        for (s in others) s.send(message)
    }

    // Pairing actions

    fun confirmPairing() {
        val current = state as? ConnectionState.Pairing ?: return
        // Only the device that asked, on the connection it asked on, can become trusted.
        val session = pairingSessionId?.let { sessions[it] }?.takeIf { it.isOpen && it.peerId == current.peerId }
        if (session == null) {
            pairingManager.rejectPairing()
            pairingSessionId = null
            state = ConnectionState.Failed("${current.peerName} disconnected before pairing finished")
            return
        }
        pairingManager.confirmPairing()
        trustStore.updateFingerprint(current.peerId, session.peerFingerprint)
        // The Mac may start sending the moment it gets our answer.
        session.authenticated = true
        session.send(PairResponseMessage(accepted = true, publicKey = cryptoService.publicKeyBase64))
        markAuthenticated(session)
        NotificationHelper.showPairedNotification(context, current.peerName)
        session.send(ClipboardModeMessage(clipboardManager.syncMode.id))
        flushPendingClipboard()
        pairingSessionId = null
        publishPeers()
        try { MacDroidApplication.discoveryService.stopBrowsing() } catch (e: Exception) {}
    }

    fun rejectPairing() {
        pairingManager.rejectPairing()
        val session = pairingSessionId?.let { sessions[it] }
        session?.send(PairResponseMessage(accepted = false, publicKey = "", reason = "Pairing declined by user"))
        state = ConnectionState.Failed("Pairing declined")
        session?.closeAfterSend("pairing declined")
        pairingSessionId = null
        try { MacDroidApplication.discoveryService.startBrowsing() } catch (e: Exception) {}
    }

    fun requestPairing() {
        val session = primary() ?: run { log("Cannot pair: not connected"); return }
        val settings = DexoLinkSettings.getInstance(context)
        val existing = trustStore.getPairedDevice()
        if (!settings.multiPairedDevices.value && existing != null && !trustStore.isPairedWith(session.peerId, session.peerName)) {
            log("Already paired with ${existing.deviceName}. Unpair first or enable Multiple Paired Devices.")
            return
        }
        sendPairRequest(session)
    }

    private fun sendPairRequest(session: PeerSession) {
        pairingSessionId = session.sessionId
        session.pairing = true
        session.pairRequestSent = true
        state = ConnectionState.Connecting("Pairing request sent to ${session.peerName.ifEmpty { "Mac" }}...")
        session.send(PairRequestMessage(publicKey = cryptoService.publicKeyBase64))
    }

    fun unpairCurrentDevice() {
        val paired = trustStore.getPairedDevice()
        val name = paired?.deviceName
        val session = paired?.let { sessionForDevice(it.deviceId) } ?: primary()
        session?.send(UnpairMessage)
        if (paired != null) trustStore.unpairDevice(paired.deviceId) else trustStore.unpairDevice()
        if (paired != null) { knownTargets.remove(paired.deviceId); saveKnownTargets() }
        pairingManager.unpair()
        try { transferManager.cancelAll() } catch (e: Exception) {}
        userExplicitlyDisconnected = true
        session?.closeAfterSend("unpaired by user")
        state = ConnectionState.Disconnected
        NotificationHelper.showUnpairedNotification(context, name)
    }

    fun unpairDevice(deviceId: String? = null) {
        if (deviceId == null) { unpairCurrentDevice(); return }
        val dev = trustStore.getTrustedDevices().firstOrNull { it.deviceId == deviceId }
        trustStore.unpairDevice(deviceId)
        knownTargets.remove(deviceId)
        saveKnownTargets()
        sessionForDevice(deviceId)?.let { s ->
            s.send(UnpairMessage)
            s.closeAfterSend("unpaired by user")
        }
        NotificationHelper.showUnpairedNotification(context, dev?.deviceName)
    }

    fun sendPing() {
        val now = System.currentTimeMillis()
        sessions.values.forEach { it.pingStartedAt = now; it.send(PingMessage) }
    }

    // Clipboard

    fun setClipboardSyncMode(mode: ClipboardSyncMode) {
        clipboardManager.syncMode = mode
        if (isConnected()) sendMessage(ClipboardModeMessage(mode.id))
    }

    fun sendClipboard(text: String, force: Boolean = false): Boolean {
        if (!force && !clipboardManager.canSendText(text)) return false
        val hash = clipboardManager.computeHash(text)
        val eventId = java.util.UUID.randomUUID().toString()
        val originId = clipboardManager.getDeviceId()
        val seq = (System.currentTimeMillis() % 100000).toInt()
        clipboardManager.markSentText(text, eventId, hash)
        val msg = ClipboardPushMessage(seq, text, eventId, hash, originId, System.currentTimeMillis())
        return if (sessions.values.any { it.authenticated }) {
            log("Clipboard sent (${text.length} chars)")
            sendMessage(msg)
            true
        } else {
            clipboardManager.queueOutgoingText(text, eventId, hash)
            log("Clipboard queued until a device connects")
            triggerAutoReconnect()
            true
        }
    }

    fun sendClipboardImage(uri: Uri, mimeType: String = "image/png", force: Boolean = false): Boolean {
        if (clipboardManager.syncMode == ClipboardSyncMode.DISABLED || clipboardManager.syncMode == ClipboardSyncMode.MAC_TO_ANDROID) return false
        val clipboardDir = File(context.cacheDir, "clipboard").apply { mkdirs() }
        val tempFile = File(clipboardDir, "outgoing_${System.currentTimeMillis()}.tmp")
        var totalBytes = 0L
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                java.io.FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(65536)
                    var n: Int
                    while (input.read(buffer).also { n = it } != -1) {
                        digest.update(buffer, 0, n)
                        output.write(buffer, 0, n)
                        totalBytes += n
                    }
                }
            } ?: return false
        } catch (e: Exception) {
            tempFile.delete()
            return false
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        if (!force && !clipboardManager.canSendImage(hash)) {
            tempFile.delete()
            return false
        }
        val finalFile = File(clipboardDir, "outgoing_$hash.png")
        if (!tempFile.renameTo(finalFile)) {
            tempFile.copyTo(finalFile, overwrite = true)
            tempFile.delete()
        }
        val eventId = java.util.UUID.randomUUID().toString()
        val originId = clipboardManager.getDeviceId()
        clipboardManager.markSentImage(finalFile.absolutePath, mimeType, totalBytes, eventId, hash)
        clipboardManager.queueOutgoingImage(finalFile.absolutePath, mimeType, totalBytes, eventId, hash)
        if (sessions.values.any { it.authenticated }) {
            streamImageFile(finalFile, mimeType, eventId, hash, originId)
        } else {
            triggerAutoReconnect()
        }
        return true
    }

    /** Same as [sendClipboardImage], but reads the picture off the main thread. */
    fun sendClipboardImageAsync(uri: Uri, mimeType: String, onSent: (() -> Unit)? = null) {
        scope.launch {
            if (sendClipboardImage(uri, mimeType) && onSent != null) mainHandler.post { onSent() }
        }
    }

    private fun streamImageFile(file: File, mimeType: String, eventId: String, hash: String, originId: String) {
        scope.launch {
            try {
                sendMessage(ClipboardImageMetaMessage(eventId, hash, originId, mimeType, file.length()))
                java.io.FileInputStream(file).use { input ->
                    val buffer = ByteArray(65536)
                    var n: Int
                    var offset = 0L
                    while (input.read(buffer).also { n = it } != -1) {
                        sendMessage(ClipboardImageChunkMessage(eventId, offset, android.util.Base64.encodeToString(buffer, 0, n, android.util.Base64.NO_WRAP)))
                        offset += n
                    }
                }
                sendMessage(ClipboardImageCompleteMessage(eventId, hash))
            } catch (e: Exception) {
                log("Clipboard image send failed: ${e.message}")
            }
        }
    }

    fun flushPendingClipboard() {
        if (!sessions.values.any { it.authenticated }) return
        val pending = clipboardManager.getPendingItems()
        if (pending.isEmpty()) {
            com.macdroid.service.DexoLinkNotificationListenerService.flushPending(this)
            return
        }
        val originId = clipboardManager.getDeviceId()
        val now = System.currentTimeMillis()
        for (item in pending) {
            if (now - (flushedAt[item.id] ?: 0L) < 5000L) continue
            flushedAt[item.id] = now
            if (item.type == "text" && !item.text.isNullOrEmpty()) {
                sendMessage(ClipboardPushMessage((System.currentTimeMillis() % 100000).toInt(), item.text, item.id, item.hash, originId, item.timestamp))
            } else if (item.type == "image" && !item.filePath.isNullOrEmpty()) {
                val file = File(item.filePath)
                if (file.exists() && file.length() > 0) streamImageFile(file, item.mimeType, item.id, item.hash, originId)
            }
        }
        com.macdroid.service.DexoLinkNotificationListenerService.flushPending(this)
    }

    fun triggerAutoReconnect() {
        if (userExplicitlyDisconnected || !autoReconnect) return
        if (sessions.values.any { it.authenticated }) return
        val now = System.currentTimeMillis()
        if (now - lastAutoReconnectAt in 0 until AUTO_RECONNECT_MIN_INTERVAL_MS) return
        lastAutoReconnectAt = now
        connectKnownDevices()
        if (sessions.isEmpty() && knownTargets.isEmpty() && lastConnectedHost.isNullOrBlank()) {
            try { MacDroidApplication.discoveryService.restartBrowsing() } catch (e: Exception) {}
        }
    }

    // Transfers

    fun sendFile(uri: Uri, targetDeviceId: String? = null) {
        val target = targetDeviceId ?: primary()?.takeIf { it.authenticated }?.peerId
        transferManager.sendFile(uri, target)
    }

    fun cancelTransfer(transferId: String) = transferManager.cancelTransfer(transferId)
    fun pauseTransfer(transferId: String) = transferManager.pauseTransfer(transferId)
    fun unpauseTransfer(transferId: String) = transferManager.unpauseTransfer(transferId)
    fun deleteCompletedTransfer(transferId: String) = transferManager.deleteCompletedTransfer(transferId)
    fun deleteCompletedTransfers(transferIds: Set<String>) = transferManager.deleteCompletedTransfers(transferIds)
    fun clearCompletedTransfers() = transferManager.clearCompletedTransfers()
    fun resumeTransfer(transferId: String) = transferManager.resumeTransfer(transferId)

    // Teardown

    fun disconnect(disableAutoReconnect: Boolean = true) {
        if (disableAutoReconnect) {
            userExplicitlyDisconnected = true
            autoReconnect = false
            reconnectJobs.values.forEach { it.cancel() }
            reconnectJobs.clear()
            try { transferManager.cancelAll() } catch (e: Exception) {}
        }
        val closing = sessions.values.toList()
        closing.forEach { if (it.peerId.isNotEmpty()) heldDeviceIds.add(it.peerId) }
        scope.launch { closing.forEach { it.goodbye() } }
        sessions.clear()
        streamTargets.clear()
        primarySessionId = null
        if (disableAutoReconnect || !autoReconnect) state = ConnectionState.Disconnected
        publishPeers()
        try {
            DexoLinkTileService.requestUpdate(context.applicationContext)
            DexoLinkTileService.onServiceStateChanged()
        } catch (e: Exception) {}
    }

    fun disconnectDevice(deviceId: String) {
        heldDeviceIds.add(deviceId)
        val session = sessionForDevice(deviceId) ?: return
        scope.launch { session.goodbye() }
    }

    fun shutdown() {
        disconnect(disableAutoReconnect = true)
        stopServer()
        heartbeatJob?.cancel()
        scope.cancel()
    }

    private fun log(msg: String) {
        Log.d(TAG, msg)
        mainHandler.post { for (l in listeners) l.onLog(msg) }
    }
}
