package com.macdroid.streaming

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.DisplayMetrics
import android.util.Log
import android.view.Surface
import android.view.WindowManager
import com.macdroid.MacDroidApplication
import com.macdroid.networking.PeerCaps
import com.macdroid.networking.StreamFrameMessage
import com.macdroid.networking.StreamRequestMessage
import com.macdroid.networking.StreamResponseMessage
import com.macdroid.networking.StreamStopMessage
import com.macdroid.service.MacDroidService
import com.macdroid.storage.DexoLinkSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.*
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class ScreenStreamManager private constructor(private val context: Context) {

    data class FrameSize(val width: Int, val height: Int)

    companion object {
        private const val TAG = "ScreenStreamManager"
        private const val DEFAULT_MAX_DIMENSION = 1280
        private const val TARGET_FPS = 30
        private const val JPEG_MIN_INTERVAL_MS = 50L

        @Volatile
        private var instance: ScreenStreamManager? = null

        fun getInstance(context: Context): ScreenStreamManager {
            return instance ?: synchronized(this) {
                instance ?: ScreenStreamManager(context.applicationContext).also { instance = it }
            }
        }

        fun computeTargetDimensions(displayMetrics: DisplayMetrics, maxDimension: Int = DEFAULT_MAX_DIMENSION): FrameSize {
            val screenW = displayMetrics.widthPixels
            val screenH = displayMetrics.heightPixels
            if (screenW <= 0 || screenH <= 0) return FrameSize(960, 540)
            val maxDim = maxOf(screenW, screenH)
            val scale = if (maxDim > maxDimension) maxDimension.toDouble() / maxDim.toDouble() else 1.0
            var targetW = (screenW * scale).toInt()
            var targetH = (screenH * scale).toInt()
            if (targetW % 2 != 0) targetW -= 1
            if (targetH % 2 != 0) targetH -= 1
            return FrameSize(maxOf(targetW, 2), maxOf(targetH, 2))
        }

        /** Largest frame edge the phone's H.264 decoder accepts (capped at 4K). */
        fun maxDecodableEdge(): Int = try {
            val list = android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS)
            list.codecInfos.filter { !it.isEncoder && it.supportedTypes.any { t -> t.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) } }
                .maxOfOrNull { it.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities.supportedWidths.upper }
                ?.coerceAtMost(3840) ?: 1920
        } catch (e: Exception) {
            1920
        }

        fun splitNalUnits(data: ByteArray): List<ByteArray> {
            val units = mutableListOf<ByteArray>()
            var i = 0
            var start = -1
            val n = data.size
            while (i + 2 < n) {
                if (data[i].toInt() == 0 && data[i + 1].toInt() == 0 && (data[i + 2].toInt() == 1 || (data[i + 2].toInt() == 0 && i + 3 < n && data[i + 3].toInt() == 1))) {
                    val scLen = if (data[i + 2].toInt() == 1) 3 else 4
                    if (start >= 0) units.add(data.copyOfRange(start, i))
                    start = i + scLen
                    i += scLen
                } else {
                    i++
                }
            }
            if (start >= 0 && start < n) units.add(data.copyOfRange(start, n))
            return units
        }
    }

    private val isStreamingActive = AtomicBoolean(false)
    private val sequenceNumber = AtomicLong(0)
    @Volatile private var activeStreamId: String = ""
    private var useH264 = true

    fun getActiveStreamId(): String = if (activeStreamId.isNotEmpty()) activeStreamId else "screen_session"

    private val _isStreaming = MutableStateFlow(false)
    val isStreaming: StateFlow<Boolean> = _isStreaming.asStateFlow()

    private val _currentFps = MutableStateFlow(0)
    val currentFps: StateFlow<Int> = _currentFps.asStateFlow()

    private val _isViewingRemoteScreen = MutableStateFlow(false)
    val isViewingRemoteScreen: StateFlow<Boolean> = _isViewingRemoteScreen.asStateFlow()

    private val _remoteScreenBitmap = MutableStateFlow<Bitmap?>(null)
    val remoteScreenBitmap: StateFlow<Bitmap?> = _remoteScreenBitmap.asStateFlow()

    private val _remoteScreenFps = MutableStateFlow(0)
    val remoteScreenFps: StateFlow<Int> = _remoteScreenFps.asStateFlow()

    private val _remoteDeviceName = MutableStateFlow("Remote Device")
    val remoteDeviceName: StateFlow<String> = _remoteDeviceName.asStateFlow()

    private val _remoteFrameSize = MutableStateFlow(FrameSize(0, 0))
    val remoteFrameSize: StateFlow<FrameSize> = _remoteFrameSize.asStateFlow()

    private val _remoteStreamError = MutableStateFlow<String?>(null)
    val remoteStreamError: StateFlow<String?> = _remoteStreamError.asStateFlow()

    private val _remoteCodec = MutableStateFlow("jpeg")
    val remoteCodec: StateFlow<String> = _remoteCodec.asStateFlow()

    @Volatile var viewingStreamId: String = ""
        private set

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    @Volatile private var encoder: MediaCodec? = null
    private var encoderSurface: Surface? = null
    private var encoderThread: Thread? = null
    private var codecConfig: ByteArray? = null
    private var backgroundThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null
    private var pendingProjection: Pair<Int, Intent>? = null
    private var captureSize = FrameSize(0, 0)

    private var frameCounter = 0
    private var lastFpsCalculationTime = 0L
    private var lastFrameTimeMs = 0L
    private var remoteFrameCounter = 0
    private var lastRemoteFpsTime = 0L

    private val decoder = RemoteVideoDecoder { requestKeyframe() }

    fun isStreamOwned(streamId: String): Boolean = activeStreamId.isNotEmpty() && activeStreamId == streamId

    fun hasProjectionPermission(): Boolean = pendingProjection != null || mediaProjection != null

    fun setProjectionPermission(resultCode: Int, data: Intent?) {
        pendingProjection = if (resultCode == Activity.RESULT_OK && data != null) Pair(resultCode, data) else null
    }

    // Remote screen viewing (peer -> this phone)

    fun handleIncomingStreamFrame(frame: StreamFrameMessage): Boolean {
        if (CameraStreamManager.getInstance(context).isViewing(frame.streamId)) return false
        if (viewingStreamId.isEmpty() || frame.streamId != viewingStreamId) return false
        if (frame.width > 0 && frame.height > 0 && (_remoteFrameSize.value.width != frame.width || _remoteFrameSize.value.height != frame.height)) {
            _remoteFrameSize.value = FrameSize(frame.width, frame.height)
        }
        if (!_isViewingRemoteScreen.value) _isViewingRemoteScreen.value = true
        if (frame.format == "h264") {
            if (_remoteCodec.value != "h264") _remoteCodec.value = "h264"
            decoder.push(frame.payload(), frame.keyframe, frame.width, frame.height)
            updateRemoteFps()
            return true
        }
        try {
            val bytes = frame.payload()
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            if (bmp != null) {
                _remoteScreenBitmap.value = bmp
                updateRemoteFps()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Bad remote frame: ${e.message}")
        }
        return true
    }

    private fun updateRemoteFps() {
        remoteFrameCounter++
        val now = System.currentTimeMillis()
        val elapsed = now - lastRemoteFpsTime
        if (elapsed >= 1000L) {
            _remoteScreenFps.value = ((remoteFrameCounter * 1000L) / elapsed).toInt()
            remoteFrameCounter = 0
            lastRemoteFpsTime = now
        }
    }

    fun startViewingRemoteScreen(streamId: String, peerName: String) {
        viewingStreamId = streamId
        _remoteDeviceName.value = peerName
        _isViewingRemoteScreen.value = true
        _remoteScreenBitmap.value = null
        _remoteScreenFps.value = 0
        _remoteStreamError.value = null
        lastRemoteFpsTime = System.currentTimeMillis()
        remoteFrameCounter = 0
    }

    fun onRemoteStreamRejected(streamId: String, reason: String?) {
        if (viewingStreamId == streamId || viewingStreamId.isEmpty()) {
            _remoteStreamError.value = reason ?: "Stream rejected"
            _isViewingRemoteScreen.value = false
        }
    }

    fun stopViewingRemoteScreen(notifyPeer: Boolean = false) {
        val id = viewingStreamId
        if (notifyPeer && id.isNotEmpty()) {
            MacDroidApplication.connectionManager.sendMessage(StreamStopMessage(id, "Viewer closed"))
        }
        viewingStreamId = ""
        _isViewingRemoteScreen.value = false
        _remoteScreenBitmap.value = null
        _remoteScreenFps.value = 0
        _remoteCodec.value = "jpeg"
        decoder.release()
    }

    fun requestRemoteScreen(peerDeviceId: String? = null, maxEdge: Int = 1920): String {
        val streamId = UUID.randomUUID().toString()
        val cm = MacDroidApplication.connectionManager
        if (peerDeviceId != null) cm.bindStream(streamId, peerDeviceId)
        startViewingRemoteScreen(streamId, cm.currentPeerName ?: "Remote Device")
        val options = mapOf(
            "direction" to "outgoing",
            "sender" to "android",
            "action" to "request_stream",
            "codec" to "h264",
            "fps" to "60",
            "maxEdge" to maxEdge.toString()
        )
        cm.sendMessage(StreamRequestMessage(streamId, "desktop_mode", options))
        return streamId
    }

    fun requestKeyframe() {
        val id = viewingStreamId
        if (id.isEmpty()) return
        MacDroidApplication.connectionManager.sendMessage(StreamRequestMessage(id, "desktop_mode", mapOf("action" to "request_keyframe")))
    }

    fun attachRemoteSurface(surface: Surface?) {
        decoder.setSurface(surface)
        if (surface != null) requestKeyframe()
    }

    // Requests from peers

    fun handleIncomingStreamRequest(req: StreamRequestMessage, peerSupportsH264: Boolean = false) {
        val action = req.options?.get("action")
        if (action == "request_keyframe") {
            requestEncoderKeyframe()
            return
        }
        val settings = DexoLinkSettings.getInstance(context)
        if (!settings.screenSharing.value) {
            MacDroidApplication.connectionManager.sendMessage(StreamResponseMessage(req.streamId, req.streamType, false, "Screen Sharing is turned OFF in Android Settings"))
            return
        }
        val direction = req.options?.get("direction") ?: "outgoing"
        if (action != "request_stream" && (direction == "outgoing" || req.options?.get("sender") in listOf("mac", "windows", "ios", "android"))) {
            MacDroidApplication.connectionManager.sendMessage(StreamResponseMessage(req.streamId, req.streamType, false, "Open Remote Desktop on the phone to view this screen"))
            return
        }
        useH264 = peerSupportsH264 && req.options?.get("codec")?.equals("jpeg", true) != true
        if (mediaProjection == null && pendingProjection == null) {
            MacDroidApplication.connectionManager.sendMessage(StreamResponseMessage(req.streamId, req.streamType, false, "Screen capture permission needed on the phone. Open DexoLink and turn Screen Sharing off and on again."))
            com.macdroid.service.NotificationHelper.showScreenPermissionNeededNotification(context)
            return
        }
        MacDroidApplication.connectionManager.sendMessage(StreamResponseMessage(req.streamId, req.streamType, true, null))
        beginOutboundStream(req.streamId, req.options?.get("maxEdge")?.toIntOrNull() ?: DEFAULT_MAX_DIMENSION)
    }

    fun handleIncomingStreamStop(stop: StreamStopMessage) {
        if (activeStreamId == stop.streamId) stopScreenCapture()
        if (viewingStreamId == stop.streamId) stopViewingRemoteScreen()
    }

    @Synchronized
    fun startScreenCapture(resultCode: Int, resultData: Intent, streamId: String = UUID.randomUUID().toString()) {
        setProjectionPermission(resultCode, resultData)
        beginOutboundStream(streamId, DEFAULT_MAX_DIMENSION)
    }

    @Synchronized
    private fun beginOutboundStream(streamId: String, maxEdge: Int) {
        if (isStreamingActive.get()) {
            activeStreamId = streamId
            requestEncoderKeyframe()
            return
        }
        activeStreamId = streamId
        sequenceNumber.set(0)
        isStreamingActive.set(true)
        _isStreaming.value = true
        lastFpsCalculationTime = System.currentTimeMillis()
        frameCounter = 0

        if (mediaProjection == null) {
            val pending = pendingProjection
            val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
            if (pending != null && mgr != null) {
                try {
                    MacDroidService.enableMediaProjectionForeground(context)
                    mediaProjection = mgr.getMediaProjection(pending.first, pending.second)
                } catch (e: Exception) {
                    Log.e(TAG, "MediaProjection failed: ${e.message}")
                }
                if (Build.VERSION.SDK_INT >= 34) pendingProjection = null
            }
        }
        if (mediaProjection == null) {
            isStreamingActive.set(false)
            _isStreaming.value = false
            MacDroidApplication.connectionManager.sendMessage(StreamStopMessage(streamId, "Screen capture permission expired"))
            com.macdroid.service.NotificationHelper.showScreenPermissionNeededNotification(context)
            return
        }
        startHardwareScreenCapture(maxEdge)
    }

    @Synchronized
    fun stopScreenCapture() {
        if (!isStreamingActive.get()) return
        isStreamingActive.set(false)
        _isStreaming.value = false
        _currentFps.value = 0
        stopHardwareScreenCapture()
        activeStreamId = ""
    }

    private fun startHardwareScreenCapture(maxEdge: Int) {
        val proj = mediaProjection ?: return
        val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager?.defaultDisplay?.getRealMetrics(metrics)
        val densityDpi = if (metrics.densityDpi > 0) metrics.densityDpi else 320
        val target = computeTargetDimensions(metrics, maxEdge.coerceIn(480, 1920))
        captureSize = target

        backgroundThread = HandlerThread("ScreenCaptureThread").also { it.start() }
        backgroundHandler = Handler(backgroundThread!!.looper)

        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                // Ignore the callback of a projection we already replaced or stopped ourselves.
                if (mediaProjection !== proj) return
                val streamId = activeStreamId
                if (streamId.isNotEmpty()) {
                    MacDroidApplication.connectionManager.sendMessage(StreamStopMessage(streamId, "Screen sharing stopped on the phone"))
                }
                stopScreenCapture()
            }
        }, backgroundHandler)

        val surface: Surface? = if (useH264) startEncoder(target) else startJpegReader(target)
        if (surface == null) {
            stopScreenCapture()
            return
        }
        try {
            virtualDisplay = proj.createVirtualDisplay(
                "DexoLinkScreenMirror",
                target.width,
                target.height,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                surface,
                null,
                backgroundHandler
            )
        } catch (e: Exception) {
            Log.e(TAG, "VirtualDisplay failed: ${e.message}", e)
            stopScreenCapture()
        }
    }

    private fun startEncoder(size: FrameSize): Surface? {
        return try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, size.width, size.height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrateFor(size))
                setInteger(MediaFormat.KEY_FRAME_RATE, TARGET_FPS)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                if (Build.VERSION.SDK_INT >= 29) setInteger(MediaFormat.KEY_LATENCY, 1)
                if (Build.VERSION.SDK_INT >= 23) setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
            }
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = codec.createInputSurface()
            codec.start()
            encoder = codec
            encoderSurface = surface
            codecConfig = null
            encoderThread = Thread({ drainEncoder(codec, size) }, "DexoLink-H264-Encode").apply { isDaemon = true; start() }
            surface
        } catch (e: Exception) {
            Log.w(TAG, "H.264 encoder unavailable, using JPEG: ${e.message}")
            useH264 = false
            startJpegReader(size)
        }
    }

    private fun bitrateFor(size: FrameSize): Int {
        val pixels = size.width.toLong() * size.height
        return when {
            pixels >= 1920L * 1080 -> 10_000_000
            pixels >= 1280L * 720 -> 6_000_000
            else -> 3_000_000
        }
    }

    private fun drainEncoder(codec: MediaCodec, size: FrameSize) {
        val info = MediaCodec.BufferInfo()
        while (isStreamingActive.get() && encoder === codec) {
            val index = try {
                codec.dequeueOutputBuffer(info, 20_000)
            } catch (e: Exception) {
                break
            }
            if (index < 0) continue
            try {
                val buffer = codec.getOutputBuffer(index) ?: continue
                buffer.position(info.offset)
                buffer.limit(info.offset + info.size)
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                    codecConfig = ByteArray(info.size).also { buffer.get(it) }
                } else if (info.size > 0) {
                    val keyframe = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                    val config = codecConfig
                    val payload = if (keyframe && config != null) {
                        ByteArray(config.size + info.size).also { out ->
                            System.arraycopy(config, 0, out, 0, config.size)
                            buffer.get(out, config.size, info.size)
                        }
                    } else {
                        ByteArray(info.size).also { buffer.get(it) }
                    }
                    sendFrame(payload, "h264", size.width, size.height, keyframe)
                }
            } finally {
                try { codec.releaseOutputBuffer(index, false) } catch (e: Exception) {}
            }
        }
    }

    private fun requestEncoderKeyframe() {
        val codec = encoder ?: return
        try {
            codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
        } catch (e: Exception) {
        }
    }

    private fun startJpegReader(size: FrameSize): Surface? {
        val reader = ImageReader.newInstance(size.width, size.height, PixelFormat.RGBA_8888, 2)
        reader.setOnImageAvailableListener({ r ->
            if (!isStreamingActive.get()) return@setOnImageAvailableListener
            try {
                val now = System.currentTimeMillis()
                if (now - lastFrameTimeMs < JPEG_MIN_INTERVAL_MS) {
                    r.acquireLatestImage()?.close()
                    return@setOnImageAvailableListener
                }
                lastFrameTimeMs = now
                val image = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                image.use { processScreenImage(it) }
            } catch (e: Exception) {
                Log.w(TAG, "Frame grab error: ${e.message}")
            }
        }, backgroundHandler)
        imageReader = reader
        return reader.surface
    }

    private fun processScreenImage(image: Image) {
        val plane = image.planes.firstOrNull() ?: return
        val buffer = plane.buffer ?: return
        buffer.rewind()
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * image.width
        val bitmapWidth = image.width + (if (pixelStride > 0) rowPadding / pixelStride else 0)
        val full = Bitmap.createBitmap(bitmapWidth, image.height, Bitmap.Config.ARGB_8888)
        full.copyPixelsFromBuffer(buffer)
        val clean = if (bitmapWidth > image.width) {
            Bitmap.createBitmap(full, 0, 0, image.width, image.height).also { if (it != full) full.recycle() }
        } else full
        val out = ByteArrayOutputStream()
        clean.compress(Bitmap.CompressFormat.JPEG, 70, out)
        clean.recycle()
        sendFrame(out.toByteArray(), "jpeg", image.width, image.height, true)
    }

    private fun sendFrame(bytes: ByteArray, format: String, width: Int, height: Int, keyframe: Boolean) {
        val msg = StreamFrameMessage(
            streamId = activeStreamId,
            sequence = sequenceNumber.incrementAndGet(),
            format = format,
            width = width,
            height = height,
            keyframe = keyframe,
            bytes = bytes
        )
        MacDroidApplication.connectionManager.sendMessage(msg)
        frameCounter++
        val now = System.currentTimeMillis()
        val elapsed = now - lastFpsCalculationTime
        if (elapsed >= 1000L) {
            _currentFps.value = ((frameCounter * 1000L) / elapsed).toInt()
            frameCounter = 0
            lastFpsCalculationTime = now
        }
    }

    private fun stopHardwareScreenCapture() {
        try { virtualDisplay?.release() } catch (e: Exception) {}
        virtualDisplay = null
        try { imageReader?.close() } catch (e: Exception) {}
        imageReader = null
        val codec = encoder
        encoder = null
        try { encoderSurface?.release() } catch (e: Exception) {}
        encoderSurface = null
        try { encoderThread?.join(500) } catch (e: Exception) {}
        encoderThread = null
        try { codec?.stop(); codec?.release() } catch (e: Exception) {}
        try { mediaProjection?.stop() } catch (e: Exception) {}
        mediaProjection = null
        backgroundThread?.quitSafely()
        backgroundThread = null
        backgroundHandler = null
        MacDroidService.disableMediaProjectionForeground(context)
    }

    private class RemoteVideoDecoder(private val onNeedKeyframe: () -> Unit) {
        private var codec: MediaCodec? = null
        private var surface: Surface? = null
        private var width = 0
        private var height = 0
        private val queue = LinkedBlockingDeque<Triple<ByteArray, Boolean, Long>>()
        private var feeder: Thread? = null
        private var drainer: Thread? = null
        private val running = AtomicBoolean(false)
        private var sawKeyframe = false
        private var pendingCsd: Pair<ByteArray, ByteArray>? = null

        @Synchronized
        fun setSurface(s: Surface?) {
            if (surface === s) return
            release()
            surface = s
        }

        fun push(data: ByteArray, keyframe: Boolean, w: Int, h: Int) {
            if (surface == null) return
            if (keyframe) {
                val csd = extractCsd(data)
                if (csd != null) pendingCsd = csd
                if (codec == null || (w > 0 && h > 0 && (w != width || h != height))) {
                    width = w
                    height = h
                    val c = pendingCsd ?: return
                    restart(c)
                }
                sawKeyframe = true
                queue.clear()
            }
            if (!sawKeyframe || codec == null) return
            if (queue.size > 6 && !keyframe) {
                // Decoder fell behind. Dropping a P-frame would smear the picture, so skip
                // to the next keyframe instead.
                queue.clear()
                sawKeyframe = false
                onNeedKeyframe()
                return
            }
            queue.offer(Triple(data, keyframe, System.nanoTime() / 1000))
        }

        private fun extractCsd(data: ByteArray): Pair<ByteArray, ByteArray>? {
            var sps: ByteArray? = null
            var pps: ByteArray? = null
            for (nal in splitNalUnits(data)) {
                if (nal.isEmpty()) continue
                when (nal[0].toInt() and 0x1F) {
                    7 -> sps = nal
                    8 -> pps = nal
                }
            }
            val s = sps ?: return null
            val p = pps ?: return null
            val sc = byteArrayOf(0, 0, 0, 1)
            return Pair(sc + s, sc + p)
        }

        @Synchronized
        private fun restart(csd: Pair<ByteArray, ByteArray>) {
            stopCodec()
            val s = surface ?: return
            try {
                val c = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                val lowLatency = Build.VERSION.SDK_INT >= 30 && try {
                    c.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
                        .isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)
                } catch (e: Exception) { false }
                val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                    setByteBuffer("csd-0", ByteBuffer.wrap(csd.first))
                    setByteBuffer("csd-1", ByteBuffer.wrap(csd.second))
                    if (lowLatency) setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                    setInteger(MediaFormat.KEY_PRIORITY, 0)
                }
                c.configure(format, s, null, 0)
                c.start()
                codec = c
                running.set(true)
                feeder = Thread({ feedLoop(c) }, "DexoLink-H264-Feed").apply { isDaemon = true; start() }
                drainer = Thread({ drainLoop(c) }, "DexoLink-H264-Render").apply { isDaemon = true; start() }
            } catch (e: Exception) {
                Log.e(TAG, "Decoder start failed: ${e.message}")
                codec = null
            }
        }

        private fun feedLoop(c: MediaCodec) {
            while (running.get() && codec === c) {
                val item = queue.pollFirst(100, java.util.concurrent.TimeUnit.MILLISECONDS) ?: continue
                try {
                    val index = c.dequeueInputBuffer(50_000)
                    if (index < 0) {
                        // No free buffer yet. Losing this frame would smear the picture, so try again.
                        if (running.get() && codec === c) queue.offerFirst(item)
                        continue
                    }
                    val buf = c.getInputBuffer(index) ?: continue
                    buf.clear()
                    buf.put(item.first)
                    c.queueInputBuffer(index, 0, item.first.size, item.third, if (item.second) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                } catch (e: Exception) {
                    if (running.get()) Log.w(TAG, "Decoder feed error: ${e.message}")
                    break
                }
            }
        }

        private fun drainLoop(c: MediaCodec) {
            val info = MediaCodec.BufferInfo()
            while (running.get() && codec === c) {
                try {
                    val index = c.dequeueOutputBuffer(info, 20_000)
                    if (index >= 0) c.releaseOutputBuffer(index, true)
                } catch (e: Exception) {
                    if (running.get()) Log.w(TAG, "Decoder drain error: ${e.message}")
                    break
                }
            }
        }

        private fun stopCodec() {
            running.set(false)
            val c = codec
            codec = null
            queue.clear()
            try { feeder?.join(300) } catch (e: Exception) {}
            try { drainer?.join(300) } catch (e: Exception) {}
            try { c?.stop(); c?.release() } catch (e: Exception) {}
            sawKeyframe = false
        }

        @Synchronized
        fun release() {
            stopCodec()
            width = 0
            height = 0
        }
    }
}
