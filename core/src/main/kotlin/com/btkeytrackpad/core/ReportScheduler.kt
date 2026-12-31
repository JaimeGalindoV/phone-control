package com.btkeytrackpad.core

class OutReport(val id: Int, val data: ByteArray)

/**
 * Queues input and hands out at most one keyboard and one mouse report per tick (DESIGN.md 2.5).
 * Not thread-safe: use it from one thread only.
 */
class ReportScheduler {
    private sealed class KeyItem(val seq: Long)
    private class Frame(seq: Long, val frame: KeyFrame) : KeyItem(seq)
    private class Held(seq: Long, val mods: Int) : KeyItem(seq)

    private sealed class MouseItem(val seq: Long)
    private class Motion(seq: Long, val isScroll: Boolean, var x: Int, var y: Int) : MouseItem(seq)
    private class Button(seq: Long, val button: Int, val down: Boolean) : MouseItem(seq)

    private val keyQueue = ArrayDeque<KeyItem>()
    private val mouseQueue = ArrayDeque<MouseItem>()
    private var nextSeq = 0L
    private var ticks = 0L

    private var held = 0
    private var requestedHeld = 0
    private var repeatAt: Long? = null

    private var buttons = 0
    private val downTick = HashMap<Int, Long>()

    private var failedKeyboard = 0
    private var failedMouse = 0

    private var lastKeyboard = Reports.keyboard(0, 0)
    private var lastMouse = Reports.mouse(0, 0, 0, 0, 0)

    fun keys(frames: List<KeyFrame>) {
        frames.forEach { keyQueue.add(Frame(nextSeq++, it)) }
    }

    /** OR-ed into every keyboard report from here on; keys already queued are not affected. */
    fun setHeldModifiers(mods: Int) {
        if (mods == requestedHeld) return
        requestedHeld = mods
        keyQueue.add(Held(nextSeq++, mods))
    }

    fun move(dx: Int, dy: Int) = motion(false, dx, dy)

    fun scroll(wheel: Int, pan: Int) = motion(true, wheel, pan)

    fun button(button: Int, down: Boolean) {
        mouseQueue.add(Button(nextSeq++, button, down))
    }

    private fun motion(isScroll: Boolean, x: Int, y: Int) {
        if (x == 0 && y == 0) return
        val tail = mouseQueue.lastOrNull()
        if (tail is Motion && tail.isScroll == isScroll) {
            tail.x += x
            tail.y += y
        } else {
            mouseQueue.add(Motion(nextSeq++, isScroll, x, y))
        }
    }

    fun tick(nowMs: Long): List<OutReport> {
        ticks++
        // Both sides of the fence are read before anything is sent, so what waits goes out one tick later.
        // A report waiting to be sent again goes before everything else.
        val firstKey = if (failedKeyboard > 0) RESEND else keyQueue.firstOrNull()?.seq ?: Long.MAX_VALUE
        val firstButton = if (failedMouse > 0) RESEND else mouseQueue.firstOrNull { it is Button }?.seq ?: Long.MAX_VALUE
        return listOfNotNull(tickKeyboard(nowMs, firstButton), tickMouse(firstKey))
    }

    private fun tickKeyboard(nowMs: Long, firstButton: Long): OutReport? {
        if (failedKeyboard > 0) {
            if (keyQueue.isEmpty() && repeatAt != null) repeatAt = nowMs + REPEAT_MS
            return OutReport(HidDescriptor.ID_KEYBOARD, lastKeyboard.copyOf())
        }
        val head = keyQueue.firstOrNull()
        if (head == null) {
            if (nowMs < (repeatAt ?: return null)) return null
            repeatAt = null
            return keyboard(0, 0)
        }
        if (head.seq > firstButton) return null
        keyQueue.removeFirst()
        repeatAt = if (keyQueue.isEmpty()) nowMs + REPEAT_MS else null
        return when (head) {
            is Frame -> keyboard(head.frame.mods, head.frame.key)
            is Held -> {
                held = head.mods
                keyboard(0, 0)
            }
        }
    }

    private fun tickMouse(firstKey: Long): OutReport? {
        if (failedMouse > 0) {
            for (b in downTick.keys.toList()) downTick[b] = ticks
            return OutReport(HidDescriptor.ID_MOUSE, lastMouse.copyOf())
        }
        while (true) {
            when (val head = mouseQueue.firstOrNull() ?: return null) {
                is Motion -> {
                    val x = head.x.coerceIn(-Reports.MAX_DELTA, Reports.MAX_DELTA)
                    val y = head.y.coerceIn(-Reports.MAX_DELTA, Reports.MAX_DELTA)
                    head.x -= x
                    head.y -= y
                    if (head.x == 0 && head.y == 0) mouseQueue.removeFirst()
                    if (x == 0 && y == 0) continue // merged moves cancelled out
                    return if (head.isScroll) mouse(0, 0, x, y) else mouse(x, y, 0, 0)
                }
                is Button -> {
                    if (head.seq > firstKey) return null
                    val pressed = buttons and head.button != 0
                    if (pressed == head.down) {
                        mouseQueue.removeFirst()
                        continue
                    }
                    if (!head.down && ticks - (downTick[head.button] ?: 0L) < HOLD_TICKS) return null
                    mouseQueue.removeFirst()
                    if (head.down) downTick[head.button] = ticks
                    buttons = buttons xor head.button
                    return mouse(0, 0, 0, 0)
                }
            }
        }
    }

    /**
     * Tell it how each report of [tick] went. A failed one is handed out again on the next ticks.
     * Returns true when it has failed [MAX_RETRIES] retries: the caller must release everything.
     */
    fun onSendResult(id: Int, ok: Boolean): Boolean {
        if (id == HidDescriptor.ID_MOUSE) {
            failedMouse = if (ok) 0 else failedMouse + 1
            return failedMouse > MAX_RETRIES
        }
        failedKeyboard = if (ok) 0 else failedKeyboard + 1
        return failedKeyboard > MAX_RETRIES
    }

    /** True while ticks are needed, including the repeated idle keyboard report. */
    fun hasWork(): Boolean = failedKeyboard > 0 || failedMouse > 0 || keyQueue.isNotEmpty() || mouseQueue.isNotEmpty() || repeatAt != null

    fun releaseAll(): List<OutReport> {
        clear()
        return listOf(keyboard(0, 0), mouse(0, 0, 0, 0))
    }

    fun releaseMouse(): List<OutReport> {
        clearMouse()
        return listOf(mouse(0, 0, 0, 0))
    }

    /** Forgets everything without sending. */
    fun clear() {
        keyQueue.clear()
        held = 0
        requestedHeld = 0
        repeatAt = null
        failedKeyboard = 0
        lastKeyboard = Reports.keyboard(0, 0)
        clearMouse()
    }

    private fun clearMouse() {
        mouseQueue.clear()
        buttons = 0
        downTick.clear()
        failedMouse = 0
        lastMouse = Reports.mouse(0, 0, 0, 0, 0)
    }

    fun lastReport(id: Int): ByteArray = (if (id == HidDescriptor.ID_MOUSE) lastMouse else lastKeyboard).copyOf()

    private fun keyboard(mods: Int, key: Int): OutReport {
        lastKeyboard = Reports.keyboard(mods or held, key)
        return OutReport(HidDescriptor.ID_KEYBOARD, lastKeyboard.copyOf())
    }

    private fun mouse(dx: Int, dy: Int, wheel: Int, pan: Int): OutReport {
        lastMouse = Reports.mouse(buttons, dx, dy, wheel, pan)
        return OutReport(HidDescriptor.ID_MOUSE, lastMouse.copyOf())
    }

    private companion object {
        const val REPEAT_MS = 32L
        const val HOLD_TICKS = 3L
        const val MAX_RETRIES = 3
        const val RESEND = -1L
    }
}
