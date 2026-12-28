package com.macdroid.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.macdroid.MacDroidApplication

class OcrActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri: Uri? = when (intent.action) {
            Intent.ACTION_SEND -> intent.getParcelableExtra(Intent.EXTRA_STREAM)
            Intent.ACTION_VIEW -> intent.data
            else -> null
        }
        if (uri == null) {
            Toast.makeText(this, "No image to read", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        Toast.makeText(this, "Reading text from image...", Toast.LENGTH_SHORT).show()
        try {
            val image = InputImage.fromFilePath(this, uri)
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            recognizer.process(image)
                .addOnCompleteListener { recognizer.close() }
                .addOnSuccessListener { result ->
                    val text = result.text.trim()
                    if (text.isEmpty()) {
                        Toast.makeText(this, "No readable text found", Toast.LENGTH_SHORT).show()
                    } else {
                        deliver(text)
                    }
                    finish()
                }
                .addOnFailureListener { e ->
                    Toast.makeText(this, "Text recognition failed: ${e.message}", Toast.LENGTH_SHORT).show()
                    finish()
                }
        } catch (e: Exception) {
            Toast.makeText(this, "Could not open image: ${e.message}", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private fun deliver(text: String) {
        val cm = MacDroidApplication.connectionManager
        try {
            (getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.setPrimaryClip(ClipData.newPlainText("DexoLink OCR", text))
        } catch (e: Exception) {
        }
        val peer = cm.currentPeerName ?: cm.trustStore.getPairedDevice()?.deviceName ?: "Mac"
        if (cm.hasAuthenticatedPeer()) {
            cm.sendClipboard(text, force = true)
            Toast.makeText(this, "Extracted ${text.length} characters, sent to $peer", Toast.LENGTH_LONG).show()
        } else {
            cm.clipboardManager.queueOutgoing(text)
            cm.triggerAutoReconnect()
            Toast.makeText(this, "Extracted ${text.length} characters, queued for $peer", Toast.LENGTH_LONG).show()
        }
    }
}
