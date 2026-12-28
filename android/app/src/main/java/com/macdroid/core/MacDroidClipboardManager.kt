package com.macdroid.core

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Base64
import android.util.Log
import androidx.core.content.FileProvider
import com.macdroid.networking.ClipboardImageChunkMessage
import com.macdroid.networking.ClipboardImageCompleteMessage
import com.macdroid.networking.ClipboardImageMetaMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

enum class ClipboardSyncMode(val id: String, val title: String, val description: String) {
    DISABLED("disabled", "Disabled", "Clipboard synchronization paused"),
    ANDROID_TO_MAC("android_to_mac", "Android → Mac", "Copy on Android updates Mac; Mac changes ignored"),
    MAC_TO_ANDROID("mac_to_android", "Mac → Android", "Copy on Mac updates Android; Android changes ignored"),
    TWO_WAY("two_way", "Two-Way Sync", "Copy on either device updates the other");

    companion object {
        fun fromId(id: String?): ClipboardSyncMode {
            return entries.find { it.id == id } ?: TWO_WAY
        }
    }
}

data class ClipboardHistoryItem(
    val id: String = java.util.UUID.randomUUID().toString(),
    val text: String,
    val timestamp: Long = System.currentTimeMillis(),
    val isOutgoing: Boolean
)

data class PendingClipboardItem(
    val id: String = java.util.UUID.randomUUID().toString(),
    val type: String, // "text" or "image"
    val text: String? = null,
    val filePath: String? = null,
    val mimeType: String = "text/plain",
    val hash: String = "",
    val totalBytes: Long = 0L,
    val timestamp: Long = System.currentTimeMillis(),
    /** Marked secret by the app it was copied from (a password, for example). Never written to storage. */
    val sensitive: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("type", type)
        if (text != null) put("text", text)
        if (filePath != null) put("filePath", filePath)
        put("mimeType", mimeType)
        put("hash", hash)
        put("totalBytes", totalBytes)
        put("timestamp", timestamp)
    }

    companion object {
        fun fromJson(obj: JSONObject): PendingClipboardItem {
            return PendingClipboardItem(
                id = obj.optString("id", java.util.UUID.randomUUID().toString()),
                type = obj.optString("type", "text"),
                text = if (obj.has("text") && !obj.isNull("text")) obj.getString("text") else null,
                filePath = if (obj.has("filePath") && !obj.isNull("filePath")) obj.getString("filePath") else null,
                mimeType = obj.optString("mimeType", "text/plain"),
                hash = obj.optString("hash", ""),
                totalBytes = obj.optLong("totalBytes", 0L),
                timestamp = obj.optLong("timestamp", System.currentTimeMillis())
            )
        }
    }
}

private data class IncomingImageTransfer(
    val meta: ClipboardImageMetaMessage,
    val tempFile: File,
    var bytesReceived: Long = 0L
)

class MacDroidClipboardManager(private val context: Context) {
    companion object {
        private const val TAG = "MacDroidClipboard"
        private const val PREFS_NAME = "dexolink_clipboard_prefs"
        private const val KEY_SYNC_MODE = "clipboard_sync_mode"
        private const val KEY_CLIPBOARD_HISTORY = "clipboard_history"
        private const val KEY_ENHANCED_CLIPBOARD = "enhanced_clipboard_enabled"
        private const val KEY_PENDING_QUEUE = "clipboard_pending_queue"
        private const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"
        private const val APPLY_WINDOW_MS = 1500L
        private const val MAX_IMAGE_BYTES = 64L * 1024 * 1024
        private const val MAX_INCOMING_IMAGES = 4
        private const val CACHED_IMAGE_LIFETIME_MS = 24 * 60 * 60 * 1000L
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var syncMode: ClipboardSyncMode = ClipboardSyncMode.fromId(prefs.getString(KEY_SYNC_MODE, ClipboardSyncMode.TWO_WAY.id))
        set(value) {
            field = value
            prefs.edit().putString(KEY_SYNC_MODE, value.id).apply()
            Log.d(TAG, "ClipboardSyncMode persisted: ${value.title}")
        }

    /**
     * Enhanced Clipboard setting (OFF by default).
     * When enabled, improves paste compatibility across web editors (Google Docs, Notion, etc.)
     * and provides alternative paste workflows for restricted web inputs.
     */
    var isEnhancedClipboardEnabled: Boolean = prefs.getBoolean(KEY_ENHANCED_CLIPBOARD, false)
        set(value) {
            field = value
            prefs.edit().putBoolean(KEY_ENHANCED_CLIPBOARD, value).apply()
            _isEnhancedClipboardEnabledFlow.value = value
            Log.d(TAG, "Enhanced Clipboard persisted: $value")
        }

    private val _isEnhancedClipboardEnabledFlow = MutableStateFlow(isEnhancedClipboardEnabled)
    val isEnhancedClipboardEnabledFlow: StateFlow<Boolean> = _isEnhancedClipboardEnabledFlow.asStateFlow()

    private val clipboardManager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    private var lastReceivedHash: String = ""
    private var lastSentHash: String = ""
    private val recentReceivedHashes = java.util.Collections.synchronizedList(mutableListOf<Pair<String, Long>>())
    private val recentReceivedIds = java.util.Collections.synchronizedList(mutableListOf<Pair<String, Long>>())
    private val recentSentHashes = java.util.Collections.synchronizedList(mutableListOf<Pair<String, Long>>())

    @Volatile
    private var applyingUntil = 0L

    /**
     * True for a moment after a clip from the Mac was put on this clipboard. It ends by itself:
     * in the background Android doesn't report the change, and a flag that waited for that
     * report would block every later copy from reaching the Mac.
     */
    var isApplyingRemoteClip: Boolean
        get() = System.currentTimeMillis() < applyingUntil
        set(value) { applyingUntil = if (value) System.currentTimeMillis() + APPLY_WINDOW_MS else 0L }

    @Volatile
    var lastSentText: String? = null

    @Volatile private var lastAppliedHash = ""
    @Volatile private var lastAppliedAt = 0L

    private val incomingImageTransfers = java.util.Collections.synchronizedMap(mutableMapOf<String, IncomingImageTransfer>())

    var lastSyncedSnippet: String? = null
        private set

    private val history = java.util.Collections.synchronizedList(mutableListOf<ClipboardHistoryItem>())
    private val pendingQueue = java.util.Collections.synchronizedList(mutableListOf<PendingClipboardItem>())
    var onHistoryChanged: (() -> Unit)? = null
    var onEnhancedClipReceived: ((String) -> Unit)? = null

    init {
        loadHistory()
        loadPendingQueue()
        ensureClipboardDir()
        Thread({ deleteOldImages() }, "DexoLink-ClipCleanup").apply { isDaemon = true }.start()
    }

    /** Synced pictures pile up in the cache; remove those from earlier days. */
    private fun deleteOldImages() {
        try {
            val waiting = getPendingItems().mapNotNull { it.filePath }.toSet()
            val limit = System.currentTimeMillis() - CACHED_IMAGE_LIFETIME_MS
            ensureClipboardDir().listFiles()?.forEach { if (it.lastModified() < limit && it.absolutePath !in waiting) it.delete() }
        } catch (e: Exception) {
            Log.w(TAG, "Clipboard cache cleanup failed: ${e.message}")
        }
    }

    /** Password managers mark what they copy as sensitive. It still syncs, but isn't shown or saved. */
    private fun isCurrentClipSensitive(): Boolean = try {
        clipboardManager?.primaryClipDescription?.extras?.getBoolean(EXTRA_IS_SENSITIVE, false) == true
    } catch (e: Exception) {
        false
    }

    /** Short text for a toast, without giving away passwords. */
    fun previewOf(text: String): String = when {
        isCurrentClipSensitive() -> "Hidden text"
        text.length > 25 -> text.take(25) + "..."
        else -> text
    }

    private fun ensureClipboardDir(): File {
        val dir = File(context.cacheDir, "clipboard")
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    fun getDeviceId(): String {
        return try {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
                ?: "${Build.MANUFACTURER}_${Build.MODEL}"
        } catch (e: Exception) {
            "${Build.MANUFACTURER}_${Build.MODEL}"
        }
    }

    private fun loadPendingQueue() {
        try {
            val jsonStr = prefs.getString(KEY_PENDING_QUEUE, null) ?: return
            val arr = JSONArray(jsonStr)
            val list = mutableListOf<PendingClipboardItem>()
            for (i in 0 until arr.length()) {
                val itemObj = arr.optJSONObject(i)
                if (itemObj != null) {
                    list.add(PendingClipboardItem.fromJson(itemObj))
                } else {
                    // Backward-compatible fallback for plain text strings
                    val str = arr.optString(i, "")
                    if (str.isNotBlank()) {
                        list.add(PendingClipboardItem(type = "text", text = str, hash = computeHash(str)))
                    }
                }
            }
            synchronized(pendingQueue) {
                pendingQueue.clear()
                pendingQueue.addAll(list)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error loading pending clipboard queue: ${e.message}")
        }
    }

    private fun persistPendingQueue() {
        try {
            val arr = JSONArray()
            synchronized(pendingQueue) {
                for (item in pendingQueue.filter { !it.sensitive }.take(10)) {
                    arr.put(item.toJson())
                }
            }
            prefs.edit().putString(KEY_PENDING_QUEUE, arr.toString()).apply()
        } catch (e: Exception) {
            Log.e(TAG, "Error persisting pending clipboard queue: ${e.message}")
        }
    }

    private fun recordReceived(id: String, hash: String) {
        val now = System.currentTimeMillis()
        synchronized(recentReceivedHashes) {
            recentReceivedHashes.removeAll { now - it.second > 60_000L }
            if (hash.isNotEmpty()) {
                recentReceivedHashes.add(Pair(hash, now))
                while (recentReceivedHashes.size > 50) recentReceivedHashes.removeAt(0)
            }
        }
        synchronized(recentReceivedIds) {
            recentReceivedIds.removeAll { now - it.second > 60_000L }
            if (id.isNotEmpty()) {
                recentReceivedIds.add(Pair(id, now))
                while (recentReceivedIds.size > 50) recentReceivedIds.removeAt(0)
            }
        }
    }

    fun isRecentReceivedHash(hash: String): Boolean {
        if (hash.isEmpty()) return false
        val now = System.currentTimeMillis()
        synchronized(recentReceivedHashes) {
            recentReceivedHashes.removeAll { now - it.second > 60_000L }
            return recentReceivedHashes.any { it.first == hash }
        }
    }

    fun isRecentId(id: String): Boolean {
        if (id.isEmpty()) return false
        val now = System.currentTimeMillis()
        synchronized(recentReceivedIds) {
            recentReceivedIds.removeAll { now - it.second > 60_000L }
            return recentReceivedIds.any { it.first == id }
        }
    }

    fun queueOutgoing(text: String): Boolean = queueOutgoingText(text)

    fun queueOutgoingText(text: String, id: String = java.util.UUID.randomUUID().toString(), hash: String = computeHash(text)): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        if (syncMode == ClipboardSyncMode.DISABLED || syncMode == ClipboardSyncMode.MAC_TO_ANDROID) {
            Log.d(TAG, "Not queueing text: blocked by mode ${syncMode.title}")
            return false
        }
        synchronized(pendingQueue) {
            if (pendingQueue.any { it.hash == hash || it.id == id }) {
                return true
            }
            pendingQueue.add(
                PendingClipboardItem(
                    id = id,
                    type = "text",
                    text = text,
                    hash = hash,
                    totalBytes = text.toByteArray(Charsets.UTF_8).size.toLong(),
                    sensitive = isCurrentClipSensitive()
                )
            )
            while (pendingQueue.size > 10) {
                pendingQueue.removeAt(0)
            }
        }
        persistPendingQueue()
        Log.d(TAG, "Queued clipboard text update for Mac (pending queue size: ${pendingQueue.size})")
        return true
    }

    fun queueOutgoingImage(
        filePath: String,
        mimeType: String,
        totalBytes: Long,
        id: String = java.util.UUID.randomUUID().toString(),
        hash: String
    ): Boolean {
        if (hash.isEmpty()) return false
        synchronized(pendingQueue) {
            if (pendingQueue.any { it.hash == hash || it.id == id }) {
                return true
            }
            pendingQueue.add(
                PendingClipboardItem(
                    id = id,
                    type = "image",
                    filePath = filePath,
                    mimeType = mimeType,
                    hash = hash,
                    totalBytes = totalBytes
                )
            )
            while (pendingQueue.size > 10) {
                pendingQueue.removeAt(0)
            }
        }
        persistPendingQueue()
        Log.d(TAG, "Queued clipboard image update for Mac (pending queue size: ${pendingQueue.size})")
        return true
    }

    fun getPendingItems(): List<PendingClipboardItem> {
        synchronized(pendingQueue) {
            return ArrayList(pendingQueue)
        }
    }

    fun getPendingQueue(): List<String> {
        synchronized(pendingQueue) {
            return pendingQueue.filter { it.type == "text" && !it.text.isNullOrEmpty() }.map { it.text!! }
        }
    }

    fun removePendingItem(id: String, hash: String) {
        var removed = false
        synchronized(pendingQueue) {
            val iterator = pendingQueue.iterator()
            while (iterator.hasNext()) {
                val item = iterator.next()
                if (item.id == id || (hash.isNotEmpty() && item.hash == hash)) {
                    iterator.remove()
                    removed = true
                }
            }
        }
        if (removed) {
            persistPendingQueue()
            Log.d(TAG, "Acknowledged and removed pending clipboard item (id: $id, hash: ${hash.take(8)})")
        }
    }

    fun removePendingClip(text: String) {
        val hash = computeHash(text)
        removePendingItem("", hash)
    }

    fun clearPendingQueue() {
        synchronized(pendingQueue) {
            pendingQueue.clear()
        }
        persistPendingQueue()
    }

    fun hasPendingClips(): Boolean {
        synchronized(pendingQueue) {
            return pendingQueue.isNotEmpty()
        }
    }

    private fun loadHistory() {
        try {
            val jsonStr = prefs.getString(KEY_CLIPBOARD_HISTORY, null) ?: return
            val arr = JSONArray(jsonStr)
            val list = mutableListOf<ClipboardHistoryItem>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    ClipboardHistoryItem(
                        id = obj.getString("id"),
                        text = obj.getString("text"),
                        timestamp = obj.getLong("timestamp"),
                        isOutgoing = obj.getBoolean("isOutgoing")
                    )
                )
            }
            synchronized(history) {
                history.clear()
                history.addAll(list)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error loading clipboard history: ${e.message}")
        }
    }

    private fun persistHistory() {
        try {
            val arr = JSONArray()
            synchronized(history) {
                val takeList = history.take(50)
                for (item in takeList) {
                    val obj = JSONObject()
                    obj.put("id", item.id)
                    obj.put("text", item.text)
                    obj.put("timestamp", item.timestamp)
                    obj.put("isOutgoing", item.isOutgoing)
                    arr.put(obj)
                }
            }
            prefs.edit().putString(KEY_CLIPBOARD_HISTORY, arr.toString()).apply()
            onHistoryChanged?.invoke()
        } catch (e: Exception) {
            Log.e(TAG, "Error persisting clipboard history: ${e.message}")
        }
    }

    fun getHistory(): List<ClipboardHistoryItem> {
        synchronized(history) {
            return ArrayList(history)
        }
    }

    fun addToHistory(text: String, isOutgoing: Boolean) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        synchronized(history) {
            if (history.isNotEmpty() && history[0].text == text) {
                return
            }
            history.add(0, ClipboardHistoryItem(text = text, isOutgoing = isOutgoing))
            while (history.size > 50) {
                history.removeAt(history.size - 1)
            }
        }
        persistHistory()
    }

    fun deleteHistoryItem(id: String) {
        synchronized(history) {
            history.removeAll { it.id == id }
        }
        persistHistory()
    }

    fun deleteHistoryItems(ids: Set<String>) {
        synchronized(history) {
            history.removeAll { ids.contains(it.id) }
        }
        persistHistory()
    }

    fun clearHistory() {
        synchronized(history) {
            history.clear()
        }
        persistHistory()
    }

    fun computeHash(text: String): String {
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            val hashBytes = digest.digest(text.toByteArray(Charsets.UTF_8))
            hashBytes.joinToString("") { "%02x".format(it) }
        } catch (e: Exception) {
            text.hashCode().toString()
        }
    }

    fun computeFileHash(file: File): String {
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { fis ->
                val buffer = ByteArray(65536)
                var bytesRead: Int
                while (fis.read(buffer).also { bytesRead = it } != -1) {
                    digest.update(buffer, 0, bytesRead)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        } catch (e: Exception) {
            file.name.hashCode().toString()
        }
    }

    // --- Message Handling with Sync Loop Prevention & Privacy ---

    /**
     * Handles incoming clipboard text from the Mac.
     * Loop prevention: checks originDeviceId, content hash, and recent event IDs.
     */
    fun handleTextMessage(content: String, id: String = "", incomingHash: String? = null, originDeviceId: String? = null): Boolean {
        if (syncMode == ClipboardSyncMode.DISABLED || syncMode == ClipboardSyncMode.ANDROID_TO_MAC) {
            Log.d(TAG, "[Mode: $syncMode] Dropped incoming clipboard push from Mac")
            return false
        }
        if (content.isEmpty()) return false

        // Loop prevention: check origin device
        val myDeviceId = getDeviceId()
        if (!originDeviceId.isNullOrEmpty() && (originDeviceId == myDeviceId || originDeviceId == "${Build.MANUFACTURER}_${Build.MODEL}")) {
            Log.d(TAG, "[Loop Prevention] Dropped echo originating from this Android device")
            return false
        }

        // Suppress exact duplicate network retransmits by message id
        if (id.isNotEmpty() && isRecentId(id)) {
            Log.d(TAG, "[Loop Prevention] Ignored retransmitted message id: $id")
            return true
        }

        val hash = if (!incomingHash.isNullOrEmpty()) incomingHash else computeHash(content)

        val currentLocalText = getCurrentClipText()
        if (currentLocalText == content) {
            Log.d(TAG, "[Clipboard Receipt] Android clipboard already matches incoming content")
            lastReceivedHash = hash
            recordReceived(id, hash)
            return true
        }

        lastSentText = content
        lastAppliedHash = hash
        lastAppliedAt = System.currentTimeMillis()
        recordReceived(id, hash)
        isApplyingRemoteClip = true
        val applied = try {
            val clip = if (isEnhancedClipboardEnabled) {
                val cleanPlain = EnhancedClipboardHelper.sanitizePlainText(content)
                val html = EnhancedClipboardHelper.toHtmlRepresentation(content)
                ClipData.newHtmlText("DexoLink", cleanPlain, html)
            } else {
                ClipData.newPlainText("DexoLink", content)
            }
            clipboardManager?.setPrimaryClip(clip)
            // Privacy: Never log clipboard contents
            Log.d(TAG, "[Clipboard Receipt] Set Android clipboard: ${content.length} chars (hash: ${hash.take(8)})")
            true
        } catch (e: Exception) {
            isApplyingRemoteClip = false
            Log.e(TAG, "[Clipboard Error] Failed to set clipboard: ${e.message}", e)
            false
        }
        if (applied) {
            lastSentText = content
            lastReceivedHash = hash
            recordReceived(id, hash)
            lastSyncedSnippet = content
            addToHistory(content, isOutgoing = false)
            if (isEnhancedClipboardEnabled) {
                onEnhancedClipReceived?.invoke(content)
            }
        }
        return applied
    }

    fun handleMessage(content: String): Boolean {
        return handleTextMessage(content)
    }

    // --- Image Clipboard Streaming Handlers (Memory-Safe Chunking) ---

    fun handleImageMetaMessage(meta: ClipboardImageMetaMessage): Boolean {
        if (syncMode == ClipboardSyncMode.DISABLED || syncMode == ClipboardSyncMode.ANDROID_TO_MAC) {
            Log.d(TAG, "[Mode: $syncMode] Dropped incoming clipboard image meta")
            return false
        }
        val myDeviceId = getDeviceId()
        if (meta.originDeviceId == myDeviceId || meta.originDeviceId == "${Build.MANUFACTURER}_${Build.MODEL}") {
            Log.d(TAG, "[Loop Prevention] Dropped image echo originating from this Android device")
            return false
        }
        if (meta.id.isNotEmpty() && isRecentId(meta.id)) {
            Log.d(TAG, "[Loop Prevention] Ignored duplicate image meta (id: ${meta.id})")
            return true
        }

        // The id becomes part of a file name, so it must not be able to point anywhere else.
        if (!meta.id.matches(Regex("[A-Za-z0-9_-]{1,64}")) || meta.totalBytes !in 1..MAX_IMAGE_BYTES) {
            Log.w(TAG, "[Clipboard Image] Refused image with an invalid id or size")
            return false
        }

        val dir = ensureClipboardDir()
        val tempFile = File(dir, "incoming_${meta.id}.tmp")
        if (tempFile.exists()) tempFile.delete()
        synchronized(incomingImageTransfers) {
            // Images that never finished (the connection dropped) must not add up.
            while (incomingImageTransfers.size >= MAX_INCOMING_IMAGES) {
                incomingImageTransfers.remove(incomingImageTransfers.keys.first())?.tempFile?.delete()
            }
        }

        incomingImageTransfers[meta.id] = IncomingImageTransfer(meta, tempFile)
        Log.d(TAG, "[Clipboard Image] Initialized stream receipt (id: ${meta.id}, expected: ${meta.totalBytes} bytes)")
        return true
    }

    fun handleImageChunkMessage(chunk: ClipboardImageChunkMessage): Boolean {
        val transfer = incomingImageTransfers[chunk.id] ?: return false
        return try {
            val bytes = Base64.decode(chunk.data, Base64.NO_WRAP)
            if (chunk.offset < 0 || chunk.offset + bytes.size > transfer.meta.totalBytes) {
                Log.w(TAG, "[Clipboard Image] Chunk outside the announced size")
                incomingImageTransfers.remove(chunk.id)
                transfer.tempFile.delete()
                return false
            }
            RandomAccessFile(transfer.tempFile, "rw").use { raf ->
                raf.seek(chunk.offset)
                raf.write(bytes)
            }
            transfer.bytesReceived += bytes.size
            true
        } catch (e: Exception) {
            Log.e(TAG, "[Clipboard Image] Chunk write error: ${e.message}")
            false
        }
    }

    fun handleImageCompleteMessage(complete: ClipboardImageCompleteMessage): File? {
        val transfer = incomingImageTransfers.remove(complete.id)
        if (transfer == null) {
            Log.w(TAG, "[Clipboard Image] Complete message received for unknown id: ${complete.id}")
            return null
        }

        val actualHash = computeFileHash(transfer.tempFile)
        if (!actualHash.equals(complete.hash, ignoreCase = true)) {
            Log.e(TAG, "[Clipboard Image] Hash mismatch! Expected: ${complete.hash}, actual: $actualHash")
            transfer.tempFile.delete()
            return null
        }

        val dir = ensureClipboardDir()
        val finalFile = File(dir, "clip_$actualHash.png")
        if (finalFile.exists()) finalFile.delete()

        val moved = transfer.tempFile.renameTo(finalFile)
        val imageFile = if (moved) finalFile else {
            transfer.tempFile.copyTo(finalFile, overwrite = true)
            transfer.tempFile.delete()
            finalFile
        }

        lastReceivedHash = complete.hash
        recordReceived(complete.id, complete.hash)
        lastSyncedSnippet = "Image (${imageFile.length() / 1024} KB)"

        val applied = applyImageToClipboard(imageFile, transfer.meta.mimeType)
        if (applied) {
            addToHistory("[Image: ${imageFile.length() / 1024} KB]", isOutgoing = false)
        }
        return imageFile
    }

    fun applyImageToClipboard(file: File, mimeType: String = "image/png"): Boolean {
        isApplyingRemoteClip = true
        return try {
            val uri = FileProvider.getUriForFile(context, "com.macdroid.fileprovider", file)
            val clip = ClipData("DexoLink Image", arrayOf(mimeType), ClipData.Item(uri))
            clipboardManager?.setPrimaryClip(clip)
            Log.d(TAG, "[Clipboard Image Applied] Image set to clipboard (${file.length()} bytes)")
            true
        } catch (e: Exception) {
            isApplyingRemoteClip = false
            Log.e(TAG, "[Clipboard Image Error] Failed to set image clip: ${e.message}", e)
            false
        }
    }

    /**
     * Manually sets clean plain text on clipboard (used by Paste Assistant actions).
     */
    fun setCleanPlainText(text: String): Boolean {
        return try {
            val clean = EnhancedClipboardHelper.sanitizePlainText(text)
            val clip = ClipData.newPlainText("DexoLink", clean)
            clipboardManager?.setPrimaryClip(clip)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to set clean plain text: ${e.message}")
            false
        }
    }

    /**
     * Checks if this text is eligible to be sent to Mac.
     */
    fun canSendText(content: String): Boolean {
        if (syncMode == ClipboardSyncMode.DISABLED || syncMode == ClipboardSyncMode.MAC_TO_ANDROID) {
            return false
        }
        if (content.isEmpty()) return false
        if (isApplyingRemoteClip) return false
        if (content == lastSentText) return false
        // Text that just arrived from the Mac also fires our clip listeners; never send it back.
        if (computeHash(content) == lastAppliedHash && System.currentTimeMillis() - lastAppliedAt < 3000L) return false
        return true
    }

    fun canSend(content: String): Boolean {
        return canSendText(content)
    }

    fun canSendImage(hash: String): Boolean {
        if (syncMode == ClipboardSyncMode.DISABLED || syncMode == ClipboardSyncMode.MAC_TO_ANDROID) {
            return false
        }
        if (hash.isEmpty()) return false
        if (isApplyingRemoteClip) return false
        if (hash == lastSentHash || hash == lastReceivedHash) {
            return false
        }
        return true
    }

    fun markSentText(content: String, id: String = java.util.UUID.randomUUID().toString(), hash: String = computeHash(content)) {
        lastSentText = content
        lastSentHash = hash
        val sensitive = isCurrentClipSensitive()
        lastSyncedSnippet = if (sensitive) "Hidden text" else content
        val now = System.currentTimeMillis()
        synchronized(recentSentHashes) {
            recentSentHashes.add(Pair(hash, now))
            while (recentSentHashes.size > 50) recentSentHashes.removeAt(0)
        }
        if (!sensitive) addToHistory(content, isOutgoing = true)
    }

    fun markSent(content: String) {
        markSentText(content)
    }

    fun markSentImage(filePath: String, mimeType: String, totalBytes: Long, id: String, hash: String) {
        lastSentHash = hash
        lastSyncedSnippet = "Image (${totalBytes / 1024} KB)"
        val now = System.currentTimeMillis()
        synchronized(recentSentHashes) {
            recentSentHashes.add(Pair(hash, now))
            while (recentSentHashes.size > 50) recentSentHashes.removeAt(0)
        }
        addToHistory("[Image: ${totalBytes / 1024} KB]", isOutgoing = true)
    }

    fun getCurrentClipText(): String? {
        return try {
            val clip = clipboardManager?.primaryClip
            if (clip != null && clip.itemCount > 0) {
                val item = clip.getItemAt(0)
                item?.text?.toString() ?: item?.coerceToText(context)?.toString()
            } else {
                com.macdroid.service.DexoLinkAccessibilityService.instance?.readClipboardText()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Cannot read clipboard: ${e.message}")
            com.macdroid.service.DexoLinkAccessibilityService.instance?.readClipboardText()
        }
    }

    fun addClipChangedListener(listener: ClipboardManager.OnPrimaryClipChangedListener) {
        try {
            clipboardManager?.addPrimaryClipChangedListener(listener)
        } catch (e: Exception) {
            Log.e(TAG, "Error adding clip listener: ${e.message}")
        }
    }

    fun removeClipChangedListener(listener: ClipboardManager.OnPrimaryClipChangedListener) {
        try {
            clipboardManager?.removePrimaryClipChangedListener(listener)
        } catch (e: Exception) {
            // Ignore
        }
    }
}
