package com.macdroid.storage

import android.content.Context
import android.content.SharedPreferences
import com.macdroid.security.KeystoreHelper
import org.json.JSONObject

data class TrustedDevice(
    val deviceId: String,
    val deviceName: String,
    val publicKeyBase64: String,
    val pairedAt: Long = System.currentTimeMillis(),
    val certFingerprint: String = ""
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("deviceId", deviceId)
        put("deviceName", deviceName)
        put("publicKeyBase64", publicKeyBase64)
        put("pairedAt", pairedAt)
        if (certFingerprint.isNotEmpty()) put("certFingerprint", certFingerprint)
    }

    companion object {
        fun fromJson(json: JSONObject): TrustedDevice = TrustedDevice(
            deviceId = json.getString("deviceId"),
            deviceName = json.optString("deviceName", "MacBook"),
            publicKeyBase64 = json.optString("publicKeyBase64", ""),
            pairedAt = json.optLong("pairedAt", System.currentTimeMillis()),
            certFingerprint = json.optString("certFingerprint", "")
        )
    }
}

class TrustStore(private val context: Context) {
    companion object {
        private const val PREFS_NAME = "macdroid_trust_store"
        private const val KEY_PAIRED_DEVICE = "single_paired_device"
        private const val KEY_MULTI_DEVICES = "multi_paired_devices_list"

        @Volatile
        private var instance: TrustStore? = null

        fun getInstance(context: Context): TrustStore {
            return instance ?: synchronized(this) {
                instance ?: TrustStore(context.applicationContext).also { instance = it }
            }
        }
    }

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private var decryptedCache = emptyMap<String, String>()

    /** Keystore decryption is slow and this list is read on every message, so remember the last results. */
    private fun decryptCached(raw: String): String {
        decryptedCache[raw]?.let { return it }
        val value = KeystoreHelper.decrypt(raw) ?: return raw
        // Only keep a good result; right after a restart the keystore can fail once.
        if (!value.startsWith("{") && !value.startsWith("[")) return value
        decryptedCache = (if (decryptedCache.size >= 4) emptyMap() else decryptedCache) + (raw to value)
        return value
    }

    @Synchronized
    fun getPairedDevice(): TrustedDevice? {
        val settings = DexoLinkSettings.getInstance(context)
        if (settings.multiPairedDevices.value) {
            val devices = getTrustedDevices()
            if (devices.isNotEmpty()) return devices.first()
        }
        val raw = prefs.getString(KEY_PAIRED_DEVICE, null) ?: return null
        val decrypted = decryptCached(raw)
        return try {
            TrustedDevice.fromJson(JSONObject(decrypted))
        } catch (e: Exception) {
            try {
                TrustedDevice.fromJson(JSONObject(raw))
            } catch (ex: Exception) {
                null
            }
        }
    }

    @Synchronized
    fun hasPairedDevice(): Boolean {
        return getTrustedDevices().isNotEmpty()
    }

    /**
     * For showing and finding devices only. Names and ids are public, so this must never decide
     * whether a connection is trusted; ConnectionManager checks the certificate for that.
     */
    @Synchronized
    fun isPairedWith(deviceId: String, deviceName: String? = null): Boolean {
        if (deviceId.isBlank() && deviceName.isNullOrBlank()) return false
        val devices = getTrustedDevices()
        for (dev in devices) {
            if (deviceId.isNotBlank() && dev.deviceId == deviceId) return true
            if (!deviceName.isNullOrBlank() && dev.deviceName.trim().equals(deviceName.trim(), ignoreCase = true)) return true
        }
        return false
    }

    @Synchronized
    fun setPairedDevice(device: TrustedDevice) {
        val settings = DexoLinkSettings.getInstance(context)
        if (settings.multiPairedDevices.value) {
            addTrustedDevice(device)
        } else {
            // Strictly enforce single device when Multiple Paired Devices is OFF
            val jsonStr = device.toJson().toString()
            val encrypted = KeystoreHelper.encrypt(jsonStr)
            prefs.edit()
                .putString(KEY_PAIRED_DEVICE, encrypted)
                .remove(KEY_MULTI_DEVICES)
                .apply()
        }
    }

    @Synchronized
    fun unpairDevice(deviceId: String? = null) {
        if (deviceId != null) {
            removeTrustedDevice(deviceId)
        } else {
            prefs.edit().remove(KEY_PAIRED_DEVICE).remove(KEY_MULTI_DEVICES).apply()
        }
    }

    @Synchronized
    fun getTrustedDevices(): List<TrustedDevice> {
        val settings = DexoLinkSettings.getInstance(context)
        if (!settings.multiPairedDevices.value) {
            val raw = prefs.getString(KEY_PAIRED_DEVICE, null) ?: return emptyList()
            val decrypted = decryptCached(raw)
            val single = try {
                TrustedDevice.fromJson(JSONObject(decrypted))
            } catch (e: Exception) {
                try { TrustedDevice.fromJson(JSONObject(raw)) } catch (ex: Exception) { null }
            }
            return single?.let { listOf(it) } ?: emptyList()
        }

        val raw = prefs.getString(KEY_MULTI_DEVICES, null)
        if (raw.isNullOrBlank()) {
            // Fallback to single paired device if multi list not initialized yet
            val rawSingle = prefs.getString(KEY_PAIRED_DEVICE, null) ?: return emptyList()
            val decryptedSingle = decryptCached(rawSingle)
            val single = try {
                TrustedDevice.fromJson(JSONObject(decryptedSingle))
            } catch (e: Exception) {
                try { TrustedDevice.fromJson(JSONObject(rawSingle)) } catch (ex: Exception) { null }
            }
            return single?.let { listOf(it) } ?: emptyList()
        }

        val decrypted = decryptCached(raw)
        return try {
            val jsonArray = org.json.JSONArray(decrypted)
            val list = mutableListOf<TrustedDevice>()
            for (i in 0 until jsonArray.length()) {
                list.add(TrustedDevice.fromJson(jsonArray.getJSONObject(i)))
            }
            list
        } catch (e: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun isTrusted(deviceId: String): Boolean {
        return isPairedWith(deviceId)
    }

    @Synchronized
    fun getDevice(deviceId: String): TrustedDevice? {
        return getTrustedDevices().find { it.deviceId == deviceId }
    }

    @Synchronized
    fun addTrustedDevice(device: TrustedDevice) {
        val current = getTrustedDevices().filter { it.deviceId != device.deviceId }.toMutableList()
        current.add(0, device)
        val array = org.json.JSONArray()
        for (d in current) {
            array.put(d.toJson())
        }
        val encrypted = KeystoreHelper.encrypt(array.toString())
        val singleEncrypted = KeystoreHelper.encrypt(device.toJson().toString())
        prefs.edit()
            .putString(KEY_MULTI_DEVICES, encrypted)
            .putString(KEY_PAIRED_DEVICE, singleEncrypted)
            .apply()
    }

    /** Changes only the display name; the order of the paired devices stays the same. */
    @Synchronized
    fun renameDevice(deviceId: String, newName: String) {
        val devices = getTrustedDevices()
        if (devices.none { it.deviceId == deviceId }) return
        val renamed = devices.map { if (it.deviceId == deviceId) it.copy(deviceName = newName) else it }
        val editor = prefs.edit().putString(KEY_PAIRED_DEVICE, KeystoreHelper.encrypt(renamed.first().toJson().toString()))
        if (DexoLinkSettings.getInstance(context).multiPairedDevices.value) {
            val array = org.json.JSONArray()
            renamed.forEach { array.put(it.toJson()) }
            editor.putString(KEY_MULTI_DEVICES, KeystoreHelper.encrypt(array.toString()))
        }
        editor.apply()
    }

    @Synchronized
    fun removeTrustedDevice(deviceId: String) {
        val current = getTrustedDevices().filter { it.deviceId != deviceId }
        val editor = prefs.edit()
        if (current.isEmpty()) {
            editor.remove(KEY_MULTI_DEVICES).remove(KEY_PAIRED_DEVICE)
        } else {
            val array = org.json.JSONArray()
            for (d in current) {
                array.put(d.toJson())
            }
            val encrypted = KeystoreHelper.encrypt(array.toString())
            val singleEncrypted = KeystoreHelper.encrypt(current.first().toJson().toString())
            editor.putString(KEY_MULTI_DEVICES, encrypted)
                .putString(KEY_PAIRED_DEVICE, singleEncrypted)
        }
        editor.apply()
    }

    @Synchronized
    fun updateFingerprint(deviceId: String, fingerprint: String) {
        if (deviceId.isBlank() || fingerprint.isBlank()) return
        val device = getTrustedDevices().find { it.deviceId == deviceId } ?: return
        if (device.certFingerprint == fingerprint) return
        val updated = device.copy(certFingerprint = fingerprint)
        if (DexoLinkSettings.getInstance(context).multiPairedDevices.value) {
            addTrustedDevice(updated)
        } else {
            setPairedDevice(updated)
        }
    }

    @Synchronized
    fun findByFingerprint(fingerprint: String): TrustedDevice? {
        if (fingerprint.isBlank()) return null
        return getTrustedDevices().firstOrNull { it.certFingerprint.equals(fingerprint, ignoreCase = true) }
    }

    /** Same device (same certificate) that now reports a different id: keep the pairing, update the id. */
    @Synchronized
    fun changeDeviceId(oldId: String, newId: String) {
        if (oldId == newId || newId.isBlank()) return
        val device = getTrustedDevices().find { it.deviceId == oldId } ?: return
        val updated = device.copy(deviceId = newId)
        if (DexoLinkSettings.getInstance(context).multiPairedDevices.value) {
            addTrustedDevice(updated)
            removeTrustedDevice(oldId)
        } else {
            setPairedDevice(updated)
        }
    }

    @Synchronized
    fun clear() {
        unpairDevice()
    }
}
