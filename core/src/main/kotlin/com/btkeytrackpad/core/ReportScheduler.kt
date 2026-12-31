package com.btkeytrackpad.core

class OutReport(val id: Int, val data: ByteArray)

/** What the caller has to do after telling [ReportScheduler.onSendResult] how a report went. */
enum class SendOutcome {
    NONE,

    /** A report failed all its retries: release everything. */
    GIVE_UP,

    /** The laptop takes reports again after a failed release: forget the input dropped meanwhile. */
    RECOVERED,

    /** The release has been failing for 2 s: the link counts as lost. */
    STALLED,
}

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
    private var lastTick = 0L

    private var held = 0
    private var requestedHeld = 0
    private var repeatAt: Long? = null

    /** The repeat is wanted, but its time counts from the next tick. */
    private var repeatAfterRelease = false

    private var buttons = 0
    private val downAt = HashMap<Int, Long>()

    /** The last mouse report pressed a button: resending it starts its hold time again. */
    private var resendingButtonDown = false
    private var lastButtonDown = 0

    /** Failures in a row of the last report of each ID; index = report ID. */
    private val failures = IntArray(3)

    /** Zero reports of a release: handed out and waiting for their first result. */
    private val zeroSent = BooleanArray(3)

    /** Zero reports that failed. They go out on every tick, and new input is dropped until they arrive. */
    private val zeroPending = BooleanArray(3)

    /** First tick that resent a pending zero report. */
    private val zeroSince = arrayOfNulls<Long>(3)
    private var stalled = false

    private var lastKeyboard = Reports.keyboard(0, 0)
    private var lastMouse = Reports.mouse(0, 0, 0, 0, 0)

    private val dropping get() = zeroPending.any { it }

    fun keys(frames: List<KeyFrame>) {
        if (dropping) return
        frames.forEach { keyQueue.add(Frame(nextSeq++, it)) }
    }

    /** OR-ed into every keyboard report from here on; keys already queued are not affected. */
    fun setHeldModifiers(mods: Int) {
        if (dropping || mods == requestedHeld) return
        requestedHeld = mods
        keyQueue.add(Held(nextSeq++, mods))
    }

    fun move(dx: Int, dy: Int) = motion(false, dx, dy)

    fun scroll(wheel: Int, pan: Int) = motion(true, wheel, pan)

    fun button(button: Int, down: Boolean) {
        if (dropping) return
        mouseQueue.add(Button(nextSeq++, button, down))
    }

    private fun motion(isScroll: Boolean, x: Int, y: Int) {
        if (dropping || (x == 0 && y == 0)) return
        val tail = mouseQueue.lastOrNull()
        if (tail is Motion && tail.isScroll == isScroll) {
            tail.x += x
            tail.y += y
        } else {
            mouseQueue.add(Motion(nextSeq++, isScroll, x, y))
        }
    }

    fun tick(nowMs: Long): List<OutReport> {
        lastTick = nowMs
        if (repeatAfterRelease) {
            repeatAfterRelease = false
            repeatAt = nowMs + REPEAT_MS
        }
        // Both sides of the fence are read before anything is sent, so what waits goes out one tick later.
        // A report waiting to be sent again goes before everything else.
        val firstKey = if (failures[HidDescriptor.ID_KEYBOARD] > 0) RESEND else keyQueue.firstOrNull()?.seq ?: Long.MAX_VALUE
        val firstButton = if (failures[HidDescriptor.ID_MOUSE] > 0) RESEND else mouseQueue.firstOrNull { it is Button }?.seq ?: Long.MAX_VALUE
        return listOfNotNull(tickKeyboard(nowMs, firstButton), tickMouse(nowMs, firstKey))
    }

    private fun tickKeyboard(nowMs: Long, firstButton: Long): OutReport? {
        if (isPendingZero(HidDescriptor.ID_KEYBOARD, nowMs) || failures[HidDescriptor.ID_KEYBOARD] > 0) {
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

    /** Notes the first resend of a zero report. */
    private fun isPendingZero(id: Int, nowMs: Long): Boolean {
        if (zeroPending[id] && zeroSince[id] == null) zeroSince[id] = nowMs
        return zeroPending[id]
    }

    private fun tickMouse(nowMs: Long, firstKey: Long): OutReport? {
        if (isPendingZero(HidDescriptor.ID_MOUSE, nowMs) || failures[HidDescriptor.ID_MOUSE] > 0) {
            if (resendingButtonDown) downAt[lastButtonDown] = nowMs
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
                    if (!head.down && nowMs - (downAt[head.button] ?: 0L) < HOLD_MS) return null
                    mouseQueue.removeFirst()
                    buttons = buttons xor head.button
                    val report = mouse(0, 0, 0, 0)
                    if (head.down) {
                        downAt[head.button] = nowMs
                        lastButtonDown = head.button
                        resendingButtonDown = true
                    }
                    return report
                }
            }
        }
    }

    /** Tell it how each report of [tick], [releaseAll] and [releaseMouse] went, before the next tick. */
    fun onSendResult(id: Int, ok: Boolean): SendOutcome {
        if (zeroSent[id] || zeroPending[id]) return onZeroResult(id, ok)
        failures[id] = if (ok) 0 else failures[id] + 1
        return if (failures[id] > MAX_RETRIES) SendOutcome.GIVE_UP else SendOutcome.NONE
    }

    private fun onZeroResult(id: Int, ok: Boolean): SendOutcome {
        zeroSent[id] = false
        if (ok) {
            val wasPending = zeroPending[id]
            zeroPending[id] = false
            zeroSince[id] = null
            return if (wasPending && !dropping) SendOutcome.RECOVERED else SendOutcome.NONE
        }
        zeroPending[id] = true
        val since = zeroSince[id]
        if (stalled || since == null || lastTick - since < STALL_MS) return SendOutcome.NONE
        stalled = true
        return SendOutcome.STALLED
    }

    /** True while ticks are needed, including resends and the repeated idle keyboard report. */
    fun hasWork(): Boolean = dropping || failures.any { it > 0 } || keyQueue.isNotEmpty() || mouseQueue.isNotEmpty() ||
        repeatAt != null || repeatAfterRelease

    fun releaseAll(): List<OutReport> {
        clearKeyboard()
        clearMouse()
        repeatAfterRelease = true
        return listOf(zero(keyboard(0, 0)), zero(mouse(0, 0, 0, 0)))
    }

    fun releaseMouse(): List<OutReport> {
        clearMouse()
        return listOf(zero(mouse(0, 0, 0, 0)))
    }

    private fun zero(report: OutReport): OutReport {
        zeroSent[report.id] = true
        return report
    }

    /** Forgets everything without sending. */
    fun clear() {
        clearKeyboard()
        clearMouse()
        zeroSent.fill(false)
        zeroPending.fill(false)
        zeroSince.fill(null)
        stalled = false
    }

    private fun clearKeyboard() {
        keyQueue.clear()
        held = 0
        requestedHeld = 0
        repeatAt = null
        repeatAfterRelease = false
        failures[HidDescriptor.ID_KEYBOARD] = 0
        lastKeyboard = Reports.keyboard(0, 0)
    }

    private fun clearMouse() {
        mouseQueue.clear()
        buttons = 0
        downAt.clear()
        resendingButtonDown = false
        failures[HidDescriptor.ID_MOUSE] = 0
        lastMouse = Reports.mouse(0, 0, 0, 0, 0)
    }

    fun lastReport(id: Int): ByteArray = (if (id == HidDescriptor.ID_MOUSE) lastMouse else lastKeyboard).copyOf()

    private fun keyboard(mods: Int, key: Int): OutReport {
        zeroSent[HidDescriptor.ID_KEYBOARD] = false
        lastKeyboard = Reports.keyboard(mods or held, key)
        return OutReport(HidDescriptor.ID_KEYBOARD, lastKeyboard.copyOf())
    }

    private fun mouse(dx: Int, dy: Int, wheel: Int, pan: Int): OutReport {
        resendingButtonDown = false
        zeroSent[HidDescriptor.ID_MOUSE] = false
        lastMouse = Reports.mouse(buttons, dx, dy, wheel, pan)
        return OutReport(HidDescriptor.ID_MOUSE, lastMouse.copyOf())
    }

    private companion object {
        const val REPEAT_MS = 32L
        const val HOLD_MS = 24L
        const val STALL_MS = 2_000L
        const val MAX_RETRIES = 3
        const val RESEND = -1L
    }
}
