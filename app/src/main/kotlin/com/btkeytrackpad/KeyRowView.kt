package com.btkeytrackpad

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import com.btkeytrackpad.core.InputSession
import com.btkeytrackpad.core.Key
import com.btkeytrackpad.core.LatchState
import com.btkeytrackpad.core.Mod

fun View.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

fun keyBackground(view: View, color: Int): RippleDrawable {
    val shape = GradientDrawable().apply {
        setColor(view.context.getColor(color))
        cornerRadius = view.dp(8).toFloat()
    }
    return RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), shape, null)
}

fun keyboardButton(context: Context, onTap: () -> Unit) = ImageButton(context).apply {
    setImageResource(R.drawable.ic_keyboard)
    contentDescription = context.getString(R.string.show_keyboard)
    background = keyBackground(this, R.color.key)
    setOnClickListener { onTap() }
}

fun ImageButton.describe(keyboardVisible: Boolean) {
    contentDescription = context.getString(if (keyboardVisible) R.string.hide_keyboard else R.string.show_keyboard)
}

/** The keys a phone keyboard does not have. */
@SuppressLint("ViewConstructor")
class KeyRowView(context: Context, private val session: InputSession, onKeyboard: () -> Unit) : LinearLayout(context) {
    private val modifiers = ArrayList<Pair<Int, KeyButton>>()
    private val strip = LinearLayout(context)
    private val keyboard = keyboardButton(context, onKeyboard)

    init {
        orientation = HORIZONTAL
        addView(keyboard, LayoutParams(dp(56), LayoutParams.MATCH_PARENT).apply { marginEnd = dp(4) })
        addView(
            HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                addView(strip)
            },
            LayoutParams(0, LayoutParams.MATCH_PARENT, 1f),
        )
        modifier(R.string.key_ctrl, Mod.CTRL)
        modifier(R.string.key_alt, Mod.ALT)
        modifier(R.string.key_win, Mod.WIN)
        key(R.string.key_esc, Key.ESC)
        key(R.string.key_tab, Key.TAB)
        modifier(R.string.key_shift, Mod.SHIFT)
        key(R.string.arrow_left, Key.LEFT, "←", repeats = true)
        key(R.string.arrow_down, Key.DOWN, "↓", repeats = true)
        key(R.string.arrow_up, Key.UP, "↑", repeats = true)
        key(R.string.arrow_right, Key.RIGHT, "→", repeats = true)
        key(R.string.forward_delete, Key.DELETE, context.getString(R.string.key_del), repeats = true)
        update()
    }

    private fun key(name: Int, usage: Int, symbol: String? = null, repeats: Boolean = false) {
        val hold = { again: Boolean -> session.specialKey(usage, repeat = again) }
        add(KeyButton(context, { session.specialKey(usage) }, if (repeats) hold else null, repeats), name, symbol)
    }

    private fun modifier(name: Int, mod: Int) {
        val b = KeyButton(context, { session.tapModifier(mod) }, { session.lockModifier(mod) }, repeats = false)
        add(b, name, null)
        modifiers.add(mod to b)
    }

    private fun add(b: KeyButton, name: Int, symbol: String?) {
        b.text = symbol ?: context.getString(name)
        b.contentDescription = context.getString(name)
        strip.addView(b, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT).apply { marginEnd = dp(4) })
    }

    fun setKeyboardVisible(visible: Boolean) = keyboard.describe(visible)

    /** Shows which modifiers are on. */
    fun update() {
        for ((mod, b) in modifiers) {
            val state = session.modifier(mod)
            val on = state != LatchState.OFF
            b.background = keyBackground(b, if (on) R.color.accent else R.color.key)
            b.setTextColor(context.getColor(if (on) R.color.on_accent else R.color.text))
            b.paintFlags = if (state == LatchState.LOCKED) b.paintFlags or Paint.UNDERLINE_TEXT_FLAG else b.paintFlags and Paint.UNDERLINE_TEXT_FLAG.inv()
            val spoken = context.getString(
                when (state) {
                    LatchState.OFF -> R.string.state_off
                    LatchState.ONCE -> R.string.state_once
                    LatchState.LOCKED -> R.string.state_locked
                },
            )
            if (Build.VERSION.SDK_INT >= 30) b.stateDescription = spoken else b.contentDescription = "${b.text}, $spoken"
        }
    }

    /** A tap acts on release, so that swiping the strip presses nothing; holding acts after 400 ms. */
    private class KeyButton(context: Context, private val onTap: () -> Unit, /** Told whether it is a repetition. */ private val onHold: ((Boolean) -> Unit)?, private val repeats: Boolean) :
        TextView(context) {
        private var held = false
        private val hold = object : Runnable {
            override fun run() {
                onHold?.invoke(held)
                held = true
                if (repeats) postDelayed(this, REPEAT_MS)
            }
        }

        init {
            gravity = Gravity.CENTER
            minWidth = dp(48)
            setPadding(dp(12), 0, dp(12), 0)
            textSize = 15f
            setTextColor(context.getColor(R.color.text))
            background = keyBackground(this, R.color.key)
            isClickable = true
            isLongClickable = onHold != null && !repeats
        }

        @SuppressLint("ClickableViewAccessibility") // ends in performClick
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    held = false
                    isPressed = true
                    if (onHold != null) postDelayed(hold, HOLD_MS)
                }
                MotionEvent.ACTION_UP -> {
                    stop()
                    if (!held && e.x >= 0 && e.x < width && e.y >= 0 && e.y < height) performClick()
                }
                MotionEvent.ACTION_CANCEL -> stop()
            }
            return true
        }

        private fun stop() {
            isPressed = false
            removeCallbacks(hold)
        }

        override fun performClick(): Boolean {
            super.performClick()
            onTap()
            return true
        }

        override fun performLongClick(): Boolean {
            onHold?.invoke(false)
            return onHold != null
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            stop()
        }
    }

    private companion object {
        const val HOLD_MS = 400L
        const val REPEAT_MS = 50L
    }
}
