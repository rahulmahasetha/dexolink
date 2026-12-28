package com.macdroid

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import com.macdroid.service.DexoLinkAccessibilityService
import com.macdroid.service.DexoLinkNotificationListenerService

object Edition {
    fun hasAccessibilitySync(context: Context): Boolean =
        declares(context, ComponentName(context, DexoLinkAccessibilityService::class.java))

    fun hasNotificationForwarding(context: Context): Boolean =
        declares(context, ComponentName(context, DexoLinkNotificationListenerService::class.java))

    fun isFull(context: Context): Boolean = hasAccessibilitySync(context) || hasNotificationForwarding(context)

    private fun declares(context: Context, component: ComponentName): Boolean = try {
        context.packageManager.getServiceInfo(component, PackageManager.MATCH_DISABLED_COMPONENTS)
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }
}
