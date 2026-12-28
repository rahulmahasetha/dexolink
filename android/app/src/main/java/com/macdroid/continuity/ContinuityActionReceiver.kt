package com.macdroid.continuity

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat

/**
 * Invisible stop between the notification and the page it opens. Since Android 12 a broadcast
 * receiver may not start an activity for a notification tap, so "Continue" needs one of these.
 */
class ContinueActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NotificationManagerCompat.from(this).cancel(ContinuityActionReceiver.NOTIFICATION_ID)
        if (!ContinuityManager.getInstance(applicationContext).continueIncomingActivity(this)) {
            Toast.makeText(this, "This can't be opened on the phone", Toast.LENGTH_SHORT).show()
        }
        finish()
    }
}

class ContinuityActionReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_CONTINUE = "com.macdroid.continuity.ACTION_CONTINUE"
        const val ACTION_DISMISS = "com.macdroid.continuity.ACTION_DISMISS"
        const val NOTIFICATION_ID = 8820
    }

    override fun onReceive(context: Context, intent: Intent) {
        val manager = ContinuityManager.getInstance(context.applicationContext)
        NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)

        when (intent.action) {
            ACTION_CONTINUE -> {
                manager.continueIncomingActivity(context)
            }
            ACTION_DISMISS -> {
                manager.dismissIncomingActivity()
            }
        }
    }
}
