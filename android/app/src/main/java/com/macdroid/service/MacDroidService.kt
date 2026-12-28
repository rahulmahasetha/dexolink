package com.macdroid.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.macdroid.MacDroidApplication
import com.macdroid.R
import com.macdroid.core.EnhancedClipboardHelper
import com.macdroid.core.TransferEventListener
import com.macdroid.core.TransferItem
import com.macdroid.core.TransferStatus
import com.macdroid.networking.*
import com.macdroid.storage.TrustStore
import com.macdroid.ui.MainActivity
import java.util.Locale

class MacDroidService : Service(), ConnectionEventListener, DiscoveryListener, TransferEventListener {

    companion object {
        private const val TAG = "MacDroidService"
        private const val NOTIFICATION_ID = 1001
        private const val PASTE_ASSISTANT_NOTIFICATION_ID = 1004
        private const val CHANNEL_ID = "macdroid_foreground_service"
        private const val CHANNEL_NAME = "DexoLink Service"
        private const val CHANNEL_PASTE_ASSIST_ID = "dexolink_clipboard_assist"
        private const val CHANNEL_PASTE_ASSIST_NAME = "DexoLink Paste Assistant"
        const val CHANNEL_DEVICE_NOTIFICATIONS_ID = "dexolink_device_notifications"
        const val CHANNEL_DEVICE_NOTIFICATIONS_NAME = "Paired Device Notifications"

        fun showDeviceNotification(context: Context, message: com.macdroid.networking.DeviceNotificationMessage) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    CHANNEL_DEVICE_NOTIFICATIONS_ID,
                    CHANNEL_DEVICE_NOTIFICATIONS_NAME,
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Real-time notifications forwarded from paired MacBook"
                    setShowBadge(true)
                    enableVibration(true)
                }
                nm.createNotificationChannel(channel)
            }

            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                message.id.hashCode(),
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val titleText = if (message.appName.isNotEmpty()) "${message.appName}: ${message.title}" else message.title
            val notification = NotificationCompat.Builder(context, CHANNEL_DEVICE_NOTIFICATIONS_ID)
                .setContentTitle(titleText)
                .setContentText(message.text)
                .setSmallIcon(R.drawable.ic_qs_dexolink)
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build()

            nm.notify(message.id.hashCode(), notification)
        }

        const val ACTION_START = "com.macdroid.action.START"
        const val ACTION_STOP = "com.macdroid.action.STOP"
        const val ACTION_DISCONNECT = "com.macdroid.action.DISCONNECT"
        const val ACTION_CONNECT = "com.macdroid.action.CONNECT"
        const val ACTION_ACCEPT_PAIRING = "com.macdroid.action.ACCEPT_PAIRING"
        const val ACTION_REJECT_PAIRING = "com.macdroid.action.REJECT_PAIRING"
        const val ACTION_CANCEL_TRANSFER = "com.macdroid.action.CANCEL_TRANSFER"
        const val ACTION_PASTE_CLEAN = "com.macdroid.action.PASTE_CLEAN"
        const val ACTION_ENABLE_MEDIA_PROJECTION = "com.macdroid.action.ENABLE_MEDIA_PROJECTION"
        const val ACTION_DISABLE_MEDIA_PROJECTION = "com.macdroid.action.DISABLE_MEDIA_PROJECTION"

        const val EXTRA_HOST = "extra_host"
        const val EXTRA_PORT = "extra_port"
        const val EXTRA_TRANSFER_ID = "extra_transfer_id"
        const val EXTRA_CLIP_TEXT = "extra_clip_text"

        @Volatile
        var isMediaProjectionActive = false
            private set

        @Volatile
        var instance: MacDroidService? = null
            private set

        @Volatile
        private var isPendingStart = false

        @Volatile
        private var isPendingStop = false

        fun isRunning(): Boolean = (instance != null || isPendingStart) && !isPendingStop

        fun start(context: Context) {
            isPendingStart = true
            isPendingStop = false
            DexoLinkTileService.onServiceStateChanged()

            try {
                val intent = Intent(context, MacDroidService::class.java).apply {
                    action = ACTION_START
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to startForegroundService, fallback startService: ${e.message}")
                try {
                    val fallbackIntent = Intent(context, MacDroidService::class.java).apply {
                        action = ACTION_START
                    }
                    context.startService(fallbackIntent)
                } catch (inner: Exception) {
                    Log.e(TAG, "Failed to start service: ${inner.message}")
                    isPendingStart = false
                    DexoLinkTileService.onServiceStateChanged()
                }
            }
        }

        fun stop(context: Context) {
            isPendingStop = true
            isPendingStart = false
            DexoLinkTileService.onServiceStateChanged()

            try {
                val intent = Intent(context, MacDroidService::class.java).apply {
                    action = ACTION_STOP
                }
                context.startService(intent)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to stop service: ${e.message}")
                isPendingStop = false
                DexoLinkTileService.onServiceStateChanged()
            }
        }

        fun enableMediaProjectionForeground(context: Context) {
            isMediaProjectionActive = true
            val inst = instance
            if (inst != null) {
                inst.updateForegroundNotification()
            } else {
                try {
                    val intent = Intent(context, MacDroidService::class.java).apply {
                        action = ACTION_ENABLE_MEDIA_PROJECTION
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        context.startForegroundService(intent)
                    } else {
                        context.startService(intent)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to start service for media projection: ${e.message}")
                }
            }
        }

        fun disableMediaProjectionForeground(context: Context) {
            isMediaProjectionActive = false
            val inst = instance
            if (inst != null) {
                inst.updateForegroundNotification()
            } else {
                try {
                    val intent = Intent(context, MacDroidService::class.java).apply {
                        action = ACTION_DISABLE_MEDIA_PROJECTION
                    }
                    context.startService(intent)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to dispatch disableMediaProjection intent: ${e.message}")
                }
            }
        }

        /** Updates the ongoing notification and service type after camera sharing starts or stops. */
        fun refreshForeground() {
            instance?.updateForegroundNotification()
        }

        val connectionManager: ConnectionManager
            get() = MacDroidApplication.connectionManager

        val discoveryService: DiscoveryService
            get() = MacDroidApplication.discoveryService
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var notificationManager: NotificationManager? = null
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var lastProgressNotificationTime = 0L
    private var transferIcon: android.graphics.Bitmap? = null
    private var transferIconFor = ""
    private var transferIconName = ""
    private var wasAuthenticated = false
    private var networkCallbackRegisteredAt = 0L
    private val mainHandler = Handler(Looper.getMainLooper())

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        onPrimaryClipChanged()
    }

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    if (connectionManager.hasAuthenticatedPeer()) {
                        acquireLocks()
                    } else {
                        // Nothing connected: let the phone sleep.
                        releaseLocks()
                        discoveryService.pauseWhileIdle()
                    }
                }
                Intent.ACTION_SCREEN_ON -> {
                    if (!connectionManager.hasAuthenticatedPeer()) {
                        discoveryService.resumeAfterDisconnect()
                        connectionManager.triggerAutoReconnect()
                    }
                }
                Intent.ACTION_USER_PRESENT -> {
                    Log.d(TAG, "Unlocked -> Checking pending clipboard queue")
                    connectionManager.flushPendingClipboard()
                    DexoLinkAccessibilityService.instance?.syncClipboardSafely()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        isPendingStart = false
        isPendingStop = false
        DexoLinkTileService.onServiceStateChanged()
        DexoLinkTileService.requestUpdate(this)
        Log.d(TAG, "MacDroidService onCreate")

        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        createNotificationChannel()

        connectionManager.addListener(this@MacDroidService)
        discoveryService.addListener(this@MacDroidService)
        connectionManager.transferManager.addListener(this@MacDroidService)

        startNetworking()

        // Register clipboard listener (sync runs quietly without toasts)
        try {
            connectionManager.clipboardManager.addClipChangedListener(clipListener)
            connectionManager.clipboardManager.onEnhancedClipReceived = { text ->
                showPasteAssistantNotification(text)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error adding clipboard listener: ${e.message}", e)
        }

        registerNetworkMonitoring()

        try {
            val screenFilter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            registerReceiver(screenStateReceiver, screenFilter)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register screenStateReceiver: ${e.message}")
        }

        if (connectionManager.hasAuthenticatedPeer()) acquireLocks()
        connectionManager.connectKnownDevices()
        startListenerWatchdog()
    }

    /** Starts the server for incoming Mac connections and advertises it. Safe to call again. */
    private fun startNetworking() {
        try {
            var port = connectionManager.startServer(52840)
            if (port <= 0) {
                port = connectionManager.startServer(0)
            }
            if (port > 0) {
                discoveryService.startAdvertising(port)
            }
            if (com.macdroid.storage.DexoLinkSettings.getInstance(this).autoDeviceDiscovery.value) {
                discoveryService.startBrowsing()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error starting server or discovery: ${e.message}", e)
        }
    }

    private val listenerWatchdog = object : Runnable {
        override fun run() {
            DexoLinkNotificationListenerService.ensureAlive(this@MacDroidService)
            val connected = connectionManager.hasAuthenticatedPeer()
            if (connected) {
                DexoLinkNotificationListenerService.flushPending(connectionManager)
            }
            mainHandler.postDelayed(this, if (connected) 60_000L else 300_000L)
        }
    }

    private fun startListenerWatchdog() {
        mainHandler.removeCallbacks(listenerWatchdog)
        mainHandler.postDelayed(listenerWatchdog, 5_000L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_START
        Log.d(TAG, "onStartCommand action: $action")

        // Start foreground immediately with one stable active notification
        updateForegroundNotification()

        when (action) {
            ACTION_ENABLE_MEDIA_PROJECTION -> {
                isMediaProjectionActive = true
                updateForegroundNotification()
                return START_STICKY
            }

            ACTION_DISABLE_MEDIA_PROJECTION -> {
                isMediaProjectionActive = false
                updateForegroundNotification()
                return START_STICKY
            }
            ACTION_STOP, ACTION_DISCONNECT -> {
                connectionManager.disconnect(disableAutoReconnect = true)
                connectionManager.stopServer()
                discoveryService.stopAll()
                stopForeground(STOP_FOREGROUND_REMOVE)
                notificationManager?.cancel(NOTIFICATION_ID)
                notificationManager?.cancelAll()
                stopSelf()
            }

            ACTION_CONNECT -> {
                val host = intent?.getStringExtra(EXTRA_HOST)
                val port = intent?.getIntExtra(EXTRA_PORT, 52840) ?: 52840
                if (!host.isNullOrBlank()) {
                    connectionManager.connect(host, port)
                }
            }

            ACTION_ACCEPT_PAIRING -> {
                connectionManager.confirmPairing()
                syncTransferNotification()
            }

            ACTION_REJECT_PAIRING -> {
                connectionManager.rejectPairing()
                syncTransferNotification()
            }

            ACTION_CANCEL_TRANSFER -> {
                val transferId = intent?.getStringExtra(EXTRA_TRANSFER_ID)
                if (!transferId.isNullOrBlank()) {
                    connectionManager.transferManager.cancelTransfer(transferId)
                } else {
                    connectionManager.transferManager.cancelAll()
                }
                syncTransferNotification()
            }

            ACTION_PASTE_CLEAN -> {
                val text = intent?.getStringExtra(EXTRA_CLIP_TEXT)
                if (!text.isNullOrBlank()) {
                    connectionManager.clipboardManager.setCleanPlainText(text)
                }
                notificationManager?.cancel(PASTE_ASSISTANT_NOTIFICATION_ID)
            }

            ACTION_START -> {
                startNetworking()
                syncTransferNotification()
            }
        }

        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        Log.d(TAG, "MacDroidService onDestroy")
        stopForeground(STOP_FOREGROUND_REMOVE)
        notificationManager?.cancel(NOTIFICATION_ID)
        notificationManager?.cancelAll()

        mainHandler.removeCallbacks(listenerWatchdog)
        unregisterNetworkMonitoring()
        try {
            unregisterReceiver(screenStateReceiver)
        } catch (e: Exception) {
            // Ignore
        }
        connectionManager.clipboardManager.removeClipChangedListener(clipListener)
        connectionManager.transferManager.removeListener(this)
        connectionManager.removeListener(this)
        discoveryService.removeListener(this)
        releaseLocks()

        instance = null
        isPendingStart = false
        isPendingStop = false
        DexoLinkTileService.onServiceStateChanged()
        DexoLinkTileService.requestUpdate(this)

        super.onDestroy()
    }

    // --- DiscoveryListener ---

    override fun onDeviceFound(device: DiscoveredDevice) {
        val trustStore = TrustStore.getInstance(this)
        val devId = device.deviceId ?: ""
        val trusted = trustStore.getTrustedDevices().firstOrNull {
            devId.isNotBlank() && it.deviceId == devId
        } ?: trustStore.getTrustedDevices().firstOrNull {
            it.deviceName.trim().equals(device.name.trim(), ignoreCase = true)
        } ?: return
        // A matching name alone isn't enough to overwrite the saved address.
        if (trusted.deviceId == devId) connectionManager.rememberTarget(trusted.deviceId, device.host, device.port)
        if (connectionManager.isAuthenticatedWith(trusted.deviceId)) {
            connectionManager.updateTargetIfChanged(device.host, device.port)
            return
        }
        val multi = com.macdroid.storage.DexoLinkSettings.getInstance(this).multiPairedDevices.value
        if (!multi && connectionManager.isConnected()) return
        connectionManager.connectAutomatically(trusted.deviceId, device.host, device.port)
    }

    override fun onDeviceLost(name: String) {}

    override fun onError(message: String) {}

    // --- Clipboard Handling ---

    private fun onPrimaryClipChanged() {
        if (connectionManager.clipboardManager.syncMode == com.macdroid.core.ClipboardSyncMode.DISABLED ||
            connectionManager.clipboardManager.syncMode == com.macdroid.core.ClipboardSyncMode.MAC_TO_ANDROID) {
            return
        }

        // Echo loop prevention: if DexoLink just set this clipboard from Mac, skip
        if (connectionManager.clipboardManager.isApplyingRemoteClip) {
            Log.d(TAG, "Skipping onPrimaryClipChanged: clip was written by DexoLink from Mac")
            connectionManager.clipboardManager.isApplyingRemoteClip = false
            return
        }

        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clip = clipboard?.primaryClip ?: DexoLinkAccessibilityService.instance?.readCurrentClip()

        if (clip != null && clip.itemCount > 0) {
            val item = clip.getItemAt(0)
            val description = clip.description
            val isImage = description.hasMimeType("image/*") ||
                    (item.uri != null && (contentResolver.getType(item.uri)?.startsWith("image/") == true))

            if (isImage && item.uri != null) {
                val mimeType = if (description.hasMimeType("image/*")) description.getMimeType(0) else (contentResolver.getType(item.uri) ?: "image/png")
                Log.d(TAG, "Local image clipboard changed, syncing to Mac")
                connectionManager.sendClipboardImageAsync(item.uri, mimeType)
                return
            }

            val currentText = item.text?.toString() ?: item.coerceToText(this)?.toString()
            if (!currentText.isNullOrBlank()) {
                if (connectionManager.clipboardManager.canSendText(currentText)) {
                    Log.d(TAG, "Local clipboard changed, syncing to Mac (${currentText.length} chars)")
                    val sent = connectionManager.sendClipboard(currentText, force = true)
                    syncTransferNotification()
                    if (sent) {
                        mainHandler.post {
                            try {
                                val peer = connectionManager.currentPeerName ?: connectionManager.trustStore.getPairedDevice()?.deviceName ?: "Mac"
                                val preview = connectionManager.clipboardManager.previewOf(currentText)
                                Toast.makeText(applicationContext, "Synced to $peer: \"$preview\"", Toast.LENGTH_SHORT).show()
                            } catch (e: Exception) {
                                // Ignore
                            }
                        }
                    }
                }
                return
            }
        }

        DexoLinkAccessibilityService.instance?.syncClipboardSafely()
    }

    // --- ConnectionEventListener ---

    override fun onStateChanged(state: ConnectionState) {
        DexoLinkTileService.onServiceStateChanged()
        DexoLinkTileService.requestUpdate(this)

        when (state) {
            is ConnectionState.Authenticated -> {
                wasAuthenticated = true
                acquireLocks()
                if (!com.macdroid.storage.DexoLinkSettings.getInstance(this).multiPairedDevices.value) {
                    discoveryService.pauseForActiveConnection()
                }
                syncTransferNotification()
                connectionManager.flushPendingClipboard()
                DexoLinkNotificationListenerService.ensureAlive(this)
                NotificationHelper.showConnectedNotification(this, state.peerName)
            }
            // Connected but not paired or verified yet: could be anyone on the network.
            is ConnectionState.Connected -> syncTransferNotification()
            is ConnectionState.Disconnected, is ConnectionState.Failed -> {
                releaseLocks()
                discoveryService.resumeAfterDisconnect()
                syncTransferNotification()
                if (wasAuthenticated) {
                    wasAuthenticated = false
                    val peerName = connectionManager.currentPeerName ?: connectionManager.trustStore.getPairedDevice()?.deviceName
                    NotificationHelper.showDisconnectedNotification(this, peerName)
                }
            }
            is ConnectionState.Pairing -> {
                val notifsEnabled = com.macdroid.storage.DexoLinkSettings.getInstance(this).notificationsEnabled.value
                if (notifsEnabled) {
                    notificationManager?.notify(NOTIFICATION_ID, buildPairingNotification(state))
                }
            }
            else -> {}
        }
    }

    override fun onMessageReceived(message: ProtocolMessage) {
        // Handled via ConnectionEventListener
    }

    override fun onLog(log: String) {}

    // --- TransferEventListener ---

    override fun onTransferUpdated(item: TransferItem) {
        val notifsEnabled = com.macdroid.storage.DexoLinkSettings.getInstance(this).notificationsEnabled.value
        if (item.state == TransferStatus.TRANSFERRING || item.state == TransferStatus.VERIFYING) {
            val now = System.currentTimeMillis()
            // Throttle notification updates to at most ~3/sec for minimal CPU & battery usage
            if (notifsEnabled && (now - lastProgressNotificationTime >= 300L || item.progress >= 1.0f)) {
                lastProgressNotificationTime = now
                notificationManager?.notify(NOTIFICATION_ID, buildTransferNotification(item))
            }
        } else {
            syncTransferNotification()
        }
    }

    override fun onTransferCompleted(item: TransferItem) {
        syncTransferNotification()
        val notifsEnabled = com.macdroid.storage.DexoLinkSettings.getInstance(this).notificationsEnabled.value
        if (notifsEnabled) {
            NotificationHelper.playTransferSuccessSound(this)
            NotificationHelper.showTransferCompletedNotification(this, item)
        }
    }

    override fun onTransferFailed(item: TransferItem, error: String) {
        syncTransferNotification()
    }

    override fun onTransfersListChanged() {
        syncTransferNotification()
    }

    private fun syncTransferNotification() {
        if (!isRunning()) return
        val notifsEnabled = com.macdroid.storage.DexoLinkSettings.getInstance(this).notificationsEnabled.value
        val activeTransfer = connectionManager.transferManager.activeTransfers.values.firstOrNull {
            it.state == TransferStatus.TRANSFERRING || it.state == TransferStatus.VERIFYING
        }
        if (activeTransfer != null && notifsEnabled) {
            notificationManager?.notify(NOTIFICATION_ID, buildTransferNotification(activeTransfer))
        } else {
            // Revert to stable "DexoLink is active" notification (no progress bar, quiet)
            notificationManager?.notify(NOTIFICATION_ID, buildActiveNotification())
        }
    }

    // --- Network Monitoring ---

    private fun registerNetworkMonitoring() {
        try {
            connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()

            networkCallback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    // The first call only reports the Wi-Fi we already had when the service started.
                    if (System.currentTimeMillis() - networkCallbackRegisteredAt < 3000L) return
                    if (com.macdroid.storage.DexoLinkSettings.getInstance(this@MacDroidService).autoDeviceDiscovery.value) {
                        discoveryService.restartBrowsing()
                    }
                    connectionManager.onNetworkAvailable()
                }

                override fun onLost(network: Network) {}
            }
            networkCallbackRegisteredAt = System.currentTimeMillis()
            connectivityManager?.registerNetworkCallback(request, networkCallback!!)
        } catch (e: Exception) {
            Log.w(TAG, "Could not register network callback: ${e.message}")
        }
    }

    private fun unregisterNetworkMonitoring() {
        try {
            networkCallback?.let { connectivityManager?.unregisterNetworkCallback(it) }
        } catch (e: Exception) {
            // Ignore
        }
        networkCallback = null
    }

    // --- Locks & Background Persistence ---

    private fun acquireWakeLock() {
        if (wakeLock == null) {
            val powerManager = applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            wakeLock = powerManager?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DexoLink:BackgroundSyncWakeLock")?.apply {
                setReferenceCounted(false)
            }
        }
        try {
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire() // Continuous hold for foreground service lifecycle
                Log.d(TAG, "Acquired Partial WakeLock for continuous background sync")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to acquire WakeLock: ${e.message}")
        }
    }

    private fun acquireWifiLock() {
        if (wifiLock == null) {
            val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wifiManager?.createWifiLock(mode, "DexoLink:WifiConnectionLock")?.apply {
                setReferenceCounted(false)
            }
        }
        try {
            if (wifiLock?.isHeld == false) {
                wifiLock?.acquire()
                Log.d(TAG, "Acquired WifiLock for low latency background connection")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to acquire WifiLock: ${e.message}")
        }
    }

    private fun acquireLocks() {
        acquireWakeLock()
        acquireWifiLock()
    }

    private fun releaseLocks() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
            if (wifiLock?.isHeld == true) {
                wifiLock?.release()
            }
        } catch (e: Exception) {
            // Ignore
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        Log.d(TAG, "onTaskRemoved: App task swiped away from Recents, ensuring background sync remains active")
        if (connectionManager.hasAuthenticatedPeer()) acquireLocks()
        updateForegroundNotification()
    }

    // --- Notification Handling ---

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "DexoLink background status and file transfer progress"
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
            notificationManager?.createNotificationChannel(channel)

            val assistChannel = NotificationChannel(
                CHANNEL_PASTE_ASSIST_ID,
                CHANNEL_PASTE_ASSIST_NAME,
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Alternative paste assistance for restricted websites and browser fields"
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
            notificationManager?.createNotificationChannel(assistChannel)
        }
    }

    fun updateForegroundNotification() {
        val notification = try {
            buildActiveNotification()
        } catch (e: Exception) {
            Log.e(TAG, "Could not build notification: ${e.message}", e)
            return
        }
        try {
            enterForeground(notification, includeCamera = isCameraStreaming())
        } catch (e: Exception) {
            Log.w(TAG, "Foreground start failed, retrying without camera type: ${e.message}")
            try {
                enterForeground(notification, includeCamera = false)
            } catch (inner: Exception) {
                Log.e(TAG, "Could not update foreground service: ${inner.message}", inner)
            }
        }
    }

    private fun isCameraStreaming() = com.macdroid.streaming.CameraStreamManager.getInstance(this).isStreaming.value

    private fun enterForeground(notification: Notification, includeCamera: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification)
            return
        }
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        }
        // Android 10 and later refuse screen capture unless the service has this type.
        if (isMediaProjectionActive) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        // Android 11 and later cut off the camera in the background without this one.
        if (includeCamera && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    private fun buildActiveNotification(): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openAppPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val isCameraActive = isCameraStreaming()
        val hasPending = connectionManager.clipboardManager.hasPendingClips()
        val isConnected = connectionManager.hasAuthenticatedPeer()
        val peers = connectionManager.connectedPeers().filter { it.authenticated }
        val peer = when {
            peers.size > 1 -> "${peers.size} devices"
            else -> connectionManager.currentPeerName ?: connectionManager.trustStore.getPairedDevice()?.deviceName ?: "Mac"
        }

        val statusText = when {
            isMediaProjectionActive -> "Active Screen Sharing • DexoLink"
            isCameraActive -> "Active Camera Sharing • DexoLink"
            hasPending && isConnected -> "Syncing queued clipboard with $peer..."
            hasPending -> "Clipboard queued • Reconnecting to $peer..."
            isConnected -> "Connected to $peer • Background sync active"
            else -> "DexoLink is active"
        }

        val priority = if (isMediaProjectionActive || isCameraActive || hasPending) {
            NotificationCompat.PRIORITY_HIGH
        } else {
            NotificationCompat.PRIORITY_LOW
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("DexoLink")
            .setContentText(statusText)
            .setSmallIcon(R.drawable.ic_qs_dexolink)
            .setContentIntent(openAppPendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(priority)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

        // Always show the quick clipboard sync action if paired or connected
        if (isConnected || connectionManager.trustStore.hasPairedDevice()) {
            val syncClipIntent = Intent(this, com.macdroid.ui.ClipboardSyncActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val syncClipPendingIntent = PendingIntent.getActivity(
                this,
                101,
                syncClipIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val actionLabel = if (hasPending) "Sync Queued Clip" else "Sync Clipboard"
            builder.addAction(
                android.R.drawable.ic_menu_send,
                actionLabel,
                syncClipPendingIntent
            )
        }

        return builder.build()
    }

    private fun buildPairingNotification(state: ConnectionState.Pairing): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openAppPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val acceptIntent = Intent(this, MacDroidService::class.java).apply {
            action = ACTION_ACCEPT_PAIRING
        }
        val acceptPendingIntent = PendingIntent.getService(
            this,
            10,
            acceptIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val rejectIntent = Intent(this, MacDroidService::class.java).apply {
            action = ACTION_REJECT_PAIRING
        }
        val rejectPendingIntent = PendingIntent.getService(
            this,
            11,
            rejectIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("DexoLink: Pairing Request")
            .setContentText("Pairing with ${state.peerName} • Code: ${state.pin}")
            .setSmallIcon(R.drawable.ic_qs_dexolink)
            .setContentIntent(openAppPendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .addAction(android.R.drawable.checkbox_on_background, "Accept", acceptPendingIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Reject", rejectPendingIntent)
            .build()
    }

    private fun buildTransferNotification(item: TransferItem): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openAppPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val cancelIntent = Intent(this, MacDroidService::class.java).apply {
            action = ACTION_CANCEL_TRANSFER
            putExtra(EXTRA_TRANSFER_ID, item.id)
        }
        val cancelPendingIntent = PendingIntent.getService(
            this,
            12,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = if (item.isOutgoing) "Sending: ${item.name}" else "Receiving: ${item.name}"
        val percent = (item.progress * 100).coerceIn(0f, 100f).toInt()
        val sizeText = "${formatSize(item.bytesTransferred)} / ${formatSize(item.size)}"
        val speedText = formatSpeed(item.speedBytesPerSec)
        val etaText = formatEta(item.etaSeconds)
        val contentText = "$sizeText ($percent%) • $speedText • ETA: $etaText"

        // Progress updates several times a second; make the picture once per file, not per update.
        if (item.id != transferIconFor || item.name != transferIconName) {
            transferIconFor = item.id
            transferIconName = item.name
            // An incoming file is still incomplete, so it has no preview yet.
            transferIcon = (if (item.isOutgoing) NotificationHelper.getTransferThumbnail(this, item, 144) else null)
                ?: NotificationHelper.getFallbackIconBitmap(this, item.name, 144)
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(contentText)
            .setSmallIcon(R.drawable.ic_qs_dexolink)
            .setProgress(100, percent, false)
            .setContentIntent(openAppPendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelPendingIntent)

        transferIcon?.let { builder.setLargeIcon(it) }

        return builder.build()
    }

    private fun formatSize(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        val digitGroups = (Math.log10(bytes.toDouble()) / Math.log10(1024.0)).toInt()
        val group = digitGroups.coerceIn(0, units.size - 1)
        return String.format(Locale.US, "%.1f %s", bytes / Math.pow(1024.0, group.toDouble()), units[group])
    }

    private fun formatSpeed(bytesPerSec: Double): String {
        if (bytesPerSec <= 0) return "0 KB/s"
        val mb = bytesPerSec / (1024.0 * 1024.0)
        return if (mb >= 1.0) {
            String.format(Locale.US, "%.1f MB/s", mb)
        } else {
            String.format(Locale.US, "%.0f KB/s", bytesPerSec / 1024.0)
        }
    }

    private fun formatEta(seconds: Long): String {
        if (seconds <= 0L) return "--"
        if (seconds < 60L) return "${seconds}s"
        if (seconds < 3600L) return "${seconds / 60}m ${seconds % 60}s"
        return "${seconds / 3600}h ${(seconds % 3600) / 60}m"
    }

    private fun showPasteAssistantNotification(text: String) {
        if (!connectionManager.clipboardManager.isEnhancedClipboardEnabled) return
        if (text.isBlank()) return

        val cleanIntent = Intent(this, MacDroidService::class.java).apply {
            action = ACTION_PASTE_CLEAN
            putExtra(EXTRA_CLIP_TEXT, text)
        }
        val cleanPendingIntent = PendingIntent.getService(
            this,
            201,
            cleanIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val shareIntent = EnhancedClipboardHelper.createDirectShareIntent(text)
        val sharePendingIntent = PendingIntent.getActivity(
            this,
            202,
            shareIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val snippet = text.replace('\n', ' ').trim().take(40)
        val notification = NotificationCompat.Builder(this, CHANNEL_PASTE_ASSIST_ID)
            .setContentTitle("DexoLink Paste Assistant")
            .setContentText("\"$snippet\" ready for restricted sites")
            .setSmallIcon(R.drawable.ic_qs_dexolink)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setTimeoutAfter(60000L) // Auto dismiss after 1 minute
            .addAction(android.R.drawable.ic_menu_edit, "Clean Text", cleanPendingIntent)
            .addAction(android.R.drawable.ic_menu_share, "Share to App", sharePendingIntent)
            .build()

        try {
            notificationManager?.notify(PASTE_ASSISTANT_NOTIFICATION_ID, notification)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to post paste assistant notification: ${e.message}")
        }
    }
}

