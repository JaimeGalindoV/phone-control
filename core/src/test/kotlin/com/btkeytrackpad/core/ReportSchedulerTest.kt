package com.btkeytrackpad.core

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

/** AC-13 and the JVM part of AC-14. */
class ReportSchedulerTest {
    private var now = 0L
    private fun ReportScheduler.next() = tick(now).also { now += 8 }
    private fun ReportScheduler.drain(max: Int = 10_000): List<List<Int>> {
        val out = ArrayList<List<Int>>(); var n = 0
        while (hasWork()) { check(n++ < max); val t = next(); assertTrue(t.count { it.id == 1 } <= 1 && t.count { it.id == 2 } <= 1); t.forEach { out.add(row(it)) } }
        return out
    }
    private fun row(r: OutReport) = if (r.id == 1) listOf(1, r.data[0].toInt() and 255, r.data[2].toInt()) else listOf(2) + r.data.map { it.toInt() }
    private val t = TextTranslator(LayoutId.US)
    private fun k(m: Int, u: Int) = listOf(1, m, u)
    private fun m(b: Int, x: Int, y: Int, w: Int = 0, p: Int = 0) = listOf(2, b, x, y, w, p)

    @Test fun `keys are never merged and the idle report repeats once after 32 ms`() {
        val s = ReportScheduler(); s.keys(t.text("ll").frames)
        assertEquals(listOf(k(0, 15), k(0, 0), k(0, 15), k(0, 0)), (1..4).flatMap { s.next() }.map { row(it) })
        assertEquals("not before 32 ms", 0, (1..3).sumOf { s.next().size }); assertTrue(s.hasWork())
        assertEquals(listOf(k(0, 0)), s.next().map { row(it) }); assertFalse(s.hasWork()); assertTrue(s.next().isEmpty())
    }

    @Test fun `a new key restarts the repeat`() {
        val s = ReportScheduler(); s.keys(t.text("a").frames); s.next(); s.next(); s.next(); s.keys(t.text("b").frames)
        assertEquals(listOf(k(0, 5), k(0, 0), k(0, 0)), s.drain())
    }

    @Test fun `large moves split without loss`() {
        for ((x, y) in listOf(127 to 0, 128 to 0, 300 to -300, 500 to -3)) for (scroll in listOf(false, true)) {
            val s = ReportScheduler(); if (scroll) s.scroll(x, y) else s.move(x, y)
            val r = s.drain(); val i = if (scroll) 4 else 2
            assertEquals(x, r.sumOf { it[i] }); assertEquals(y, r.sumOf { it[i + 1] }); assertTrue(r.all { row -> row.drop(2).all { abs(it) <= 127 } })
            assertEquals((maxOf(abs(x), abs(y)) + 126) / 127, r.size)
        }
    }

    @Test fun `moves merge, cancel out and keep their order with buttons`() {
        val s = ReportScheduler(); s.move(1, 2); s.move(3, 4); s.button(1, true); s.move(5, 0); s.move(1, 1); s.button(1, false); s.move(9, 9)
        assertEquals(listOf(m(0, 4, 6), m(1, 0, 0), m(1, 6, 1), m(0, 0, 0), m(0, 9, 9)), s.drain())
        s.move(5, 5); s.move(-5, -5); assertTrue(s.next().isEmpty()); assertFalse(s.hasWork())
    }

    @Test fun `button is held 24 ms, also across a pause and a retry`() {
        val s = ReportScheduler(); s.button(2, true); s.button(2, false)
        assertEquals(listOf(1, 0, 0, 1), (1..4).map { s.next().size }); assertFalse(s.hasWork())
        for ((ms, up) in listOf(23L to 0, 24L to 1)) { val p = ReportScheduler(); p.button(1, true); p.tick(0); p.button(1, false); assertEquals("$ms", up, p.tick(ms).size) }
        val f = ReportScheduler(); f.button(1, true); f.button(1, false); f.tick(0); f.onSendResult(2, false); f.tick(8); f.onSendResult(2, true)
        assertEquals(0, f.tick(31).size); assertEquals(1, f.tick(32).size)
    }

    @Test fun `type, tap, type arrives in order`() {
        val s = ReportScheduler(); s.keys(t.text("a").frames); s.button(1, true); s.button(1, false); s.keys(t.text("b").frames)
        assertEquals(listOf(k(0, 4), k(0, 0), m(1, 0, 0), m(0, 0, 0), k(0, 5), k(0, 0), k(0, 0)), s.drain())
    }

    @Test fun `moves do not wait for keys`() {
        val s = ReportScheduler(); s.keys(t.text("abc").frames); s.move(1, 1); assertEquals(2, s.next().size)
    }

    @Test fun `held modifiers keep their place between keys and clicks`() {
        val s = ReportScheduler(); s.keys(t.text("w").frames); s.setHeldModifiers(1); s.button(1, true); s.button(1, false); s.setHeldModifiers(0); s.keys(t.text("w").frames)
        assertEquals(listOf(k(0, 26), k(0, 0), k(1, 0), m(1, 0, 0), m(0, 0, 0), k(0, 0), k(0, 26), k(0, 0), k(0, 0)), s.drain())
        s.setHeldModifiers(4); s.keys(t.key(Key.TAB)); assertEquals(listOf(k(4, 0), k(4, 0x2B), k(4, 0), k(4, 0)), s.drain())
    }

    @Test fun `idle report repeats once 32 ms after a release`() {
        val s = ReportScheduler(); s.setHeldModifiers(1); s.next(); s.releaseAll(); s.onSendResult(1, true); s.onSendResult(2, true)
        assertEquals(listOf(k(0, 0)), s.drain())
    }

    @Test fun `failed release drops input until it arrives`() {
        val s = ReportScheduler(); s.keys(t.text("a").frames); s.next(); s.releaseAll()
        assertEquals(SendOutcome.NONE, s.onSendResult(1, false)); assertEquals(SendOutcome.NONE, s.onSendResult(2, false))
        s.keys(t.text("b").frames); s.setHeldModifiers(1); s.move(5, 5); s.scroll(1, 0); s.button(1, true)
        repeat(10) { assertEquals(listOf(k(0, 0), m(0, 0, 0)), s.next().map { row(it) }); assertEquals(SendOutcome.NONE, s.onSendResult(1, false)); assertEquals(SendOutcome.NONE, s.onSendResult(2, false)) }
        s.next(); assertEquals("the other one is still pending", SendOutcome.NONE, s.onSendResult(1, true)); s.onSendResult(2, false)
        assertEquals(listOf(m(0, 0, 0)), s.next().map { row(it) }.filter { it[0] == 2 }); assertEquals(SendOutcome.RECOVERED, s.onSendResult(2, true))
        s.onSendResult(1, true); assertEquals("nothing of the dropped input", listOf(k(0, 0)), s.drain()); s.keys(t.text("c").frames); assertEquals(k(0, 6), row(s.next().single()))
    }

    @Test fun `a release that keeps failing stalls after two seconds, once`() {
        val s = ReportScheduler(); s.tick(0); s.releaseAll(); s.onSendResult(1, true); s.onSendResult(2, false)
        fun at(ms: Long): SendOutcome { val out = s.tick(ms); assertTrue(out.any { it.id == 2 }); out.filter { it.id == 1 }.forEach { _ -> s.onSendResult(1, true) }; return s.onSendResult(2, false) }
        assertEquals(SendOutcome.NONE, at(1000)); assertEquals(SendOutcome.NONE, at(2999)); assertEquals(SendOutcome.STALLED, at(3000)); assertEquals(SendOutcome.NONE, at(3008))
        s.clear(); assertFalse(s.hasWork()); s.move(1, 0); assertEquals(1, s.tick(4000).size)
    }

    @Test fun `release all from the middle of anything`() {
        val busy = listOf<(ReportScheduler) -> Unit>({ it.keys(t.text("a").frames) }, { it.keys(t.text("ñ").frames) },
            { it.button(1, true); it.move(900, 0) }, { it.setHeldModifiers(1) })
        for (b in busy) for (ticks in 0..4) {
            val s = ReportScheduler(); b(s); repeat(ticks) { s.next() }
            assertEquals(listOf(k(0, 0), m(0, 0, 0)), s.releaseAll().map { row(it) }); assertTrue(s.next().isEmpty())
            s.onSendResult(1, true); s.onSendResult(2, true); s.keys(t.text("a").frames); assertEquals("no modifier left", k(0, 4), row(s.next().single()))
        }
    }

    @Test fun `release mouse keeps the keyboard, clear sends nothing`() {
        val s = ReportScheduler(); s.button(1, true); s.next(); s.keys(t.text("a").frames)
        assertEquals(listOf(m(0, 0, 0)), s.releaseMouse().map { row(it) }); s.onSendResult(2, true); assertEquals(3, s.drain().size)
        s.setHeldModifiers(2); s.next(); s.clear(); assertFalse(s.hasWork()); assertArrayEquals(ByteArray(8), s.lastReport(1)); assertArrayEquals(ByteArray(5), s.lastReport(2))
    }

    @Test fun `last report`() {
        val s = ReportScheduler(); s.keys(t.text("A").frames); s.move(3, -1); s.next()
        assertArrayEquals(Reports.keyboard(2, 4), s.lastReport(1)); assertArrayEquals(Reports.mouse(0, 3, -1, 0, 0), s.lastReport(2))
    }

    @Test fun `failed report is repeated on three ticks and then given up`() {
        val s = ReportScheduler(); s.keys(t.text("a").frames); s.button(1, true)
        for (i in 0..3) { assertEquals(listOf(k(0, 4)), s.next().map { row(it) }); assertEquals(if (i == 3) SendOutcome.GIVE_UP else SendOutcome.NONE, s.onSendResult(1, false)) }
        val r = ReportScheduler(); r.keys(t.text("a").frames); r.next(); r.onSendResult(1, false); r.next(); assertEquals(SendOutcome.NONE, r.onSendResult(1, true))
        assertEquals("goes on where it was", k(0, 0), row(r.next().single()))
        val d = ReportScheduler(); d.button(1, true); d.keys(t.text("a").frames); assertEquals(1, d.next().size); d.onSendResult(2, false)
        assertEquals("keys wait for the failed click", listOf(m(1, 0, 0)), d.next().map { row(it) }); d.onSendResult(2, true); assertEquals(k(0, 4), row(d.next().single()))
    }

    @Test fun `random input ends released`() {
        repeat(300) { seed ->
            val r = Random(seed); val s = ReportScheduler(); var x = 0; var gotX = 0; val rows = ArrayList<List<Int>>()
            repeat(80) {
                when (r.nextInt(6)) {
                    0 -> s.keys(t.text("aña").frames); 1 -> { val d = r.nextInt(-400, 400); x += d; s.move(d, 1) }; 2 -> { s.button(1, true); s.button(1, false) }
                    3 -> s.setHeldModifiers(r.nextInt(4)); else -> s.next().forEach { rows.add(row(it)) }
                }
            }
            s.setHeldModifiers(0); rows += s.drain(); gotX = rows.filter { it[0] == 2 }.sumOf { it[2] }
            assertEquals("seed $seed", x, gotX); assertEquals(k(0, 0), rows.last { it[0] == 1 }); assertEquals(0, rows.lastOrNull { it[0] == 2 }?.get(1) ?: 0)
        }
    }
}
