package com.btkeytrackpad

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.view.View
import android.widget.LinearLayout

/**
 * Status bar, trackpad and key row, or the setup panel in place of the last two. When the phone's keyboard leaves the
 * trackpad too low, the status bar goes first and then the key row; a spare keyboard button stays on the trackpad.
 * The controller takes the whole screen.
 */
@SuppressLint("ViewConstructor")
class ScreenLayout(
    context: Context,
    private val status: View,
    private val pad: View,
    private val keyRow: View,
    private val panel: View,
    private val spareButton: View,
    private val controller: View,
) : LinearLayout(context) {
    enum class Content { PANEL, TRACKPAD, CONTROLLER }

    private var content = Content.PANEL

    init {
        orientation = VERTICAL
        setBackgroundColor(context.getColor(R.color.background))
        addView(status, LayoutParams(LayoutParams.MATCH_PARENT, dp(48)))
        addView(pad, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
        addView(keyRow, LayoutParams(LayoutParams.MATCH_PARENT, dp(48)).apply { setMargins(dp(4), 0, dp(4), 0) })
        addView(panel, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(controller, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        show(Content.PANEL)
    }

    fun show(value: Content) {
        content = value
        show(pad, value == Content.TRACKPAD) // at once, not at the next layout: a hidden text field cannot take the focus
        show(panel, value == Content.PANEL)
        show(controller, value == Content.CONTROLLER)
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val free = MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom - dp(8)
        val typing = content == Content.TRACKPAD
        val showRow = typing && free >= dp(MIN_PAD + BAR)
        show(status, content == Content.PANEL || typing && free >= dp(MIN_PAD + 2 * BAR))
        show(keyRow, showRow)
        show(spareButton, typing && !showRow)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (Build.VERSION.SDK_INT < 29) return
        // Thumbs rest on both sides, also over the margin that a camera cutout leaves.
        systemGestureExclusionRects = if (content != Content.CONTROLLER) emptyList() else dp(EDGE).let {
            listOf(Rect(0, 0, it + paddingLeft, height), Rect(width - it - paddingRight, 0, width, height))
        }
    }

    private fun show(v: View, visible: Boolean) {
        val wanted = if (visible) VISIBLE else GONE
        if (v.visibility != wanted) v.visibility = wanted
    }

    private companion object {
        const val MIN_PAD = 96
        const val BAR = 48
        const val EDGE = 40
    }
}
