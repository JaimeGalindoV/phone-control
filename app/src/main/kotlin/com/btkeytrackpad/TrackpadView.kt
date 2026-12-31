package com.btkeytrackpad

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import com.btkeytrackpad.core.InputSession
import com.btkeytrackpad.core.TouchEvent
import com.btkeytrackpad.core.TouchPoint
import com.btkeytrackpad.core.TouchType

/** The trackpad surface: turns touches in pixels into [TouchEvent]s in dp. */
@SuppressLint("ViewConstructor")
class TrackpadView(context: Context) : View(context) {
    lateinit var session: InputSession
    var onUsed: () -> Unit = {}

    private val density get() = resources.displayMetrics.density
    private val timeout = Runnable {
        session.onTimeout(android.os.SystemClock.uptimeMillis())
        schedule()
    }

    init {
        background = GradientDrawable().apply {
            setColor(context.getColor(R.color.trackpad))
            cornerRadius = 16 * density
        }
        contentDescription = context.getString(R.string.trackpad)
        isClickable = true
    }

    @SuppressLint("ClickableViewAccessibility") // clicks for accessibility services are the custom actions below
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val type = when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> TouchType.DOWN
            MotionEvent.ACTION_POINTER_DOWN -> TouchType.POINTER_DOWN
            MotionEvent.ACTION_MOVE -> TouchType.MOVE
            MotionEvent.ACTION_POINTER_UP -> TouchType.POINTER_UP
            MotionEvent.ACTION_UP -> TouchType.UP
            MotionEvent.ACTION_CANCEL -> TouchType.CANCEL
            else -> return false
        }
        val d = density
        var used = false
        for (h in 0 until e.historySize) { // samples joined into this event; keeps fast moves smooth
            val points = List(e.pointerCount) { TouchPoint(e.getPointerId(it), e.getHistoricalX(it, h) / d, e.getHistoricalY(it, h) / d) }
            used = session.onTouch(TouchEvent(TouchType.MOVE, e.getHistoricalEventTime(h), points, -1)) || used
        }
        val points = List(e.pointerCount) { TouchPoint(e.getPointerId(it), e.getX(it) / d, e.getY(it) / d) }
        used = session.onTouch(TouchEvent(type, e.eventTime, points, e.getPointerId(e.actionIndex))) || used
        schedule()
        if (used) onUsed()
        return true
    }

    private fun schedule() {
        removeCallbacks(timeout)
        val at = session.deadline() ?: return
        postDelayed(timeout, (at - android.os.SystemClock.uptimeMillis()).coerceAtLeast(0))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (Build.VERSION.SDK_INT < 29) return
        // Android honours 200 dp per edge, so protect the middle of each side from the Back gesture.
        val tall = (200 * density).toInt().coerceAtMost(height)
        val wide = (40 * density).toInt()
        val top = (height - tall) / 2
        systemGestureExclusionRects = listOf(Rect(0, top, wide, top + tall), Rect(width - wide, top, width, top + tall))
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.action_left_click, context.getString(R.string.left_click)))
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.action_right_click, context.getString(R.string.right_click)))
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        when (action) {
            R.id.action_left_click, AccessibilityNodeInfo.ACTION_CLICK -> session.click(1)
            R.id.action_right_click -> session.click(2)
            else -> return super.performAccessibilityAction(action, arguments)
        }
        return true
    }
}
