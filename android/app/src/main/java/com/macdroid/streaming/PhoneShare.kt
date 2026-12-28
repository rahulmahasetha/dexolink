package com.macdroid.streaming

import android.content.Context
import android.content.Intent
import com.macdroid.MacDroidApplication
import com.macdroid.networking.StreamRequestMessage
import com.macdroid.networking.StreamStopMessage
import java.util.UUID

/** Starts and stops the phone-to-Mac streams the Home screen offers. */
object PhoneShare {
    private var screenStreamId: String? = null
    private var cameraStreamId: String? = null

    // Ask the stream managers, because the Mac (or a dropped connection) can end a stream too.
    val isMirroring: Boolean
        get() = screenStreamId?.let { ScreenStreamManager.getInstance(MacDroidApplication.instance).isStreamOwned(it) } ?: false
    val isWebcam: Boolean
        get() = cameraStreamId?.let { CameraStreamManager.getInstance(MacDroidApplication.instance).isStreamOwned(it) } ?: false

    /** Call with the result of the system screen-capture consent dialog. */
    fun startScreenMirror(context: Context, resultCode: Int, data: Intent) {
        val cm = MacDroidApplication.connectionManager
        val id = UUID.randomUUID().toString()
        cm.currentPeerId?.let { cm.bindStream(id, it) }
        cm.sendMessage(StreamRequestMessage(id, "screen", mapOf("direction" to "outgoing", "sender" to "android")))
        ScreenStreamManager.getInstance(context).startScreenCapture(resultCode, data, id)
        screenStreamId = id
    }

    fun stopScreenMirror(context: Context) {
        val id = screenStreamId ?: return
        MacDroidApplication.connectionManager.sendMessage(StreamStopMessage(id, "Stopped on phone"))
        ScreenStreamManager.getInstance(context).stopScreenCapture()
        screenStreamId = null
    }

    fun startWebcam(context: Context) {
        val cm = MacDroidApplication.connectionManager
        val id = UUID.randomUUID().toString()
        cm.currentPeerId?.let { cm.bindStream(id, it) }
        cm.sendMessage(StreamRequestMessage(id, "camera", mapOf("direction" to "outgoing", "sender" to "android")))
        CameraStreamManager.getInstance(context).startCameraStreaming(id)
        cameraStreamId = id
    }

    fun stopWebcam(context: Context) {
        val id = cameraStreamId ?: return
        MacDroidApplication.connectionManager.sendMessage(StreamStopMessage(id, "Stopped on phone"))
        CameraStreamManager.getInstance(context).stopCameraStreaming()
        cameraStreamId = null
    }
}
