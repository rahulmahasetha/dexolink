package com.macdroid.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.graphics.PointF
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import com.macdroid.networking.DesktopInputEventMessage
import kotlin.math.hypot

/**
 * Plays mouse and keyboard input from the Mac viewer onto this phone while it shares its
 * screen. Clicks become taps, drags become swipes, Esc/right-click is Back, and typed text
 * goes straight into the focused field. Needs the Full edition's accessibility service.
 */
object RemoteInputInjector {
    private val main = Handler(Looper.getMainLooper())
    private val path = mutableListOf<PointF>()
    private var downAt = 0L
    private var scrollAnchor: PointF? = null
    private var pendingDx = 0.0
    private var pendingDy = 0.0

    fun handle(context: Context, msg: DesktopInputEventMessage): Boolean {
        val service = DexoLinkAccessibilityService.instance ?: return false
        main.post { apply(context, service, msg) }
        return true
    }

    private fun apply(context: Context, service: DexoLinkAccessibilityService, msg: DesktopInputEventMessage) {
        val (w, h) = displaySize(context)
        val p = PointF((msg.x * w).toFloat().coerceIn(0f, w - 1f), (msg.y * h).toFloat().coerceIn(0f, h - 1f))
        when (msg.eventType) {
            "mouse_down" -> {
                path.clear()
                path.add(p)
                downAt = SystemClock.uptimeMillis()
            }
            "mouse_move" -> if (path.isNotEmpty()) {
                val last = path.last()
                if (hypot(p.x - last.x, p.y - last.y) > 4f) path.add(p)
            }
            "mouse_up" -> {
                if (path.isEmpty()) return
                path.add(p)
                val held = (SystemClock.uptimeMillis() - downAt).coerceIn(40L, 4000L)
                val first = path.first()
                val moved = hypot(p.x - first.x, p.y - first.y)
                if (moved < 12f) {
                    service.dispatch(stroke(listOf(first), if (held > 450) 650L else 40L))
                } else {
                    service.dispatch(stroke(path.toList(), held.coerceAtLeast(120L)))
                }
                path.clear()
            }
            "click" -> service.dispatch(stroke(listOf(p), if (msg.button == 1) 650L else 40L))
            "double_click" -> {
                service.dispatch(stroke(listOf(p), 40L))
                main.postDelayed({ service.dispatch(stroke(listOf(p), 40L)) }, 110L)
            }
            "scroll" -> queueScroll(service, p, msg.dx, msg.dy, w, h)
            "key_press" -> pressKey(service, msg.key ?: return)
            "text", "write" -> (msg.text ?: msg.key)?.let { service.editFocused { current, start, end -> splice(current, start, end, it) } }
        }
    }

    /** Trackpad deltas arrive many times a second; batch them into one swipe every ~60 ms. */
    private fun queueScroll(service: DexoLinkAccessibilityService, at: PointF, dx: Double, dy: Double, w: Int, h: Int) {
        val firstInBatch = scrollAnchor == null
        if (firstInBatch) scrollAnchor = at
        pendingDx += dx
        pendingDy += dy
        if (!firstInBatch) return
        main.postDelayed({
            val start = scrollAnchor ?: return@postDelayed
            val end = PointF(
                (start.x + pendingDx * 2.5).toFloat().coerceIn(1f, w - 2f),
                (start.y + pendingDy * 2.5).toFloat().coerceIn(1f, h - 2f)
            )
            scrollAnchor = null
            pendingDx = 0.0
            pendingDy = 0.0
            if (hypot(end.x - start.x, end.y - start.y) > 3f) service.dispatch(stroke(listOf(start, end), 90L))
        }, 60L)
    }

    private fun pressKey(service: DexoLinkAccessibilityService, key: String) {
        when (key.lowercase()) {
            "back", "escape", "esc" -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            "home" -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            "recents" -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
            "return", "enter" -> if (!service.pressImeEnter()) {
                service.editFocused { current, start, end -> splice(current, start, end, "\n") }
            }
            "backspace" -> service.editFocused { current, start, end ->
                if (start != end) splice(current, start, end, "")
                else if (start > 0) Pair(current.removeRange(start - 1, start), start - 1)
                else null
            }
            "delete" -> service.editFocused { current, start, end ->
                if (start != end) splice(current, start, end, "")
                else if (start < current.length) Pair(current.removeRange(start, start + 1), start)
                else null
            }
            "space" -> service.editFocused { current, start, end -> splice(current, start, end, " ") }
            "tab" -> service.editFocused { current, start, end -> splice(current, start, end, "\t") }
        }
    }

    private fun splice(current: String, start: Int, end: Int, insert: String): Pair<String, Int> {
        val s = start.coerceIn(0, current.length)
        val e = end.coerceIn(s, current.length)
        return Pair(current.substring(0, s) + insert + current.substring(e), s + insert.length)
    }

    private fun stroke(points: List<PointF>, durationMs: Long): GestureDescription {
        val p = Path()
        p.moveTo(points.first().x, points.first().y)
        if (points.size == 1) p.lineTo(points.first().x + 0.5f, points.first().y + 0.5f)
        for (pt in points.drop(1)) p.lineTo(pt.x, pt.y)
        return GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0, durationMs.coerceAtMost(GestureDescription.getMaxGestureDuration())))
            .build()
    }

    private fun displaySize(context: Context): Pair<Int, Int> {
        val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        display.getRealMetrics(metrics)
        return Pair(metrics.widthPixels, metrics.heightPixels)
    }
}

internal fun DexoLinkAccessibilityService.dispatch(gesture: GestureDescription) {
    dispatchGesture(gesture, null, null)
}

/** Edits the focused text field. The block gets (text, selectionStart, selectionEnd). */
internal fun DexoLinkAccessibilityService.editFocused(block: (String, Int, Int) -> Pair<String, Int>?) {
    val node = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return
    if (!node.isEditable) return
    val showingHint = Build.VERSION.SDK_INT >= 26 && node.isShowingHintText
    val current = if (showingHint) "" else node.text?.toString() ?: ""
    val start = node.textSelectionStart.takeIf { it >= 0 } ?: current.length
    val end = node.textSelectionEnd.takeIf { it >= 0 } ?: start
    val (text, cursor) = block(current, minOf(start, end), maxOf(start, end)) ?: return
    node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
    })
    node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursor)
        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursor)
    })
}

internal fun DexoLinkAccessibilityService.pressImeEnter(): Boolean {
    if (Build.VERSION.SDK_INT < 30) return false
    val node = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
    return node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
}
