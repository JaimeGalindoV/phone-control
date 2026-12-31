package com.btkeytrackpad.core

import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt

interface PadSink {
    fun pad(state: PadState)
    fun releasePad()
}

interface PadUi {
    /** Redraw. */
    fun padChanged(state: PadState)

    /** A button, trigger or direction has just been pressed: vibrate. */
    fun pressed()
}

/**
 * Turns fingers on the controller screen into [PadState]s (DESIGN_CONTROLLER.md 6.2). Each finger belongs to the
 * control it lands on until it lifts. Input is dropped while not connected. Use it from one thread.
 */
class ControllerSession(private val sink: PadSink, private val ui: PadUi) {
    /** Setting it releases everything. */
    var layout: PadLayout = PadLayout(640f, 360f)
        set(value) {
            field = value
            releaseAll()
        }

    private class Finger(val control: PadControl, var x: Float, var y: Float) {
        // Only for sticks.
        var centerX = 0f
        var centerY = 0f
        var landedAt = 0L
        var stayed = true
        var click = false
    }

    /** Fingers that count. One that is missing here is ignored until it lifts. */
    private val fingers = HashMap<Int, Finger>()

    /** When the last short touch of each stick was lifted. */
    private val taps = HashMap<PadControl, Long>()
    private var connected = false
    private var state = PadState()

    fun onConnected(connected: Boolean) {
        val before = this.connected
        this.connected = connected
        release(send = before || connected)
    }

    fun releaseAll() = release(send = connected)

    private fun release(send: Boolean) {
        fingers.clear()
        taps.clear()
        state = PadState()
        if (send) sink.releasePad()
        ui.padChanged(state)
    }

    fun onTouch(e: TouchEvent) {
        if (!connected) return
        when (e.type) {
            TouchType.DOWN -> {
                fingers.clear()
                land(e)
            }
            TouchType.POINTER_DOWN -> {
                follow(e)
                land(e)
            }
            TouchType.MOVE -> follow(e)
            TouchType.POINTER_UP -> {
                follow(e)
                lift(e)
            }
            TouchType.UP -> {
                follow(e)
                lift(e)
                fingers.clear()
            }
            TouchType.CANCEL -> return releaseAll()
        }
        update()
    }

    private fun land(e: TouchEvent) {
        val p = e.points.firstOrNull { it.id == e.actionId } ?: return
        val control = layout.hit(p.x, p.y) ?: return
        when (control) {
            PadControl.KEYBOARD, PadControl.MORE -> return
            PadControl.DPAD, PadControl.LEFT_STICK, PadControl.RIGHT_STICK -> if (fingers.values.any { it.control == control }) return
            else -> Unit
        }
        val f = Finger(control, p.x, p.y)
        if (f.isStick) {
            // The centre is where the finger lands, moved inwards near an edge so that full strength fits.
            val room = STICK_TRAVEL * layout.k
            f.centerX = p.x.coerceIn(room, layout.width - room)
            f.centerY = p.y.coerceIn(room, layout.height - room)
            f.landedAt = e.timeMs
            f.stayed = isStill(f)
            f.click = taps.remove(control)?.let { e.timeMs - it <= DOUBLE_TAP_MS } == true
        }
        fingers[p.id] = f
    }

    private fun follow(e: TouchEvent) {
        for (p in e.points) {
            val f = fingers[p.id] ?: continue
            f.x = p.x
            f.y = p.y
            if (f.isStick && f.stayed) f.stayed = isStill(f)
        }
    }

    private fun lift(e: TouchEvent) {
        val f = fingers.remove(e.actionId) ?: return
        if (f.isStick && f.stayed && e.timeMs - f.landedAt <= TAP_MS) taps[f.control] = e.timeMs
    }

    private val Finger.isStick get() = control == PadControl.LEFT_STICK || control == PadControl.RIGHT_STICK

    private fun isStill(f: Finger) = tilt(f) <= DEAD_ZONE + ROUNDING

    /** Distance from the centre; 1 is full strength. */
    private fun tilt(f: Finger): Double =
        hypot((f.x - f.centerX).toDouble(), (f.y - f.centerY).toDouble()) / (STICK_TRAVEL * layout.k)

    private fun update() {
        var next = PadState()
        for (f in fingers.values) next = add(next, f)
        if (next == state) return
        val pressed = next.buttons and state.buttons.inv() != 0 || next.lt && !state.lt || next.rt && !state.rt ||
            next.hat != 0 && next.hat != state.hat
        state = next
        sink.pad(next)
        ui.padChanged(next)
        if (pressed) ui.pressed()
    }

    private fun add(s: PadState, f: Finger): PadState = when (f.control) {
        PadControl.LT -> s.copy(lt = true)
        PadControl.RT -> s.copy(rt = true)
        PadControl.LB -> s + PadButton.LB
        PadControl.RB -> s + PadButton.RB
        PadControl.VIEW -> s + PadButton.VIEW
        PadControl.GUIDE -> s + PadButton.GUIDE
        PadControl.MENU -> s + PadButton.MENU
        PadControl.L3 -> s + PadButton.L3
        PadControl.R3 -> s + PadButton.R3
        PadControl.FACE -> FACE.filter { distance(f, layout.faceCenter(it)) <= FACE_REACH + PadLayout.EPS }.fold(s) { t, b -> t + b }
        PadControl.DPAD -> s.copy(hat = direction(f))
        PadControl.LEFT_STICK -> strength(f).let { (x, y) -> s.copy(lx = x, ly = y) }.let { if (f.click) it + PadButton.L3 else it }
        PadControl.RIGHT_STICK -> strength(f).let { (x, y) -> s.copy(rx = x, ry = y) }.let { if (f.click) it + PadButton.R3 else it }
        PadControl.KEYBOARD, PadControl.MORE -> s
    }

    private operator fun PadState.plus(b: PadButton) = copy(buttons = buttons or (1 shl b.ordinal))

    private fun distance(f: Finger, to: Pair<Float, Float>) = hypot(f.x - to.first, f.y - to.second) / layout.k

    /** 1 is up and then clockwise. A boundary belongs to its clockwise side. */
    private fun direction(f: Finger): Int {
        val center = layout.center(PadControl.DPAD)
        if (distance(f, center) <= DPAD_DEAD + PadLayout.EPS) return 0
        val fromUp = Math.toDegrees(atan2((f.x - center.first).toDouble(), (center.second - f.y).toDouble()))
        return floor((fromUp + 22.5 + ROUNDING) / 45).toInt().mod(8) + 1
    }

    private fun strength(f: Finger): Pair<Int, Int> {
        val r = tilt(f)
        if (r <= DEAD_ZONE + ROUNDING) return 0 to 0
        val power = ((r - DEAD_ZONE) / (1 - DEAD_ZONE)).coerceAtMost(1.0) * PadState.MAX_AXIS
        val length = r * STICK_TRAVEL * layout.k
        return ((f.x - f.centerX) / length * power).roundToInt() to ((f.y - f.centerY) / length * power).roundToInt()
    }

    private companion object {
        val FACE = listOf(PadButton.A, PadButton.B, PadButton.X, PadButton.Y)
        const val FACE_REACH = 40f
        const val DPAD_DEAD = 12f
        const val STICK_TRAVEL = 56f
        const val DEAD_ZONE = 0.08
        const val TAP_MS = 200L
        const val DOUBLE_TAP_MS = 250L

        /** Room for rounding, so that a limit includes its exact value. */
        const val ROUNDING = 1e-5
    }
}
