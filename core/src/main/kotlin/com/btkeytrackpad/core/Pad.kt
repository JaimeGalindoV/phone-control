package com.btkeytrackpad.core

/** The controller's buttons; the ordinal is the bit in the report. */
enum class PadButton { A, B, X, Y, LB, RB, VIEW, MENU, L3, R3, GUIDE }

/** Everything the controller says at one moment. Axes go right and down; [hat] is 0 for none, 1 for up and then clockwise to 8. */
data class PadState(
    val lx: Int = 0,
    val ly: Int = 0,
    val rx: Int = 0,
    val ry: Int = 0,
    val lt: Boolean = false,
    val rt: Boolean = false,
    val hat: Int = 0,
    val buttons: Int = 0,
) {
    fun has(b: PadButton) = buttons shr b.ordinal and 1 != 0

    fun toReport(): ByteArray {
        val r = ByteArray(SIZE)
        listOf(lx, ly, rx, ry).forEachIndexed { i, axis ->
            val v = axis.coerceIn(-MAX_AXIS, MAX_AXIS)
            r[2 * i] = v.toByte()
            r[2 * i + 1] = (v shr 8).toByte()
        }
        r[8] = if (lt) -1 else 0
        r[9] = if (rt) -1 else 0
        r[10] = hat.toByte()
        r[11] = buttons.toByte()
        r[12] = (buttons shr 8).toByte()
        return r
    }

    companion object {
        const val SIZE = 13
        const val MAX_AXIS = 32767
    }
}

/**
 * Sends the controller's state (DESIGN_CONTROLLER.md 3.3). Sticks: only the newest value counts. Buttons, triggers and
 * hat: every change goes out and lasts long enough for a game to see it. Not thread-safe: use it from one thread only.
 * [format] turns a state into the bytes of the report.
 */
class PadScheduler(private val format: (PadState) -> ByteArray = PadState::toReport) {
    /** The report with nothing pressed. */
    private val neutral = format(PadState())

    /** One button, trigger or the hat (0 = released). Its changes wait here without delaying anything else. */
    private class Digital {
        val waiting = ArrayDeque<Int>()
        var requested = 0
        var out = 0

        /** When the laptop first got [out]; null while it has not. */
        var since: Long? = LONG_AGO

        fun request(v: Int) {
            if (v == requested) return
            requested = v
            waiting.add(v)
        }

        fun advance(now: Long) {
            val next = waiting.firstOrNull() ?: return
            val directionToDirection = out != 0 && next != 0
            if (!directionToDirection && now - (since ?: return) < (if (out != 0) PRESSED_MS else RELEASED_MS)) return
            waiting.removeFirst()
            out = next
            since = null
        }

        fun release() {
            waiting.clear()
            requested = 0
            if (out != 0) since = null
            out = 0
        }
    }

    private val buttons = List(PadButton.values().size) { Digital() }
    private val lt = Digital()
    private val rt = Digital()
    private val hat = Digital()
    private val digitals = buttons + lt + rt + hat
    private var sticks = PadState()

    /** The last report handed out, and the last one that arrived. */
    private var last = neutral
    private var arrived = neutral
    private var repeatAt: Long? = null

    private var failing = false
    private var failingSince: Long? = null
    private var stalled = false

    /** Time of the tick whose report is out; null for the one of [releaseAll], which counts from the next tick. */
    private var sentAt: Long? = null
    private var releaseArrived = false
    private var repeatRelease = false

    fun submit(state: PadState) {
        sticks = state
        buttons.forEachIndexed { i, d -> d.request(state.buttons shr i and 1) }
        lt.request(if (state.lt) 1 else 0)
        rt.request(if (state.rt) 1 else 0)
        hat.request(state.hat)
    }

    fun tick(nowMs: Long): OutReport? {
        if (releaseArrived) {
            releaseArrived = false
            confirm(nowMs)
        }
        if (repeatRelease) {
            repeatRelease = false
            repeatAt = nowMs + REPEAT_MS
        }
        digitals.forEach { it.advance(nowMs) }
        val report = current()
        val changed = !report.contentEquals(arrived)
        val repeat = repeatAt?.let { nowMs >= it } == true
        if (!changed && !failing && !repeat) return null
        if (changed) repeatAt = nowMs + REPEAT_MS else if (repeat) repeatAt = null
        sentAt = nowMs
        return hand(report)
    }

    private fun current(): ByteArray {
        var bits = 0
        buttons.forEachIndexed { i, d -> bits = bits or (d.out shl i) }
        return sticks.copy(lt = lt.out != 0, rt = rt.out != 0, hat = hat.out, buttons = bits).let(format)
    }

    private fun hand(report: ByteArray): OutReport {
        last = report
        return OutReport(HidDescriptor.ID_PAD, report.copyOf())
    }

    private fun confirm(at: Long) = digitals.forEach { if (it.since == null) it.since = at }

    /** Tell it how the report of [tick] or [releaseAll] went, before the next tick. */
    fun onSendResult(ok: Boolean): SendOutcome {
        val at = sentAt
        if (ok) {
            arrived = last
            failing = false
            failingSince = null
            stalled = false
            if (at != null) confirm(at) else releaseArrived = true
            return SendOutcome.NONE
        }
        failing = true
        if (at == null) return SendOutcome.NONE
        val since = failingSince ?: at.also { failingSince = it }
        if (stalled || at - since < STALL_MS) return SendOutcome.NONE
        stalled = true
        return SendOutcome.STALLED
    }

    /** True while ticks are needed. */
    fun hasWork(): Boolean = failing || repeatAt != null || repeatRelease || releaseArrived ||
        digitals.any { it.waiting.isNotEmpty() } || !current().contentEquals(arrived)

    /** Neutral, whatever was waiting. The report has to be sent now. */
    fun releaseAll(): OutReport {
        digitals.forEach { it.release() }
        sticks = PadState()
        repeatAt = null
        repeatRelease = !arrived.contentEquals(neutral)
        releaseArrived = false
        sentAt = null
        return hand(neutral)
    }

    /** Forgets everything without sending. */
    fun clear() {
        digitals.forEach {
            it.release()
            it.since = LONG_AGO
        }
        sticks = PadState()
        last = neutral
        arrived = neutral
        repeatAt = null
        failing = false
        failingSince = null
        stalled = false
        sentAt = null
        releaseArrived = false
        repeatRelease = false
    }

    fun lastReport(): ByteArray = last.copyOf()

    fun isNeutral(report: ByteArray) = report.contentEquals(neutral)

    private companion object {
        const val LONG_AGO = Long.MIN_VALUE / 2
        const val PRESSED_MS = 32L
        const val RELEASED_MS = 16L
        const val REPEAT_MS = 32L
        const val STALL_MS = 2_000L
    }
}
