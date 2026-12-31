package com.btkeytrackpad

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import android.text.Html
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.btkeytrackpad.core.ConnEvent
import com.btkeytrackpad.core.ConnState
import com.btkeytrackpad.core.Notice
import com.btkeytrackpad.core.Phase

/** Everything shown while there is no laptop connected: a title, some text and what to do next. */
@SuppressLint("ViewConstructor")
class SetupPanelView(context: Context, private val send: (ConnEvent) -> Unit) : ScrollView(context) {
    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(24), dp(16), dp(24), dp(16))
    }
    private var visibleUntil = 0L
    private var countdown: TextView? = null
    private val everySecond = object : Runnable {
        override fun run() {
            val view = countdown ?: return
            val s = ((visibleUntil - SystemClock.elapsedRealtime()) / 1000).coerceAtLeast(0)
            view.text = context.getString(R.string.waiting_time, "%d:%02d".format(s / 60, s % 60))
            postDelayed(this, 1000)
        }
    }

    init {
        isFillViewport = true
        addView(column)
    }

    fun show(s: ConnState, phoneName: String, visibleUntil: Long) {
        this.visibleUntil = visibleUntil
        clear()
        val laptop = (s.target ?: s.remembered)?.name.orEmpty()
        when (s.phase) {
            Phase.SETUP -> setup(s)
            Phase.NEED_PERMISSION -> {
                text(R.string.permission)
                button(if (s.permissionBlocked) R.string.permission_settings else R.string.permission_allow, ConnEvent.RetryTapped)
                if (s.pairingWanted) link(context.getString(R.string.cancel), ConnEvent.CancelTapped)
            }
            Phase.BT_OFF -> {
                text(R.string.bt_off)
                button(R.string.bt_turn_on, ConnEvent.RetryTapped)
            }
            Phase.STARTING -> {
                text(R.string.starting)
                if (s.pairingWanted) link(context.getString(R.string.cancel), ConnEvent.CancelTapped)
            }
            Phase.WAITING_LAPTOP -> waiting(phoneName)
            Phase.CONNECTING -> text(R.string.connecting, laptop)
            Phase.UNREACHABLE -> {
                text(R.string.unreachable, laptop)
                small(R.string.unreachable_2)
                button(R.string.try_again, ConnEvent.RetryTapped)
                link(context.getString(R.string.pair_again), ConnEvent.PairAgainTapped)
            }
            Phase.BUSY -> {
                text(R.string.busy)
                button(R.string.retry, ConnEvent.RetryTapped)
            }
            Phase.UNSUPPORTED -> {
                text(R.string.unsupported)
                button(R.string.retry, ConnEvent.RetryTapped)
            }
            Phase.CONNECTED -> Unit
        }
    }

    /** This laptop paired before the app had a controller. */
    fun showControllerStep(laptop: String, onDone: () -> Unit) {
        clear()
        title(R.string.pad_step_title)
        text(R.string.pad_step_1, laptop)
        text(R.string.pad_step_2)
        button(R.string.pair_again, ConnEvent.PairAgainTapped)
        link(context.getString(R.string.pad_step_done), onDone)
    }

    private fun clear() {
        removeCallbacks(everySecond)
        countdown = null
        column.removeAllViews()
    }

    private fun setup(s: ConnState) {
        title(R.string.setup_title)
        if (s.notice == Notice.REMOVED) text(R.string.removed, s.noticeName.orEmpty())
        text(R.string.setup_body)
        val paired = (listOfNotNull(s.removeFirstName) + s.bondedComputers.map { it.name }).distinct()
        if (paired.isNotEmpty()) text(R.string.already_paired, paired.joinToString(", "))
        button(R.string.setup_button, ConnEvent.ConnectTapped)
        for (host in s.bondedComputers) link(context.getString(R.string.try_button, host.name), ConnEvent.TryHostTapped(host))
    }

    private fun waiting(phoneName: String) {
        title(R.string.waiting_title)
        for (step in listOf(R.string.waiting_1, R.string.waiting_2, R.string.waiting_3)) {
            line("", 17f, R.color.text).apply {
                text = Html.fromHtml(context.getString(step, TextUtils.htmlEncode(phoneName)), Html.FROM_HTML_MODE_LEGACY)
                gravity = Gravity.START
                layoutParams.width = LinearLayout.LayoutParams.MATCH_PARENT
            }
        }
        small(R.string.waiting_help)
        countdown = small(R.string.waiting_time, "")
        everySecond.run()
        link(context.getString(R.string.cancel), ConnEvent.CancelTapped)
    }

    private fun title(id: Int) = line(context.getString(id), 24f, R.color.text)
    private fun text(id: Int, vararg args: Any) = line(context.getString(id, *args), 17f, R.color.text)
    private fun small(id: Int, vararg args: Any) = line(context.getString(id, *args), 14f, R.color.text_dim)

    private fun line(s: String, size: Float, color: Int) = TextView(context).apply {
        text = s
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(context.getColor(color))
        column.addView(this, params())
    }

    private fun button(id: Int, event: ConnEvent) = Button(context).apply {
        text = context.getString(id)
        isAllCaps = false
        textSize = 17f
        minHeight = dp(56)
        setPadding(dp(24), 0, dp(24), 0)
        setTextColor(context.getColor(R.color.on_accent))
        background = keyBackground(this, R.color.accent)
        stateListAnimator = null
        setOnClickListener { send(event) }
        column.addView(this, params())
    }

    private fun link(label: String, event: ConnEvent) = link(label) { send(event) }

    private fun link(label: String, onTap: () -> Unit) = TextView(context).apply {
        text = label
        textSize = 16f
        gravity = Gravity.CENTER
        minHeight = dp(48)
        setPadding(dp(16), 0, dp(16), 0)
        setTextColor(context.getColor(R.color.accent))
        background = keyBackground(this, R.color.background)
        accessibilityDelegate = ButtonRole
        setOnClickListener { onTap() }
        column.addView(this, params())
    }

    private fun params() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        .apply { topMargin = dp(12) }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(everySecond)
    }

    /** Announced as a button by TalkBack. */
    private object ButtonRole : AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: android.view.View, info: android.view.accessibility.AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = Button::class.java.name
        }
    }
}
