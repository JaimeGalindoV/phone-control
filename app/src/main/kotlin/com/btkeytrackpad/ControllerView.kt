package com.btkeytrackpad

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import com.btkeytrackpad.core.ControllerSession
import com.btkeytrackpad.core.PadButton
import com.btkeytrackpad.core.PadControl
import com.btkeytrackpad.core.PadLayout
import com.btkeytrackpad.core.PadState
import com.btkeytrackpad.core.TouchEvent
import com.btkeytrackpad.core.TouchPoint
import com.btkeytrackpad.core.TouchType
import kotlin.math.roundToInt

/** The controller screen: one surface with all the controls, and the ordinary buttons drawn above it. No [onMenu], no menu button. */
@SuppressLint("ViewConstructor")
class ControllerView(
    context: Context,
    private val session: ControllerSession,
    onKeyboard: () -> Unit,
    onMenu: ((View) -> Unit)?,
) : ViewGroup(context) {
    private val surface = Surface()
    private val density = resources.displayMetrics.density
    private var pad = PadLayout(640f, 360f)
    private val keyboard = topButton(R.drawable.ic_keyboard, R.string.pad_to_keyboard) { onKeyboard() }
    private val more = topButton(R.drawable.ic_menu, R.string.menu) { onMenu?.invoke(it) }

    /** Names for accessibility services. They lie under the surface and take no touches. */
    private val labels = LABELS.map { (place, name) -> place to View(context).apply { contentDescription = name(context) } }

    init {
        labels.forEach { addView(it.second) }
        addView(surface)
        addView(keyboard)
        addView(more)
        if (onMenu == null) more.visibility = GONE
    }

    private fun topButton(icon: Int, name: Int, onTap: (View) -> Unit) = ImageButton(context).apply {
        setImageResource(icon)
        contentDescription = context.getString(name)
        background = keyBackground(this, R.color.background)
        setOnClickListener(onTap)
    }

    fun show(state: PadState) = surface.show(state)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = (r - l) / density
        val h = (b - t) / density
        if (w <= 0 || h <= 0) return
        if (w != pad.width || h != pad.height || !isLaidOut) {
            pad = PadLayout(w, h)
            session.layout = pad
        }
        place(surface, w / 2, h / 2, w, h)
        for ((c, v) in listOf(PadControl.KEYBOARD to keyboard, PadControl.MORE to more)) {
            place(v, pad.center(c), PadLayout.TOP_BUTTON * pad.k, PadLayout.TOP_BUTTON * pad.k)
        }
        for ((where, v) in labels) place(v, where.center(pad), where.width * pad.k, where.height * pad.k)
        surface.invalidate()
    }

    private fun place(v: View, center: Pair<Float, Float>, w: Float, h: Float) = place(v, center.first, center.second, w, h)

    private fun place(v: View, x: Float, y: Float, w: Float, h: Float) {
        val left = ((x - w / 2) * density).roundToInt()
        val top = ((y - h / 2) * density).roundToInt()
        val width = (w * density).roundToInt()
        val height = (h * density).roundToInt()
        v.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        v.layout(left, top, left + width, top + height)
    }

    private class Place(val width: Float, val height: Float, val center: (PadLayout) -> Pair<Float, Float>)

    /** Draws in dp and turns touches in pixels into [TouchEvent]s in dp. */
    private inner class Surface : View(context) {
        private var state = PadState()
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val letters = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }
        private val shape = Path()
        private val icons = mapOf(
            PadControl.VIEW to R.drawable.ic_pad_view, PadControl.GUIDE to R.drawable.ic_pad_guide, PadControl.MENU to R.drawable.ic_pad_menu,
        ).mapValues { context.getDrawable(it.value)!!.mutate() }
        private val key = context.getColor(R.color.key)
        private val well = context.getColor(R.color.trackpad)
        private val text = context.getColor(R.color.text)
        private val accent = context.getColor(R.color.accent)
        private val onAccent = context.getColor(R.color.on_accent)
        private val faces = listOf(
            PadButton.A to context.getColor(R.color.pad_a), PadButton.B to context.getColor(R.color.pad_b),
            PadButton.X to context.getColor(R.color.pad_x), PadButton.Y to context.getColor(R.color.pad_y),
        )

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        fun show(s: PadState) {
            state = s
            invalidate()
        }

        @SuppressLint("ClickableViewAccessibility") // not a button: playing needs touch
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
            if (type == TouchType.DOWN) requestUnbufferedDispatch(e) // moves at once, not at the next frame
            for (h in 0 until e.historySize) {
                val points = List(e.pointerCount) { TouchPoint(e.getPointerId(it), e.getHistoricalX(it, h) / density, e.getHistoricalY(it, h) / density) }
                session.onTouch(TouchEvent(TouchType.MOVE, e.getHistoricalEventTime(h), points, -1))
            }
            val points = List(e.pointerCount) { TouchPoint(e.getPointerId(it), e.getX(it) / density, e.getY(it) / density) }
            session.onTouch(TouchEvent(type, e.eventTime, points, e.getPointerId(e.actionIndex)))
            return true
        }

        override fun onDraw(canvas: Canvas) {
            canvas.save()
            canvas.scale(density, density)
            shoulder(canvas, PadControl.LT, "LT", state.lt)
            shoulder(canvas, PadControl.LB, "LB", state.has(PadButton.LB))
            shoulder(canvas, PadControl.RB, "RB", state.has(PadButton.RB))
            shoulder(canvas, PadControl.RT, "RT", state.rt)
            icon(canvas, PadControl.VIEW, state.has(PadButton.VIEW))
            icon(canvas, PadControl.GUIDE, state.has(PadButton.GUIDE))
            icon(canvas, PadControl.MENU, state.has(PadButton.MENU))
            stick(canvas, PadControl.LEFT_STICK, state.lx, state.ly, state.has(PadButton.L3))
            stick(canvas, PadControl.RIGHT_STICK, state.rx, state.ry, state.has(PadButton.R3))
            round(canvas, pad.center(PadControl.L3), PadLayout.SMALL_RADIUS, "L3", state.has(PadButton.L3), text)
            round(canvas, pad.center(PadControl.R3), PadLayout.SMALL_RADIUS, "R3", state.has(PadButton.R3), text)
            for ((b, color) in faces) round(canvas, pad.faceCenter(b), PadLayout.FACE_RADIUS, b.name, state.has(b), color)
            directions(canvas)
            canvas.restore()
        }

        private fun shoulder(canvas: Canvas, c: PadControl, name: String, on: Boolean) {
            val (x, y) = pad.center(c)
            val w = PadLayout.SHOULDER_WIDTH / 2 * pad.k
            val h = PadLayout.SHOULDER_HEIGHT / 2 * pad.k
            fill.color = if (on) accent else key
            canvas.drawRoundRect(x - w, y - h, x + w, y + h, 12 * pad.k, 12 * pad.k, fill)
            letter(canvas, name, x, y, 17f, if (on) onAccent else text)
        }

        private fun round(canvas: Canvas, at: Pair<Float, Float>, radius: Float, name: String, on: Boolean, color: Int) {
            fill.color = if (on) accent else key
            canvas.drawCircle(at.first, at.second, radius * pad.k, fill)
            letter(canvas, name, at.first, at.second, if (name.length == 1) 24f else 15f, if (on) onAccent else color)
        }

        private fun letter(canvas: Canvas, s: String, x: Float, y: Float, size: Float, color: Int) {
            letters.textSize = size * pad.k
            letters.color = color
            canvas.drawText(s, x, y - (letters.ascent() + letters.descent()) / 2, letters)
        }

        private fun icon(canvas: Canvas, c: PadControl, on: Boolean) {
            val (x, y) = pad.center(c)
            fill.color = if (on) accent else key
            canvas.drawCircle(x, y, PadLayout.SMALL_RADIUS * pad.k, fill)
            val d: Drawable = icons.getValue(c)
            val r = 11 * pad.k
            // Bounds are whole numbers, so draw it in pixels.
            canvas.save()
            canvas.scale(1 / density, 1 / density)
            d.setTint(if (on) onAccent else text)
            d.setBounds(((x - r) * density).roundToInt(), ((y - r) * density).roundToInt(), ((x + r) * density).roundToInt(), ((y + r) * density).roundToInt())
            d.draw(canvas)
            canvas.restore()
        }

        private fun stick(canvas: Canvas, c: PadControl, tiltX: Int, tiltY: Int, clicked: Boolean) {
            val (x, y) = pad.center(c)
            fill.color = well
            canvas.drawCircle(x, y, PadLayout.STICK_RADIUS * pad.k, fill)
            val travel = (PadLayout.STICK_RADIUS - KNOB) * pad.k / PadState.MAX_AXIS
            fill.color = if (clicked || tiltX != 0 || tiltY != 0) accent else context.getColor(R.color.dot_off)
            canvas.drawCircle(x + tiltX * travel, y + tiltY * travel, KNOB * pad.k, fill)
        }

        /** Four arms; a diagonal lights up two. */
        private fun directions(canvas: Canvas) {
            val (x, y) = pad.center(PadControl.DPAD)
            fill.color = well
            canvas.drawCircle(x, y, PadLayout.DPAD_RADIUS * pad.k, fill)
            canvas.save()
            canvas.translate(x, y)
            canvas.scale(pad.k, pad.k)
            for (arm in 0..3) {
                val main = arm * 2 + 1
                val on = state.hat != 0 && (state.hat == main || state.hat == main + 1 || state.hat == (main + 6) % 8 + 1)
                fill.color = if (on) accent else key
                canvas.drawRoundRect(-17f, -54f, 17f, -18f, 6f, 6f, fill)
                shape.rewind()
                shape.moveTo(0f, -46f)
                shape.lineTo(8f, -34f)
                shape.lineTo(-8f, -34f)
                shape.close()
                fill.color = if (on) onAccent else text
                canvas.drawPath(shape, fill)
                canvas.rotate(90f)
            }
            canvas.restore()
        }
    }

    private companion object {
        const val KNOB = 30f

        private fun at(c: PadControl, w: Float, h: Float = w) = Place(w, h) { it.center(c) }
        private fun face(b: PadButton) = Place(2 * PadLayout.FACE_RADIUS, 2 * PadLayout.FACE_RADIUS) { it.faceCenter(b) }
        private fun name(id: Int): (Context) -> String = { it.getString(id) }

        val LABELS: List<Pair<Place, (Context) -> String>> = listOf(
            at(PadControl.LT, PadLayout.SHOULDER_WIDTH, PadLayout.SHOULDER_HEIGHT) to name(R.string.pad_lt),
            at(PadControl.LB, PadLayout.SHOULDER_WIDTH, PadLayout.SHOULDER_HEIGHT) to name(R.string.pad_lb),
            at(PadControl.RB, PadLayout.SHOULDER_WIDTH, PadLayout.SHOULDER_HEIGHT) to name(R.string.pad_rb),
            at(PadControl.RT, PadLayout.SHOULDER_WIDTH, PadLayout.SHOULDER_HEIGHT) to name(R.string.pad_rt),
            at(PadControl.VIEW, 2 * PadLayout.SMALL_TOUCH) to name(R.string.pad_view),
            at(PadControl.GUIDE, 2 * PadLayout.SMALL_TOUCH) to name(R.string.pad_guide),
            at(PadControl.MENU, 2 * PadLayout.SMALL_TOUCH) to name(R.string.pad_menu),
            at(PadControl.LEFT_STICK, 2 * PadLayout.STICK_RADIUS) to name(R.string.pad_left_stick),
            at(PadControl.RIGHT_STICK, 2 * PadLayout.STICK_RADIUS) to name(R.string.pad_right_stick),
            at(PadControl.L3, 2 * PadLayout.SMALL_TOUCH) to name(R.string.pad_l3),
            at(PadControl.R3, 2 * PadLayout.SMALL_TOUCH) to name(R.string.pad_r3),
            at(PadControl.DPAD, 2 * PadLayout.DPAD_RADIUS) to name(R.string.pad_dpad),
        ) + listOf(PadButton.A, PadButton.B, PadButton.X, PadButton.Y).map { b -> face(b) to { _: Context -> b.name } }
    }
}
