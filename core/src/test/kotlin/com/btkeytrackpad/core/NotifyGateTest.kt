package com.btkeytrackpad.core

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

/** X-4. */
class NotifyGateTest {
    private val a = PadState(buttons = 1); private val b = PadState(buttons = 2); private val none = PadState()

    private class Rig {
        val out = ArrayList<ByteArray>(); var accept = true; val outcomes = ArrayList<SendOutcome>()
        val g = NotifyGate(PadScheduler(XboxReport::of)) { out += it; accept }
        fun tick(t: Long) = g.tick(t).also { outcomes += it }
        fun sent(ok: Boolean, t: Long) = g.onSent(ok, t).also { outcomes += it }
        fun last(p: PadState) = assertArrayEquals(XboxReport.of(p), out.last())
    }

    @Test fun `one report at a time`() {
        val r = Rig(); r.g.submit(a); r.tick(0); r.last(a)
        r.g.submit(a.copy(lx = 5)); r.tick(8); r.tick(16); assertEquals(1, r.out.size)
        r.sent(true, 17); r.tick(24); assertEquals(2, r.out.size); r.last(a.copy(lx = 5))
        assertEquals(1, r.g.stats.sent); assertEquals(17L, r.g.stats.worstMs)
    }

    @Test fun `a refusal, a failed answer and 500 ms without one are failures`() {
        val r = Rig(); r.accept = false; r.g.submit(a); r.tick(0); assertEquals(1, r.g.stats.failed)
        r.accept = true; r.tick(8); r.last(a); r.sent(false, 9); assertEquals(2, r.g.stats.failed)
        r.tick(16); assertEquals(3, r.out.size); r.tick(515); assertEquals(3, r.out.size); r.tick(516); assertEquals("sent again", 4, r.out.size); r.last(a); assertEquals(3, r.g.stats.failed)
    }

    @Test fun `a late answer does not count for the next report`() {
        val r = Rig(); r.g.submit(a); r.tick(0); r.tick(500); assertEquals(2, r.out.size)
        r.sent(true, 501); assertEquals(0, r.g.stats.sent); assertEquals(1, r.g.stats.late); r.tick(508); assertEquals("the second is still out", 2, r.out.size)
        r.sent(true, 510); assertEquals(1, r.g.stats.sent)
    }

    @Test fun `a lost answer ends in one recovery`() {
        val r = Rig(); r.g.submit(a); var t = 0L
        while (SendOutcome.STALLED !in r.outcomes) { val before = r.out.size; r.tick(t); if (r.out.size > before && t > 0) r.sent(true, t + 2); t += 8; assertTrue(t < 5_000) }
        assertTrue("$t", t in 2_000..2_600); assertEquals(0, r.g.stats.sent)
        r.g.clear(); assertFalse(r.g.hasWork()); r.g.submit(b); r.tick(t); r.last(b); r.sent(true, t + 1); assertEquals("nothing left over", 1, r.g.stats.sent)
    }

    @Test fun `releasing with a report in flight sends neutral after it, then what came later`() {
        for (end in listOf("ok", "failed", "timeout")) {
            val r = Rig(); r.g.submit(a); r.tick(0)
            r.g.submit(b); r.g.release(4); r.g.submit(b); r.g.submit(b.copy(lx = 9)); assertEquals(end, 1, r.out.size); assertFalse(r.g.released)
            var t = 10L
            when (end) { "ok" -> r.sent(true, t); "failed" -> r.sent(false, t); else -> { t = 500; r.tick(t); r.sent(true, 501) } }
            assertEquals(end, 2, r.out.size); r.last(none); assertFalse("the older answer is not neutral's", r.g.released)
            r.sent(true, t + 2); assertTrue(end, r.g.released)
            r.tick(t + 8); r.last(b.copy(lx = 9))
        }
    }

    @Test fun `a release that fails goes out again`() {
        val r = Rig(); r.g.submit(a); r.tick(0); r.sent(true, 1); r.g.release(4); r.last(none); r.sent(false, 5); assertFalse(r.g.released)
        r.tick(8); r.last(none); r.sent(true, 9); assertTrue(r.g.released)
        r.g.submit(a); r.g.release(12); r.accept = false; r.g.release(13); assertFalse(r.g.released)
    }

    @Test fun `random links end in neutral confirmed`() = repeat(3_000) { seed ->
        val rnd = Random(seed); val out = ArrayList<ByteArray>(); val answers = ArrayDeque<Pair<Long, Boolean>>(); var flying = 0; var now = 0L; var calm = false; var arrived = XboxReport.of(none)
        val sentData = ArrayDeque<ByteArray>()
        val g = NotifyGate(PadScheduler(XboxReport::of)) {
            out += it; if (!calm && rnd.nextInt(10) == 0) false else { answers += now + (if (!calm && rnd.nextInt(30) == 0) 600 else rnd.nextLong(1, 30)) to (calm || rnd.nextInt(8) > 0); sentData += it; true }
        }
        fun step(): Boolean {
            var stalled = false
            while (answers.isNotEmpty() && answers.first().first <= now) { val (_, ok) = answers.removeFirst(); val d = sentData.removeFirst(); if (ok) arrived = d; stalled = g.onSent(ok, now) == SendOutcome.STALLED || stalled }
            stalled = g.tick(now) == SendOutcome.STALLED || stalled
            if (stalled) { g.clear(); answers.clear(); sentData.clear(); arrived = XboxReport.of(none) }
            now += 8; return stalled
        }
        repeat(150) { when (rnd.nextInt(6)) { 0 -> g.release(now); 1, 2 -> g.submit(PadState(lx = rnd.nextInt(100), buttons = rnd.nextInt(2048))) }; step() }
        calm = true; g.release(now); var n = 0
        while (g.hasWork()) { step(); assertTrue("seed $seed", n++ < 2_000) }
        assertTrue("seed $seed", g.released); assertArrayEquals("seed $seed", XboxReport.of(none), arrived)
    }
}
