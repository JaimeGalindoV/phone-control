package com.btkeytrackpad

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.widget.LinearLayout

/**
 * Status bar, trackpad and key row, or the setup panel in place of the last two. When the phone's keyboard leaves the
 * trackpad too low, the status bar goes first and then the key row; a spare keyboard button stays on the trackpad.
 */
@SuppressLint("ViewConstructor")
class ScreenLayout(
    context: Context,
    private val status: View,
    private val pad: View,
    private val keyRow: View,
    private val panel: View,
    private val spareButton: View,
) : LinearLayout(context) {
    private var connected = false

    init {
        orientation = VERTICAL
        setBackgroundColor(context.getColor(R.color.background))
        addView(status, LayoutParams(LayoutParams.MATCH_PARENT, dp(48)))
        addView(pad, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
        addView(keyRow, LayoutParams(LayoutParams.MATCH_PARENT, dp(48)).apply { setMargins(dp(4), 0, dp(4), 0) })
        addView(panel, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        setConnected(false)
    }

    fun setConnected(value: Boolean) {
        connected = value
        show(pad, value) // at once, not at the next layout: a hidden text field cannot take the focus
        show(panel, !value)
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val free = MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom - dp(8)
        val showRow = connected && free >= dp(MIN_PAD + BAR)
        show(status, !connected || free >= dp(MIN_PAD + 2 * BAR))
        show(keyRow, showRow)
        show(spareButton, connected && !showRow)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun show(v: View, visible: Boolean) {
        val wanted = if (visible) VISIBLE else GONE
        if (v.visibility != wanted) v.visibility = wanted
    }

    private companion object {
        const val MIN_PAD = 96
        const val BAR = 48
    }
}
