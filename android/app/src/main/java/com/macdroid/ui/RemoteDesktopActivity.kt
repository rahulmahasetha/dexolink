package com.macdroid.ui

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.macdroid.MacDroidApplication
import com.macdroid.networking.DesktopInputEventMessage
import com.macdroid.streaming.ScreenStreamManager
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Full-screen remote desktop for the Mac. The picture fills the display edge to edge with
 * no app chrome; controls appear only on a three-finger tap or Back.
 *
 * Touch: tap = click, tap twice = double-click, slide = move the pointer, press and hold
 * then slide = drag, long press or two-finger tap = right-click, two-finger slide = scroll,
 * pinch = zoom and pan locally. Hardware keyboards and mice are passed straight through.
 */
class RemoteDesktopActivity : ComponentActivity(), TextureView.SurfaceTextureListener {

    companion object {
        const val EXTRA_PEER_ID = "peer_id"
        const val MOD_SHIFT = 1
        const val MOD_CTRL = 2
        const val MOD_ALT = 4
        const val MOD_CMD = 8
        private const val PREFS = "remote_desktop"
    }

    private val screen by lazy { ScreenStreamManager.getInstance(this) }
    private val connection get() = MacDroidApplication.connectionManager

    private lateinit var root: FrameLayout
    private lateinit var video: TextureView
    private lateinit var status: TextView
    private lateinit var controls: View
    private lateinit var keyInput: EditText
    private var surface: Surface? = null
    private var streamId = ""
    private var codec = "jpeg"

    private var contentW = 0
    private var contentH = 0
    private var baseScale = 1f
    private var zoom = 1f
    private var panX = 0f
    private var panY = 0f
    private var fillMode = false

    private var stickyModifiers = 0
    private val modifierButtons = mutableMapOf<Int, TextView>()
    private var swapCtrlCmd = true

    private enum class Mode { NONE, PENDING, HOVER, DRAG, TWO, ZOOM, THREE }
    private var mode = Mode.NONE
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var lastX = 0f
    private var lastY = 0f
    private var lastTapTime = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f
    private var longPressFired = false
    private var twoStartSpan = 0f
    private var twoLastSpan = 0f
    private var twoLastCx = 0f
    private var twoLastCy = 0f
    private var twoMoved = false
    private var gestureStart = 0L
    private val touchSlop by lazy { ViewConfiguration.get(this).scaledTouchSlop.toFloat() }
    private val mouseButtonsHeld = mutableSetOf<Int>()

    private val longPress = Runnable {
        if (mode == Mode.PENDING) {
            longPressFired = true
            sendAt("click", downX, downY, button = 1)
            root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
    }
    private val dragArm = Runnable {
        if (mode == Mode.PENDING) root.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30)
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        hideSystemBars()
        swapCtrlCmd = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("swap_ctrl_cmd", true)

        setContentView(buildLayout())

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (controls.visibility == View.VISIBLE) {
                    finish()
                } else {
                    showControls(true)
                    Toast.makeText(this@RemoteDesktopActivity, "Press Back again to end the session", Toast.LENGTH_SHORT).show()
                }
            }
        })

        if (!connection.hasAuthenticatedPeer()) {
            Toast.makeText(this, "Connect to your Mac first", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        connection.clearPeerNotice()
        streamId = screen.requestRemoteScreen(intent.getStringExtra(EXTRA_PEER_ID), nativeLongEdge())
        observe()
        maybeShowHint()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun hideSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    /** Ask the Mac for the phone's real resolution so text is pixel-sharp, not upscaled. */
    private fun nativeLongEdge(): Int {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        val edge = max(metrics.widthPixels, metrics.heightPixels)
        return min(edge, ScreenStreamManager.maxDecodableEdge()).coerceAtLeast(1280)
    }

    // Layout

    private fun buildLayout(): View {
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        video = TextureView(this).apply {
            surfaceTextureListener = this@RemoteDesktopActivity
            isOpaque = true
        }
        root.addView(video, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.setOnTouchListener { _, ev -> onTouch(ev); true }
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> resetView() }

        status = TextView(this).apply {
            text = "Connecting to your Mac…"
            setTextColor(0xE6FFFFFF.toInt())
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(48, 24, 48, 24)
        }
        root.addView(status, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        keyInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_NONE
            setBackgroundColor(Color.TRANSPARENT)
            alpha = 0f
            isCursorVisible = false
            setText(" ")
            setSelection(1)
            addTextChangedListener(softKeyboardWatcher)
            setOnEditorActionListener { _, _, _ -> sendKey("return"); true }
            setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN && isSoftKeyboard(event)) {
                    when (keyCode) {
                        KeyEvent.KEYCODE_DEL -> { sendKey("backspace"); resetSoftBuffer(); true }
                        KeyEvent.KEYCODE_ENTER -> { sendKey("return"); true }
                        else -> false
                    }
                } else false
            }
        }
        root.addView(keyInput, FrameLayout.LayoutParams(1, 1))

        controls = buildControls()
        controls.visibility = View.GONE
        root.addView(controls, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = 28
        })
        return root
    }

    private fun buildControls(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(14, 10, 14, 10)
        }
        row.addView(chip("Keyboard") { toggleKeyboard() })
        row.addView(modifierChip("⇧", MOD_SHIFT))
        row.addView(modifierChip("⌃", MOD_CTRL))
        row.addView(modifierChip("⌥", MOD_ALT))
        row.addView(modifierChip("⌘", MOD_CMD))
        row.addView(chip("esc") { sendKey("escape") })
        row.addView(chip("tab") { sendKey("tab") })
        row.addView(chip("←") { sendKey("left") })
        row.addView(chip("↑") { sendKey("up") })
        row.addView(chip("↓") { sendKey("down") })
        row.addView(chip("→") { sendKey("right") })
        row.addView(chip("Mission Control") { sendCombo("up", MOD_CTRL) })
        row.addView(chip("Paste Phone Clipboard") { pastePhoneClipboard() })
        row.addView(chip(if (fillMode) "Fit" else "Fill") { v ->
            fillMode = !fillMode
            (v as TextView).text = if (fillMode) "Fit" else "Fill"
            resetView()
        })
        row.addView(chip(if (swapCtrlCmd) "Ctrl→⌘ on" else "Ctrl→⌘ off") { v ->
            swapCtrlCmd = !swapCtrlCmd
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("swap_ctrl_cmd", swapCtrlCmd).apply()
            (v as TextView).text = if (swapCtrlCmd) "Ctrl→⌘ on" else "Ctrl→⌘ off"
        })
        row.addView(chip("End session", danger = true) { finish() })

        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            background = GradientDrawable().apply {
                cornerRadius = 64f
                setColor(0xD9141418.toInt())
            }
            addView(row)
        }
    }

    private fun chip(label: String, danger: Boolean = false, onClick: (View) -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = 14f
        setTextColor(if (danger) 0xFFFF6B6B.toInt() else Color.WHITE)
        setPadding(30, 18, 30, 18)
        background = GradientDrawable().apply { cornerRadius = 48f; setColor(0x33FFFFFF) }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = 10 }
        setOnClickListener { onClick(it) }
    }

    private fun modifierChip(label: String, bit: Int): TextView {
        val c = chip(label) {
            stickyModifiers = stickyModifiers xor bit
            refreshModifierChips()
        }
        modifierButtons[bit] = c
        return c
    }

    private fun refreshModifierChips() {
        for ((bit, b) in modifierButtons) {
            (b.background as GradientDrawable).setColor(if (stickyModifiers and bit != 0) 0xFF2F7CF6.toInt() else 0x33FFFFFF)
        }
    }

    private fun showControls(show: Boolean) {
        controls.animate().cancel()
        if (show) {
            controls.alpha = 0f
            controls.visibility = View.VISIBLE
            controls.animate().alpha(1f).setDuration(150).start()
        } else {
            controls.animate().alpha(0f).setDuration(150).withEndAction { controls.visibility = View.GONE }.start()
            hideKeyboard()
        }
    }

    private fun maybeShowHint() {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (prefs.getBoolean("hint_shown", false)) return
        prefs.edit().putBoolean("hint_shown", true).apply()
        Toast.makeText(this, "Tap with three fingers or press Back for controls", Toast.LENGTH_LONG).show()
    }

    // Stream

    private fun observe() {
        lifecycleScope.launch {
            screen.remoteCodec.collectLatest { codec = it }
        }
        lifecycleScope.launch {
            screen.remoteFrameSize.collectLatest { size ->
                if (size.width > 0 && size.height > 0 && (size.width != contentW || size.height != contentH)) {
                    contentW = size.width
                    contentH = size.height
                    status.visibility = View.GONE
                    resetView()
                }
            }
        }
        lifecycleScope.launch {
            screen.remoteScreenBitmap.collectLatest { bmp -> if (bmp != null && codec != "h264") drawBitmap(bmp) }
        }
        lifecycleScope.launch {
            screen.remoteStreamError.collectLatest { err ->
                if (err != null) {
                    status.visibility = View.VISIBLE
                    status.text = err
                }
            }
        }
        lifecycleScope.launch {
            screen.isViewingRemoteScreen.collectLatest { viewing ->
                if (!viewing && contentW > 0) {
                    status.visibility = View.VISIBLE
                    status.text = connection.peerNotice.value ?: "Session ended"
                    root.postDelayed({ if (!isFinishing) finish() }, 1800)
                }
            }
        }
        lifecycleScope.launch {
            connection.peerNotice.collectLatest { notice ->
                if (notice != null && contentW > 0) Toast.makeText(this@RemoteDesktopActivity, notice, Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        val s = Surface(texture)
        surface = s
        screen.attachRemoteSurface(s)
        resetView()
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = resetView()

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        screen.attachRemoteSurface(null)
        surface?.release()
        surface = null
        return true
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {}

    /** JPEG fallback: paint the frame across the whole buffer; the view transform fits it. */
    private fun drawBitmap(bmp: Bitmap) {
        val canvas = try { video.lockCanvas() } catch (e: Exception) { null } ?: return
        canvas.drawColor(Color.BLACK)
        canvas.drawBitmap(bmp, null, Rect(0, 0, canvas.width, canvas.height), null)
        video.unlockCanvasAndPost(canvas)
    }

    // View transform: content pixels -> screen, scale s, offset (panX, panY)

    private fun resetView() {
        val vw = video.width.toFloat()
        val vh = video.height.toFloat()
        if (vw <= 0 || vh <= 0 || contentW <= 0 || contentH <= 0) return
        baseScale = if (fillMode) max(vw / contentW, vh / contentH) else min(vw / contentW, vh / contentH)
        zoom = 1f
        panX = (vw - contentW * baseScale) / 2f
        panY = (vh - contentH * baseScale) / 2f
        applyTransform()
    }

    private fun scale() = baseScale * zoom

    private fun applyTransform() {
        val vw = video.width.toFloat()
        val vh = video.height.toFloat()
        if (vw <= 0 || vh <= 0 || contentW <= 0) return
        val s = scale()
        val shownW = contentW * s
        val shownH = contentH * s
        panX = if (shownW <= vw) (vw - shownW) / 2f else panX.coerceIn(vw - shownW, 0f)
        panY = if (shownH <= vh) (vh - shownH) / 2f else panY.coerceIn(vh - shownH, 0f)
        video.setTransform(Matrix().apply {
            setScale(shownW / vw, shownH / vh)
            postTranslate(panX, panY)
        })
    }

    private fun zoomBy(factor: Float, fx: Float, fy: Float) {
        val minZoom = 1f
        val newZoom = (zoom * factor).coerceIn(minZoom, 6f)
        val f = newZoom / zoom
        panX = fx - (fx - panX) * f
        panY = fy - (fy - panY) * f
        zoom = newZoom
        applyTransform()
    }

    private fun toNormalized(x: Float, y: Float): Pair<Double, Double>? {
        if (contentW <= 0 || contentH <= 0) return null
        val s = scale()
        val u = (x - panX) / s / contentW
        val v = (y - panY) / s / contentH
        return Pair(u.toDouble().coerceIn(0.0, 1.0), v.toDouble().coerceIn(0.0, 1.0))
    }

    // Touch

    private fun onTouch(ev: MotionEvent) {
        if (ev.isFromSource(InputDevice.SOURCE_MOUSE)) {
            onMouse(ev)
            return
        }
        if (controls.visibility == View.VISIBLE && ev.actionMasked == MotionEvent.ACTION_DOWN) {
            showControls(false)
            mode = Mode.NONE
            return
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mode = Mode.PENDING
                downX = ev.x; downY = ev.y; lastX = ev.x; lastY = ev.y
                downTime = SystemClock.uptimeMillis()
                gestureStart = downTime
                longPressFired = false
                root.postDelayed(dragArm, 280)
                root.postDelayed(longPress, 650)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                cancelTimers()
                if (mode == Mode.DRAG) sendAt("mouse_up", lastX, lastY)
                if (ev.pointerCount >= 3) {
                    mode = Mode.THREE
                } else if (ev.pointerCount == 2) {
                    mode = Mode.TWO
                    twoStartSpan = span(ev)
                    twoLastSpan = twoStartSpan
                    twoLastCx = (ev.getX(0) + ev.getX(1)) / 2f
                    twoLastCy = (ev.getY(0) + ev.getY(1)) / 2f
                    twoMoved = false
                }
            }
            MotionEvent.ACTION_MOVE -> onMove(ev)
            MotionEvent.ACTION_POINTER_UP -> {
                if (mode == Mode.THREE && ev.pointerCount == 3) {
                    showControls(controls.visibility != View.VISIBLE)
                    mode = Mode.NONE
                } else if (mode == Mode.TWO && ev.pointerCount == 2) {
                    if (!twoMoved && SystemClock.uptimeMillis() - gestureStart < 300) {
                        sendAt("click", twoLastCx, twoLastCy, button = 1)
                    }
                    mode = Mode.NONE
                } else if (mode == Mode.ZOOM && ev.pointerCount == 2) {
                    mode = Mode.NONE
                }
            }
            MotionEvent.ACTION_UP -> {
                cancelTimers()
                when (mode) {
                    Mode.PENDING -> if (!longPressFired) tap(ev.x, ev.y)
                    Mode.DRAG -> sendAt("mouse_up", ev.x, ev.y)
                    else -> {}
                }
                mode = Mode.NONE
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelTimers()
                if (mode == Mode.DRAG) sendAt("mouse_up", lastX, lastY)
                mode = Mode.NONE
            }
        }
    }

    private fun onMove(ev: MotionEvent) {
        when (mode) {
            Mode.PENDING -> {
                if (hypot(ev.x - downX, ev.y - downY) < touchSlop) return
                root.removeCallbacks(longPress)
                root.removeCallbacks(dragArm)
                val held = SystemClock.uptimeMillis() - downTime
                mode = if (held >= 280 && !longPressFired) {
                    sendAt("mouse_down", downX, downY)
                    Mode.DRAG
                } else Mode.HOVER
                lastX = ev.x; lastY = ev.y
                sendAt("mouse_move", ev.x, ev.y)
            }
            Mode.HOVER, Mode.DRAG -> {
                lastX = ev.x; lastY = ev.y
                sendAt("mouse_move", ev.x, ev.y)
            }
            Mode.TWO, Mode.ZOOM -> {
                if (ev.pointerCount < 2) return
                val sp = span(ev)
                val cx = (ev.getX(0) + ev.getX(1)) / 2f
                val cy = (ev.getY(0) + ev.getY(1)) / 2f
                val dxC = cx - twoLastCx
                val dyC = cy - twoLastCy
                if (mode == Mode.TWO && abs(sp / twoStartSpan - 1f) > 0.12f) mode = Mode.ZOOM
                if (mode == Mode.ZOOM) {
                    if (twoLastSpan > 0) zoomBy(sp / twoLastSpan, cx, cy)
                    panX += dxC
                    panY += dyC
                    applyTransform()
                } else if (abs(dxC) + abs(dyC) > 0.5f) {
                    twoMoved = true
                    val s = scale()
                    val (nx, ny) = toNormalized(cx, cy) ?: return
                    sendRaw("scroll", nx, ny, dx = (dxC / s).toDouble(), dy = (dyC / s).toDouble())
                }
                if (hypot(dxC, dyC) > touchSlop / 2) twoMoved = true
                twoLastSpan = sp
                twoLastCx = cx
                twoLastCy = cy
            }
            else -> {}
        }
    }

    private fun tap(x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        val second = now - lastTapTime < 320 && hypot(x - lastTapX, y - lastTapY) < touchSlop * 3
        if (second) {
            sendAt("click2", lastTapX, lastTapY)
            lastTapTime = 0L
        } else {
            sendAt("click", x, y)
            lastTapTime = now
            lastTapX = x
            lastTapY = y
        }
    }

    private fun span(ev: MotionEvent) = hypot(ev.getX(0) - ev.getX(1), ev.getY(0) - ev.getY(1))

    private fun cancelTimers() {
        root.removeCallbacks(longPress)
        root.removeCallbacks(dragArm)
    }

    // Hardware mouse (Bluetooth, USB, DeX)

    private fun onMouse(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_BUTTON_PRESS -> {
                val b = mouseButton(ev.actionButton)
                mouseButtonsHeld.add(b)
                sendAt("mouse_down", ev.x, ev.y, button = b)
            }
            MotionEvent.ACTION_BUTTON_RELEASE -> {
                val b = mouseButton(ev.actionButton)
                mouseButtonsHeld.remove(b)
                sendAt("mouse_up", ev.x, ev.y, button = b)
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_HOVER_MOVE -> sendAt("mouse_move", ev.x, ev.y)
        }
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        if (ev.isFromSource(InputDevice.SOURCE_MOUSE) || ev.isFromSource(InputDevice.SOURCE_TOUCHPAD)) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_HOVER_MOVE -> { sendAt("mouse_move", ev.x, ev.y); return true }
                MotionEvent.ACTION_SCROLL -> {
                    val (nx, ny) = toNormalized(ev.x, ev.y) ?: return true
                    sendRaw("scroll", nx, ny, dx = -ev.getAxisValue(MotionEvent.AXIS_HSCROLL) * 40.0, dy = ev.getAxisValue(MotionEvent.AXIS_VSCROLL) * 40.0)
                    return true
                }
            }
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    private fun mouseButton(actionButton: Int) = when (actionButton) {
        MotionEvent.BUTTON_SECONDARY -> 1
        MotionEvent.BUTTON_TERTIARY -> 2
        else -> 0
    }

    // Keyboards

    private fun isSoftKeyboard(event: KeyEvent) = event.deviceId == KeyCharacterMap.VIRTUAL_KEYBOARD ||
        (event.device?.isVirtual == true)

    /** Physical keyboards bypass the hidden text field and go to the Mac key for key. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isSoftKeyboard(event) || event.keyCode == KeyEvent.KEYCODE_BACK || isVolumeKey(event.keyCode)) {
            return super.dispatchKeyEvent(event)
        }
        if (KeyEvent.isModifierKey(event.keyCode)) return true
        var mods = 0
        if (event.isShiftPressed) mods = mods or MOD_SHIFT
        if (event.isAltPressed) mods = mods or MOD_ALT
        val ctrl = event.isCtrlPressed
        val meta = event.isMetaPressed
        if (swapCtrlCmd) {
            if (ctrl) mods = mods or MOD_CMD
            if (meta) mods = mods or MOD_CTRL
        } else {
            if (ctrl) mods = mods or MOD_CTRL
            if (meta) mods = mods or MOD_CMD
        }
        val name = keyName(event) ?: return true
        val printable = name.length == 1 && mods and (MOD_CTRL or MOD_CMD or MOD_ALT) == 0
        when (event.action) {
            KeyEvent.ACTION_DOWN -> if (printable) {
                val ch = event.getUnicodeChar(event.metaState)
                if (ch != 0) sendText(String(Character.toChars(ch)))
            } else {
                send("key_down", 0.0, 0.0, key = name, modifiers = mods)
            }
            KeyEvent.ACTION_UP -> if (!printable) send("key_up", 0.0, 0.0, key = name, modifiers = mods)
        }
        return true
    }

    private fun isVolumeKey(code: Int) = code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_MUTE

    private fun keyName(event: KeyEvent): String? = when (event.keyCode) {
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> "return"
        KeyEvent.KEYCODE_DEL -> "backspace"
        KeyEvent.KEYCODE_FORWARD_DEL -> "delete"
        KeyEvent.KEYCODE_ESCAPE -> "escape"
        KeyEvent.KEYCODE_TAB -> "tab"
        KeyEvent.KEYCODE_SPACE -> "space"
        KeyEvent.KEYCODE_DPAD_LEFT -> "left"
        KeyEvent.KEYCODE_DPAD_RIGHT -> "right"
        KeyEvent.KEYCODE_DPAD_UP -> "up"
        KeyEvent.KEYCODE_DPAD_DOWN -> "down"
        KeyEvent.KEYCODE_MOVE_HOME -> "home"
        KeyEvent.KEYCODE_MOVE_END -> "end"
        KeyEvent.KEYCODE_PAGE_UP -> "pageup"
        KeyEvent.KEYCODE_PAGE_DOWN -> "pagedown"
        in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> "f${event.keyCode - KeyEvent.KEYCODE_F1 + 1}"
        else -> {
            val base = event.getUnicodeChar(0)
            if (base != 0) String(Character.toChars(base)).lowercase() else null
        }
    }

    // Soft keyboard: the hidden field always holds one space so Backspace has something to eat.

    private val softKeyboardWatcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun afterTextChanged(s: Editable?) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
            if (s == null) return
            if (count > 0) {
                val typed = s.subSequence(start, start + count).toString()
                val replaced = before
                repeat(replaced) { sendKey("backspace") }
                if (typed.isNotEmpty()) {
                    if (stickyModifiers != 0 && typed.length == 1) sendCombo(typed.lowercase(), consumeModifiers())
                    else sendText(typed)
                }
            } else if (before > 0) {
                repeat(before) { sendKey("backspace") }
            }
            if (s.length > 40 || s.isEmpty()) resetSoftBuffer()
        }
    }

    private fun resetSoftBuffer() {
        keyInput.removeTextChangedListener(softKeyboardWatcher)
        keyInput.setText(" ")
        keyInput.setSelection(1)
        keyInput.addTextChangedListener(softKeyboardWatcher)
    }

    private fun toggleKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        keyInput.requestFocus()
        imm.showSoftInput(keyInput, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideKeyboard() {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(keyInput.windowToken, 0)
    }

    private fun consumeModifiers(): Int {
        val m = stickyModifiers
        if (m != 0) {
            stickyModifiers = 0
            refreshModifierChips()
        }
        return m
    }

    private fun pastePhoneClipboard() {
        val text = connection.clipboardManager.getCurrentClipText()
        if (text.isNullOrEmpty()) {
            Toast.makeText(this, "Phone clipboard is empty", Toast.LENGTH_SHORT).show()
        } else {
            sendText(text)
        }
    }

    // Sending

    private fun sendAt(type: String, x: Float, y: Float, button: Int = 0) {
        val (nx, ny) = toNormalized(x, y) ?: return
        val mods = if (type == "click" || type == "click2" || type == "mouse_down") consumeModifiers() else 0
        send(type, nx, ny, button = button, modifiers = mods)
    }

    private fun sendRaw(type: String, nx: Double, ny: Double, dx: Double, dy: Double) = send(type, nx, ny, dx = dx, dy = dy)

    private fun sendKey(key: String) = send("key_press", 0.0, 0.0, key = key, modifiers = consumeModifiers())

    private fun sendCombo(key: String, mods: Int) = send("key_press", 0.0, 0.0, key = key, modifiers = mods)

    private fun sendText(text: String) = send("text", 0.0, 0.0, text = text)

    private fun send(type: String, x: Double, y: Double, button: Int = 0, key: String? = null, modifiers: Int = 0,
                     dx: Double = 0.0, dy: Double = 0.0, text: String? = null) {
        if (streamId.isEmpty()) return
        connection.sendMessage(DesktopInputEventMessage(streamId, type, x, y, button, key, modifiers, dx, dy, text))
    }

    override fun onDestroy() {
        cancelTimers()
        screen.attachRemoteSurface(null)
        screen.stopViewingRemoteScreen(notifyPeer = true)
        super.onDestroy()
    }
}
