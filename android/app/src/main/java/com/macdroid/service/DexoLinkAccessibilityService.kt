package com.macdroid.service

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.macdroid.MacDroidApplication
import com.macdroid.core.ClipboardSyncMode

class DexoLinkAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "DexoLinkA11yService"
        private const val OVERLAY_SCAN_DELAY_MS = 250L
        private val COPY_WORDS = listOf("copy", "cut", "copy link", "copy text", "copy address", "copy url")

        @Volatile
        var instance: DexoLinkAccessibilityService? = null
            private set

        val isServiceRunning: Boolean
            get() = instance != null
    }

    private var clipboardManager: ClipboardManager? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastObservedText: String? = null
    private var lastObservedTime: Long = 0L
    private var lastSelection: String? = null
    private var lastSelectionTime: Long = 0L
    private var focusWindow: View? = null
    private var readInFlight = false
    private var overlayShowing = false

    private val clipChangedListener = ClipboardManager.OnPrimaryClipChangedListener {
        scheduleClipboardCheck(50L)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        try {
            clipboardManager?.addPrimaryClipChangedListener(clipChangedListener)
        } catch (e: Exception) {
            Log.e(TAG, "Clip listener failed: ${e.message}")
        }
        Log.i(TAG, "Accessibility service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || !syncAllowed()) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED -> rememberSelection(event)
            AccessibilityEvent.TYPE_VIEW_CLICKED, AccessibilityEvent.TYPE_VIEW_LONG_CLICKED -> {
                if (looksLikeCopyAction(event)) scheduleClipboardCheck(250L)
            }
            AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED,
            AccessibilityEvent.TYPE_ANNOUNCEMENT,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                if (looksLikeCopiedToast(event) || isClipboardOverlay(event)) scheduleClipboardCheck(150L)
            }
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                if (focusWindow != null) return
                // These come in bursts, and looking through every window is expensive.
                if (!overlayScanQueued) {
                    overlayScanQueued = true
                    mainHandler.postDelayed(overlayScan, OVERLAY_SCAN_DELAY_MS)
                }
            }
        }
    }

    private var overlayScanQueued = false
    private val overlayScan = Runnable {
        overlayScanQueued = false
        if (focusWindow == null) {
            val visible = clipboardOverlayVisible()
            if (visible && !overlayShowing) scheduleClipboardCheck(50L)
            overlayShowing = visible
        }
    }

    private fun rememberSelection(event: AccessibilityEvent) {
        if (event.isPassword) return
        val text = event.text?.joinToString("")?.takeIf { it.isNotEmpty() } ?: return
        val from = event.fromIndex
        val to = event.toIndex
        if (from < 0 || to < 0 || from == to) return
        val start = minOf(from, to).coerceIn(0, text.length)
        val end = maxOf(from, to).coerceIn(0, text.length)
        if (end > start) {
            lastSelection = text.substring(start, end)
            lastSelectionTime = System.currentTimeMillis()
        }
    }

    private val localizedCopyWords: Set<String> by lazy {
        val res = android.content.res.Resources.getSystem()
        listOf(android.R.string.copy, android.R.string.cut, android.R.string.copyUrl)
            .mapNotNull { id -> try { res.getString(id).trim().lowercase() } catch (e: Exception) { null } }
            .toSet()
    }

    private fun looksLikeCopyAction(event: AccessibilityEvent): Boolean {
        val labels = mutableListOf<String>()
        var viewId = ""
        event.text?.forEach { it?.let { t -> labels.add(t.toString()) } }
        event.contentDescription?.let { labels.add(it.toString()) }
        try {
            val src = event.source
            src?.let {
                viewId = it.viewIdResourceName?.lowercase() ?: ""
                it.text?.let { t -> labels.add(t.toString()) }
                it.contentDescription?.let { d -> labels.add(d.toString()) }
                if (Build.VERSION.SDK_INT < 33) @Suppress("DEPRECATION") it.recycle()
            }
        } catch (e: Exception) {
        }
        if (viewId.endsWith(":id/copy") || viewId.endsWith(":id/cut") || viewId.contains("copy_button")) return true
        return labels.any { l ->
            val label = l.trim().lowercase()
            label in localizedCopyWords || COPY_WORDS.any { w -> label == w }
        }
    }

    /** "Copied", "Copied to clipboard", "Link copied"… from any app's toast or announcement. */
    private fun looksLikeCopiedToast(event: AccessibilityEvent): Boolean {
        val joined = event.text?.joinToString(" ")?.lowercase() ?: return false
        return joined.contains("copied") || joined.contains("clipboard")
    }

    /** Android 13+ shows a system clipboard preview whenever any app copies something. */
    private fun isClipboardOverlay(event: AccessibilityEvent): Boolean {
        if (event.packageName?.toString() != "com.android.systemui") return false
        val cls = event.className?.toString()?.lowercase() ?: ""
        val text = event.text?.joinToString(" ")?.lowercase() ?: ""
        if (cls.contains("clipboard") || text.contains("clipboard")) return true
        return try { event.source?.let { hasClipboardNode(it, 0) } ?: false } catch (e: Exception) { false }
    }

    private fun clipboardOverlayVisible(): Boolean = try {
        windows.any { w ->
            val title = w.title?.toString()?.lowercase() ?: ""
            title.contains("clipboard") || (w.root?.let { r -> r.packageName == "com.android.systemui" && hasClipboardNode(r, 0) } ?: false)
        }
    } catch (e: Exception) {
        false
    }

    private fun hasClipboardNode(node: AccessibilityNodeInfo, depth: Int): Boolean {
        val id = node.viewIdResourceName?.lowercase() ?: ""
        if (id.contains("clipboard")) return true
        if (depth >= 4) return false
        for (i in 0 until minOf(node.childCount, 12)) {
            val child = node.getChild(i) ?: continue
            if (hasClipboardNode(child, depth + 1)) return true
        }
        return false
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        try { clipboardManager?.removePrimaryClipChangedListener(clipChangedListener) } catch (e: Exception) {}
        mainHandler.removeCallbacksAndMessages(null)
        removeFocusWindow()
        if (instance === this) instance = null
    }

    private fun scheduleClipboardCheck(delayMs: Long) {
        mainHandler.removeCallbacks(checkRunnable)
        mainHandler.postDelayed(checkRunnable, delayMs)
    }

    private val checkRunnable = Runnable { syncClipboardSafely() }

    fun readCurrentClip(): ClipData? {
        return try {
            (clipboardManager ?: getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.primaryClip
        } catch (e: Exception) {
            null
        }
    }

    fun readClipboardText(): String? {
        val clip = readCurrentClip() ?: return null
        if (clip.itemCount == 0) return null
        return clip.getItemAt(0)?.coerceToText(this)?.toString()
    }

    fun syncClipboardSafely() {
        if (!syncAllowed()) return
        val clip = readCurrentClip()
        if (clip != null && clip.itemCount > 0) {
            handleClip(clip)
            return
        }
        readThroughFocusWindow()
    }

    private fun syncAllowed(): Boolean {
        val clipManager = MacDroidApplication.connectionManager.clipboardManager
        if (clipManager.syncMode == ClipboardSyncMode.DISABLED || clipManager.syncMode == ClipboardSyncMode.MAC_TO_ANDROID) return false
        if (clipManager.isApplyingRemoteClip) return false
        return true
    }

    private var lastFocusRead = 0L

    private fun readThroughFocusWindow() {
        if (readInFlight) return
        val now = System.currentTimeMillis()
        if (now - lastFocusRead < 1200L) return
        lastFocusRead = now
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        readInFlight = true
        val view = object : View(this) {
            override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
                super.onWindowFocusChanged(hasWindowFocus)
                if (hasWindowFocus) {
                    val clip = readCurrentClip()
                    mainHandler.post {
                        removeFocusWindow()
                        readInFlight = false
                        if (clip != null && clip.itemCount > 0) handleClip(clip) else useSelectionFallback()
                    }
                }
            }
        }
        val params = WindowManager.LayoutParams(
            1, 1,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            alpha = 0f
        }
        try {
            wm.addView(view, params)
            focusWindow = view
            mainHandler.postDelayed({
                if (focusWindow === view) {
                    removeFocusWindow()
                    readInFlight = false
                    useSelectionFallback()
                }
            }, 1200L)
        } catch (e: Exception) {
            Log.w(TAG, "Overlay focus window failed: ${e.message}")
            readInFlight = false
            useSelectionFallback()
        }
    }

    private fun removeFocusWindow() {
        val view = focusWindow ?: return
        focusWindow = null
        try {
            (getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.removeViewImmediate(view)
        } catch (e: Exception) {
        }
    }

    private fun useSelectionFallback() {
        val selection = lastSelection ?: return
        if (System.currentTimeMillis() - lastSelectionTime > 15_000L) return
        lastSelection = null
        sendText(selection)
    }

    private fun handleClip(clip: ClipData) {
        val cm = MacDroidApplication.connectionManager
        val item = clip.getItemAt(0) ?: return
        val description = clip.description
        val isImage = description.hasMimeType("image/*") ||
            (item.uri != null && contentResolver.getType(item.uri)?.startsWith("image/") == true)
        if (isImage && item.uri != null) {
            val mimeType = if (description.hasMimeType("image/*")) description.getMimeType(0) else (contentResolver.getType(item.uri) ?: "image/png")
            cm.sendClipboardImageAsync(item.uri, mimeType)
            return
        }
        val text = item.text?.toString() ?: item.coerceToText(this)?.toString()
        if (text.isNullOrBlank()) return
        sendText(text)
    }

    private fun sendText(text: String) {
        val now = System.currentTimeMillis()
        if (text == lastObservedText && now - lastObservedTime < 8_000L) return
        lastObservedText = text
        lastObservedTime = now
        val cm = MacDroidApplication.connectionManager
        if (!cm.clipboardManager.canSendText(text)) return
        val sent = cm.sendClipboard(text, force = true)
        if (sent) {
            mainHandler.post {
                try {
                    val peer = cm.currentPeerName ?: cm.trustStore.getPairedDevice()?.deviceName ?: "Mac"
                    val preview = cm.clipboardManager.previewOf(text)
                    android.widget.Toast.makeText(applicationContext, "Synced to $peer: \"$preview\"", android.widget.Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                }
            }
        }
    }

    fun performGlobalCopy(): Boolean {
        return try {
            val root = rootInActiveWindow ?: return false
            val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
            focused.performAction(AccessibilityNodeInfo.ACTION_COPY)
        } catch (e: Exception) {
            false
        }
    }
}
