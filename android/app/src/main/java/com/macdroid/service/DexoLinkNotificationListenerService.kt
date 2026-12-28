package com.macdroid.service

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import com.macdroid.MacDroidApplication
import com.macdroid.networking.ConnectionManager
import com.macdroid.networking.DeviceNotificationDismissMessage
import com.macdroid.networking.DeviceNotificationMessage
import com.macdroid.storage.DexoLinkSettings
import java.util.Collections

class DexoLinkNotificationListenerService : NotificationListenerService() {

    companion object {
        private const val TAG = "DexoLinkNotifListener"
        private const val DUPLICATE_WINDOW_MS = 3_000L
        private const val REBIND_COOLDOWN_MS = 15_000L

        @Volatile
        var isConnected: Boolean = false
            private set

        @Volatile
        private var instance: DexoLinkNotificationListenerService? = null

        @Volatile
        private var lastRebindAt = 0L

        private val recentIds = Collections.synchronizedList(mutableListOf<Pair<String, Long>>())
        private val pending = Collections.synchronizedList(mutableListOf<DeviceNotificationMessage>())
        private val forwardedKeys = Collections.synchronizedMap(LinkedHashMap<String, String>())
        private val lastContent = Collections.synchronizedMap(LinkedHashMap<String, Pair<String, Long>>())
        private val mainHandler = Handler(Looper.getMainLooper())

        fun isPermissionGranted(context: Context): Boolean {
            return NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
        }

        fun isNotificationAccessGranted(context: Context): Boolean = isPermissionGranted(context)

        fun openNotificationAccessSettings(context: Context) {
            try {
                val intent = android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                    addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            } catch (e: Exception) {
                Log.e(TAG, "Cannot open notification access settings", e)
            }
        }

        fun ensureAlive(context: Context) {
            if (!isPermissionGranted(context)) return
            if (isConnected && instance != null) return
            val now = System.currentTimeMillis()
            if (now - lastRebindAt < REBIND_COOLDOWN_MS) return
            lastRebindAt = now
            val component = ComponentName(context, DexoLinkNotificationListenerService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    requestRebind(component)
                }
            } catch (e: Exception) {
                Log.w(TAG, "requestRebind failed: ${e.message}")
            }
            mainHandler.postDelayed({
                if (isConnected) return@postDelayed
                try {
                    val pm = context.packageManager
                    pm.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
                    pm.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
                } catch (e: Exception) {
                    Log.w(TAG, "Component toggle failed: ${e.message}")
                }
            }, 4000L)
        }

        fun flushPending(connectionManager: ConnectionManager) {
            if (!connectionManager.hasAuthenticatedPeer()) return
            val toSend: List<DeviceNotificationMessage>
            synchronized(pending) {
                if (pending.isEmpty()) return
                toSend = ArrayList(pending)
                pending.clear()
            }
            for (msg in toSend) connectionManager.sendMessage(msg)
        }

        fun dismissFromPeer(context: Context, id: String) {
            val key = forwardedKeys[id] ?: return
            val service = instance ?: return
            try {
                service.cancelNotification(key)
            } catch (e: Exception) {
                Log.w(TAG, "cancelNotification failed: ${e.message}")
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        isConnected = true
        Log.i(TAG, "Notification listener connected")
        val cm = MacDroidApplication.connectionManager
        if (cm.hasAuthenticatedPeer()) flushPending(cm)
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        isConnected = false
        instance = null
        Log.i(TAG, "Notification listener disconnected, asking system to rebind")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                requestRebind(ComponentName(this, DexoLinkNotificationListenerService::class.java))
            } catch (e: Exception) {
            }
        }
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        isConnected = false
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val settings = DexoLinkSettings.getInstance(this)
        if (!settings.deviceNotificationsEnabled.value) return
        if (sbn.packageName == packageName) return
        if (sbn.isOngoing) return
        val notification = sbn.notification ?: return
        if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val extras = notification.extras ?: return

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim()
        if (title.isNullOrEmpty() && text.isNullOrEmpty()) return

        val appName = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        } catch (e: Exception) {
            sbn.packageName
        }

        // Many apps repost the same notification several times in a row.
        val now = System.currentTimeMillis()
        val content = "$title\n$text"
        synchronized(lastContent) {
            val previous = lastContent[sbn.key]
            if (previous != null && previous.first == content && now - previous.second < DUPLICATE_WINDOW_MS) return
            lastContent[sbn.key] = Pair(content, now)
            while (lastContent.size > 100) lastContent.remove(lastContent.keys.first())
        }

        val eventId = "${sbn.packageName}_${sbn.id}_${sbn.postTime}"
        synchronized(recentIds) {
            recentIds.removeAll { now - it.second > 60_000L }
            if (recentIds.any { it.first == eventId }) return
            recentIds.add(Pair(eventId, now))
            while (recentIds.size > 100) recentIds.removeAt(0)
        }
        synchronized(forwardedKeys) {
            forwardedKeys[eventId] = sbn.key
            while (forwardedKeys.size > 200) forwardedKeys.remove(forwardedKeys.keys.first())
        }

        val cm = MacDroidApplication.connectionManager
        val msg = DeviceNotificationMessage(
            id = eventId,
            appName = appName,
            title = title ?: appName,
            text = text ?: "",
            timestamp = sbn.postTime,
            packageName = sbn.packageName,
            originDeviceId = cm.clipboardManager.getDeviceId()
        )
        if (cm.hasAuthenticatedPeer()) {
            cm.sendMessage(msg)
        } else {
            synchronized(pending) {
                pending.add(msg)
                while (pending.size > 25) pending.removeAt(0)
            }
            cm.triggerAutoReconnect()
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val id = synchronized(forwardedKeys) {
            forwardedKeys.entries.firstOrNull { it.value == sbn.key }?.key
        } ?: return
        forwardedKeys.remove(id)
        val cm = MacDroidApplication.connectionManager
        if (cm.hasAuthenticatedPeer()) cm.sendMessage(DeviceNotificationDismissMessage(id))
    }
}
