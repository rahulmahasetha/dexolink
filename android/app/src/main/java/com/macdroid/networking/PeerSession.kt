package com.macdroid.networking

import android.util.Log
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket
import java.util.UUID
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLSocket

data class PeerInfo(
    val sessionId: String,
    val deviceId: String,
    val deviceName: String,
    val address: String,
    val isIncoming: Boolean,
    val authenticated: Boolean,
    val platform: String,
    val caps: Set<String>,
    val latencyMs: Long?
)

class PeerSession(
    val socket: Socket,
    val isIncoming: Boolean,
    private val codec: ProtocolCodec,
    private val onMessage: (PeerSession, ProtocolMessage) -> Unit,
    private val onClosed: (PeerSession, String?) -> Unit
) {
    companion object {
        private const val TAG = "PeerSession"
        private const val READ_TIMEOUT_MS = 90_000
        /** Before a peer has proven who it is, nothing it sends needs to be bigger than this. */
        private const val MAX_UNAUTHENTICATED_FRAME = 256 * 1024
    }

    val openedAt: Long = System.currentTimeMillis()
    val sessionId: String = UUID.randomUUID().toString()
    val address: String = socket.inetAddress?.hostAddress ?: "unknown"

    @Volatile var peerId: String = ""
    @Volatile var peerName: String = ""
    @Volatile var platform: String = ""
    @Volatile var caps: Set<String> = emptySet()
    @Volatile var authenticated: Boolean = false
    @Volatile var pairing: Boolean = false
    /** True when the user asked for this connection; only then may we send a pairing request on our own. */
    @Volatile var userInitiated: Boolean = false
    /** True when we dialled this address to reach a device that is already paired. */
    @Volatile var expectsPairedDevice: Boolean = false
    /** True while a pairing request we sent is waiting for its answer. */
    @Volatile var pairRequestSent: Boolean = false
    @Volatile var lastReceived: Long = System.currentTimeMillis()
    @Volatile var unansweredPings: Int = 0
    @Volatile var pingStartedAt: Long = 0L
    @Volatile var latencyMs: Long? = null
    @Volatile var inputUnavailableReported = false
    val peerFingerprint: String = (socket as? SSLSocket)?.session?.peerCertificates?.firstOrNull()?.let { TlsIdentity.fingerprint(it) } ?: ""

    private val input = DataInputStream(BufferedInputStream(socket.getInputStream(), 512 * 1024))
    private val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), 512 * 1024))
    private val closed = AtomicBoolean(false)
    private val closing = AtomicBoolean(false)
    private val sender = ThreadPoolExecutor(1, 1, 30L, TimeUnit.SECONDS, LinkedBlockingQueue()) { r ->
        Thread(r, "DexoLink-Send-${sessionId.take(6)}").apply { isDaemon = true }
    }
    private var reader: Thread? = null

    val isOpen: Boolean get() = !closed.get() && !socket.isClosed && socket.isConnected

    fun supports(cap: String): Boolean = caps.contains(cap)

    fun info(): PeerInfo = PeerInfo(sessionId, peerId, peerName, address, isIncoming, authenticated, platform, caps, latencyMs)

    fun start() {
        socket.soTimeout = READ_TIMEOUT_MS
        reader = Thread({ readLoop() }, "DexoLink-Recv-${sessionId.take(6)}").apply {
            isDaemon = true
            start()
        }
    }

    fun send(message: ProtocolMessage) {
        if (!isOpen) return
        try {
            sender.execute { write(message) }
        } catch (e: Exception) {
            Log.w(TAG, "Dropped ${message.type}: ${e.message}")
        }
    }

    fun sendBlocking(message: ProtocolMessage): Boolean {
        if (!isOpen) return false
        return try {
            val f: Future<*> = sender.submit { write(message) }
            f.get()
            isOpen
        } catch (e: Exception) {
            false
        }
    }

    private fun write(message: ProtocolMessage) {
        if (!isOpen) return
        try {
            if (message is FileChunkMessage && message.bytes != null) {
                codec.writeFileChunk(output, message)
            } else {
                output.write(codec.encode(message))
            }
            output.flush()
        } catch (e: Exception) {
            close("write failed: ${e.message}")
        }
    }

    private fun readLoop() {
        var reason: String? = null
        try {
            while (isOpen) {
                val length = input.readInt()
                val limit = if (authenticated) ProtocolCodec.MAX_MESSAGE_SIZE else MAX_UNAUTHENTICATED_FRAME
                if (length <= 0 || length > limit) {
                    throw IllegalArgumentException("Invalid frame length $length")
                }
                val payload = ByteArray(length)
                input.readFully(payload)
                lastReceived = System.currentTimeMillis()
                unansweredPings = 0
                val message = try {
                    codec.decodeMessage(payload)
                } catch (e: Exception) {
                    Log.w(TAG, "Undecodable frame from $address: ${e.message}")
                    continue
                }
                if (closing.get()) continue
                onMessage(this, message)
            }
        } catch (e: java.net.SocketTimeoutException) {
            // Pings go out every 10 s, so a silent socket means the peer is gone.
            reason = "peer silent"
        } catch (e: Exception) {
            if (isOpen) reason = e.message ?: "read ended"
        } finally {
            close(reason)
        }
    }

    /** Tells the peer we are leaving on purpose (so it won't auto-reconnect), then closes. */
    fun goodbye(reason: String = "user") {
        if (isOpen) {
            try {
                sender.submit { write(DisconnectMessage(reason)) }.get(300, TimeUnit.MILLISECONDS)
            } catch (e: Exception) {
            }
        }
        close("disconnected by user")
    }

    /** Closes once everything queued so far (for example an error or unpair notice) has been written. */
    fun closeAfterSend(reason: String? = null) {
        closing.set(true)
        try {
            sender.execute {
                // Closing right away can discard what we just sent before the peer has read it.
                try { Thread.sleep(300) } catch (e: InterruptedException) {}
                close(reason)
            }
        } catch (e: Exception) {
            close(reason)
        }
    }

    fun close(reason: String? = null) {
        if (!closed.compareAndSet(false, true)) return
        try { socket.close() } catch (e: Exception) {}
        // Cancel queued writes so a thread waiting in sendBlocking() is released.
        sender.shutdownNow().forEach { (it as? Future<*>)?.cancel(true) }
        onClosed(this, reason)
    }
}
