package com.btkeytrackpad.core

import kotlin.math.abs
import kotlin.math.hypot

enum class TouchType { DOWN, POINTER_DOWN, MOVE, POINTER_UP, UP, CANCEL }

/** Position in dp. */
data class TouchPoint(val id: Int, val x: Float, val y: Float)

/** On *_UP, [points] still contains the lifted finger. */
data class TouchEvent(val type: TouchType, val timeMs: Long, val points: List<TouchPoint>, val actionId: Int)

sealed interface PointerAction {
    /** Finger travel in dp. */
    data class Move(val dx: Float, val dy: Float, val dtMs: Long) : PointerAction

    /** Whole wheel steps. */
    data class Scroll(val wheel: Int, val pan: Int) : PointerAction
    data class ButtonDown(val button: Int) : PointerAction
    data class ButtonUp(val button: Int) : PointerAction
}

data class GestureConfig(
    val tapMaxMs: Long = 200,
    val tapSlop: Float = 6f,
    val lateSlop: Float = 1.5f,
    val dragWindowMs: Long = 180,
    val twoTapMaxMs: Long = 300,
    val twoSlop: Float = 8f,
    val vNotch: Float = 20f,
    val hNotch: Float = 30f,
)

/** Touches to pointer actions (DESIGN.md 6). */
class GestureRecognizer(private val config: GestureConfig = GestureConfig()) {
    var naturalScroll: Boolean = true

    private enum class State {
        IDLE,

        /** One finger down, still within the slop. */
        PRESSED,

        /** One finger moving the pointer. */
        MOVING,

        /** A tap was sent with the button still down; a new touch can turn it into a drag. */
        TAP_WINDOW,

        /** Two fingers down. */
        TWO,

        /** One of two fingers lifted. */
        ONE_OF_TWO,

        /** Ignoring everything until all fingers are up. */
        IGNORE,
    }

    private enum class Axis { VERTICAL, HORIZONTAL }

    private var state = State.IDLE
    private var leftHeld = false
    private var windowEnd = 0L

    private var downTime = 0L
    private var starts = HashMap<Int, TouchPoint>()
    private var last = TouchPoint(-1, 0f, 0f)
    private var lastTime = 0L

    private var tapPossible = false
    private var axis: Axis? = null
    private var baseX = 0f
    private var baseY = 0f
    private var carry = 0f
    private var emitted = 0

    /** When to call [onTimeout]; null = no need. */
    fun deadline(): Long? = if (state == State.TAP_WINDOW) windowEnd else null

    fun onTimeout(nowMs: Long): List<PointerAction> {
        if (state != State.TAP_WINDOW || nowMs < windowEnd) return emptyList()
        state = State.IDLE
        return release()
    }

    /** Ends the wait after a tap early, so that a key typed right after it arrives with the button up. */
    fun endTapWindow(): List<PointerAction> = onTimeout(windowEnd)

    /** Forgets the touch in progress; what is left of it is ignored. */
    fun reset() {
        state = State.IDLE
        leftHeld = false
    }

    fun onTouch(e: TouchEvent): List<PointerAction> {
        val out = ArrayList<PointerAction>()
        if (state == State.TAP_WINDOW && e.timeMs >= windowEnd) out += onTimeout(e.timeMs)
        when (e.type) {
            TouchType.DOWN -> down(e, out)
            TouchType.POINTER_DOWN -> pointerDown(e, out)
            TouchType.MOVE -> move(e, out)
            TouchType.POINTER_UP -> pointerUp(e)
            TouchType.UP -> up(e, out)
            TouchType.CANCEL -> {
                out += release()
                state = State.IDLE
            }
        }
        return out
    }

    private fun down(e: TouchEvent, out: MutableList<PointerAction>) {
        if (state != State.TAP_WINDOW) out += release() // only if the previous UP got lost
        val p = e.finger() ?: return
        state = State.PRESSED
        downTime = e.timeMs
        starts.clear()
        starts[p.id] = p
        follow(p, e.timeMs)
    }

    private fun pointerDown(e: TouchEvent, out: MutableList<PointerAction>) {
        if (e.points.size > 2) {
            out += release()
            state = State.IGNORE
            return
        }
        when (state) {
            State.PRESSED -> {
                val dragging = leftHeld && e.timeMs - downTime > config.tapMaxMs
                tapPossible = !dragging && !pastSlop(e)
                axis = null
                carry = 0f
            }
            State.MOVING -> {
                tapPossible = false
                axis = null
                carry = 0f
            }
            State.ONE_OF_TWO -> { // scrolling resumes along the same axis
                tapPossible = false
                carry = carriedOffset
            }
            else -> return
        }
        out += release()
        state = State.TWO
        e.finger()?.let { starts[it.id] = it }
        rebase(e)
    }

    private fun move(e: TouchEvent, out: MutableList<PointerAction>) {
        when (state) {
            State.PRESSED -> if (pastSlop(e)) {
                // The travel so far is dropped, so the pointer starts without a jump.
                state = State.MOVING
                e.point(last.id)?.let { follow(it, e.timeMs) }
            }
            State.MOVING -> {
                val p = e.point(last.id) ?: return
                val dx = p.x - last.x
                val dy = p.y - last.y
                if (dx != 0f || dy != 0f) out += PointerAction.Move(dx, dy, e.timeMs - lastTime)
                follow(p, e.timeMs)
            }
            State.TWO -> {
                checkTwoSlop(e)
                scroll(e, out)
            }
            State.ONE_OF_TWO -> checkTwoSlop(e)
            else -> Unit
        }
    }

    private fun pointerUp(e: TouchEvent) {
        if (state != State.TWO) return
        checkTwoSlop(e)
        carriedOffset = offset - emitted * notch()
        state = State.ONE_OF_TWO
    }

    private fun up(e: TouchEvent, out: MutableList<PointerAction>) {
        when (state) {
            State.PRESSED -> {
                val wasTap = e.timeMs - downTime <= config.tapMaxMs && !pastSlop(e)
                out += release()
                if (wasTap) {
                    out += PointerAction.ButtonDown(LEFT)
                    leftHeld = true
                    windowEnd = e.timeMs + config.dragWindowMs
                    state = State.TAP_WINDOW
                } else {
                    state = State.IDLE
                }
            }
            State.TWO, State.ONE_OF_TWO -> {
                checkTwoSlop(e)
                if (tapPossible && e.timeMs - downTime <= config.twoTapMaxMs) {
                    out += PointerAction.ButtonDown(RIGHT)
                    out += PointerAction.ButtonUp(RIGHT)
                }
                state = State.IDLE
            }
            State.TAP_WINDOW -> Unit
            else -> {
                out += release()
                state = State.IDLE
            }
        }
    }

    // --- scrolling ---

    private var offset = 0f
    private var carriedOffset = 0f

    private fun rebase(e: TouchEvent) {
        baseX = e.centroidX()
        baseY = e.centroidY()
        offset = carry
        emitted = 0
    }

    private fun notch() = if (axis == Axis.HORIZONTAL) config.hNotch else config.vNotch

    private fun scroll(e: TouchEvent, out: MutableList<PointerAction>) {
        val dx = e.centroidX() - baseX
        val dy = e.centroidY() - baseY
        if (axis == null) {
            if (hypot(dx, dy) <= config.twoSlop) return
            axis = if (abs(dx) > 1.5f * abs(dy)) Axis.HORIZONTAL else Axis.VERTICAL
            tapPossible = false
            rebase(e)
            return
        }
        offset = carry + if (axis == Axis.HORIZONTAL) dx else dy
        val steps = (offset / notch()).toInt()
        val new = steps - emitted
        if (new == 0) return
        emitted = steps
        val sign = if (naturalScroll) 1 else -1
        out += if (axis == Axis.HORIZONTAL) PointerAction.Scroll(0, -new * sign) else PointerAction.Scroll(new * sign, 0)
    }

    // --- helpers ---

    private fun release(): List<PointerAction> {
        if (!leftHeld) return emptyList()
        leftHeld = false
        return listOf(PointerAction.ButtonUp(LEFT))
    }

    private fun follow(p: TouchPoint, time: Long) {
        last = p
        lastTime = time
    }

    private fun pastSlop(e: TouchEvent): Boolean {
        val slop = if (e.timeMs - downTime > config.tapMaxMs) config.lateSlop else config.tapSlop
        return e.point(last.id)?.let { travelled(it) > slop } ?: false
    }

    private fun checkTwoSlop(e: TouchEvent) {
        if (e.points.any { travelled(it) > config.twoSlop }) tapPossible = false
    }

    private fun travelled(p: TouchPoint): Float = starts[p.id]?.let { hypot(p.x - it.x, p.y - it.y) } ?: 0f

    private fun TouchEvent.point(id: Int) = points.firstOrNull { it.id == id }
    private fun TouchEvent.finger() = point(actionId) ?: points.firstOrNull()
    private fun TouchEvent.centroidX() = points.map { it.x }.average().toFloat()
    private fun TouchEvent.centroidY() = points.map { it.y }.average().toFloat()

    private companion object {
        const val LEFT = 1
        const val RIGHT = 2
    }
}
