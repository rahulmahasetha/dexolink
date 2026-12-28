package com.macdroid.ui

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import com.macdroid.MacDroidApplication

/**
 * Transparent trampoline activity used by the DexoLink persistent notification
 * and Quick Settings tile to read the system clipboard on demand on Android 10+.
 *
 * Because this activity gains momentary user focus, Android allows it to read
 * the primary clip immediately and reliably without requiring root or ADB.
 */
class ClipboardSyncActivity : Activity() {

    companion object {
        private const val TAG = "ClipboardSyncActivity"
    }

    private var handled = false
    private val timeout = Runnable { if (!handled) { handled = true; finish() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.postDelayed(timeout, 3000L)
    }

    /** Android 10+ lets an app read the clipboard only once its window has focus, not in onCreate. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || handled) return
        handled = true
        window.decorView.removeCallbacks(timeout)
        syncClipboard()
    }

    private fun syncClipboard() {
        try {
            val connectionManager = MacDroidApplication.connectionManager
            val paired = connectionManager.trustStore.getPairedDevice()
            val peerName = connectionManager.currentPeerName ?: paired?.deviceName ?: "Mac"

            val clipManager = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clip = clipManager?.primaryClip
            if (clip != null && clip.itemCount > 0) {
                val item = clip.getItemAt(0)
                val uri = item?.uri
                val mimeType = uri?.let { contentResolver.getType(it) }
                if (uri != null && mimeType?.startsWith("image/") == true) {
                    connectionManager.sendClipboardImageAsync(uri, mimeType)
                    val status = if (connectionManager.hasAuthenticatedPeer()) "Sending picture to $peerName" else "Picture queued for $peerName"
                    Toast.makeText(this, status, Toast.LENGTH_SHORT).show()
                    return
                }
                val text = item?.text?.toString() ?: item?.coerceToText(this)?.toString()
                if (!text.isNullOrBlank()) {
                    val preview = connectionManager.clipboardManager.previewOf(text)
                    if (connectionManager.hasAuthenticatedPeer()) {
                        val sent = connectionManager.sendClipboard(text, force = true)
                        if (sent) {
                            Toast.makeText(this, "Synced to $peerName: \"$preview\"", Toast.LENGTH_SHORT).show()
                            Log.d(TAG, "Successfully synced clipboard to $peerName (${text.length} chars)")
                        } else {
                            Toast.makeText(this, "Clipboard already synced with $peerName", Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        val queued = connectionManager.clipboardManager.queueOutgoing(text)
                        connectionManager.triggerAutoReconnect()
                        if (queued) {
                            Toast.makeText(this, "Queued for $peerName: \"$preview\" (will sync when connected)", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(this, "Already queued for $peerName", Toast.LENGTH_SHORT).show()
                        }
                        Log.d(TAG, "Queued clipboard for $peerName while disconnected (queued=$queued)")
                    }
                } else {
                    Toast.makeText(this, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                }
            } else {
                Toast.makeText(this, "Clipboard is empty", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error in ClipboardSyncActivity: ${e.message}", e)
            Toast.makeText(this, "Error syncing clipboard: ${e.message}", Toast.LENGTH_SHORT).show()
        } finally {
            finish()
        }
    }
}
