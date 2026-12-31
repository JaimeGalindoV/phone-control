package com.btkeytrackpad.core

/**
 * Lets one Bluetooth LE notification out at a time between a [PadScheduler] and Android (DESIGN_XBOX_TEST.md 4.4).
 * [send] hands a report to Android and says whether it was accepted; [onSent] is Android's later answer.
 * Every STALLED it returns has to be followed by [clear]. Not thread-safe: use it from one thread only.
 */
class NotifyGate(private val pad: PadScheduler, private val send: (ByteArray) -> Boolean) {
    /** For the test report; [clear] keeps it. */
    class Stats {
        var sent = 0
            internal set
        var failed = 0
            internal set

        /** Answers that came after their report had been given up. */
        var late = 0
            internal set
        var worstMs = 0L
            internal set
        internal var totalMs = 0L
        val averageMs: Double get() = if (sent == 0) 0.0 else totalMs.toDouble() / sent

        /** Reports taken in the busiest second. */
        var bestSecond = 0
            internal set
        private val recent = ArrayDeque<Long>()

        internal fun taken(now: Long, tookMs: Long) {
            sent++
            totalMs += tookMs
            worstMs = maxOf(worstMs, tookMs)
            recent.add(now)
            while (now - recent.first() >= 1_000) recent.removeFirst()
            bestSecond = maxOf(bestSecond, recent.size)
        }
    }

    val stats = Stats()

    private var inFlight: ByteArray? = null
    private var sentAt = 0L

    /** Reports given up whose answer may still come. The next answers are theirs. */
    private var expired = 0

    /** A release that waits for the report in flight, and the input made after it. */
    private var releaseWaiting = false
    private val afterRelease = ArrayList<PadState>()

    /** The laptop has got the neutral report of the last [release]. */
    var released = true
        private set

    fun submit(state: PadState) {
        if (releaseWaiting) afterRelease.add(state) else pad.submit(state)
    }

    fun release(now: Long): SendOutcome {
        released = false
        if (inFlight == null) return sendRelease(now)
        // Now the older report's answer would pass for the neutral one's.
        releaseWaiting = true
        afterRelease.clear()
        return SendOutcome.NONE
    }

    private fun sendRelease(now: Long): SendOutcome = hand(pad.releaseAll(), now)

    fun tick(now: Long): SendOutcome {
        if (inFlight != null) {
            if (now - sentAt < TIMEOUT_MS) return SendOutcome.NONE
            expired++
            if (result(false, now) == SendOutcome.STALLED) return SendOutcome.STALLED
            if (inFlight != null) return SendOutcome.NONE
        }
        return hand(pad.tick(now) ?: return SendOutcome.NONE, now)
    }

    /** Android's answer to a report that it had accepted. */
    fun onSent(ok: Boolean, now: Long): SendOutcome {
        if (expired > 0) {
            expired--
            stats.late++
            return SendOutcome.NONE
        }
        return if (inFlight == null) SendOutcome.NONE else result(ok, now)
    }

    private fun hand(report: OutReport, now: Long): SendOutcome {
        inFlight = report.data
        sentAt = now
        return if (send(report.data.copyOf())) SendOutcome.NONE else result(false, now)
    }

    private fun result(ok: Boolean, now: Long): SendOutcome {
        val report = inFlight!!
        inFlight = null
        if (ok) stats.taken(now, now - sentAt) else stats.failed++
        if (pad.onSendResult(ok) == SendOutcome.STALLED) return SendOutcome.STALLED
        if (!releaseWaiting) {
            if (ok && pad.isNeutral(report)) released = true
            return SendOutcome.NONE
        }
        releaseWaiting = false
        val after = afterRelease.toList()
        afterRelease.clear()
        val outcome = sendRelease(now)
        after.forEach(pad::submit)
        return outcome
    }

    /** True while ticks are needed. */
    fun hasWork() = inFlight != null || pad.hasWork()

    fun lastReport() = pad.lastReport()

    /** The link is gone: forgets everything without sending. */
    fun clear() {
        pad.clear()
        inFlight = null
        expired = 0
        releaseWaiting = false
        afterRelease.clear()
        released = true
    }

    private companion object {
        const val TIMEOUT_MS = 500L
    }
}
