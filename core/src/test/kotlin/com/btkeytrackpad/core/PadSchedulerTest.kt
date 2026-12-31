package com.btkeytrackpad.core

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import kotlin.random.Random

/** C-2, C-3 and C-4; X-12 with the Xbox format. */
@RunWith(Parameterized::class)
class PadSchedulerTest(private val name: String, private val format: (PadState) -> ByteArray) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun formats() = listOf<Array<Any>>(arrayOf("own", { s: PadState -> s.toReport() }), arrayOf("xbox", { s: PadState -> XboxReport.of(s) }))
        private val XBOX_BITS = listOf(0, 1, 3, 4, 6, 7, 10, 11, 13, 14, 12)
    }

    private fun pressed(r: ByteArray, b: Int): Boolean {
        val bit = if (name == "xbox") XBOX_BITS[b] else b
        return (r[(if (name == "xbox") 13 else 11) + bit / 8].toInt() shr bit % 8) and 1 != 0
    }

    private fun bit(vararg b: PadButton) = b.fold(0) { s, it -> s or (1 shl it.ordinal) }
    private val a = PadState(buttons = bit(PadButton.A))
    private val none = PadState()

    /** A laptop that gets a tick every 8 ms and keeps what arrives. */
    private inner class Rig(val s: PadScheduler = PadScheduler(format)) {
        var now = 1_000L
        val got = ArrayList<Pair<Long, ByteArray>>()
        var ok = true
        val outcomes = ArrayList<SendOutcome>()
        fun at(ms: Long): ByteArray? {
            now = 1_000L + ms
            val r = s.tick(now) ?: return null
            assertEquals(3, r.id)
            send(r)
            return r.data
        }
        fun send(r: OutReport) {
            if (ok) got += now to r.data
            outcomes += s.onSendResult(ok)
        }
        fun run(from: Long, to: Long, each: (Long) -> Unit = {}) { for (t in from..to step 8) { each(t); at(t) } }
        fun seen(p: PadState) = got.any { it.second.contentEquals(format(p)) }
    }

    private fun same(p: PadState, r: ByteArray?) = assertArrayEquals(format(p), r)

    @Test fun `every field is in its place`() {
        assertArrayEquals(ByteArray(13), none.toReport())
        fun check(p: PadState, vararg bytes: Pair<Int, Int>) {
            val want = ByteArray(13); bytes.forEach { want[it.first] = it.second.toByte() }
            assertArrayEquals("$p", want, p.toReport())
        }
        val axes = listOf<(Int) -> PadState>({ PadState(lx = it) }, { PadState(ly = it) }, { PadState(rx = it) }, { PadState(ry = it) })
        axes.forEachIndexed { i, axis ->
            for ((v, lo, hi) in listOf(Triple(1, 1, 0), Triple(-1, 0xFF, 0xFF), Triple(32767, 0xFF, 0x7F), Triple(-32767, 1, 0x80), Triple(-32768, 1, 0x80), Triple(99999, 0xFF, 0x7F), Triple(0x1234, 0x34, 0x12)))
                check(axis(v), 2 * i to lo, 2 * i + 1 to hi)
        }
        check(PadState(lt = true), 8 to 255); check(PadState(rt = true), 9 to 255)
        for (h in 0..8) check(PadState(hat = h), 10 to h)
        val names = listOf("A", "B", "X", "Y", "LB", "RB", "VIEW", "MENU", "L3", "R3", "GUIDE")
        assertEquals(names, PadButton.values().map { it.name })
        for (b in PadButton.values()) if (b.ordinal < 8) check(PadState(buttons = bit(b)), 11 to (1 shl b.ordinal)) else check(PadState(buttons = bit(b)), 12 to (1 shl b.ordinal - 8))
    }

    @Test fun `a tap between two ticks lasts 32 ms and a double tap keeps 16 ms between`() {
        val r = Rig()
        repeat(2) { r.s.submit(a); r.s.submit(none) }
        same(a, r.at(0)); assertNull(r.at(31)); same(none, r.at(32))
        assertNull(r.at(47)); same(a, r.at(48))
        r.at(79); same(none, r.at(80)); assertTrue(r.s.hasWork())
        assertNull(r.at(111)); same(none, r.at(112)); assertFalse(r.s.hasWork())
    }

    @Test fun `a moving stick neither waits nor keeps a button pressed`() {
        val r = Rig()
        r.run(0, 64) { t ->
            val stick = PadState(lx = t.toInt() + 1)
            if (t == 0L) r.s.submit(stick.copy(buttons = a.buttons))
            r.s.submit(stick)
        }
        assertEquals((0..64 step 8).map { it + 1 }, r.got.map { it.second[0].toInt() })
        assertEquals(List(9) { it < 4 }, r.got.map { pressed(it.second, 0) })
    }

    @Test fun `the time counts from the first report that arrives`() {
        val r = Rig(); r.ok = false
        r.s.submit(a); r.s.submit(none)
        for (t in listOf(0L, 8L, 16L)) same(a, r.at(t))
        r.ok = true
        same(a, r.at(24)); assertNull(r.at(55)); same(none, r.at(56))
    }

    @Test fun `one waiting button delays nothing else`() {
        val r = Rig()
        r.s.submit(a); r.at(0)
        r.s.submit(PadState(buttons = bit(PadButton.B), rt = true))
        same(PadState(buttons = bit(PadButton.A, PadButton.B), rt = true), r.at(8))
        same(PadState(buttons = bit(PadButton.B), rt = true), r.at(32))
    }

    @Test fun `the hat turns at once and waits only to go back to none`() {
        val r = Rig()
        r.s.submit(PadState(hat = 1)); same(PadState(hat = 1), r.at(0))
        r.s.submit(PadState(hat = 2)); same(PadState(hat = 2), r.at(8))
        r.s.submit(none); r.s.submit(PadState(hat = 5))
        assertNull(r.at(39)); same(none, r.at(40)); assertNull(r.at(55)); same(PadState(hat = 5), r.at(56))
    }

    @Test fun `only news is sent, and once more after 32 ms`() {
        val r = Rig()
        assertFalse(r.s.hasWork()); assertNull(r.at(0))
        for (x in 1..5) r.s.submit(PadState(rx = x))
        same(PadState(rx = 5), r.at(8)); assertNull(r.at(39)); same(PadState(rx = 5), r.at(40))
        r.run(48, 400); assertEquals(2, r.got.size); assertFalse(r.s.hasWork())
    }

    @Test fun `a failure is followed by the newest state`() {
        val r = Rig(); r.ok = false
        r.s.submit(PadState(lx = 5)); r.at(0)
        r.s.submit(PadState(lx = 9, buttons = a.buttons)); r.ok = true
        same(PadState(lx = 9, buttons = a.buttons), r.at(8))
        r.ok = false; r.s.submit(PadState(lx = 10, buttons = a.buttons)); r.at(16)
        r.ok = true; r.s.submit(PadState(lx = 9, buttons = a.buttons)); assertTrue(r.s.hasWork())
        same(PadState(lx = 9, buttons = a.buttons), r.at(24))
    }

    @Test fun `two seconds of failures stall once`() {
        val r = Rig(); r.ok = false
        r.s.submit(a); r.at(0); r.at(1_999)
        r.ok = true; r.at(2_000); r.ok = false
        r.s.submit(PadState(buttons = a.buttons, lx = 1)); r.at(2_100); r.at(4_099)
        assertTrue(r.outcomes.all { it == SendOutcome.NONE })
        r.at(4_100); assertEquals(SendOutcome.STALLED, r.outcomes.last())
        r.at(4_108); r.at(9_000); assertEquals(1, r.outcomes.count { it != SendOutcome.NONE })
        r.s.clear(); assertFalse(r.s.hasWork()); assertNull(r.at(9_008)); assertArrayEquals(format(none), r.s.lastReport())
    }

    @Test fun `releasing sends neutral until it arrives`() {
        val r = Rig()
        repeat(3) { r.s.submit(PadState(lx = 7, lt = true, hat = 3, buttons = a.buttons)); r.s.submit(none) }
        r.at(0); r.ok = false
        same(none, r.s.releaseAll().also { r.send(it) }.data)
        same(none, r.at(8)); r.ok = true; same(none, r.at(16)); assertArrayEquals(format(none), r.s.lastReport())
        r.run(24, 400); assertEquals("once more", 3, r.got.size); same(none, r.got.last().second); assertFalse(r.s.hasWork())
        // Long after a tick, a failed release does not count as 2 s of failures.
        r.ok = false; r.now = 90_000; r.send(r.s.releaseAll()); r.at(95_000); assertTrue(r.outcomes.all { it == SendOutcome.NONE })
    }

    @Test fun `a press right after a release leaves the button up for 16 ms`() {
        val r = Rig()
        r.s.submit(a); r.at(0); r.send(r.s.releaseAll()); r.s.submit(PadState(buttons = bit(PadButton.A, PadButton.B)))
        same(PadState(buttons = bit(PadButton.B)), r.at(8)); assertNull(r.at(23)); same(PadState(buttons = bit(PadButton.A, PadButton.B)), r.at(24))
    }

    @Test fun `random input loses no press and ends in the last state`() = repeat(2_000) { seed ->
        val rnd = Random(seed); val r = Rig(); val presses = IntArray(11); var want = none
        var t = 0L
        repeat(120) {
            repeat(rnd.nextInt(3)) {
                val b = rnd.nextInt(11)
                val next = when (rnd.nextInt(4)) {
                    0 -> want.copy(lx = rnd.nextInt(-32767, 32768))
                    1 -> want.copy(hat = rnd.nextInt(9))
                    else -> want.copy(buttons = want.buttons xor (1 shl b)).also { if (it.buttons > want.buttons) presses[b]++ }
                }
                want = next; r.s.submit(next)
            }
            r.ok = rnd.nextInt(5) > 0; r.at(t); t += 8 + rnd.nextInt(6)
        }
        r.ok = true
        while (r.s.hasWork()) { r.at(t); t += 8; assertTrue("seed $seed", t < 60_000) }
        same(want, r.got.last().second)
        for (b in 0..10) {
            val changes = ArrayList<Pair<Long, Boolean>>(); var down = false
            for ((at, d) in r.got) { val now = pressed(d, b); if (now != down) { changes += at to now; down = now } }
            assertEquals("seed $seed button $b", presses[b], changes.count { it.second })
            changes.zipWithNext().forEach { (x, y) -> assertTrue("seed $seed", y.first - x.first >= if (x.second) 32 else 16) }
        }
    }
}
