package com.macdroid.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import com.macdroid.R
import com.macdroid.core.PendingIncomingTransfer
import com.macdroid.core.TransferItem
import com.macdroid.storage.DexoLinkSettings
import com.macdroid.ui.MainActivity
import java.util.Locale

/**
 * Manages clean, non-duplicated status event notifications, transfer audio feedback,
 * and rich transfer notifications with file thumbnails/previews.
 */
object NotificationHelper {

    private const val TAG = "NotificationHelper"
    private const val CHANNEL_EVENTS_ID = "dexolink_status_events"
    private const val CHANNEL_EVENTS_NAME = "DexoLink Status Alerts"
    const val CHANNEL_TRANSFERS_ID = "dexolink_transfers"
    const val CHANNEL_TRANSFERS_NAME = "DexoLink File Transfers"

    private const val NOTIFICATION_ID_CONNECT = 2001
    private const val NOTIFICATION_ID_DISCONNECT = 2002
    private const val NOTIFICATION_ID_PAIR = 2003
    private const val NOTIFICATION_ID_UNPAIR = 2004
    private const val NOTIFICATION_ID_INCOMING_REQUEST = 2005
    private const val NOTIFICATION_TRANSFER_COMPLETED_BASE = 5000

    @Volatile
    private var lastNotifiedState: String? = null

    @Volatile
    private var wasPreviouslyConnected: Boolean = false

    fun getNotificationManager(context: Context): NotificationManager? {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager != null) {
            val existingEvents = manager.getNotificationChannel(CHANNEL_EVENTS_ID)
            if (existingEvents == null) {
                val channel = NotificationChannel(
                    CHANNEL_EVENTS_ID,
                    CHANNEL_EVENTS_NAME,
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "Alerts for successful DexoLink connect, disconnect, pair, and unpair events"
                    setShowBadge(true)
                    enableVibration(false)
                }
                manager.createNotificationChannel(channel)
            }
            val existingTransfers = manager.getNotificationChannel(CHANNEL_TRANSFERS_ID)
            if (existingTransfers == null) {
                val transferChannel = NotificationChannel(
                    CHANNEL_TRANSFERS_ID,
                    CHANNEL_TRANSFERS_NAME,
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Notifications for sent and received files, images, and videos with preview"
                    setShowBadge(true)
                    enableVibration(true)
                }
                manager.createNotificationChannel(transferChannel)
            }
        }
        return manager
    }

    private fun showEventNotification(context: Context, title: String, text: String, id: Int) {
        val nm = getNotificationManager(context) ?: return
        val notification = NotificationCompat.Builder(context, CHANNEL_EVENTS_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSmallIcon(R.drawable.ic_qs_dexolink)
            .setContentIntent(getOpenAppPendingIntent(context))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        try {
            nm.notify(id, notification)
        } catch (e: Exception) {
            Log.w(TAG, "Could not post notification: ${e.message}")
        }
    }

    private fun getOpenAppPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            100,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /**
     * Extracts thumbnail bitmap for a transferred file, image, or video.
     */
    fun getTransferThumbnail(context: Context, item: TransferItem, targetSize: Int = 256): Bitmap? {
        val ext = item.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val file = item.localFile
        val uri = item.uri

        return try {
            when {
                ext in listOf("jpg", "jpeg", "png", "webp", "bmp", "gif") -> {
                    if (file != null && file.exists()) {
                        decodeSampledBitmap(file.absolutePath, targetSize)
                    } else if (uri != null) {
                        decodeSampledBitmapFromUri(context, uri, targetSize)
                    } else null
                }
                ext in listOf("mp4", "mkv", "mov", "3gp", "webm") -> {
                    val retriever = MediaMetadataRetriever()
                    try {
                        if (file != null && file.exists()) {
                            retriever.setDataSource(file.absolutePath)
                        } else if (uri != null) {
                            retriever.setDataSource(context, uri)
                        } else {
                            return null
                        }
                        val frame = retriever.getFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                            ?: retriever.frameAtTime
                        if (frame != null) {
                            scaleBitmapToMaxDim(frame, targetSize)
                        } else null
                    } finally {
                        try { retriever.release() } catch (_: Exception) {}
                    }
                }
                ext == "pdf" -> {
                    if (file != null && file.exists()) {
                        val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                        val renderer = PdfRenderer(pfd)
                        val page = renderer.openPage(0)
                        val width = targetSize
                        val height = Math.max(1, (targetSize * (page.height.toFloat() / page.width)).toInt())
                        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(android.graphics.Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        page.close()
                        renderer.close()
                        pfd.close()
                        bmp
                    } else null
                }
                else -> null
            }
        } catch (e: Exception) {
            Log.d(TAG, "Could not generate thumbnail for ${item.name}: ${e.message}")
            null
        }
    }

    private fun decodeSampledBitmap(path: String, targetSize: Int): Bitmap? {
        val options = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeFile(path, options)
        val maxDim = Math.max(options.outWidth, options.outHeight)
        var sampleSize = 1
        while (maxDim / (sampleSize * 2) >= targetSize) {
            sampleSize *= 2
        }
        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return BitmapFactory.decodeFile(path, decodeOptions)
    }

    private fun decodeSampledBitmapFromUri(context: Context, uri: Uri, targetSize: Int): Bitmap? {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val options = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeStream(input, null, options)
            val maxDim = Math.max(options.outWidth, options.outHeight)
            var sampleSize = 1
            while (maxDim / (sampleSize * 2) >= targetSize) {
                sampleSize *= 2
            }
            val decodeOptions = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            context.contentResolver.openInputStream(uri)?.use { stream2 ->
                return BitmapFactory.decodeStream(stream2, null, decodeOptions)
            }
        }
        return null
    }

    private fun scaleBitmapToMaxDim(src: Bitmap, targetSize: Int): Bitmap {
        val maxDim = Math.max(src.width, src.height)
        if (maxDim <= targetSize) return src
        val scale = targetSize.toFloat() / maxDim
        val w = Math.max(1, (src.width * scale).toInt())
        val h = Math.max(1, (src.height * scale).toInt())
        return Bitmap.createScaledBitmap(src, w, h, true)
    }

    /**
     * Fallback category icon when no preview is available.
     */
    fun getFallbackIconBitmap(context: Context, fileName: String, targetSize: Int = 128): Bitmap {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val (bgColor, label) = when (ext) {
            "pdf" -> Pair(0xFFDC2626.toInt(), "PDF")
            "doc", "docx", "txt", "rtf", "odt" -> Pair(0xFF2563EB.toInt(), "DOC")
            "xls", "xlsx", "csv" -> Pair(0xFF16A34A.toInt(), "XLS")
            "ppt", "pptx" -> Pair(0xFFEA580C.toInt(), "PPT")
            "zip", "rar", "7z", "tar", "gz" -> Pair(0xFFD97706.toInt(), "ZIP")
            "mp3", "wav", "m4a", "flac", "aac", "ogg" -> Pair(0xFFDB2777.toInt(), "AUDIO")
            "mp4", "mkv", "mov", "avi", "webm" -> Pair(0xFF9333EA.toInt(), "VIDEO")
            "apk" -> Pair(0xFF10B981.toInt(), "APK")
            "dmg", "pkg", "iso" -> Pair(0xFF0284C7.toInt(), "DISK")
            else -> Pair(0xFF64748B.toInt(), ext.uppercase(Locale.ROOT).take(4).ifEmpty { "FILE" })
        }

        val bitmap = Bitmap.createBitmap(targetSize, targetSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        paint.color = bgColor
        val rect = RectF(0f, 0f, targetSize.toFloat(), targetSize.toFloat())
        canvas.drawRoundRect(rect, 24f, 24f, paint)

        paint.color = android.graphics.Color.WHITE
        paint.textSize = targetSize * 0.30f
        paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        paint.textAlign = Paint.Align.CENTER
        val yPos = (targetSize / 2f) - ((paint.descent() + paint.ascent()) / 2f)
        canvas.drawText(label, targetSize / 2f, yPos, paint)

        return bitmap
    }

    /**
     * Posts a rich notification for a completed file transfer with thumbnail preview and tap-to-open.
     */
    fun showTransferCompletedNotification(context: Context, item: TransferItem) {
        val nm = getNotificationManager(context) ?: return
        val notifId = NOTIFICATION_TRANSFER_COMPLETED_BASE + (item.id.hashCode() and 0x7FFF)
        val isOutgoing = item.isOutgoing
        val title = if (isOutgoing) "File Sent" else "File Received"
        val subtitle = item.name
        val formattedSize = formatSize(item.size)
        val statusText = if (isOutgoing) "Successfully sent to Mac • $formattedSize" else "Saved to Downloads/DexoLink • $formattedSize"

        val builder = NotificationCompat.Builder(context, CHANNEL_TRANSFERS_ID)
            .setContentTitle(title)
            .setContentText("$subtitle • $statusText")
            .setSmallIcon(R.drawable.ic_qs_dexolink)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)

        val targetFile = item.localFile
        if (!isOutgoing && targetFile != null && targetFile.exists()) {
            try {
                val fileUri = FileProvider.getUriForFile(context, "com.macdroid.fileprovider", targetFile)
                val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(fileUri, context.contentResolver.getType(fileUri) ?: "*/*")
                    flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK
                }
                val viewPendingIntent = PendingIntent.getActivity(
                    context,
                    notifId,
                    viewIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                builder.setContentIntent(viewPendingIntent)
                builder.addAction(android.R.drawable.ic_menu_view, "Open File", viewPendingIntent)
            } catch (e: Exception) {
                builder.setContentIntent(getOpenAppPendingIntent(context))
            }
        } else {
            builder.setContentIntent(getOpenAppPendingIntent(context))
        }

        val previewBitmap = getTransferThumbnail(context, item, 512)
        val ext = item.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val isImage = ext in listOf("jpg", "jpeg", "png", "webp", "bmp", "gif")

        if (previewBitmap != null) {
            builder.setLargeIcon(previewBitmap)
            if (isImage) {
                builder.setStyle(
                    NotificationCompat.BigPictureStyle()
                        .bigPicture(previewBitmap)
                        .setBigContentTitle(title)
                        .setSummaryText("$subtitle • $statusText")
                )
            }
        } else {
            val fallback = getFallbackIconBitmap(context, item.name)
            builder.setLargeIcon(fallback)
        }

        try {
            nm.notify(notifId, builder.build())
        } catch (e: Exception) {
            Log.w(TAG, "Failed to show transfer notification: ${e.message}")
        }
    }

    private fun formatSize(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        val digitGroups = (Math.log10(bytes.toDouble()) / Math.log10(1024.0)).toInt()
        val group = digitGroups.coerceIn(0, units.size - 1)
        return String.format(Locale.US, "%.1f %s", bytes / Math.pow(1024.0, group.toDouble()), units[group])
    }

    /**
     * Suppresses noisy status drawer spam for connect events per Phase 7 requirements.
     * Cancels any lingering alert notifications.
     */
    fun showConnectedNotification(context: Context, peerName: String) {
        val nm = getNotificationManager(context) ?: return
        nm.cancel(NOTIFICATION_ID_DISCONNECT)
        nm.cancel(NOTIFICATION_ID_CONNECT)
        Log.d(TAG, "Device connected: $peerName (drawer notification suppressed for privacy/cleanliness)")
    }

    /**
     * Suppresses noisy status drawer spam for disconnect events per Phase 7 requirements.
     */
    fun showDisconnectedNotification(context: Context, peerName: String?) {
        val nm = getNotificationManager(context) ?: return
        nm.cancel(NOTIFICATION_ID_CONNECT)
        nm.cancel(NOTIFICATION_ID_DISCONNECT)
        Log.d(TAG, "Device disconnected: ${peerName ?: "device"} (drawer notification suppressed)")
    }

    /**
     * Suppresses noisy status drawer spam for pairing events per Phase 7 requirements.
     */
    fun showPairedNotification(context: Context, peerName: String) {
        val nm = getNotificationManager(context) ?: return
        nm.cancel(NOTIFICATION_ID_UNPAIR)
        nm.cancel(NOTIFICATION_ID_PAIR)
        Log.d(TAG, "Device paired: $peerName (drawer notification suppressed)")
    }

    /**
     * Suppresses noisy status drawer spam for unpair events per Phase 7 requirements.
     */
    fun showIdentityMismatchNotification(context: Context, peerName: String) {
        showEventNotification(
            context,
            "Connection refused: $peerName",
            "This device presented a different security certificate than when it was paired. Unpair and pair again if you trust it.",
            9031
        )
    }

    fun showScreenPermissionNeededNotification(context: Context) {
        showEventNotification(
            context,
            "Screen sharing needs permission",
            "Open DexoLink and turn Screen Sharing on again to grant screen capture access.",
            9032
        )
    }

    /** A file is waiting for an answer. Without this, nothing shows while the app is in the background. */
    fun showIncomingRequestNotification(context: Context, request: PendingIncomingTransfer) {
        if (!DexoLinkSettings.getInstance(context).notificationsEnabled.value) return
        val nm = getNotificationManager(context) ?: return
        val notification = NotificationCompat.Builder(context, CHANNEL_TRANSFERS_ID)
            .setContentTitle("${request.peerName} wants to send a file")
            .setContentText("${formatSize(request.totalSize)} • Tap to accept or decline")
            .setSmallIcon(R.drawable.ic_qs_dexolink)
            .setContentIntent(getOpenAppPendingIntent(context))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        try {
            nm.notify(NOTIFICATION_ID_INCOMING_REQUEST, notification)
        } catch (e: Exception) {
            Log.w(TAG, "Could not post transfer request: ${e.message}")
        }
    }

    fun cancelIncomingRequestNotification(context: Context) {
        getNotificationManager(context)?.cancel(NOTIFICATION_ID_INCOMING_REQUEST)
    }

    fun showUnpairedNotification(context: Context, peerName: String?) {
        val nm = getNotificationManager(context) ?: return
        nm.cancel(NOTIFICATION_ID_PAIR)
        nm.cancel(NOTIFICATION_ID_UNPAIR)
        Log.d(TAG, "Device unpaired: ${peerName ?: "device"} (drawer notification suppressed)")
    }

    /**
     * Plays a subtle notification sound when a file is successfully sent or received.
     * Avoids sounds for unrelated events and respects user notification settings.
     */
    fun playTransferSuccessSound(context: Context) {
        try {
            val settings = DexoLinkSettings.getInstance(context)
            if (!settings.notificationsEnabled.value) return

            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val ringtone = RingtoneManager.getRingtone(context.applicationContext, uri)
            if (ringtone != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    ringtone.isLooping = false
                    ringtone.volume = 0.5f // subtle volume
                }
                ringtone.play()
                Log.d(TAG, "Played subtle transfer completion sound")
            } else {
                playFallbackTone()
            }
        } catch (e: Exception) {
            playFallbackTone()
        }
    }

    private fun playFallbackTone() {
        try {
            val toneGenerator = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 40)
            toneGenerator.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
            toneGenerator.release()
        } catch (t: Throwable) {
            // Ignore sound errors
        }
    }
}

