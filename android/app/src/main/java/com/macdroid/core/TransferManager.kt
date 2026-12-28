package com.macdroid.core

import android.content.Context
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import com.macdroid.networking.*
import com.macdroid.storage.DexoLinkSettings
import com.macdroid.storage.TrustStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.security.MessageDigest
import java.util.*
import java.util.concurrent.ConcurrentHashMap

data class PendingIncomingTransfer(
    val transferId: String,
    val totalSize: Long,
    val peerName: String = "MacBook",
    val peerId: String? = null,
    val timestamp: Long = System.currentTimeMillis()
)

enum class TransferStatus {
    PENDING,
    TRANSFERRING,
    PAUSED,
    VERIFYING,
    COMPLETED,
    FAILED,
    CANCELLED
}

data class TransferItem(
    val id: String,
    val fileId: String,
    val name: String,
    val size: Long,
    var bytesTransferred: Long = 0L,
    var progress: Float = 0f,
    val isOutgoing: Boolean,
    var state: TransferStatus = TransferStatus.PENDING,
    val uri: Uri? = null,
    var localFile: File? = null,
    val startTime: Long = System.currentTimeMillis(),
    var speedBytesPerSec: Double = 0.0,
    var errorMessage: String? = null,
    val peerId: String? = null
) {
    val etaSeconds: Long
        get() = if (speedBytesPerSec > 1024 && size > bytesTransferred) {
            ((size - bytesTransferred) / speedBytesPerSec).toLong()
        } else 0L
}

interface TransferEventListener {
    fun onTransferUpdated(item: TransferItem)
    fun onTransferCompleted(item: TransferItem)
    fun onTransferFailed(item: TransferItem, error: String)
    fun onTransfersListChanged() {}
}

class TransferManager(
    private val context: Context,
    private val trustStore: TrustStore,
    private val isConnectionActive: (String?) -> Boolean = { true },
    private val sendCallback: (ProtocolMessage, String?) -> Unit
) {
    companion object {
        private const val TAG = "TransferManager"
        const val MAX_FILE_SIZE = 10L * 1024 * 1024 * 1024
        /** Largest file allowed while "Large files" is off in Settings. */
        const val NORMAL_FILE_LIMIT = 1L * 1024 * 1024 * 1024
        private const val PROGRESS_REPORT_BYTES = 4L * 1024 * 1024
        private const val ANSWER_TIMEOUT_MS = 120_000L
        private const val MAX_FINISHED_ITEMS = 200
        private const val MAX_WAITING_REQUESTS = 20
    }

    private val fileStreamer = FileStreamer(context)
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<TransferEventListener>()

    val activeTransfers = ConcurrentHashMap<String, TransferItem>()
    val completedTransfers = Collections.synchronizedList(mutableListOf<TransferItem>())
    val pendingIncomingTransfer = MutableStateFlow<PendingIncomingTransfer?>(null)
    /** Requests that arrived while another one was still waiting for an answer. */
    private val waitingRequests = kotlin.collections.ArrayDeque<PendingIncomingTransfer>()
    val pausedTransferIds = Collections.synchronizedSet(mutableSetOf<String>())

    private class Receiver(
        val transferId: String,
        val peerId: String?,
        val file: File,
        val raf: java.io.RandomAccessFile,
        val channel: java.nio.channels.FileChannel,
        val digest: MessageDigest,
        val expectedSize: Long,
        var received: Long = 0L,
        var lastReported: Long = 0L,
        var lastNotify: Long = 0L,
        var windowStart: Long = System.currentTimeMillis(),
        var windowBytes: Long = 0L,
        @Volatile var writeError: String? = null
    )

    /** Ordered background writer so the socket keeps reading while flash catches up. */
    private class DiskWriter {
        private val queue = java.util.concurrent.ArrayBlockingQueue<() -> Unit>(48)
        private val thread = Thread({
            while (true) {
                val task = try { queue.take() } catch (e: InterruptedException) { return@Thread }
                try { task() } catch (e: Exception) { Log.e(TAG, "Disk task failed: ${e.message}") }
            }
        }, "DexoLink-DiskWriter").apply { isDaemon = true; start() }

        fun submit(task: () -> Unit) = queue.put(task)
    }

    private val diskWriter = DiskWriter()

    private val receivers = ConcurrentHashMap<String, Receiver>()

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var lowLatencyLock: WifiManager.WifiLock? = null

    val downloadDirectory: File by lazy {
        val publicDownloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val dexoFolder = File(publicDownloads, "DexoLink")
        if (!dexoFolder.exists()) dexoFolder.mkdirs()
        if (dexoFolder.canWrite()) {
            dexoFolder
        } else {
            val appDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
            File(appDir, "DexoLink").apply { mkdirs() }
        }
    }

    @Synchronized
    private fun acquireLocks() {
        try {
            if (wakeLock == null) {
                val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DexoLink:ActiveFileTransfer")?.apply { setReferenceCounted(false) }
            }
            if (wakeLock?.isHeld != true) wakeLock?.acquire(60 * 60 * 1000L)
            if (wifiLock == null) {
                val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                @Suppress("DEPRECATION")
                wifiLock = wm?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "DexoLink:TransferWifiLock")?.apply { setReferenceCounted(false) }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    lowLatencyLock = wm?.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "DexoLink:TransferLowLatency")?.apply { setReferenceCounted(false) }
                }
            }
            if (wifiLock?.isHeld != true) wifiLock?.acquire()
            if (lowLatencyLock?.isHeld != true) lowLatencyLock?.acquire()
        } catch (e: Exception) {
            Log.w(TAG, "Could not acquire transfer locks: ${e.message}")
        }
    }

    @Synchronized
    private fun releaseLocksIfIdle() {
        if (activeTransfers.isEmpty() && receivers.isEmpty()) {
            try {
                if (wakeLock?.isHeld == true) wakeLock?.release()
                if (wifiLock?.isHeld == true) wifiLock?.release()
                if (lowLatencyLock?.isHeld == true) lowLatencyLock?.release()
            } catch (e: Exception) {
            }
        }
    }

    fun cleanup() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
            if (wifiLock?.isHeld == true) wifiLock?.release()
            if (lowLatencyLock?.isHeld == true) lowLatencyLock?.release()
        } catch (e: Exception) {
        }
    }

    fun addListener(listener: TransferEventListener) {
        if (!listeners.contains(listener)) listeners.add(listener)
    }

    fun removeListener(listener: TransferEventListener) {
        listeners.remove(listener)
    }

    fun acceptPendingTransfer(transferId: String) {
        val pending = takePending(transferId) ?: return
        val item = TransferItem(transferId, "", "Incoming file...", pending.totalSize, isOutgoing = false, state = TransferStatus.TRANSFERRING, peerId = pending.peerId)
        activeTransfers[transferId] = item
        acquireLocks()
        notifyUpdate(item)
        sendCallback(TransferResponseMessage(transferId, accepted = true), pending.peerId)
    }

    fun declinePendingTransfer(transferId: String) {
        val pending = takePending(transferId) ?: return
        sendCallback(TransferResponseMessage(transferId, accepted = false), pending.peerId)
    }

    private fun addPending(request: PendingIncomingTransfer) {
        if (synchronized(waitingRequests) { waitingRequests.size } >= MAX_WAITING_REQUESTS) {
            sendCallback(TransferResponseMessage(request.transferId, false), request.peerId)
            return
        }
        synchronized(waitingRequests) {
            if (pendingIncomingTransfer.value == null) pendingIncomingTransfer.value = request else waitingRequests.addLast(request)
        }
        com.macdroid.service.NotificationHelper.showIncomingRequestNotification(context, request)
        scope.launch {
            delay(ANSWER_TIMEOUT_MS)
            declinePendingTransfer(request.transferId)
        }
    }

    /** Removes a request that is waiting for an answer and shows the next one, if any. */
    private fun takePending(transferId: String): PendingIncomingTransfer? = synchronized(waitingRequests) {
        val current = pendingIncomingTransfer.value
        val taken = if (current?.transferId == transferId) {
            pendingIncomingTransfer.value = waitingRequests.removeFirstOrNull()
            current
        } else {
            waitingRequests.firstOrNull { it.transferId == transferId }?.also { waitingRequests.remove(it) }
        }
        if (taken != null) com.macdroid.service.NotificationHelper.cancelIncomingRequestNotification(context)
        taken
    }

    private fun dropPendingFrom(peerId: String) {
        val ids = synchronized(waitingRequests) {
            (listOfNotNull(pendingIncomingTransfer.value) + waitingRequests).filter { it.peerId == peerId }.map { it.transferId }
        }
        ids.forEach { takePending(it) }
    }

    private fun addFinished(item: TransferItem) {
        synchronized(completedTransfers) {
            completedTransfers.add(0, item)
            while (completedTransfers.size > MAX_FINISHED_ITEMS) completedTransfers.removeAt(completedTransfers.lastIndex)
        }
    }

    /** Ends a transfer as failed, frees its resources and shows why. */
    private fun fail(transferId: String, reason: String) {
        val item = activeTransfers.remove(transferId) ?: return
        pausedTransferIds.remove(transferId)
        item.state = TransferStatus.FAILED
        item.errorMessage = reason
        addFinished(item)
        dropReceivers(transferId)
        releaseLocksIfIdle()
        notifyUpdate(item)
        notifyFailed(item, reason)
    }

    /** The transfer, but only for the device it belongs to. */
    private fun activeItem(transferId: String, fromPeerId: String?): TransferItem? =
        activeTransfers[transferId]?.takeIf { it.peerId == null || fromPeerId == null || it.peerId == fromPeerId }

    private fun sizeLimit(): Long =
        if (DexoLinkSettings.getInstance(context).largeFilesSync.value) MAX_FILE_SIZE else NORMAL_FILE_LIMIT

    // Sender

    fun sendFile(uri: Uri, targetDeviceId: String? = null) {
        scope.launch {
            val transferId = UUID.randomUUID().toString()
            val filename = try { fileStreamer.getFileName(uri) } catch (e: Exception) { "file" }
            fun refuse(size: Long, reason: String) {
                Log.w(TAG, "Not sending: $reason")
                activeTransfers[transferId] = TransferItem(transferId, "", filename, maxOf(size, 0L), isOutgoing = true, uri = uri, peerId = targetDeviceId)
                fail(transferId, reason)
            }
            try {
                if (!isConnectionActive(targetDeviceId)) {
                    refuse(0L, "Not connected")
                    return@launch
                }
                val (reportedSize, _) = fileStreamer.getFileMetadata(uri)
                // Some apps don't say how big a shared file is; count it instead of dropping it.
                val size = if (reportedSize > 0) reportedSize else fileStreamer.countBytes(uri, sizeLimit() + 1)
                if (size <= 0) {
                    refuse(size, "The file is empty or can't be read")
                    return@launch
                }
                if (size > sizeLimit()) {
                    refuse(size, if (size > MAX_FILE_SIZE) "File is over the 10 GB limit" else "Files over 1 GB are turned off in Settings")
                    return@launch
                }
                val fileId = UUID.randomUUID().toString()
                val item = TransferItem(transferId, fileId, filename, size, isOutgoing = true, state = TransferStatus.PENDING, uri = uri, peerId = targetDeviceId)
                activeTransfers[transferId] = item
                acquireLocks()
                notifyUpdate(item)
                sendCallback(TransferRequestMessage(transferId, 1, size), targetDeviceId)
                delay(ANSWER_TIMEOUT_MS)
                if (activeTransfers[transferId]?.state == TransferStatus.PENDING) {
                    sendCallback(CancelMessage(transferId), targetDeviceId)
                    fail(transferId, "No answer from the other device")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start transfer: ${e.message}", e)
                refuse(0L, "Can't read this file")
            }
        }
    }

    fun pauseTransfer(id: String) {
        activeTransfers[id]?.takeIf { it.state == TransferStatus.TRANSFERRING }?.let {
            pausedTransferIds.add(id)
            it.state = TransferStatus.PAUSED
            it.speedBytesPerSec = 0.0
            notifyUpdate(it)
            sendCallback(PauseMessage(id), it.peerId)
        }
    }

    fun unpauseTransfer(id: String) {
        pausedTransferIds.remove(id)
        activeTransfers[id]?.takeIf { it.state == TransferStatus.PAUSED }?.let {
            it.state = TransferStatus.TRANSFERRING
            notifyUpdate(it)
            sendCallback(ResumeMessage(id), it.peerId)
        }
    }

    fun deleteCompletedTransfer(id: String) {
        synchronized(completedTransfers) { completedTransfers.removeAll { it.id == id } }
        notifyListChanged()
    }

    fun deleteCompletedTransfers(ids: Set<String>) {
        synchronized(completedTransfers) { completedTransfers.removeAll { ids.contains(it.id) } }
        notifyListChanged()
    }

    fun clearCompletedTransfers() {
        synchronized(completedTransfers) { completedTransfers.clear() }
        notifyListChanged()
    }

    fun cancelTransfer(id: String) {
        pausedTransferIds.remove(id)
        val item = activeTransfers.remove(id)
        sendCallback(CancelMessage(id), item?.peerId)
        if (item != null) {
            item.state = TransferStatus.CANCELLED
            addFinished(item)
            notifyUpdate(item)
            notifyListChanged()
        }
        dropReceivers(id)
        releaseLocksIfIdle()
    }

    fun cancelAll() {
        activeTransfers.keys().toList().forEach { cancelTransfer(it) }
    }

    fun resumeTransfer(id: String) {
        val item = synchronized(completedTransfers) { completedTransfers.firstOrNull { it.id == id } } ?: return
        if (item.isOutgoing && item.uri != null) {
            completedTransfers.remove(item)
            notifyListChanged()
            sendFile(item.uri, item.peerId)
        }
    }

    fun handlePeerDisconnected(peerId: String?) {
        if (peerId.isNullOrEmpty()) return
        dropPendingFrom(peerId)
        // A file whose last byte is here only needs checking, so let that finish.
        val ids = activeTransfers.values
            .filter { it.peerId == peerId && (it.isOutgoing || it.state != TransferStatus.VERIFYING) }
            .map { it.id }
        ids.forEach { fail(it, "Device disconnected") }
        if (ids.isNotEmpty()) notifyListChanged()
        releaseLocksIfIdle()
    }

    private fun dropReceivers(transferId: String) {
        for ((fileId, r) in receivers) {
            if (r.transferId == transferId) {
                receivers.remove(fileId)
                diskWriter.submit { try { r.channel.close(); r.raf.close(); r.file.delete() } catch (e: Exception) {} }
            }
        }
    }

    // Incoming protocol messages (called on the session's receive thread)

    fun handleIncomingMessage(message: ProtocolMessage, fromPeerId: String? = null) {
        when (message) {
            is TransferRequestMessage -> onTransferRequest(message, fromPeerId)
            is TransferResponseMessage -> onTransferResponse(message, fromPeerId)
            is FileMetaMessage -> onFileMeta(message, fromPeerId)
            is FileChunkMessage -> onChunk(message, fromPeerId)
            is FileCompleteMessage -> onFileComplete(message, fromPeerId)
            is FileAckMessage -> onFileAck(message, fromPeerId)
            is CancelMessage -> {
                takePending(message.transferId)
                val item = activeItem(message.transferId, fromPeerId)
                if (item != null) {
                    activeTransfers.remove(message.transferId)
                    pausedTransferIds.remove(message.transferId)
                    item.state = TransferStatus.CANCELLED
                    addFinished(item)
                    dropReceivers(message.transferId)
                    notifyUpdate(item)
                    notifyListChanged()
                }
                releaseLocksIfIdle()
            }
            is ProgressMessage -> {
                val item = activeItem(message.transferId, fromPeerId)
                if (item != null && item.isOutgoing) {
                    item.bytesTransferred = message.bytesReceived
                    item.progress = if (item.size > 0) minOf(0.99f, message.bytesReceived.toFloat() / item.size) else 0f
                    notifyUpdate(item)
                }
            }
            is PauseMessage -> {
                activeItem(message.transferId, fromPeerId)?.takeIf { it.state == TransferStatus.TRANSFERRING }?.let {
                    pausedTransferIds.add(message.transferId)
                    it.state = TransferStatus.PAUSED
                    it.speedBytesPerSec = 0.0
                    notifyUpdate(it)
                }
            }
            is ResumeMessage -> {
                pausedTransferIds.remove(message.transferId)
                activeItem(message.transferId, fromPeerId)?.takeIf { it.state == TransferStatus.PAUSED }
                    ?.let { it.state = TransferStatus.TRANSFERRING; notifyUpdate(it) }
            }
            else -> {}
        }
    }

    private fun onTransferRequest(message: TransferRequestMessage, fromPeerId: String?) {
        if (!isConnectionActive(fromPeerId) || activeTransfers.containsKey(message.transferId)) {
            sendCallback(TransferResponseMessage(message.transferId, false), fromPeerId)
            return
        }
        if (message.totalSize <= 0 || message.totalSize > sizeLimit()) {
            sendCallback(TransferResponseMessage(message.transferId, false), fromPeerId)
            return
        }
        try {
            val free = android.os.StatFs(downloadDirectory.absolutePath).availableBytes
            if (free < message.totalSize + 100L * 1024 * 1024) {
                Log.w(TAG, "Rejecting transfer: not enough storage")
                sendCallback(TransferResponseMessage(message.transferId, false), fromPeerId)
                return
            }
        } catch (e: Exception) {
        }
        val settings = DexoLinkSettings.getInstance(context)
        if (!settings.quickFileSharing.value) {
            sendCallback(TransferResponseMessage(message.transferId, false), fromPeerId)
            return
        }
        val peerName = trustStore.getTrustedDevices().firstOrNull { it.deviceId == fromPeerId }?.deviceName
            ?: trustStore.getPairedDevice()?.deviceName ?: "Paired device"
        if (settings.autoAcceptPaired.value) {
            val item = TransferItem(message.transferId, "", "Incoming file...", message.totalSize, isOutgoing = false, state = TransferStatus.TRANSFERRING, peerId = fromPeerId)
            activeTransfers[message.transferId] = item
            acquireLocks()
            notifyUpdate(item)
            sendCallback(TransferResponseMessage(message.transferId, true), fromPeerId)
        } else {
            addPending(PendingIncomingTransfer(message.transferId, message.totalSize, peerName, fromPeerId))
        }
    }

    private fun onTransferResponse(message: TransferResponseMessage, fromPeerId: String?) {
        val item = activeItem(message.transferId, fromPeerId) ?: return
        // Only the first answer to our own request counts.
        if (!item.isOutgoing || item.state != TransferStatus.PENDING) return
        if (message.accepted) {
            item.state = TransferStatus.TRANSFERRING
            acquireLocks()
            notifyUpdate(item)
            val uri = item.uri ?: return
            scope.launch { streamFile(item, uri) }
        } else {
            item.state = TransferStatus.FAILED
            item.errorMessage = "Transfer declined by peer"
            activeTransfers.remove(message.transferId)
            addFinished(item)
            releaseLocksIfIdle()
            notifyUpdate(item)
            notifyFailed(item, "Declined by peer")
        }
    }

    private fun onFileMeta(message: FileMetaMessage, fromPeerId: String?) {
        // A file may only follow a request that was accepted, and may not be bigger than announced.
        val accepted = activeItem(message.transferId, fromPeerId)?.takeIf { !it.isOutgoing && it.localFile == null }
        if (accepted == null || message.size !in 1..accepted.size || receivers.containsKey(message.fileId)) {
            Log.w(TAG, "Refusing a file that wasn't accepted")
            sendCallback(CancelMessage(message.transferId), fromPeerId)
            return
        }
        try {
            val destination = FileStreamer.getSafeDestinationFile(downloadDirectory, FileStreamer.sanitizeFilename(message.name))
            destination.createNewFile()
            destination.setExecutable(false, false)
            val raf = java.io.RandomAccessFile(destination, "rw")
            raf.setLength(0)
            val existing = activeTransfers[message.transferId]
            receivers[message.fileId] = Receiver(message.transferId, fromPeerId ?: existing?.peerId, destination, raf, raf.channel, MessageDigest.getInstance("SHA-256"), message.size)
            acquireLocks()
            val item = TransferItem(message.transferId, message.fileId, destination.name, message.size, isOutgoing = false, state = TransferStatus.TRANSFERRING, localFile = destination, peerId = fromPeerId ?: existing?.peerId)
            activeTransfers[message.transferId] = item
            notifyUpdate(item)
        } catch (e: Exception) {
            Log.e(TAG, "Cannot create destination file: ${e.message}", e)
            sendCallback(CancelMessage(message.transferId), fromPeerId)
            fail(message.transferId, "Could not save the file")
        }
    }

    private fun receiver(fileId: String, fromPeerId: String?): Receiver? =
        receivers[fileId]?.takeIf { it.peerId == null || fromPeerId == null || it.peerId == fromPeerId }

    private fun onChunk(message: FileChunkMessage, fromPeerId: String?) {
        val r = receiver(message.fileId, fromPeerId) ?: return
        val data = message.payload()
        if (r.received + data.size > r.expectedSize || message.offset != r.received) {
            Log.w(TAG, "Chunk out of range for ${r.file.name} (offset ${message.offset}, have ${r.received}); aborting")
            sendCallback(CancelMessage(r.transferId), r.peerId)
            fail(r.transferId, "The file arrived damaged")
            return
        }
        try {
            val offset = message.offset
            diskWriter.submit {
                if (r.writeError == null) {
                    try {
                        val buffer = java.nio.ByteBuffer.wrap(data)
                        while (buffer.hasRemaining()) r.channel.write(buffer, offset + buffer.position())
                        r.digest.update(data)
                    } catch (e: Exception) {
                        r.writeError = e.message ?: "write failed"
                        Log.e(TAG, "Chunk write failed: ${e.message}", e)
                    }
                }
            }
            r.received += data.size
            r.windowBytes += data.size

            val now = System.currentTimeMillis()
            val item = activeTransfers[r.transferId]
            if (item != null) {
                item.bytesTransferred = r.received
                item.progress = if (r.expectedSize > 0) r.received.toFloat() / r.expectedSize else 0f
                val windowMs = now - r.windowStart
                if (windowMs >= 1000L) {
                    item.speedBytesPerSec = r.windowBytes * 1000.0 / windowMs
                    r.windowStart = now
                    r.windowBytes = 0
                }
                if (now - r.lastNotify >= 150L || r.received >= r.expectedSize) {
                    r.lastNotify = now
                    notifyUpdate(item)
                }
            }
            if (r.received - r.lastReported >= PROGRESS_REPORT_BYTES || r.received >= r.expectedSize) {
                r.lastReported = r.received
                sendCallback(ProgressMessage(r.transferId, message.fileId, r.received), r.peerId)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Chunk write failed: ${e.message}", e)
        }
    }

    private fun onFileComplete(message: FileCompleteMessage, fromPeerId: String?) {
        val r = receiver(message.fileId, fromPeerId) ?: return
        receivers.remove(message.fileId)
        activeTransfers[r.transferId]?.state = TransferStatus.VERIFYING
        diskWriter.submit { finishFile(r, message) }
    }

    private fun finishFile(r: Receiver, message: FileCompleteMessage) {
        try {
            r.channel.force(true)
            r.channel.close()
            r.raf.close()
        } catch (e: Exception) {
        }
        val computed = r.digest.digest().joinToString("") { "%02x".format(it) }
        val verified = r.writeError == null && computed.equals(message.sha256, ignoreCase = true) && r.received == r.expectedSize
        sendCallback(FileAckMessage(message.fileId, verified), r.peerId)
        val item = activeTransfers.remove(r.transferId)
        releaseLocksIfIdle()
        if (item == null) {
            // Cancelled while the last bytes were being written.
            r.file.delete()
            return
        }
        if (verified) {
            item.state = TransferStatus.COMPLETED
            item.progress = 1f
            item.bytesTransferred = item.size
            item.localFile = r.file
            addFinished(item)
            notifyUpdate(item)
            notifyCompleted(item)
            try {
                android.media.MediaScannerConnection.scanFile(context, arrayOf(r.file.absolutePath), null, null)
            } catch (e: Exception) {
            }
        } else {
            r.file.delete()
            item.state = TransferStatus.FAILED
            item.errorMessage = r.writeError?.let { "Could not save: $it" } ?: "Checksum mismatch"
            addFinished(item)
            notifyUpdate(item)
            notifyFailed(item, item.errorMessage ?: "Checksum mismatch")
        }
    }

    private fun onFileAck(message: FileAckMessage, fromPeerId: String?) {
        val entry = activeTransfers.entries.firstOrNull {
            it.value.isOutgoing && it.value.fileId == message.fileId && activeItem(it.key, fromPeerId) != null
        } ?: return
        activeTransfers.remove(entry.key)
        val item = entry.value
        releaseLocksIfIdle()
        if (message.verified) {
            item.state = TransferStatus.COMPLETED
            item.progress = 1f
            item.bytesTransferred = item.size
            addFinished(item)
            notifyUpdate(item)
            notifyCompleted(item)
        } else {
            item.state = TransferStatus.FAILED
            item.errorMessage = "Peer verification failed"
            addFinished(item)
            notifyUpdate(item)
            notifyFailed(item, "Peer checksum failure")
        }
    }

    private suspend fun streamFile(item: TransferItem, uri: Uri) {
        val transferId = item.id
        try {
            val filename = fileStreamer.getFileName(uri)
            val (_, mimeType) = fileStreamer.getFileMetadata(uri)
            sendCallback(FileMetaMessage(transferId, item.fileId, filename, item.size, mimeType), item.peerId)

            val input = context.contentResolver.openInputStream(uri) ?: throw IllegalStateException("Cannot open $uri")
            val digest = MessageDigest.getInstance("SHA-256")
            var offset = 0L
            var lastNotify = System.currentTimeMillis()
            var windowStart = lastNotify
            var windowBytes = 0L
            var stopped = false

            coroutineScope {
                // Read and hash ahead of the socket so disk and network work overlap.
                val chunks = kotlinx.coroutines.channels.Channel<ByteArray>(capacity = 6)
                val reader = launch(Dispatchers.IO) {
                    input.use { stream ->
                        while (isActive) {
                            val buffer = ByteArray(FileStreamer.CHUNK_SIZE)
                            var read = 0
                            while (read < buffer.size) {
                                val n = stream.read(buffer, read, buffer.size - read)
                                if (n < 0) break
                                read += n
                            }
                            if (read <= 0) break
                            val chunk = if (read == buffer.size) buffer else buffer.copyOf(read)
                            digest.update(chunk)
                            chunks.send(chunk)
                            if (read < buffer.size) break
                        }
                    }
                    chunks.close()
                }

                for (chunk in chunks) {
                    while (pausedTransferIds.contains(transferId) && activeTransfers.containsKey(transferId)) delay(100)
                    // Cancelled, or the other device went away.
                    if (!activeTransfers.containsKey(transferId)) {
                        reader.cancel()
                        stopped = true
                        return@coroutineScope
                    }
                    sendCallback(FileChunkMessage(item.fileId, offset, bytes = chunk), item.peerId)
                    offset += chunk.size
                    windowBytes += chunk.size

                    val now = System.currentTimeMillis()
                    val live = activeTransfers[transferId]
                    if (live == null) {
                        reader.cancel()
                        stopped = true
                        return@coroutineScope
                    }
                    live.bytesTransferred = offset
                    live.progress = if (item.size > 0) minOf(0.99f, offset.toFloat() / item.size) else 0f
                    if (now - windowStart >= 1000L) {
                        live.speedBytesPerSec = windowBytes * 1000.0 / (now - windowStart)
                        windowStart = now
                        windowBytes = 0
                    }
                    if (now - lastNotify >= 150L || offset >= item.size) {
                        lastNotify = now
                        notifyUpdate(live)
                    }
                }
            }
            if (stopped) {
                releaseLocksIfIdle()
                return
            }
            if (offset != item.size) throw IllegalStateException("File changed while it was being sent")

            val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
            pausedTransferIds.remove(transferId)
            sendCallback(FileCompleteMessage(item.fileId, sha256), item.peerId)
            activeTransfers[transferId]?.let {
                it.state = TransferStatus.VERIFYING
                notifyUpdate(it)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Streaming failed: ${e.message}", e)
            pausedTransferIds.remove(transferId)
            val failed = activeTransfers.remove(transferId) ?: return
            sendCallback(CancelMessage(transferId), failed.peerId)
            failed.state = TransferStatus.FAILED
            failed.errorMessage = e.localizedMessage
            addFinished(failed)
            releaseLocksIfIdle()
            notifyUpdate(failed)
            notifyListChanged()
            notifyFailed(failed, e.localizedMessage ?: "Stream error")
        }
    }

    private fun notifyUpdate(item: TransferItem) {
        // Hand out a copy: the original keeps changing on the network thread.
        val snapshot = item.copy()
        mainHandler.post { for (l in listeners) l.onTransferUpdated(snapshot) }
    }

    private fun notifyCompleted(item: TransferItem) {
        // Hand out a copy: the original keeps changing on the network thread.
        val snapshot = item.copy()
        mainHandler.post { for (l in listeners) l.onTransferCompleted(snapshot) }
    }

    private fun notifyFailed(item: TransferItem, error: String) {
        // Hand out a copy: the original keeps changing on the network thread.
        val snapshot = item.copy()
        mainHandler.post { for (l in listeners) l.onTransferFailed(snapshot, error) }
    }

    fun notifyListChanged() {
        mainHandler.post { for (l in listeners) l.onTransfersListChanged() }
    }
}
